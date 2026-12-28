#!/usr/bin/env python3
"""残る安い・高いの組成と区切り/absent/順位の上限（影評価、2026-12-29）。

three_class_shadow（分類）・chip_cost_shadow（ChipCost.measure）・
e1_device_pool_shadow（E1 s9+segチャンク p>0.75 seed0）を再利用し、
次を集計のみで出す（報告用80対不使用、原文出力禁止、既定挙動不変）。

1. E1(seed0)と古典1位の安い/中くらい/高い内訳: 間違ったチップ数、
   区切り操作数、最大順位帯（<=8/<=24/<=80/>80）、総手数。big/mp別。
2. 区切り操作>=1の誤りで、区切り変更を含むseg原子が正解区間を覆う
   割合と、覆うのに採用されなかった理由（p帯/保護/重なり）。
   覆う = 原子の読み区間[a,b)・表記tについて、正解の接頭辞が読み
   [0,a)、t、接尾辞が読み[b,n) をそれぞれラティス+かなでタイリング
   できる代替表記が存在すること（t自体のラティス可否は別に数える）。
   強制採用（重なる採用原子を外して入れる）した場合の上限も併記。
   absent（高い・absent）は詰まる位置から型を集計する。
3. 下段順位の上限: 間違ったチップ（measureの最小手数DP経路上の
   区間）の推定順位>24の件数、順位を2にできた場合の手数削減と
   中くらい->安い移行、辞書順（単語コスト順+10、かなは10、
   単一辺でない表記は辞書列に無い）だけの場合のスクロール帯件数。
   注意: delta順位推定は帯が最大25で頭打ちのため、推定順位>80は
   定義上出ない。スクロール帯は辞書順側で読む。
4. 安い合計（安い+中くらい）のうち1チップだけ間違い・順位<=8の層と
   複数チップ層。

使い方: cheap_high_composition_shadow.py
"""
import collections
import os
import statistics
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import chip_cost_shadow as ccmod
import e1_device_pool_shadow as e1
from chip_cost_shadow import ChipCost, chip_class, load_items, tiling_of, to_katakana
from ev2 import nfkc
from lattice_teacher_shadow import is_exact
from three_class_shadow import Classifier, classify

T0 = time.time()
SUBS = ('安い', '中くらい', '高い')


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


def fmt_counter(c, order=None):
    keys = order if order is not None else sorted(c, key=str)
    return ' '.join(f'{k}:{c[k]}' for k in keys if c.get(k)) or 'なし'


# ---------- measure の最小手数DP経路を区間単位で復元 ----------
def dict_rank(cc, a, b, surf):
    """辞書順だけの下段順位（rank_estimate の辞書部分と同一条件）。

    かな/カタカナは10、同読み辞書語は単語コスト順+10（300以内のみ）。
    単一辺でない表記・300超は辞書列に無いとして None。
    """
    reading = cc.reading[a:b]
    rank = 10 if surf in (reading, to_katakana(reading)) else None
    exact = cc.exact.get((a, b), {})
    if surf in exact:
        order = sorted(exact.values()).index(exact[surf]) + 1
        if order <= 300:
            rank = order + 10 if rank is None else min(rank, order + 10)
    return rank


