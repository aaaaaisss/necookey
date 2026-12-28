#!/usr/bin/env python3
"""経路候補を差分チャンク束として部分採用する中間単位の影評価（2026-12-28）。

既定挙動は変えない。報告用80対は使わない。個人ログは使わない。再推論なし
（Exner latfbキャッシュ再利用）。ベースは path_unit_shadow と同一:
辺offset後 seg3+bnd3crosslat+近傍both チャンク + wlogreg。

背景（前回）: big4000 古典 exact2519/高い90/全部かな60。
チャンクのみ+wlogreg p>0.75 exact2562-2567/高い80-82/重み+42〜+52。
経路単位+全部かなガード ハイブリッド p>0.75 exact2621-2622/高い77-80/
重み+30〜+39、mp対両側56-58。ガードなし経路は全部かな414+で崩れる。
高い90中 複数区間同時53、経路はあるが候補に無い56。

問い: 経路全体（全部採用か全部不採用か）と単独チャンクの中間単位
――経路候補の差分チャンクの部分集合――で、経路の複数区間同時修正の
利得を保ちつつ、悪い区間だけ落として壊し/全部かなを減らせるか。

中間単位の案（事前固定、閾値 p>0.75/0.5、判別器は全て
wlogreg=同一文・同ラベル候補数で学習重みを落とす、5-fold CV x 3seed、
big+mp合算学習）:
- 束のみ: 経路候補の差分チャンク列の連続部分列（束サイズ2-3）を
  1候補として束ね（support=その束を含む経路候補数）、束判別器で判定。
  採用は確率降順の貪欲な非重複選択（複数束の併用可）。
- 束のみ+全部かなガード: 適用結果が全部かな化する束を採用時に弾く
  （累積適用で判定。経路単位の cand_ok ガードの束版）。
- 束優先ハイブリッド+ガード: 束を先に採用し、残り区間を
  チャンク候補（wlogreg）で埋める。全部かなガードは累積で効かせる。
- 経路部分採用DP: 全部かなガード付き経路判別器の最高確率経路が
  p>閾値なら、その差分チャンク（原子）ごとに原子判別器の確率で
  部分集合をDP選択する。原子の価値=logit(p_atom)（ゲート0.5固定）、
  連続する原子を両方採ると束ボーナス+0.5（logit単位、事前固定。
  ボーナス0の対照も併記）。部分集合が空ならチャンク採用へ戻す。
  結果が全部かな化したら確率の低い原子から落とす。
切り分け用の対照も併記する: 束ベスト1のみ（貪欲な複数束採用との分離）、
原子（サイズ1差分チャンク）貪欲採用（束サイズの寄与分離）、
経路vetoのみ（DPの部分集合が空ならチャンクへ戻すが、他は経路全体を
採用。部分採用そのものの寄与とvetoの寄与を分ける）。
比較基準として チャンクのみ / 経路ハイブリッド+ガード を同条件で再現し、
束優先ハイブリッドと経路部分採用DPには文脈切替
（big=その方式 / mp=先生文全体 coef-0.30）も併記する。

ラベルは従来どおり単独適用の lenient 判定変化（直し=1/壊し=0/中立は
学習除外）。部分適用が「途中まで直す」中立束は学習に入らない点は
チャンク/経路と同条件であり、結果の解釈では中立率も併せて見る。
"""
import collections
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from boundary_free_shadow import (apply_offset, boundary_outs,
                                  evaluate_switch, load_data,
                                  train_offset_weights)
from chunk_diff_shadow import diff_chunks, fold_of, sentence_metrics
from constrained_viterbi_shadow import (build_base,
                                       build_neighborhood_candidates,
                                       cv_probs_mode, neighborhood_paths,
                                       train_weighted_logreg)
from lattice_teacher_shadow import is_exact, is_high, is_lenient
from multi_teacher_shadow import DIGIT, KANJI, kbest_tilings, path_surface
from path_unit_shadow import (KBEST, cand_ok, chunk_dp_surfaces, fmt_rng,
                              path_cv_probs, path_outs)
from s9_discriminator import predict, surface_kind
from ev2 import nfkc

BUNDLE_SIZES = (2, 3)
MAX_BUNDLES_PER_ITEM = 120
DP_BONUS = 0.5


