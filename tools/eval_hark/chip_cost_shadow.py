#!/usr/bin/env python3
"""修正コストをチップUIの推定手数で数え直す影評価（Hark指摘の検証）。

旧定義（repair_cost.py）:
  high = 正解が文候補poolに無い、または表面差分3chunk以上。
  文候補200件の有無が物差しで、実機の直し方（文節チップを選び、
  下段候補から区間ごとに直す）と合っていない可能性がある。

新定義（Hark検証後の推し閾値、推定手数）:
  RootMeasureTest の NK_ROOT_CHIPDUMP=1 が書き出す本物の
  ChipBarModel チップと ChipBarPresenter 下段並び（.chips.tsv）が
  あれば、古典1位についてはそれをそのまま使う。無いキャッシュでは
  語タイリングの文節チップ近似と順位帯推定に落とす（近似と明記）。
  - 間違ったチップ: 選択1タップ+下段候補選択1タップ=2手
  - 区切り操作: ハンドルの精密操作+再変換確認で1回=2手
  - 下段順位: 1画面に見える分（既定6件、NK_CHIP_VISIBLE_RANK で
    実機診断の実測値に差し替え可能）までは追加手数なし。
    <=12で+1、<=24で+2、<=80で+4、それ以上+6。25位以上は
    探す手間が打ち直し級として高い側に入れる。
  - 高い: absent／区切り操作1以上／下段順位25以上／手数9以上。
  - absent: 本物の下段に正解が無い、またはラティス辺+かな
    フォールバックでタイリングできない（打ち直し・登録が要る側）。
  判定は exact/lenient を既存と同一にし、旧highと新分類を並べる。
  報告用80対は使わない。原文は出力しない（集計のみ）。

予測検証（Hark）: 旧highの半分以上が「区切りは合っていて、
各チップに正解がある」側（aligned）に落ちるか。

使い方:
  chip_cost_shadow.py            # 古典1位とS9 1位を数え直す
  chip_cost_shadow.py --shadow   # 影最良級DP出力（seed0-2）も数え直す
"""
import collections
import os
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from chunk_diff_shadow import classical_tiling
from lattice_teacher_shadow import SETS, is_exact, is_high, is_lenient, load_all
from minimal_pairs import kana_kind
from repair_cost import repair_cost
from s9_verify import load_s9
from ev2 import nfkc

T0 = time.time()
KANJI = re.compile(r'[㐀-䶿一-鿿豈-﫿々]')
# 下段1画面の表示件数。候補は可変幅ピル（14sp・左右padding・間隔）で
# 360dp級の画面では概ね4-7件。実機診断 correction_lower_visible の
# 実測が取れたら NK_CHIP_VISIBLE_RANK で差し替える（既定6は保守側）。
VISIBLE_RANK = max(1, int(os.environ.get('NK_CHIP_VISIBLE_RANK', '6')))
BOUNDARY_TAPS = 2


def rank_search_penalty(rank):
    if rank <= VISIBLE_RANK:
        return 0
    if rank <= 12:
        return 1
    if rank <= 24:
        return 2
    if rank <= 80:
        return 4
    return 6


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


def to_katakana(s):
    return ''.join(chr(ord(c) + 0x60) if 'ぁ' <= c <= 'ゖ' else c for c in s)


def is_content_start(surf):
    if not surf:
        return False
    c = surf[0]
    return bool(KANJI.match(c)) or 'ァ' <= c <= 'ヺ' or \
        (c.isalnum() and ord(c) < 0x3000) or c == '々'


def is_function_word(surf):
    """かなだけ・句読点だけの語（助詞・助動詞・送り仮名の近似）。"""
    return bool(surf) and not KANJI.search(surf) and \
        not any('ァ' <= c <= 'ヺ' for c in surf)


