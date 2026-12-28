#!/usr/bin/env python3
"""順位そのものを上げる判別器の影評価（2026-12-29、overnight4 rank）。

既定挙動は変えない。報告用80対は使わない。端末ログ原文は使わない。
再推論なし（既存キャッシュ再利用）。push/コミットはしない。

背景（現行最良級）:
  base = intr_neu025_atoms（出典+内在素性、atomsのみ中立罰則0.25、
  wlogreg、5fold CV、big+mp合算学習、p>0.75固定）で
  bigDP exact約2622/高い72.3/直97/壊25.3/重み付き46.3（壊し2倍）、
  切替exact2805.7/高い76.3/重81.3、mp対両側57（DP）〜69（切替）。
  既に不発: MLP/二次交互作用、3クラス、較正/条件付き閾値、listwise、
  bagging、h57/post/agree素性、canddiv、部分クレジット、蒸留。

この角度（未試行）:
(a) 小さい木系判別器。sklearn/xgboost/lightgbm はこの環境に無い
    （2026-12-29確認: import不可、pip一覧にも無し）ため、ヒストグラム
    勾配ブースティング木とバギング決定木（ランダムフォレスト相当）を
    numpyで自前実装する。学習行・重みは base と完全同一
    （cands/pcands: 中立除外、直し1/壊し2。atoms: 中立を負例0.25で追加）、
    素性も base と同一（出典+内在）、同一fold/seed、p>0.75固定。
    - gbt : 深さ2、100本、lr0.10、葉l2=2、min_hess=3、
            列サブサンプル0.6/本（seed固定）、分位点32bin。
    - gbt3: 深さ3、70本、lr0.08、葉l2=4、min_hess=6（深さ感度）。
    - gbt_long: 深さ2、300本、lr0.09、葉l2=1、min_hess=2。
      gbt(100本)が順位AUC同等でもpの尺度が縮んでゲート通過がほぼ
      無かったため、木の本数・葉正則化の感度として追加（事後追加と
      明記。主seedで良ければ独立seedで確認する）。
    - rf  : 深さ5、40本、行ブートストラップ、列サブサンプル0.4/本、
            min_leaf重み25、葉=重み付き陽性率の平均がp。
(b) 同一文・同一区間内のペアワイズ順位学習（線形）。グループは
    cands=同一文同一チャンク区間、atoms=同一文同一区間、
    pcands=同一文。効用 u（直し+1、古典高い文の直し+2、壊し-2、
    新規高い壊し-3、中立-0.2、古典0）の順序で全ペアを作り、
    古典（スコア0固定）を錨とするアンカーペアも入れる。
    損失 = w_pair * softplus(-((s_i-s_j) - alpha*(u_i-u_j))/tau)、
    alpha=0.5、tau=0.5（尺度固定。listwiseの尺度暴走を避けるため
    目標マージンを効用差に比例させ、古典錨で絶対尺度を決める）。
    w_pair = sqrt(extra_i*extra_j)*min(u_i-u_j,2)/sqrt(グループ内ペア数)、
    アンカー重み = 2*extra_i（u>0は候補>古典、u<0は古典>候補の向き付き。
    初回実行では向きを誤り全スコアが発散したため修正して再測）。
    l2=0.01（pair_reg は0.1の感度）。
    接続は2通り事前固定（閾値掃引ではない）:
    - pair    : p=sigmoid(s+logit(0.75))。ゲートは s>0（古典より
                期待効用が高い）、原子DP値=s。効用に壊し2倍が入っている。
    - pair_p75: p=sigmoid(s)。ゲートは s>logit(0.75)（baseと同じ物差し）。
    - pairgbt / pairgbt_p75: 同じペア損失の勾配・ヘッセ近似で
                深さ2・100本のGBDTを学習（順位損失×木）。接続は同上。

評価: base再現を必ず併記。bigDP/mpDP/切替の exact/高い/全部かな/
直し/壊し/重み付き、mp対両側（mpDPと切替=先生文全体側）。
主seed 0,1,2。過学習チェックとして、主seedで bigDP重み付きが最良の
新規変種（同点は高いが小さい方）と base・pair を独立seed 20,21 で再測
（選択規則は実行前にここで固定）。順位診断として seed0 OOF の
AUC（直しvs壊し、直しvs中立）、ラベル別p平均・ゲート通過率、
「直しを含むグループで argmax が直し」の割合を出す。

使い方:
  overnight4_rank_shadow.py [--seeds 0,1,2] [--indep-seeds 20,21]
                            [--variants base,gbt,gbt3,rf,pair,pairgbt]
  変種名は base/gbt/gbt3/rf/pair/pair_reg/pairgbt（pair系は_p75も同時出力）。
"""
import collections
import math
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from boundary_free_shadow import load_data
from bundle_partial_probe import (build_bundles,
                                  build_pcands_with_chunks)
