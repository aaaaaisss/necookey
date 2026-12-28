#!/usr/bin/env python3
"""候補生成・先生スコア・採用判定の突破口探索（影評価、2026-12-29）。

既定挙動は変えない。報告用80対は使わない。端末ログ原文は使わない。
再推論なし（Exner latfbキャッシュ再利用）。

基盤（再現ベース、事前固定）:
  マージンoffset(c=0.2,OOF seed0 fold) + seg3+bnd3crosslat+近傍both
  チャンク + 経路候補 + 原子部分採用DP(ボーナス0.5・全部かなガード)
  + 文脈切替(big=DP / mp=先生文全体coef-0.30)。
  判別器は出典+内在素性(base_intr)、wlogreg、5-fold CV、
  big+mp合算学習、閾値 p>0.75 事前固定（掃引しない）。
  base = intr_neu025_atoms（cands/pcands plain、atomsのみ中立罰則0.25）。
  既知の目安(seed0-2): big高い72-73 / 切替高い76-77 /
  big exact約2620 / 切替exact約2801-2805 / 全部かな60 /
  mp対両側57-70/126（mpDPと切替mp側で異なる）。
  目標: 高い30以下。壊しは2倍で数える（重み付き=直し-2*壊し）。

未試行の手（単なる閾値スイープ、蒸留・部分クレジット・非線形MLPの
焼き直しは除く）:
1. h57/古典合意素性 (h57): 現行pcands/atoms判別器には古典プール順位・
   h57点・区間記録(bestScore/marginVsRival/bestPoolRank/expr)が入って
   いない。適用表記のプール順位/h57差と、差分区間ごとの区間記録差を
   3判別器へ追加する（S9/Exner/古典/h57の合意・不一致の校正）。
2. ラティス事後確率素性 (post): 先生スコア(coef=-0.157,offset後)と
   古典コストのGibbs分布(T=1/4, 2)で前向き-後ろ向きし、差分区間表記
   タイリングの事後確率log・古典表記とのlog oddsを素性化する。
   max-marginal（最良経路差）とは別に「経路の質量」を測る。
3. 合意類似度素性 (agree): 適用表記とS9出力・先生文全体(-0.157/-0.30)・
   古典表記の文字列類似度（連続値。現行は完全一致/部分文字列のみ）。
4. 効用3クラス判別器 (util3): 直し/壊し/中立の3クラスsoftmaxを学習し
   （中立を捨てず・負例にもせず独立クラス化）、採用値を
   U=P(直し)-2*P(壊し) とする。p=clip(0.5+0.5U) で既存ゲート/DPへ接続
   （p>0.75 <=> U>0.5）。感度として p=sigmoid(2U) も同じ確率から出す。
   util3_dec はゲートを期待効用 U>0（壊し2倍の下で正の期待値）に置き、
   原子DP値=2U と分離する決定論的な動作点（閾値掃引ではない）。
5. 区間/文listwise効用学習 (listwise): 競合候補+古典（不変更）を
   1グループのsoftmaxとし、期待効用 E[u]（直し+1、古典が高い文の直しは
   追加+1、壊し-2、新規高い-1追加、中立-0.2、古典0）+0.1*エントロピー
   を直接最大化する。cands/atomsは同一区間の競合、pcandsは文内競合。
   p=sigmoid(候補スコア)（古典スコア0が錨）。listwise_dec はゲートを
   スコア>0（古典より期待効用が高い）に置き原子DP値=スコアと分離する。
   listwise2 は期待効用直接最大化の尺度暴走（実測で崩壊）を受け、効用
   softmax目標（温度0.5、古典含む）へのKL最小化で尺度を固定した改訂版。
   listwise3 は候補バイアス（古典0への切片）を足した版。
10. 原子DP直接選択 (atomdp): 経路ゲートを介さず原子+チャンク置換の
    非重複部分集合を価値logit(p)-logit(0.75)のDPで直接選ぶ。
6. バギング (bag8): 文単位ブートストラップ重み+素性70%サブサンプルの
   wlogreg 8本平均（判別器アンサンブル、分散低減）。
7. 候補多様化 (canddiv): 経路候補へ古典プール上位20表記（h57候補その
   もの。現行pcandsに無い）、latk/segk k=10->30、先生係数追加グリッド
   (-0.02/-0.08/-0.22/-0.45/-0.9)、辺再利用ペナルティ1.0の多様化
   Viterbi 10本を追加し、原子を作り直す。到達性(oracle)も併記。

8. 害予測素性 (harmfeat): 古典が誤り/高い確率を文単位モデル（先生差・
   S9不一致・プール順位/h57差・区間margin等）で入れ子OOF予測し、
   [p_err, logit(p_err), p_high] を3判別器へ追加する。直しは古典誤り文
   でしか、壊しは古典正解文でしか起きないため、この条件付けが現行
   判別器に欠けている。harm_x / util3_harm / listwise_harm は組合せ。
9. 害予測条件付きゲート (harmgate): base確率のまま、文別ゲートを
   th=0.75-0.3*p_err へ緩める（原子DPは不変）。選択的採用のリスク制御。
   harmgate2 は期待効用>0の条件 p/(1-p)>2(1-p_err)/p_err から文別
   ゲートを導く形（p_errが低い文では厳しく、高い文では緩く）。

組合せ変種 (util3_x / listwise_x / bag8_x / canddiv_x / canddiv_util3)
は上記の組合せで、実行時に明示指定したときだけ測る（事後選択の楽観に
注意。独立seed確認は --seeds 20,21,22,23,24 等で別途行う）。

使い方:
  overnight_adoption_shadow.py [変種 ...] [--seeds 0,1,2]
  変種省略時: base base_intr h57 post agree xfeat util3 listwise bag8
評価: p>0.75固定、bigDP/mpDP/切替の exact/高い/全部かな/直し/壊し/
重み付き、mp対両側/126。seed平均と範囲、baseとのseed対応差分。
"""
import collections
import difflib
import math
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from boundary_free_shadow import boundary_outs, load_data
from bundle_partial_probe import (apply_replacements, build_bundles,
                                  build_pcands_with_chunks,
                                  combo_reachability, is_allkana_result,
                                  partial_dp_outs)
from chunk_diff_shadow import (best_path, classical_tiling, diff_chunks,
                               sentence_metrics)
from constrained_viterbi_shadow import (build_base,
                                       build_neighborhood_candidates)
import intr_neutral_shadow
from intr_neutral_shadow import extra_weights, train_weighted_logreg_gen
from lattice_teacher_shadow import SETS, is_exact, is_high, is_lenient
from multi_teacher_shadow import DIGIT, KANJI, kbest_tilings, path_surface
from path_unit_shadow import cand_ok
from s9_discriminator import surface_kind
from source_free_signal_shadow import ATTRS, INTR_FN, AttrData
from teacher_bundle_shadow import apply_custom_offset, whole_outs_coef
from teacher_score_probe import build_phi, phi_offset, prepare_items, train_oof
from ev2 import nfkc

T0 = time.time()
TH = 0.75  # 事前固定。掃引しない


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


# ---------- 候補の適用表記と差分区間 ----------
def cand_applied_diffs(it, attr, c):
    """(適用表記, [(s,e,t_surf,c_surf), ...]) を返す。"""
    if attr == 'cands':
        parts = [e[2] for e in it['classical'][:c['ci']]] + [c['t_surf']] + \
            [e[2] for e in it['classical'][c['cj']:]]
        return ''.join(parts), [(c['s'], c['e'], c['t_surf'], c['c_surf'])]
    if attr == 'pcands':
        return c['surf'], [(dc['s'], dc['e'], dc['t_surf'], dc['c_surf'])
                           for dc in c['dchunks']]
    s, e, t = c['reps'][0]
    c_surf = ''.join(ed[2] for ed in it['classical']
                     if s <= ed[0] and ed[1] <= e)
    return c['surf'], [(s, e, t, c_surf)]


