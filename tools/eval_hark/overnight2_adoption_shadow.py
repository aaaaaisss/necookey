#!/usr/bin/env python3
"""採用判定・先生スコア・候補生成の新しい角度（影評価、2026-12-29）。

既定挙動は変えない。報告用80対は使わない。端末ログ原文は使わない。
再推論なし（Exner latfbキャッシュ再利用）。

基盤（base、事前固定）:
  マージンoffset(c=0.2,OOF seed0 fold) + seg3+bnd3crosslat+近傍both
  チャンク + 経路候補 + 原子部分採用DP(ボーナス0.5・全部かなガード)
  + 文脈切替(big=DP / mp=先生文全体coef-0.30)。
  判別器は出典+内在素性、cands/pcands plain・atomsのみ中立罰則0.25、
  wlogreg、5-fold CV x 3seed（seed0-2、同一fold）、big+mp合算学習、
  閾値 p>0.75 事前固定（掃引しない）。
  目安: big高い72-73 / 切替高い76-77 / 全部かな60 / mp対両側57前後。
  目標: 高い30以下。壊しは2倍（重み付き=直し-2*壊し）。

既に不発（繰り返さない）: h57/post/xfeat/害予測/utility/listwise/
bagging/atomdp/agree素性、全部かなガード型別、蒸留の足し方、
canddiv（pool20/latk・segk30/先生係数束/多様化Viterbi）。

新しい角度（結果を見る前に固定）:
1. 3判別器の整合（coh_*、チャンク間相互作用の別形式）:
   現行は経路ゲートp_pathと原子p_atomが独立で、部分採用DPは
   原子logitの和+連続ボーナスだけを見る。学習なしの決定的結合で
   互いの確信を反映させる（全てOOF確率の変換、漏れなし）:
   - coh_path_geo: p_path' = sqrt(p_path * 原子pの幾何平均)
     （原子が揃って高い経路はゲートを救済、弱い経路は落とす）
   - coh_path_min: p_path' = sqrt(p_path * 原子pの最小)
     （最弱原子で経路を罰する。部分採用で落とせる原子まで罰する対照）
   - coh_atom_parent: p_atom' = sqrt(p_atom * 親経路pの最大)
     （原子DPのlogitへ経路確信を反映）
   - coh_both: coh_path_geo + coh_atom_parent（同時適用、原確率から計算）
   チャンク確率は不変。原子が引けない場合は部分採用DPと同じ0.5。
2. 候補生成の別源泉（s9cand）:
   S9文全体表記をラティス辺でタイリングできた場合だけ経路候補へ追加
   （既存表記と重複する場合は追加しない）。s9_match素性は既にあるが
   S9表記そのものが候補源泉には入っていなかった。原子を作り直し
   判別器を同一foldで再学習する。到達性(oracle)も併記。
3. 先生マージン損失の用量・下流確認（margin010 / margin035）:
   c=0.05/0.2は先生文全体のみ、c=0.2だけが下流まで通っていた。
   c=0.10とc=0.35でoffsetを学習し直し、候補生成・判別器・部分採用DP・
   文脈切替（mp文全体coef-0.30も同じoffset）まで全部通して比べる。
   先生文全体（coef-0.157/-0.30）の数字も併記して帰属を分ける。

評価: p>0.75固定、bigDP/mpDP/切替の exact/高い/全部かな/直し/壊し/
重み付き、mp対両側/126。seed平均と範囲、baseとのseed対応差分。
使い方: overnight2_adoption_shadow.py [--seeds 0,1,2]
"""
import collections
import math
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from boundary_free_shadow import load_data
from bundle_partial_probe import build_bundles, build_pcands_with_chunks
from chunk_diff_shadow import classical_tiling, sentence_metrics
from constrained_viterbi_shadow import (build_base,
                                       build_neighborhood_candidates)
import intr_neutral_shadow
import overnight_adoption_shadow as ov
from source_free_signal_shadow import ATTRS, INTR_FN, AttrData
from teacher_bundle_shadow import apply_custom_offset, whole_outs_coef
from teacher_score_probe import build_phi, phi_offset, prepare_items, train_oof
from ev2 import nfkc

T0 = time.time()
TH = 0.75  # 事前固定。掃引しない


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