# ---------- 経路候補（path_unit_shadow.build_path_candidates の写し＋
#            差分チャンク列 dchunks の保持。素性・ラベルは同一） ----------
def build_pcands_with_chunks(data):
    stats = collections.Counter()
    for name, items in data.items():
        for i, it in items.items():
            r = it['row']
            base_ok = is_lenient(it['base'], r['exp'])
            base_high = is_high(it['base'], r['exp'], it['pool']['rank'])
            screen = r.get('screen') or ''
            has_ctx = bool(screen or r.get('ctx'))
            raw = []
            for coef, p in it['teacher_paths'].items():
                if p:
                    raw.append((path_surface(p), p, None,
                                f'teacher{coef}', 0.0))
            for path, kind, dev in neighborhood_paths(it, 'both'):
                raw.append((path_surface(path), path, None,
                            f'nbhd-{kind}', dev))
            for sc, surf, edges in kbest_tilings(
                    0, it['n'], it['edges'], it['score_of'], KBEST):
                raw.append((surf, edges, None, 'latk',
                            it['best_t'] - sc))
            for sc, surf, edges in kbest_tilings(
                    0, it['n'], it['seg_edges'], it['score_of'], KBEST):
                raw.append((surf, edges, None, 'segk',
                            it['best_t'] - sc))
            for sc, surf, chs in chunk_dp_surfaces(it):
                if chs:
                    raw.append((surf, None, chs, 'chunkdp', -sc))
            bundled = {}
            for surf, path, chs, source, dev in raw:
                if nfkc(surf) == nfkc(it['base']):
                    continue
                key = nfkc(surf)
                cur = bundled.get(key)
                if cur is None:
                    bundled[key] = dict(surf=surf, path=path, chunks=chs,
                                        sources={source}, support=1,
                                        min_dev=dev)
                else:
                    cur['sources'].add(source)
                    cur['support'] += 1
                    cur['min_dev'] = min(cur['min_dev'], dev)
                    if cur['path'] is None and path is not None:
                        cur['path'] = path
                    if cur['chunks'] is None and chs is not None:
                        cur['chunks'] = chs
            c_score = sum(it['score_of'].get(e, -20.0)
                          for e in it['classical'])
            c_cost = sum(it['costs'].get(e, 8000 * (e[1] - e[0]))
                         for e in it['classical']) / 1000.0
            c_bounds = {e[1] for e in it['classical']}
            pcands = []
            for b in bundled.values():
                surf = b['surf']
                if b['path'] is not None:
                    _, dchunks = diff_chunks(it['classical'], b['path'])
                    t_score = sum(it['score_of'].get(e, -20.0)
                                  for e in b['path'])
                    t_cost = sum(it['costs'].get(e, 8000 * (e[1] - e[0]))
                                 for e in b['path']) / 1000.0
                    p_bounds = {e[1] for e in b['path']}
                    n_edges = len(b['path'])
                else:
                    dchunks = [dict(s=ch['s'], e=ch['e'],
                                    c_surf=ch['c_surf'],
                                    t_surf=ch['t_surf'],
                                    c_edges=[], t_edges=[],
                                    score_diff=ch['feats'][0])
                               for ch in b['chunks']]
                    t_score = c_score + sum(ch['feats'][0]
                                            for ch in b['chunks'])
                    t_cost = c_cost
                    p_bounds = c_bounds
                    n_edges = len(it['classical'])
                if not dchunks:
                    continue
                chunk_diffs = []
                for dc in dchunks:
                    if dc['t_edges'] or dc['c_edges']:
                        dc['score_diff'] = (
                            sum(it['score_of'].get(e, -20.0)
                                for e in dc['t_edges']) -
                            sum(it['score_of'].get(e, -20.0)
                                for e in dc['c_edges']))
                        chunk_diffs.append(dc['score_diff'])
                if not chunk_diffs and b['chunks']:
                    chunk_diffs = [ch['feats'][0] for ch in b['chunks']]
                # 束/原子用に差分チャンクを整形して保持
                dcs = []
                for dc in dchunks:
                    protected = any(
                        it['seg_sources'].get(e, set()) &
                        {'user_dictionary', 'learned_dictionary'}
                        for e in it['classical']
                        if dc['s'] <= e[0] and e[1] <= dc['e'])
                    dcs.append(dict(
                        s=dc['s'], e=dc['e'], c_surf=dc['c_surf'],
                        t_surf=dc['t_surf'],
                        score_diff=dc.get('score_diff', 0.0),
                        protected=protected,
                        boundary_change=bool(
                            dc['t_edges'] and dc['c_edges'] and
                            [x[1] for x in dc['t_edges']] !=
                            [x[1] for x in dc['c_edges']])))
                span = sum(dc['e'] - dc['s'] for dc in dchunks)
                protected = any(dc['protected'] for dc in dcs)
                applied_ok = is_lenient(surf, r['exp'])
                label = 1 if (applied_ok and not base_ok) else \
                    0 if (base_ok and not applied_ok) else -1
                src = b['sources']
                feats = [
                    t_score - c_score,
                    (t_score - c_score) / max(len(dchunks), 1),
                    min(chunk_diffs) if chunk_diffs else 0.0,
                    max(chunk_diffs) if chunk_diffs else 0.0,
                    c_cost - t_cost,
                    len(dchunks), span, span / max(it['n'], 1),
                    len(surf), len(surf) - len(it['base']),
                    n_edges - len(it['classical']),
                    len(c_bounds ^ p_bounds),
                    b['support'], len(src), -b['min_dev'],
                    1.0 if any(s.startswith('teacher') for s in src) else 0.0,
                    1.0 if 'teacher-0.157' in src else 0.0,
                    1.0 if 'teacher-0.3' in src else 0.0,
                    1.0 if any(s.startswith('nbhd') for s in src) else 0.0,
                    1.0 if 'latk' in src else 0.0,
                    1.0 if 'segk' in src else 0.0,
                    1.0 if 'chunkdp' in src else 0.0,
                    1.0 if has_ctx else 0.0,
                    it['n'] / 32.0,
                    1.0 if DIGIT.search(it['base'] + surf) else 0.0,
                    1.0 if surf and not KANJI.search(surf) else 0.0,
                    1.0 if it['base'] and not KANJI.search(it['base']) else 0.0,
                    1.0 if protected else 0.0,
                    1.0 if surf and surf in screen else 0.0,
                    1.0 if it['s9'] and nfkc(surf) == nfkc(it['s9']) else 0.0,
                    1.0 if dchunks[-1]['e'] == it['n'] else 0.0,
                    1.0 if dchunks[0]['s'] == 0 else 0.0,
                    sum(1 for ch in surf if KANJI.search(ch)) -
                    sum(1 for ch in it['base'] if KANJI.search(ch)),
                    (sum(1 for ch in surf if 'ぁ' <= ch <= 'ん') /
                     max(len(surf), 1) -
                     sum(1 for ch in it['base'] if 'ぁ' <= ch <= 'ん') /
                     max(len(it['base']), 1)),
                ] + surface_kind(surf) + surface_kind(it['base'])
                pcands.append(dict(
                    surf=surf, label=label, feats=feats, sources=src,
                    support=b['support'], n_chunks=len(dchunks),
                    dchunks=dcs, base_high=base_high,
                    applied_high=is_high(surf, r['exp'],
                                         it['pool']['rank']),
                    allkana=bool(KANJI.search(it['base'])
                                 and not KANJI.search(surf))))
            it['pcands'] = pcands
            stats[f'{name}_cands'] += len(pcands)
            stats[f'{name}_fix'] += sum(1 for c in pcands
                                        if c['label'] == 1)
            stats[f'{name}_brk'] += sum(1 for c in pcands
                                        if c['label'] == 0)
    for name in data:
        print(f'  {name} 経路候補{stats[f"{name}_cands"]} '
              f'直し{stats[f"{name}_fix"]}/壊し{stats[f"{name}_brk"]}')
    return data


