#!/usr/bin/env python3
"""出典合意に頼らない採用信号の探索（影評価、2026-12-28）。

既定挙動は変えない。報告用80対は使わない。個人ログは使わない。
再推論なし（Exner latfbキャッシュ再利用）。ベースは
partial_credit_shadow の統合条件（base config）:
マージンoffset(c=0.2,OOF) + seg3+bnd3crosslat+近傍bothチャンク
+ 経路ゲート判別器 + 原子判別器の経路部分採用DP(ボーナス0.5・
全部かなガード) + 文脈切替(big=DP / mp=先生文全体coef-0.30)。
判別器は wlogreg、5-fold CV x 3seed、big+mp合算学習、
閾値 p>0.75 / p>0.5 事前固定。ラベル・学習重み（壊し2倍、
チャンクは重なり1/sqrt、経路/原子は同一文同ラベル1/sqrt）も同一。

背景: 高い未救済の98%がゲート未達で、出典合意（先生・force・
latk・segk・S9一致）が事実上の採用条件になっている。高いexact
正解の51%はkbestのみ・S9一致5%、競合は中立74%、スコア差は
2-3チャンクに分散し最弱チャンクが弱い。出典合意なしで採用を
決められる内在信号があるかを測る。

出典系素性の特定（featsのindex。定義は各build関数）:
- チャンク cands（40次元。seg/bnd/nbhdで同じ位置の意味が違う）:
  20 s9_t_only, 21 s9_c_only, 22 rank(seg/bndの区間内順位)/
  pathrank(nbhdの経路順位), 23 n_alt/n_paths,
  24 n_sources(seg)/1.0(bnd)/support(nbhd),
  25 segフラグ/1.0(bnd)/force, 26 latフラグ/0/forbid,
  27 coef出典数/0/-min_dev(nbhd)
- 経路 pcands（42次元）: 12 support, 13 n_sources, 14 -min_dev,
  15 teacher, 16 teacher-0.157, 17 teacher-0.3, 18 nbhd,
  19 latk, 20 segk, 21 chunkdp, 29 s9_match
- 原子 atoms（45次元）: 11 support, 12 log_support, 13 n_sources,
  14 teacher, 15 nbhd, 16 latk/segk, 17 chunkdp, 28 s9_match,
  32 parent_min_chunks, 33 parent_max_support, 34 completeness
  （34は内在素性として同定義で戻す）
画面一致素性（チャンク11,12 / 経路28 / 原子27,29,30 と has_ctx）は
出典ではなく文脈証拠として主条件では残し、noctx条件で外して測る。

比較案（3判別器へ同時適用が主。nosrc/nosrc_intrは1判別器ずつの
帰属分離も出す。同一fold・同一seed）:
- base: 現行の再現。
- nosrc: 出典系素性を全て外す。
- base_intr: 出典あり + 内在素性追加（内在が上乗せになるか）。
- nosrc_intr: 出典なし + 内在素性（主案）。
- nosrc_intr_noctx: さらに画面一致・has_ctxも外す。
- nosrc_intr_quad: nosrc_intr + コア素性の二乗・ペア交互作用
  （符号付きlog1p変換後）。線形wlogregのまま。
- nosrc_intr_mlp: nosrc_intr素性で小さいMLP（隠れ12、tanh、
  minibatch Adam、sklearnなし）。重み付けはwlogregと同一。
  感度として強正則化版 nosrc_intr_mlp2（隠れ8・l2 10倍・lr低め）と、
  非線形自体の切り分けに base_intr_mlp（出典ありMLP）も測る。
- nosrc_intrA / nosrc_intrB: 内在素性を正規化・分布系(A)と
  競合系(B: rival/margin/rank_pct/is_top/overlap)に分けた帰属分離。
診断として、候補レベルのAUC（直しvs壊し、seed0）と、nosrc系の
閾値掃引（p>0.1/0.2/0.3、事前固定比較ではなく信号と較正の分離用）
も出す。

内在素性（候補と同一文内の競合だけから計算。ラベル・出典不使用）:
正規化スコア差（/読み長・/区間・/古典辺数）、コスト差の正規化、
チャンク差分の分散・範囲・正負割合・最弱/絶対合計比・2番目の
弱さ・正負合計、同一区間/同一文の競合候補とのスコア差マージン
（古典=差0も競合に含める）・順位百分位・首位フラグ・競合数、
重なる候補数・重なり表記種類数、経路候補同士の差分チャンク
共有率、読み長割合、n_chunksとの交互作用、長さ比、seg_rankのlog等。
"""
import collections
import math
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from boundary_free_shadow import boundary_outs, load_data
from bundle_partial_probe import (build_bundles, build_pcands_with_chunks,
                                  partial_dp_outs)
