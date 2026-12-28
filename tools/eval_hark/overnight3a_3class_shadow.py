#!/usr/bin/env python3
"""実験A: 判別器を二値から3クラス多項ロジスティックへ（影評価、2026-12-29）。

既定挙動は変えない。報告用80対は使わない。端末ログ原文は使わない。
再推論なし（Exner latfbキャッシュ再利用）。既存ファイルは変更しない。

基盤（base、overnight2_adoption_shadow と同一・事前固定）:
  マージンoffset(c=0.2,OOF seed0 fold) + seg3+bnd3crosslat+近傍both
  チャンク + 経路候補 + 原子部分採用DP(ボーナス0.5・全部かなガード)
  + 文脈切替(big=DP / mp=先生文全体coef-0.30)。
  判別器は出典+内在素性、cands/pcands plain・atomsのみ中立罰則0.25、
  wlogreg、5-fold CV x seed0-2（同一fold）、big+mp合算学習、p>0.75固定。
  目安: bigDP exact約2622/高い72.3/全部かな60/重み付き46.3、
  切替exact約2806/高い76.3/重み付き81.3、mp対両側57前後。
  壊し2倍（重み付き=直し-2*壊し）。目標: 高い30以下。

実験A（結果を見る前に固定）:
  判別器を 直し/壊し/中立 の3クラス多項ロジスティックに変える。
  素性・fold・seed・候補はbaseと同一。学習はwlogreg/util3と同形式
  （標準化、l2=1.0、300反復、lr=0.5、重なり重み extra_w は同一式。
  中立が学習対象に入るため extra_w の母集団は中立込みになるが、
  同ラベル数/同ラベル重なりで数えるため直し/壊し行の extra_w は不変）。
  クラス重みは 1/1/1 とする。理由: P(直し)/P(壊し)/P(中立) を確率として
  読み、壊し2倍は採用決定の期待効用 U = P(直し) - 2*P(壊し)（中立0）
  の側でのみ数える。旧util3はクラス重み1/2/0.25で学習した確率へ
  さらにUを適用しており、壊し2倍の二重計上と中立の歪みがあった。
  ここが本実験の新規点（単なるutil3の焼き直しではない）。

  採用決定（閾値は事前固定、掃引しない。nested CVは使わない）:
  - チャンク(cands)・経路ゲート(pcands): U > tau で採用可。
    tau は 0（期待効用が正）と 0.25（厳しめ）の2点のみ。
    チャンク貪欲順位・経路argmaxはU順（既存評価器へは
    p=sigmoid(log3 + 2*(U-tau)) と写し、p>0.75 <=> U>tau、順位はU順）。
  - 原子(atoms)DP値: 次の2形式のみ（どちらも単独採用の零点はU=0）。
    U形式: 値 = 2U（中立質量が大きい原子は値が小さい）。
    L形式: 値 = log((P(直し)+eps)/(P(壊し)+eps)) - log2、eps=1e-3
           （中立質量を無視した直し/壊しlog比。U>0 <=> 値>0 に対応）。
    既存DPへは p=sigmoid(値) と写す（DPはlogit(p)=値を加算。
    連続ボーナス0.5・全部かなガード・空部分集合時のチャンク戻しは不変）。
    原子の零点はtauによらずU=0（tauはゲート/チャンク側の閾値）。

  変種（判別器範囲の切り分け x tau x 原子形式。学習は1回だけ行い
  確率三つ組から決定的に変換するので、変種間の差は決定側のみ）:
  - 主変種 all_U0: 3判別器すべて3クラス、原子U形式、tau=0。
  - 感度: all_U025 / all_L0 / all_L025（tau・原子形式の感度）。
  - 範囲: pathatom_*（pcands+atomsのみ）、pcands_U{0,025}、
    cands_U{0,025}、atoms_{U,L}（単独差し替え。他はbase判別器）。
  多重比較に注意: 主変種以外は帰属・感度の読み取り用で、
  一番良い数字をそのまま採用根拠にはしない。

評価: base再現と各変種の bigDP/mpDP/切替 exact・高い・全部かな・
直し/壊し・重み付き、mpDP対両側/126。seed平均（範囲）と
baseとのseed対応差分。候補レベルの診断（ラベル別P平均、U>0/U>0.25
採用候補の実ラベル内訳、base p>0.75との対照）も seed0 で出す。
使い方: overnight3a_3class_shadow.py [--seeds 0,1,2]
"""
import collections
import gc
import math
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from boundary_free_shadow import load_data
from chunk_diff_shadow import sentence_metrics
import intr_neutral_shadow
from intr_neutral_shadow import extra_weights
import overnight_adoption_shadow as ov
from overnight2_adoption_shadow import build_candidates
from source_free_signal_shadow import ATTRS, AttrData
from teacher_bundle_shadow import apply_custom_offset, whole_outs_coef
from teacher_score_probe import build_phi, phi_offset, prepare_items, train_oof