# ---------- 区間置換の適用 ----------
def apply_replacements(it, reps):
    """reps=[(s,e,t_surf)]（読み位置、非重複、古典境界に整合）を適用。

    整合しない場合は None。"""
    reps = sorted(reps)
    parts = []
    ri = 0
    edges = it['classical']
    idx = 0
    while idx < len(edges):
        s, e, surf = edges[idx]
        if ri < len(reps) and s == reps[ri][0]:
            parts.append(reps[ri][2])
            end = reps[ri][1]
            while idx < len(edges) and edges[idx][1] <= end:
                idx += 1
            if idx < len(edges) and edges[idx][0] < end:
                return None
            ri += 1
        elif ri < len(reps) and reps[ri][0] < e:
            return None
        else:
            parts.append(surf)
            idx += 1
    if ri != len(reps):
        return None
    return ''.join(parts)


def segment_surf(it, a, b, reps):
    """区間[a,b)内の古典表記に reps を適用した部分表記（到達性DP用）。"""
    parts = []
    reps = sorted(reps)
    ri = 0
    for s, e, surf in it['classical']:
        if e <= a or s >= b:
            continue
        if ri < len(reps) and s == reps[ri][0]:
            parts.append(reps[ri][2])
            ri += 1
        elif ri < len(reps) and reps[ri][0] <= s < reps[ri][1]:
            continue
        else:
            parts.append(surf)
    return ''.join(parts)


def is_allkana_result(it, surf):
    return bool(KANJI.search(it['base']) and surf
                and not KANJI.search(surf))