from chunk_diff_shadow import fold_of, sentence_metrics
from constrained_viterbi_shadow import (build_base,
                                       build_neighborhood_candidates,
                                       train_weighted_logreg)
from lattice_teacher_shadow import is_high
from path_unit_shadow import cand_ok
from s9_discriminator import predict
from teacher_bundle_shadow import apply_custom_offset, whole_outs_coef
from teacher_score_probe import build_phi, phi_offset, prepare_items, train_oof
from ev2 import nfkc

T0 = time.time()


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


# ---------- 素性名と出典系index ----------
FEAT_NAMES = {
    'cands': [
        'sd', 'mm_min', 'mm_mean', 'cost_diff', 't_len', 'c_len',
        'len_diff', 'read_len', 't_edges', 'c_edges', 'boundary_change',
        't_in_screen', 'c_in_screen', 'has_ctx', 'pos_frac', 'n32',
        'at_end', 'digit', 't_nokanji', 'c_nokanji', 's9_t_only',
        's9_c_only', 'rank_or_pathrank', 'n_alt_or_npaths',
        'nsrc_or_support', 'seg_or_force', 'lat_or_forbid',
        'ncoef_or_negdev', 'seg_rank', 'protected', 'crosses',
        'n_classical_edges', 't_kanji', 't_kata', 't_hira', 't_digit',
        'c_kanji', 'c_kata', 'c_hira', 'c_digit'],
    'pcands': [
        'sd', 'sd_per_chunk', 'diff_min', 'diff_max', 'cost_diff',
        'n_chunks', 'span', 'span_frac', 'surf_len', 'len_diff',
        'edge_diff', 'bounds_symdiff', 'support', 'n_sources',
        'neg_min_dev', 'src_teacher', 'src_teacher157', 'src_teacher30',
        'src_nbhd', 'src_latk', 'src_segk', 'src_chunkdp', 'has_ctx',
        'n32', 'digit', 'surf_nokanji', 'base_nokanji', 'protected',
        'surf_in_screen', 's9_match', 'at_end', 'at_start', 'kanji_diff',
        'hira_ratio_diff', 'surf_kanji', 'surf_kata', 'surf_hira',
        'surf_digit', 'base_kanji', 'base_kata', 'base_hira',
        'base_digit'],
    'atoms': [
        'sd', 'sd_mean', 'diff_min', 'diff_max', 'size', 'span',
        'span_frac', 'gap_sum', 'gap_max', 'gap0_n', 'len_diff',
        'support', 'log_support', 'n_sources', 'src_teacher', 'src_nbhd',
        'src_latksegk', 'src_chunkdp', 'has_ctx', 'n32', 'pos_frac',
        'at_end', 'at_start', 'digit', 'applied_nokanji', 'base_nokanji',
        'protected', 'applied_in_screen', 's9_match', 't_in_screen_n',
        'c_in_screen_n', 'boundary_change', 'parent_min_chunks',
        'parent_max_support', 'completeness', 'kanji_diff',
        'hira_ratio_diff', 'applied_kanji', 'applied_kata',
        'applied_hira', 'applied_digit', 'base_kanji', 'base_kata',
        'base_hira', 'base_digit'],
}
SRC_IDX = {
    'cands': {20, 21, 22, 23, 24, 25, 26, 27},
    'pcands': {12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 29},
    'atoms': {11, 12, 13, 14, 15, 16, 17, 28, 32, 33, 34},
}
CTX_IDX = {  # 画面一致 + has_ctx
    'cands': {11, 12, 13},
    'pcands': {22, 28},
    'atoms': {18, 27, 29, 30},
}
ATTRS = ('cands', 'pcands', 'atoms')
CONFIGS = ('base', 'nosrc', 'base_intr', 'nosrc_intr',
           'nosrc_intrA', 'nosrc_intrB',
           'nosrc_intr_noctx', 'nosrc_intr_quad', 'nosrc_intr_mlp',
           'nosrc_intr_mlp2', 'base_intr_mlp')