T0 = time.time()
EPS = 1e-3  # 原子L形式の平滑化（事前固定）


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


# ---------- 3クラス多項ロジスティック ----------
def train_multinomial(X, y_label, extra_w, l2=1.0, iters=300, lr=0.5):
    """クラス 0=直し,1=壊し,2=中立。クラス重み1/1/1、重みはextra_wのみ。
    標準化・l2・反復・lrは wlogreg / ov.train_util3 と同形式。"""
    X = np.asarray(X, dtype=float)
    cls = np.where(y_label == 1, 0, np.where(y_label == 0, 1, 2))
    sw = np.asarray(extra_w, dtype=float)
    mu, sd = X.mean(0), X.std(0) + 1e-9
    Xs = (X - mu) / sd
    W = np.zeros((X.shape[1], 3))
    b = np.zeros(3)
    Y = np.eye(3)[cls]
    for _ in range(iters):
        S = Xs @ W + b
        S -= S.max(1, keepdims=True)
        P = np.exp(S)
        P /= P.sum(1, keepdims=True)
        G = (P - Y) * sw[:, None]
        W -= lr * (Xs.T @ G / sw.sum() + l2 * W / len(cls))
        b -= lr * G.sum(0) / sw.sum()
    return W, b, mu, sd


def predict_multinomial(model, X):
    W, b, mu, sd = model
    S = ((np.asarray(X, dtype=float) - mu) / sd) @ W + b
    S -= S.max(1, keepdims=True)
    P = np.exp(S)
    P /= P.sum(1, keepdims=True)
    return P  # 列: P(直し), P(壊し), P(中立)


def cv_triples(ad, X, seed):
    """baseと同一foldのOOF確率三つ組。(ids, entries順のP配列)を返す。
    メモリ節約のため辞書でなく配列で保持する（値は同一）。"""
    fold_arr = ad.folds(seed)
    P_all = np.zeros((len(ad.entries), 3))
    for fold in range(5):
        train_idx, extra = extra_weights(ad, seed, fold,
                                         include_neutral=True)
        test_idx = np.where(fold_arr == fold)[0]
        model = train_multinomial(X[train_idx], ad.y[train_idx], extra)
        P_all[test_idx] = predict_multinomial(model, X[test_idx])
    ids = [id(e[3]) for e in ad.entries]
    return ids, P_all


# ---------- 決定側の変換（既存評価器 p>0.75 への写像） ----------
def utility(triple):
    return triple[0] - 2.0 * triple[1]


def pseudo_probs(ids_p, attr, tau, atom_form):
    """3クラス確率を既存評価器の確率へ写す。
    cands/pcands: p>0.75 <=> U>tau、順位はU順。
    atoms: logit(p)=DP値（U形式2U / L形式log比-log2）。"""
    ids, P = ids_p
    out = {}
    for k, tr in zip(ids, P):
        u = float(tr[0] - 2.0 * tr[1])
        if attr == 'atoms':
            if atom_form == 'U':
                value = 2.0 * u
            else:  # 'L'
                value = math.log((tr[0] + EPS) / (tr[1] + EPS)) \
                    - math.log(2.0)
            logit = value
        else:
            logit = math.log(3.0) + 2.0 * (u - tau)
        p = 1.0 / (1.0 + math.exp(-logit))
        out[k] = min(max(p, 1e-9), 1 - 1e-9)
    return out


