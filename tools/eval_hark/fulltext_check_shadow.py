#!/usr/bin/env python3
"""Hark案D「送信前の全文チェック」の影評価（2026-12-29）。

既定挙動は変えない（オフライン影評価のみ、既定オフ前提、報告用80対・
端末ログ原文は使わない、集計のみ出力）。

問い: 文を句読点や10〜15字ごとに分けて変換した結果（左側は右の文を
知らない。実機の確定しながら打つ形の近似）と、全文を一度に変換した
結果を比べると、分け目の近くで誤りが多く、全文変換でその半分以上が
直るか。直るなら、勝手に直さず「ここそうかも」と提示するだけの形
（提示のみなので壊しゼロ前提）で、提示のprecision/recallが使える
水準になる閾値（確信度=コスト差マージン）を決める。

方法:
- big4000（sets/big.tsv、左文脈なし）+ 全文ラティスキャッシュ
  eval-out7/big_enum256_pool200.{lattice,conn}.tsv を文ごとに
  ストリーミング処理する（メモリ節約）。
- 分割変換: 区間[a,b)のノードだけ（終端b以下・開始a以上）に制限した
  Viterbi。区間ごとにBOS接続（conn(0,l)）とEOS接続（conn(r,0)）を
  払う＝右文脈なし・左は確定済みでも古典コストには入らない近似。
  全文変換: 同じラティス・同じコスト（adjustedScore+接続）で全文
  Viterbi。両者とも古典のみで、実機の並べ替え（リランカー/先生）
  込み表示とは別物。実機では分割側も全文側も並べ替えが入るため、
  ここで測るのは「全文を見られること自体の効果」の切り分け。
  参考として全文=pool final（並べ替え込み、eval-out14/pool200_big）
  との食い違い提示も出すが、分割側が古典のみなので並べ替えの
  利得と混ざる（confounded）と明記する。
- 分け方（主条件 punct12）: 読み15字以下は分割なし。16字以上は
  残りが15字を超える間、開始+10〜+15字の窓で句読点直後
  （、。！？!?…）に最も12字に近い位置、無ければ12字で切る
  （末尾に3字以上残す）。感度確認に fixed10/fixed12/bal
  （16-24字=2分割、25字以上=3分割、句読点±3字調整）も測る。
- 誤り区間: 出力経路と正解経路（ラティス辺+かな/カタカナ
  フォールバックで正解表記を作る最安タイリング）の共通境界で
  区切り、lenient_eqでない区間。読み位置ごとの誤り文字率を
  分け目からの距離帯（0=分け目に隣接）で出し、全文変換を対照
  （分け目が難しい場所にあるだけなら全文でも勾配が出る）と、
  分け目を+6字ずらした疑似分け目をプラセボ対照にする。
- 提示候補: 分割結果と全文結果の食い違い区間（共通境界区切り、
  NFKC差あり）。主提示は区間同士がlenient_eqでないもの
  （かな/表記ゆれの提示ノイズを除く）。lenient区間も含む全食い
  違い版は感度として併記する（区間lenientでも文単位では誤りの
  ケースがあり、recallはそちらの方が高い代わりにprecisionと
  負担が悪化する、というトレードオフを数字で出す）。ラベルは
  その区間だけ全文側に置き換えた場合の判定変化:
  fix=誤→lenient正、improve=誤のまま差分chunk減、
  break=lenient正→誤、worsen=誤のまま差分chunk増、neutral=他。
  precision_useful=(fix+improve)/提示、precision_strict=fix/提示、
  harmful=(break+worsen)/提示。recallは分割側が誤りの文／高い誤りの
  文のうち fix/improve 提示を1つ以上受けた割合。
  確信度は区間マージン（全文文脈の入口・出口接続で評価した
  分割区間コスト−全文区間コスト）と文マージン
  （分割経路を全文コストで評価した値−全文最適コスト、>=0）。
  閾値の推奨基準は事前に固定: precision_useful>=0.50 かつ
  harmful<=0.15 かつ提示負担<=1.2件/分割文 の中で recall_high 最大
  （同点は負担小）。偶数番文で選び奇数番文で評価する分割検証も出す。
  提示のみ前提では壊しは起きないが、提示を全部受け入れた場合の
  直し/壊し（壊し2倍）も上限リスクとして出す。
- 三分類: chip_cost_shadow の ChipCost/chip_class を再利用
  （高い=absent/区切り操作1以上/下段順位25以上/手数9以上、
  全部かなは kana_kind='all' で別枚）。チップは経路の文節
  グルーピング近似（本物チップ無し）。pool final だけ
  classical_tiling でタイリングし直す。

感度確認: --edge none/bos/eos で分割区間の端接続コストを外す/
片側だけにし、効果がBOS/EOS接続の人工物でないか切り分ける
（主条件は both）。
使い方: fulltext_check_shadow.py [--limit N] [--no-chip] [--edge both]
重い本実行は heavy.sh 経由。集計JSONは eval-out16/ へ。
"""
import collections
import json
import os
import re
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                '..', 'eval_border'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from ev2 import lenient_eq, nfkc
from repair_cost import diff_chunks
from minimal_pairs import kana_kind
from chunk_diff_shadow import classical_tiling

