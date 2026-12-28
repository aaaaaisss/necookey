#!/usr/bin/env python3
"""判別器へlat由来chunk素性を追加した場合の交差検証（2026-12-28、影評価のみ）。

問い: S9 chunk候補条件を区間候補（segments.tsv）・画面表現から
全ラティス表記（.lattice.tsv の表記集合）まで緩めると、新しく入る
lat由来chunkを判別器が拾えるか。lat由来かどうか・latコスト差・
区間候補有無等の素性を足すと、緩和の副作用（壊し）を抑えられるか。

比較条件（同一fold・同一古典・同一学習設定、壊し2倍重み）:
  A 従来条件+従来素性   : 区間候補/画面にあるchunkだけ（従来の判別器）
  B 緩和+従来素性       : lat表記まで緩めるが素性は従来のまま（緩和単独の効果）
  C 緩和+lat素性        : 本命
  D 従来条件+lat素性    : lat素性自体の効果分離
データ: big4000（文脈なし）+ 最小対調整用252（左+画面、notation除く）。
古典は eval-out14（pool200_big / mp_base）、ラティスは eval-out7 enum256_pool200
（lattice_teacher_shadow.py と同じ組み合わせ）。S9は big=eval-out9、mp=eval-out8。
CVは文単位（最小対は対単位）5-fold、fold割当は全条件で共通。
報告用80対は使わない。既定挙動は変えない。事例原文は出力しない（集計のみ）。
"""
import collections
import gc
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from s9_verify import load_big, load_mp, load_pool, load_s9, metrics, fix_break, TOOLS
from ev2 import nfkc  # s9_verify が eval_border を sys.path へ入れる
from s9_discriminator import (extract, load_segment_records, train_logreg,
                              predict, FEAT_NAMES)

LAT_FEAT_NAMES = [
    's_seg_known', 'c_seg_known', 's_lat_surf', 'c_lat_surf', 'lat_only',
    's_tile_lat', 'c_tile_lat',
    's_lat_cost_k', 'c_lat_cost_k', 'lat_cost_diff_k', 'lat_cost_diff_known',
    's_tile_cost_k', 'c_tile_cost_k', 'tile_cost_diff_k', 'tile_diff_known',
    's_lat_edge_count_log', 's_lat_span_variants',
    'lat_only_x_logmargin', 'lat_only_x_context',
]

SETS = {
    'big': dict(rows=load_big, has_context=False,
                pool=f'{TOOLS}/eval-out14/pool200_big.pool.tsv',
                segments=f'{TOOLS}/eval-out14/pool200_big.segments.tsv',
                lattice=f'{TOOLS}/eval-out7/big_enum256_pool200.lattice.tsv',
                s9=f'{TOOLS}/eval-out9/big_s9.out.tsv'),
    'mp': dict(rows=load_mp, has_context=True,
               pool=f'{TOOLS}/eval-out14/mp_base.pool.tsv',
               segments=f'{TOOLS}/eval-out14/mp_base.segments.tsv',
               lattice=f'{TOOLS}/eval-out7/mp_enum256_pool200.lattice.tsv',
               s9=f'{TOOLS}/eval-out8/s9_ctx.out.tsv'),
}


def load_lattice_index(path, ids):
    """id -> (表記統計, 開始位置別辺)。表記はNFKC、コストはadjustedScore最小値。

    表記統計: surf -> [min_cost, edge_count, {span,...}]
    辺: start -> [(end, surf, cost)]（タイリング可否・最小タイリングコスト用）
    """
    stats = collections.defaultdict(dict)
    by_start = collections.defaultdict(lambda: collections.defaultdict(list))
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 11 or f[9] in ('BOS', 'EOS') or f[0] not in ids:
            continue
        surf = nfkc(f[4])
        if not surf:
            continue
        s, e, cost = int(f[1]), int(f[2]), int(f[5])
        st = stats[f[0]].get(surf)
        if st is None:
            stats[f[0]][surf] = [cost, 1, {(s, e)}]
        else:
            st[0] = min(st[0], cost)
            st[1] += 1
            st[2].add((s, e))
        by_start[f[0]][s].append((e, surf, cost))
    return stats, by_start


