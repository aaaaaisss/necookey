#!/usr/bin/env python3
"""チップ下段繰り上げの実効手数（影評価）。

実機実装済みの「印ゲート未満でも S9 食い違いを判別器 p>=0.3・非保護・
非表記ゆれならチップ選択時の下段 2 番目に置く（1 位不変）」が、
古典 1 位出力の修正手数をどれだけ下げるかを測る。閾値掃引
p>=0.1/0.2/0.3/0.5/0.75、判別器は E1（e1_device_pool_shadow）の
cv_probs、seed0-2、big/mp 別。報告用 80 対は使わない。原文は出さない。

模擬の定義:
  - チップは chip_cost_shadow.tiling_of（文節近似）の古典 1 位チップ列。
    原子の表面区間 [i1,i2) が 1 チップの表面区間に内包される場合だけ
    そのチップへの繰り上げにできる（実機 AiMarks.surfaceFor と同じ条件。
    チップをまたぐ原子・チップ境界への挿入は対応不能として数える）。
    繰り上げ表記 = チップ表記の原子区間を原子表記に替えたもの。
  - S9 のみ（実験1）: 判別器は S9 原子だけで学習（cv_probs）。
    同一チップ内の複数原子は実機どおり合成して 1 提示にする。
  - 源拡張（実験2）: seg 原子・pool 原子（pool は再結合 k-best 5 本分の
    原子）を候補源に加える。判別器は s9+seg+pool 全原子で共同学習し、
    源の部分集合で提示を絞る（閾値の意味をそろえ、差を源拡張だけに
    帰属させるため）。チップごとに最高 p の 1 件だけ繰り上げる。
    橋渡しとして共同判別器での S9 のみ提示も併記する。
    実機では seg/pool 原子は未生成なので、拡張分は「生成すれば」の上限。
  - 保護原子・表記ゆれ原子は提示しない（原子生成時点で表記ゆれは
    除外済み。影評価では保護原子は実質 0 件で、実機の保護判定より狭い）。
  - 印ゲート通過分も繰り上げとして数える（実機では印タップ 1 手で
    さらに安い側なので、手数削減は保守側の見積もり）。
  - 手数: chip_cost の measure を複製し、繰り上げチップ区間では
    正解表記が下段 2 番目（順位 2・検索手数 0）になるよう順位を
    上書きし、繰り上げ表記自体を目標区間として注入する（ラティスで
    タイリングできない表記でも下段には出る実機仕様に合わせる）。
    間違った繰り上げは DP が使わないので手数は増えない（壊しゼロ前提。
    雑音は提示数・precision 側で数える）。
  - 提示の正しさ（precision）: 繰り上げ表記が、読み接頭辞のラティス
    タイリングで正解表記に整列した位置で、正解表記の次の区間と
    NFKC 一致する場合に正解とする（文の他所に誤りがあっても
    チップ単位で数える。表記ゆれだけの一致は正解に数えない）。
    整列が作れない提示は判定不能として別に数え、正解には入れない。
  - 誤り = exact・許容以外（全部かなは誤り側に含む）。安い/中くらい/高い
    の内訳と手数は chip_cost_shadow 現行定義（区切り操作の手数・順位罰・
    高い閾値・本物チップがあれば実物）に追随する。定義が変われば
    基準行の数字で分かるよう、古典1位基準を必ず先に出す。
    総手数・平均手数は absent（手数 None）を除いた有限分で出し、
    absent 件数を併記する。

実験3（複数チップ）: 正解と一致する繰り上げチップが 2 つ以上ある文と、
「全部直す」一括操作（提示全部を 1 手で適用）の手数上限見積もり。
一括の節約は、提示が全部正解の文で 2k-1 手（k=正解チップ数、
各チップ選択+候補選択 2 手が 1 手になる）として数える。
提示に誤りが混ざる文の件数も併記する（数字のみ、UI 提案はしない）。

使い方: chip_promotion_taps_shadow.py [--strict]
  既定は三分類と同じ delta 順位推定。--strict は chip_cost の strict
  順位推定（k-best20/辞書300以内だけ到達可能）での感度。delta は
  正解区間の順位を楽観側に置くため、繰り上げの手数削減は strict 側と
  並べて読むこと。
"""
import collections
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import chip_cost_shadow as ccmod
import e1_device_pool_shadow as e1
from chip_cost_shadow import ChipCost, chip_class, load_items, tiling_of
try:
    from chip_cost_shadow import BOUNDARY_TAPS, VISIBLE_RANK, \
        rank_search_penalty