def detail_segments(cc, chips, exp_list):
    """ChipCost.measure の区切り操作ありDPを前任付きで再現し区間列を返す。

    戻り値 (measure相当dict, [区間dict])。absentなら (None, [])。
    区間dict: a,b,rank,dict_rank,search,bops,wrong
    """
    bounds = {0, cc.n}
    for s, e, _ in chips:
        bounds.add(s)
        bounds.add(e)
    chip_at = {s: (e, surf) for s, e, surf in chips}
    best = None  # (taps,bops,wrong,max_rank, segments)
    for exp0 in exp_list:
        exp = nfkc(exp0)
        INF = (10 ** 9,) * 4
        dist = {(0, 0): (0, 0, 0, 0)}
        back = {}
        for pos in range(cc.n + 1):
            states = [(gp, v) for (p, gp), v in list(dist.items()) if p == pos]
            for gp, (taps, bops, wrong, mr) in states:
                if pos >= cc.n:
                    continue
                for b, tsurf, tcost in cc.target_segments(pos, exp, gp):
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
                        seg = dict(a=pos, b=b, rank=None, dict_rank=None,
                                   search=0, bops=0, wrong=False)
                    else:
                        rank = cc.rank_estimate(pos, b, tsurf, tcost)
                        if rank is None:
                            continue
                        search = 0 if rank <= 8 else 1 if rank <= 24 else \
                            2 if rank <= 80 else 3
                        cand = (taps + seg_bops + 2 + search,
                                bops + seg_bops, wrong + 1, max(mr, rank))
                        seg = dict(a=pos, b=b, rank=rank,
                                   dict_rank=dict_rank(cc, pos, b, tsurf),
                                   search=search, bops=seg_bops, wrong=True)
                    key = (b, gp + len(nfkc(tsurf)))
                    if cand < dist.get(key, INF):
                        dist[key] = cand
                        back[key] = ((pos, gp), seg)
        end = dist.get((cc.n, len(exp)))
        if end is None or (best is not None and end >= best[:4]):
            continue
        segs, st = [], (cc.n, len(exp))
        while st != (0, 0):
            prev, seg = back[st]
            segs.append(seg)
            st = prev
        best = end + (segs[::-1],)
    if best is None:
        return None, []
    taps, bops, wrong, mr, segs = best
    return dict(taps=taps, boundary_ops=bops, wrong_chips=wrong,
                max_rank=mr, absent=False), segs


def sub_of_measure(m):
    """measure相当dict -> 安い/中くらい/高い（three_classの内訳と同一）。"""
    cls = chip_class(m)
    if cls.startswith('chip_high'):
        return '高い'
    return '安い' if cls == 'chip_cheap' else '中くらい'


# ---------- 行の構築 ----------
def build_rows(items, outs):
    rows = []
    for i, it in items.items():
        r, o = it['row'], outs[i]
        if is_exact(o, r['exp']):
            rows.append(dict(id=i, out=o, main='exact', sub='exact',
                             measure=None, segs=[]))
            continue
        chips = tiling_of(it['cc'], r['reading'], o, it['draft'])
        m = it['cc'].measure(chips, r['exp'])
        main, sub = classify(o, r['exp'], m)
        if sub == '高い・absent':
            sub = '高い'
        elif sub == '高い・手数/区切り':
            sub = '高い'
        det, segs = (None, []) if m['absent'] else \
            detail_segments(it['cc'], chips, r['exp'])
        if det is not None:
            assert (det['taps'], det['boundary_ops'], det['wrong_chips'],
                    det['max_rank']) == (m['taps'], m['boundary_ops'],
                                         m['wrong_chips'], m['max_rank']), \
                'detail DPがmeasureと不一致'
        rows.append(dict(id=i, out=o, main=main, sub=sub, measure=m,
                         segs=segs))
    return rows


def rank_band(m):
    if m['absent']:
        return 'absent'
    r = m['max_rank']
    return '<=8' if r <= 8 else '9-24' if r <= 24 else \
        '25-80' if r <= 80 else '>80'