# ---------- 束（サイズ2-3）と原子（サイズ1）の生成 ----------
def subset_feats(it, subset, applied, support, sources,
                 parent_min_chunks, parent_max_support):
    r = it['row']
    screen = r.get('screen') or ''
    has_ctx = bool(screen or r.get('ctx'))
    diffs = [dc['score_diff'] for dc in subset]
    gaps = [subset[k + 1]['s'] - subset[k]['e']
            for k in range(len(subset) - 1)]
    span = sum(dc['e'] - dc['s'] for dc in subset)
    return [
        sum(diffs), sum(diffs) / len(diffs), min(diffs), max(diffs),
        len(subset), span, span / max(it['n'], 1),
        sum(gaps), max(gaps) if gaps else 0,
        sum(1 for g in gaps if g == 0),
        len(applied) - len(it['base']),
        support, math.log1p(support), len(sources),
        1.0 if any(s.startswith('teacher') for s in sources) else 0.0,
        1.0 if any(s.startswith('nbhd') for s in sources) else 0.0,
        1.0 if sources & {'latk', 'segk'} else 0.0,
        1.0 if 'chunkdp' in sources else 0.0,
        1.0 if has_ctx else 0.0,
        it['n'] / 32.0,
        subset[0]['s'] / max(it['n'], 1),
        1.0 if subset[-1]['e'] == it['n'] else 0.0,
        1.0 if subset[0]['s'] == 0 else 0.0,
        1.0 if DIGIT.search(it['base'] + applied) else 0.0,
        1.0 if applied and not KANJI.search(applied) else 0.0,
        1.0 if it['base'] and not KANJI.search(it['base']) else 0.0,
        1.0 if any(dc['protected'] for dc in subset) else 0.0,
        1.0 if applied and applied in screen else 0.0,
        1.0 if it['s9'] and nfkc(applied) == nfkc(it['s9']) else 0.0,
        sum(1 for dc in subset if dc['t_surf'] and dc['t_surf'] in screen),
        sum(1 for dc in subset if dc['c_surf'] and dc['c_surf'] in screen),
        1.0 if any(dc['boundary_change'] for dc in subset) else 0.0,
        parent_min_chunks, parent_max_support,
        len(subset) / max(parent_min_chunks, 1),
        sum(1 for ch in applied if KANJI.search(ch)) -
        sum(1 for ch in it['base'] if KANJI.search(ch)),
        (sum(1 for ch in applied if 'ぁ' <= ch <= 'ん') /
         max(len(applied), 1) -
         sum(1 for ch in it['base'] if 'ぁ' <= ch <= 'ん') /
         max(len(it['base']), 1)),
    ] + surface_kind(applied) + surface_kind(it['base'])