# ---------- h57/プール/区間記録の読み込み ----------
def load_h57():
    """pool_map[name][id]={nfkc表記:(順位,h57点)}、
    seg_map[name][id]={(s,e,nfkc表記):dict(score,margin,rank,expr)}。"""
    pool_map, seg_map = {}, {}
    for name in ('big', 'mp'):
        prefix = SETS[name]['pool'].replace('.pool.tsv', '')
        pm = collections.defaultdict(dict)
        with open(prefix + '.scores.tsv', encoding='utf-8') as fh:
            next(fh)
            for line in fh:
                f = line.rstrip('\n').split('\t')
                if len(f) < 4:
                    continue
                key = nfkc(f[2])
                rank = int(f[1])
                if key not in pm[f[0]] or rank < pm[f[0]][key][0]:
                    pm[f[0]][key] = (rank, float(f[3]))
        pool_map[name] = pm
        sm = collections.defaultdict(dict)
        with open(SETS[name]['segments'], encoding='utf-8') as fh:
            next(fh)
            for line in fh:
                f = line.rstrip('\n').split('\t')
                if len(f) < 12:
                    continue
                key = (int(f[1]), int(f[2]), nfkc(f[4]))
                rec = dict(score=float(f[7]), rank=int(f[6]),
                           expr=float(f[10]),
                           margin=float(f[11]) if f[11] else 0.0)
                old = sm[f[0]].get(key)
                if old is None or rec['score'] > old['score']:
                    sm[f[0]][key] = rec
        seg_map[name] = sm
        log(f'h57記録 {name}: プール{sum(len(v) for v in pm.values())}表記 '
            f'区間{sum(len(v) for v in sm.values())}件')
    return pool_map, seg_map


def h57_feats(it, name, i, applied, diffs, pool_map, seg_map):
    pm = pool_map[name].get(i, {})
    hit = pm.get(nfkc(applied))
    base_hit = pm.get(nfkc(it['base']))
    rank = hit[0] if hit else 200
    h57_diff = (hit[1] - base_hit[1]) if (hit and base_hit) else 0.0
    sm = seg_map[name].get(i, {})
    score_d, margin_d, rank_d, expr_d = [], [], [], []
    miss_t = miss_c = 0
    for s, e, t, c in diffs:
        rt = sm.get((s, e, nfkc(t)))
        rc = sm.get((s, e, nfkc(c)))
        miss_t += rt is None
        miss_c += rc is None
        score_d.append((rt['score'] if rt else 0.0) -
                       (rc['score'] if rc else 0.0))
        margin_d.append((rt['margin'] if rt else 0.0) -
                        (rc['margin'] if rc else 0.0))
        rank_d.append(math.log1p(rc['rank'] if rc else 200) -
                      math.log1p(rt['rank'] if rt else 200))
        expr_d.append((rt['expr'] if rt else 0.0) -
                      (rc['expr'] if rc else 0.0))
    nd = max(len(diffs), 1)
    return [
        1.0 if hit else 0.0,
        math.log1p(min(rank, 200)),
        h57_diff,
        1.0 if rank <= 5 else 0.0,
        1.0 if rank <= 20 else 0.0,
        float(np.mean(score_d)) if score_d else 0.0,
        float(np.min(score_d)) if score_d else 0.0,
        float(np.sum(score_d)),
        float(np.mean(margin_d)) if margin_d else 0.0,
        float(np.mean(rank_d)) if rank_d else 0.0,
        float(np.mean(expr_d)) if expr_d else 0.0,
        miss_t / nd,
        miss_c / nd,
    ]


# ---------- ラティス事後確率 ----------
class Posterior:
    """先生/コストGibbs分布の前向き-後ろ向きと区間表記タイリング質量。"""

    def __init__(self, it):
        self.it = it
        self.edges = it['edges']
        self.by_start_surf = collections.defaultdict(list)
        for e in self.edges:
            self.by_start_surf[(e[0], nfkc(e[2]))].append(e)
        self.systems = {}
        teacher = np.array([it['score_of'][e] for e in self.edges])
        cost = np.array([-it['costs'][e] / 1000.0 for e in self.edges])
        for kind, scores, temps in (('teacher', teacher, (1.0, 4.0)),
                                    ('cost', cost, (2.0,))):
            for temp in temps:
                self.systems[(kind, temp)] = self._fb(scores / temp)
        self._inside_cache = {}

    def _fb(self, scaled):
        n = self.it['n']
        by_start = collections.defaultdict(list)
        for e, sc in zip(self.edges, scaled):
            if 0 <= e[0] < e[1] <= n:
                by_start[e[0]].append((e[1], sc))
        fwd = [-np.inf] * (n + 1)
        fwd[0] = 0.0
        for pos in range(n):
            if not np.isfinite(fwd[pos]):
                continue
            for e, sc in by_start.get(pos, []):
                v = fwd[pos] + sc
                fwd[e] = np.logaddexp(fwd[e], v)
        bwd = [-np.inf] * (n + 1)
        bwd[n] = 0.0
        for pos in range(n - 1, -1, -1):
            for e, sc in by_start.get(pos, []):
                if np.isfinite(bwd[e]):
                    bwd[pos] = np.logaddexp(bwd[pos], sc + bwd[e])
        edge_scaled = {e: float(sc) for e, sc in zip(self.edges, scaled)}
        return fwd, bwd, fwd[n], edge_scaled

    def _inside(self, kind, temp, s, e, surf):
        """区間[s,e)をちょうど表記surfで覆うタイリングのlogsumexp（縮尺後）。"""
        key = (kind, temp, s, e, surf)
        if key in self._inside_cache:
            return self._inside_cache[key]
        _, _, _, edge_scaled = self.systems[(kind, temp)]
        # dp[(読み位置, 表記位置)] = logsumexp
        dp = {(s, 0): 0.0}
        for pos in range(s, e):
            for (p, off), val in list(dp.items()):
                if p != pos:
                    continue
                for length in range(1, len(surf) - off + 1):
                    piece = surf[off:off + length]
                    for ed in self.by_start_surf.get((pos, piece), []):
                        if ed[1] > e:
                            continue
                        st = (ed[1], off + length)
                        dp[st] = np.logaddexp(dp.get(st, -np.inf),
                                              val + edge_scaled[ed])
        out = dp.get((e, len(surf)), -np.inf)
        self._inside_cache[key] = out
        return out

    def logpost(self, kind, temp, s, e, surf):
        fwd, bwd, z, _ = self.systems[(kind, temp)]
        inside = self._inside(kind, temp, s, e, nfkc(surf))
        if not np.isfinite(inside) or not np.isfinite(z):
            return -30.0, 1.0
        return float(np.clip(fwd[s] + inside + bwd[e] - z, -30.0, 0.0)), 0.0


def post_feats(post, diffs):
    feats = []
    for kind, temp in (('teacher', 1.0), ('teacher', 4.0), ('cost', 2.0)):
        lp_t, diff, miss = [], [], 0.0
        for s, e, t, c in diffs:
            lt, mt = post.logpost(kind, temp, s, e, t)
            lc, _ = post.logpost(kind, temp, s, e, c)
            lp_t.append(lt)
            diff.append(lt - lc)
            miss += mt
        feats += [float(np.sum(lp_t)) if lp_t else 0.0,
                  float(np.sum(diff)) if diff else 0.0,
                  float(np.min(diff)) if diff else 0.0,
                  miss / max(len(diffs), 1)]
    return feats