# ---------- 1. 組成 ----------
def composition(label, rows):
    main = collections.Counter(r['main'] for r in rows)
    print(f'== {label} n={len(rows)} exact{main["exact"]} 許容{main["許容"]}'
          f' 安い合計{main["安い"]} 高い{main["高い"]}')
    for sub in SUBS:
        sub_rows = [r for r in rows if r['sub'] == sub]
        if not sub_rows:
            print(f'  {sub} 0')
            continue
        wrong = collections.Counter(
            'absent' if r['measure']['absent']
            else str(min(r['measure']['wrong_chips'], 4)) +
            ('+' if r['measure']['wrong_chips'] >= 4 else '')
            for r in sub_rows)
        bops = collections.Counter(
            'absent' if r['measure']['absent']
            else str(min(r['measure']['boundary_ops'], 3)) +
            ('+' if r['measure']['boundary_ops'] >= 3 else '')
            for r in sub_rows)
        bands = collections.Counter(rank_band(r['measure']) for r in sub_rows)
        taps = [r['measure']['taps'] for r in sub_rows
                if r['measure']['taps'] is not None]
        taps_dist = collections.Counter(
            str(t) if t <= 4 else '5-8' if t <= 8 else '9+' for t in taps)
        print(f'  {sub} {len(sub_rows)}'
              f'（absent{sum(r["measure"]["absent"] for r in sub_rows)}）'
              f' 間違いチップ[{fmt_counter(wrong)}]'
              f' 区切り操作[{fmt_counter(bops)}]'
              f' 最大順位帯[{fmt_counter(bands, ["<=8", "9-24", "25-80", ">80", "absent"])}]')
        if taps:
            print(f'    手数 合計{sum(taps)} 平均{sum(taps)/len(taps):.2f}'
                  f' 中央値{statistics.median(taps)} 最大{max(taps)}'
                  f' 分布[{fmt_counter(taps_dist, ["2", "3", "4", "5-8", "9+"])}]')
    err = [r for r in rows if r['sub'] in SUBS]
    taps = [r['measure']['taps'] for r in err if r['measure']['taps'] is not None]
    print(f'  誤り合計{len(err)} 手数合計{sum(taps)}'
          f'（absent{sum(r["measure"]["absent"] for r in err)}件は手数なし）')


# ---------- 4. あと1手層 ----------
def one_chip_layer(label, rows):
    for scope_name, scope in (
            ('安い合計', [r for r in rows if r['sub'] in ('安い', '中くらい')]),
            ('安いのみ', [r for r in rows if r['sub'] == '安い']),
            ('中くらいのみ', [r for r in rows if r['sub'] == '中くらい'])):
        if not scope:
            continue
        one = [r for r in scope if r['measure']['wrong_chips'] == 1]
        one8 = [r for r in one if r['measure']['max_rank'] <= 8]
        one8b0 = [r for r in one8 if r['measure']['boundary_ops'] == 0]
        multi = [r for r in scope if r['measure']['wrong_chips'] >= 2]
        print(f'  {label} {scope_name}{len(scope)}:'
              f' 1チップ{len(one)}（うち順位<=8 {len(one8)}、'
              f'区切り0も {len(one8b0)}、順位9-24 '
              f'{sum(9 <= r["measure"]["max_rank"] <= 24 for r in one)}、'
              f'順位>24 {sum(r["measure"]["max_rank"] > 24 for r in one)}）'
              f' 複数チップ{len(multi)}'
              f'（2:{sum(r["measure"]["wrong_chips"] == 2 for r in multi)}'
              f' 3:{sum(r["measure"]["wrong_chips"] == 3 for r in multi)}'
              f' 4+:{sum(r["measure"]["wrong_chips"] >= 4 for r in multi)}）')