def build_bundles(data):
    """it['bundles']（サイズ2-3）と it['atoms']（サイズ1）を作る。

    同一の部分集合が複数の経路候補に現れたら束ねて support を数える。
    適用表記が同一の束は support の大きい方を残す。"""
    for name, items in data.items():
        stats = collections.Counter()
        for i, it in items.items():
            r = it['row']
            base_ok = is_lenient(it['base'], r['exp'])
            base_high = is_high(it['base'], r['exp'], it['pool']['rank'])
            raw = {}  # key -> record（束と原子を同じ器で集める）
            for pc in it['pcands']:
                dcs = pc['dchunks']
                subsets = [(dc,) for dc in dcs]
                for size in BUNDLE_SIZES:
                    for st in range(len(dcs) - size + 1):
                        subsets.append(tuple(dcs[st:st + size]))
                seen_keys = set()
                for subset in subsets:
                    key = tuple((dc['s'], dc['e'], nfkc(dc['t_surf']))
                                for dc in subset)
                    if key in seen_keys:
                        continue
                    seen_keys.add(key)
                    cur = raw.get(key)
                    if cur is None:
                        raw[key] = dict(
                            subset=list(subset), support=1,
                            sources=set(pc['sources']),
                            parent_min_chunks=pc['n_chunks'],
                            parent_max_support=pc['support'],
                            is_full=(len(subset) == pc['n_chunks']))
                    else:
                        cur['support'] += 1
                        cur['sources'] |= pc['sources']
                        cur['parent_min_chunks'] = min(
                            cur['parent_min_chunks'], pc['n_chunks'])
                        cur['parent_max_support'] = max(
                            cur['parent_max_support'], pc['support'])
                        cur['is_full'] = cur['is_full'] or \
                            len(subset) == pc['n_chunks']
            bundles, atoms = [], []
            by_surf = {}
            for rec in raw.values():
                subset = rec['subset']
                reps = [(dc['s'], dc['e'], dc['t_surf']) for dc in subset]
                applied = apply_replacements(it, reps)
                if applied is None or nfkc(applied) == nfkc(it['base']):
                    stats['apply_fail'] += 1
                    continue
                applied_ok = is_lenient(applied, r['exp'])
                label = 1 if (applied_ok and not base_ok) else \
                    0 if (base_ok and not applied_ok) else -1
                cand = dict(
                    surf=applied, reps=reps, size=len(subset),
                    label=label, support=rec['support'],
                    sources=rec['sources'], is_full=rec['is_full'],
                    allkana=is_allkana_result(it, applied),
                    base_high=base_high,
                    applied_high=(is_high(applied, r['exp'],
                                          it['pool']['rank'])
                                  if base_high else None),
                    feats=subset_feats(
                        it, subset, applied, rec['support'],
                        rec['sources'], rec['parent_min_chunks'],
                        rec['parent_max_support']))
                if len(subset) == 1:
                    atoms.append(cand)
                else:
                    prev = by_surf.get(nfkc(applied))
                    if prev is None:
                        by_surf[nfkc(applied)] = cand
                        bundles.append(cand)
                    else:
                        stats['surf_dedup'] += 1
                        if cand['support'] > prev['support']:
                            bundles[bundles.index(prev)] = cand
                            by_surf[nfkc(applied)] = cand
            if len(bundles) > MAX_BUNDLES_PER_ITEM:
                bundles.sort(key=lambda c: (-c['support'],
                                            -c['feats'][0]))
                stats['capped'] += len(bundles) - MAX_BUNDLES_PER_ITEM
                bundles = bundles[:MAX_BUNDLES_PER_ITEM]
            it['bundles'] = bundles
            it['atoms'] = atoms
            it['atom_by_key'] = {
                (c['reps'][0][0], c['reps'][0][1],
                 nfkc(c['reps'][0][2])): c for c in atoms}
            for c in bundles:
                stats['bundles'] += 1
                stats[f'bundle_label{c["label"]}'] += 1
                stats[f'bundle_size{c["size"]}'] += 1
                if c['is_full']:
                    stats['bundle_full'] += 1
                if c['allkana']:
                    stats['bundle_allkana'] += 1
            for c in atoms:
                stats['atoms'] += 1
                stats[f'atom_label{c["label"]}'] += 1
        print(f'  {name} 束{stats["bundles"]} '
              f'(size2:{stats["bundle_size2"]}/size3:{stats["bundle_size3"]}'
              f'/経路全体と一致{stats["bundle_full"]}'
              f'/全部かな化{stats["bundle_allkana"]}) '
              f'直し{stats["bundle_label1"]}/壊し{stats["bundle_label0"]}/'
              f'中立{stats["bundle_label-1"]} | '
              f'原子{stats["atoms"]} 直し{stats["atom_label1"]}/'
              f'壊し{stats["atom_label0"]}/中立{stats["atom_label-1"]} | '
              f'表記重複除去{stats["surf_dedup"]} 上限切り{stats["capped"]} '
              f'適用失敗{stats["apply_fail"]}')
    return data


# ---------- 到達性 ----------
def combo_reachability(items, moves_fn):
    """古典辺＋追加move（s,e,部分表記）の組合せで exact に届くか。"""
    exact = high_exact = 0
    high_ids = {i for i, it in items.items()
                if is_high(it['base'], it['row']['exp'],
                           it['pool']['rank'])}
    for i, it in items.items():
        by_start = collections.defaultdict(list)
        for s, e, surf in it['classical']:
            by_start[s].append((e, nfkc(surf)))
        for s, e, surf in moves_fn(it):
            by_start[s].append((e, nfkc(surf)))
        ok = False
        for gold in it['row']['exp']:
            g = nfkc(gold)
            seen = {(0, 0)}
            stack = [(0, 0)]
            while stack and not ok:
                pos, gi = stack.pop()
                if pos == it['n'] and gi == len(g):
                    ok = True
                    break
                for e, surf in by_start.get(pos, []):
                    if g.startswith(surf, gi):
                        st = (e, gi + len(surf))
                        if st not in seen:
                            seen.add(st)
                            stack.append(st)
            if ok:
                break
        exact += ok
        if i in high_ids:
            high_exact += ok
    return exact, high_exact, len(high_ids)


