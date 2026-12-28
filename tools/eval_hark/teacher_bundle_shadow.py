#!/usr/bin/env python3
"""高い誤り30件以下へ: 先生スコア改善×経路部分採用DPの統合影評価。

既定挙動は変えない。報告用80対は使わない。個人ログは使わない。
再推論なし（Exner latfbキャッシュ再利用）。

前段の結論（teacher_score_probe / bundle_partial_probe）:
- マージン損失 c=0.2 の辺offsetは先生文全体 big exact +78・mp両側67と
  低リスクで効く。coef -0.35〜-0.40 が折衷点候補（同一OOF選択）。
- rich_nocls スコアは候補順位専用が筋（高い90 top20 10→18件）。
  mp文全体には使えない（対両側68→49）。
- 経路部分採用DP（ボーナス0.5・全部かなガード）は経路ハイブリッドを
  置換できる（big p>0.75 exact2618-2621/高い78-80/重み+36〜+45）。
- 束判別器は効かなかった（中立束が多数派）。

統合の問い:
1. マージンoffsetを下流（チャンク+経路候補+部分採用DP）へ通すと
   従来offsetのDP（高い78-80）を上回るか。
2. 経路候補生成の latk/segk だけ rich_nocls スコアに替えると
   （候補順位専用の二本立て）高い救済が増えるか。
   mp文全体・文脈切替はマージンoffset側を維持する。
3. 文脈切替の mp文全体 coef -0.30 → -0.35/-0.40 で対両側は伸びるか。

判別器は wlogreg、5-fold CV x 3seed、p>0.75/0.5 事前固定。
offset学習は fold内のみ（OOF）。
"""
import collections
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from boundary_free_shadow import boundary_outs, evaluate_switch, load_data
from bundle_partial_probe import (build_bundles, build_pcands_with_chunks,
                                  evaluate_variant, partial_dp_outs)
from chunk_diff_shadow import best_path, fold_of, forward_backward, sentence_metrics
from constrained_viterbi_shadow import (build_base,
                                       build_neighborhood_candidates,
                                       cv_probs_mode)
from multi_teacher_shadow import COEFS, PRIMARY, path_surface
from path_unit_shadow import fmt_rng, path_cv_probs
from teacher_score_probe import (build_phi, phi_offset, prepare_items,
                                 train_oof, viterbi)
from bundle_partial_probe import cv_probs_generic
from ev2 import nfkc


def apply_custom_offset(data, offset_of):
    """offset_of(it)->辺offset配列 で先生経路・スコアを差し替える。

    boundary_free_shadow.apply_offset と同じ差し替えだが、offsetの
    出所（マージン学習等）を外から与える。
    """
    for name, items in data.items():
        for i, it in items.items():
            off = offset_of(it)
            it['score_by_coef'] = {}
            for coef in COEFS:
                scores = it['_score0'] + coef * it['_costk'] + off
                it['score_by_coef'][coef] = {
                    e: float(s) for e, s in zip(it['edges'], scores)}
            it['teacher_paths'] = {}
            for coef in COEFS:
                scores = [it['score_by_coef'][coef][e]
                          for e in it['edges']]
                it['teacher_paths'][coef] = best_path(
                    it['n'], it['edges'], scores) or []
            it['teachers'] = {c: path_surface(p)
                              for c, p in it['teacher_paths'].items()}
            it['score_of'] = it['score_by_coef'][PRIMARY]
            bound_sets = []
            for p in [it['classical']] + list(it['teacher_paths'].values()):
                bs = {0, it['n']}
                for s, e, _ in p:
                    bs.add(s)
                    bs.add(e)
                bound_sets.append(bs)
            common = sorted(set.intersection(*bound_sets))
            it['segments'] = list(zip(common, common[1:]))
            primary_scores = [it['score_of'][e] for e in it['edges']]
            it['fwd_t'], it['bwd_t'], it['best_t'] = forward_backward(
                it['n'], it['edges'], primary_scores)


def whole_outs_coef(data, coef):
    """マージンoffset適用済みスコアで coef の先生文全体 outs。"""
    outs = {}
    for name, items in data.items():
        outs[name] = {}
        for i, it in items.items():
            scores = (it['_score0'] + coef * it['_costk']
                      + it['_margin_off']).tolist()
            path, _ = viterbi(it, scores)
            outs[name][i] = ''.join(it['edges'][j][2] for j in path) \
                or it['base']
    return outs