def _sim(a, b):
    if not a or not b:
        return 0.0
    return difflib.SequenceMatcher(None, nfkc(a), nfkc(b),
                                   autojunk=False).ratio()


def agree_feats(it, applied):
    return [
        _sim(applied, it['s9']),
        1.0 if it['s9'] else 0.0,
        _sim(applied, it['teachers'][-0.157]),
        _sim(applied, it['teachers'][-0.30]),
        _sim(applied, it['base']),
    ]


def extra_blocks(data, attr_data, pool_map, seg_map):
    """attr -> {'h57':X,'post':X,'agree':X}（entries順に整列）。"""
    posts = {}
    blocks = {}
    for attr in ATTRS:
        rows = {'h57': [], 'post': [], 'agree': []}
        for name, i, _group, c, _bh in attr_data[attr].entries:
            it = data[name][i]
            applied, diffs = cand_applied_diffs(it, attr, c)
            rows['h57'].append(h57_feats(it, name, i, applied, diffs,
                                         pool_map, seg_map))
            if (name, i) not in posts:
                posts[(name, i)] = Posterior(it)
            rows['post'].append(post_feats(posts[(name, i)], diffs))
            rows['agree'].append(agree_feats(it, applied))
        blocks[attr] = {k: np.array(v, dtype=float) for k, v in rows.items()}
        log(f'追加素性 {attr}: ' +
            ' '.join(f'{k}{v.shape[1]}次元' for k, v in blocks[attr].items()))
    return blocks


def feat_matrix(attr_data, blocks, attr, featset, intr_names):
    base = np.hstack([attr_data[attr].base_X, attr_data[attr].intr_X])
    if featset == 'base':
        return base
    if featset == 'xfeat':
        return np.hstack([base, blocks[attr]['h57'], blocks[attr]['post'],
                          blocks[attr]['agree']])
    return np.hstack([base, blocks[attr][featset]])


# ---------- 効用 ----------
def utilities(attr_data_attr):
    """候補効用: 直し+1(古典が高い文は追加+1)/壊し-2(新規高い追加-1)/
    中立-0.2。古典（不変更）は0。"""
    u = np.empty(len(attr_data_attr.entries))
    for idx, (_n, _i, _g, c, base_high) in enumerate(
            attr_data_attr.entries):
        if c['label'] == 1:
            u[idx] = 1.0 + (1.0 if base_high else 0.0)
        elif c['label'] == 0:
            applied_high = c.get('applied_high')
            u[idx] = -2.0 - (1.0 if applied_high and not base_high else 0.0)
        else:
            u[idx] = -0.2
    return u


# ---------- 学習器 ----------
def train_util3(X, y_label, extra_w, l2=1.0, iters=300, lr=0.5):
    """3クラスsoftmax（0=直し,1=壊し,2=中立）。クラス重み1/2/0.25。"""
    X = np.asarray(X, dtype=float)
    cls = np.where(y_label == 1, 0, np.where(y_label == 0, 1, 2))
    class_w = np.array([1.0, 2.0, 0.25])[cls]
    sw = class_w * np.asarray(extra_w, dtype=float)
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


def predict_util3(model, X):
    W, b, mu, sd = model
    S = ((np.asarray(X, dtype=float) - mu) / sd) @ W + b
    S -= S.max(1, keepdims=True)
    P = np.exp(S)
    P /= P.sum(1, keepdims=True)
    return P[:, 0] - 2.0 * P[:, 1]  # U = P(直し)-2P(壊し)


def group_keys(attr_data_attr, attr):
    keys = []
    for name, i, _g, c, _bh in attr_data_attr.entries:
        if attr == 'cands':
            keys.append((name, i, c['ci'], c['cj']))
        elif attr == 'atoms':
            s, e, _t = c['reps'][0]
            keys.append((name, i, s, e))
        else:
            keys.append((name, i))
    return keys


def train_listwise(X, util, groups, l2=1.0, iters=300, lr=0.5, tau=0.1):
    """競合+古典(スコア0,効用0)のsoftmaxで E[u]+tau*H を最大化。"""
    X = np.asarray(X, dtype=float)
    mu, sd = X.mean(0), X.std(0) + 1e-9
    Xs = (X - mu) / sd
    gmap = {}
    gid = np.empty(len(groups), dtype=int)
    for k, g in enumerate(groups):
        if g not in gmap:
            gmap[g] = len(gmap)
        gid[k] = gmap[g]
    ng = len(gmap)
    w = np.zeros(X.shape[1])
    for _ in range(iters):
        s = Xs @ w
        gmax = np.zeros(ng)
        np.maximum.at(gmax, gid, s)
        gmax = np.maximum(gmax, 0.0)
        ex = np.exp(s - gmax[gid])
        denom = np.exp(-gmax)
        np.add.at(denom, gid, ex)
        p = ex / denom[gid]
        p0 = np.exp(-gmax) / denom
        eu = np.zeros(ng)
        np.add.at(eu, gid, p * util)
        ent = -p0 * np.log(np.maximum(p0, 1e-12))
        np.add.at(ent, gid, -p * np.log(np.maximum(p, 1e-12)))
        g = p * ((eu[gid] - util) +
                 tau * (np.log(np.maximum(p, 1e-12)) + ent[gid])) / ng
        w -= lr * (Xs.T @ g + l2 * w / ng)
    return w, mu, sd


def train_listwise2(X, util, groups, temp=0.5, l2=0.01, iters=300, lr=0.5):
    """競合+古典(スコア0,効用0)のsoftmaxを、効用softmax目標
    q_c は exp(u_c/temp) に比例（古典含む）へKL最小化で合わせる。
    期待効用直接最大化(listwise)はスコア尺度が暴れて較正が崩れたため、
    目標分布で尺度を固定する形。"""
    X = np.asarray(X, dtype=float)
    mu, sd = X.mean(0), X.std(0) + 1e-9
    Xs = (X - mu) / sd
    gmap = {}
    gid = np.empty(len(groups), dtype=int)
    for k, g in enumerate(groups):
        if g not in gmap:
            gmap[g] = len(gmap)
        gid[k] = gmap[g]
    ng = len(gmap)
    # 目標q（古典オプション exp(0)=1 を分母に含む）
    eu = np.exp(util / temp)
    denom_q = np.ones(ng)
    np.add.at(denom_q, gid, eu)
    q = eu / denom_q[gid]
    w = np.zeros(X.shape[1])
    for _ in range(iters):
        s = Xs @ w
        gmax = np.zeros(ng)
        np.maximum.at(gmax, gid, s)
        gmax = np.maximum(gmax, 0.0)
        ex = np.exp(s - gmax[gid])
        denom = np.exp(-gmax)
        np.add.at(denom, gid, ex)
        p = ex / denom[gid]
        g = (p - q) / ng
        w -= lr * (Xs.T @ g + l2 * w)
    return w, mu, sd


