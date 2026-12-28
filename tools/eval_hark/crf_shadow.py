#!/usr/bin/env python3
"""段階4 CRF影評価（2026-12-27、最終案 §9 段階4）。

ラティス全ノード（RootMeasureTest NK_ROOT_LATTICEDUMP=1 の .lattice.tsv / .conn.tsv）を
区間候補とし、隣接＋1つ飛ばしまでの半マルコフCRFをDPで解いて1位を出す影評価。
既定挙動は変えない（オフラインのみ）。

辺重み = h57区間分解D4の局所化できる成分:
  - 語LM（wlp/vlp、履歴は直前2区間まで。cap4は直前2で近似）
  - 文字LM（xlp/klp、直前4文字を状態に持つ）
  - rs（表記|読み）・個数系（ntok/nch/nkan/nkata/nhira）の区間単独項
  - cost/dcost: ノード adjustedScore＋接続コストの和に係数を掛けた項（dcost必須の実測に対応）
  - 離れた手がかり: dep PPMI の距離2対（1つ飛ばし）だけ、キャップ付き（証拠台帳:
    h57の fr/sp はここへ吸収する設計のため辺重みには入れない。二重計上回避）
  - 表現バンク素性: exprFeature × 重み（既定0。画面一致の所有者はここ）
落とすもの: lrank/rs_min/sp_max/fr_n/sp_n（D4）、fr_*/sp_*（上記吸収）、
  歯止め・disc・topic等の後段（CRFが置き換える対象のため入れない）。
左文脈は語LM履歴と文字履歴の初期値として入れる。画面文は生文を入れず
表現バンク素性（離散一致）だけを使う。

使い方: crf_shadow.py SET.tsv DUMP_PREFIX [--expr-w 0.6] [--cue-w 0.1]
        [--cost-scale 1.0] [--cases-out FILE] [--top-out FILE]
判定: exact/誤漢字(lenient不可)/全部かな化/修正コスト内訳、現行finalとの
直し/壊し生件数と重み付き。最小対セットでは対両側正解率も出す。
2次チェック（A/B/C）は --cases-out の変更事例を目視分類して別途数える。
"""
import sys, os, collections, math, re, argparse, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'sumire_lm_h57'))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'eval_border'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from nk import Typed, Lazy, fold, nfkc, ishira, charcls, prkey
from ev2 import lenient_eq
from repair_cost import repair_cost

TOOLS = os.path.expanduser('~/workspace/tools')
REPO = os.path.expanduser('~/workspace/projects/necookey-hark')
KANJI = re.compile(r'[㐀-䶿一-鿿豈-﫿々]')


def load_set(path):
    rows = {}
    order = []
    for line in open(path, encoding='utf-8'):
        if line.startswith('#'):
            continue
        c = line.rstrip('\n').split('\t')
        if len(c) < 5 or c[0] == 'id':
            continue
        rows[c[0]] = dict(ctx=c[2], reading=c[3], exp=c[4].split('|'),
                          screen=c[5] if len(c) > 5 else '',
                          pair=c[6] if len(c) > 6 else '', kind=c[7] if len(c) > 7 else '',
                          subtype=c[8] if len(c) > 8 else '',
                          rivals=c[9].split('|') if len(c) > 9 and c[9] else [])
        order.append(c[0])
    return rows, order