COMPETITION_KEYS = ('rival', 'margin', 'rank_pct', 'is_top', 'overlap')
# 二次交互作用のコア素性（nosrc_intr空間での名前）
QUAD_CORE = {
    'cands': ['sd', 'mm_min', 'cost_diff', 'read_len', 'boundary_change',
              't_in_screen', 'seg_rank', 'i_sd_per_read',
              'i_sd_margin_rival', 'i_sd_rank_pct', 'i_overlap_n',
              'i_read_frac'],
    'pcands': ['sd', 'diff_min', 'cost_diff', 'n_chunks', 'span_frac',
               'surf_in_screen', 'i_sd_per_span', 'i_diff_std',
               'i_frac_pos', 'i_weakest_share', 'i_sd_margin_rival',
               'i_sd_rank_pct'],
    'atoms': ['sd', 'span', 'boundary_change', 'applied_in_screen',
              'i_sd_per_span', 'i_sd_margin_rival', 'i_sd_rank_pct',
              'i_overlap_n', 'i_read_frac', 'i_completeness',
              'i_is_full_path', 'i_len_ratio'],
}


# ---------- 内在素性 ----------
def _margin_rank(sd, rival_sds):
    """古典(差0)も競合に含めた、首位との差・順位百分位・首位フラグ。"""
    best_other = max([0.0] + rival_sds)
    less = sum(1 for x in rival_sds if x < sd)
    pct = less / len(rival_sds) if rival_sds else 1.0
    top = 1.0 if all(sd >= x for x in rival_sds) else 0.0
    return sd - best_other, pct, top


def intr_cands(it):
    cands = it['cands']
    by_interval = collections.defaultdict(list)
    for ch in cands:
        by_interval[(ch['ci'], ch['cj'])].append(ch)
    names = None
    for ch in cands:
        f = ch['feats']
        sd, read = f[0], max(ch['e'] - ch['s'], 1)
        nedges = max(ch['cj'] - ch['ci'], 1)
        rivals = [o for o in by_interval[(ch['ci'], ch['cj'])]
                  if o is not ch]
        margin, pct, top = _margin_rank(sd, [o['feats'][0] for o in rivals])
        overlap = [o for o in cands if o is not ch
                   and ch['ci'] < o['cj'] and o['ci'] < ch['cj']]
        vals = {
            'i_sd_per_read': sd / read,
            'i_sd_per_edge': sd / nedges,
            'i_cost_per_read': f[3] / read,
            'i_cost_per_tchar': f[3] / max(len(ch['t_surf']), 1),
            'i_mm_spread': f[1] - f[2],
            'i_sd_minus_absmm': sd - abs(f[1]),
            'i_rival_n': float(len(rivals)),
            'i_sd_margin_rival': margin,
            'i_sd_rank_pct': pct,
            'i_is_top_sd': top,
            'i_rival_sd_std': float(np.std([o['feats'][0]
                                           for o in rivals]))
            if rivals else 0.0,
            'i_overlap_n': float(len(overlap)),
            'i_overlap_surf_kinds': float(len(
                {nfkc(o['t_surf']) for o in overlap})),
            'i_read_frac': read / max(it['n'], 1),
            'i_edge_frac': nedges / max(len(it['classical']), 1),
            'i_sd_x_edges': sd * nedges,
            'i_sd_x_boundary': sd * f[10],
            'i_len_ratio': len(ch['t_surf']) / max(len(ch['c_surf']), 1),
            'i_seg_rank_log': math.log1p(min(max(f[28], 0.0), 200.0)),
            'i_sd_cost_sign': float((sd > 0) - (sd < 0)) *
            float((f[3] > 0) - (f[3] < 0)),
        }
        if names is None:
            names = list(vals)
        ch['_intr'] = [vals[k] for k in names]
    return names