def group_chips(words):
    """語タイリング [(s,e,surf)] を文節チップ近似 [(s,e,surf)] にまとめる。

    内容語の頭で新しいチップを始めるのは、直前が機能語のときだけ
    （複合語は1チップ）。読み7字以上のチップは内容語の頭で割る
    （ChipBarModel の maxChipReading=6 + contentGroups の近似）。
    """
    if not words:
        return []
    groups = [[words[0]]]
    for w in words[1:]:
        prev = groups[-1][-1]
        if is_content_start(w[2]) and is_function_word(prev[2]):
            groups.append([w])
        else:
            groups[-1].append(w)
    chips = []
    for g in groups:
        if g[-1][1] - g[0][0] > 6:
            sub = [[g[0]]]
            for w in g[1:]:
                if is_content_start(w[2]):
                    sub.append([w])
                else:
                    sub[-1].append(w)
            if len(sub) > 1:
                chips.extend(sub)
                continue
        chips.append(g)
    return [(g[0][0], g[-1][1], ''.join(w[2] for w in g)) for g in chips]


class ChipCost:
    """1文分のチップ手数計算。edges: {(s,e,surf): cost}（全ラティス）。"""

    rank_mode = 'delta'  # 'delta'（楽観）/ 'strict'（厳密）

    def __init__(self, reading, edges, real_chips=None, real_lower=None):
        self.reading = reading
        # 本物のチップ [(s,e,surf)] と下段 {(s,e): [表示順の表記]}。
        # RootMeasureTest NK_ROOT_CHIPDUMP の .chips.tsv 由来。無ければ近似。
        self.real_chips = real_chips
        self.real_lower = real_lower or {}
        self.n = len(reading)
        self.edges = edges
        self.by_start = collections.defaultdict(list)
        self.exact = collections.defaultdict(dict)  # (s,e) -> {surf: cost}
        for (s, e, surf), cost in edges.items():
            if 0 <= s < e <= self.n:
                self.by_start[s].append((e, surf, cost))
                d = self.exact[(s, e)]
                if surf not in d or cost < d[surf]:
                    d[surf] = cost
        self._best_tile_cost = {}
        self._rank_cache = {}
        self.use_real_lower = False
        self._kbest_cache = {}

    def kbest_surfaces(self, a, b, k=20):
        """区間[a,b)のタイリング表記をコスト順に最大k件（再変換候補の近似）。

        実機の下段先頭側はチップ読みの変換候補（最大9）で、エンジン順は
        接続コスト・リランカー込みのため代理。かなフォールバックは
        1字ずつの辺として入れる。
        """
        if (a, b) in self._kbest_cache:
            return self._kbest_cache[(a, b)]
        best = {b: [(0, '')]}
        for pos in range(b - 1, a - 1, -1):
            cand = []
            for e, surf, cost in self.by_start.get(pos, []):
                if e > b:
                    continue
                for c2, s2 in best.get(e, []):
                    cand.append((cost + c2, surf + s2))
            for c2, s2 in best.get(pos + 1, []):
                cand.append((8000 + c2, self.reading[pos] + s2))
            cand.sort(key=lambda x: x[0])
            seen = set()
            kept = []
            for c, s in cand:
                key = nfkc(s)
                if key in seen:
                    continue
                seen.add(key)
                kept.append((c, s))
                if len(kept) >= k:
                    break
            best[pos] = kept
        out = best.get(a, [])
        self._kbest_cache[(a, b)] = out
        return out

    def best_tile_cost(self, a, b):
        """区間[a,b)の最良タイリングコスト（表記不問）。無ければNone。"""
        if (a, b) in self._best_tile_cost:
            return self._best_tile_cost[(a, b)]
        INF = float('inf')
        dist = {a: 0}
        for pos in range(a, b):
            if pos not in dist:
                continue
            for e, surf, cost in self.by_start.get(pos, []):
                if e <= b and dist[pos] + cost < dist.get(e, INF):
                    dist[e] = dist[pos] + cost
            # かなフォールバック
            if dist[pos] + 8000 < dist.get(pos + 1, INF):
                dist[pos + 1] = dist[pos] + 8000
        v = dist.get(b)
        self._best_tile_cost[(a, b)] = v
        return v

    def rank_estimate(self, a, b, surf, tile_cost):
        """下段での推定順位（1始まり）。得られなければNone（absent側）。

        - かな/カタカナ（チップ読みそのもの）は下段に必ずある（候補の後ろ）。
        - 同読み辞書語は単語コスト順で最大300、下段の後ろに足される。
        - チップ読みの再変換候補（先頭側、最大9）に入るかは、
          正解タイリングコストと区間最良コストの差で帯推定する。
        """
        key = (a, b, surf, self.use_real_lower)
        if key in self._rank_cache:
            return self._rank_cache[key]
        if self.use_real_lower and (a, b) in self.real_lower:
            shown = self.real_lower[(a, b)]
            rank = next((i + 1 for i, x in enumerate(shown)
                         if nfkc(x) == nfkc(surf)), None)
            self._rank_cache[key] = rank
            return rank
        reading = self.reading[a:b]
        rank = None
        if surf in (reading, to_katakana(reading)):
            rank = 10
        exact = self.exact.get((a, b), {})
        if surf in exact:
            order = sorted(exact.values())
            dict_rank = order.index(exact[surf]) + 1
            if dict_rank <= 300:
                rank = dict_rank + 10 if rank is None else min(rank, dict_rank + 10)
        if tile_cost is not None and self.rank_mode == 'strict':
            for idx, (_c, s) in enumerate(self.kbest_surfaces(a, b)):
                if nfkc(s) == nfkc(surf):
                    band = idx + 2
                    rank = band if rank is None else min(rank, band)
                    break
        elif tile_cost is not None:
            best = self.best_tile_cost(a, b)
            if best is not None:
                delta = tile_cost - best
                band = 2 if delta <= 0 else 3 if delta <= 1000 else \
                    5 if delta <= 3000 else 8 if delta <= 6000 else \
                    12 if delta <= 12000 else 25
                rank = band if rank is None else min(rank, band)
        self._rank_cache[key] = rank
        return rank

    def target_segments(self, a, exp, gpos):
        """読み位置aから、正解exp[gpos:]の先頭に合う目標区間を生成。

        戻り値 [(b, surf, tile_cost)]。ラティス辺の連結（最大4辺）と
        かな/カタカナ区間。同じ(b,surf)は最小コストだけ残す。
        """
        out = {}
        # かな/カタカナ
        for b in range(a + 1, self.n + 1):
            for surf in (self.reading[a:b], to_katakana(self.reading[a:b])):
                if exp.startswith(surf, gpos):
                    key = (b, surf)
                    if key not in out:
                        out[key] = 8000 * (b - a)
        # ラティス辺の連結
        stack = [(a, gpos, '', 0, 0)]
        while stack:
            pos, gp, surf, cost, depth = stack.pop()
            if depth >= 4:
                continue
            for e, s, c in self.by_start.get(pos, []):
                ns = nfkc(s)
                if not exp.startswith(ns, gp):
                    continue
                key = (e, surf + s)
                nc = cost + c
                if key not in out or nc < out[key]:
                    out[key] = nc
                stack.append((e, gp + len(ns), surf + s, nc, depth + 1))
        return [(b, surf, cost) for (b, surf), cost in out.items()]

    def measure(self, chips, exp_list, use_real_lower=False):
        """出力チップ列から正解への最小手数。代替表記のうち最小を取る。

        戻り値 dict(taps, boundary_ops, wrong_chips, max_rank, absent,
                    aligned, aligned_wrong, aligned_max_rank)
        aligned = 区切り操作なし（各チップ単独の候補選択だけ）で
                  正解に届くか。そのときの間違ったチップ数と最大順位。
        """
        self.use_real_lower = bool(use_real_lower and self.real_lower)
        bounds = {0, self.n}
        for s, e, _ in chips:
            bounds.add(s)
            bounds.add(e)
        chip_at = {s: (e, surf) for s, e, surf in chips}
        best = None
        best_aligned = None
        for exp0 in exp_list:
            exp = nfkc(exp0)
            # --- 区切り操作なし（aligned）: チップごとに正解区間を選ぶ ---
            # DP over (chip index, exp pos)
            dp = {(0, 0): (0, 0)}  # (wrong, max_rank)
            for idx, (s, e, surf) in enumerate(chips):
                ndp = {}
                for (ci, gp), (wrong, mr) in dp.items():
                    if ci != idx:
                        continue
                    for b, tsurf, tcost in self.target_segments(s, exp, gp):
                        if b != e:
                            continue
                        if nfkc(tsurf) == nfkc(surf):
                            cand = (wrong, mr)
                        else:
                            rank = self.rank_estimate(s, e, tsurf, tcost)
                            if rank is None:
                                continue
                            cand = (wrong + 1, max(mr, rank))
                        key = (idx + 1, gp + len(nfkc(tsurf)))
                        if key not in ndp or cand < ndp[key]:
                            ndp[key] = cand
                dp = ndp
                if not dp:
                    break
            for (ci, gp), (wrong, mr) in dp.items():
                if ci == len(chips) and gp == len(exp):
                    cand = (wrong, mr)
                    if best_aligned is None or cand < best_aligned:
                        best_aligned = cand
            # --- 区切り操作あり: 最小手数DP ---
            # state (reading pos, exp pos) -> (taps, boundary_ops, wrong, max_rank)
            INF = (10 ** 9,) * 4
            dist = {(0, 0): (0, 0, 0, 0)}
            for pos in range(self.n + 1):
                states = [(gp, v) for (p, gp), v in list(dist.items()) if p == pos]
                for gp, (taps, bops, wrong, mr) in states:
                    if pos >= self.n:
                        continue
                    for b, tsurf, tcost in self.target_segments(pos, exp, gp):
                        internal = [x for x in bounds if pos < x < b]
                        end_inside = b not in bounds and b < self.n
                        start_inside = pos not in bounds and pos > 0
                        if end_inside:
                            seg_bops = 1 + max(0, len(internal) - 1)
                        else:
                            seg_bops = len(internal) - \
                                (1 if start_inside and internal else 0)
                        seg_bops = max(seg_bops, 0)
                        is_chip = chip_at.get(pos, (None, None))[0] == b
                        cur_surf = chip_at[pos][1] if is_chip else None
                        if is_chip and nfkc(cur_surf) == nfkc(tsurf):
                            cand = (taps, bops, wrong, mr)
                        else:
                            rank = self.rank_estimate(pos, b, tsurf, tcost)
                            if rank is None:
                                continue
                            search = rank_search_penalty(rank)
                            cand = (taps + seg_bops * BOUNDARY_TAPS + 2 + search,
                                    bops + seg_bops, wrong + 1,
                                    max(mr, rank))
                        key = (b, gp + len(nfkc(tsurf)))
                        if cand < dist.get(key, INF):
                            dist[key] = cand
            end = dist.get((self.n, len(exp)))
            if end is not None and (best is None or end < best):
                best = end
        if best is None:
            return dict(taps=None, boundary_ops=None, wrong_chips=None,
                        max_rank=None, absent=True,
                        aligned=False, aligned_wrong=None,
                        aligned_max_rank=None)
        taps, bops, wrong, mr = best
        return dict(taps=taps, boundary_ops=bops, wrong_chips=wrong,
                    max_rank=mr, absent=False,
                    aligned=best_aligned is not None,
                    aligned_wrong=best_aligned[0] if best_aligned else None,
                    aligned_max_rank=best_aligned[1] if best_aligned else None)