def tile_cost(edges_by_start, target):
    """target表記を読み位置で連続するラティス辺の連結で作る最小コスト（無ければNone）。

    chunkの読み区間は未知のため、文中のどこかで作れるかを見る
    （表記そのものがラティス語彙で構成可能かの代理）。
    """
    if not target:
        return None
    from functools import lru_cache

    # 状態 (読み位置, 文字位置)。文字位置が必ず進むのでDAG。
    memo = {}

    def dp(pos, ci):
        if ci == len(target):
            return 0
        key = (pos, ci)
        if key in memo:
            return memo[key]
        best = None
        for e, surf, cost in edges_by_start.get(pos, ()):
            if target.startswith(surf, ci):
                rest = dp(e, ci + len(surf))
                if rest is not None:
                    v = cost + rest
                    if best is None or v < best:
                        best = v
        memo[key] = best
        return best

    # 開始位置は全位置を試す（dpのメモは開始位置ごとに共有できる）
    best = None
    for start in edges_by_start:
        v = dp(start, 0)
        if v is not None and (best is None or v < best):
            best = v
    return best


def make_lat_feat_fn(stats, by_start):
    cache = {}

    def tile(i, surf):
        key = (i, surf)
        if key not in cache:
            cache[key] = tile_cost(by_start.get(i, {}), surf)
        return cache[key]

    def fn(i, c_chunk, s_chunk, s_rec, c_rec, chunk_margin, hc, in_screen):
        st = stats.get(i, {})
        s_st = st.get(nfkc(s_chunk)) if s_chunk else None
        c_st = st.get(nfkc(c_chunk)) if c_chunk else None
        s_tile = tile(i, nfkc(s_chunk)) if s_chunk else None
        c_tile = tile(i, nfkc(c_chunk)) if c_chunk else None
        lat_only = 1.0 if (s_st is not None and s_rec is None) else 0.0
        both_cost = s_st is not None and c_st is not None
        both_tile = s_tile is not None and c_tile is not None
        return [
            1.0 if s_rec is not None else 0.0,
            1.0 if c_rec is not None else 0.0,
            1.0 if s_st is not None else 0.0,
            1.0 if c_st is not None else 0.0,
            lat_only,
            1.0 if s_tile is not None else 0.0,
            1.0 if c_tile is not None else 0.0,
            (s_st[0] / 1000.0) if s_st else 0.0,
            (c_st[0] / 1000.0) if c_st else 0.0,
            ((c_st[0] - s_st[0]) / 1000.0) if both_cost else 0.0,
            1.0 if both_cost else 0.0,
            (s_tile / 1000.0) if s_tile is not None else 0.0,
            (c_tile / 1000.0) if c_tile is not None else 0.0,
            ((c_tile - s_tile) / 1000.0) if both_tile else 0.0,
            1.0 if both_tile else 0.0,
            math.log1p(s_st[1]) if s_st else 0.0,
            min(len(s_st[2]), 10) / 5.0 if s_st else 0.0,
            lat_only * math.log1p(max(chunk_margin, 0.0)),
            lat_only * (1.0 if hc else 0.0),
        ]
    return fn


def load_items():
    """緩和条件で全chunkを抽出（素性=従来+lat）。従来条件は部分集合として復元する。"""
    items, datasets = [], {}
    for name, cfg in SETS.items():
        rows = cfg['rows']()
        pool = load_pool(cfg['pool'])
        segrec = load_segment_records(cfg['segments'])
        stats, by_start = load_lattice_index(cfg['lattice'], set(rows))
        lat_surfaces = {i: set(stats.get(i, ())) for i in rows}
        got = extract(rows, pool, segrec, load_s9(cfg['s9']),
                      cfg['has_context'], name,
                      lat_surfaces=lat_surfaces,
                      lat_feat_fn=make_lat_feat_fn(stats, by_start))
        items += got
        datasets[name] = (rows, pool)
        print(f'{name}: chunk={len(got)}')
        del stats, by_start, segrec
        gc.collect()
    return items, datasets


def old_condition(it):
    """従来の候補条件（区間候補か画面表現、空chunkは通過）を満たすか。"""
    return (not it['s_chunk']) or it['s_seg_known'] or it['in_screen']


def lat_only_new(it):
    """緩和で新しく入ったchunk（lat表記のみで通過）。"""
    return bool(it['s_chunk']) and it['s_in_lat'] \
        and not it['s_seg_known'] and not it['in_screen']