def train_listwise3(X, util, groups, temp=0.5, l2=0.01, iters=300, lr=0.5):
    """listwise2に候補バイアスbを足した版（スコア=w・x+b、古典0）。
    バイアスなしでは中立候補の目標スコア-0.4を全候補へ置けず尺度が崩れた。"""
    X = np.asarray(X, dtype=float)
    mu, sd = X.mean(0), X.std(0) + 1e-9
    Xs = (X - mu) / sd
    gmap = {}
    gid = np.empty(len(groups), dtype=int)
    for k, g in enumerate(groups):
        if g not in gmap:
            gmap[g] = len(gmap)
        gid[k] = gmap[g]
    ng = len(gmap)
    eu = np.exp(util / temp)
    denom_q = np.ones(ng)
    np.add.at(denom_q, gid, eu)
    q = eu / denom_q[gid]
    w = np.zeros(X.shape[1])
    b = 0.0
    for _ in range(iters):
        s = Xs @ w + b
        gmax = np.zeros(ng)
        np.maximum.at(gmax, gid, s)
        gmax = np.maximum(gmax, 0.0)
        ex = np.exp(s - gmax[gid])
        denom = np.exp(-gmax)
        np.add.at(denom, gid, ex)
        p = ex / denom[gid]
        g = (p - q) / ng
        w -= lr * (Xs.T @ g + l2 * w)
        b -= lr * g.sum()
    return w, b, mu, sd


def cv_probs(attr_data, X, seed, mode, attr, util=None, groups=None):
    """mode: plain/neu025/util3/listwise/bag_plain/bag_neu025。
    戻り値 id(cand)->p（util3はU、他は確率）。"""
    ad = attr_data[attr]
    fold_arr = ad.folds(seed)
    probs = {}
    for fold in range(5):
        if isinstance(X, tuple):  # (土台行列, fold別追加素性) 省メモリ
            Xf = np.hstack([X[0], X[1][fold]])
        elif isinstance(X, dict):
            Xf = X[fold]
        else:
            Xf = X
        test_idx = np.where(fold_arr == fold)[0]
        if mode in ('plain', 'neu025', 'bag_plain', 'bag_neu025'):
            neu = mode.endswith('neu025')
            train_idx, extra = extra_weights(ad, seed, fold,
                                             include_neutral=neu)
            neu_w = 0.25 if neu else None
            if mode.startswith('bag'):
                item_keys = [(ad.entries[k][0], ad.entries[k][1])
                             for k in train_idx]
                uniq_items = sorted(set(item_keys))
                item_pos = {k: j for j, k in enumerate(uniq_items)}
                row_item = np.array([item_pos[k] for k in item_keys])
                acc = np.zeros(len(test_idx))
                for bag in range(8):
                    rng = np.random.default_rng(
                        seed * 10000 + fold * 100 + bag)
                    counts = rng.multinomial(
                        len(uniq_items),
                        np.ones(len(uniq_items)) / len(uniq_items))
                    mult = counts[row_item].astype(float)
                    mask = rng.random(Xf.shape[1]) < 0.7
                    if mask.sum() < 5:
                        mask[:5] = True
                    model = train_weighted_logreg_gen(
                        Xf[train_idx][:, mask], ad.y[train_idx],
                        extra * mult, brk_w=2.0, neu_w=neu_w)
                    w, b, mu, sd = model
                    acc += 1 / (1 + np.exp(
                        -(((Xf[test_idx][:, mask] - mu) / sd) @ w + b)))
                p = acc / 8.0
            else:
                w, b, mu, sd = train_weighted_logreg_gen(
                    Xf[train_idx], ad.y[train_idx], extra,
                    brk_w=2.0, neu_w=neu_w)
                p = 1 / (1 + np.exp(-(((Xf[test_idx] - mu) / sd) @ w + b)))
        elif mode == 'util3':
            train_idx, extra = extra_weights(ad, seed, fold,
                                             include_neutral=True)
            model = train_util3(Xf[train_idx], ad.y[train_idx], extra)
            p = predict_util3(model, Xf[test_idx])
        elif mode in ('listwise', 'listwise2', 'listwise3'):
            train_idx = np.where(fold_arr != fold)[0]
            trainer = {'listwise': train_listwise,
                       'listwise2': train_listwise2,
                       'listwise3': train_listwise3}[mode]
            model = trainer(Xf[train_idx], util[train_idx],
                            [groups[k] for k in train_idx])
            if mode == 'listwise3':
                w, b, mu, sd = model
                s = ((Xf[test_idx] - mu) / sd) @ w + b
            else:
                w, mu, sd = model
                s = ((Xf[test_idx] - mu) / sd) @ w
            p = 1 / (1 + np.exp(-s))
        else:
            raise ValueError(mode)
        for idx, pi in zip(test_idx, p):
            probs[id(ad.entries[idx][3])] = float(pi)
    return probs


# ---------- 害予測（古典が誤り/高い確率） ----------
def item_harm_feats(data, pool_map, seg_map):
    """文単位の内在素性とラベル（古典誤り/古典高い）。
    戻り値 items_list=[(name,i)], X, y_err, y_high。"""
    keys, rows, y_err, y_high = [], [], [], []
    for name, items in data.items():
        for i, it in items.items():
            r = it['row']
            screen = r.get('screen') or ''
            c_score = sum(it['score_of'].get(e, -20.0)
                          for e in it['classical'])
            sd_teacher = it['best_t'] - c_score
            pm = pool_map[name].get(i, {})
            base_hit = pm.get(nfkc(it['base']))
            top = sorted(pm.values())[:2]
            top_margin = (top[0][1] - top[1][1]) if len(top) == 2 else 0.0
            s9_hit = pm.get(nfkc(it['s9'])) if it['s9'] else None
            t_hit = pm.get(nfkc(it['teachers'][-0.157]))
            sm = seg_map[name].get(i, {})
            margins, ranks, miss = [], [], 0
            for s, e, surf in it['classical']:
                rec = sm.get((s, e, nfkc(surf)))
                if rec is None:
                    miss += 1
                else:
                    margins.append(rec['margin'])
                    ranks.append(math.log1p(rec['rank']))
            pc_sd = [c['feats'][0] for c in it['pcands']] or [0.0]
            rows.append([
                it['n'] / 32.0,
                1.0 if (screen or r.get('ctx')) else 0.0,
                sd_teacher,
                sd_teacher / max(it['n'], 1),
                _sim(it['teachers'][-0.157], it['base']),
                _sim(it['teachers'][-0.30], it['base']),
                len({nfkc(v) for v in it['teachers'].values()}) / 5.0,
                _sim(it['s9'], it['base']),
                1.0 if it['s9'] and nfkc(it['s9']) == nfkc(it['base'])
                else 0.0,
                1.0 if it['s9'] else 0.0,
                sum(it['costs'][e] for e in it['classical']) / 1000.0
                / max(it['n'], 1),
                sum(1 for ch in it['base'] if KANJI.search(ch))
                / max(len(it['base']), 1),
                math.log1p(base_hit[0]) if base_hit else math.log1p(200),
                (base_hit[1] - top[0][1]) if (base_hit and top) else 0.0,
                top_margin,
                math.log1p(s9_hit[0]) if s9_hit else math.log1p(200),
                math.log1p(t_hit[0]) if t_hit else math.log1p(200),
                float(np.mean(margins)) if margins else 0.0,
                float(np.min(margins)) if margins else 0.0,
                float(np.mean(ranks)) if ranks else math.log1p(200),
                miss / max(len(it['classical']), 1),
                max(pc_sd),
                math.log1p(len(it['pcands'])),
                math.log1p(len(it['atoms'])),
                math.log1p(len(it['cands'])),
            ])
            keys.append((name, i))
            y_err.append(0.0 if is_lenient(it['base'], r['exp']) else 1.0)
            y_high.append(1.0 if is_high(it['base'], r['exp'],
                                         it['pool']['rank']) else 0.0)
    return keys, np.array(rows, dtype=float), np.array(y_err), \
        np.array(y_high)