def chip_class(m):
    """Hark推し閾値。absent/区切り1以上/順位25以上/手数9以上を高い側。

    中くらいは区切りを含まない手数5-8だけ（区切りを含むものは高い側）。
    """
    if m['absent']:
        return 'chip_high_absent'
    if (m['boundary_ops'] >= 1 or m['max_rank'] >= 25
            or m['taps'] >= 9):
        return 'chip_high'
    if m['boundary_ops'] == 0 and m['taps'] <= 4 and m['max_rank'] <= 24:
        return 'chip_cheap'
    return 'chip_medium'


GROUP_MODE = 'bunsetsu'


def tiling_of(cc, reading, surface, fallback, initial=None):
    if cc.real_chips and initial is not None and nfkc(surface) == nfkc(initial):
        return list(cc.real_chips)
    edges = sorted(cc.edges)
    costs = [cc.edges[e] for e in edges]
    path = classical_tiling(reading, surface, edges, costs)
    if path is None:
        path = fallback
    words = sorted(set(path))
    return words if GROUP_MODE == 'word' else group_chips(words)


def summarize(label, rows):
    """rows: [(old_cost, is_err, measure)] 誤りだけを数える。"""
    err = [r for r in rows if r[1]]
    old_high = [r for r in err if r[0] == 'high']
    print(f'== {label}: 誤り{len(err)} 旧high{len(old_high)}')
    for name, subset in (('誤り全体', err), ('旧high', old_high)):
        if not subset:
            continue
        cls = collections.Counter(chip_class(r[2]) for r in subset)
        aligned = sum(1 for r in subset if r[2]['aligned'])
        aligned_cheap = sum(1 for r in subset if r[2]['aligned']
                            and r[2]['aligned_wrong'] <= 2
                            and r[2]['aligned_max_rank'] <= 24)
        bops = collections.Counter(
            'absent' if r[2]['absent'] else str(min(r[2]['boundary_ops'], 3))
            for r in subset)
        wrong = collections.Counter(
            'absent' if r[2]['absent'] else str(min(r[2]['wrong_chips'], 4))
            for r in subset)
        taps = sorted(r[2]['taps'] for r in subset if r[2]['taps'] is not None)
        ranks = sorted(r[2]['max_rank'] for r in subset
                       if r[2]['max_rank'] is not None)
        def q(v, p):
            return v[min(len(v) - 1, int(len(v) * p))] if v else None
        print(f'  {name} n={len(subset)} 新分類{dict(sorted(cls.items()))}')
        print(f'    区切り合致(aligned) {aligned} ({aligned/len(subset):.1%})'
              f' うち間違い<=2チップ&順位<=24 {aligned_cheap}'
              f' ({aligned_cheap/len(subset):.1%})')
        print(f'    区切り操作数分布 {dict(sorted(bops.items()))}'
              f' 間違ったチップ数分布 {dict(sorted(wrong.items()))}')
        print(f'    推定手数 中央値{q(taps, .5)} p90{q(taps, .9)}'
              f' 最大{taps[-1] if taps else None}'
              f' | 最大順位 中央値{q(ranks, .5)} p90{q(ranks, .9)}'
              f' 順位>80 {sum(1 for x in ranks if x > 80)}'
              f' 順位>300 {sum(1 for x in ranks if x > 300)}')
    # 旧分類 x 新分類
    cross = collections.Counter((r[0], chip_class(r[2])) for r in err)
    for old in ('cheap', 'medium', 'high'):
        part = {k[1]: v for k, v in sorted(cross.items()) if k[0] == old}
        if part:
            print(f'  旧{old} -> {part}')