def intr_pcands(it):
    pcands = it['pcands']
    keys = [ {(dc['s'], dc['e'], nfkc(dc['t_surf']))
              for dc in c['dchunks']} for c in pcands]
    names = None
    for idx, c in enumerate(pcands):
        f = c['feats']
        sd, span, nch = f[0], max(f[6], 1.0), max(int(f[5]), 1)
        diffs = [dc['score_diff'] for dc in c['dchunks']] or [0.0]
        sdiffs = sorted(diffs)
        abs_sum = sum(abs(d) for d in diffs)
        rivals = [o['feats'][0] for j, o in enumerate(pcands) if j != idx]
        margin, pct, top = _margin_rank(sd, rivals)
        ov_frac = []
        for j, o in enumerate(pcands):
            if j == idx:
                continue
            inter = len(keys[idx] & keys[j])
            if inter:
                ov_frac.append(inter / nch)
        vals = {
            'i_sd_per_span': sd / span,
            'i_sd_per_reading': sd / max(it['n'], 1),
            'i_cost_per_span': f[4] / span,
            'i_cost_per_chunk': f[4] / nch,
            'i_diff_std': float(np.std(diffs)),
            'i_diff_range': max(diffs) - min(diffs),
            'i_frac_pos': sum(1 for d in diffs if d > 0) / len(diffs),
            'i_frac_neg': sum(1 for d in diffs if d < 0) / len(diffs),
            'i_weakest_share': min(diffs) / abs_sum if abs_sum else 0.0,
            'i_sum_pos': sum(d for d in diffs if d > 0),
            'i_sum_neg': sum(d for d in diffs if d < 0),
            'i_second_weakest': sdiffs[1] if len(sdiffs) > 1 else sdiffs[0],
            'i_mean_abs_diff': abs_sum / len(diffs),
            'i_diff_cv': float(np.std(diffs)) /
            max(abs_sum / len(diffs), 1e-9),
            'i_min_x_nchunks': min(diffs) * nch,
            'i_rival_n': float(len(rivals)),
            'i_sd_margin_rival': margin,
            'i_sd_rank_pct': pct,
            'i_is_top_sd': top,
            'i_overlap_cand_n': float(len(ov_frac)),
            'i_max_overlap_frac': max(ov_frac) if ov_frac else 0.0,
            'i_mean_overlap_frac': float(np.mean(ov_frac)) if ov_frac else 0.0,
            'i_chunk_density': nch / span,
            'i_bounds_per_chunk': f[11] / nch,
            'i_surf_len_per_reading': len(c['surf']) / max(it['n'], 1),
        }
        if names is None:
            names = list(vals)
        c['_intr'] = [vals[k] for k in names]
    return names


def intr_atoms(it):
    atoms = it['atoms']
    by_interval = collections.defaultdict(list)
    for c in atoms:
        s, e, _ = c['reps'][0]
        by_interval[(s, e)].append(c)
    # 古典表記・コストの区間参照
    names = None
    for c in atoms:
        f = c['feats']
        s, e, t_surf = c['reps'][0]
        sd, span = f[0], max(e - s, 1)
        rivals = [o for o in by_interval[(s, e)] if o is not c]
        margin, pct, top = _margin_rank(sd, [o['feats'][0] for o in rivals])
        overlap = [o for o in atoms if o is not c
                   and s < o['reps'][0][1] and o['reps'][0][0] < e]
        c_edges = [ed for ed in it['classical'] if s <= ed[0] and ed[1] <= e]
        c_surf = ''.join(ed[2] for ed in c_edges)
        c_cost = sum(it['costs'].get(ed, 8000 * (ed[1] - ed[0]))
                     for ed in c_edges) / 1000.0
        completeness = f[34]
        vals = {
            'i_sd_per_span': sd / span,
            'i_sd_per_reading': sd / max(it['n'], 1),
            'i_rival_n': float(len(rivals)),
            'i_sd_margin_rival': margin,
            'i_sd_rank_pct': pct,
            'i_is_top_sd': top,
            'i_rival_sd_std': float(np.std([o['feats'][0]
                                           for o in rivals]))
            if rivals else 0.0,
            'i_overlap_n': float(len(overlap)),
            'i_overlap_surf_kinds': float(len(
                {nfkc(o['reps'][0][2]) for o in overlap})),
            'i_read_frac': span / max(it['n'], 1),
            'i_completeness': completeness,
            'i_is_full_path': 1.0 if completeness >= 0.999 else 0.0,
            'i_classical_cost_per_read': c_cost / span,
            'i_len_ratio': len(t_surf) / max(len(c_surf), 1),
            'i_t_len_per_span': len(t_surf) / span,
            'i_sd_x_span': sd * span,
            'i_dist_to_end_frac': min(s, it['n'] - e) / max(it['n'], 1),
            'i_log_n_atoms': math.log1p(len(atoms)),
        }
        if names is None:
            names = list(vals)
        c['_intr'] = [vals[k] for k in names]
    return names


INTR_FN = {'cands': intr_cands, 'pcands': intr_pcands, 'atoms': intr_atoms}