# ---------- 3. 順位の上限 ----------
def rank_ceiling(label, rows):
    err = [r for r in rows if r['sub'] in SUBS and not r['measure']['absent']]
    wrong_segs = [(r, s) for r in err for s in r['segs'] if s['wrong']]
    gt24 = [(r, s) for r, s in wrong_segs if s['rank'] > 24]
    gt8 = [(r, s) for r, s in wrong_segs if s['rank'] > 8]
    print(f'== {label} 順位上限: 誤り（absent除く）{len(err)}件'
          f' 間違ったチップ{len(wrong_segs)}個'
          f' 順位分布[{fmt_counter(collections.Counter(str(s["rank"]) for _, s in wrong_segs))}]')
    print(f'  順位>24 チップ{len(gt24)}個 / 件{len({r["id"] for r, _ in gt24})}件'
          f'（内訳クラス{dict(collections.Counter(r["sub"] for r, _ in gt24))}）'
          f' 順位9-24 チップ{len(gt8) - len(gt24)}個'
          f' 探索手数合計{sum(s["search"] for _, s in wrong_segs)}手')
    # 順位を2にできた場合（全間違いチップ / >24だけ）
    for name, pred in (('全チップ順位->2', lambda s: True),
                       ('順位>24だけ->2', lambda s: s['rank'] > 24)):
        saved = 0
        trans = collections.Counter()
        for r in err:
            m = r['measure']
            save = sum(s['search'] for s in r['segs']
                       if s['wrong'] and pred(s))
            saved += save
            new_m = dict(m, taps=m['taps'] - save,
                         max_rank=min(m['max_rank'], 2) if name.startswith('全')
                         else m['max_rank'])
            # >24だけの場合は最大順位が24以下に下がる（他チップは<=24前提で近似せず再計算）
            if not name.startswith('全'):
                ranks = [2 if s['rank'] > 24 else s['rank']
                         for s in r['segs'] if s['wrong']]
                new_m['max_rank'] = max(ranks) if ranks else 0
            trans[(r['sub'], sub_of_measure(new_m))] += 1
        moves = {f'{a}->{b}': v for (a, b), v in sorted(trans.items()) if a != b}
        print(f'  {name}: 手数削減{saved}手 クラス移行{moves or "なし"}')
    # 辞書順だけ
    d_none = [(r, s) for r, s in wrong_segs if s['dict_rank'] is None]
    d_gt80 = [(r, s) for r, s in wrong_segs
              if s['dict_rank'] is not None and s['dict_rank'] > 80]
    d_25_80 = [(r, s) for r, s in wrong_segs
               if s['dict_rank'] is not None and 25 <= s['dict_rank'] <= 80]
    d_9_24 = [(r, s) for r, s in wrong_segs
              if s['dict_rank'] is not None and 9 <= s['dict_rank'] <= 24]
    d_le8 = [(r, s) for r, s in wrong_segs
              if s['dict_rank'] is not None and s['dict_rank'] <= 8]
    print(f'  辞書順のみ: チップ順位帯 <=8:{len(d_le8)} 9-24:{len(d_9_24)}'
          f' 25-80:{len(d_25_80)} >80(スクロール):{len(d_gt80)}'
          f' 辞書列に無い:{len(d_none)}')
    print(f'    件数: スクロール帯(>80)を含む{len({r["id"] for r, _ in d_gt80})}件'
          f' 25以上を含む{len({r["id"] for r, _ in d_gt80 + d_25_80})}件'
          f' 辞書列に無いチップを含む{len({r["id"] for r, _ in d_none})}件'
          f'（クラス内訳{dict(collections.Counter(r["sub"] for r, _ in d_none))}）')
    # 辞書順のみで全チップ得られる件の手数差
    obtainable, delta_taps, dict_trans = 0, 0, collections.Counter()
    for r in err:
        segs = [s for s in r['segs'] if s['wrong']]
        if any(s['dict_rank'] is None for s in segs):
            dict_trans[(r['sub'], 'absent化')] += 1
            continue
        obtainable += 1
        d_search = sum(0 if s['dict_rank'] <= 8 else 1 if s['dict_rank'] <= 24
                       else 2 if s['dict_rank'] <= 80 else 3 for s in segs)
        delta_taps += d_search - sum(s['search'] for s in segs)
        new_m = dict(r['measure'],
                     taps=r['measure']['taps'] - sum(s['search'] for s in segs)
                     + d_search,
                     max_rank=max([s['dict_rank'] for s in segs], default=0))
        dict_trans[(r['sub'], sub_of_measure(new_m))] += 1
    moves = {f'{a}->{b}': v for (a, b), v in sorted(dict_trans.items()) if a != b}
    print(f'    辞書順のみで直せる{obtainable}/{len(err)}件'
          f' その手数差（辞書-推定）{delta_taps:+d}手 クラス移行{moves or "なし"}')


# ---------- 2a. seg原子の被覆 ----------
def tileable(cc, a, b, surf, cache):
    """読み[a,b)が表記surfにラティス辺（最大4辺連結の繰り返し）+かなで
    タイリングできるか。"""
    key = (a, b, surf)
    if key in cache:
        return cache[key]
    seen, stack = {(a, 0)}, [(a, 0)]
    ok = False
    while stack and not ok:
        pos, gp = stack.pop()
        if pos == b and gp == len(surf):
            ok = True
            break
        if pos >= b or gp > len(surf):
            continue
        for nb, tsurf, _c in cc.target_segments(pos, surf, gp):
            if nb <= b:
                st = (nb, gp + len(nfkc(tsurf)))
                if st not in seen:
                    seen.add(st)
                    stack.append(st)
    cache[key] = ok
    return ok