def build_candidates(data):
    build_base(data)
    build_neighborhood_candidates(data, 'both')
    build_pcands_with_chunks(data)
    build_bundles(data)
    intr_names = {}
    for attr in ATTRS:
        for items in data.values():
            for it in items.values():
                intr_names[attr] = INTR_FN[attr](it)
    return intr_names


def train_base_probs(data, seeds):
    """base判別器（出典+内在、atomsのみ中立罰則0.25）のOOF確率。"""
    intr_neutral_shadow._extra_cache.clear()
    attr_data = {attr: AttrData(data, attr) for attr in ATTRS}
    probs_by_attr = {}
    for attr in ATTRS:
        ad = attr_data[attr]
        lab = collections.Counter(int(v) for v in ad.y)
        print(f'  {attr} 候補{len(ad.entries)} 直し{lab[1]}/壊し{lab[0]}/'
              f'中立{lab[-1]}')
        X = np.hstack([ad.base_X, ad.intr_X])
        probs_by_attr[attr] = {
            seed: ov.cv_probs(attr_data, X, seed,
                              ov.mode_for('base', attr), attr)
            for seed in seeds}
        log(f'判別器学習 {attr} 完了')
    return probs_by_attr


def whole_metrics(data, whole, label):
    for name in ('big', 'mp'):
        for coef in (-0.157, -0.30):
            outs = {i: it['teachers'][coef]
                    for i, it in data[name].items()}
            m = sentence_metrics(name, data[name], outs)
            print(f'  [{label}] 先生文全体 coef{coef} {name} '
                  f'exact{m["exact"]} 高い{m["high"]} かな{m["allkana"]} '
                  f'直{m["fix"]}/壊{m["brk"]} 重{m["weighted"]}'
                  + (f' 対両側{m["both"]}/126' if name == 'mp' else ''))
    m = sentence_metrics('mp', data['mp'], whole['mp'])
    print(f'  [{label}] 切替mp側（先生文全体coef-0.30） exact{m["exact"]} '
          f'高い{m["high"]} かな{m["allkana"]} 直{m["fix"]}/壊{m["brk"]} '
          f'重{m["weighted"]} 対両側{m["both"]}/126')


def evaluate_and_store(data, whole, seeds, results, label, probs_by_attr):
    results[label] = ov.evaluate(data, probs_by_attr, whole, seeds)
    ov.print_variant(label, results[label])
    log(f'評価 {label} 完了')


# ---------- 角度1: 3判別器の整合 ----------
def coherence_probs(data, probs_by_attr, seeds, variant):
    """base確率の決定的変換。variant: path_geo/path_min/atom_parent/both。"""
    out = {attr: {seed: dict(probs_by_attr[attr][seed]) for seed in seeds}
           for attr in ATTRS}
    for seed in seeds:
        path_p = probs_by_attr['pcands'][seed]
        atom_p = probs_by_attr['atoms'][seed]
        for items in data.values():
            for it in items.values():
                # 経路 -> 原子p列、原子 -> 親経路p最大
                parent_max = {}
                for pc in it['pcands']:
                    pp = path_p.get(id(pc))
                    if pp is None:
                        continue
                    aps = []
                    for dc in pc['dchunks']:
                        atom = it['atom_by_key'].get(
                            (dc['s'], dc['e'], nfkc(dc['t_surf'])))
                        ap = atom_p.get(id(atom), 0.5) \
                            if atom is not None else 0.5
                        aps.append(min(max(ap, 1e-9), 1 - 1e-9))
                        if atom is not None:
                            key = id(atom)
                            if pp > parent_max.get(key, -1.0):
                                parent_max[key] = pp
                    if variant in ('path_geo', 'both'):
                        geo = math.exp(sum(math.log(a) for a in aps)
                                       / len(aps)) if aps else 0.5
                        out['pcands'][seed][id(pc)] = math.sqrt(pp * geo)
                    elif variant == 'path_min':
                        out['pcands'][seed][id(pc)] = math.sqrt(
                            pp * (min(aps) if aps else 0.5))
                if variant in ('atom_parent', 'both'):
                    for atom in it['atoms']:
                        ap = atom_p.get(id(atom))
                        pm = parent_max.get(id(atom))
                        if ap is not None and pm is not None:
                            out['atoms'][seed][id(atom)] = math.sqrt(ap * pm)
    return out