# ---------- 学習（wlogreg / 二次 / MLP） ----------
def train_mlp(X, y, extra_w, hidden=12, batch=2048, target_steps=400,
              lr=0.005, l2=3e-4, seed=0):
    X = np.asarray(X, dtype=np.float64)
    mu, sd = X.mean(0), X.std(0) + 1e-9
    Xs = (X - mu) / sd
    rng = np.random.default_rng(seed)
    d = X.shape[1]
    W1 = rng.normal(0, math.sqrt(1.0 / d), (d, hidden))
    b1 = np.zeros(hidden)
    W2 = rng.normal(0, math.sqrt(1.0 / hidden), hidden)
    b2 = 0.0
    sw = np.where(y == 1, 1.0, 2.0) * extra_w
    sw = sw / sw.mean()
    params = [W1, b1, W2, np.array([b2])]
    m_adam = [np.zeros_like(p) for p in params]
    v_adam = [np.zeros_like(p) for p in params]
    n = len(y)
    epochs = max(1, min(60, math.ceil(target_steps /
                                      max(1, math.ceil(n / batch)))))
    step = 0
    for _ in range(epochs):
        order = rng.permutation(n)
        for st in range(0, n, batch):
            idx = order[st:st + batch]
            xb, yb, wb = Xs[idx], y[idx], sw[idx]
            h = np.tanh(xb @ params[0] + params[1])
            logit = h @ params[2] + params[3][0]
            p = 1 / (1 + np.exp(-logit))
            g = (p - yb) * wb / wb.sum()
            gW2 = h.T @ g + l2 * params[2]
            gb2 = np.array([g.sum()])
            gh = np.outer(g, params[2]) * (1 - h ** 2)
            gW1 = xb.T @ gh + l2 * params[0]
            gb1 = gh.sum(0)
            step += 1
            for k, grad in enumerate((gW1, gb1, gW2, gb2)):
                m_adam[k] = 0.9 * m_adam[k] + 0.1 * grad
                v_adam[k] = 0.999 * v_adam[k] + 0.001 * grad ** 2
                mh = m_adam[k] / (1 - 0.9 ** step)
                vh = v_adam[k] / (1 - 0.999 ** step)
                params[k] = params[k] - lr * mh / (np.sqrt(vh) + 1e-8)
    return ('mlp', params, mu, sd)


def predict_any(model, X):
    if isinstance(model, tuple) and isinstance(model[0], str):
        _, params, mu, sd = model
        Xs = (np.asarray(X, dtype=float) - mu) / sd
        h = np.tanh(Xs @ params[0] + params[1])
        return 1 / (1 + np.exp(-(h @ params[2] + params[3][0])))
    return predict(model, np.asarray(X, dtype=float))