def atom_reading_span(it, atom):
    """seg原子の表面位置を古典タイリング経由で読み区間に写す。"""
    pos2read = {0: 0}
    pos = 0
    for s, e, surf in it['classical']:
        pos += len(surf)
        pos2read[pos] = e
    if atom['i1'] in pos2read and atom['i2'] in pos2read:
        return pos2read[atom['i1']], pos2read[atom['i2']]
    return None


def covering_atoms(cc, exp_list, it, atoms):
    """正解区間を覆うseg原子を (原子, 区切り変更か, t自体ラティス可か) で返す。"""
    cache = {}
    out = []
    for atom in atoms:
        if atom['source'] != 'seg':
            continue
        span = atom_reading_span(it, atom)
        if span is None:
            continue
        a, b = span
        t = nfkc(atom['t_chunk'])
        covered = False
        for exp0 in exp_list:
            exp = nfkc(exp0)
            start = 0
            while True:
                gp = exp.find(t, start)
                if gp < 0:
                    break
                if tileable(cc, 0, a, exp[:gp], cache) and \
                        tileable(cc, b, cc.n, exp[gp + len(t):], cache):
                    covered = True
                    break
                start = gp + 1
            if covered:
                break
        if covered:
            out.append((atom, atom['feats'][53] > 0.5,
                        tileable(cc, a, b, t, cache)))
    return out


def p_band(p):
    return '<=0.25' if p <= 0.25 else '0.25-0.5' if p <= 0.5 else \
        '0.5-0.75' if p <= 0.75 else '>0.75'


def seg_coverage(label, name, rows, chip_items, e1_items, abi, probs, taken_map):
    err = [r for r in rows if r['sub'] in SUBS
           and not r['measure']['absent']
           and r['measure']['boundary_ops'] >= 1]
    print(f'== {label} 区切り操作>=1の誤り{len(err)}件'
          f'（クラス{dict(collections.Counter(r["sub"] for r in err))}、'
          f'区切り操作数{dict(sorted(collections.Counter(r["measure"]["boundary_ops"] for r in err).items()))}）')
    if not err:
        return
    cat = collections.Counter()
    p_bands = collections.Counter()
    reasons = collections.Counter()
    labels = collections.Counter()
    forced_trans = collections.Counter()
    forced_bops = collections.Counter()
    forced_gain = collections.Counter()
    for r in err:
        i = r['id']
        it, cit = e1_items[i], chip_items[i]
        atoms = abi.get((name, i), [])
        cov = covering_atoms(cit['cc'], cit['row']['exp'], it, atoms)
        cov_b = [(a, lat) for a, is_b, lat in cov if is_b]
        taken = taken_map.get(i, [])
        taken_keys = {(a['i1'], a['i2'], nfkc(a['t_chunk'])) for a in taken}

        def adopted(atom):
            return (atom['i1'], atom['i2'], nfkc(atom['t_chunk'])) in taken_keys

        if not cov:
            cat['覆うseg原子なし'] += 1
            continue
        if not cov_b:
            cat['覆うsegあり・区切り変更なしのみ'] += 1
            continue
        cat['覆う区切り変更segあり'] += 1
        if any(adopted(a) for a, _ in cov_b):
            cat['うち採用済み（等価原子含む）'] += 1
            continue
        # 未採用: 最大pの覆う原子で理由を見る
        best_atom, best_lat = max(cov_b, key=lambda x: probs.get(id(x[0]), 0.0))
        p = probs.get(id(best_atom), 0.0)
        p_bands[p_band(p)] += 1
        labels[best_atom['label']] += 1
        if best_atom['protected']:
            reasons['最大p原子が保護区間'] += 1
        elif p <= 0.75:
            reasons['p<=0.75で不採用'] += 1
        elif any(a['i1'] < t['i2'] and t['i1'] < a['i2']
                 for a, _ in cov_b if probs.get(id(a), 0.0) > 0.75
                 and not a['protected'] for t in taken):
            reasons['p>0.75だが採用原子と重なり'] += 1
        else:
            reasons['p>0.75・重なりなし（全部かなガード等）'] += 1
        if not best_lat:
            reasons['（参考）最大p原子の表記自体はラティスに無い'] += 1
        # 強制採用の上限: 重なる採用原子を外し最大pの覆う原子を入れる
        kept = [t for t in taken
                if not (best_atom['i1'] < t['i2'] and t['i1'] < best_atom['i2'])]
        out = e1.apply_atoms(it['base'], kept + [best_atom])
        chips = tiling_of(cit['cc'], cit['row']['reading'], out, cit['draft'])
        m = cit['cc'].measure(chips, cit['row']['exp'])
        main2, sub2 = classify(out, cit['row']['exp'], m)
        sub2 = {'高い・absent': '高い', '高い・手数/区切り': '高い'}.get(sub2, sub2)
        forced_trans[(r['sub'], main2 if main2 in ('exact', '許容') else sub2)] += 1
        if m['absent']:
            forced_bops['absent化'] += 1
        elif m['boundary_ops'] == 0:
            forced_bops['区切り操作0に'] += 1
        elif m['boundary_ops'] < r['measure']['boundary_ops']:
            forced_bops['区切り操作減少（残あり）'] += 1
        else:
            forced_bops['区切り操作不変・増加'] += 1
        forced_gain['exact化' if main2 == 'exact' else
                    '許容化' if main2 == '許容' else '誤りのまま'] += 1
    n = len(err)
    for k, v in cat.items():
        print(f'  {k}: {v} ({v/n:.1%})')
    if p_bands:
        print(f'  未採用の最大p帯[{fmt_counter(p_bands, ["<=0.25", "0.25-0.5", "0.5-0.75", ">0.75"])}]'
              f' 最大p原子ラベル（1直し/0壊し/-1中立）{dict(sorted(labels.items()))}')
        print(f'  未採用理由{dict(reasons)}')
        print(f'  強制採用（最大p原子）: クラス移行'
              f'{ {f"{a}->{b}": v for (a, b), v in sorted(forced_trans.items())} }'
              f' 区切り{dict(forced_bops)} {dict(forced_gain)}')