def reachability_report(data):
    print('== 到達性（exact / 高い誤り中）')
    move_sets = [
        ('原子組合せ', lambda it: [(c['reps'][0][0], c['reps'][0][1],
                                    c['reps'][0][2])
                                   for c in it['atoms']]),
        ('束組合せ', lambda it: [(c['reps'][0][0], c['reps'][-1][1],
                                  segment_surf(it, c['reps'][0][0],
                                               c['reps'][-1][1],
                                               c['reps']))
                                 for c in it['bundles']]),
        ('束+チャンク組合せ', lambda it: [
            (c['reps'][0][0], c['reps'][-1][1],
             segment_surf(it, c['reps'][0][0], c['reps'][-1][1], c['reps']))
            for c in it['bundles']] +
            [(ch['s'], ch['e'], ch['t_surf']) for ch in it['cands']]),
        ('チャンク組合せ', lambda it: [(ch['s'], ch['e'], ch['t_surf'])
                                       for ch in it['cands']]),
        ('経路候補単独', None),
    ]
    for name, items in data.items():
        for label, fn in move_sets:
            if fn is None:
                exact = high_exact = 0
                high_ids = {i for i, it in items.items()
                            if is_high(it['base'], it['row']['exp'],
                                       it['pool']['rank'])}
                for i, it in items.items():
                    ok = any(is_exact(s, it['row']['exp'])
                             for s in [it['base']] +
                             [c['surf'] for c in it['pcands']])
                    exact += ok
                    if i in high_ids:
                        high_exact += ok
                print(f'  {name} {label} exact {exact}/{len(items)} '
                      f'高い{len(high_ids)}中 {high_exact}')
            else:
                ex, hex_, nh = combo_reachability(items, fn)
                print(f'  {name} {label} exact {ex}/{len(items)} '
                      f'高い{nh}中 {hex_}')
        # 高い誤り: 単独束で救えるか（全体一致する束 / 真部分集合の束）
        high_items = [it for it in items.values()
                      if is_high(it['base'], it['row']['exp'],
                                 it['pool']['rank'])]
        single = proper = guarded = 0
        for it in high_items:
            fix_bundles = [c for c in it['bundles'] if c['label'] == 1
                           and not c['applied_high']]
            if fix_bundles:
                single += 1
            if any(not c['is_full'] for c in fix_bundles):
                proper += 1
            if any(not c['allkana'] for c in fix_bundles):
                guarded += 1
        print(f'  {name} 高い誤りで単独束が直す {single}件 '
              f'(真部分集合の束 {proper}件 / 全部かなでない束 {guarded}件)')


# ---------- 判別器（wlogreg、path_cv_probs と同じ重み付け） ----------
def cv_probs_generic(data, seed, attr):
    entries = []
    for name, items in data.items():
        for i, it in items.items():
            group = it['row'].get('pair', i)
            for c in it[attr]:
                entries.append((name, i, group, c))
    probs = {}
    for fold in range(5):
        train = [e for e in entries
                 if fold_of(e[0], e[2], seed) != fold and e[3]['label'] >= 0]
        test = [e for e in entries if fold_of(e[0], e[2], seed) == fold]
        if not train or not test:
            continue
        label_counts = collections.Counter(
            (e[0], e[1], e[3]['label']) for e in train)
        extra_w = np.array([
            1.0 / math.sqrt(label_counts[(e[0], e[1], e[3]['label'])])
            for e in train])
        X = np.array([e[3]['feats'] for e in train], dtype=float)
        y = np.array([e[3]['label'] for e in train], dtype=float)
        model = train_weighted_logreg(X, y, extra_w)
        Xt = np.array([e[3]['feats'] for e in test], dtype=float)
        for e, p in zip(test, predict(model, Xt)):
            probs[id(e[3])] = float(p)
    return probs


# ---------- 採用方式 ----------
def overlaps(reps, taken_reps):
    return any(s < te and ts < e
               for s, e, _ in reps for ts, te, _ in taken_reps)


def bundle_outs(items, bundle_probs, th, guard, chunk_probs=None,
                attr='bundles', max_adopt=None):
    """束/原子の貪欲非重複採用（+任意でチャンク埋め）。

    guard は累積全部かな。max_adopt=1 でベスト1のみ採用。"""
    outs = {}
    adopted = collections.Counter()
    for i, it in items.items():
        taken_reps = []
        n_adopted = 0
        ranked = sorted(
            (c for c in it[attr] if bundle_probs.get(id(c), 0.0) > th),
            key=lambda c: -bundle_probs.get(id(c), 0.0))
        for c in ranked:
            if max_adopt is not None and n_adopted >= max_adopt:
                break
            if overlaps(c['reps'], taken_reps):
                continue
            if guard:
                trial = apply_replacements(it, taken_reps + c['reps'])
                if trial is None or is_allkana_result(it, trial):
                    adopted['guard_skip'] += 1
                    continue
            taken_reps += c['reps']
            n_adopted += 1
            adopted[f'{attr}_label{c["label"]}'] += 1
            if c['is_full']:
                adopted[f'{attr}_full'] += 1
        if chunk_probs is not None:
            ranked_ch = sorted(
                (ch for ch in it['cands']
                 if chunk_probs.get(id(ch), 0.0) > th),
                key=lambda ch: -chunk_probs.get(id(ch), 0.0))
            for ch in ranked_ch:
                rep = [(ch['s'], ch['e'], ch['t_surf'])]
                if overlaps(rep, taken_reps):
                    continue
                if guard:
                    trial = apply_replacements(it, taken_reps + rep)
                    if trial is None or is_allkana_result(it, trial):
                        adopted['guard_skip_chunk'] += 1
                        continue
                taken_reps += rep
                adopted[f'chunk_label{ch["label"]}'] += 1
        applied = apply_replacements(it, taken_reps) if taken_reps else None
        outs[i] = applied if applied is not None else it['base']
    return outs, adopted