class AttrData:
    """判別器1つ分の候補行列とfold・学習重み（config間で共有）。"""

    def __init__(self, data, attr):
        self.attr = attr
        self.entries = []  # (name, item_id, group, cand, base_high)
        for name, items in data.items():
            for i, it in items.items():
                group = it['row'].get('pair', i)
                base_high = is_high(it['base'], it['row']['exp'],
                                    it['pool']['rank'])
                for c in it[attr]:
                    if attr == 'pcands' and not cand_ok(
                            c, guard_allkana=True):
                        continue
                    self.entries.append((name, i, group, c, base_high))
        self.y = np.array([e[3]['label'] for e in self.entries],
                          dtype=float)
        self.base_X = np.array([e[3]['feats'] for e in self.entries],
                               dtype=float)
        self.intr_X = np.array([e[3]['_intr'] for e in self.entries],
                               dtype=float)
        assert self.base_X.shape[1] == len(FEAT_NAMES[attr]), \
            (attr, self.base_X.shape)
        self._weights_cache = {}
        self._fold_cache = {}

    def folds(self, seed):
        if seed not in self._fold_cache:
            self._fold_cache[seed] = np.array(
                [fold_of(e[0], e[2], seed) for e in self.entries])
        return self._fold_cache[seed]

    def train_weights(self, seed, fold, train_idx):
        """partial_credit base と同一の重なり/同ラベル重み。"""
        key = (seed, fold)
        if key in self._weights_cache:
            return self._weights_cache[key]
        if self.attr == 'cands':
            by_item = collections.defaultdict(list)
            for pos, idx in enumerate(train_idx):
                e = self.entries[idx]
                by_item[(e[0], e[1])].append(pos)
            extra = np.ones(len(train_idx))
            for poss in by_item.values():
                for a in poss:
                    ca = self.entries[train_idx[a]][3]
                    overlap = 0
                    for b in poss:
                        cb = self.entries[train_idx[b]][3]
                        if cb['label'] == ca['label'] and \
                                ca['ci'] < cb['cj'] and cb['ci'] < ca['cj']:
                            overlap += 1
                    extra[a] = 1.0 / math.sqrt(max(overlap, 1))
        else:
            counts = collections.Counter(
                (self.entries[idx][0], self.entries[idx][1],
                 self.entries[idx][3]['label']) for idx in train_idx)
            extra = np.array([
                1.0 / math.sqrt(counts[(self.entries[idx][0],
                                        self.entries[idx][1],
                                        self.entries[idx][3]['label'])])
                for idx in train_idx])
        self._weights_cache[key] = extra
        return extra

    def matrix(self, config, intr_names):
        """(X, 列名) を返す。quadは拡張済み行列。"""
        attr = self.attr
        keep = [j for j in range(self.base_X.shape[1])
                if j not in SRC_IDX[attr]]
        keep_noctx = [j for j in keep if j not in CTX_IDX[attr]]
        base_names = FEAT_NAMES[attr]
        if config == 'base':
            return self.base_X, base_names
        if config == 'nosrc':
            return self.base_X[:, keep], [base_names[j] for j in keep]
        if config in ('base_intr', 'base_intr_mlp'):
            return (np.hstack([self.base_X, self.intr_X]),
                    base_names + intr_names)
        if config in ('nosrc_intrA', 'nosrc_intrB'):
            comp = [any(k in nm for k in COMPETITION_KEYS)
                    for nm in intr_names]
            sel = [j for j, c in enumerate(comp)
                   if c == (config == 'nosrc_intrB')]
            return (np.hstack([self.base_X[:, keep], self.intr_X[:, sel]]),
                    [base_names[j] for j in keep] +
                    [intr_names[j] for j in sel])
        if config in ('nosrc_intr', 'nosrc_intr_mlp', 'nosrc_intr_mlp2',
                      'nosrc_intr_quad'):
            X = np.hstack([self.base_X[:, keep], self.intr_X])
            names = [base_names[j] for j in keep] + intr_names
            if config != 'nosrc_intr_quad':
                return X, names
            core = [names.index(k) for k in QUAD_CORE[attr]]
            C = np.sign(X[:, core]) * np.log1p(np.abs(X[:, core]))
            quad = [C[:, a] * C[:, b]
                    for a in range(len(core)) for b in range(a, len(core))]
            Q = np.column_stack(quad).astype(np.float32)
            qnames = [f'q:{QUAD_CORE[attr][a]}x{QUAD_CORE[attr][b]}'
                      for a in range(len(core))
                      for b in range(a, len(core))]
            return np.hstack([X.astype(np.float32), Q]), names + qnames
        if config == 'nosrc_intr_noctx':
            return (np.hstack([self.base_X[:, keep_noctx], self.intr_X]),
                    [base_names[j] for j in keep_noctx] + intr_names)
        raise ValueError(config)

    def cv_probs(self, config, seed, intr_names):
        X, _ = self.matrix(config, intr_names)
        fold_arr = self.folds(seed)
        probs = {}
        for fold in range(5):
            train_idx = np.where((fold_arr != fold) & (self.y >= 0))[0]
            test_idx = np.where(fold_arr == fold)[0]
            extra = self.train_weights(seed, fold, train_idx)
            if config in ('nosrc_intr_mlp', 'base_intr_mlp'):
                model = train_mlp(X[train_idx], self.y[train_idx], extra,
                                  seed=seed * 10 + fold)
            elif config == 'nosrc_intr_mlp2':
                model = train_mlp(X[train_idx], self.y[train_idx], extra,
                                  hidden=8, lr=0.003, l2=3e-3,
                                  seed=seed * 10 + fold)
            else:
                model = train_weighted_logreg(
                    X[train_idx].astype(float), self.y[train_idx], extra)
            for idx, p in zip(test_idx, predict_any(model, X[test_idx])):
                probs[id(self.entries[idx][3])] = float(p)
        return probs


# ---------- 評価 ----------
def rng_str(ms, key):
    vals = [m[key] for m in ms]
    return f'{min(vals)}-{max(vals)}' if min(vals) != max(vals) \
        else str(vals[0])