def run_cv(lab, feat_idx, fold_of):
    X = np.array([[it['feats'][j] for j in feat_idx] for it in lab], dtype=float)
    y = np.array([it['label'] for it in lab], dtype=float)
    groups = [f"{it['dataset']}:{it['group']}" for it in lab]
    oof = np.zeros(len(lab))
    for k in range(5):
        tr = np.array([fold_of[g] != k for g in groups])
        oof[~tr] = predict(train_logreg(X[tr], y[tr]), X[~tr])
    return oof


def sentence_eval(name, rows, pool, lab, probs, th):
    base = {i: pool[i]['final'] for i in rows}
    outs = dict(base)
    sel = [(it, p) for it, p in zip(lab, probs)
           if it['dataset'] == name and p >= th]
    for it, _ in sorted(sel, key=lambda z: -z[0]['i1']):
        cur = outs[it['id']]
        if cur[it['i1']:it['i2']] == it['c_chunk']:
            outs[it['id']] = cur[:it['i1']] + it['s_chunk'] + cur[it['i2']:]
    exact, err, allkana, high = metrics(rows, outs, pool)
    fix, brk, _ = fix_break(rows, base, outs)
    both = None
    if name == 'mp':
        pairs = collections.defaultdict(list)
        for i, r in rows.items():
            pairs[r['pair']].append(nfkc(outs[i]) in {nfkc(x) for x in r['exp']})
        both = sum(1 for v in pairs.values() if all(v))
    return dict(exact=exact, err=err, allkana=allkana, high=high,
                fix=fix, brk=brk, weighted=fix - 2 * brk, both=both)


def fmt_sentence(m):
    extra = f" 対両側={m['both']}/126" if m['both'] is not None else ''
    return (f"exact={m['exact']} 誤={m['err']} 全部かな化={m['allkana']} "
            f"高い={m['high']} 直し/壊し={m['fix']}/{m['brk']} "
            f"重み付き={m['weighted']:+d}{extra}")