except ImportError:  # 旧定義（区切り1手・順位8/24/80で+0/1/2/3）
    BOUNDARY_TAPS, VISIBLE_RANK = 1, 8
    def rank_search_penalty(rank):
        return 0 if rank <= 8 else 1 if rank <= 24 else \
            2 if rank <= 80 else 3
from ev2 import nfkc
from lattice_teacher_shadow import is_exact, is_lenient
from minimal_pairs import kana_kind

T0 = time.time()
THRESHOLDS = (0.1, 0.2, 0.3, 0.5, 0.75)
SEEDS = (0, 1, 2)


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


# ---------- measure 複製（順位上書き + 繰り上げ区間注入） ----------
def measure_promoted(cc, chips, exp_list, promoted):
    """promoted: {(読み開始, 読み終了): 繰り上げ表記}。他は ChipCost.measure と同一。"""
    promoted_set = {(s, e, nfkc(surf)) for (s, e), surf in promoted.items()}
    # 本物の下段がある場合は古典1位の measure と同じく実順位を使う
    cc.use_real_lower = bool(getattr(cc, 'real_lower', None))

    def target_segments(a, exp, gp):
        out = list(cc.target_segments(a, exp, gp))
        have = {(b, nfkc(t)) for b, t, _ in out}
        for (s, e), surf in promoted.items():
            if a == s and exp.startswith(nfkc(surf), gp) \
                    and (e, nfkc(surf)) not in have:
                out.append((e, surf, 0))
        return out

    def rank(a, b, tsurf, tcost):
        if (a, b, nfkc(tsurf)) in promoted_set:
            return 2
        return cc.rank_estimate(a, b, tsurf, tcost)

    bounds = {0, cc.n}
    for s, e, _ in chips:
        bounds.add(s)
        bounds.add(e)
    chip_at = {s: (e, surf) for s, e, surf in chips}
    best = None
    best_aligned = None
    for exp0 in exp_list:
        exp = nfkc(exp0)
        dp = {(0, 0): (0, 0)}
        for idx, (s, e, surf) in enumerate(chips):
            ndp = {}
            for (ci, gp), (wrong, mr) in dp.items():
                if ci != idx:
                    continue
                for b, tsurf, tcost in target_segments(s, exp, gp):
                    if b != e:
                        continue
                    if nfkc(tsurf) == nfkc(surf):
                        cand = (wrong, mr)
                    else:
                        r = rank(s, e, tsurf, tcost)
                        if r is None:
                            continue
                        cand = (wrong + 1, max(mr, r))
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
        INF = (10 ** 9,) * 4
        dist = {(0, 0): (0, 0, 0, 0)}
        for pos in range(cc.n + 1):
            states = [(gp, v) for (p, gp), v in list(dist.items())
                      if p == pos]
            for gp, (taps, bops, wrong, mr) in states:
                if pos >= cc.n:
                    continue
                for b, tsurf, tcost in target_segments(pos, exp, gp):
                    internal = [x for x in bounds if pos < x < b]
                    end_inside = b not in bounds and b < cc.n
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
                        r = rank(pos, b, tsurf, tcost)
                        if r is None:
                            continue
                        search = rank_search_penalty(r)
                        cand = (taps + seg_bops * BOUNDARY_TAPS + 2 + search,
                                bops + seg_bops, wrong + 1, max(mr, r))
                    key = (b, gp + len(nfkc(tsurf)))
                    if cand < dist.get(key, INF):
                        dist[key] = cand
        end = dist.get((cc.n, len(exp)))
        if end is not None and (best is None or end < best):
            best = end
    if best is None:
        return dict(taps=None, boundary_ops=None, wrong_chips=None,
                    max_rank=None, absent=True, aligned=False,
                    aligned_wrong=None, aligned_max_rank=None)
    taps, bops, wrong, mr = best
    return dict(taps=taps, boundary_ops=bops, wrong_chips=wrong,
                max_rank=mr, absent=False,
                aligned=best_aligned is not None,
                aligned_wrong=best_aligned[0] if best_aligned else None,
                aligned_max_rank=best_aligned[1] if best_aligned else None)