def _harm_predict(Xtr, ytr, Xte):
    w, b, mu, sd = train_weighted_logreg_gen(
        Xtr, ytr, np.ones(len(ytr)), brk_w=1.0, neu_w=None)
    return 1 / (1 + np.exp(-(((Xte - mu) / sd) @ w + b)))


def harm_arrays(data, attr_data, pool_map, seg_map, seed):
    """seedのfold割当で害予測素性を候補行へ整列する（入れ子OOF）。

    戻り値 (fold別素性 {attr:{fold:Xharm}}, OOF害予測 {(name,i):(p_err,p_high)})。
    外側fold f のテスト行は fold!=f で学習した害モデル、学習行（fold g!=f）
    は fold not in {f,g} で学習した害モデルで素性化する（漏れなし）。
    素性は [p_err, logit(p_err), p_high]。"""
    from chunk_diff_shadow import fold_of
    keys, X, y_err, y_high = item_harm_feats(data, pool_map, seg_map)
    fold_of_item = {}
    for (name, i), it in [(k, data[k[0]][k[1]]) for k in keys]:
        fold_of_item[(name, i)] = fold_of(
            name, it['row'].get('pair', i), seed)
    folds = np.array([fold_of_item[k] for k in keys])
    # pred[outer_fold][item] = (p_err, p_high)（outer_foldの学習/テスト用）
    pred = {}
    oof = {}
    for outer in range(5):
        p_err = np.zeros(len(keys))
        p_high = np.zeros(len(keys))
        test = folds == outer
        p_err[test] = _harm_predict(X[~test], y_err[~test], X[test])
        p_high[test] = _harm_predict(X[~test], y_high[~test], X[test])
        for g in range(5):
            if g == outer:
                continue
            inner_test = folds == g
            inner_train = ~test & ~inner_test
            p_err[inner_test] = _harm_predict(
                X[inner_train], y_err[inner_train], X[inner_test])
            p_high[inner_test] = _harm_predict(
                X[inner_train], y_high[inner_train], X[inner_test])
        pred[outer] = (p_err, p_high)
        for idx in np.where(test)[0]:
            oof[keys[idx]] = (float(p_err[idx]), float(p_high[idx]))
    # 診断: OOF AUCと較正（誤り率）
    for label, y, col in (('古典誤り', y_err, 0), ('古典高い', y_high, 1)):
        p = np.array([oof[k][col] for k in keys])
        order = np.argsort(p)
        ranks = np.empty(len(p))
        ranks[order] = np.arange(1, len(p) + 1)
        auc = (ranks[y == 1].sum() - (y == 1).sum() *
               ((y == 1).sum() + 1) / 2) / ((y == 1).sum() * (y == 0).sum())
        print(f'  害予測[{label}] seed{seed} 陽性率{y.mean():.3f} '
              f'OOF AUC{auc:.3f} p平均{p.mean():.3f}')
    key_pos = {k: j for j, k in enumerate(keys)}
    out = {}
    for attr in ATTRS:
        rows_pos = np.array([key_pos[(e[0], e[1])]
                             for e in attr_data[attr].entries])
        out[attr] = {}
        for outer in range(5):
            p_err, p_high = pred[outer]
            pe = np.clip(p_err[rows_pos], 1e-4, 1 - 1e-4)
            out[attr][outer] = np.column_stack(
                [pe, np.log(pe / (1 - pe)), p_high[rows_pos]])
    return out, oof


# ---------- 候補多様化 ----------
def make_pcand(it, surf, path, source):
    r = it['row']
    base_ok = is_lenient(it['base'], r['exp'])
    base_high = is_high(it['base'], r['exp'], it['pool']['rank'])
    screen = r.get('screen') or ''
    has_ctx = bool(screen or r.get('ctx'))
    _, dchunks = diff_chunks(it['classical'], path)
    if not dchunks:
        return None
    c_score = sum(it['score_of'].get(e, -20.0) for e in it['classical'])
    c_cost = sum(it['costs'].get(e, 8000 * (e[1] - e[0]))
                 for e in it['classical']) / 1000.0
    t_score = sum(it['score_of'].get(e, -20.0) for e in path)
    t_cost = sum(it['costs'].get(e, 8000 * (e[1] - e[0]))
                 for e in path) / 1000.0
    dcs, chunk_diffs = [], []
    for dc in dchunks:
        sd = (sum(it['score_of'].get(e, -20.0) for e in dc['t_edges']) -
              sum(it['score_of'].get(e, -20.0) for e in dc['c_edges']))
        chunk_diffs.append(sd)
        protected = any(
            it['seg_sources'].get(e, set()) &
            {'user_dictionary', 'learned_dictionary'}
            for e in it['classical'] if dc['s'] <= e[0] and e[1] <= dc['e'])
        dcs.append(dict(
            s=dc['s'], e=dc['e'], c_surf=dc['c_surf'], t_surf=dc['t_surf'],
            score_diff=sd, protected=protected,
            boundary_change=bool(dc['t_edges'] and dc['c_edges'] and
                                 [x[1] for x in dc['t_edges']] !=
                                 [x[1] for x in dc['c_edges']])))
    span = sum(dc['e'] - dc['s'] for dc in dchunks)
    c_bounds = {e[1] for e in it['classical']}
    p_bounds = {e[1] for e in path}
    applied_ok = is_lenient(surf, r['exp'])
    label = 1 if (applied_ok and not base_ok) else \
        0 if (base_ok and not applied_ok) else -1
    dev = max(0.0, it['best_t'] - t_score)
    feats = [
        t_score - c_score, (t_score - c_score) / max(len(dchunks), 1),
        min(chunk_diffs), max(chunk_diffs), c_cost - t_cost,
        len(dchunks), span, span / max(it['n'], 1),
        len(surf), len(surf) - len(it['base']),
        len(path) - len(it['classical']), len(c_bounds ^ p_bounds),
        1, 1, -dev,
        1.0 if source.startswith('teacher') else 0.0,
        1.0 if source == 'teacher-0.157' else 0.0,
        1.0 if source == 'teacher-0.3' else 0.0,
        1.0 if source.startswith('nbhd') else 0.0,
        1.0 if source == 'latk' else 0.0,
        1.0 if source == 'segk' else 0.0,
        1.0 if source == 'chunkdp' else 0.0,
        1.0 if has_ctx else 0.0, it['n'] / 32.0,
        1.0 if DIGIT.search(it['base'] + surf) else 0.0,
        1.0 if surf and not KANJI.search(surf) else 0.0,
        1.0 if it['base'] and not KANJI.search(it['base']) else 0.0,
        1.0 if any(dc['protected'] for dc in dcs) else 0.0,
        1.0 if surf and surf in screen else 0.0,
        1.0 if it['s9'] and nfkc(surf) == nfkc(it['s9']) else 0.0,
        1.0 if dchunks[-1]['e'] == it['n'] else 0.0,
        1.0 if dchunks[0]['s'] == 0 else 0.0,
        sum(1 for ch in surf if KANJI.search(ch)) -
        sum(1 for ch in it['base'] if KANJI.search(ch)),
        (sum(1 for ch in surf if 'ぁ' <= ch <= 'ん') / max(len(surf), 1) -
         sum(1 for ch in it['base'] if 'ぁ' <= ch <= 'ん') /
         max(len(it['base']), 1)),
    ] + surface_kind(surf) + surface_kind(it['base'])
    return dict(surf=surf, label=label, feats=feats, sources={source},
                support=1, n_chunks=len(dchunks), dchunks=dcs,
                base_high=base_high,
                applied_high=is_high(surf, r['exp'], it['pool']['rank']),
                allkana=bool(KANJI.search(it['base']) and
                             not KANJI.search(surf)))