# ---------- 角度2: S9表記を候補源泉に追加 ----------
def add_s9_candidates(data):
    stats = collections.Counter()
    for name, items in data.items():
        for i, it in items.items():
            surf = it['s9']
            if not surf:
                stats[f'{name}_no_s9'] += 1
                continue
            if nfkc(surf) == nfkc(it['base']):
                stats[f'{name}_same_base'] += 1
                continue
            if any(nfkc(c['surf']) == nfkc(surf) for c in it['pcands']):
                stats[f'{name}_dup'] += 1
                continue
            costs = [it['costs'][e] for e in it['edges']]
            path = classical_tiling(it['row']['reading'], surf,
                                    it['edges'], costs)
            if path is None:
                stats[f'{name}_tile_fail'] += 1
                continue
            cand = ov.make_pcand(it, surf, path, 's9')
            if cand is None:
                stats[f'{name}_make_fail'] += 1
                continue
            it['pcands'].append(cand)
            stats[f'{name}_added'] += 1
            stats[f'{name}_added_label{cand["label"]}'] += 1
    print(f'  S9候補追加: {dict(sorted(stats.items()))}')
    return stats


def run(seeds):
    print(f'seeds={seeds} p>{TH}固定')
    data = load_data()
    prepare_items(data)
    f_base, _ = build_phi(data, 'base')
    results = {}

    # ---- base（margin c=0.2）+ 整合変種 ----
    w_margin = train_oof(data, 'base', f_dim=f_base, margin_c=0.2)
    for items in data.values():
        for it in items.values():
            it['_margin_off'] = phi_offset(it, 'base',
                                          w_margin[it['_fold']])
    apply_custom_offset(data, lambda it: it['_margin_off'])
    build_candidates(data)
    log('候補構築完了 [base]')
    whole = whole_outs_coef(data, -0.30)
    whole_metrics(data, whole, 'base margin0.2')
    ov.oracle_diag(data, '通常候補')
    probs = train_base_probs(data, seeds)
    evaluate_and_store(data, whole, seeds, results, 'base', probs)
    ov.gate_diag(data, probs, seeds[0])
    for variant, label in (('path_geo', 'coh_path_geo'),
                           ('path_min', 'coh_path_min'),
                           ('atom_parent', 'coh_atom_parent'),
                           ('both', 'coh_both')):
        evaluate_and_store(data, whole, seeds, results, label,
                           coherence_probs(data, probs, seeds, variant))

    # ---- S9候補源泉（同じoffset・候補へ追加して再学習） ----
    add_s9_candidates(data)
    build_bundles(data)
    for attr in ATTRS:
        for items in data.values():
            for it in items.values():
                INTR_FN[attr](it)
    log('S9候補追加後の原子再構築完了')
    ov.oracle_diag(data, 'S9候補追加後')
    probs_s9 = train_base_probs(data, seeds)
    evaluate_and_store(data, whole, seeds, results, 's9cand', probs_s9)

    # ---- マージン用量の下流確認 ----
    for c, label in ((0.10, 'margin010'), (0.35, 'margin035')):
        w = train_oof(data, 'base', f_dim=f_base, margin_c=c)
        for items in data.values():
            for it in items.values():
                it['_margin_off'] = phi_offset(it, 'base', w[it['_fold']])
        apply_custom_offset(data, lambda it: it['_margin_off'])
        build_candidates(data)
        log(f'候補構築完了 [{label}]')
        whole_c = whole_outs_coef(data, -0.30)
        whole_metrics(data, whole_c, label)
        ov.oracle_diag(data, label)
        probs_c = train_base_probs(data, seeds)
        evaluate_and_store(data, whole_c, seeds, results, label, probs_c)

    print('\n== baseとのseed対応差分')
    for label in results:
        ov.print_paired(results, label, 'base')
    log('完了')


if __name__ == '__main__':
    args = sys.argv[1:]
    seeds = [0, 1, 2]
    if '--seeds' in args:
        seeds = [int(x) for x in args[args.index('--seeds') + 1].split(',')]
    run(seeds)