def sub_class(measure):
    cls = chip_class(measure)
    return {'chip_cheap': '安い', 'chip_medium': '中くらい'}.get(cls, '高い')


# ---------- 項目準備（チップ・基準分類・整列） ----------
class Item:
    __slots__ = ('name', 'id', 'base', 'exp', 'cc', 'chips', 'surf_span',
                 'concat_ok', 'base_class', 'base_sub', 'base_measure',
                 '_forward', '_correct_cache')

    def __init__(self, name, i, cc_item):
        self.name = name
        self.id = i
        self.base = cc_item['pool']['final']
        self.exp = cc_item['row']['exp']
        self.cc = cc_item['cc']
        try:
            self.chips = tiling_of(self.cc, cc_item['row']['reading'],
                                   self.base, cc_item['draft'],
                                   initial=self.base)
        except TypeError:
            self.chips = tiling_of(self.cc, cc_item['row']['reading'],
                                   self.base, cc_item['draft'])
        self.surf_span = []
        pos = 0
        for _s, _e, surf in self.chips:
            self.surf_span.append((pos, pos + len(surf)))
            pos += len(surf)
        self.concat_ok = nfkc(''.join(s for _, _, s in self.chips)) \
            == nfkc(self.base)
        if is_exact(self.base, self.exp):
            self.base_class = 'exact'
        elif is_lenient(self.base, self.exp) \
                and kana_kind(self.base, self.exp) != 'all':
            self.base_class = '許容'
        else:
            self.base_class = '誤り'
        self.base_measure = None
        self.base_sub = None
        if self.base_class == '誤り':
            try:
                self.base_measure = self.cc.measure(
                    self.chips, self.exp, use_real_lower=True)
            except TypeError:
                self.base_measure = self.cc.measure(self.chips, self.exp)
            self.base_sub = sub_class(self.base_measure)
        self._forward = None
        self._correct_cache = {}

    def forward(self):
        """正解表記への整列: alt ごとに 読み位置 -> 正解位置集合。"""
        if self._forward is None:
            out = []
            for exp0 in self.exp:
                exp = nfkc(exp0)
                fwd = [set() for _ in range(self.cc.n + 1)]
                fwd[0].add(0)
                for pos in range(self.cc.n):
                    for gp in fwd[pos]:
                        for b, tsurf, _c in self.cc.target_segments(
                                pos, exp, gp):
                            fwd[b].add(gp + len(nfkc(tsurf)))
                out.append((exp, fwd))
            self._forward = out
        return self._forward

    def suggestion_correct(self, chip_idx, sugg):
        """(正解か, 判定不能か)。整列位置で正解区間と NFKC 一致するか。"""
        key = (chip_idx, nfkc(sugg))
        if key in self._correct_cache:
            return self._correct_cache[key]
        s = self.chips[chip_idx][0]
        sugg_n = nfkc(sugg)
        correct = False
        decidable = False
        for exp, fwd in self.forward():
            if not fwd[s]:
                continue
            decidable = True
            if any(exp.startswith(sugg_n, gp) for gp in fwd[s]):
                correct = True
                break
        res = (correct, not decidable)
        self._correct_cache[key] = res
        return res

    def chip_of_atom(self, atom):
        """原子表面区間を内包するチップ index。無ければ None（対応不能）。"""
        if not self.concat_ok:
            return None
        i1, i2 = atom['i1'], atom['i2']
        for idx, (cs, ce) in enumerate(self.surf_span):
            if i1 == i2:  # 挿入: チップ内部の点だけ対応可能
                if cs < i1 < ce:
                    return idx
            elif cs <= i1 and i2 <= ce:
                return idx
        return None