def diversify_pcands(data, pool_map):
    stats = collections.Counter()
    for name, items in data.items():
        for i, it in items.items():
            existing = {nfkc(c['surf']) for c in it['pcands']}
            existing.add(nfkc(it['base']))
            raw = []  # (surf, path, source)
            costs = [it['costs'][e] for e in it['edges']]
            for surf_nfkc, (rank, _h) in pool_map[name].get(i, {}).items():
                if rank >= 20:
                    continue
                # scores.tsvの表記はnfkc化前の原文が要るため順位表から引く
                surf = it['_pool_surfs'].get(rank)
                if surf is None:
                    continue
                path = classical_tiling(it['row']['reading'], surf,
                                        it['edges'], costs)
                if path is None:
                    stats['pool_tile_fail'] += 1
                    continue
                raw.append((path_surface(path), path, 'pool20'))
            for _sc, surf, edges in kbest_tilings(
                    0, it['n'], it['edges'], it['score_of'], 30):
                raw.append((surf, edges, 'latk'))
            for _sc, surf, edges in kbest_tilings(
                    0, it['n'], it['seg_edges'], it['score_of'], 30):
                raw.append((surf, edges, 'segk'))
            for coef in (-0.02, -0.08, -0.22, -0.45, -0.9):
                scores = (it['_score0'] + coef * it['_costk'] +
                          it['_margin_off']).tolist()
                path = best_path(it['n'], it['edges'], scores)
                if path:
                    raw.append((path_surface(path), path, f'teacher{coef}'))
            counts = collections.Counter()
            for _ in range(10):
                scores = [it['score_of'][e] - 1.0 * counts[e]
                          for e in it['edges']]
                path = best_path(it['n'], it['edges'], scores)
                if not path:
                    break
                raw.append((path_surface(path), path, 'diverse'))
                counts.update(path)
            for surf, path, source in raw:
                if nfkc(surf) in existing:
                    continue
                cand = make_pcand(it, surf, path, source)
                if cand is None:
                    continue
                existing.add(nfkc(surf))
                it['pcands'].append(cand)
                stats[f'added_{source}'] += 1
                stats[f'added_label{cand["label"]}'] += 1
    print(f'  候補多様化: {dict(sorted(stats.items()))}')
    return stats


def attach_pool_surfs(data):
    """順位->原文表記（scores.tsv）を各itemへ。"""
    for name, items in data.items():
        prefix = SETS[name]['pool'].replace('.pool.tsv', '')
        surfs = collections.defaultdict(dict)
        with open(prefix + '.scores.tsv', encoding='utf-8') as fh:
            next(fh)
            for line in fh:
                f = line.rstrip('\n').split('\t')
                if len(f) >= 3 and int(f[1]) < 20:
                    surfs[f[0]][int(f[1])] = f[2]
        for i, it in items.items():
            it['_pool_surfs'] = surfs.get(i, {})


# ---------- 評価 ----------
def evaluate(data, probs_by_attr, whole, seeds):
    chunk_outs_map, dp_outs = {}, {}
    for name in ('big', 'mp'):
        for seed in seeds:
            outs, _ = boundary_outs(data[name],
                                    probs_by_attr['cands'][seed], TH)
            chunk_outs_map[(seed, name)] = outs
            outs, _ = partial_dp_outs(
                data[name], probs_by_attr['pcands'][seed],
                probs_by_attr['atoms'][seed], TH, bonus=0.5,
                chunk_outs_map=chunk_outs_map[(seed, name)])
            dp_outs[(seed, name)] = outs
    res = {}
    for part, src in (('bigChunk', chunk_outs_map), ('mpChunk', chunk_outs_map),
                      ('bigDP', dp_outs), ('mpDP', dp_outs)):
        name = 'mp' if part.startswith('mp') else 'big'
        res[part] = [sentence_metrics(name, data[name], src[(seed, name)])
                     for seed in seeds]
    agg = []
    for seed in seeds:
        tot = collections.Counter()
        for name in ('big', 'mp'):
            outs = whole[name] if name == 'mp' else dp_outs[(seed, name)]
            m = sentence_metrics(name, data[name], outs)
            for k in ('exact', 'high', 'allkana', 'fix', 'brk', 'weighted'):
                tot[k] += m[k]
        agg.append(dict(tot))
    res['切替'] = agg
    return res


def atomdp_outs(items, chunk_probs, atom_probs):
    """経路ゲートを介さず、原子+チャンク置換の非重複部分集合をDPで選ぶ。
    価値=logit(p)-logit(0.75)（単独ではp>0.75と同値）。全部かなガード付き。"""
    outs = {}
    gate_logit = math.log(TH / (1 - TH))
    for i, it in items.items():
        moves = []  # (s,e,t_surf,value)
        for c in it['atoms']:
            p = atom_probs.get(id(c))
            if p is None:
                continue
            s, e, t = c['reps'][0]
            moves.append((s, e, t,
                          math.log(min(max(p, 1e-9), 1 - 1e-9) /
                                   (1 - min(max(p, 1e-9), 1 - 1e-9)))
                          - gate_logit))
        for ch in it['cands']:
            p = chunk_probs.get(id(ch))
            if p is None:
                continue
            pc = min(max(p, 1e-9), 1 - 1e-9)
            moves.append((ch['s'], ch['e'], ch['t_surf'],
                          math.log(pc / (1 - pc)) - gate_logit))
        # 同一区間・同一表記は最大価値のみ
        best_move = {}
        for m in moves:
            key = (m[0], m[1], nfkc(m[2]))
            if key not in best_move or m[3] > best_move[key][3]:
                best_move[key] = m
        moves = [m for m in best_move.values() if m[3] > 0]
        bounds = sorted({0, it['n']} |
                        {e[0] for e in it['classical']} |
                        {e[1] for e in it['classical']} |
                        {m[0] for m in moves} | {m[1] for m in moves})
        pos_index = {p: j for j, p in enumerate(bounds)}
        by_start = collections.defaultdict(list)
        for m in moves:
            by_start[m[0]].append(m)
        # dp[j] = (value, taken tuple) bounds[j]以降
        dp = [None] * (len(bounds) + 1)
        dp[len(bounds) - 1] = (0.0, ())
        for j in range(len(bounds) - 2, -1, -1):
            pos = bounds[j]
            best = dp[j + 1]  # 何も採らず次境界へ
            for m in by_start.get(pos, []):
                nxt = dp[pos_index[m[1]]]
                if nxt is None:
                    continue
                cand = (m[3] + nxt[0], (m,) + nxt[1])
                if best is None or cand[0] > best[0]:
                    best = cand
            dp[j] = best
        taken = list(dp[0][1]) if dp[0] else []
        applied = apply_replacements(
            it, [(m[0], m[1], m[2]) for m in taken]) if taken else None
        while applied is not None and is_allkana_result(it, applied) \
                and taken:
            taken.remove(min(taken, key=lambda m: m[3]))
            applied = apply_replacements(
                it, [(m[0], m[1], m[2]) for m in taken]) if taken else None
        outs[i] = applied if applied is not None else it['base']
    return outs