# ---------- 2b. absentの型 ----------
def absent_types(name, rows_by_system, chip_items, e1_items):
    absent_ids = {}
    for system, rows in rows_by_system.items():
        for r in rows:
            if r['sub'] == '高い' and r['measure']['absent']:
                absent_ids.setdefault(r['id'], []).append(system)
    print(f'== {name} 高い・absent {len(absent_ids)}件'
          f'（システム別{ {s: sum(s in v for v in absent_ids.values()) for s in rows_by_system} }）')
    if not absent_ids:
        return
    types = collections.Counter()
    frontier = collections.Counter()
    remain = collections.Counter()
    next_kind = collections.Counter()
    seg_tile = collections.Counter()
    for i in absent_ids:
        cit, it = chip_items[i], e1_items[i]
        cc = cit['cc']
        surf_set = {nfkc(s) for (_a, _b, s) in cc.edges}
        # 最も進める代替表記で詰まりを見る
        best = None  # (gp, pos, exp)
        for exp0 in cit['row']['exp']:
            exp = nfkc(exp0)
            seen, stack = {(0, 0)}, [(0, 0)]
            while stack:
                pos, gp = stack.pop()
                if best is None or (gp, pos) > (best[0], best[1]):
                    best = (gp, pos, exp)
                if pos >= cc.n:
                    continue
                for b, tsurf, _c in cc.target_segments(pos, exp, gp):
                    st = (b, gp + len(nfkc(tsurf)))
                    if st not in seen:
                        seen.add(st)
                        stack.append(st)
        gp, pos, exp = best
        rest = exp[gp:]
        frontier['先頭で詰まる' if gp == 0 else
                 '読みを使い切って残る' if pos >= cc.n else '途中で詰まる'] += 1
        remain['残り1字' if len(rest) == 1 else
               '残り2-3字' if len(rest) <= 3 else '残り4字以上'] += 1
        ch = rest[0] if rest else ''
        next_kind['漢字' if ccmod.KANJI.match(ch) else
                  'ひらがな' if 'ぁ' <= ch <= 'ゖ' else
                  'カタカナ' if 'ァ' <= ch <= 'ヺ' else 'その他'] += 1
        # 残りの接頭辞としてラティスのどこかにある表記の最長
        longest = 0
        for L in range(min(len(rest), 8), 0, -1):
            if rest[:L] in surf_set:
                longest = L
                break
        any_edge_at_pos = any(s == pos for (s, _e, _s) in cc.edges)
        if pos >= cc.n:
            types['読みを使い切って正解が残る（読み不足型）'] += 1
        elif longest == 0:
            types['正解の次の字を含む表記がラティスに無い（辞書に無い型）'] += 1
        elif longest >= 2:
            types['表記はラティスにあるが読み区間/位置が合わない型'] += 1
        elif not any_edge_at_pos:
            types['詰まる読み位置から始まる辺が無い（読み区間が無い型）'] += 1
        else:
            types['1字表記のみ存在・語として合わない型'] += 1
        # 区間記録（pool由来）でタイリングできるか
        seg_edges = {(r['s'], r['e'], nfkc(r['surf'])) for r in it['segs']}
        ok = False
        for exp0 in cit['row']['exp']:
            exp = nfkc(exp0)
            seen, stack = {(0, 0)}, [(0, 0)]
            while stack and not ok:
                p, g = stack.pop()
                if p == cc.n and g == len(exp):
                    ok = True
                    break
                for (s, e, surf) in seg_edges:
                    if s == p and exp.startswith(surf, g):
                        st = (e, g + len(surf))
                        if st not in seen:
                            seen.add(st)
                            stack.append(st)
            if ok:
                break
        seg_tile['区間記録では作れる' if ok else '区間記録でも作れない'] += 1
    print(f'  型{dict(types)}')
    print(f'  詰まる位置{dict(frontier)} 残り{dict(remain)} 次の字{dict(next_kind)}'
          f' {dict(seg_tile)}')