from chunk_diff_shadow import sentence_metrics
from constrained_viterbi_shadow import (build_base,
                                       build_neighborhood_candidates)
from intr_neutral_shadow import extra_weights, train_weighted_logreg_gen
from overnight_adoption_shadow import (TH, evaluate, group_keys,
                                       print_paired, print_variant,
                                       utilities)
from source_free_signal_shadow import ATTRS, INTR_FN, AttrData
from teacher_bundle_shadow import apply_custom_offset, whole_outs_coef
from teacher_score_probe import build_phi, phi_offset, prepare_items, train_oof

T0 = time.time()
LOGIT_TH = math.log(TH / (1 - TH))


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


def sigmoid(z):
    return 1.0 / (1.0 + np.exp(-np.clip(z, -35, 35)))


# ---------- ヒストグラム木（GBDT / RF 共通） ----------
def bin_matrix(X, train_idx, max_bins=32):
    """学習行の分位点で全行をbin化。(Xb uint8, bin数リスト) を返す。"""
    n, d = X.shape
    Xb = np.empty((n, d), dtype=np.uint8)
    nbins = []
    qs = np.linspace(0, 100, max_bins + 1)[1:-1]
    for j in range(d):
        col = X[:, j]
        thr = np.unique(np.percentile(col[train_idx], qs))
        Xb[:, j] = np.searchsorted(thr, col, side='right').astype(np.uint8)
        nbins.append(len(thr) + 1)
    return Xb, nbins


def _best_split(Xbt, gr, hr, feats, nbins, min_h, lam):
    """Xbt: (d, m) bin行列（対象行のみ）, gr/hr: 勾配・ヘッセ。
    戻り値 (gain, feat, bin_cut) または None。bin<=cut が左。"""
    G = gr.sum()
    H = hr.sum()
    base = G * G / (H + lam)
    best = None
    for j in feats:
        nb = nbins[j]
        if nb < 2:
            continue
        codes = Xbt[j]
        Gb = np.bincount(codes, weights=gr, minlength=nb)
        Hb = np.bincount(codes, weights=hr, minlength=nb)
        GL = np.cumsum(Gb)[:-1]
        HL = np.cumsum(Hb)[:-1]
        GR = G - GL
        HR = H - HL
        ok = (HL >= min_h) & (HR >= min_h)
        if not ok.any():
            continue
        with np.errstate(divide='ignore', invalid='ignore'):
            gain = np.where(ok, GL * GL / (HL + lam)
                            + GR * GR / (HR + lam) - base, -np.inf)
        cut = int(np.argmax(gain))
        if best is None or gain[cut] > best[0]:
            best = (float(gain[cut]), int(j), cut)
    if best is None or best[0] <= 1e-10:
        return None
    return best


def build_tree(Xb, nbins, rows, g, h, feats, max_depth, min_h, lam):
    """回帰木を1本作る。nodes=[(feat,cut,left,right,value)]、feat=-1は葉。
    葉値 = -G/(H+lam)。"""
    nodes = []

    def rec(rows, depth):
        idx = len(nodes)
        nodes.append(None)
        G = g[rows].sum()
        H = h[rows].sum()
        value = -G / (H + lam)
        if depth >= max_depth or len(rows) < 4:
            nodes[idx] = (-1, -1, -1, -1, float(value))
            return idx
        Xbt = np.ascontiguousarray(Xb[rows].T)
        split = _best_split(Xbt, g[rows], h[rows], feats, nbins, min_h, lam)
        if split is None:
            nodes[idx] = (-1, -1, -1, -1, float(value))
            return idx
        _gain, j, cut = split
        left_mask = Xb[rows, j] <= cut
        if left_mask.all() or not left_mask.any():
            nodes[idx] = (-1, -1, -1, -1, float(value))
            return idx
        left = rec(rows[left_mask], depth + 1)
        right = rec(rows[~left_mask], depth + 1)
        nodes[idx] = (j, cut, left, right, float(value))
        return idx

    rec(rows, 0)
    return nodes


