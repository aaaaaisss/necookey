#!/usr/bin/env python3
"""Hark案C「自分の送信文で小さな自分専用LM」の影評価（2026-12-29）。

問い: 同じ話者の前半300文で2・3語の並びを数え、後半100文の変換に
混ぜると、誤漢字（lenient不可）が1割以上減るか。無関係な文（big4000）は
壊れないか。既定オフ前提の影評価のみで、既定挙動は変えない。
端末LLMなし、辞書に語を足さない（既存ラティス辺／プール候補の再採点のみ）。
報告用80対・端末ログ原文は使わない。最小対は使わない（bigのみ＋ASDC）。

データ:
- ASDC（CC BY 4.0）main dialog 210対話のテキストのみ読む（コードは
  実行・importしない）。話者ラベルで300+100文に届くのは operator_1 /
  operator_2 のみ（customer_* は各60〜139文）。対話ファイル順・発話順に
  文分割し、前半300文を学習、続く100文を評価に使う。
  読み付けは sudachipy+sudachidict_core（PYTHONPATH=/tmp/pylibs）。
  数字・英字・記号は表層のまま読み欄に残す（打鍵そのままの想定）。
- ASDC学習600文＋評価200文は既存ハーネス（tools/build2/run14.sh 形式、
  RootMeasureTest、poolsize=200,enumcap=256、NK_ROOT_LATTICEDUMP=1 /
  NK_ROOT_CHIPDUMP=1）でラティス／プール／h57点をダンプする。
  重いジョブは tools/eval_hark/heavy.sh 経由で1本ずつ。
- big4000: sets/big.tsv + eval-out7/big_enum256_pool200.{lattice,conn}.tsv
  （ラティス再採点）と同プール scores.tsv（h57再採点）。

個人LMの形（事前固定）:
- 語の単位は変換器自身の区切り。学習文の正解表記をその文のラティス辺で
  最小コストにタイリングし（作れない文はsudachi語で代替、件数を出す）、
  辺表記の2語・3語並びを数える。辞書に語は足さない。
- ボーナス B(経路) = Σ [log(1+c2(前,今)) + log(1+c3(前々,前,今))]。
  未見並びは0（罰しない cache 型）。1語（表記好み）は入れない。
- 混ぜ方を2段で測る:
  (1) プール段: h57点 + λ*B（候補トークン列でBを計算）。λ=0 は h57単独1位
      （big exactは現行finalとほぼ同水準）。リランカー段に混ぜる代理。
      読み33字以上は現行でもプール／h57点が無く（ASDC評価53/200文）、
      この段では現行finalのまま＝効かない。ラティス段は全長に効く。
  (2) ラティス段: 経路コスト（adjustedScore+接続）- Λ*B をビームDPで最小化。
      ただし現行の辺コストには LatticeLmCost 補正・品詞対罰則・ngram規則等が
      あり、ダンプの adjustedScore+接続だけではラティス1位を再現できない
      （ASDC評価で一致88/200、exact38-43/100 対 ラティス1位84-90/100）。
      基準が弱い分、ボーナスが欠けたLMの代わりもするので、この段の
      直し/壊しは上限側の参考値として読む。
  (3) ランク段（eval-asdc-stream）: プール候補（ラティス経路の列挙順=
      コスト順）を score = λ*B - 順位 で再採点。λ=0 はラティス1位そのもの
      なので基準は忠実。読み33字以上（プール段が効かない長文）にも効く。
      候補の語列はラティス辺タイリングで作る。
- 対照: 相手話者の学習文で作ったLM（個人性か、領域テンプレートか）、
  bigへの適用（無関係文の壊し）。評価文が学習文と完全一致する重複層と
  新規層も分けて出す（ASDCオペレータ文は定型が多いため）。

指標: exact / 誤（lenient不可）/ 全部かな（別枚）/ 変更・直し・壊し生件数 /
壊し2倍重み付き（直し-2*壊し）/ 三分類（three_class_shadow の classify:
高い=absent・区切り1以上・順位25以上・手数9以上、全部かな別枚）。
直し/壊しは各段のλ=0（Λ=0）との比較。

使い方:
  PYTHONPATH=/tmp/pylibs personal_lm_shadow.py prep
  # ハーネス（heavy.sh経由）で OUT/asdc_set.tsv を変換し asdc_dump.* を作る
  personal_lm_shadow.py eval [--skip-big-lattice] [--skip-three]
  # メモリ軽量版（1文ずつ流す。heavyキューが詰まったときの代替で、
  # 数値は eval 本体と同一のはず）:
  personal_lm_shadow.py eval-asdc-stream [--three]
  personal_lm_shadow.py eval-big-stream
  personal_lm_shadow.py eval-big-three-stream
  personal_lm_shadow.py eval-big-lattice-stream
出力は集計のみ（原文は出さない）。中間物は ~/workspace/tools/eval-out-personal-lm/。
"""
import collections
import glob
import json
import math
import os
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                '..', 'eval_border'))

TOOLS = os.path.expanduser('~/workspace/tools')
REPO = os.path.expanduser('~/workspace/projects/necookey-hark')
OUT = os.path.join(TOOLS, 'eval-out-personal-lm')
ASDC_TEXT = os.path.join(TOOLS, 'corpus/asdc/data/main/dialog/text')
SPEAKERS = ('operator_1', 'operator_2')
TRAIN_N, TEST_N = 300, 100
POOL_LAMBDAS = (0.0, 0.1, 0.25, 0.5, 1.0, 2.0, 4.0)
LAT_LAMBDAS = (0.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0)
# ランク段: score = λ*B - プール順位。λ=0 はラティス1位。
RANK_LAMBDAS = (0.0, 0.5, 1.0, 2.0, 4.0, 8.0)
T0 = time.time()


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


# ---------- ASDC 抽出と読み付け ----------

def asdc_sentences():
    """話者 -> 文リスト（対話ファイル順・発話順）。テキスト読み取りのみ。"""
    by_sp = collections.defaultdict(list)
    for path in sorted(glob.glob(os.path.join(ASDC_TEXT, '*.tsv'))):
        for line in open(path, encoding='utf-8'):
            if '\t' not in line:
                continue
            sp, txt = line.rstrip('\n').split('\t', 1)
            txt = txt.replace('│', '').replace('▁', '')
            txt = txt.replace(' ', '').replace('　', '')
            for sent in re.split(r'(?<=[。？?！!])', txt):
                if sent.strip():
                    by_sp[sp].append(sent)
    return by_sp