def evaluate(data, label, probs_by_attr, whole, chunk_only=False,
             ths=(0.75, 0.5)):
    """probs_by_attr: attr -> {seed: probs}。DP+切替（+任意でチャンクのみ）。"""
    chunk_results = {}
    for th in ths:
        for name in ('big', 'mp'):
            for seed in range(3):
                outs, _ = boundary_outs(data[name],
                                        probs_by_attr['cands'][seed], th)
                chunk_results[(seed, th, name)] = outs
    for th in ths:
        parts = []
        if chunk_only:
            for name in ('big', 'mp'):
                ms = [sentence_metrics(name, data[name],
                                       chunk_results[(seed, th, name)])
                      for seed in range(3)]
                parts.append(
                    f'{name}チャンク exact{rng_str(ms, "exact")} '
                    f'高い{rng_str(ms, "high")} かな{rng_str(ms, "allkana")} '
                    f'直{rng_str(ms, "fix")}/壊{rng_str(ms, "brk")} '
                    f'重{rng_str(ms, "weighted")}')
        dp = {}
        for name in ('big', 'mp'):
            ms = []
            for seed in range(3):
                outs, _ = partial_dp_outs(
                    data[name], probs_by_attr['pcands'][seed],
                    probs_by_attr['atoms'][seed], th, bonus=0.5,
                    chunk_outs_map=chunk_results[(seed, th, name)])
                dp[(seed, name)] = outs
                ms.append(sentence_metrics(name, data[name], outs))
            extra = f' 対両側{rng_str(ms, "both")}/126' if name == 'mp' else ''
            parts.append(
                f'{name}DP exact{rng_str(ms, "exact")} '
                f'高い{rng_str(ms, "high")} かな{rng_str(ms, "allkana")} '
                f'直{rng_str(ms, "fix")}/壊{rng_str(ms, "brk")} '
                f'重{rng_str(ms, "weighted")}{extra}')
        # 文脈切替: big=DP / mp=先生文全体coef-0.30
        agg = []
        for seed in range(3):
            tot = collections.Counter()
            for name in ('big', 'mp'):
                outs = whole[name] if name == 'mp' else dp[(seed, name)]
                m = sentence_metrics(name, data[name], outs)
                for k in ('exact', 'high', 'allkana', 'fix', 'brk',
                          'weighted'):
                    tot[k] += m[k]
            agg.append(tot)
        parts.append(
            f'切替 exact{rng_str(agg, "exact")} 高い{rng_str(agg, "high")} '
            f'かな{rng_str(agg, "allkana")} 直{rng_str(agg, "fix")}/'
            f'壊{rng_str(agg, "brk")} 重{rng_str(agg, "weighted")}')
        print(f'[{label}] p>{th} | ' + ' | '.join(parts), flush=True)


def auc_diag(attr_data, probs_by_config):
    """seed0 OOF の直しvs壊し AUC（順位信号と較正の分離）。"""
    parts = []
    for config, probs in probs_by_config.items():
        pos = np.array([probs[id(e[3])] for e in attr_data.entries
                        if e[3]['label'] == 1 and id(e[3]) in probs])
        neg = np.array([probs[id(e[3])] for e in attr_data.entries
                        if e[3]['label'] == 0 and id(e[3]) in probs])
        order = np.argsort(np.concatenate([pos, neg]), kind='mergesort')
        ranks = np.empty(len(order), dtype=float)
        ranks[order] = np.arange(1, len(order) + 1)
        # 同点は平均順位
        vals = np.concatenate([pos, neg])[order]
        i = 0
        sorted_ranks = ranks[order]
        while i < len(vals):
            j = i
            while j + 1 < len(vals) and vals[j + 1] == vals[i]:
                j += 1
            if j > i:
                sorted_ranks[i:j + 1] = sorted_ranks[i:j + 1].mean()
            i = j + 1
        ranks[order] = sorted_ranks
        auc = (ranks[:len(pos)].sum() - len(pos) * (len(pos) + 1) / 2) / \
            (len(pos) * len(neg))
        parts.append(f'{config}:{auc:.3f}')
    print(f'  AUC[{attr_data.attr}] 直しvs壊し seed0 | ' + ' '.join(parts))