def tree_predict(nodes, Xb, rows):
    out = np.empty(len(rows), dtype=float)
    stack = [(0, np.arange(len(rows)))]
    while stack:
        node_idx, pos = stack.pop()
        j, cut, left, right, value = nodes[node_idx]
        if j < 0:
            out[pos] = value
            continue
        go_left = Xb[rows[pos], j] <= cut
        if go_left.any():
            stack.append((left, pos[go_left]))
        if (~go_left).any():
            stack.append((right, pos[~go_left]))
    return out


def train_gbt(Xb, nbins, train_idx, y, sw, seed, n_trees=100, lr=0.10,
              max_depth=2, lam=2.0, min_h=3.0, colsample=0.6):
    """ロジスティックGBDT。戻り値 (init, [(nodes,lr)...])。"""
    rng = np.random.default_rng(seed)
    d = Xb.shape[1]
    p0 = np.clip((sw * y).sum() / sw.sum(), 1e-6, 1 - 1e-6)
    init = math.log(p0 / (1 - p0))
    score = np.full(len(train_idx), init)
    trees = []
    for _ in range(n_trees):
        p = sigmoid(score)
        g = np.zeros(Xb.shape[0])
        h = np.zeros(Xb.shape[0])
        g[train_idx] = (p - y) * sw
        h[train_idx] = p * (1 - p) * sw
        k = max(5, int(round(d * colsample)))
        feats = np.sort(rng.choice(d, size=k, replace=False))
        nodes = build_tree(Xb, nbins, train_idx, g, h, feats,
                           max_depth, min_h, lam)
        score = score + lr * tree_predict(nodes, Xb, train_idx)
        trees.append(nodes)
    return init, trees, lr


def train_rf(Xb, nbins, train_idx, y, sw, seed, n_trees=40,
             max_depth=5, min_leaf_w=25.0, colsample=0.4):
    """バギング決定木。葉=重み付き陽性率、森の平均がp。"""
    rng = np.random.default_rng(seed)
    d = Xb.shape[1]
    m = len(train_idx)
    trees = []
    for _ in range(n_trees):
        counts = rng.multinomial(m, np.ones(m) / m).astype(float)
        w = sw * counts
        g = np.zeros(Xb.shape[0])
        h = np.zeros(Xb.shape[0])
        g[train_idx] = -w * y
        h[train_idx] = w
        k = max(5, int(round(d * colsample)))
        feats = np.sort(rng.choice(d, size=k, replace=False))
        nodes = build_tree(Xb, nbins, train_idx, g, h, feats,
                           max_depth, min_leaf_w, lam=0.0)
        trees.append(nodes)
    return trees


# ---------- ペアワイズ順位学習 ----------
def build_pairs(ad, attr, util, extra_of):
    """全ペア (i, j, du, w) とアンカー (i, du, w)。
    extra_of: idx->extra_w（学習foldごとに変わるため重みは後で掛ける。
    ここでは extra を除いた重み w0 を持つ）。"""
    groups = collections.defaultdict(list)
    for idx, key in enumerate(group_keys(ad, attr)):
        groups[key].append(idx)
    pi, pj, pdu, pw = [], [], [], []
    for idxs in groups.values():
        if len(idxs) < 2:
            continue
        pairs = [(a, b) for a in idxs for b in idxs
                 if util[a] > util[b]]
        if not pairs:
            continue
        scale = 1.0 / math.sqrt(len(pairs))
        for a, b in pairs:
            du = util[a] - util[b]
            pi.append(a)
            pj.append(b)
            pdu.append(du)
            pw.append(min(du, 2.0) * scale)
    ai, adu, aw = [], [], []
    for idx in range(len(util)):
        if util[idx] != 0.0:
            ai.append(idx)
            adu.append(util[idx])  # u_i - 0（負なら古典が上）
            aw.append(2.0)
    return (np.array(pi), np.array(pj), np.array(pdu), np.array(pw),
            np.array(ai), np.array(adu), np.array(aw))