def kata_to_hira(s):
    return ''.join(chr(ord(c) - 0x60) if 'ァ' <= c <= 'ヶ' else c for c in s)


def make_tokenizer():
    from sudachipy import Dictionary, SplitMode
    return Dictionary(dict='core').tokenizer(), SplitMode


def reading_of(tok, SplitMode, sent):
    """sudachi読み（カタカナ->ひらがな）。数字・英字・記号は表層のまま。"""
    out = []
    for m in tok.tokenize(sent, SplitMode.C):
        surf = m.surface()
        if re.search(r'[0-9]', surf):
            # 数字は打鍵のまま、後続の単位漢字だけかなに（2万->2まん、1人->1にん）
            out.append(surf.replace('万', 'まん').replace('千', 'せん')
                       .replace('人', 'にん'))
        elif re.search(r'[A-Za-z]', surf) or \
                not re.search(r'[ぁ-ゖァ-ヺ一-鿿々]', surf):
            out.append(surf)
        else:
            out.append(kata_to_hira(m.reading_form()))
    return ''.join(out)


def sudachi_words(tok, SplitMode, sent):
    return [m.surface() for m in tok.tokenize(sent, SplitMode.C)]


def cmd_prep():
    os.makedirs(OUT, exist_ok=True)
    by_sp = asdc_sentences()
    for sp in sorted(by_sp):
        log(f'話者 {sp}: {len(by_sp[sp])}文')
    tok, SplitMode = make_tokenizer()
    rows = []       # set tsv 行
    meta = {}       # id -> dict
    for si, sp in enumerate(SPEAKERS, 1):
        sents = by_sp[sp]
        train, test = sents[:TRAIN_N], sents[TRAIN_N:TRAIN_N + TEST_N]
        train_set = set(train)
        for split, part in (('train', train), ('test', test)):
            for i, sent in enumerate(part):
                rid = f'a{si}{"tr" if split == "train" else "te"}{i:03d}'
                reading = reading_of(tok, SplitMode, sent)
                rows.append((rid, 'asdc', '', reading, sent))
                meta[rid] = dict(speaker=sp, split=split, gold=sent,
                                 reading=reading,
                                 dup_in_train=sent in train_set
                                 if split == 'test' else None,
                                 sudachi=sudachi_words(tok, SplitMode, sent))
        log(f'{sp}: train{len(train)}（異なり{len(train_set)}） '
            f'test{len(test)}（異なり{len(set(test))}、'
            f'学習文と完全一致{sum(s in train_set for s in test)}）')
    with open(os.path.join(OUT, 'asdc_set.tsv'), 'w', encoding='utf-8') as fh:
        for r in rows:
            fh.write('\t'.join(r) + '\n')
    with open(os.path.join(OUT, 'asdc_meta.json'), 'w', encoding='utf-8') as fh:
        json.dump(meta, fh, ensure_ascii=False)
    log(f'書き出し {OUT}/asdc_set.tsv {len(rows)}行, asdc_meta.json')


# ---------- ダンプ読み込み ----------