# ---------- 繰り上げ提示の構成 ----------
def promoted_chips(item, atoms, probs, th, mode):
    """戻り値 (提示 {chip_idx: 表記}, 候補原子数, 対応不能原子数)。

    mode='combine': 同一チップ内の原子を全部合成（S9 実機方式）。
    mode='max1': チップごとに最高 p の 1 件だけ（源拡張）。
    候補原子は (i1,i2,表記) で重複除去し最高 p を残した後の数。
    """
    best = {}
    for a in atoms:
        if a['protected']:
            continue
        p = probs.get(id(a), 0.0)
        if p < th:
            continue
        key = (a['i1'], a['i2'], nfkc(a['t_chunk']))
        if key not in best or p > best[key][0]:
            best[key] = (p, a)
    cand = list(best.values())
    by_chip = collections.defaultdict(list)
    unmappable = 0
    for p, a in cand:
        idx = item.chip_of_atom(a)
        if idx is None:
            unmappable += 1
        else:
            by_chip[idx].append((p, a))
    out = {}
    for idx, lst in by_chip.items():
        cs, _ce = item.surf_span[idx]
        chip_surf = item.chips[idx][2]
        if mode == 'max1':
            _p, a = max(lst, key=lambda x: (x[0], -x[1]['i1'],
                                            -len(x[1]['t_chunk'])))
            sugg = chip_surf[:a['i1'] - cs] + a['t_chunk'] \
                + chip_surf[a['i2'] - cs:]
        else:
            taken, used = [], []
            for p, a in sorted(lst, key=lambda x: -x[0]):
                if any(a['i1'] < u2 and u1 < a['i2'] for u1, u2 in used):
                    continue
                used.append((a['i1'], a['i2']))
                taken.append(a)
            sugg, pos = '', cs
            for a in sorted(taken, key=lambda x: x['i1']):
                sugg += item.base[pos:a['i1']] + a['t_chunk']
                pos = a['i2']
            sugg += item.base[pos:_ce]
        if sugg and nfkc(sugg) != nfkc(chip_surf):
            out[idx] = sugg
    return out, len(cand), unmappable


# ---------- 評価 ----------
MEASURE_CACHE = {}


def promoted_measure(item, sugg_by_chip):
    key = (item.name, item.id,
           tuple(sorted((item.chips[idx][0], item.chips[idx][1],
                         nfkc(sugg))
                        for idx, sugg in sugg_by_chip.items())))
    if key not in MEASURE_CACHE:
        promoted = {(item.chips[idx][0], item.chips[idx][1]): sugg
                    for idx, sugg in sugg_by_chip.items()}
        MEASURE_CACHE[key] = measure_promoted(item.cc, item.chips,
                                              item.exp, promoted)
    return MEASURE_CACHE[key]


def evaluate(items, atoms_by_item, probs, th, mode):
    """1 dataset・1 seed・1 閾値の集計 dict。"""
    m = collections.Counter()
    for i, item in items.items():
        sugg_by_chip, n_cand, n_unmap = promoted_chips(
            item, atoms_by_item.get(i, []), probs, th, mode)
        m['cand_atoms'] += n_cand
        m['unmappable'] += n_unmap
        correct_chips = 0
        for idx, sugg in sugg_by_chip.items():
            correct, undecidable = item.suggestion_correct(idx, sugg)
            m['pres'] += 1
            m['correct'] += correct
            m['undecidable'] += undecidable
            correct_chips += correct
            if item.base_class == '誤り':
                m['pres_err'] += 1
                m['correct_err'] += correct
            else:
                m['pres_nonerr'] += 1
                m['noise_nonerr'] += not correct
        # 複数チップ（実験3）
        if len(sugg_by_chip) >= 2:
            m['multi_pres_sent'] += 1
            if correct_chips == len(sugg_by_chip):
                m['multi_all_correct'] += 1
            elif correct_chips == 0:
                m['multi_all_wrong'] += 1
            else:
                m['multi_mixed'] += 1
        if correct_chips >= 2:
            m['multi_correct_sent'] += 1
        if item.base_class != '誤り':
            continue
        # 手数: 正解と一致しうる提示が無ければ基準のまま
        if sugg_by_chip and any(
                nfkc(sugg) in nfkc(exp)
                for sugg in sugg_by_chip.values() for exp in item.exp):
            meas = promoted_measure(item, sugg_by_chip)
        else:
            meas = item.base_measure
        sub = sub_class(meas)
        m[f'sub_{sub}'] += 1
        if meas['absent']:
            m['absent'] += 1
        else:
            m['taps_total'] += meas['taps']
            m['taps_n'] += 1
            if not item.base_measure['absent']:
                m['taps_saving'] += item.base_measure['taps'] - meas['taps']
            else:
                m['absent_rescued'] += 1
        if item.base_sub != sub:
            m[f'trans_{item.base_sub}->{sub}'] += 1
        # 一括操作の上限: 提示全部正解かつ 2 チップ以上で 2k-1 手節約
        if len(sugg_by_chip) >= 2 and correct_chips == len(sugg_by_chip) \
                and not meas['absent']:
            m['bulk_sent'] += 1
            m['bulk_saving'] += 2 * correct_chips - 1
            m['bulk_taps_before'] += meas['taps']
            m['bulk_taps_after'] += meas['taps'] - (2 * correct_chips - 1)
    m['noise'] = m['pres'] - m['correct']
    m['precision'] = m['correct'] / m['pres'] if m['pres'] else 0.0
    m['taps_avg'] = m['taps_total'] / m['taps_n'] if m['taps_n'] else 0.0
    return m