def pair_grad(score, pairs, alpha=0.5, tau=0.5):
    """損失勾配・ヘッセ近似を候補行へ集計して返す (g, h)。"""
    pi, pj, pdu, pw, ai, adu, aw = pairs
    g = np.zeros(len(score))
    h = np.zeros(len(score))
    if len(pi):
        z = ((score[pi] - score[pj]) - alpha * pdu) / tau
        q = sigmoid(-z)  # d softplus(-z)/d(-z) 的な重み
        coef = pw * q / tau
        g += np.bincount(pj, weights=coef, minlength=len(score)) \
            - np.bincount(pi, weights=coef, minlength=len(score))
        hh = pw * q * (1 - q) / (tau * tau)
        h += np.bincount(pi, weights=hh, minlength=len(score)) \
            + np.bincount(pj, weights=hh, minlength=len(score))
    if len(ai):
        # アンカーは向き付き: u>0 は候補>古典、u<0 は古典>候補。
        # z=(sign(u)*s - alpha*|u|)/tau、損失 softplus(-z)。
        sgn = np.sign(adu)
        z = (sgn * score[ai] - alpha * np.abs(adu)) / tau
        q = sigmoid(-z)
        g -= np.bincount(ai, weights=aw * sgn * q / tau,
                         minlength=len(score))
        h += np.bincount(ai, weights=aw * q * (1 - q) / (tau * tau),
                         minlength=len(score))
    return g, h


def train_pair_linear(X, train_idx, pairs, l2=0.01, iters=400, lr=0.5):
    """線形スコア s=w・x_std+b。ペア損失の勾配降下（重み総和で正規化）。"""
    mu, sd = X[train_idx].mean(0), X[train_idx].std(0) + 1e-9
    Xs_tr = (X[train_idx] - mu) / sd
    pi, pj, pdu, pw, ai, adu, aw = pairs
    wsum = pw.sum() + aw.sum()
    w = np.zeros(X.shape[1])
    b = 0.0
    score = np.zeros(len(X))
    for _ in range(iters):
        score[train_idx] = Xs_tr @ w + b
        g, _h = pair_grad(score, pairs)
        g_tr = g[train_idx] / wsum
        w -= lr * (Xs_tr.T @ g_tr + l2 * w)
        b -= lr * g_tr.sum()
    return w, b, mu, sd


def train_pair_gbt(Xb, nbins, train_idx, pairs, seed, n_trees=100,
                   lr=0.10, max_depth=2, lam=2.0, min_h=3.0,
                   colsample=0.6):
    rng = np.random.default_rng(seed)
    d = Xb.shape[1]
    score = np.zeros(Xb.shape[0])
    trees = []
    for _ in range(n_trees):
        g, h = pair_grad(score, pairs)
        k = max(5, int(round(d * colsample)))
        feats = np.sort(rng.choice(d, size=k, replace=False))
        nodes = build_tree(Xb, nbins, train_idx, g, h, feats,
                           max_depth, min_h, lam)
        score[train_idx] += lr * tree_predict(nodes, Xb, train_idx)
        trees.append(nodes)
    return trees, lr


# ---------- 変種ごとの OOF 確率 ----------
def train_rows_weights(ad, attr, seed, fold):
    """baseと同一の学習行・重み。(train_idx, y01, sw) を返す。"""
    neu = attr == 'atoms'
    train_idx, extra = extra_weights(ad, seed, fold, include_neutral=neu)
    y_label = ad.y[train_idx]
    y = np.where(y_label == 1, 1.0, 0.0)
    class_w = np.where(y_label == 1, 1.0,
                       np.where(y_label == 0, 2.0, 0.25))
    return train_idx, y, class_w * extra, extra