def load_dump(prefix):
    nodes = collections.defaultdict(list)
    bos = {}
    for line in open(prefix + '.lattice.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) < 11 or f[0] == 'id':
            continue
        if f[9] == 'BOS':
            bos[f[0]] = (int(f[6]), int(f[7]))
            continue
        if f[9] == 'EOS':
            continue
        nodes[f[0]].append(dict(start=int(f[1]), end=int(f[2]), reading=f[3], surface=f[4],
                                cost=int(f[5]), l=int(f[6]), r=int(f[7]),
                                source=f[8], expr=float(f[10])))
    conn = collections.defaultdict(dict)
    for line in open(prefix + '.conn.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) < 4 or f[0] == 'id':
            continue
        conn[f[0]][(int(f[1]), int(f[2]))] = int(f[3])
    # プール由来区間（h57トークン粒度）を候補とし、ラティスノードのコストを合流させる
    seg_nodes = collections.defaultdict(list)
    try:
        for line in open(prefix + '.segments.tsv', encoding='utf-8'):
            f = line.rstrip('\n').split('\t')
            if len(f) < 12 or f[0] == 'id':
                continue
            seg_nodes[f[0]].append(dict(start=int(f[1]), end=int(f[2]), reading=f[3], surface=f[4],
                                        cost=10**9, l=0, r=0, source=f[5], expr=float(f[10]),
                                        rank=int(f[6])))
    except FileNotFoundError:
        seg_nodes = {}
    if seg_nodes:
        lat_cost = {}
        for i, lst in nodes.items():
            for nd in lst:
                key = (i, nd['start'], nd['end'], nd['surface'])
                old = lat_cost.get(key)
                if old is None or nd['cost'] < old[0]:
                    lat_cost[key] = (nd['cost'], nd['l'], nd['r'])
        for i, lst in seg_nodes.items():
            for sg in lst:
                got = lat_cost.get((i, sg['start'], sg['end'], sg['surface']))
                if got:
                    sg['cost'], sg['l'], sg['r'] = got
                else:
                    sg['cost'] = 8000 * max(1, sg['end'] - sg['start'])
        nodes = seg_nodes
    final = {}
    pool_rank = {}
    for line in open(prefix + '.pool.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) >= 7 and f[0] != 'id':
            final[f[0]] = f[6]
            pool_rank[f[0]] = int(f[3])
    return nodes, bos, conn, final, pool_rank


class Crf:
    def __init__(self, h57dir, expr_w=0.0, cue_w=0.1, cost_scale=1.0, ctx_cue=True):
        self.typed = Typed(h57dir)
        self.model = {}
        for line in open(os.path.join(h57dir, 'model.tsv'), encoding='utf-8'):
            c = line.rstrip('\n').split('\t')
            if len(c) >= 4:
                self.model[c[0]] = (float(c[1]), float(c[2]), float(c[3]))
        self.word_blocks = [b for b in self.typed.blocks if b['type'] == 'lm' and b.get('tok') != 'char']
        self.char_blocks = [b for b in self.typed.blocks if b['type'] == 'lm' and b.get('tok') == 'char']
        self.expr_w = expr_w
        self.cue_w = cue_w
        self.cost_scale = cost_scale
        self.ctx_cue = ctx_cue
        self.pmi_cache = {}
        self.lazy_pending = False
        self.coeff_cache = {}
        self.stem_cache = {}
        self.tok_cache = {}
        self.lm_cache = {}
        self.unary_cache = {}
        self.dep = {}
        self.trans_cache = {}
        dep_path = os.path.join(REPO, 'app/src/rerank-src/dep_cue/dep_cue.tsv')
        for line in open(dep_path, encoding='utf-8'):
            if line.startswith('#'):
                continue
            c = line.rstrip('\n').split('\t')
            if len(c) >= 3:
                self.dep[(c[0], c[1])] = int(c[2]) / 16.0

    def coeff(self, k):
        v = self.coeff_cache.get(k)
        if v is None:
            if k not in self.model:
                v = 0.0
            else:
                mu, sd, w = self.model[k]
                v = w / sd
            self.coeff_cache[k] = v
        return v

    @staticmethod
    def prune(seglist, reading_len):
        dedup = {}
        for s in seglist:
            if s['start'] < 0 or s['end'] > reading_len or s['start'] >= s['end']:
                continue
            key = (s['start'], s['end'], s['surface'], s['reading'], s['l'], s['r'])
            old = dedup.get(key)
            if old is None or s['cost'] < old['cost']:
                dedup[key] = s
        by_key = collections.defaultdict(list)
        for s in dedup.values():
            by_key[(s['start'], s['end'], s['surface'], s['reading'])].append(s)
        nodes = []
        for v in by_key.values():
            nodes.extend(sorted(v, key=lambda x: x['cost'])[:3])
        # 位置ごとの枝刈り: (start,end) ごとに低コスト12件、start ごとに低コスト60件
        by_span = collections.defaultdict(list)
        for s in nodes:
            by_span[(s['start'], s['end'])].append(s)
        nodes = [s for v in by_span.values() for s in sorted(v, key=lambda x: x['cost'])[:3]]
        by_start = collections.defaultdict(list)
        for s in nodes:
            by_start[s['start']].append(s)
        return [s for v in by_start.values() for s in sorted(v, key=lambda x: x['cost'])[:8]]

    def preresolve(self, rows, ids, nodes):
        t = self.typed
        for i in ids:
            for s in nodes[i]:
                t.miss['vf'].add(t.sh(s['surface']))
                if s['reading']:
                    t.miss['rs'].add(t.sh(s['reading'] + '\t' + s['surface']))
            ctx = nfkc(rows[i]['ctx'])
            for a in range(len(ctx)):
                for ln in range(1, min(t.maxlex, len(ctx) - a) + 1):
                    t.miss['vf'].add(t.sh(ctx[a:a + ln]))
        t.resolve()
        # 語/文字LMの鍵: 隣接する3区間までの連結から作る
        for i in ids:
            seglist = self.prune(nodes[i], len(rows[i]['reading']))
            by_start = collections.defaultdict(list)
            for s in seglist:
                by_start[s['start']].append(s)
            seqs = [[0]]
            texts = []
            for a in seglist:
                seqs.append([self.tok(a['surface'], a['reading'])[1]])
                texts.append(a['surface'])
                for b in by_start.get(a['end'], []):
                    seqs.append([self.tok(a['surface'], a['reading'])[1],
                                 self.tok(b['surface'], b['reading'])[1]])
                    texts.append(a['surface'] + b['surface'])
                    for c in by_start.get(b['end'], []):
                        seqs.append([self.tok(a['surface'], a['reading'])[1],
                                     self.tok(b['surface'], b['reading'])[1],
                                     self.tok(c['surface'], c['reading'])[1]])
                        texts.append(a['surface'] + b['surface'] + c['surface'])
            ctx = nfkc(rows[i]['ctx'])
            if ctx:
                texts.append(ctx[-4:] + ''.join(s['surface'] for s in seglist if s['start'] == 0)[:8])
                ctx_ids, _ = self.ctx_history(rows[i]['ctx'])
                for s0 in seglist:
                    if s0['start'] == 0:
                        seqs.append(ctx_ids[-2:] + [self.tok(s0['surface'], s0['reading'])[1]])
                        seqs.append(ctx_ids[-1:] + [self.tok(s0['surface'], s0['reading'])[1]])
            for seq in seqs:
                for b in self.word_blocks:
                    tn = b['tables'].split(',')
                    for end in range(len(seq)):
                        for k in range(1, min(len(tn), end + 1) + 1):
                            t.miss[tn[k - 1]].add(fold(seq[end - k + 1:end + 1]))
            for text in texts:
                codes = [ord(c) for c in text]
                for b in self.char_blocks:
                    tn = b['tables'].split(',')
                    for end in range(len(codes)):
                        for k in range(1, min(len(tn), end + 1) + 1):
                            t.miss[tn[k - 1]].add(fold(codes[end - k + 1:end + 1]))
        t.resolve()

    def tok(self, s, r):
        key = (s, r)
        if key not in self.tok_cache:
            i = self.typed.cache['vf'].get(self.typed.sh(s), -1)
            if i >= 0:
                self.tok_cache[key] = (s, self.typed.fld('vf', 'id', i), self.typed.fld('vf', 'cls', i), r)
            else:
                self.tok_cache[key] = (s, 5 if not s else charcls(s[0]), 0, r)
        return self.tok_cache[key]

    def lm_contrib(self, b, hist, cur):
        key = (b['out'], tuple(hist), cur)
        if key in self.lm_cache:
            return self.lm_cache[key]
        tn = b['tables'].split(',')
        caps = [int(c) for c in b['caps'].split(',')]
        unk = float(b['unk'])
        out = b['out']
        seq = list(hist) + [cur]
        j = len(seq) - 1
        found = []
        lazy = False
        for k in range(1, len(tn) + 1):
            if k > len(seq):
                found.append(-1)
                continue
            key = fold(seq[j - k + 1:j + 1])
            v = self.typed.cache[tn[k - 1]].get(key)
            if v is None:
                self.typed.miss[tn[k - 1]].add(key)
                lazy = True
                v = -1
            found.append(v)
        if lazy:
            self.lazy_pending = True
        total = 0.0
        for cap in caps:
            kj = min(cap, j + 1, len(seq))
            m = 0
            for k in range(kj, 0, -1):
                if found[k - 1] >= 0:
                    m = k
                    break
            v = self.typed.lp(tn[m - 1], found[m - 1]) if m > 0 else unk
            for k in range(max(m, 1), kj):
                if k <= len(hist):
                    key = fold(hist[-k:])
                    idv = self.typed.cache[tn[k - 1]].get(key)
                    if idv is None:
                        self.typed.miss[tn[k - 1]].add(key)
                        self.lazy_pending = True
                        idv = -1
                    if idv >= 0:
                        v += self.typed.bw(tn[k - 1], idv)
            total += self.coeff(f'{out}{cap}') * v
        kj = min(caps[0], j + 1, len(seq))
        m = 0
        for k in range(kj, 0, -1):
            if found[k - 1] >= 0:
                m = k
                break
        if m >= 1:
            total += self.coeff(f'{out}_hit{m}')
        if found[0] < 0:
            total += self.coeff(f'{out}_oov')
        if not self.lazy_pending:
            self.lm_cache[key] = total
        return total

    def unary(self, s, r):
        key = (s, r)
        if key in self.unary_cache:
            return self.unary_cache[key]
        total = 0.0
        if r:
            i = self.typed.cache['rs'].get(self.typed.sh(r + '\t' + s), -1)
            v = self.typed.lp('rs', i) if i >= 0 else -8.0
            total += self.coeff('rs_sum') * v
            if i >= 0 and all('ぁ' <= c <= 'ゖ' for c in s):
                total += self.coeff('rs_kana')
        total += self.coeff('ntok') + self.coeff('nch') * len(s)
        total += self.coeff('nkan') * sum(1 for c in s if '一' <= c <= '龠' or c == '々')
        total += self.coeff('nkata') * sum(1 for c in s if 'ァ' <= c <= 'ヺ')
        total += self.coeff('nhira') * (1 if ishira(s) else 0)
        self.unary_cache[key] = total
        return total

    def stem(self, s):
        if s not in self.stem_cache:
            idx = [j for j, ch in enumerate(s) if KANJI.match(ch)]
            self.stem_cache[s] = s[:idx[-1] + 1] if idx else None
        return self.stem_cache[s]

    def ctx_history(self, ctx):
        nctx = nfkc(ctx)
        if not nctx:
            return [0], []
        # vf の cost で単語 Viterbi（Kotlin と同じ）
        n = len(nctx)
        best = [1e18] * (n + 1)
        bp = [0] * (n + 1)
        best[0] = 0.0
        for i in range(n):
            if best[i] >= 1e18:
                continue
            for ln in range(1, min(self.typed.maxlex, n - i) + 1):
                j = self.typed.cache['vf'].get(self.typed.sh(nctx[i:i + ln]), -1)
                c = self.typed.fld('vf', 'cost', j) if j >= 0 else 0
                cst = c / 128.0 if c > 0 else (self.typed.unkcost if ln == 1 else None)
                if cst is None:
                    continue
                if best[i] + cst < best[i + ln]:
                    best[i + ln] = best[i] + cst
                    bp[i + ln] = i
        words = []
        j = n
        while j > 0:
            words.append(nctx[bp[j]:j])
            j = bp[j]
        words.reverse()
        ids = [self.tok(w, '')[1] for w in words][-3:]
        return ids, [ord(c) for c in nctx][-4:]

    def pmi(self, a, b):
        if a == b or a < 6 or b < 6:
            return None
        key = (min(a, b), max(a, b))
        if key in self.pmi_cache:
            return self.pmi_cache[key]
        k = prkey(a, b)
        lazy = False
        for t, kk in (('pr', k), ('u1', a), ('u1', b)):
            if kk not in self.typed.cache[t]:
                self.typed.miss[t].add(kk)
                lazy = True
        if lazy:
            self.lazy_pending = True
        i = self.typed.cache['pr'].get(k, -1)
        if i < 0:
            self.pmi_cache[key] = None
            return None
        x = self.typed.cnt('pr', i)
        if x <= 0:
            self.pmi_cache[key] = None
            return None
        v = (math.log(x) + 21.231962560611834
             - math.log(self.typed.ucount(a, 'u1') + 1)
             - math.log(self.typed.ucount(b, 'u1') + 1) - math.log(15.0))
        self.pmi_cache[key] = v
        return v

    def content_ids(self, text):
        nctx = nfkc(text)
        if not nctx:
            return []
        ids, _ = self.ctx_history(text)
        # ctx_history は末尾3語だけ返すため、ここでは全語を取る
        n = len(nctx)
        best = [1e18] * (n + 1); bp = [0] * (n + 1); best[0] = 0.0
        for i in range(n):
            if best[i] >= 1e18:
                continue
            for ln in range(1, min(self.typed.maxlex, n - i) + 1):
                j = self.typed.cache['vf'].get(self.typed.sh(nctx[i:i + ln]), -1)
                c = self.typed.fld('vf', 'cost', j) if j >= 0 else 0
                cst = c / 128.0 if c > 0 else (self.typed.unkcost if ln == 1 else None)
                if cst is None:
                    continue
                if best[i] + cst < best[i + ln]:
                    best[i + ln] = best[i] + cst; bp[i + ln] = i
        words = []; j = n
        while j > 0:
            words.append(nctx[bp[j]:j]); j = bp[j]
        words.reverse()
        out = []
        for w in words:
            t = self.tok(w, '')
            if t[2] in (1, 3, 4) and t[1] >= 6 and KANJI.search(w):
                out.append(t[1])
        return out

    def solve(self, reading, ctx, seglist, bos_lr, conn, screen=''):
        for _ in range(10):
            self.lazy_pending = False
            result = self._solve_once(reading, ctx, seglist, bos_lr, conn, screen)
            if not self.lazy_pending:
                return result
            self.typed.resolve()
            self.trans_cache.clear()
            self.lm_cache.clear()
        return result

    def _solve_once(self, reading, ctx, seglist, bos_lr, conn, screen=''):
        self.trans_cache.clear()
        nodes = self.prune(seglist, len(reading))
        by_start = collections.defaultdict(list)
        for idx, s in enumerate(nodes):
            s = dict(s)
            s['idx'] = idx
            nodes[idx] = s
            by_start[s['start']].append(s)
        L = len(reading)
        init_ids, init_chars = self.ctx_history(ctx)
        ctx_ids = self.content_ids(ctx + '。' + screen) if self.ctx_cue else []
        cost_coeff = (self.coeff('cost') + self.coeff('dcost')) / 1000.0 * self.cost_scale
        # 状態: (直前2区間のトークンid履歴, prev2 surface, prev1 surface, prev1 r, 文字履歴)
        dp = collections.defaultdict(dict)
        start_state = (tuple(init_ids[-2:]), None, None, bos_lr[1], tuple(init_chars), None)
        dp[0][start_state] = (0.0, '')
        for pos in range(L + 1):
            if len(dp[pos]) > 40:
                dp[pos] = dict(sorted(dp[pos].items(), key=lambda kv: -kv[1][0])[:40])
            for state, (score, text) in list(dp[pos].items()):
                hist_ids, prev2, prev1, prev_r, char_hist, prev2_id = state
                for seg in by_start.get(pos, []):
                    t = self.tok(seg['surface'], seg['reading'])
                    tkey = (hist_ids, prev2, prev_r, char_hist, prev2_id, seg['surface'], seg['reading'],
                            seg['cost'], seg['l'], seg['expr'])
                    cached = self.trans_cache.get(tkey)
                    if cached is None:
                        add = self.unary(seg['surface'], seg['reading'])
                        for b in self.word_blocks:
                            add += self.lm_contrib(b, list(hist_ids), t[1])
                        ch = list(char_hist)
                        for ch_ in seg['surface']:
                            for b in self.char_blocks:
                                add += self.lm_contrib(b, ch, ord(ch_))
                            ch = (ch + [ord(ch_)])[-4:]
                        node_cost = seg['cost'] + conn.get((prev_r, seg['l']), 0)
                        add += cost_coeff * node_cost
                        if self.expr_w:
                            add += self.expr_w * seg['expr']
                        if self.cue_w and prev2:
                            st = self.stem(seg['surface'])
                            st2 = self.stem(prev2)
                            v = 0.0
                            if st:
                                v = max(v, self.dep.get((prev2, st), 0.0))
                            if st2:
                                v = max(v, self.dep.get((seg['surface'], st2), 0.0))
                            add += self.cue_w * min(v, 6.0)
                        if self.ctx_cue and t[2] in (1, 3, 4) and t[1] >= 6 and KANJI.search(seg['surface']):
                            vals = [self.pmi(t[1], cid) for cid in ctx_ids]
                            vals = [v for v in vals if v is not None]
                            if vals:
                                add += self.coeff('sp_sum') * max(vals)
                            if prev2_id and prev2:
                                v = self.pmi(t[1], prev2_id)
                                if v is not None:
                                    add += self.coeff('sp_sum') * v
                        cached = (add, tuple(ch))
                        self.trans_cache[tkey] = cached
                    add, ch = cached
                    ns = ((hist_ids + (t[1],))[-2:], prev1, seg['surface'], seg['r'], ch,
                          hist_ids[-1] if hist_ids else None)
                    nv = score + add
                    nt = text + seg['surface']
                    old = dp[seg['end']].get(ns)
                    if old is None or nv > old[0]:
                        dp[seg['end']][ns] = (nv, nt)
        if not dp[L]:
            return ''
        # EOS 接続コスト
        best = None
        for state, (score, text) in dp[L].items():
            v = score + cost_coeff * conn.get((state[3], bos_lr[0]), 0)
            if best is None or v > best[0]:
                best = (v, text)
        return best[1]


def is_exact(s, exp):
    return nfkc(s) in {nfkc(x) for x in exp}


def is_lenient(s, exp):
    return any(lenient_eq(s, x) for x in exp)


def all_kana(s, exp):
    if is_exact(s, exp) or not any(KANJI.search(x) for x in exp):
        return False
    core = re.sub(r'[^ぁ-ゖァ-ヺー・㐀-䶿一-鿿豈-﫿々]', '', nfkc(s))
    return bool(core) and not KANJI.search(core)


def summarize(label, tops, rows, ids, pool_rank):
    ex = err = ak = 0
    rc = collections.Counter()
    for i in ids:
        s, exp = tops[i], rows[i]['exp']
        if is_exact(s, exp):
            ex += 1
        elif not is_lenient(s, exp):
            err += 1
        if all_kana(s, exp):
            ak += 1
        if not is_lenient(s, exp) or all_kana(s, exp):
            c = repair_cost(s, exp, pool_rank.get(i, -1))
            if c:
                rc[c] += 1
    print(f'{label}: exact {ex} / 誤漢字 {err} / 全部かな化 {ak} / '
          f'修正コスト 安い{rc.get("cheap",0)} 中{rc.get("medium",0)} 高い{rc.get("high",0)}')
    return ex, err, ak, rc


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('set_tsv')
    ap.add_argument('dump_prefix')
    ap.add_argument('--expr-w', type=float, default=0.0)
    ap.add_argument('--cue-w', type=float, default=0.1)
    ap.add_argument('--cost-scale', type=float, default=1.0)
    ap.add_argument('--h57', default=os.path.join(TOOLS, 'tables/h57'))
    ap.add_argument('--cases-out', default='')
    ap.add_argument('--top-out', default='')
    ap.add_argument('--limit', type=int, default=0)
    ap.add_argument('--no-ctx-cue', action='store_true')
    args = ap.parse_args()

    rows, order = load_set(args.set_tsv)
    nodes, bos, conn, final, pool_rank = load_dump(args.dump_prefix)
    ids = [i for i in order if i in nodes and i in final]
    if args.limit:
        ids = ids[:args.limit]
    print(f'対象 {len(ids)}件 expr_w={args.expr_w} cue_w={args.cue_w} cost_scale={args.cost_scale}')
    crf = Crf(args.h57, expr_w=args.expr_w, cue_w=args.cue_w, cost_scale=args.cost_scale, ctx_cue=not args.no_ctx_cue)
    t0 = time.time()
    crf.preresolve(rows, ids, nodes)
    print(f'表引き解決 {time.time()-t0:.1f}s')
    tops = {}
    t0 = time.time()
    for n, i in enumerate(ids):
        tops[i] = crf.solve(rows[i]['reading'], rows[i]['ctx'], nodes[i],
                            bos.get(i, (0, 0)), conn[i], screen=rows[i]['screen'])
        if (n + 1) % 500 == 0:
            print(f'  {n+1}/{len(ids)} {time.time()-t0:.1f}s', flush=True)
    print(f'DP {time.time()-t0:.1f}s')
    summarize('現行final', final, rows, ids, pool_rank)
    summarize('CRF影    ', tops, rows, ids, pool_rank)
    agree = sum(1 for i in ids if tops[i] == final[i])
    print(f'1位一致 {agree}/{len(ids)} ({agree/len(ids):.1%})')
    fix = brk = 0
    cases = []
    for i in ids:
        b, n, exp = final[i], tops[i], rows[i]['exp']
        if b == n:
            continue
        bok, nok = is_lenient(b, exp), is_lenient(n, exp)
        if nok and not bok:
            fix += 1
            cases.append(('+', i, b, n, exp[0]))
        elif bok and not nok:
            brk += 1
            cases.append(('-', i, b, n, exp[0]))
        else:
            cases.append(('0', i, b, n, exp[0]))
    print(f'現行比 直し{fix}/壊し{brk} 重み付き{fix-2*brk}（生件数、2次チェック前）')
    # 最小対: 対両側正解率（notation除く主指標）
    pairs = collections.defaultdict(list)
    for i in ids:
        if rows[i]['pair'] and rows[i]['subtype'] != 'notation':
            pairs[rows[i]['pair']].append(i)
    if pairs:
        for label, tp in (('現行final', final), ('CRF影', tops)):
            both = sum(1 for p, members in pairs.items()
                       if len(members) == 2 and all(is_exact(tp[m], rows[m]['exp']) for m in members))
            ok = sum(1 for members in pairs.values() for m in members if is_exact(tp[m], rows[m]['exp']))
            tot = sum(len(m) for m in pairs.values())
            print(f'{label} 最小対: 件 {ok}/{tot} 対両側 {both}/{len(pairs)}')
            for kind in ('screen', 'left', 'intra'):
                kp = {p: m for p, m in pairs.items() if rows[m[0]]['kind'] == kind}
                if kp:
                    kb = sum(1 for p, members in kp.items()
                             if len(members) == 2 and all(is_exact(tp[m], rows[m]['exp']) for m in members))
                    print(f'  {kind}: 対両側 {kb}/{len(kp)}')
    if args.cases_out:
        with open(args.cases_out, 'w', encoding='utf-8') as f:
            for sign, i, b, n, g in cases:
                f.write(f'{sign}\t{i}\t{b}\t{n}\t{g}\t{rows[i]["reading"]}\t{rows[i]["ctx"]}\t{rows[i]["screen"]}\n')
    if args.top_out:
        with open(args.top_out, 'w', encoding='utf-8') as f:
            for i in ids:
                f.write(f'{i}\t{tops[i]}\t{final[i]}\t{rows[i]["exp"][0]}\n')


if __name__ == '__main__':
    main()