TOOLS = os.path.expanduser('~/workspace/tools')
REPO = os.path.expanduser('~/workspace/projects/necookey-hark')
LAT_PREFIX = f'{TOOLS}/eval-out7/big_enum256_pool200'
POOL_PATH = f'{TOOLS}/eval-out14/pool200_big.pool.tsv'
OUT_JSON = f'{TOOLS}/eval-out16/fulltext_check_summary.json'
PUNCT = set('、。！？!?…')
CONN_DEFAULT = 13000  # pos_calib.py と同じ既定（conn.tsv に無い対）
T0 = time.time()


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


# ---------- 入力 ----------
def load_rows():
    rows = {}
    order = []
    for line in open(f'{REPO}/tools/eval_hark/sets/big.tsv', encoding='utf-8'):
        c = line.rstrip('\n').split('\t')
        rows[c[0]] = dict(reading=c[3], exp=c[4].split('|'))
        order.append(c[0])
    return rows, order


def load_pool():
    d = {}
    for line in open(POOL_PATH, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 9:
            continue
        d[f[0]] = dict(rank=int(f[3]), lattice_top=f[5], final=f[6],
                       top_cost=int(f[8]) if f[8] else None)
    return d


def grouped(path):
    """idでグループ化して逐次返す（ファイルはid順前提）。"""
    cur_id, buf = None, []
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id':
            continue
        if f[0] != cur_id:
            if cur_id is not None:
                yield cur_id, buf
            cur_id, buf = f[0], []
        buf.append(f)
    if cur_id is not None:
        yield cur_id, buf


# ---------- Viterbi ----------
class Lattice:
    """1文分のラティス。nodes=(s,e,surf,cost,l,r)。"""

    def __init__(self, lat_rows, conn_rows, n):
        self.n = n
        best = {}
        for f in lat_rows:
            if len(f) < 11 or f[9] in ('BOS', 'EOS'):
                continue
            node = (int(f[1]), int(f[2]), f[4], int(f[5]),
                    int(f[6]), int(f[7]))
            if not (0 <= node[0] < node[1] <= n):
                continue
            key = (node[0], node[1], node[2], node[4], node[5])
            if key not in best or node[3] < best[key][3]:
                best[key] = node
        self.nodes = list(best.values())
        self.by_start = collections.defaultdict(list)
        self.edges = {}  # (s,e,surf) -> min cost（チップ計算用）
        for node in self.nodes:
            self.by_start[node[0]].append(node)
            k = (node[0], node[1], node[2])
            if k not in self.edges or node[3] < self.edges[k]:
                self.edges[k] = node[3]
        self.conn = {}
        self.conn_by_l = collections.defaultdict(list)
        for f in conn_rows:
            if len(f) < 4:
                continue
            r, l, c = int(f[1]), int(f[2]), int(f[3])
            self.conn[(r, l)] = c
            self.conn_by_l[l].append((r, c))

    def conn_cost(self, r, l):
        c = self.conn.get((r, l))
        if c is None:
            return CONN_DEFAULT
        return c

    def viterbi(self, a, b, bos=True, eos=True):
        """区間[a,b)の最安経路。戻り値 (cost, path nodes)。
        bos/eos=TrueならBOS接続 conn(0,l) / EOS接続 conn(r,0) を含む。
        Falseは区間端の接続コストなし（右文脈欠落だけの切り分け用）。"""
        # states[pos]: r -> (cost, prev_pos, prev_r, node)
        states = {a: {0: (0, None, None, None)}}
        for pos in range(a, b):
            cur = states.get(pos)
            if not cur:
                continue
            # l ごとの最良前任を先に計算（conn欠落対は既定値）
            pred = {}
            if pos == a and not bos:
                for node in self.by_start.get(pos, ()):
                    if node[1] <= b:
                        pred[node[4]] = (0, 0)
            for node in self.by_start.get(pos, ()):
                if node[1] > b or node[4] in pred:
                    continue
                l = node[4]
                present = set()
                best_c, best_r = None, None
                for r, cc in self.conn_by_l.get(l, ()):
                    present.add(r)
                    st = cur.get(r)
                    if st is not None and (best_c is None
                                           or st[0] + cc < best_c):
                        best_c, best_r = st[0] + cc, r
                for r, st in cur.items():
                    if r not in present and (best_c is None
                                             or st[0] + CONN_DEFAULT < best_c):
                        best_c, best_r = st[0] + CONN_DEFAULT, r
                pred[l] = (best_c, best_r)
            for node in self.by_start.get(pos, ()):
                if node[1] > b:
                    continue
                pc, pr = pred[node[4]]
                c = pc + node[3]
                slot = states.setdefault(node[1], {})
                old = slot.get(node[5])
                if old is None or c < old[0]:
                    slot[node[5]] = (c, pos, pr, node)
        fin = states.get(b)
        if not fin:
            return None, None
        best_r, best_c = None, None
        for r, (c, *_rest) in fin.items():
            tot = c + (self.conn_cost(r, 0) if eos else 0)
            if best_c is None or tot < best_c:
                best_c, best_r = tot, r
        path = []
        pos, r = b, best_r
        while pos > a:
            _c, prev_pos, prev_r, node = states[pos][r]
            path.append(node)
            pos, r = prev_pos, prev_r
        return best_c, path[::-1]

    def path_cost_full(self, path):
        """経路を全文コスト（BOS/EOS接続込み）で評価。"""
        total = self.conn_cost(0, path[0][4])
        prev = path[0]
        total += prev[3]
        for node in path[1:]:
            total += self.conn_cost(prev[5], node[4]) + node[3]
            prev = node
        total += self.conn_cost(prev[5], 0)
        return total

    def gold_path(self, reading, exp):
        """正解表記を作る最安タイリング。無ければ None。
        かな/カタカナフォールバック辺（8000/字、l=r=-1）を許す。"""
        target = re.sub(r'\s', '', nfkc(exp[0]))
        n = len(reading)
        # states[(pos,gpos)]: r -> (cost, prev_state, prev_r, node)
        states = {(0, 0): {0: (0, None, None, None)}}
        for pos in range(n):
            cur_states = [(g, v) for (p, g), v in states.items() if p == pos]
            if not cur_states:
                continue
            cands = []  # (e, surf_nfkc, cost, l, r)
            for node in self.by_start.get(pos, ()):
                cands.append((node[1], nfkc(node[2]), node[3],
                              node[4], node[5], node))
            for e in range(pos + 1, n + 1):
                kana = reading[pos:e]
                cands.append((e, nfkc(kana), 8000 * (e - pos), -1, -1,
                              (pos, e, kana, 8000 * (e - pos), -1, -1)))
                kata = ''.join(chr(ord(ch) + 0x60)
                               if 'ぁ' <= ch <= 'ゖ' else ch for ch in kana)
                if kata != kana:
                    cands.append((e, nfkc(kata), 8000 * (e - pos), -1, -1,
                                  (pos, e, kata, 8000 * (e - pos), -1, -1)))
            for gpos, cur in cur_states:
                for e, surf, cost, l, r, node in cands:
                    if not target.startswith(surf, gpos):
                        continue
                    best_c, best_r = None, None
                    for pr, (pc, *_x) in cur.items():
                        cc = pc + self.conn_cost(pr, l) + cost
                        if best_c is None or cc < best_c:
                            best_c, best_r = cc, pr
                    key = (e, gpos + len(surf))
                    slot = states.setdefault(key, {})
                    old = slot.get(r)
                    if old is None or best_c < old[0]:
                        slot[r] = (best_c, (pos, gpos), best_r, node)
        fin = states.get((n, len(target)))
        if not fin:
            return None
        r = min(fin, key=lambda rr: fin[rr][0])
        path = []
        state = (n, len(target))
        while state != (0, 0):
            _c, prev_state, prev_r, node = states[state][r]
            path.append(node)
            state, r = prev_state, prev_r
        return path[::-1]


# ---------- 分け方 ----------
def cuts_punct12(reading):
    n = len(reading)
    cuts, pos = [], 0
    while n - pos > 15:
        lo, hi = pos + 10, min(pos + 15, n - 3)
        cand = [c for c in range(lo, hi + 1) if reading[c - 1] in PUNCT]
        cut = min(cand, key=lambda c: (abs(c - (pos + 12)), c)) \
            if cand else min(pos + 12, n - 3)
        cuts.append(cut)
        pos = cut
    return cuts


def cuts_fixed(k):
    def f(reading):
        n = len(reading)
        cuts, pos = [], 0
        while n - pos > k + 2:
            cuts.append(pos + k)
            pos += k
        return cuts
    return f


def cuts_bal(reading):
    n = len(reading)
    if n <= 15:
        return []
    nch = 2 if n <= 24 else 3
    cuts = []
    for i in range(1, nch):
        ideal = round(n * i / nch)
        cand = [c for c in range(max(ideal - 3, 5), min(ideal + 3, n - 5) + 1)
                if reading[c - 1] in PUNCT]
        cuts.append(min(cand, key=lambda c: (abs(c - ideal), c))
                    if cand else ideal)
    return sorted(set(cuts))


SCHEMES = {
    'punct12': cuts_punct12,
    'fixed12': cuts_fixed(12),
    'fixed10': cuts_fixed(10),
    'bal': cuts_bal,
}
PRIMARY = 'punct12'


# ---------- 区間ユーティリティ ----------
def segments(path_a, path_b):
    """共通境界で区切った区間列 [(s,e,surf_a,surf_b,nodes_a,nodes_b)]。"""
    bounds_a = {0} | {x[1] for x in path_a}
    bounds_b = {0} | {x[1] for x in path_b}
    bounds = sorted(bounds_a & bounds_b)
    out = []
    for s, e in zip(bounds, bounds[1:]):
        na = [x for x in path_a if s <= x[0] and x[1] <= e]
        nb = [x for x in path_b if s <= x[0] and x[1] <= e]
        out.append((s, e, ''.join(x[2] for x in na),
                    ''.join(x[2] for x in nb), na, nb))
    return out


def error_chars(path, gold_path):
    """誤り区間（lenientでない共通境界区間）に含まれる読み位置の集合と区間列。"""
    chars, spans = set(), []
    for s, e, surf, gsurf, _na, _nb in segments(path, gold_path):
        if not lenient_eq(surf, gsurf):
            chars.update(range(s, e))
            spans.append((s, e))
    return chars, spans


def dist_bucket(i, cuts):
    if not cuts:
        return None
    d = min((c - 1 - i) if i < c else (i - c) for c in cuts)
    return 0 if d == 0 else 1 if d == 1 else 2 if d == 2 else \
        3 if d <= 4 else 5


def surf_of(path):
    return ''.join(x[2] for x in path)


def is_ok(out, exp):
    return any(lenient_eq(out, x) for x in exp)


def is_exact(out, exp):
    return nfkc(out) in {nfkc(x) for x in exp}


# ---------- 集計 ----------
class SchemeStats:
    def __init__(self):
        self.n_split = 0
        self.n_chunks = collections.Counter()
        self.chunk_len = []
        self.exact = collections.Counter()   # chunked/full（全件）
        self.err = collections.Counter()
        self.exact_split = collections.Counter()
        self.err_split = collections.Counter()
        self.fix = self.brk = 0              # 文単位 chunked->full
        self.err_chars = collections.Counter()
        self.fix_chars = 0                   # chunked誤字でfull非誤字
        self.new_err_chars = 0               # full誤字でchunked非誤字
        self.err_spans = collections.Counter()
        self.fix_spans = 0                   # chunked誤区間にfull誤字なし
        self.bucket_tot = collections.Counter()
        self.bucket_tot_placebo = collections.Counter()
        self.bucket_err = {'chunked': collections.Counter(),
                           'full': collections.Counter(),
                           'placebo': collections.Counter()}
        self.side_tot = collections.Counter()   # left/right x dist<=2
        self.side_err = collections.Counter()
        self.span_gap = collections.Counter()   # chunked誤区間の分け目距離
        self.disagree_spans = 0
        self.disagree_nonlenient = 0
        self.disagree_sent = 0


def main():
    limit = None
    use_chip = True
    edge_mode = 'both'  # both/none/bos/eos: 分割区間の端接続コスト
    argv = sys.argv[1:]
    if '--limit' in argv:
        limit = int(argv[argv.index('--limit') + 1])
    if '--no-chip' in argv:
        use_chip = False
    if '--edge' in argv:
        edge_mode = argv[argv.index('--edge') + 1]

    rows, order = load_rows()
    pool = load_pool()
    if limit:
        order = order[:limit]
    want = set(order)

    chip_mod = None
    if use_chip:
        import chip_cost_shadow as chip_mod

    stats = {name: SchemeStats() for name in SCHEMES}
    fidelity = collections.Counter()
    cost_diff = []
    gold_tileable = 0
    n_done = 0
    # 主条件の提示候補と文レコード（閾値掃引用）
    cand = []       # dict(idx, span_margin, sent_margin, label, ...)
    sent_rec = []   # 主条件・分割文のみ
    chip_counts = {k: collections.Counter()
                   for k in ('chunked', 'full', 'pool_final')}
    allkana = collections.Counter()
    high_fix = high_new = 0
    pool_ref = collections.Counter()  # 全文=pool final 参考（confounded）

    lat_iter = grouped(LAT_PREFIX + '.lattice.tsv')
    conn_iter = grouped(LAT_PREFIX + '.conn.tsv')
    lat_map = {}
    conn_map = {}

    def next_group(it, store, target):
        while target not in store:
            try:
                gid, buf = next(it)
            except StopIteration:
                return None
            store[gid] = buf
            # 通過した古いグループは捨てる（id順前提）
            for old in [k for k in store if k < target]:
                del store[old]
        return store.pop(target)

    for idx, sid in enumerate(order):
        lat_rows = next_group(lat_iter, lat_map, sid)
        conn_rows = next_group(conn_iter, conn_map, sid)
        if lat_rows is None or conn_rows is None:
            log('missing lattice/conn for', sid)
            continue
        r = rows[sid]
        reading, exp = r['reading'], r['exp']
        n = len(reading)
        lat = Lattice(lat_rows, conn_rows, n)
        full_cost, full_path = lat.viterbi(0, n)
        if full_path is None:
            log('no full path', sid)
            continue
        n_done += 1
        full_out = surf_of(full_path)
        p = pool.get(sid, {})
        if p:
            fidelity['n'] += 1
            fidelity['agree_lattice_top'] += \
                nfkc(full_out) == nfkc(p['lattice_top'])
            fidelity['agree_pool_final'] += \
                nfkc(full_out) == nfkc(p['final'])
            if p['top_cost'] is not None:
                cost_diff.append(full_cost - p['top_cost'])
        gold = lat.gold_path(reading, exp)
        if gold is not None:
            gold_tileable += 1
            full_err_chars, full_err_spans = error_chars(full_path, gold)
        else:
            full_err_chars, full_err_spans = None, None

        chunk_cache = {}

        def chunk_path(a, b):
            if (a, b) == (0, n):
                return full_cost, full_path
            if (a, b) not in chunk_cache:
                chunk_cache[(a, b)] = lat.viterbi(
                    a, b, bos=edge_mode in ('both', 'bos'),
                    eos=edge_mode in ('both', 'eos'))
            return chunk_cache[(a, b)]

        primary = None
        for name, cut_fn in SCHEMES.items():
            cuts = cut_fn(reading)
            bounds = [0] + cuts + [n]
            path = []
            ok_all = True
            for a, b in zip(bounds, bounds[1:]):
                _c, cp = chunk_path(a, b)
                if cp is None:
                    ok_all = False
                    break
                path.extend(cp)
            if not ok_all:
                continue
            out = surf_of(path)
            st = stats[name]
            if cuts:
                st.n_split += 1
                st.n_chunks[len(bounds) - 1] += 1
                st.chunk_len.extend(b - a for a, b in zip(bounds, bounds[1:]))
            st.exact['chunked'] += is_exact(out, exp)
            st.exact['full'] += is_exact(full_out, exp)
            cok, fok = is_ok(out, exp), is_ok(full_out, exp)
            st.err['chunked'] += not cok
            st.err['full'] += not fok
            if cuts:
                st.exact_split['chunked'] += is_exact(out, exp)
                st.exact_split['full'] += is_exact(full_out, exp)
                st.err_split['chunked'] += not cok
                st.err_split['full'] += not fok
                st.fix += (not cok) and fok
                st.brk += cok and (not fok)
                segs = segments(path, full_path)
                dis = [sg for sg in segs if nfkc(sg[2]) != nfkc(sg[3])]
                st.disagree_spans += len(dis)
                st.disagree_nonlenient += sum(
                    1 for sg in dis if not lenient_eq(sg[2], sg[3]))
                st.disagree_sent += bool(dis)
                if gold is not None:
                    cerr, cspans = error_chars(path, gold)
                    st.err_chars['chunked'] += len(cerr)
                    st.err_chars['full'] += len(full_err_chars)
                    st.fix_chars += len(cerr - full_err_chars)
                    st.new_err_chars += len(full_err_chars - cerr)
                    st.err_spans['chunked'] += len(cspans)
                    st.err_spans['full'] += len(full_err_spans)
                    st.fix_spans += sum(
                        1 for s, e in cspans
                        if not any(s <= i < e for i in full_err_chars))
                    pseudo = [c + 6 if c + 6 < n - 2 else c - 6
                              for c in cuts if 2 < (c + 6 if c + 6 < n - 2
                                                   else c - 6) < n - 1]
                    for i in range(n):
                        bk = dist_bucket(i, cuts)
                        st.bucket_tot[bk] += 1
                        st.bucket_err['chunked'][bk] += i in cerr
                        st.bucket_err['full'][bk] += i in full_err_chars
                        if pseudo:
                            pb = dist_bucket(i, pseudo)
                            st.bucket_tot_placebo[pb] += 1
                            st.bucket_err['placebo'][pb] += i in cerr
                        # 分け目の左右（距離<=2）
                        for c in cuts:
                            if c - 3 <= i < c:
                                st.side_tot['left'] += 1
                                st.side_err['left'] += i in cerr
                                st.side_err['left_full'] += \
                                    i in full_err_chars
                            if c <= i < c + 3:
                                st.side_tot['right'] += 1
                                st.side_err['right'] += i in cerr
                                st.side_err['right_full'] += \
                                    i in full_err_chars
                    for s, e in cspans:
                        gap = min(0 if s <= c <= e else
                                  (c - e if e < c else s - c) for c in cuts)
                        st.span_gap[min(gap, 5)] += 1
            if name == PRIMARY:
                primary = dict(cuts=cuts, path=path, out=out, cok=cok,
                               fok=fok)
        if primary is None or not primary['cuts']:
            # 分割なし文: pool final 参考とチップ集計の分母には入れない
            continue

        # ----- 主条件: マージンと提示候補 -----
        cpath, cout = primary['path'], primary['out']
        sent_margin = lat.path_cost_full(cpath) - full_cost
        segs = segments(cpath, full_path)
        # 区間マージン用: 全文経路の前後ノード
        full_by_end = {x[1]: x for x in full_path}
        full_by_start = {x[0]: x for x in full_path}
        rec = dict(idx=idx, err=not primary['cok'],
                   sent_margin=sent_margin, cand_idx=[],
                   cout=cout, exp=exp,
                   segs=[(sg[0], sg[1], sg[2]) for sg in segs])
        for s, e, csurf, fsurf, cnodes, fnodes in segs:
            if nfkc(csurf) == nfkc(fsurf):
                continue
            prev_r = full_by_end[s][5] if s in full_by_end else 0
            next_l = full_by_start[e][4] if e in full_by_start else 0

            def span_cost(nodes):
                tot = lat.conn_cost(prev_r, nodes[0][4]) + nodes[0][3]
                for x, y in zip(nodes, nodes[1:]):
                    tot += lat.conn_cost(x[5], y[4]) + y[3]
                tot += lat.conn_cost(nodes[-1][5], next_l)
                return tot

            span_margin = span_cost(cnodes) - span_cost(fnodes)
            # ラベル: この区間だけ置き換えた出力
            pre = ''.join(x[2] for x in cpath if x[1] <= s)
            post = ''.join(x[2] for x in cpath if x[0] >= e)
            new_out = pre + fsurf + post
            cok, nok = primary['cok'], is_ok(new_out, exp)
            d0 = diff_chunks(cout, exp)
            d1 = diff_chunks(new_out, exp)
            if not cok and nok:
                label = 'fix'
            elif cok and not nok:
                label = 'break'
            elif not cok and d1 < d0:
                label = 'improve'
            elif not cok and d1 > d0:
                label = 'worsen'
            else:
                label = 'neutral'
            rec['cand_idx'].append(len(cand))
            cand.append(dict(idx=idx, s=s, e=e, span_margin=span_margin,
                             sent_margin=sent_margin, label=label,
                             lenient_seg=lenient_eq(csurf, fsurf),
                             fsurf=fsurf, pre=pre, post=post))

        # ----- 三分類（主条件） -----
        if use_chip:
            cc = chip_mod.ChipCost(reading, lat.edges)
            outs = {'chunked': (cout, cpath), 'full': (full_out, full_path)}
            classes = {}
            for key, (out, path) in outs.items():
                allkana[key] += kana_kind(out, exp) == 'all'
                if is_ok(out, exp):
                    cls = 'ok'
                else:
                    chips = chip_mod.group_chips(
                        [(x[0], x[1], x[2]) for x in path])
                    m = cc.measure(chips, exp)
                    cls = chip_mod.chip_class(m)
                classes[key] = cls
                chip_counts[key][cls] += 1
            if p:
                allkana['pool_final'] += kana_kind(p['final'], exp) == 'all'
                if is_ok(p['final'], exp):
                    cls = 'ok'
                else:
                    chips = chip_mod.tiling_of(
                        cc, reading, p['final'],
                        [(x[0], x[1], x[2]) for x in full_path])
                    m = cc.measure(chips, exp)
                    cls = chip_mod.chip_class(m)
                chip_counts['pool_final'][cls] += 1
            chigh = classes['chunked'] in ('chip_high', 'chip_high_absent')
            fhigh = classes['full'] in ('chip_high', 'chip_high_absent')
            rec['high'] = chigh
            high_fix += chigh and primary['fok']
            high_new += fhigh and not chigh
        else:
            rec['high'] = False
        sent_rec.append(rec)

        # ----- 参考: 全文=pool final（confounded） -----
        if p:
            edges = sorted(lat.edges)
            costs = [lat.edges[x] for x in edges]
            tpath = classical_tiling(reading, p['final'], edges, costs)
            if tpath is not None:
                pool_ref['n'] += 1
                pool_ref['err_pool'] += not is_ok(p['final'], exp)
                pool_ref['fix_sent'] += (not primary['cok']) and \
                    is_ok(p['final'], exp)
                for s, e, csurf, fsurf, _cn, _fn in segments(
                        cpath, [(a, b, sf, 0, 0, 0) for a, b, sf in tpath]):
                    if nfkc(csurf) == nfkc(fsurf):
                        continue
                    pool_ref['cand'] += 1
                    pre = ''.join(x[2] for x in cpath if x[1] <= s)
                    post = ''.join(x[2] for x in cpath if x[0] >= e)
                    new_out = pre + fsurf + post
                    cok, nok = primary['cok'], is_ok(new_out, exp)
                    d0, d1 = diff_chunks(cout, exp), diff_chunks(new_out, exp)
                    if not cok and nok:
                        pool_ref['fix'] += 1
                    elif cok and not nok:
                        pool_ref['break'] += 1
                    elif not cok and d1 < d0:
                        pool_ref['improve'] += 1
                    elif not cok and d1 > d0:
                        pool_ref['worsen'] += 1
                    else:
                        pool_ref['neutral'] += 1
        if n_done % 500 == 0:
            log(n_done, '/', len(order))

    # ---------- 報告 ----------
    summary = {}
    log('done', n_done)
    print(f'\n== 全文チェック影評価 big n={n_done} edge={edge_mode} '
          f'正解タイリング可 {gold_tileable}')
    if fidelity['n']:
        print(f"忠実度: 全文Viterbi vs latticeTop 一致 "
              f"{fidelity['agree_lattice_top']}/{fidelity['n']} "
              f"({fidelity['agree_lattice_top']/fidelity['n']:.1%}) / "
              f"vs pool final 一致 {fidelity['agree_pool_final']} "
              f"({fidelity['agree_pool_final']/fidelity['n']:.1%})")
        if cost_diff:
            cd = sorted(cost_diff)
            print(f"  全文コスト−topCost 中央値{cd[len(cd)//2]} "
                  f"p10{cd[len(cd)//10]} p90{cd[len(cd)*9//10]} "
                  f"ゼロ{sum(1 for x in cd if x == 0)}")
    summary['fidelity'] = dict(fidelity)
    summary['gold_tileable'] = gold_tileable
    summary['n'] = n_done
    summary['edge_mode'] = edge_mode

    for name, st in stats.items():
        print(f'\n-- 分け方 {name}: 分割文 {st.n_split} '
              f'チャンク数分布 {dict(sorted(st.n_chunks.items()))} '
              f'平均チャンク読み長 '
              f'{sum(st.chunk_len)/max(1,len(st.chunk_len)):.1f}')
        print(f"  exact 分割{st.exact['chunked']} 全文{st.exact['full']} "
              f"(全{n_done}文中) | lenient誤 分割{st.err['chunked']} "
              f"全文{st.err['full']} | 分割文のみ exact "
              f"{st.exact_split['chunked']}->{st.exact_split['full']} "
              f"誤 {st.err_split['chunked']}->{st.err_split['full']}")
        print(f"  分割文のみ文単位: 直し{st.fix} 壊し{st.brk} "
              f"重み付き(直し-2壊し){st.fix - 2*st.brk} | "
              f"食い違い区間{st.disagree_spans} "
              f"(非lenient{st.disagree_nonlenient}) "
              f"({st.disagree_spans/max(1,st.n_split):.2f}/文) "
              f"食い違い文{st.disagree_sent}")
        if st.err_chars['chunked']:
            print(f"  誤り文字 分割{st.err_chars['chunked']} "
                  f"全文{st.err_chars['full']} | 分割誤字のうち全文で"
                  f"直る{st.fix_chars} "
                  f"({st.fix_chars/st.err_chars['chunked']:.1%}) "
                  f"全文の新規誤字{st.new_err_chars}")
            print(f"  誤り区間 分割{st.err_spans['chunked']} "
                  f"全文{st.err_spans['full']} | 分割誤区間のうち全文で"
                  f"誤字なし{st.fix_spans} "
                  f"({st.fix_spans/max(1,st.err_spans['chunked']):.1%})")
            print('  分け目距離帯別 誤り文字率 (分割/全文/プラセボ):')
            for bk in (0, 1, 2, 3, 5):
                tot = st.bucket_tot[bk]
                if not tot:
                    continue
                print(f"    距離{bk if bk < 5 else '5+'}: n={tot} "
                      f"{st.bucket_err['chunked'][bk]/tot:.2%} / "
                      f"{st.bucket_err['full'][bk]/tot:.2%} / "
                      f"{st.bucket_err['placebo'][bk]/max(1,st.bucket_tot_placebo[bk]):.2%}")
            for side in ('left', 'right'):
                tot = st.side_tot[side]
                if tot:
                    print(f"    分け目{side}側3字: 分割"
                          f"{st.side_err[side]/tot:.2%} 全文"
                          f"{st.side_err[side + '_full']/tot:.2%} (n={tot})")
            print(f"  分割誤区間の分け目距離(gap)分布 "
                  f"{dict(sorted(st.span_gap.items()))}")
        summary[name] = dict(
            n_split=st.n_split, exact=dict(st.exact), err=dict(st.err),
            exact_split=dict(st.exact_split), err_split=dict(st.err_split),
            fix=st.fix, brk=st.brk, weighted=st.fix - 2 * st.brk,
            err_chars=dict(st.err_chars), fix_chars=st.fix_chars,
            new_err_chars=st.new_err_chars,
            err_spans=dict(st.err_spans), fix_spans=st.fix_spans,
            bucket_tot=dict(st.bucket_tot),
            bucket_err={k: dict(v) for k, v in st.bucket_err.items()},
            disagree_spans=st.disagree_spans,
            disagree_nonlenient=st.disagree_nonlenient,
            disagree_sent=st.disagree_sent)

    if use_chip:
        print('\n-- 三分類（主条件・分割文のみ、チップ近似）')
        for key in ('chunked', 'full', 'pool_final'):
            c = chip_counts[key]
            high = c['chip_high'] + c['chip_high_absent']
            print(f"  {key}: {dict(sorted(c.items()))} 高い計{high} "
                  f"全部かな{allkana[key]}")
        print(f"  高い誤りの救済(分割高→全文lenient正){high_fix} "
              f"高い新規(全文高かつ分割非高){high_new}")
        summary['chip'] = {k: dict(v) for k, v in chip_counts.items()}
        summary['allkana'] = dict(allkana)
        summary['high_fix'] = high_fix
        summary['high_new'] = high_new

    # ----- 提示閾値掃引 -----
    n_split = len(sent_rec)
    n_err = sum(1 for r in sent_rec if r['err'])
    n_high = sum(1 for r in sent_rec if r.get('high'))
    print(f'\n-- 提示候補（主条件）分割文{n_split} 誤り文{n_err} '
          f'高い文{n_high} 候補区間{len(cand)}')
    labels = collections.Counter(c['label'] for c in cand)
    print(f'  ラベル分布 {dict(labels)}')
    for flag in (False, True):
        sub = [c for c in cand if c['lenient_seg'] is flag]
        print(f"    lenient区間={flag}: {len(sub)} "
              f"{dict(collections.Counter(c['label'] for c in sub))}")
    margins = sorted(c['span_margin'] for c in cand)
    if margins:
        print(f"  区間マージン 中央値{margins[len(margins)//2]} "
              f"p25{margins[len(margins)//4]} p75{margins[len(margins)*3//4]} "
              f"負{sum(1 for m in margins if m < 0)}")
    sm = sorted(r['sent_margin'] for r in sent_rec)
    if sm:
        print(f"  文マージン 中央値{sm[len(sm)//2]} p75{sm[len(sm)*3//4]} "
              f"ゼロ{sum(1 for m in sm if m == 0)} 負{sum(1 for m in sm if m < 0)}")

    def sweep(key, thresholds, recs, cands):
        rows_out = []
        err_recs = [r for r in recs if r['err']]
        high_recs = [r for r in recs if r.get('high')]
        for th in thresholds:
            shown = [c for c in cands if c[key] >= th]
            lab = collections.Counter(c['label'] for c in shown)
            useful = lab['fix'] + lab['improve']
            harmful = lab['break'] + lab['worsen']
            shown_by_idx = collections.defaultdict(list)
            for c in shown:
                shown_by_idx[c['idx']].append(c)
            rec_err = sum(1 for r in err_recs
                          if any(c['label'] in ('fix', 'improve')
                                 for c in shown_by_idx.get(r['idx'], ())))
            rec_high = sum(1 for r in high_recs
                           if any(c['label'] in ('fix', 'improve')
                                  for c in shown_by_idx.get(r['idx'], ())))
            # 提示を全部受け入れた場合の文単位直し/壊し
            afix = abrk = 0
            for r in recs:
                cs = shown_by_idx.get(r['idx'], ())
                if not cs:
                    continue
                repl = {(c['s'], c['e']): c['fsurf'] for c in cs}
                new_out = ''.join(repl.get((s, e), csurf)
                                  for s, e, csurf in r['segs'])
                nok = is_ok(new_out, r['exp'])
                afix += r['err'] and nok
                abrk += (not r['err']) and (not nok)
            rows_out.append(dict(
                th=th, shown=len(shown),
                burden=len(shown) / max(1, len(recs)),
                fix=lab['fix'], improve=lab['improve'],
                brk=lab['break'], worsen=lab['worsen'],
                neutral=lab['neutral'],
                prec_useful=useful / len(shown) if shown else 0,
                prec_strict=lab['fix'] / len(shown) if shown else 0,
                harmful=harmful / len(shown) if shown else 0,
                recall_err=rec_err / len(err_recs) if err_recs else 0,
                recall_high=rec_high / len(high_recs) if high_recs else 0,
                accept_fix=afix, accept_brk=abrk,
                accept_weighted=afix - 2 * abrk))
        return rows_out

    thresholds = [0, 250, 500, 1000, 2000, 3000, 5000, 8000, 12000,
                  20000, 30000]
    cand_main = [c for c in cand if not c['lenient_seg']]
    for key in ('span_margin', 'sent_margin'):
        print(f'  閾値掃引 [{key}・主提示=非lenient区間] th 提示 負担/文 '
              f'fix/improve/break/worsen/neutral prec有用 prec厳密 '
              f'harmful recall誤 recall高 受入直し/壊し/重み')
        rows_out = sweep(key, thresholds, sent_rec, cand_main)
        for row in rows_out:
            print(f"    {row['th']:6d} {row['shown']:5d} "
                  f"{row['burden']:.2f} {row['fix']}/{row['improve']}/"
                  f"{row['brk']}/{row['worsen']}/{row['neutral']} "
                  f"{row['prec_useful']:.3f} {row['prec_strict']:.3f} "
                  f"{row['harmful']:.3f} {row['recall_err']:.3f} "
                  f"{row['recall_high']:.3f} {row['accept_fix']}/"
                  f"{row['accept_brk']}/{row['accept_weighted']}")
        summary[f'sweep_{key}'] = rows_out

    print('  閾値掃引 [span_margin・全食い違い区間（感度）]')
    rows_nl = sweep('span_margin', thresholds, sent_rec, cand)
    for row in rows_nl:
        print(f"    {row['th']:6d} {row['shown']:5d} "
              f"{row['burden']:.2f} {row['fix']}/{row['improve']}/"
              f"{row['brk']}/{row['worsen']}/{row['neutral']} "
              f"{row['prec_useful']:.3f} {row['prec_strict']:.3f} "
              f"{row['harmful']:.3f} {row['recall_err']:.3f} "
              f"{row['recall_high']:.3f} {row['accept_fix']}/"
              f"{row['accept_brk']}/{row['accept_weighted']}")
    summary['sweep_span_margin_all'] = rows_nl

    def pick(rows_out):
        ok = [r for r in rows_out if r['prec_useful'] >= 0.50
              and r['harmful'] <= 0.15 and r['burden'] <= 1.2
              and r['shown'] >= 20]
        if not ok:
            return None
        key = 'recall_high' if n_high else 'recall_err'
        return max(ok, key=lambda r: (r[key], -r['burden']))

    for key in ('span_margin', 'sent_margin'):
        rows_out = summary[f'sweep_{key}']
        chosen = pick(rows_out)
        print(f"  推奨閾値[{key}]（事前基準）: "
              f"{chosen if chosen else '基準を満たす閾値なし'}")
        # 偶数で選び奇数で評価
        even_recs = [r for r in sent_rec if r['idx'] % 2 == 0]
        odd_recs = [r for r in sent_rec if r['idx'] % 2 == 1]
        even_cand = [c for c in cand_main if c['idx'] % 2 == 0]
        odd_cand = [c for c in cand_main if c['idx'] % 2 == 1]
        chosen_even = pick(sweep(key, thresholds, even_recs, even_cand))
        if chosen_even:
            odd_row = sweep(key, [chosen_even['th']], odd_recs, odd_cand)[0]
            print(f"    偶数選択 th={chosen_even['th']} -> 奇数評価 "
                  f"提示{odd_row['shown']} prec有用"
                  f"{odd_row['prec_useful']:.3f} harmful"
                  f"{odd_row['harmful']:.3f} recall高"
                  f"{odd_row['recall_high']:.3f} 負担{odd_row['burden']:.2f}")
            summary[f'parity_{key}'] = dict(th=chosen_even['th'],
                                            odd=odd_row)

    if pool_ref['n']:
        tot = pool_ref['cand']
        print(f"\n-- 参考: 全文=pool final（並べ替え利得と混ざる）"
              f"n={pool_ref['n']} pool誤{pool_ref['err_pool']} "
              f"文直し{pool_ref['fix_sent']} 候補{tot} "
              f"fix{pool_ref['fix']} improve{pool_ref['improve']} "
              f"break{pool_ref['break']} worsen{pool_ref['worsen']} "
              f"neutral{pool_ref['neutral']} "
              f"prec有用{(pool_ref['fix']+pool_ref['improve'])/max(1,tot):.3f}")
        summary['pool_ref'] = dict(pool_ref)

    out_json = OUT_JSON.replace('.json', f'_{edge_mode}.json')
    os.makedirs(os.path.dirname(out_json), exist_ok=True)
    with open(out_json, 'w', encoding='utf-8') as fh:
        json.dump(summary, fh, ensure_ascii=False, indent=1, default=str)
    log('wrote', out_json)


if __name__ == '__main__':
    main()