def _self_check():
    # 多項学習: 分離可能な合成データで各クラスの確率が立つこと
    rng = np.random.default_rng(0)
    centers = np.array([[3.0, 0.0], [-3.0, 0.0], [0.0, 3.0]])
    labels = np.array([1, 0, -1])
    X = np.vstack([centers[i] + 0.3 * rng.normal(size=(60, 2))
                   for i in range(3)])
    y = np.concatenate([np.full(60, labels[i]) for i in range(3)])
    model = train_multinomial(X, y, np.ones(len(y)))
    P = predict_multinomial(model, centers)
    assert np.allclose(P.sum(1), 1.0)
    assert P[0, 0] > 0.8 and P[1, 1] > 0.8 and P[2, 2] > 0.8, P
    # 変換: ゲート p>0.75 <=> U>tau、原子logitの零点はU=0
    for tr, tau in (((0.4, 0.1, 0.5), 0.0), ((0.4, 0.1, 0.5), 0.25),
                    ((0.1, 0.1, 0.8), 0.0), ((0.6, 0.05, 0.35), 0.25)):
        p = pseudo_probs(([1], [tr]), 'pcands', tau, 'U')[1]
        assert (p > 0.75) == (utility(tr) > tau), (tr, tau, p)
    for form in ('U', 'L'):
        for tr in ((0.4, 0.1, 0.5), (0.1, 0.1, 0.8), (0.02, 0.005, 0.975)):
            p = pseudo_probs(([1], [tr]), 'atoms', 0.0, form)[1]
            value = math.log(p / (1 - p))
            if form == 'U':
                assert abs(value - 2 * utility(tr)) < 1e-6
            assert (value > 0) == (utility(tr) > 0) or form == 'L', \
                (form, tr, value)


# ---------- 候補レベル診断（seed0） ----------
def candidate_diag(attr, ad, P, base_probs_seed, seed):
    print(f'== 候補診断 {attr} seed{seed}（OOF。U=P直し-2P壊し）')
    U = P[:, 0] - 2 * P[:, 1]
    y = ad.y
    for lab, name in ((1, '直し'), (0, '壊し'), (-1, '中立')):
        m = y == lab
        print(f'  {attr} {name} n={int(m.sum())} '
              f'P直{P[m, 0].mean():.3f}/P壊{P[m, 1].mean():.3f}/'
              f'P中{P[m, 2].mean():.3f} U平均{U[m].mean():+.3f} '
              f'U>0 {np.mean(U[m] > 0):.3f} '
              f'U>0.25 {np.mean(U[m] > 0.25):.3f}')
    for label, mask in (('U>0', U > 0), ('U>0.25', U > 0.25)):
        lab = collections.Counter(int(v) for v in y[mask])
        n = int(mask.sum())
        realized = (lab[1] - 2 * lab[0]) / n if n else 0.0
        print(f'  {attr} {label} 候補{n} 内訳 直{lab[1]}/壊{lab[0]}/'
              f'中{lab[-1]} 実効用/候補{realized:+.3f}')
    bp = np.array([base_probs_seed[id(e[3])] for e in ad.entries])
    mask = bp > 0.75
    lab = collections.Counter(int(v) for v in y[mask])
    n = int(mask.sum())
    realized = (lab[1] - 2 * lab[0]) / n if n else 0.0
    print(f'  {attr} base p>0.75 候補{n} 内訳 直{lab[1]}/壊{lab[0]}/'
          f'中{lab[-1]} 実効用/候補{realized:+.3f}')


# ---------- 変種定義 ----------
# label -> (3クラス化する判別器集合, tau, 原子形式)
VARIANTS = [
    ('all_U0', ('cands', 'pcands', 'atoms'), 0.0, 'U'),      # 主変種
    ('all_U025', ('cands', 'pcands', 'atoms'), 0.25, 'U'),
    ('all_L0', ('cands', 'pcands', 'atoms'), 0.0, 'L'),
    ('all_L025', ('cands', 'pcands', 'atoms'), 0.25, 'L'),
    ('pathatom_U0', ('pcands', 'atoms'), 0.0, 'U'),
    ('pathatom_U025', ('pcands', 'atoms'), 0.25, 'U'),
    ('pathatom_L0', ('pcands', 'atoms'), 0.0, 'L'),
    ('pathatom_L025', ('pcands', 'atoms'), 0.25, 'L'),
    ('pcands_U0', ('pcands',), 0.0, 'U'),
    ('pcands_U025', ('pcands',), 0.25, 'U'),
    ('cands_U0', ('cands',), 0.0, 'U'),
    ('cands_U025', ('cands',), 0.25, 'U'),
    ('atoms_U', ('atoms',), 0.0, 'U'),
    ('atoms_L', ('atoms',), 0.0, 'L'),
]