def logit(p):
    p = min(max(p, 1e-6), 1 - 1e-6)
    return math.log(p / (1 - p))


def partial_dp_outs(items, path_probs, atom_probs, th, bonus, chunk_outs_map,
                    veto_only=False):
    """最高確率のガード付き経路から原子部分集合をDP選択する。

    veto_only=True は対照: 部分集合が空ならチャンクへ戻すが、
    空でなければ部分集合でなく経路全体を採用する。"""
    outs = {}
    stats = collections.Counter()
    for i, it in items.items():
        cands = [c for c in it['pcands']
                 if cand_ok(c, guard_allkana=True)]
        best = max(cands, key=lambda c: path_probs.get(id(c), 0.0),
                   default=None)
        if best is None or path_probs.get(id(best), 0.0) <= th:
            outs[i] = chunk_outs_map[i]
            stats['fallback_no_path'] += 1
            continue
        dcs = best['dchunks']
        atom_p = []
        for dc in dcs:
            atom = it['atom_by_key'].get(
                (dc['s'], dc['e'], nfkc(dc['t_surf'])))
            atom_p.append(atom_probs.get(id(atom), 0.5)
                          if atom is not None else 0.5)
        # DP: 状態は直前原子を採ったか。価値=logit(p_atom)+束ボーナス
        # states[prev_taken] = (value, taken_idx_tuple)
        states = {False: (0.0, ())}
        for idx, p in enumerate(atom_p):
            new_states = {}
            for prev_taken, (val, taken) in states.items():
                # 採らない
                cur = new_states.get(False)
                if cur is None or val > cur[0]:
                    new_states[False] = (val, taken)
                # 採る
                v = val + logit(p) + (bonus if prev_taken else 0.0)
                cur = new_states.get(True)
                if cur is None or v > cur[0]:
                    new_states[True] = (v, taken + (idx,))
            states = new_states
        _, taken = max(states.values(), key=lambda x: x[0])
        if not taken:
            outs[i] = chunk_outs_map[i]
            stats['fallback_empty_subset'] += 1
            continue
        taken = list(range(len(dcs))) if veto_only else list(taken)
        applied = apply_replacements(
            it, [(dcs[k]['s'], dcs[k]['e'], dcs[k]['t_surf'])
                 for k in taken])
        # 全部かなガード: 確率の低い原子から落とす
        while applied is not None and is_allkana_result(it, applied) \
                and taken:
            drop = min(taken, key=lambda k: atom_p[k])
            taken.remove(drop)
            stats['guard_drop_atom'] += 1
            applied = apply_replacements(
                it, [(dcs[k]['s'], dcs[k]['e'], dcs[k]['t_surf'])
                     for k in taken]) if taken else None
        if not taken or applied is None:
            outs[i] = chunk_outs_map[i]
            stats['fallback_after_guard'] += 1
            continue
        outs[i] = applied
        stats['full' if len(taken) == len(dcs) else 'proper'] += 1
        stats[f'path_chunks{len(dcs)}'] += 1
    return outs, stats


# ---------- 評価ドライバ ----------
def evaluate_variant(data, label, outs_fn):
    """outs_fn(seed, th, name) -> (outs, stats)。結果dictを返す。"""
    results = {}
    for th in (0.75, 0.5):
        for name in ('big', 'mp'):
            ms = []
            agg_stats = collections.Counter()
            for seed in range(3):
                outs, stats = outs_fn(seed, th, name)
                results[(seed, th, name)] = outs
                ms.append(sentence_metrics(name, data[name], outs))
                agg_stats.update(stats)
            fmt_rng(f'{label} p>{th}', ms, name)
            if agg_stats:
                print(f'    採用内訳(3seed合計) {dict(sorted(agg_stats.items()))}')
    return results