def evaluate_atomdp(data, probs_by_attr, whole, seeds):
    dp_outs = {}
    for name in ('big', 'mp'):
        for seed in seeds:
            dp_outs[(seed, name)] = atomdp_outs(
                data[name], probs_by_attr['cands'][seed],
                probs_by_attr['atoms'][seed])
    res = {}
    for part in ('bigDP', 'mpDP'):
        name = 'mp' if part.startswith('mp') else 'big'
        res[part] = [sentence_metrics(name, data[name], dp_outs[(seed, name)])
                     for seed in seeds]
    res['bigChunk'] = res['bigDP']
    res['mpChunk'] = res['mpDP']
    agg = []
    for seed in seeds:
        tot = collections.Counter()
        for name in ('big', 'mp'):
            outs = whole[name] if name == 'mp' else dp_outs[(seed, name)]
            m = sentence_metrics(name, data[name], outs)
            for k in ('exact', 'high', 'allkana', 'fix', 'brk', 'weighted'):
                tot[k] += m[k]
        agg.append(dict(tot))
    res['切替'] = agg
    return res


def mr(ms, key):
    vals = [m[key] for m in ms]
    return f'{np.mean(vals):.1f}({min(vals)}-{max(vals)})'


def print_variant(label, res):
    for part in ('bigDP', 'mpDP', '切替'):
        ms = res[part]
        extra = f' 対両側{mr(ms, "both")}/126' if part == 'mpDP' else ''
        print(f'[{label}] p>{TH} {part:<6} exact{mr(ms, "exact")} '
              f'高い{mr(ms, "high")} かな{mr(ms, "allkana")} '
              f'直{mr(ms, "fix")}/壊{mr(ms, "brk")} '
              f'重{mr(ms, "weighted")}{extra}', flush=True)


def print_paired(results, a, b):
    if a not in results or b not in results or a == b:
        return
    for part in ('切替', 'bigDP'):
        mean = {k: np.mean([ma[k] - mb[k] for ma, mb in
                            zip(results[a][part], results[b][part])])
                for k in ('exact', 'high', 'allkana', 'brk', 'weighted')}
        print(f'  対差分 {a} - {b} {part}: exact{mean["exact"]:+.1f} '
              f'高い{mean["high"]:+.1f} かな{mean["allkana"]:+.1f} '
              f'壊{mean["brk"]:+.1f} 重{mean["weighted"]:+.1f}')


def oracle_diag(data, label):
    for name in ('big', 'mp'):
        items = data[name]
        high_ids = [i for i, it in items.items()
                    if is_high(it['base'], it['row']['exp'],
                               it['pool']['rank'])]
        exact_pcand = sum(
            1 for i in high_ids
            if any(is_exact(c['surf'], items[i]['row']['exp'])
                   for c in items[i]['pcands']))
        fix_pcand = sum(
            1 for i in high_ids
            if any(c['label'] == 1 for c in items[i]['pcands']))
        _ex, atom_high, nh = combo_reachability(
            items, lambda it: [(c['reps'][0][0], c['reps'][0][1],
                                c['reps'][0][2]) for c in it['atoms']])
        _ex2, chunk_high, _ = combo_reachability(
            items, lambda it: [(ch['s'], ch['e'], ch['t_surf'])
                               for ch in it['cands']])
        print(f'  oracle[{label}] {name} 高い{nh}中 exact経路候補あり'
              f'{exact_pcand} 直し経路候補あり{fix_pcand} '
              f'原子組合せexact到達{atom_high} チャンク組合せexact到達'
              f'{chunk_high}')


def gate_diag(data, probs_by_attr, seed):
    """big高い文がどこで止まるか（base, 1seed）。"""
    items = data['big']
    chunk_outs_map, _ = boundary_outs(items, probs_by_attr['cands'][seed], TH)
    dp_outs, _ = partial_dp_outs(items, probs_by_attr['pcands'][seed],
                                 probs_by_attr['atoms'][seed], TH, bonus=0.5,
                                 chunk_outs_map=chunk_outs_map)
    stats = collections.Counter()
    for i, it in items.items():
        if not is_high(it['base'], it['row']['exp'], it['pool']['rank']):
            continue
        stats['high'] += 1
        rescued = is_lenient(dp_outs[i], it['row']['exp'])
        stats['rescued' if rescued else 'still_not_ok'] += 1
        if is_high(dp_outs[i], it['row']['exp'], it['pool']['rank']):
            stats['still_high'] += 1
        cands = [c for c in it['pcands'] if cand_ok(c, guard_allkana=True)]
        best = max(cands, key=lambda c: probs_by_attr['pcands'][seed].get(
            id(c), 0.0), default=None)
        best_p = probs_by_attr['pcands'][seed].get(id(best), 0.0) \
            if best else 0.0
        fix = [c for c in cands if c['label'] == 1]
        stats['fix_pcand_exists'] += bool(fix)
        if fix:
            stats['fix_pcand_maxp_gt75'] += max(
                probs_by_attr['pcands'][seed].get(id(c), 0.0)
                for c in fix) > TH
            stats['fix_pcand_is_best'] += best is not None and \
                best['label'] == 1
        if best_p <= TH:
            stats['gate_fail'] += 1
        elif best is not None and best['label'] == 1 and not rescued:
            stats['gate_pass_fix_but_dp_lost'] += 1
        elif best is not None and best['label'] != 1:
            stats['gate_pass_nonfix_best'] += 1
    print(f'  gate診断[big高い seed{seed}] {dict(sorted(stats.items()))}')


# ---------- 変種定義 ----------
# (featset, mode) mode: base/base_intr/util3/listwise/bag
VARIANTS = {
    'base': ('base', 'base'),
    'base_intr': ('base', 'base_intr'),
    'h57': ('h57', 'base'),
    'post': ('post', 'base'),
    'agree': ('agree', 'base'),
    'xfeat': ('xfeat', 'base'),
    'util3': ('base', 'util3'),
    'util3_sig': ('base', 'util3_sig'),
    'util3_dec': ('base', 'util3_dec'),
    'listwise_dec': ('base', 'listwise_dec'),
    'listwise': ('base', 'listwise'),
    'bag8': ('base', 'bag'),
    'util3_x': ('xfeat', 'util3'),
    'listwise_x': ('xfeat', 'listwise'),
    'bag8_x': ('xfeat', 'bag'),
    'canddiv': ('base', 'base'),
    'canddiv_x': ('xfeat', 'base'),
    'canddiv_util3': ('base', 'util3'),
    'canddiv_listwise': ('base', 'listwise'),
    'harmfeat': ('harm', 'base'),
    'harm_x': ('harm_x', 'base'),
    'util3_harm': ('harm', 'util3'),
    'listwise_harm': ('harm', 'listwise'),
    'listwise2': ('base', 'listwise2'),
    'listwise2_dec': ('base', 'listwise2_dec'),
    'listwise2_harm': ('harm', 'listwise2'),
    'listwise3': ('base', 'listwise3'),
    'atomdp': ('base', 'atomdp'),
    'canddiv_atomdp': ('base', 'atomdp'),
    'harmgate': ('base', 'harmgate'),
    'harmgate2': ('base', 'harmgate2'),
    'canddiv_harm': ('harm', 'base'),
}
CANDDIV = {k for k in VARIANTS if k.startswith('canddiv')}