def fmt(vals, digits=1):
    mean = sum(vals) / len(vals)
    if min(vals) == max(vals):
        return f'{mean:.{digits}f}'
    return f'{mean:.{digits}f}[{min(vals):.{digits}f}-{max(vals):.{digits}f}]'


def print_variant(label, per_seed):
    """per_seed: {dataset: [集計 seed別]} を閾値ごとに 1 行。"""
    for name in ('big', 'mp'):
        for th in THRESHOLDS:
            ms = [per_seed[name][seed][th] for seed in SEEDS]
            def v(key, digits=1):
                return fmt([m[key] for m in ms], digits)
            print(
                f'{label} {name} p>={th}: '
                f'提示{v("pres")} 正解{v("correct")} '
                f'precision{fmt([m["precision"] * 100 for m in ms])}% '
                f'雑音{v("noise")}（非誤り文{v("noise_nonerr")}） '
                f'誤り文提示{v("pres_err")}うち正解{v("correct_err")} '
                f'判定不能{v("undecidable")} '
                f'対応不能原子{v("unmappable")}/{v("cand_atoms")} | '
                f'誤り総手数{v("taps_total", 0)}（削減{v("taps_saving", 0)}手） '
                f'平均{v("taps_avg", 2)} '
                f'absent{v("absent")} '
                f'安い{v("sub_安い")}/中{v("sub_中くらい")}/高{v("sub_高い")} '
                f'中->安{v("trans_中くらい->安い")} '
                f'高->安{v("trans_高い->安い")} '
                f'高->中{v("trans_高い->中くらい")}')


def print_multi(label, per_seed):
    for name in ('big', 'mp'):
        for th in THRESHOLDS:
            ms = [per_seed[name][seed][th] for seed in SEEDS]
            def v(key, digits=1):
                return fmt([m[key] for m in ms], digits)
            print(
                f'複数チップ[{label}] {name} p>={th}: '
                f'提示2+文{v("multi_pres_sent")} '
                f'全部正解{v("multi_all_correct")} '
                f'混在{v("multi_mixed")} 全部誤り{v("multi_all_wrong")} '
                f'正解2+文{v("multi_correct_sent")} | '
                f'一括上限 対象文{v("bulk_sent")} '
                f'手数{v("bulk_taps_before", 0)}->{v("bulk_taps_after", 0)} '
                f'節約{v("bulk_saving", 0)}手')