def cv_scores(ad, attr, X, seed, variant, pair_data=None):
    """戻り値 id(cand)->score。base/gbt/gbt3/rf は logit(p)、
    pair系は古典錨スコア s。"""
    fold_arr = ad.folds(seed)
    out = {}
    for fold in range(5):
        test_idx = np.where(fold_arr == fold)[0]
        train_idx, y, sw, extra = train_rows_weights(ad, attr, seed, fold)
        rng_seed = seed * 1000 + fold * 17 + ATTRS.index(attr)
        if variant == 'base':
            neu_w = 0.25 if attr == 'atoms' else None
            w, b, mu, sd = train_weighted_logreg_gen(
                X[train_idx], ad.y[train_idx], extra,
                brk_w=2.0, neu_w=neu_w)
            s = ((X[test_idx] - mu) / sd) @ w + b
        elif variant in ('gbt', 'gbt3', 'gbt_long', 'rf', 'pairgbt'):
            Xb, nbins = bin_matrix(X, train_idx)
            if variant == 'gbt':
                init, trees, lr = train_gbt(Xb, nbins, train_idx, y, sw,
                                            rng_seed)
                s = np.full(len(test_idx), init)
                for nodes in trees:
                    s = s + lr * tree_predict(nodes, Xb, test_idx)
            elif variant == 'gbt3':
                init, trees, lr = train_gbt(
                    Xb, nbins, train_idx, y, sw, rng_seed, n_trees=70,
                    lr=0.08, max_depth=3, lam=4.0, min_h=6.0)
                s = np.full(len(test_idx), init)
                for nodes in trees:
                    s = s + lr * tree_predict(nodes, Xb, test_idx)
            elif variant == 'gbt_long':
                init, trees, lr = train_gbt(
                    Xb, nbins, train_idx, y, sw, rng_seed, n_trees=300,
                    lr=0.09, max_depth=2, lam=1.0, min_h=2.0)
                s = np.full(len(test_idx), init)
                for nodes in trees:
                    s = s + lr * tree_predict(nodes, Xb, test_idx)
            elif variant == 'rf':
                trees = train_rf(Xb, nbins, train_idx, y, sw, rng_seed)
                p = np.mean([tree_predict(nodes, Xb, test_idx)
                             for nodes in trees], axis=0)
                p = np.clip(p, 1e-6, 1 - 1e-6)
                s = np.log(p / (1 - p))
            else:  # pairgbt
                pairs = fold_pairs(ad, attr, seed, fold, pair_data)
                trees, lr = train_pair_gbt(Xb, nbins, train_idx_all(
                    ad, seed, fold), pairs, rng_seed)
                s = np.zeros(len(test_idx))
                for nodes in trees:
                    s = s + lr * tree_predict(nodes, Xb, test_idx)
        elif variant in ('pair', 'pair_reg'):
            pairs = fold_pairs(ad, attr, seed, fold, pair_data)
            l2 = 0.1 if variant == 'pair_reg' else 0.01
            w, b, mu, sd = train_pair_linear(
                X, train_idx_all(ad, seed, fold), pairs, l2=l2)
            s = ((X[test_idx] - mu) / sd) @ w + b
        else:
            raise ValueError(variant)
        for idx, si in zip(test_idx, s):
            out[id(ad.entries[idx][3])] = float(si)
        log(f'学習 {variant} {attr} seed{seed} fold{fold} 完了')
    return out


def train_idx_all(ad, seed, fold):
    """中立含む全学習行（ペア学習用）。"""
    return np.where(ad.folds(seed) != fold)[0]


def fold_pairs(ad, attr, seed, fold, pair_data):
    """学習fold内のペアだけに絞り、extra_w を重みに掛ける。"""
    pi, pj, pdu, pw, ai, adu, aw = pair_data[attr]
    fold_arr = ad.folds(seed)
    # extra_w は中立含む学習行で計算（extra_weights include_neutral=True）
    tr_idx, extra = extra_weights(ad, seed, fold, include_neutral=True)
    extra_of = np.ones(len(ad.entries))
    extra_of[tr_idx] = extra
    keep = (fold_arr[pi] != fold) & (fold_arr[pj] != fold)
    keep_a = fold_arr[ai] != fold
    return (pi[keep], pj[keep], pdu[keep],
            pw[keep] * np.sqrt(extra_of[pi[keep]] * extra_of[pj[keep]]),
            ai[keep_a], adu[keep_a], aw[keep_a] * extra_of[ai[keep_a]])