def run_dp(data, label, chunk_results, whole):
    """経路候補+原子を組み直して部分採用DPを評価する。"""
    build_pcands_with_chunks(data)
    build_bundles(data)
    path_probs = {seed: path_cv_probs(data, seed, guard_allkana=True)
                  for seed in range(3)}
    atom_probs = {seed: cv_probs_generic(data, seed, 'atoms')
                  for seed in range(3)}
    dp_results = evaluate_variant(
        data, label,
        lambda seed, th, name: partial_dp_outs(
            data[name], path_probs[seed], atom_probs[seed], th,
            bonus=0.5,
            chunk_outs_map=chunk_results[(seed, th, name)]))
    evaluate_switch(data, dp_results, label, whole_outs=whole)
    return dp_results


def run():
    data = load_data()
    prepare_items(data)

    # --- マージンoffset（base素性、c=0.2、OOF） ---
    f_base, _ = build_phi(data, 'base')
    w_margin = train_oof(data, 'base', f_dim=f_base, margin_c=0.2)
    for items in data.values():
        for it in items.values():
            it['_margin_off'] = phi_offset(
                it, 'base', w_margin[it['_fold']])
    apply_custom_offset(data, lambda it: it['_margin_off'])
    for name, items in data.items():
        for coef in (PRIMARY, -0.30):
            outs = {i: it['teachers'][coef] for i, it in items.items()}
            m = sentence_metrics(name, items, outs)
            print(f'  {name} 先生文全体+margin coef{coef} '
                  f'exact{m["exact"]} 高い{m["high"]} '
                  f'全部かな{m["allkana"]} 重み{m["weighted"]}'
                  + (f' 対両側{m["both"]}/126' if name == 'mp' else ''))

    build_base(data)
    build_neighborhood_candidates(data, 'both')

    # チャンクのみ（マージンoffset下流）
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
            fmt_rng(f'margin チャンクのみ p>{th}', ms, name)

    whole30 = whole_outs_coef(data, -0.30)
    print('== 1. マージンoffset + 経路部分採用DP')
    run_dp(data, 'margin+部分採用DP', chunk_results, whole30)

    # --- 文脈切替 coef 掃引（mp文全体のみ差し替え） ---
    print('== 3. 文脈切替 mp文全体 coef掃引（DP結果は上記と同一）')
    # run_dp 内で evaluate_switch 済みのため、ここでは mp単体の数字だけ
    for coef in (-0.30, -0.35, -0.40, -0.45):
        whole = whole_outs_coef(data, coef)
        m = sentence_metrics('mp', data['mp'], whole['mp'])
        mb = sentence_metrics('big', data['big'], whole['big'])
        print(f'  coef{coef} mp exact{m["exact"]} 対両側{m["both"]}/126 '
              f'高い{m["high"]} 全部かな{m["allkana"]} 重み{m["weighted"]} | '
              f'big exact{mb["exact"]} 高い{mb["high"]} '
              f'全部かな{mb["allkana"]} 重み{mb["weighted"]}')

    # --- rich_nocls を候補生成（latk/segk）だけに使う二本立て ---
    print('== 2. rich_nocls候補生成 + マージンoffset + 部分採用DP')
    f_rich, _ = build_phi(data, 'rich_nocls')
    w_rich = train_oof(data, 'rich_nocls', f_dim=f_rich)
    # score_of/best_t を rich スコアへ一時差し替え（latk/segk・素性の
    # スコア差が rich 基準になる。教師経路・チャンク候補はマージンのまま）
    saved = {}
    for name, items in data.items():
        for i, it in items.items():
            off = phi_offset(it, 'rich_nocls', w_rich[it['_fold']])
            scores = it['_score0'] + PRIMARY * it['_costk'] + off
            saved[(name, i)] = (it['score_of'], it['best_t'],
                                it['fwd_t'], it['bwd_t'])
            it['score_of'] = {e: float(s)
                              for e, s in zip(it['edges'], scores)}
            it['fwd_t'], it['bwd_t'], it['best_t'] = forward_backward(
                it['n'], it['edges'], scores.tolist())
    try:
        run_dp(data, 'rich候補+margin+部分採用DP', chunk_results, whole30)
    finally:
        for name, items in data.items():
            for i, it in items.items():
                (it['score_of'], it['best_t'],
                 it['fwd_t'], it['bwd_t']) = saved[(name, i)]


if __name__ == '__main__':
    run()