def main():
    ccmod.GROUP_MODE = 'bunsetsu'
    ChipCost.rank_mode = 'strict' if '--strict' in sys.argv else 'delta'
    print(f'チップ下段繰り上げの実効手数 順位推定={ChipCost.rank_mode} '
          f'表示順位{VISIBLE_RANK} 区切り{BOUNDARY_TAPS}手 seed0-2平均[範囲] '
          '報告用80対不使用 原文出力なし')
    data = {name: e1.load_dataset(name) for name in ('big', 'mp')}
    _s9_paths, s9_atoms = e1.build_s9(data, 'sentence')
    seg_atoms = e1.build_seg_atoms(data)
    _pool_paths, pool_atoms, _raw = e1.build_pool_paths(
        data, 'margin_rank', 5)
    log(f'原子 s9{len(s9_atoms)} seg{len(seg_atoms)} pool{len(pool_atoms)}'
        f' 保護 s9{sum(a["protected"] for a in s9_atoms)}'
        f' seg{sum(a["protected"] for a in seg_atoms)}'
        f' pool{sum(a["protected"] for a in pool_atoms)}')

    items = {}
    for name in ('big', 'mp'):
        cc_items = load_items(name)
        items[name] = {i: Item(name, i, cc_items[i]) for i in cc_items}
        cls = collections.Counter(it.base_class for it in items[name].values())
        sub = collections.Counter(it.base_sub for it in items[name].values()
                                  if it.base_class == '誤り')
        err = [it for it in items[name].values() if it.base_class == '誤り']
        taps = [it.base_measure['taps'] for it in err
                if not it.base_measure['absent']]
        print(f'== {name} 古典1位基準 n={len(items[name])} '
              f'exact{cls["exact"]} 許容{cls["許容"]} 誤り{cls["誤り"]}'
              f'（安い{sub["安い"]}/中くらい{sub["中くらい"]}/高い{sub["高い"]}） '
              f'誤り総手数{sum(taps)} 平均{sum(taps) / len(taps):.2f} '
              f'absent{len(err) - len(taps)} '
              f'チップ連結不一致{sum(not it.concat_ok for it in items[name].values())}件')
    log('基準測定完了')

    # 判別器: S9のみ学習と、全源共同学習
    probs_s9 = {seed: e1.cv_probs(s9_atoms, seed) for seed in SEEDS}
    log('判別器 S9のみ学習完了')
    all_atoms = s9_atoms + seg_atoms + pool_atoms
    probs_all = {seed: e1.cv_probs(all_atoms, seed) for seed in SEEDS}
    log('判別器 共同（s9+seg+pool）学習完了')

    variants = [
        # (表示名, 原子, 確率, mode)
        ('実験1 S9のみ（S9判別器・チップ内合成）', s9_atoms, probs_s9,
         'combine'),
        ('橋渡し S9のみ（共同判別器・最高p1件）', s9_atoms, probs_all,
         'max1'),
        ('実験2 s9+seg（共同判別器・最高p1件）', s9_atoms + seg_atoms,
         probs_all, 'max1'),
        ('実験2 s9+pool5（共同判別器・最高p1件）', s9_atoms + pool_atoms,
         probs_all, 'max1'),
        ('実験2 s9+seg+pool5（共同判別器・最高p1件）', all_atoms,
         probs_all, 'max1'),
    ]
    results = {}
    for label, atoms, probs, mode in variants:
        abi = e1.atoms_by_item(atoms)
        per_seed = {name: {seed: {} for seed in SEEDS}
                    for name in ('big', 'mp')}
        for seed in SEEDS:
            for name in ('big', 'mp'):
                sub_abi = {i: abi.get((name, i), []) for i in items[name]}
                for th in THRESHOLDS:
                    per_seed[name][seed][th] = evaluate(
                        items[name], sub_abi, probs[seed], th, mode)
        results[label] = per_seed
        print(f'== {label}')
        print_variant(label.split('（')[0], per_seed)
        log(f'{label} 完了')

    print('== 実験3 複数チップ・一括操作上限')
    print_multi('実験1 S9のみ', results[variants[0][0]])
    print_multi('実験2 s9+seg+pool5', results[variants[-1][0]])
    print('注: seg/pool原子は実機未生成のため実験2は「生成すれば」の上限。'
          '印ゲート通過分も繰り上げとして数えた（実機は印1手でさらに安い）。'
          '雑音は手数に算入していない（壊しゼロ前提、precision側で読む）。')
    log('完了')


if __name__ == '__main__':
    main()