def run():
    data = load_data()
    weights = train_offset_weights(data)
    apply_offset(data, weights)
    build_base(data)
    build_neighborhood_candidates(data, 'both')
    print('== 経路候補の生成（差分チャンク保持版）')
    build_pcands_with_chunks(data)
    print('== 束・原子の生成')
    build_bundles(data)
    reachability_report(data)

    # 基準1: チャンクのみ wlogreg
    chunk_probs = {seed: cv_probs_mode(data, seed, 'wlogreg')
                   for seed in range(3)}
    chunk_results = {}
    for th in (0.75, 0.5):
        for name in ('big', 'mp'):
            ms = []
            for seed in range(3):
                outs, _ = boundary_outs(data[name], chunk_probs[seed], th)
                chunk_results[(seed, th, name)] = outs
                ms.append(sentence_metrics(name, data[name], outs))
            fmt_rng(f'基準:チャンクのみ p>{th}', ms, name)

    # 基準2: 経路ハイブリッド+全部かなガード
    path_probs = {seed: path_cv_probs(data, seed, guard_allkana=True)
                  for seed in range(3)}
    path_results = {}
    for th in (0.75, 0.5):
        for name in ('big', 'mp'):
            ms = []
            for seed in range(3):
                outs = path_outs(data[name], path_probs[seed], th,
                                 guard_allkana=True)
                path_results[(seed, th, name)] = outs
                ms.append(sentence_metrics(name, data[name], outs))
            fmt_rng(f'基準:経路のみ+ガード p>{th}', ms, name)
    hybrid_results = {}
    for th in (0.75, 0.5):
        for name in ('big', 'mp'):
            ms = []
            for seed in range(3):
                outs = {}
                for i, it in data[name].items():
                    p_out = path_results[(seed, th, name)][i]
                    outs[i] = p_out if nfkc(p_out) != nfkc(it['base']) \
                        else chunk_results[(seed, th, name)][i]
                hybrid_results[(seed, th, name)] = outs
                ms.append(sentence_metrics(name, data[name], outs))
            fmt_rng(f'基準:経路ハイブリッド+ガード p>{th}', ms, name)

    # 中間単位: 束判別器・原子判別器
    bundle_probs = {seed: cv_probs_generic(data, seed, 'bundles')
                    for seed in range(3)}
    atom_probs = {seed: cv_probs_generic(data, seed, 'atoms')
                  for seed in range(3)}

    evaluate_variant(
        data, '束のみ(ガードなし)',
        lambda seed, th, name: bundle_outs(
            data[name], bundle_probs[seed], th, guard=False))
    evaluate_variant(
        data, '束のみ+全部かなガード',
        lambda seed, th, name: bundle_outs(
            data[name], bundle_probs[seed], th, guard=True))
    bundle_hybrid_results = evaluate_variant(
        data, '束優先ハイブリッド+ガード',
        lambda seed, th, name: bundle_outs(
            data[name], bundle_probs[seed], th, guard=True,
            chunk_probs=chunk_probs[seed]))
    evaluate_variant(
        data, '束ベスト1+全部かなガード',
        lambda seed, th, name: bundle_outs(
            data[name], bundle_probs[seed], th, guard=True, max_adopt=1))
    evaluate_variant(
        data, '束ベスト1優先ハイブリッド+ガード',
        lambda seed, th, name: bundle_outs(
            data[name], bundle_probs[seed], th, guard=True, max_adopt=1,
            chunk_probs=chunk_probs[seed]))
    evaluate_variant(
        data, '原子貪欲+全部かなガード',
        lambda seed, th, name: bundle_outs(
            data[name], atom_probs[seed], th, guard=True, attr='atoms'))
    dp_results = evaluate_variant(
        data, f'経路部分採用DP(ボーナス{DP_BONUS})',
        lambda seed, th, name: partial_dp_outs(
            data[name], path_probs[seed], atom_probs[seed], th,
            bonus=DP_BONUS,
            chunk_outs_map=chunk_results[(seed, th, name)]))
    evaluate_variant(
        data, '経路部分採用DP(ボーナス0)',
        lambda seed, th, name: partial_dp_outs(
            data[name], path_probs[seed], atom_probs[seed], th,
            bonus=0.0,
            chunk_outs_map=chunk_results[(seed, th, name)]))

    evaluate_variant(
        data, f'経路vetoのみ対照(ボーナス{DP_BONUS})',
        lambda seed, th, name: partial_dp_outs(
            data[name], path_probs[seed], atom_probs[seed], th,
            bonus=DP_BONUS,
            chunk_outs_map=chunk_results[(seed, th, name)],
            veto_only=True))
    whole_outs = {name: {i: it['teachers'][-0.30]
                         for i, it in data[name].items()}
                  for name in data}
    evaluate_switch(data, bundle_hybrid_results, '束優先ハイブリッド+ガード',
                    whole_outs=whole_outs)
    evaluate_switch(data, dp_results, f'経路部分採用DP(ボーナス{DP_BONUS})',
                    whole_outs=whole_outs)


if __name__ == '__main__':
    run()