def run(seeds):
    _self_check()
    print(f'実験A 3クラス seeds={seeds} 主変種=all_U0 '
          f'(tau事前固定0/0.25、掃引なし)')
    data = load_data()
    prepare_items(data)
    f_base, _ = build_phi(data, 'base')
    w_margin = train_oof(data, 'base', f_dim=f_base, margin_c=0.2)
    for items in data.values():
        for it in items.values():
            it['_margin_off'] = phi_offset(it, 'base',
                                          w_margin[it['_fold']])
    apply_custom_offset(data, lambda it: it['_margin_off'])
    build_candidates(data)
    log('候補構築完了')
    whole = whole_outs_coef(data, -0.30)
    m_whole_mp = sentence_metrics('mp', data['mp'], whole['mp'])
    print(f'  切替mp側（先生文全体coef-0.30・全変種共通）: '
          f'exact{m_whole_mp["exact"]} 高い{m_whole_mp["high"]} '
          f'かな{m_whole_mp["allkana"]} 直{m_whole_mp["fix"]}/'
          f'壊{m_whole_mp["brk"]} 重{m_whole_mp["weighted"]} '
          f'対両側{m_whole_mp["both"]}/126')
    ov.oracle_diag(data, '通常候補')

    # メモリ節約（数学・候補・評価は不変）: 以後の学習/評価で使わない
    # フィールド（束・辺・スコア表等）を解放する。並行実行時のOOM対策。
    keep = {'row', 'base', 'pool', 'classical', 'n', 'cands', 'pcands',
            'atoms', 'atom_by_key'}
    for items in data.values():
        for it in items.values():
            for k in list(it):
                if k not in keep:
                    del it[k]
            it['pool'] = {'rank': it['pool']['rank']}
    gc.collect()
    log('不要フィールド解放完了')

    # ---- base判別器と3クラス判別器を判別器ごとに学習 ----
    # （素性・fold・seedは同一。学習順序の入替は結果に影響しない。
    #   素性行列を作った判別器から候補のfeats/_intrを解放する）
    intr_neutral_shadow._extra_cache.clear()
    base_probs = {}
    triples_by_attr = {}
    for attr in ATTRS:
        ad = AttrData(data, attr)
        lab = collections.Counter(int(v) for v in ad.y)
        print(f'  {attr} 候補{len(ad.entries)} 直し{lab[1]}/'
              f'壊し{lab[0]}/中立{lab[-1]}')
        X = np.hstack([ad.base_X, ad.intr_X])
        ad.base_X = ad.intr_X = None
        for items in data.values():
            for it in items.values():
                for c in it[attr]:
                    c.pop('feats', None)
                    c.pop('_intr', None)
        gc.collect()
        base_probs[attr] = {
            seed: ov.cv_probs({attr: ad}, X, seed,
                              ov.mode_for('base', attr), attr)
            for seed in seeds}
        log(f'base判別器学習 {attr} 完了')
        triples_by_attr[attr] = {
            seed: cv_triples(ad, X, seed) for seed in seeds}
        log(f'3クラス判別器学習 {attr} 完了')
        candidate_diag(attr, ad, triples_by_attr[attr][seeds[0]][1],
                       base_probs[attr][seeds[0]], seeds[0])
        del ad, X
        gc.collect()

    # ---- base再現 ----
    results = {}
    results['base'] = ov.evaluate(data, base_probs, whole, seeds)
    ov.print_variant('base', results['base'])
    log('評価 base 完了')

    # ---- 変種評価（確率三つ組からの決定的変換のみ） ----
    for label, scope, tau, atom_form in VARIANTS:
        probs_by_attr = {}
        for attr in ATTRS:
            if attr in scope:
                probs_by_attr[attr] = {
                    seed: pseudo_probs(triples_by_attr[attr][seed],
                                       attr, tau, atom_form)
                    for seed in seeds}
            else:
                probs_by_attr[attr] = base_probs[attr]
        results[label] = ov.evaluate(data, probs_by_attr, whole, seeds)
        ov.print_variant(label, results[label])
        log(f'評価 {label} 完了')

    print('\n== baseとのseed対応差分')
    for label, _scope, _tau, _form in VARIANTS:
        ov.print_paired(results, label, 'base')
    log('完了')


if __name__ == '__main__':
    args = sys.argv[1:]
    seeds = [0, 1, 2]
    if '--seeds' in args:
        seeds = [int(x) for x in args[args.index('--seeds') + 1].split(',')]
    run(seeds)