def mode_for(mode, attr):
    if mode == 'base':
        return 'neu025' if attr == 'atoms' else 'plain'
    if mode == 'base_intr':
        return 'plain'
    if mode == 'bag':
        return 'bag_neu025' if attr == 'atoms' else 'bag_plain'
    if mode.startswith('util3'):
        return 'util3'
    if mode.startswith('listwise3'):
        return 'listwise3'
    if mode.startswith('listwise2'):
        return 'listwise2'
    if mode.startswith('listwise'):
        return 'listwise'
    return mode


def run_phase(data, whole, labels, seeds, pool_map, seg_map, phase,
              results, probs_cache):
    intr_names = {}
    for attr in ATTRS:
        for items in data.values():
            for it in items.values():
                intr_names[attr] = INTR_FN[attr](it)
    attr_data = {attr: AttrData(data, attr) for attr in ATTRS}
    for attr in ATTRS:
        ad = attr_data[attr]
        lab = collections.Counter(int(v) for v in ad.y)
        print(f'  [{phase}] {attr} 候補{len(ad.entries)} 直し{lab[1]}/'
              f'壊し{lab[0]}/中立{lab[-1]}')
    need_extra = any(VARIANTS[k][0] not in ('base', 'harm')
                     for k in labels)
    blocks = extra_blocks(data, attr_data, pool_map, seg_map) \
        if need_extra else None
    utils = {attr: utilities(attr_data[attr]) for attr in ATTRS}
    groups = {attr: group_keys(attr_data[attr], attr) for attr in ATTRS}
    need_harm = any(VARIANTS[k][0] in ('harm', 'harm_x') or
                    VARIANTS[k][1].startswith('harmgate')
                    for k in labels)
    harm_by_seed, harm_oof = {}, {}
    if need_harm:
        for seed in seeds:
            harm_by_seed[seed], harm_oof[seed] = harm_arrays(
                data, attr_data, pool_map, seg_map, seed)
        log(f'害予測素性 [{phase}] 完了')

    def probs_for(attr, featset, mode, seed):
        key = (phase, attr, featset, mode_for(mode, attr), seed)
        if key not in probs_cache:
            if featset in ('harm', 'harm_x'):
                base_feat = 'base' if featset == 'harm' else 'xfeat'
                X0 = feat_matrix(attr_data, blocks, attr, base_feat,
                                 intr_names)
                X = (X0, harm_by_seed[seed][attr])
            else:
                X = feat_matrix(attr_data, blocks, attr, featset,
                                intr_names)
            probs_cache[key] = cv_probs(
                attr_data, X, seed, mode_for(mode, attr), attr,
                util=utils[attr], groups=groups[attr])
            log(f'判別器学習 [{phase}] {attr} feat={featset} '
                f'mode={mode_for(mode, attr)} seed={seed} 完了')
        return probs_cache[key]

    for label in labels:
        featset, mode = VARIANTS[label]
        probs_by_attr = {}
        for attr in ATTRS:
            per_seed = {}
            for seed in seeds:
                if mode == 'atomdp':
                    per_seed[seed] = probs_for(attr, 'base', 'base', seed)
                    continue
                if mode in ('harmgate', 'harmgate2'):
                    raw0 = probs_for(attr, 'base', 'base', seed)
                    if attr == 'atoms':
                        per_seed[seed] = raw0
                        continue
                    id2item = {id(e[3]): (e[0], e[1])
                               for e in attr_data[attr].entries}
                    transformed = {}
                    for k, p in raw0.items():
                        p_err = harm_oof[seed][id2item[k]][0]
                        if mode == 'harmgate2':
                            # 期待効用>0: p/(1-p) > 2(1-p_err)/p_err
                            pe = min(max(p_err, 0.01), 0.99)
                            th_item = 1 / (1 + np.exp(
                                -math.log(2 * (1 - pe) / pe)))
                            th_item = min(max(th_item, 0.05), 0.97)
                        else:
                            th_item = TH - 0.3 * p_err
                        shift = math.log(TH / (1 - TH)) - \
                            math.log(th_item / (1 - th_item))
                        pc = min(max(p, 1e-9), 1 - 1e-9)
                        transformed[k] = float(1 / (1 + np.exp(
                            -(math.log(pc / (1 - pc)) + shift))))
                    per_seed[seed] = transformed
                    continue
                raw = probs_for(attr, featset, mode, seed)
                if mode == 'util3':
                    per_seed[seed] = {
                        k: float(np.clip(0.5 + 0.5 * u, 0.001, 0.999))
                        for k, u in raw.items()}
                elif mode == 'util3_sig':
                    per_seed[seed] = {
                        k: float(1 / (1 + np.exp(-2.0 * u)))
                        for k, u in raw.items()}
                elif mode == 'util3_dec':
                    # ゲート(cands/pcands)は期待効用U>0、原子DP値は2Uに分離
                    shift = 0.0 if attr == 'atoms' else math.log(3.0)
                    per_seed[seed] = {
                        k: float(1 / (1 + np.exp(-(shift + 2.0 * u))))
                        for k, u in raw.items()}
                elif mode in ('listwise_dec', 'listwise2_dec'):
                    # rawはsigmoid(s)。ゲートはs>0、原子DP値はsに分離
                    shift = 0.0 if attr == 'atoms' else math.log(3.0)
                    per_seed[seed] = {
                        k: float(1 / (1 + np.exp(
                            -(shift + math.log(p / (1 - p))))))
                        if 0.0 < p < 1.0 else p
                        for k, p in raw.items()}
                else:
                    per_seed[seed] = raw
            probs_by_attr[attr] = per_seed
        if mode == 'atomdp':
            results[label] = evaluate_atomdp(data, probs_by_attr, whole,
                                             seeds)
        else:
            results[label] = evaluate(data, probs_by_attr, whole, seeds)
        print_variant(label, results[label])
        log(f'評価 {label} 完了')
        if label == 'base':
            gate_diag(data, probs_by_attr, seeds[0])
    return attr_data


def run():
    args = [a for a in sys.argv[1:]]
    seeds = [0, 1, 2]
    labels = []
    idx = 0
    while idx < len(args):
        if args[idx] == '--seeds':
            seeds = [int(x) for x in args[idx + 1].split(',')]
            idx += 2
        else:
            labels.append(args[idx])
            idx += 1
    if not labels:
        labels = ['base', 'base_intr', 'h57', 'post', 'agree', 'xfeat',
                  'util3', 'listwise', 'bag8']
    unknown = set(labels) - set(VARIANTS)
    if unknown:
        raise SystemExit(f'未知の変種: {unknown}')
    print(f'変種={labels} seeds={seeds} p>{TH}固定')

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
          f'対両側{m_whole_mp["both"]}/126')
    pool_map, seg_map = load_h57()
    oracle_diag(data, '通常候補')

    results, probs_cache = {}, {}
    normal = [k for k in labels if k not in CANDDIV]
    canddiv = [k for k in labels if k in CANDDIV]
    if normal:
        run_phase(data, whole, normal, seeds, pool_map, seg_map,
                  'normal', results, probs_cache)
    if canddiv:
        # 候補集合が変わるためextra_wキャッシュ（attr/seed/foldキー）を破棄
        intr_neutral_shadow._extra_cache.clear()
        attach_pool_surfs(data)
        diversify_pcands(data, pool_map)
        build_bundles(data)
        log('候補多様化後の原子再構築完了')
        oracle_diag(data, '多様化後')
        run_phase(data, whole, canddiv, seeds, pool_map, seg_map,
                  'canddiv', results, probs_cache)

    print('\n== baseとのseed対応差分')
    for label in labels:
        print_paired(results, label, 'base')
    log('完了')


if __name__ == '__main__':
    run()