def main():
    ccmod.GROUP_MODE = 'bunsetsu'
    ChipCost.rank_mode = 'delta'
    chip_items = {name: load_items(name) for name in ('big', 'mp')}
    log('チップ手数用データ読み込み完了')
    data = {name: e1.load_dataset(name) for name in ('big', 'mp')}
    _paths, s9_atoms = e1.build_s9(data, 'sentence')
    seg_atoms = e1.build_seg_atoms(data)
    atoms = s9_atoms + seg_atoms
    # feats[53]=区切り変更, feats[57]=span既知（segのみ1）の前提を検証
    assert all(len(a['feats']) > 57 for a in atoms)
    assert all(a['feats'][57] == 1.0 for a in seg_atoms)
    assert all(a['feats'][57] == 0.0 for a in s9_atoms)
    log(f'E1原子 s9{len(s9_atoms)} seg{len(seg_atoms)}'
        f'（区切り変更seg{sum(a["feats"][53] > 0.5 for a in seg_atoms)}）')
    probs = e1.cv_probs(atoms, 0)
    abi = e1.atoms_by_item(atoms)
    log('E1 seed0 判別器完了')

    for name in ('big', 'mp'):
        classical = {i: it['pool']['final']
                     for i, it in chip_items[name].items()}
        e1_outs, taken_map = {}, {}
        for i, it in data[name].items():
            e1_outs[i], taken_map[i] = e1.chunk_out_item(
                it, abi.get((name, i), []), probs, 0.75)
        rows = {
            '古典1位': build_rows(chip_items[name], classical),
            'E1 seed0': build_rows(chip_items[name], e1_outs),
        }
        for system, rws in rows.items():
            composition(f'{name} {system}', rws)
        print(f'-- {name} あと1手層')
        for system, rws in rows.items():
            one_chip_layer(system, rws)
        for system, rws in rows.items():
            rank_ceiling(f'{name} {system}', rws)
        # 区切り: E1主・古典参考（採用判定はどちらもE1 seed0の採用集合）
        seg_coverage(f'{name} E1 seed0', name, rows['E1 seed0'],
                     chip_items[name], data[name], abi, probs, taken_map)
        seg_coverage(f'{name} 古典1位（参考・採用集合はE1）', name,
                     rows['古典1位'], chip_items[name], data[name],
                     abi, probs, taken_map)
        absent_types(name, rows, chip_items[name], data[name])
        log(f'{name} 完了')
    log('完了')


if __name__ == '__main__':
    main()