def load_pool_dump(prefix):
    """id -> dict(final, lattice_top, rank, cands=[(h57, surf, tokens)])"""
    d = {}
    for line in open(prefix + '.pool.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 7:
            continue
        d[f[0]] = dict(final=f[6], lattice_top=f[5], rank=int(f[3]),
                       cands=[])
    for line in open(prefix + '.scores.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 6 or f[0] not in d:
            continue
        d[f[0]]['cands'].append((float(f[3]), f[2], f[4].split('/')))
    return d


def load_segments_draft(prefix):
    draft = collections.defaultdict(list)
    for line in open(prefix + '.segments.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 12:
            continue
        if f[6] == '0':
            draft[f[0]].append((int(f[1]), int(f[2]), f[4]))
    return {i: sorted(set(v)) for i, v in draft.items()}


def stream_lattice(prefix):
    """(id, edges, conn, bos) を id 順に流す。edges=[(s,e,surf,cost,l,r)]、
    conn={(r,l):cost}、bos=(l,r)。lattice/conn とも id 順前提。"""
    def grouped(path):
        cur, buf = None, []
        for line in open(path, encoding='utf-8'):
            f = line.rstrip('\n').split('\t')
            if f[0] == 'id':
                continue
            if cur is not None and f[0] != cur:
                yield cur, buf
                buf = []
            cur = f[0]
            buf.append(f)
        if cur is not None:
            yield cur, buf

    # lattice/conn は同じ id 列順で書かれる（辞書順とは限らない）。
    # 文字列比較で進めると train/test のような順序でずれるため、一致まで進める。
    conn_iter = grouped(prefix + '.conn.tsv')
    conn_id, conn_rows = next(conn_iter, (None, []))
    for rid, rows in grouped(prefix + '.lattice.tsv'):
        while conn_id is not None and conn_id != rid:
            conn_id, conn_rows = next(conn_iter, (None, []))
        conn = {}
        if conn_id == rid:
            for f in conn_rows:
                if len(f) >= 4:
                    conn[(int(f[1]), int(f[2]))] = int(f[3])
        edges, bos = [], (0, 0)
        for f in rows:
            if len(f) < 11:
                continue
            if f[9] == 'BOS':
                bos = (int(f[6]), int(f[7]))
                continue
            if f[9] == 'EOS':
                continue
            edges.append((int(f[1]), int(f[2]), f[4], int(f[5]),
                          int(f[6]), int(f[7])))
        yield rid, edges, conn, bos


def prune_edges(edges, n):
    """(s,e,surf)最小コスト -> スパンごと低コスト6表記 -> 開始位置ごと60辺。"""
    best = {}
    for s, e, surf, cost, l, r in edges:
        if not (0 <= s < e <= n):
            continue
        key = (s, e, surf)
        old = best.get(key)
        if old is None or cost < old[3]:
            best[key] = (s, e, surf, cost, l, r)
    by_span = collections.defaultdict(list)
    for v in best.values():
        by_span[(v[0], v[1])].append(v)
    kept = []
    for v in by_span.values():
        kept.extend(sorted(v, key=lambda x: x[3])[:6])
    by_start = collections.defaultdict(list)
    for v in kept:
        by_start[v[0]].append(v)
    out = {}
    for s, v in by_start.items():
        out[s] = sorted(v, key=lambda x: x[3])[:60]
    return out


# ---------- 個人LM ----------

class PersonalLM:
    def __init__(self, word_seqs):
        self.c2 = collections.Counter()
        self.c3 = collections.Counter()
        self.tokens = 0
        for ws in word_seqs:
            self.tokens += len(ws)
            for i in range(len(ws) - 1):
                self.c2[(ws[i], ws[i + 1])] += 1
            for i in range(len(ws) - 2):
                self.c3[(ws[i], ws[i + 1], ws[i + 2])] += 1
        self.b2 = {k: math.log1p(v) for k, v in self.c2.items()}
        self.b3 = {k: math.log1p(v) for k, v in self.c3.items()}
        self.second = {k[1] for k in self.c2}

    def bonus_seq(self, ws):
        b = 0.0
        b2, b3 = self.b2, self.b3
        for i in range(len(ws) - 1):
            b += b2.get((ws[i], ws[i + 1]), 0.0)
        for i in range(len(ws) - 2):
            b += b3.get((ws[i], ws[i + 1], ws[i + 2]), 0.0)
        return b

    def coverage(self, word_seqs):
        """正解語列の2語並びのうち学習で見た割合（件数と型）。"""
        tot = hit = 0
        types, type_hit = set(), set()
        for ws in word_seqs:
            for i in range(len(ws) - 1):
                k = (ws[i], ws[i + 1])
                tot += 1
                types.add(k)
                if k in self.c2:
                    hit += 1
                    type_hit.add(k)
        return hit, tot, len(type_hit), len(types)


def gold_tiling(reading, gold, edges):
    """正解表記をラティス辺で最小コストにタイリング。作れなければNone。"""
    from ev2 import nfkc
    n = len(reading)
    target = nfkc(gold)
    by_start = collections.defaultdict(list)
    seen = {}
    for s, e, surf, cost, l, r in edges:
        if 0 <= s < e <= n:
            key = (s, e, surf)
            if key not in seen or cost < seen[key]:
                seen[key] = cost
    for (s, e, surf), cost in seen.items():
        by_start[s].append((e, surf, cost))
    INF = float('inf')
    dist = {(0, 0): 0}
    back = {}
    for pos in range(n + 1):
        for (p, g), d in list(dist.items()):
            if p != pos or d == INF:
                continue
            for e, surf, c in by_start.get(p, []):
                ns = nfkc(surf)
                if target.startswith(ns, g):
                    st = (e, g + len(ns))
                    if d + c < dist.get(st, INF):
                        dist[st] = d + c
                        back[st] = ((p, g), surf)
    end = (n, len(target))
    if end not in dist:
        return None
    words, st = [], end
    while st != (0, 0):
        prev, surf = back[st]
        words.append(surf)
        st = prev
    return words[::-1]


# ---------- ラティス段DP ----------

def lattice_top(reading, edges_by_start, conn, bos, lm, lam, beam=64,
                conn_missing=0):
    """コスト - Λ*B 最小の経路表記。状態=(前々語,前語,前辺r)。"""
    n = len(reading)
    # pos -> {(prev2, prev1, r): (score, surf_tuple)}
    states = {0: {(None, None, bos[1]): (0.0, ())}}
    b2 = lm.b2 if lm else {}
    b3 = lm.b3 if lm else {}
    second = lm.second if lm else set()
    for pos in range(n):
        cur = states.get(pos)
        if not cur:
            continue
        if len(cur) > beam:
            cur = dict(sorted(cur.items(), key=lambda kv: kv[1][0])[:beam])
            states[pos] = cur
        for e, surf, cost, l, r in [(v[1], v[2], v[3], v[4], v[5])
                                    for v in edges_by_start.get(pos, [])]:
            bonus_possible = lam and surf in second
            for (p2, p1, pr), (score, path) in cur.items():
                v = score + cost + conn.get((pr, l), conn_missing)
                if bonus_possible and p1 is not None:
                    b = b2.get((p1, surf), 0.0)
                    if p2 is not None:
                        b += b3.get((p2, p1, surf), 0.0)
                    v -= lam * b
                key = (p1, surf, r)
                slot = states.setdefault(e, {})
                old = slot.get(key)
                if old is None or v < old[0]:
                    slot[key] = (v, path + (surf,))
    end = states.get(n)
    if not end:
        return None
    return ''.join(min(end.values(), key=lambda x: x[0])[1])


# ---------- 指標 ----------

def metrics(rows, outs, base_outs):
    """rows: id->exp(list)。直し/壊しは base_outs との比較（lenient判定）。"""
    from lattice_teacher_shadow import is_exact, is_lenient
    from minimal_pairs import kana_kind
    m = dict(n=len(rows), exact=0, err=0, allkana=0, changed=0,
             fix=0, brk=0)
    for i, exp in rows.items():
        o = outs[i]
        if is_exact(o, exp):
            m['exact'] += 1
        elif not is_lenient(o, exp):
            m['err'] += 1
        if kana_kind(o, exp) == 'all':
            m['allkana'] += 1
        if base_outs is not None and o != base_outs[i]:
            m['changed'] += 1
            bok = is_lenient(base_outs[i], exp)
            ook = is_lenient(o, exp)
            if ook and not bok:
                m['fix'] += 1
            elif bok and not ook:
                m['brk'] += 1
    m['weighted'] = m['fix'] - 2 * m['brk']
    return m


def fmt_m(label, m):
    return (f"{label}: exact{m['exact']}/{m['n']} 誤{m['err']} "
            f"全部かな{m['allkana']} | 変更{m['changed']} "
            f"直し{m['fix']}/壊し{m['brk']} 重み付き{m['weighted']:+d}")


def three_class_counts(classifier, outs):
    rows = classifier.rows(outs)
    c = collections.Counter(r['main'] for r in rows)
    return dict(exact=c['exact'], 許容=c['許容'], 安い=c['安い'],
                高い=c['高い'], 全部かな=c['全部かな'])


# ---------- 評価本体 ----------

def cmd_eval(argv):
    skip_big_lat = '--skip-big-lattice' in argv
    skip_big = '--skip-big' in argv
    skip_three = '--skip-three' in argv
    meta = json.load(open(os.path.join(OUT, 'asdc_meta.json'),
                          encoding='utf-8'))
    asdc_prefix = os.path.join(OUT, 'asdc_dump')
    pool = load_pool_dump(asdc_prefix)
    draft = load_segments_draft(asdc_prefix)
    # 同じ読みの2回目は scores/segments が書かれない（変換キャッシュ）。
    # 同一読みの候補列・draftは同一なので読みで補完する。
    cand_by_reading = {}
    draft_by_reading = {}
    for rid, info in meta.items():
        if pool.get(rid, {}).get('cands'):
            cand_by_reading.setdefault(info['reading'], pool[rid]['cands'])
        if draft.get(rid):
            draft_by_reading.setdefault(info['reading'], draft[rid])
    filled = 0
    for rid, info in meta.items():
        if rid in pool and not pool[rid]['cands'] \
                and info['reading'] in cand_by_reading:
            pool[rid]['cands'] = cand_by_reading[info['reading']]
            filled += 1
        if not draft.get(rid) and info['reading'] in draft_by_reading:
            draft[rid] = draft_by_reading[info['reading']]
    log(f'ASDCダンプ読み込み {len(pool)}件、同一読みで候補補完{filled}件')

    # 学習文の正解タイリング（語列）と評価文ラティスを1パスで取る
    train_words = {sp: [] for sp in SPEAKERS}
    train_tile_fail = collections.Counter()
    test_words_gold = {}
    test_lat = {}   # id -> (edges_by_start, conn, bos, edges_dict)
    for rid, edges, conn, bos in stream_lattice(asdc_prefix):
        info = meta.get(rid)
        if info is None:
            continue
        words = gold_tiling(info['reading'], info['gold'], edges)
        if info['split'] == 'train':
            if words is None:
                train_tile_fail[info['speaker']] += 1
                words = info['sudachi']
            train_words[info['speaker']].append(words)
        else:
            test_words_gold[rid] = words  # Noneなら正解経路なし
            n = len(info['reading'])
            edges_dict = {}
            for s, e, surf, cost, l, r in edges:
                if 0 <= s < e <= n:
                    k = (s, e, surf)
                    if k not in edges_dict or cost < edges_dict[k]:
                        edges_dict[k] = cost
            test_lat[rid] = (prune_edges(edges, n), conn, bos, edges_dict)
    log(f'学習タイリング失敗（sudachi代替）: {dict(train_tile_fail)}')
    lms = {sp: PersonalLM(train_words[sp]) for sp in SPEAKERS}
    lms['pooled'] = PersonalLM(train_words[SPEAKERS[0]] +
                               train_words[SPEAKERS[1]])
    for sp, lm in lms.items():
        log(f'LM {sp}: 語{lm.tokens} 2語型{len(lm.c2)} 3語型{len(lm.c3)}')

    summary = {}

    # ---- ASDC評価 ----
    for sp in SPEAKERS:
        other = SPEAKERS[1] if sp == SPEAKERS[0] else SPEAKERS[0]
        ids = [i for i, v in meta.items()
               if v['speaker'] == sp and v['split'] == 'test']
        ids.sort()
        rows = {i: [meta[i]['gold']] for i in ids}
        dup_ids = [i for i in ids if meta[i]['dup_in_train']]
        novel_ids = [i for i in ids if not meta[i]['dup_in_train']]
        gold_in_pool = sum(pool[i]['rank'] >= 0 for i in ids)
        gold_tileable = sum(test_words_gold[i] is not None for i in ids)
        print(f'\n== ASDC {sp} 評価{len(ids)}文 '
              f'(学習文と完全一致{len(dup_ids)} / 新規{len(novel_ids)})')
        print(f'   正解がプール内 {gold_in_pool}/{len(ids)}、'
              f'ラティスでタイリング可 {gold_tileable}/{len(ids)}、'
              f'プール候補あり（読み32字以下）'
              f'{sum(bool(pool[i]["cands"]) for i in ids)}/{len(ids)}')
        for lm_name in (sp, other):
            gw = [test_words_gold[i] for i in ids
                  if test_words_gold[i] is not None]
            hit, tot, th, tt = lms[lm_name].coverage(gw)
            print(f'   正解2語並び被覆 LM={lm_name}: 件数{hit}/{tot} '
                  f'({hit / max(1, tot):.1%}) 型{th}/{tt}')
        final_outs = {i: pool[i]['final'] for i in ids}
        print(fmt_m('現行final', metrics(rows, final_outs, None)))
        summary[f'asdc_{sp}_final'] = metrics(rows, final_outs, None)

        # 三分類用Classifier（ASDC）
        classifier = None
        if not skip_three:
            from chip_cost_shadow import ChipCost
            from three_class_shadow import Classifier
            items = {}
            for i in ids:
                items[i] = dict(
                    row=dict(reading=meta[i]['reading'], exp=rows[i],
                             pair=None),
                    pool=dict(final=pool[i]['final'], rank=pool[i]['rank']),
                    draft=draft.get(i, []),
                    cc=ChipCost(meta[i]['reading'], test_lat[i][3]))
            classifier = Classifier(sp, items)
            print('   三分類 final:', three_class_counts(classifier,
                                                         final_outs))

        for lm_name, tag in ((sp, '自分'), (other, '相手')):
            lm = lms[lm_name]
            # プール段
            cand_bonus = {i: [(sc, surf, lm.bonus_seq(toks))
                               for sc, surf, toks in pool[i]['cands']]
                          for i in ids}
            base = None
            for lam in POOL_LAMBDAS:
                outs = {}
                for i in ids:
                    if cand_bonus[i]:
                        outs[i] = max(cand_bonus[i],
                                      key=lambda x: x[0] + lam * x[2])[1]
                    else:
                        outs[i] = pool[i]['final']
                if lam == 0.0:
                    base = outs
                m = metrics(rows, outs, base)
                line = fmt_m(f'プール段 LM={tag} λ={lam}', m)
                if classifier is not None and lam in (0.0, 0.5, 1.0):
                    line += f" 三分類{three_class_counts(classifier, outs)}"
                print(line)
                summary[f'asdc_{sp}_pool_{tag}_{lam}'] = m
                if lam in (0.5, 1.0) and tag == '自分':
                    for sub, sub_ids in (('重複層', dup_ids),
                                         ('新規層', novel_ids)):
                        sub_rows = {i: rows[i] for i in sub_ids}
                        print('   ' + fmt_m(
                            f'プール段 λ={lam} {sub}',
                            metrics(sub_rows, outs, base)))
            # ラティス段
            base = None
            for lam in LAT_LAMBDAS:
                outs = {}
                for i in ids:
                    ebs, conn, bos, _ = test_lat[i]
                    o = lattice_top(meta[i]['reading'], ebs, conn, bos,
                                    lm, lam)
                    outs[i] = o if o is not None else pool[i]['lattice_top']
                if lam == 0.0:
                    base = outs
                m = metrics(rows, outs, base)
                line = fmt_m(f'ラティス段 LM={tag} Λ={lam:g}', m)
                if classifier is not None and lam in (0.0, 1000.0):
                    line += f" 三分類{three_class_counts(classifier, outs)}"
                print(line)
                summary[f'asdc_{sp}_lat_{tag}_{lam:g}'] = m
                if lam == 1000.0 and tag == '自分':
                    for sub, sub_ids in (('重複層', dup_ids),
                                         ('新規層', novel_ids)):
                        sub_rows = {i: rows[i] for i in sub_ids}
                        print('   ' + fmt_m(
                            f'ラティス段 Λ=1000 {sub}',
                            metrics(sub_rows, outs, base)))
        # sudachi語単位の感度（プール段、自分LM、候補を再分割）
        if '--skip-sudachi' in argv:
            continue
        try:
            tok, SplitMode = make_tokenizer()
            lm_s = PersonalLM([meta[i]['sudachi'] for i in meta
                               if meta[i]['speaker'] == sp
                               and meta[i]['split'] == 'train'])
            cand_bonus = {}
            for i in ids:
                lst = []
                for sc, surf, toks in pool[i]['cands']:
                    lst.append((sc, surf, lm_s.bonus_seq(
                        sudachi_words(tok, SplitMode, surf))))
                cand_bonus[i] = lst
            base = None
            for lam in (0.0, 0.5, 1.0, 2.0):
                outs = {i: (max(cand_bonus[i],
                                key=lambda x: x[0] + lam * x[2])[1]
                            if cand_bonus[i] else pool[i]['final'])
                        for i in ids}
                if lam == 0.0:
                    base = outs
                print(fmt_m(f'プール段 sudachi語 λ={lam}',
                            metrics(rows, outs, base)))
        except Exception as ex:  # sudachi無し環境では感度を落とす
            log(f'sudachi感度を省略: {ex}')

    if skip_big:
        with open(os.path.join(OUT, 'summary_asdc.json'), 'w',
                  encoding='utf-8') as fh:
            json.dump(summary, fh, ensure_ascii=False, indent=1)
        log('ASDCのみ完了（--skip-big）')
        return

    # ---- big4000（無関係文）----
    from lattice_teacher_shadow import load_rows
    big_rows_full = load_rows('big')
    big_rows = {i: r['exp'] for i, r in big_rows_full.items()}
    big_prefix = os.path.join(TOOLS, 'eval-out7/big_enum256_pool200')
    big_pool = load_pool_dump(big_prefix)
    cand_by_reading = {}
    for i, r in big_rows_full.items():
        if big_pool.get(i, {}).get('cands'):
            cand_by_reading.setdefault(r['reading'], big_pool[i]['cands'])
    for i, r in big_rows_full.items():
        if i in big_pool and not big_pool[i]['cands'] \
                and r['reading'] in cand_by_reading:
            big_pool[i]['cands'] = cand_by_reading[r['reading']]
    print(f'\n== big4000（無関係文、最小対は不使用）')
    final_outs = {i: big_pool[i]['final'] for i in big_rows}
    print(fmt_m('現行final', metrics(big_rows, final_outs, None)))
    summary['big_final'] = metrics(big_rows, final_outs, None)

    big_classifier = None
    if not skip_three:
        from chip_cost_shadow import load_items
        from three_class_shadow import Classifier
        items = load_items('big')
        # Classifierは row['pair'] を読む
        for it in items.values():
            it['row'].setdefault('pair', None)
        big_classifier = Classifier('big', items)
        print('   三分類 final:',
              three_class_counts(big_classifier, final_outs))

    for lm_name in SPEAKERS + ('pooled',):
        lm = lms[lm_name]
        cand_bonus = {i: [(sc, surf, lm.bonus_seq(toks))
                           for sc, surf, toks in big_pool[i]['cands']]
                      for i in big_rows}
        base = None
        for lam in POOL_LAMBDAS:
            outs = {i: (max(cand_bonus[i],
                            key=lambda x: x[0] + lam * x[2])[1]
                        if cand_bonus[i] else big_pool[i]['final'])
                    for i in big_rows}
            if lam == 0.0:
                base = outs
            m = metrics(big_rows, outs, base)
            line = fmt_m(f'big プール段 LM={lm_name} λ={lam}', m)
            if big_classifier is not None and lam in (0.0, 0.5, 1.0) \
                    and lm_name == 'pooled':
                line += f" 三分類{three_class_counts(big_classifier, outs)}"
            print(line)
            summary[f'big_pool_{lm_name}_{lam}'] = m
    log('bigプール段完了')

    if not skip_big_lat:
        # ラティス段は pooled LM（学習600文、壊し側に厳しい）で全bigを流す
        lm = lms['pooled']
        outs_by_lam = {lam: {} for lam in LAT_LAMBDAS}
        done = 0
        for rid, edges, conn, bos in stream_lattice(big_prefix):
            if rid not in big_rows:
                continue
            reading = big_rows_full[rid]['reading']
            ebs = prune_edges(edges, len(reading))
            for lam in LAT_LAMBDAS:
                o = lattice_top(reading, ebs, conn, bos, lm, lam)
                outs_by_lam[lam][rid] = o if o is not None \
                    else big_pool[rid]['lattice_top']
            done += 1
            if done % 1000 == 0:
                log(f'bigラティス段 {done}/4000')
        base = outs_by_lam[0.0]
        for lam in LAT_LAMBDAS:
            m = metrics(big_rows, outs_by_lam[lam], base)
            line = fmt_m(f'big ラティス段 LM=pooled Λ={lam:g}', m)
            if big_classifier is not None and lam in (0.0, 1000.0):
                line += (' 三分類' + str(three_class_counts(
                    big_classifier, outs_by_lam[lam])))
            print(line)
            summary[f'big_lat_pooled_{lam:g}'] = m

    with open(os.path.join(OUT, 'summary.json'), 'w', encoding='utf-8') as fh:
        json.dump(summary, fh, ensure_ascii=False, indent=1)
    log(f'完了 summary={OUT}/summary.json')


def cmd_eval_asdc_stream():
    """ASDCのみ・メモリ軽量版（三分類とbigは eval 本体）。
    ラティスを2回流し、保持するのは学習語列と評価出力だけ。"""
    meta = json.load(open(os.path.join(OUT, 'asdc_meta.json'),
                          encoding='utf-8'))
    prefix = os.path.join(OUT, 'asdc_dump')
    test = {i: v for i, v in meta.items() if v['split'] == 'test'}
    final, rank, lat_top = {}, {}, {}
    for line in open(prefix + '.pool.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] in test:
            final[f[0]], rank[f[0]], lat_top[f[0]] = f[6], int(f[3]), f[5]
    cands = collections.defaultdict(list)
    for line in open(prefix + '.scores.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] in test and len(f) >= 6:
            cands[f[0]].append((float(f[3]), f[2], f[4].split('/')))
    poollist = {}
    for line in open(prefix + '.poollist.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] in test and len(f) >= 2:
            poollist[f[0]] = f[1].split('\x1f')
    # 1周目: 学習文の正解タイリングと評価文の正解語列（被覆用）
    train_words = {sp: [] for sp in SPEAKERS}
    tile_fail = collections.Counter()
    gold_words = {}
    for rid, edges, conn, bos in stream_lattice(prefix):
        info = meta.get(rid)
        if info is None:
            continue
        words = gold_tiling(info['reading'], info['gold'], edges)
        if info['split'] == 'train':
            if words is None:
                tile_fail[info['speaker']] += 1
                words = info['sudachi']
            train_words[info['speaker']].append(words)
        else:
            gold_words[rid] = words
    log(f'学習タイリング失敗（sudachi代替）: {dict(tile_fail)}')
    lms = {sp: PersonalLM(train_words[sp]) for sp in SPEAKERS}
    for sp, lm in lms.items():
        log(f'LM {sp}: 語{lm.tokens} 2語型{len(lm.c2)} 3語型{len(lm.c3)}')
    # 2周目: 評価文ラティス段（自分/相手 × Λ掃引）を流しながら解く
    lat_outs = {}  # (speaker, tag, lam) -> {id: out}
    rank_outs = {}
    three_items = {} if '--three' in sys.argv else None
    draft = load_segments_draft(prefix) if three_items is not None else {}
    for rid, edges, conn, bos in stream_lattice(prefix):
        info = meta.get(rid)
        if info is None or info['split'] != 'test':
            continue
        sp = info['speaker']
        other = SPEAKERS[1] if sp == SPEAKERS[0] else SPEAKERS[0]
        if three_items is not None:
            from chip_cost_shadow import ChipCost
            n = len(info['reading'])
            edges_dict = {}
            for s, e, surf, cost, l, r in edges:
                if 0 <= s < e <= n:
                    k = (s, e, surf)
                    if k not in edges_dict or cost < edges_dict[k]:
                        edges_dict[k] = cost
            three_items[rid] = dict(
                row=dict(reading=info['reading'], exp=[info['gold']],
                         pair=None),
                pool=dict(final=final[rid], rank=rank[rid]),
                draft=draft.get(rid, []),
                cc=ChipCost(info['reading'], edges_dict))
        ebs = prune_edges(edges, len(info['reading']))
        for lm_name, tag in ((sp, '自分'), (other, '相手')):
            for lam in LAT_LAMBDAS:
                o = lattice_top(info['reading'], ebs, conn, bos,
                                lms[lm_name], lam)
                lat_outs.setdefault((sp, tag, lam), {})[rid] = \
                    o if o is not None else lat_top[rid]
        # ランク段: 候補表記を辺タイリングしてボーナスを付ける
        cand_words = []
        for surf in poollist.get(rid, []):
            words = gold_tiling(info['reading'], surf, edges)
            cand_words.append((surf, words if words is not None else [surf]))
        for lm_name, tag in ((sp, '自分'), (other, '相手')):
            lm = lms[lm_name]
            scored = [(surf, lm.bonus_seq(words))
                      for surf, words in cand_words]
            for lam in RANK_LAMBDAS:
                if scored:
                    best = max(range(len(scored)),
                               key=lambda k: lam * scored[k][1] - k)
                    rank_outs.setdefault((sp, tag, lam), {})[rid] = \
                        scored[best][0]
                else:
                    rank_outs.setdefault((sp, tag, lam), {})[rid] = \
                        lat_top[rid]
    summary = {}
    three_outs_all = {}
    for sp in SPEAKERS:
        other = SPEAKERS[1] if sp == SPEAKERS[0] else SPEAKERS[0]
        ids = sorted(i for i, v in test.items() if v['speaker'] == sp)
        rows = {i: [test[i]['gold']] for i in ids}
        dup = [i for i in ids if test[i]['dup_in_train']]
        novel = [i for i in ids if not test[i]['dup_in_train']]
        print(f'\n== ASDC {sp} 評価{len(ids)}文 '
              f'(学習文と完全一致{len(dup)} / 新規{len(novel)})')
        print(f'   正解がプール内 {sum(rank[i] >= 0 for i in ids)}/{len(ids)}、'
              f'ラティスでタイリング可 '
              f'{sum(gold_words[i] is not None for i in ids)}/{len(ids)}、'
              f'プール候補あり {sum(bool(cands[i]) for i in ids)}/{len(ids)}')
        for lm_name in (sp, other):
            gw = [gold_words[i] for i in ids if gold_words[i] is not None]
            hit, tot, th, tt = lms[lm_name].coverage(gw)
            print(f'   正解2語並び被覆 LM={lm_name}: 件数{hit}/{tot} '
                  f'({hit / max(1, tot):.1%}) 型{th}/{tt}')
        print(fmt_m('現行final',
                    metrics(rows, {i: final[i] for i in ids}, None)))
        summary[f'asdc_{sp}_final'] = metrics(
            rows, {i: final[i] for i in ids}, None)
        three_outs = {'final': {i: final[i] for i in ids}}
        three_outs_all[sp] = three_outs
        for lm_name, tag in ((sp, '自分'), (other, '相手')):
            lm = lms[lm_name]
            cb = {i: [(sc, s, lm.bonus_seq(t)) for sc, s, t in cands[i]]
                  for i in ids}
            base = None
            for lam in POOL_LAMBDAS:
                outs = {i: (max(cb[i], key=lambda x: x[0] + lam * x[2])[1]
                            if cb[i] else final[i]) for i in ids}
                if lam == 0.0:
                    base = outs
                m = metrics(rows, outs, base)
                print(fmt_m(f'プール段 LM={tag} λ={lam}', m))
                summary[f'asdc_{sp}_pool_{tag}_{lam}'] = m
                if tag == '自分' and lam in (0.25, 0.5):
                    three_outs[f'プール自分λ={lam}'] = outs
                if lam in (0.5, 1.0) and tag == '自分':
                    for sub, sub_ids in (('重複層', dup), ('新規層', novel)):
                        print('   ' + fmt_m(
                            f'プール段 λ={lam} {sub}',
                            metrics({i: rows[i] for i in sub_ids},
                                    outs, base)))
            base = lat_outs[(sp, tag, 0.0)]
            for lam in LAT_LAMBDAS:
                outs = lat_outs[(sp, tag, lam)]
                m = metrics(rows, outs, base)
                print(fmt_m(f'ラティス段 LM={tag} Λ={lam:g}', m))
                summary[f'asdc_{sp}_lat_{tag}_{lam:g}'] = m
                if lam == 1000.0 and tag == '自分':
                    for sub, sub_ids in (('重複層', dup), ('新規層', novel)):
                        print('   ' + fmt_m(
                            f'ラティス段 Λ=1000 {sub}',
                            metrics({i: rows[i] for i in sub_ids},
                                    outs, base)))
            base = rank_outs[(sp, tag, 0.0)]
            for lam in RANK_LAMBDAS:
                outs = rank_outs[(sp, tag, lam)]
                m = metrics(rows, outs, base)
                print(fmt_m(f'ランク段 LM={tag} λ={lam}', m))
                summary[f'asdc_{sp}_rank_{tag}_{lam}'] = m
                if lam in (0.0, 0.5, 1.0, 2.0):
                    three_outs[f'ランク{tag}λ={lam}'] = outs
                if lam in (1.0, 2.0) and tag == '自分':
                    for sub, sub_ids in (('重複層', dup), ('新規層', novel)):
                        print('   ' + fmt_m(
                            f'ランク段 λ={lam} {sub}',
                            metrics({i: rows[i] for i in sub_ids},
                                    outs, base)))
                    long_ids = [i for i in ids if not cands[i]]
                    short_ids = [i for i in ids if cands[i]]
                    for sub, sub_ids in (('長文層', long_ids),
                                         ('短文層', short_ids)):
                        print('   ' + fmt_m(
                            f'ランク段 λ={lam} {sub}',
                            metrics({i: rows[i] for i in sub_ids},
                                    outs, base)))
    if three_items is not None:
        from three_class_shadow import Classifier
        for sp in SPEAKERS:
            ids = sorted(i for i, v in test.items()
                         if v['speaker'] == sp)
            clf = Classifier(sp, {i: three_items[i] for i in ids})
            print(f'\n== ASDC {sp} 三分類（高い=absent/区切り1+/順位25+/手数9+、'
                  f'全部かな別枚）')
            for label, outs in three_outs_all[sp].items():
                counts = three_class_counts(clf, outs)
                print(f'   {label}: {counts}')
                summary[f'asdc_{sp}_three_{label}'] = counts
    with open(os.path.join(OUT, 'summary_asdc_stream.json'), 'w',
              encoding='utf-8') as fh:
        json.dump(summary, fh, ensure_ascii=False, indent=1)
    log('ASDCストリーム評価完了')


def build_lms_from_asdc():
    meta = json.load(open(os.path.join(OUT, 'asdc_meta.json'),
                          encoding='utf-8'))
    prefix = os.path.join(OUT, 'asdc_dump')
    train_words = {sp: [] for sp in SPEAKERS}
    for rid, edges, conn, bos in stream_lattice(prefix):
        info = meta.get(rid)
        if info is None or info['split'] != 'train':
            continue
        words = gold_tiling(info['reading'], info['gold'], edges)
        train_words[info['speaker']].append(
            words if words is not None else info['sudachi'])
    lms = {sp: PersonalLM(train_words[sp]) for sp in SPEAKERS}
    lms['pooled'] = PersonalLM(train_words[SPEAKERS[0]] +
                               train_words[SPEAKERS[1]])
    return lms


def cmd_eval_big_stream():
    """big4000プール段のみ・メモリ軽量版（三分類とラティス段は eval 本体）。
    bigの読みは5-32字なので全件プール候補がある。"""
    from lattice_teacher_shadow import load_rows
    lms = build_lms_from_asdc()
    for sp, lm in lms.items():
        log(f'LM {sp}: 語{lm.tokens} 2語型{len(lm.c2)} 3語型{len(lm.c3)}')
    big_rows_full = load_rows('big')
    rows = {i: r['exp'] for i, r in big_rows_full.items()}
    prefix = os.path.join(TOOLS, 'eval-out7/big_enum256_pool200')
    final = {}
    for line in open(prefix + '.pool.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] in rows and len(f) >= 7:
            final[f[0]] = f[6]
    print('\n== big4000（無関係文、最小対は不使用）')
    print(fmt_m('現行final', metrics(rows, final, None)))
    outs = {(name, lam): {} for name in lms for lam in POOL_LAMBDAS}
    cur, buf = None, []

    def flush(rid, buf):
        if rid not in rows:
            return
        for name, lm in lms.items():
            scored = [(sc, surf, lm.bonus_seq(toks))
                      for sc, surf, toks in buf]
            for lam in POOL_LAMBDAS:
                outs[(name, lam)][rid] = (
                    max(scored, key=lambda x: x[0] + lam * x[2])[1]
                    if scored else final[rid])

    for line in open(prefix + '.scores.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 6:
            continue
        if cur is not None and f[0] != cur:
            flush(cur, buf)
            buf = []
        cur = f[0]
        buf.append((float(f[3]), f[2], f[4].split('/')))
    if cur is not None:
        flush(cur, buf)
    summary = {'big_final': metrics(rows, final, None)}
    for name in SPEAKERS + ('pooled',):
        base = outs[(name, 0.0)]
        for lam in POOL_LAMBDAS:
            m = metrics(rows, outs[(name, lam)], base)
            print(fmt_m(f'big プール段 LM={name} λ={lam}', m))
            summary[f'big_pool_{name}_{lam}'] = m
    with open(os.path.join(OUT, 'summary_big_stream.json'), 'w',
              encoding='utf-8') as fh:
        json.dump(summary, fh, ensure_ascii=False, indent=1)
    log('bigストリーム評価完了')


def cmd_eval_big_three_stream():
    """big4000三分類（finalとプール段pooled λ掃引の一部）を1文ずつ測る。"""
    from lattice_teacher_shadow import load_rows
    from chip_cost_shadow import ChipCost
    from three_class_shadow import Classifier
    lms = build_lms_from_asdc()
    lm = lms['pooled']
    big_rows_full = load_rows('big')
    rows = {i: r['exp'] for i, r in big_rows_full.items()}
    prefix = os.path.join(TOOLS, 'eval-out7/big_enum256_pool200')
    final, rank = {}, {}
    for line in open(prefix + '.pool.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] in rows and len(f) >= 7:
            final[f[0]], rank[f[0]] = f[6], int(f[3])
    draft = load_segments_draft(prefix)
    lams = (0.0, 0.1, 0.25, 0.5)
    outs = {lam: {} for lam in lams}
    cur, buf = None, []

    def flush(rid, buf):
        if rid not in rows:
            return
        scored = [(sc, surf, lm.bonus_seq(toks)) for sc, surf, toks in buf]
        for lam in lams:
            outs[lam][rid] = (max(scored, key=lambda x: x[0] + lam * x[2])[1]
                              if scored else final[rid])

    for line in open(prefix + '.scores.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 6:
            continue
        if cur is not None and f[0] != cur:
            flush(cur, buf)
            buf = []
        cur = f[0]
        buf.append((float(f[3]), f[2], f[4].split('/')))
    if cur is not None:
        flush(cur, buf)
    labels = [('final', final)] + [(f'プールpooledλ={lam}', outs[lam])
                                   for lam in lams]
    totals = {label: collections.Counter() for label, _ in labels}
    done = 0
    for rid, edges, conn, bos in stream_lattice(prefix):
        if rid not in rows:
            continue
        reading = big_rows_full[rid]['reading']
        n = len(reading)
        edges_dict = {}
        for s, e, surf, cost, l, r in edges:
            if 0 <= s < e <= n:
                k = (s, e, surf)
                if k not in edges_dict or cost < edges_dict[k]:
                    edges_dict[k] = cost
        item = dict(row=dict(reading=reading, exp=rows[rid], pair=None),
                    pool=dict(final=final[rid], rank=rank[rid]),
                    draft=draft.get(rid, []),
                    cc=ChipCost(reading, edges_dict))
        clf = Classifier('big', {rid: item})
        for label, out_map in labels:
            counts = three_class_counts(clf, {rid: out_map[rid]})
            totals[label].update(counts)
        done += 1
        if done % 1000 == 0:
            log(f'big三分類 {done}/4000')
    print('\n== big4000 三分類（高い=absent/区切り1+/順位25+/手数9+、'
          '全部かな別枚）')
    summary = {}
    for label, _ in labels:
        c = totals[label]
        counts = dict(exact=c['exact'], 許容=c['許容'], 安い=c['安い'],
                      高い=c['高い'], 全部かな=c['全部かな'])
        print(f'   {label}: {counts}')
        summary[f'big_three_{label}'] = counts
    with open(os.path.join(OUT, 'summary_big_three_stream.json'), 'w',
              encoding='utf-8') as fh:
        json.dump(summary, fh, ensure_ascii=False, indent=1)
    log('big三分類ストリーム完了')


def cmd_eval_big_lattice_stream():
    """big4000ラティス段（pooled LM）を1文ずつ解く。基準コストは
    adjustedScore+接続のみで現行ラティス1位を再現しない点に注意。"""
    from lattice_teacher_shadow import load_rows
    from chip_cost_shadow import ChipCost
    from three_class_shadow import Classifier
    lms = build_lms_from_asdc()
    lm = lms['pooled']
    big_rows_full = load_rows('big')
    rows = {i: r['exp'] for i, r in big_rows_full.items()}
    prefix = os.path.join(TOOLS, 'eval-out7/big_enum256_pool200')
    final, rank, lat_top = {}, {}, {}
    for line in open(prefix + '.pool.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] in rows and len(f) >= 7:
            final[f[0]], rank[f[0]], lat_top[f[0]] = f[6], int(f[3]), f[5]
    draft = load_segments_draft(prefix)
    outs = {lam: {} for lam in LAT_LAMBDAS}
    three_lams = (0.0, 500.0, 1000.0, 2000.0)
    totals = {lam: collections.Counter() for lam in three_lams}
    agree = 0
    done = 0
    for rid, edges, conn, bos in stream_lattice(prefix):
        if rid not in rows:
            continue
        reading = big_rows_full[rid]['reading']
        ebs = prune_edges(edges, len(reading))
        for lam in LAT_LAMBDAS:
            o = lattice_top(reading, ebs, conn, bos, lm, lam)
            outs[lam][rid] = o if o is not None else lat_top[rid]
        agree += outs[0.0][rid] == lat_top[rid]
        n = len(reading)
        edges_dict = {}
        for s, e, surf, cost, l, r in edges:
            if 0 <= s < e <= n:
                k = (s, e, surf)
                if k not in edges_dict or cost < edges_dict[k]:
                    edges_dict[k] = cost
        item = dict(row=dict(reading=reading, exp=rows[rid], pair=None),
                    pool=dict(final=final[rid], rank=rank[rid]),
                    draft=draft.get(rid, []),
                    cc=ChipCost(reading, edges_dict))
        clf = Classifier('big', {rid: item})
        for lam in three_lams:
            totals[lam].update(
                three_class_counts(clf, {rid: outs[lam][rid]}))
        done += 1
        if done % 1000 == 0:
            log(f'bigラティス段 {done}/4000')
    print(f'\n== big4000 ラティス段 LM=pooled（Λ=0と現行ラティス1位の一致 '
          f'{agree}/4000）')
    summary = {}
    base = outs[0.0]
    for lam in LAT_LAMBDAS:
        m = metrics(rows, outs[lam], base)
        line = fmt_m(f'big ラティス段 Λ={lam:g}', m)
        if lam in totals:
            c = totals[lam]
            counts = dict(exact=c['exact'], 許容=c['許容'], 安い=c['安い'],
                          高い=c['高い'], 全部かな=c['全部かな'])
            line += f' 三分類{counts}'
            summary[f'big_lat_three_{lam:g}'] = counts
        print(line)
        summary[f'big_lat_pooled_{lam:g}'] = m
    with open(os.path.join(OUT, 'summary_big_lattice_stream.json'), 'w',
              encoding='utf-8') as fh:
        json.dump(summary, fh, ensure_ascii=False, indent=1)
    log('bigラティス段ストリーム完了')


def main():
    if len(sys.argv) < 2 or sys.argv[1] not in (
            'prep', 'eval', 'eval-asdc-stream', 'eval-big-stream',
            'eval-big-three-stream', 'eval-big-lattice-stream'):
        print(__doc__)
        return 2
    if sys.argv[1] == 'prep':
        cmd_prep()
    elif sys.argv[1] == 'eval-asdc-stream':
        cmd_eval_asdc_stream()
    elif sys.argv[1] == 'eval-big-stream':
        cmd_eval_big_stream()
    elif sys.argv[1] == 'eval-big-three-stream':
        cmd_eval_big_three_stream()
    elif sys.argv[1] == 'eval-big-lattice-stream':
        cmd_eval_big_lattice_stream()
    else:
        cmd_eval(sys.argv[2:])
    return 0


if __name__ == '__main__':
    sys.exit(main())