def scores_to_probs(scores, variant):
    if variant in ('pair', 'pair_reg', 'pairgbt'):
        return {k: float(sigmoid(s + LOGIT_TH)) for k, s in scores.items()}
    return {k: float(sigmoid(s)) for k, s in scores.items()}


# ---------- 順位診断 ----------
def auc(pos, neg):
    if len(pos) == 0 or len(neg) == 0:
        return float('nan')
    vals = np.concatenate([pos, neg])
    order = np.argsort(vals, kind='mergesort')
    ranks = np.empty(len(vals), dtype=float)
    ranks[order] = np.arange(1, len(vals) + 1)
    # 同点平均順位
    sv = vals[order]
    i = 0
    while i < len(sv):
        j = i
        while j + 1 < len(sv) and sv[j + 1] == sv[i]:
            j += 1
        if j > i:
            ranks[order[i:j + 1]] = ranks[order[i:j + 1]].mean()
        i = j + 1
    rp = ranks[:len(pos)].sum()
    return (rp - len(pos) * (len(pos) + 1) / 2) / (len(pos) * len(neg))


def rank_diag(ad, attr, scores, probs):
    y = ad.y
    s = np.array([scores[id(e[3])] for e in ad.entries])
    p = np.array([probs[id(e[3])] for e in ad.entries])
    parts = []
    for lab, name in ((1, '直'), (0, '壊'), (-1, '中')):
        m = y == lab
        parts.append(f'{name}n{int(m.sum())} p平均{p[m].mean():.3f} '
                     f'通過{(p[m] > TH).mean():.3f}')
    groups = collections.defaultdict(list)
    for idx, key in enumerate(group_keys(ad, attr)):
        groups[key].append(idx)
    top_fix = top_tot = 0
    for idxs in groups.values():
        if any(y[i] == 1 for i in idxs) and len(idxs) >= 2:
            top_tot += 1
            if y[max(idxs, key=lambda i: s[i])] == 1:
                top_fix += 1
    print(f'  順位診断 {attr}: ' + ' / '.join(parts) +
          f' / AUC直vs壊{auc(s[y == 1], s[y == 0]):.3f} '
          f'直vs中{auc(s[y == 1], s[y == -1]):.3f} '
          f'グループargmax直し {top_fix}/{top_tot}'
          f'({top_fix / max(top_tot, 1):.3f})', flush=True)


# ---------- 実行 ----------
def run_variants(data, whole, attr_data, Xs, pair_data, variants, seeds,
                 results, diag_seed=None):
    for variant in variants:
        labels = [variant]
        if variant in ('pair', 'pair_reg', 'pairgbt'):
            labels = [variant, variant + '_p75']
        probs_by_label = {lab: {} for lab in labels}
        for attr in ATTRS:
            ad = attr_data[attr]
            per_seed_scores = {}
            for seed in seeds:
                per_seed_scores[seed] = cv_scores(
                    ad, attr, Xs[attr], seed, variant, pair_data)
            for lab in labels:
                probs_by_label[lab][attr] = {
                    seed: scores_to_probs(
                        per_seed_scores[seed],
                        variant if lab == variant else 'p75')
                    for seed in seeds}
            if diag_seed is not None and diag_seed in per_seed_scores:
                print(f'[{variant}] seed{diag_seed} 順位診断:')
                rank_diag(ad, attr, per_seed_scores[diag_seed],
                          probs_by_label[variant][attr][diag_seed])
        for lab in labels:
            results[lab] = evaluate(data, probs_by_label[lab], whole, seeds)
            print_variant(lab, results[lab])
            log(f'評価 {lab} seeds={seeds} 完了')