def measure_outs(name, items, outs, label):
    rows = []
    exact = err = high = allkana = 0
    for i, it in items.items():
        r, o = it['row'], outs[i]
        exact += is_exact(o, r['exp'])
        is_err = not is_lenient(o, r['exp'])
        err += is_err
        high += is_high(o, r['exp'], it['pool']['rank'])
        allkana += kana_kind(o, r['exp']) == 'all'
        if is_err:
            chips = tiling_of(it['cc'], r['reading'], o, it['draft'],
                              initial=it['pool']['final'])
            m = it['cc'].measure(
                chips, r['exp'],
                use_real_lower=nfkc(o) == nfkc(it['pool']['final']))
        else:
            m = dict(taps=0, boundary_ops=0, wrong_chips=0, max_rank=0,
                     absent=False, aligned=True, aligned_wrong=0,
                     aligned_max_rank=0)
        rows.append((repair_cost(o, r['exp'], it['pool']['rank']),
                     is_err, m))
    print(f'{label}: exact{exact} 誤{err} 旧高い{high} 全部かな{allkana}')
    summarize(label, rows)
    return rows


def load_chipdump(name):
    """RootMeasureTest NK_ROOT_CHIPDUMP の .chips.tsv を読む。

    形式: id chipIndex start end output rank surface type
    （rankは下段の表示順1始まり、＋辞書に登録も含む）。
    場所は NK_CHIPDUMP_<BIG|MP>、無ければ pool キャッシュ隣の
    <prefix>.chips.tsv。無ければ ({}, None) で近似に落とす。
    """
    path = os.environ.get(f'NK_CHIPDUMP_{name.upper()}')
    if not path:
        cand = SETS[name]['pool'].replace('.pool.tsv', '.chips.tsv')
        path = cand if os.path.isfile(cand) else None
    if not path or not os.path.isfile(path):
        return {}, None
    chips = collections.defaultdict(dict)
    lower = collections.defaultdict(lambda: collections.defaultdict(list))
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) < 8 or f[0] == 'id':
            continue
        i, idx, start, end = f[0], int(f[1]), int(f[2]), int(f[3])
        chips[i][idx] = (start, end, f[4])
        rank, surf = int(f[5]), f[6]
        if rank > 0 and surf:
            lst = lower[i][(start, end)]
            while len(lst) < rank:
                lst.append('')
            lst[rank - 1] = surf
    out = {}
    for i, by_idx in chips.items():
        real = [by_idx[k] for k in sorted(by_idx)]
        out[i] = (real, {k: [x for x in v if x]
                         for k, v in lower[i].items()})
    return out, path