def prob_diag(attr_data, probs_by_config):
    """seed0 OOF: ラベル別・高い直し候補の p 平均と p>0.75 率。"""
    print(f'== 候補p診断 [{attr_data.attr}] seed0')
    groups = {'直し': [], '壊し': [], '中立': [], '高い直し': []}
    for idx, e in enumerate(attr_data.entries):
        lab = e[3]['label']
        groups['直し' if lab == 1 else '壊し' if lab == 0 else '中立'] \
            .append(idx)
        if lab == 1 and e[4]:
            groups['高い直し'].append(idx)
    for gname, idxs in groups.items():
        if not idxs:
            continue
        parts = []
        for config, probs in probs_by_config.items():
            ps = [probs[id(attr_data.entries[i][3])] for i in idxs
                  if id(attr_data.entries[i][3]) in probs]
            if ps:
                parts.append(f'{config}: 平均{np.mean(ps):.3f} '
                             f'p>.75 {np.mean([p > 0.75 for p in ps]):.3f}')
        print(f'  {gname} n={len(idxs)} | ' + ' | '.join(parts))


def run():
    configs = [c for c in sys.argv[1:] if c in CONFIGS] or list(CONFIGS)
    data = load_data()
    prepare_items(data)
    f_base, _ = build_phi(data, 'base')
    w_margin = train_oof(data, 'base', f_dim=f_base, margin_c=0.2)
    for items in data.values():
        for it in items.values():
            it['_margin_off'] = phi_offset(it, 'base', w_margin[it['_fold']])
    apply_custom_offset(data, lambda it: it['_margin_off'])
    build_base(data)
    build_neighborhood_candidates(data, 'both')
    build_pcands_with_chunks(data)
    build_bundles(data)  # atoms生成のため（束判別器は統合条件に無い）
    log('候補構築完了')
    intr_names = {}
    for attr in ATTRS:
        for items in data.values():
            for it in items.values():
                intr_names[attr] = INTR_FN[attr](it)
    log('内在素性完了')
    for attr in ATTRS:
        src = [f'{j}:{FEAT_NAMES[attr][j]}' for j in sorted(SRC_IDX[attr])]
        ctx = [f'{j}:{FEAT_NAMES[attr][j]}' for j in sorted(CTX_IDX[attr])]
        print(f'  {attr} 出典系素性 {src} / 画面系 {ctx} / '
              f'内在{len(intr_names[attr])}個 {intr_names[attr]}')
    whole = whole_outs_coef(data, -0.30)
    attr_data = {attr: AttrData(data, attr) for attr in ATTRS}
    for attr in ATTRS:
        ad = attr_data[attr]
        lab = collections.Counter(int(v) for v in ad.y)
        print(f'  {attr} 候補{len(ad.entries)} 直し{lab[1]}/壊し{lab[0]}/'
              f'中立{lab[-1]} 基本素性{ad.base_X.shape[1]}次元')

    probs = {}  # (config, attr) -> {seed: probs}
    for config in configs:
        for attr in ATTRS:
            probs[(config, attr)] = {
                seed: attr_data[attr].cv_probs(config, seed,
                                               intr_names[attr])
                for seed in range(3)}
            log(f'判別器学習 {config} {attr} 完了')

    for attr in ATTRS:
        prob_diag(attr_data[attr],
                  {cfg: probs[(cfg, attr)][0] for cfg in configs})
        auc_diag(attr_data[attr],
                 {cfg: probs[(cfg, attr)][0] for cfg in configs})

    for config in configs:
        evaluate(data, config,
                 {attr: probs[(config, attr)] for attr in ATTRS},
                 whole, chunk_only=True)
    # 帰属分離: nosrc / nosrc_intr を1判別器だけ差し替え
    if 'base' in configs:
        for config in ('nosrc', 'nosrc_intr'):
            if config not in configs:
                continue
            for attr in ATTRS:
                mixed = {a: probs[(config if a == attr else 'base', a)]
                         for a in ATTRS}
                evaluate(data, f'{config}-{attr}のみ', mixed, whole)
    # 診断: nosrc系の閾値掃引（事前固定比較ではない。較正の分離用）
    for config in ('nosrc', 'nosrc_intr', 'nosrc_intr_mlp'):
        if config in configs:
            evaluate(data, f'{config}(診断閾値)',
                     {attr: probs[(config, attr)] for attr in ATTRS},
                     whole, ths=(0.3, 0.2, 0.1))
    log('完了')


if __name__ == '__main__':
    run()