def main():
    args = sys.argv[1:]
    seeds = [0, 1, 2]
    indep_seeds = [20, 21]
    variants = ['base', 'gbt', 'gbt3', 'rf', 'pair', 'pair_reg', 'pairgbt']
    idx = 0
    while idx < len(args):
        if args[idx] == '--seeds':
            seeds = [int(x) for x in args[idx + 1].split(',')]
            idx += 2
        elif args[idx] == '--indep-seeds':
            indep_seeds = [] if args[idx + 1] == 'none' else \
                [int(x) for x in args[idx + 1].split(',')]
            idx += 2
        elif args[idx] == '--variants':
            variants = args[idx + 1].split(',')
            idx += 2
        else:
            raise SystemExit(f'未知の引数: {args[idx]}')
    print(f'変種={variants} seeds={seeds} 独立seed={indep_seeds} '
          f'p>{TH}固定（pair系主接続はゲートs>0）', flush=True)
    try:
        import sklearn  # noqa: F401
        print('sklearn: 利用可')
    except ImportError:
        print('sklearn: 利用不可（自前ヒストグラム木で代替）')

    data = load_data()
    prepare_items(data)
    f_base, _ = build_phi(data, 'base')
    w_margin = train_oof(data, 'base', f_dim=f_base, margin_c=0.2)
    for items in data.values():
        for it in items.values():
            it['_margin_off'] = phi_offset(it, 'base',
                                          w_margin[it['_fold']])
    apply_custom_offset(data, lambda it: it['_margin_off'])
    build_base(data)
    build_neighborhood_candidates(data, 'both')
    build_pcands_with_chunks(data)
    build_bundles(data)
    log('候補構築完了')
    whole = whole_outs_coef(data, -0.30)
    m_whole_mp = sentence_metrics('mp', data['mp'], whole['mp'])
    print(f'  切替のmp側（先生文全体coef-0.30・全変種共通）: '
          f'exact{m_whole_mp["exact"]} 高い{m_whole_mp["high"]} '
          f'かな{m_whole_mp["allkana"]} 直{m_whole_mp["fix"]}/'
          f'壊{m_whole_mp["brk"]} 重{m_whole_mp["weighted"]} '
          f'対両側{m_whole_mp["both"]}/126（切替の対両側はこの値）')

    for attr in ATTRS:
        for items in data.values():
            for it in items.values():
                INTR_FN[attr](it)  # _intr を候補へ付ける（既存基盤と同じ）
    attr_data = {attr: AttrData(data, attr) for attr in ATTRS}
    Xs = {}
    pair_data = {}
    for attr in ATTRS:
        ad = attr_data[attr]
        Xs[attr] = np.hstack([ad.base_X, ad.intr_X])
        ad.base_X = ad.intr_X = None  # Xsへ複写済み（メモリ節約）
        lab = collections.Counter(int(v) for v in ad.y)
        util = utilities(ad)
        pair_data[attr] = build_pairs(ad, attr, util, None)
        pi, _pj, _pdu, _pw, ai, _adu, _aw = pair_data[attr]
        print(f'  {attr} 候補{len(ad.entries)} 直し{lab[1]}/壊し{lab[0]}/'
              f'中立{lab[-1]} 素性{Xs[attr].shape[1]}次元 '
              f'ペア{len(pi)} アンカー{len(ai)}')

    results = {}
    run_variants(data, whole, attr_data, Xs, pair_data, variants, seeds,
                 results, diag_seed=seeds[0])
    print('\n== baseとのseed対応差分（主seed）')
    for lab in list(results):
        print_paired(results, lab, 'base')

    # 過学習チェック: 主seedで bigDP重み付き最良の新規変種 + base + pair
    if indep_seeds:
        new_labels = [lab for lab in results if lab != 'base']
        if new_labels:
            best = max(new_labels, key=lambda lab: (
                np.mean([m['weighted'] for m in results[lab]['bigDP']]),
                -np.mean([m['high'] for m in results[lab]['bigDP']])))
            print(f'\n== 独立seed確認 seeds={indep_seeds} '
                  f'（主seed最良の新規変種={best}、base、pair）')
            indep_variants = []
            for lab in ('base', best.replace('_p75', ''), 'pair'):
                if lab not in indep_variants:
                    indep_variants.append(lab)
            indep_results = {}
            run_variants(data, whole, attr_data, Xs, pair_data,
                         indep_variants, indep_seeds, indep_results)
            print('\n== baseとのseed対応差分（独立seed）')
            for lab in list(indep_results):
                print_paired(indep_results, lab, 'base')
    log('完了')


if __name__ == '__main__':
    main()