def load_items(name):
    rows, pool, segs, draft, lat = load_all(name)
    chipdump, chipdump_path = load_chipdump(name)
    items = {}
    for i, r in rows.items():
        real_chips, real_lower = chipdump.get(i, (None, None))
        items[i] = dict(row=r, pool=pool[i], draft=sorted(set(draft[i])),
                        cc=ChipCost(r['reading'], lat[i],
                                    real_chips=real_chips,
                                    real_lower=real_lower))
    print(f'{name} 本物チップ: {len(chipdump)}件 '
          f'({chipdump_path or "なし・近似"})', flush=True)
    return items


def main():
    shadow = '--shadow' in sys.argv
    global GROUP_MODE
    for name in ('big', 'mp'):
        items = load_items(name)
        log(f'{name} 読み込み完了 {len(items)}件')
        classical = {i: it['pool']['final'] for i, it in items.items()}
        s9 = load_s9(SETS[name]['s9'])
        s9_outs = {i: (s9.get(i, {}).get('out') or it['pool']['final'])
                   for i, it in items.items()}
        for group in ('bunsetsu', 'word'):
            GROUP_MODE = group
            for mode in ('delta', 'strict'):
                ChipCost.rank_mode = mode
                for it in items.values():
                    it['cc']._rank_cache.clear()
                measure_outs(name, items, classical,
                             f'{name} 古典1位 [{group}/{mode}]')
                if group == 'bunsetsu' and mode == 'delta':
                    measure_outs(name, items, s9_outs,
                                 f'{name} S9 1位（無条件） [{group}/{mode}]')
        GROUP_MODE = 'bunsetsu'
        ChipCost.rank_mode = 'delta'
        for it in items.values():
            it['cc']._rank_cache.clear()
    if shadow:
        # 影最良級DP出力（Exner先生前提。実機候補ではない点に注意）
        from boundary_free_shadow import boundary_outs, load_data
        from bundle_partial_probe import partial_dp_outs
        import overnight2_adoption_shadow as ov2
        from teacher_bundle_shadow import (apply_custom_offset,
                                           whole_outs_coef)
        from teacher_score_probe import (build_phi, phi_offset,
                                         prepare_items, train_oof)
        data = load_data()
        prepare_items(data)
        f_base, _ = build_phi(data, 'base')
        w_margin = train_oof(data, 'base', f_dim=f_base, margin_c=0.2)
        for items in data.values():
            for it in items.values():
                it['_margin_off'] = phi_offset(it, 'base',
                                              w_margin[it['_fold']])
        apply_custom_offset(data, lambda it: it['_margin_off'])
        ov2.build_candidates(data)
        whole = whole_outs_coef(data, -0.30)
        probs = ov2.train_base_probs(data, [0, 1, 2])
        log('影DP候補・判別器完了')
        for name in ('big', 'mp'):
            items = load_items(name)
            for seed in (0, 1, 2):
                chunk_outs, _ = boundary_outs(
                    data[name], probs['cands'][seed], 0.75)
                dp_outs, _ = partial_dp_outs(
                    data[name], probs['pcands'][seed],
                    probs['atoms'][seed], 0.75, bonus=0.5,
                    chunk_outs_map=chunk_outs)
                measure_outs(name, items, dp_outs,
                             f'{name} 影DP seed{seed}（先生前提）')
            if name == 'mp':
                measure_outs(name, items, whole[name],
                             'mp 先生文全体coef-0.30（切替側・先生前提）')


if __name__ == '__main__':
    main()