def main():
    items, datasets = load_items()
    lab_all = [it for it in items if it['label'] >= 0 and not it['protected']]
    print(f"chunk総数={len(items)} ラベル付き={len(lab_all)} "
          f"fix={sum(it['label'] for it in lab_all)} "
          f"break={sum(1 - it['label'] for it in lab_all)} "
          f"neutral={sum(1 for it in items if it['label'] < 0)}")
    for name in SETS:
        for tag, pred in (('従来条件', old_condition), ('lat新規', lat_only_new)):
            sub = [it for it in lab_all if it['dataset'] == name and pred(it)]
            neu = [it for it in items if it['dataset'] == name and pred(it)
                   and it['label'] < 0]
            print(f"  {name} {tag}: ラベル付き={len(sub)} "
                  f"fix={sum(it['label'] for it in sub)} "
                  f"break={sum(1 - it['label'] for it in sub)} neutral={len(neu)}")

    # fold割当は緩和後の全ラベル付きchunkのグループで決め、全条件で共通にする
    groups = sorted({f"{it['dataset']}:{it['group']}" for it in lab_all})
    rng = np.random.RandomState(0)
    rng.shuffle(groups)
    fold_of = {g: k % 5 for k, g in enumerate(groups)}

    n_base = len(FEAT_NAMES)
    base_idx = list(range(n_base))
    full_idx = list(range(n_base + len(LAT_FEAT_NAMES)))
    lat_at = {nm: n_base + k for k, nm in enumerate(LAT_FEAT_NAMES)}
    lite_idx = base_idx + [lat_at[nm] for nm in (
        's_seg_known', 'lat_only', 'lat_cost_diff_k', 'lat_cost_diff_known',
        'tile_cost_diff_k', 'tile_diff_known',
        'lat_only_x_logmargin', 'lat_only_x_context')]
    only_idx = base_idx + [lat_at['lat_only'], lat_at['s_seg_known']]
    old_lab = [it for it in lab_all if old_condition(it)]
    conditions = [
        ('A 従来条件+従来素性', old_lab, base_idx),
        ('B 緩和+従来素性', lab_all, base_idx),
        ('C 緩和+lat素性', lab_all, full_idx),
        ('D 従来条件+lat素性', old_lab, full_idx),
        ('E 緩和+lat素性lite', lab_all, lite_idx),
        ('F 緩和+lat由来フラグのみ', lab_all, only_idx),
    ]
    for name, (rows, pool) in datasets.items():
        base = {i: pool[i]['final'] for i in rows}
        exact, err, allkana, high = metrics(rows, base, pool)
        extra = ''
        if name == 'mp':
            pairs = collections.defaultdict(list)
            for i, r in rows.items():
                pairs[r['pair']].append(nfkc(base[i]) in {nfkc(x) for x in r['exp']})
            extra = f" 対両側={sum(1 for v in pairs.values() if all(v))}/{len(pairs)}"
        print(f'\n{name} 古典: exact={exact}/{len(rows)} 誤={err} '
              f'全部かな化={allkana} 高い={high}{extra}')

    for label, lab, sl in conditions:
        probs = run_cv(lab, sl, fold_of)
        print(f'\n== {label}（ラベル付きchunk={len(lab)}）')
        for th in (0.5, 0.6, 0.7, 0.9):
            sel = [(it, p) for it, p in zip(lab, probs) if p >= th]
            fix = sum(it['label'] for it, _ in sel)
            brk = len(sel) - fix
            new_sel = [(it, p) for it, p in sel if lat_only_new(it)]
            nfix = sum(it['label'] for it, _ in new_sel)
            print(f'  chunk th={th}: 採用={len(sel)} fix={fix} break={brk} '
                  f'重み付き={fix - 2 * brk:+d} | うちlat新規採用={len(new_sel)} '
                  f'fix={nfix} break={len(new_sel) - nfix}')
            for name, (rows, pool) in datasets.items():
                print(f'    {name}: {fmt_sentence(sentence_eval(name, rows, pool, lab, probs, th))}')

    # fold割当のブレ確認: seed 0..4 の繰り返しCV（平均±sd）
    print('\n繰り返しCV seed0-4（文単位重み付き / chunk重み付き、平均±sd）')
    agg = {label: collections.defaultdict(list) for label, _, _ in conditions}
    for seed in range(5):
        gs = sorted({f"{it['dataset']}:{it['group']}" for it in lab_all})
        np.random.RandomState(seed).shuffle(gs)
        fo = {g: k % 5 for k, g in enumerate(gs)}
        for label, lab, idx in conditions:
            probs = run_cv(lab, idx, fo)
            for th in (0.5, 0.7):
                sel = [it for it, p in zip(lab, probs) if p >= th]
                fix = sum(it['label'] for it in sel)
                agg[label][f'chunk_w{th}'].append(fix - 2 * (len(sel) - fix))
                for name, (rows, pool) in datasets.items():
                    m = sentence_eval(name, rows, pool, lab, probs, th)
                    agg[label][f'{name}_w{th}'].append(m['weighted'])
                    if th == 0.7:
                        agg[label][f'{name}_exact'].append(m['exact'])
                        agg[label][f'{name}_high'].append(m['high'])
                        agg[label][f'{name}_allkana'].append(m['allkana'])
                        if m['both'] is not None:
                            agg[label]['mp_both'].append(m['both'])
    for label, _, _ in conditions:
        a = agg[label]
        def ms(key):
            v = np.array(a[key], dtype=float)
            return f'{v.mean():+.1f}±{v.std():.1f}'
        print(f"  {label}: chunk th.5 {ms('chunk_w0.5')} th.7 {ms('chunk_w0.7')} | "
              f"big文 th.5 {ms('big_w0.5')} th.7 {ms('big_w0.7')} "
              f"exact{np.mean(a['big_exact']):.1f} 高い{np.mean(a['big_high']):.1f} "
              f"かな化{np.mean(a['big_allkana']):.1f} | "
              f"mp文 th.5 {ms('mp_w0.5')} th.7 {ms('mp_w0.7')} "
              f"exact{np.mean(a['mp_exact']):.1f} 高い{np.mean(a['mp_high']):.1f} "
              f"対両側{np.mean(a['mp_both']):.1f}")

    # C の全データ学習係数（lat素性のみ）
    X = np.array([it['feats'] for it in lab_all], dtype=float)
    y = np.array([it['label'] for it in lab_all], dtype=float)
    w, b, mu, sd = train_logreg(X, y)
    print('\nC 全データ学習のlat素性係数（標準化後、大きい順）')
    for nm, coef in sorted(zip(LAT_FEAT_NAMES, w[n_base:]),
                           key=lambda z: -abs(z[1])):
        print(f'  {nm}: {coef:+.3f}')


if __name__ == '__main__':
    main()
