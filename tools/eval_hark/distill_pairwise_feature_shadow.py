#!/usr/bin/env python3
"""先生蒸留の次の一手: (a)先生値素性の設計/欠測ずれ (b)ペアワイズ蒸留（影評価）。

既定挙動は変えない。報告用80対は使わない。個人ログは使わない。
再推論なし（Exner latfbキャッシュ再利用）。基盤は現行最良級
intr_neu025_atoms（出典+内在素性、atomsのみ中立罰則0.25、cands/pcandsは
base_intr、原子DPボーナス0.5・全部かなガード、文脈切替
big=DP / mp=先生文全体coef-0.30）。判別器5-fold CV x 5seed
（seed10-14、neu025選択に未使用のfold割当）、p>0.75事前固定・掃引なし。

背景/未試行の切り口:
- E2-w（先生支持でサンプル重み）失敗、E2-aux（中立へ補助ラベル）は
  chunk移植で悪化。先生を「順位」で蒸留するペアワイズ損失は未試行。
- 現行判別器素性には先生スコア差sd系・出典support系が入っており
  実機（Exnerなし）では作れない。素性を実機限定にした場合の目減りと、
  学習時先生あり/推論時欠測の分布ずれ、dropout学習での耐性は未測定。

比較案（atoms判別器のみ変更。dev_allだけ3判別器全部）:
- neu025: ベース再現（進捗12 seed10-14: 切替exact2801.4/高い77.4/
  壊40.0/重77.0 が目安）。
(a) 素性設計:
- teacher_rank: atomsへ先生値の追加素性8個（符号付きlog sd、clip、
  文内z/順位百分位/最大との差、src_teacher×log、sd>0/sd>1帯）。
  先生そのものを素性にした場合の上振れ上限。
- dev_atoms: atomsからsd系+出典/support系素性を除去（学習/推論とも
  実機限定で一致。s9_match・画面一致・古典コスト・表記種別・重なり数等
  実機で作れる素性は残す）。
- dev_all: cands/pcands/atoms全部でsd系+出典系を除去。
  候補生成自体は先生由来のままなので完全な実機条件ではない。
- shift_zero: 学習は先生素性あり、推論時だけatomsのsd/出典系を
  生値0に欠測させる（分布ずれの素朴な形）。
- dropout: 学習時にatomsのsd/出典系を行ごとに確率0.5で0マスクし、
  推論時は欠測（0）。欠測耐性を学習で作れるか。
(b) ペアワイズ蒸留（atoms、neu025のCEに順位損失を加算）:
- pair_sd05 / pair_sd20: 同一文・同一読み区間の競合原子対で
  先生スコア差sdの差が1.0以上の対について、sdの大きい側のlogitが
  大きくなるようロジスティック順位損失（係数0.5/2.0、用量2点）。
- pair_label05: 対照。同じ競合対でラベル順位（直し>中立>壊し）だけを
  順位損失にする（先生でなくラベルの順位化の効果と切り分ける）。

学習式は intr_neutral の一般化logregと同一（壊し2倍・中立0.25、
extra_wは同一文同ラベル1/sqrt、l2=1、300反復、lr0.5、標準化あり）。
ペア損失は対平均で正規化しCE勾配へ加算する。対は学習fold内のみ。
評価は exact/高い/全部かな/直し/壊し/重み付き（直し-2*壊し）、
mp対両側、seed平均と範囲、neu025とのseed対応差分。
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
from chunk_diff_shadow import sentence_metrics
from constrained_viterbi_shadow import (build_base,
                                       build_neighborhood_candidates)
from intr_neutral_shadow import extra_weights
from source_free_signal_shadow import ATTRS, FEAT_NAMES, INTR_FN, AttrData
from teacher_bundle_shadow import apply_custom_offset, whole_outs_coef
from teacher_score_probe import build_phi, phi_offset, prepare_items, train_oof

T0 = time.time()
SEEDS = tuple(range(10, 15))
TH = 0.75

# sd系（先生スコア差由来）+出典/support系の素性名。実機では作れない分。
TEACHER_FEATS = {
    'cands': {'sd', 'mm_min', 'mm_mean', 's9_t_only', 's9_c_only',
              'rank_or_pathrank', 'n_alt_or_npaths', 'nsrc_or_support',
              'seg_or_force', 'lat_or_forbid', 'ncoef_or_negdev',
              'i_sd_per_read', 'i_sd_per_edge', 'i_mm_spread',
              'i_sd_minus_absmm', 'i_sd_margin_rival', 'i_sd_rank_pct',
              'i_is_top_sd', 'i_rival_sd_std', 'i_sd_x_edges',
              'i_sd_x_boundary', 'i_sd_cost_sign'},
    'pcands': {'sd', 'sd_per_chunk', 'diff_min', 'diff_max', 'support',
               'n_sources', 'neg_min_dev', 'src_teacher',
               'src_teacher157', 'src_teacher30', 'src_nbhd', 'src_latk',
               'src_segk', 'src_chunkdp', 'i_sd_per_span',
               'i_sd_per_reading', 'i_diff_std', 'i_diff_range',
               'i_frac_pos', 'i_frac_neg', 'i_weakest_share', 'i_sum_pos',
               'i_sum_neg', 'i_second_weakest', 'i_mean_abs_diff',
               'i_diff_cv', 'i_min_x_nchunks', 'i_sd_margin_rival',
               'i_sd_rank_pct', 'i_is_top_sd'},
    'atoms': {'sd', 'sd_mean', 'diff_min', 'diff_max', 'support',
              'log_support', 'n_sources', 'src_teacher', 'src_nbhd',
              'src_latksegk', 'src_chunkdp', 'parent_min_chunks',
              'parent_max_support', 'completeness', 'i_sd_per_span',
              'i_sd_per_reading', 'i_sd_margin_rival', 'i_sd_rank_pct',
              'i_is_top_sd', 'i_rival_sd_std', 'i_sd_x_span',
              'i_completeness', 'i_is_full_path'},
}


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


# ---------- 学習（CE + 任意でペア順位損失 / dropoutマスク） ----------
def train_model(X, y_label, extra_w, neu_w=None, pair_diff=None,
                pair_lam=0.0, dropout_cols=None, rng_seed=0,
                l2=1.0, iters=300, lr=0.5):
    """y_label 1/0/-1。neu_w指定時は中立を負例（重みneu_w）で入れる。
    pair_diff: 学習行index空間での (i, j) 対（iのlogit>jを促す）。
    dropout_cols: 学習行ごとに確率0.5で0にする列index。"""
    X = np.asarray(X, dtype=float).copy()
    y_label = np.asarray(y_label, dtype=float)
    extra_w = np.asarray(extra_w, dtype=float)
    if neu_w is None:
        keep = y_label >= 0
    else:
        keep = np.ones(len(y_label), dtype=bool)
    # pair/dropoutはkeep前の行indexで渡される前提。keepで詰め直す。
    pos = -np.ones(len(y_label), dtype=int)
    pos[np.where(keep)[0]] = np.arange(keep.sum())
    X, y_label, extra_w = X[keep], y_label[keep], extra_w[keep]
    if dropout_cols:
        rng = np.random.default_rng(rng_seed)
        mask = rng.random(len(X)) < 0.5
        X[np.ix_(mask, dropout_cols)] = 0.0
    y = np.where(y_label == 1, 1.0, 0.0)
    class_w = np.where(y_label == 1, 1.0,
                       np.where(y_label == 0, 2.0,
                                neu_w if neu_w is not None else 0.0))
    mu, sd = X.mean(0), X.std(0) + 1e-9
    X -= mu
    X /= sd
    Xs = X
    D = None
    if pair_diff is not None and len(pair_diff) and pair_lam > 0:
        pi = pos[pair_diff[:, 0]]
        pj = pos[pair_diff[:, 1]]
        ok = (pi >= 0) & (pj >= 0)
        if ok.any():
            D = Xs[pi[ok]] - Xs[pj[ok]]
    w = np.zeros(X.shape[1])
    b = 0.0
    sw = class_w * extra_w
    for _ in range(iters):
        p = 1 / (1 + np.exp(-(Xs @ w + b)))
        g = (p - y) * sw
        grad = Xs.T @ g / sw.sum() + l2 * w / len(y)
        if D is not None:
            d = D @ w
            coeff = -1.0 / (1.0 + np.exp(d))  # d/dw log(1+exp(-d))
            grad = grad + pair_lam * (D.T @ coeff) / len(D)
        w -= lr * grad
        b -= lr * g.sum() / sw.sum()
    return w, b, mu, sd


def predict(model, X):
    w, b, mu, sd = model
    return 1 / (1 + np.exp(-(((np.asarray(X, float) - mu) / sd) @ w + b)))


# ---------- 先生追加素性（atoms） ----------
def teacher_extra(data):
    """id(atom) -> 追加素性8個。"""
    out = {}
    for items in data.values():
        for it in items.values():
            atoms = it['atoms']
            if not atoms:
                continue
            sds = np.array([c['feats'][0] for c in atoms])
            mu, sd = sds.mean(), sds.std() + 1e-9
            order = np.argsort(np.argsort(sds))
            for k, c in enumerate(atoms):
                v = c['feats'][0]
                slog = math.copysign(math.log1p(abs(v)), v)
                out[id(c)] = [slog, float(np.clip(v, -3, 3)),
                              (v - mu) / sd,
                              order[k] / max(len(atoms) - 1, 1),
                              v - sds.max(),
                              c['feats'][14] * slog,
                              1.0 if v > 0 else 0.0,
                              1.0 if v > 1 else 0.0]
    return out


# ---------- ペア構築（atoms、同一文・同一区間の競合対） ----------
def build_pairs(attr_data):
    """(sd対, label対) を全候補indexの対として返す。"""
    by_key = collections.defaultdict(list)
    for idx, e in enumerate(attr_data.entries):
        s, en, _ = e[3]['reps'][0]
        by_key[(e[0], e[1], s, en)].append(idx)
    sd_pairs, lab_pairs = [], []
    rank = {1: 2, -1: 1, 0: 0}
    for idxs in by_key.values():
        for a in idxs:
            for b in idxs:
                if a == b:
                    continue
                ca, cb = (attr_data.entries[a][3],
                          attr_data.entries[b][3])
                if ca['feats'][0] - cb['feats'][0] >= 1.0:
                    sd_pairs.append((a, b))
                if rank[ca['label']] > rank[cb['label']]:
                    lab_pairs.append((a, b))
    return (np.array(sd_pairs, dtype=int).reshape(-1, 2),
            np.array(lab_pairs, dtype=int).reshape(-1, 2))


# ---------- 変種ごとのCV確率 ----------
class Runner:
    def __init__(self, data, attr_data, intr_names):
        self.data = data
        self.ad = attr_data
        self.intr_names = intr_names
        self.X = {}
        self.names = {}
        for attr in ATTRS:
            X, names = attr_data[attr].matrix('base_intr', intr_names[attr])
            self.X[attr] = X.astype(float)
            self.names[attr] = names
        self.teacher_cols = {
            attr: [j for j, nm in enumerate(self.names[attr])
                   if nm in TEACHER_FEATS[attr]] for attr in ATTRS}
        extra = teacher_extra(data)
        self.X_extra_atoms = np.hstack([
            self.X['atoms'],
            np.array([extra[id(e[3])] for e in attr_data['atoms'].entries],
                     dtype=float)])
        self.sd_pairs, self.lab_pairs = build_pairs(attr_data['atoms'])
        self._fixed_probs = {}
        self._chunk_outs = {}
        self.whole = whole_outs_coef(data, -0.30)
        log(f'atoms競合対 sd対{len(self.sd_pairs)} label対{len(self.lab_pairs)}')
        for attr in ATTRS:
            log(f'{attr} 素性{len(self.names[attr])} '
                f'うち先生系{len(self.teacher_cols[attr])} '
                f'実機限定{len(self.names[attr]) - len(self.teacher_cols[attr])}')

    def cv_probs(self, attr, seed, variant):
        """variant指定で1判別器分のOOF確率 {id(cand): p}。"""
        ad = self.ad[attr]
        neu_w = 0.25 if attr == 'atoms' else None
        X = self.X[attr]
        cols = self.teacher_cols[attr]
        keep_cols = [j for j in range(X.shape[1]) if j not in cols]
        pair_all, pair_lam = None, 0.0
        dropout_cols = None
        test_zero = False
        if variant == 'neu025':
            pass
        elif variant == 'teacher_rank' and attr == 'atoms':
            X = self.X_extra_atoms
        elif variant == 'dev_atoms' and attr == 'atoms':
            X = X[:, keep_cols]
        elif variant == 'dev_all':
            X = X[:, keep_cols]
        elif variant == 'shift_zero' and attr == 'atoms':
            test_zero = True
        elif variant == 'dropout' and attr == 'atoms':
            dropout_cols = cols
            test_zero = True
        elif variant in ('pair_sd05', 'pair_sd20', 'pair_label05') \
                and attr == 'atoms':
            pair_all = self.lab_pairs if variant == 'pair_label05' \
                else self.sd_pairs
            pair_lam = {'pair_sd05': 0.5, 'pair_sd20': 2.0,
                        'pair_label05': 0.5}[variant]
        fold_arr = ad.folds(seed)
        probs = {}
        for fold in range(5):
            train_idx, extra = extra_weights(
                ad, seed, fold, include_neutral=neu_w is not None)
            # extra_weightsは train_idx 順のextraを返す（intr_neutral方式）
            test_idx = np.where(fold_arr == fold)[0]
            pair_diff = None
            if pair_all is not None and len(pair_all):
                in_train = np.zeros(len(ad.entries), dtype=bool)
                in_train[train_idx] = True
                sel = in_train[pair_all[:, 0]] & in_train[pair_all[:, 1]]
                # train_modelへは学習行空間のindexで渡す
                pos = -np.ones(len(ad.entries), dtype=int)
                pos[train_idx] = np.arange(len(train_idx))
                pair_diff = pos[pair_all[sel]]
            model = train_model(
                X[train_idx], ad.y[train_idx], extra, neu_w=neu_w,
                pair_diff=pair_diff, pair_lam=pair_lam,
                dropout_cols=dropout_cols,
                rng_seed=seed * 100 + fold)
            Xt = X[test_idx].astype(float).copy()
            if test_zero:
                Xt[:, cols] = 0.0
            for idx, p in zip(test_idx, predict(model, Xt)):
                probs[id(ad.entries[idx][3])] = float(p)
        return probs

    def evaluate(self, variant):
        """{part: [seed別metrics]} part=bigDP/mpDP/切替。p>0.75のみ。"""
        probs = {}
        for attr in ATTRS:
            if variant != 'dev_all' and attr != 'atoms':
                if attr not in self._fixed_probs:
                    self._fixed_probs[attr] = {
                        seed: self.cv_probs(attr, seed, 'neu025')
                        for seed in SEEDS}
                probs[attr] = self._fixed_probs[attr]
            else:
                probs[attr] = {seed: self.cv_probs(attr, seed, variant)
                               for seed in SEEDS}
        out = {'bigDP': [], 'mpDP': [], '切替': []}
        whole = self.whole
        for seed in SEEDS:
            dp = {}
            for name in ('big', 'mp'):
                if variant != 'dev_all' and (seed, name) in self._chunk_outs:
                    chunk_outs = self._chunk_outs[(seed, name)]
                else:
                    chunk_outs, _ = boundary_outs(
                        self.data[name], probs['cands'][seed], TH)
                    if variant != 'dev_all':
                        self._chunk_outs[(seed, name)] = chunk_outs
                outs, _ = partial_dp_outs(
                    self.data[name], probs['pcands'][seed],
                    probs['atoms'][seed], TH, bonus=0.5,
                    chunk_outs_map=chunk_outs)
                dp[name] = outs
                out[name + 'DP'].append(
                    sentence_metrics(name, self.data[name], outs))
            tot = collections.Counter()
            for name in ('big', 'mp'):
                outs = whole[name] if name == 'mp' else dp[name]
                m = sentence_metrics(name, self.data[name], outs)
                for k in ('exact', 'high', 'allkana', 'fix', 'brk',
                          'weighted'):
                    tot[k] += m[k]
            out['切替'].append(dict(tot))
        # atoms診断: ラベル別 p>0.75率（seed平均）
        ad = self.ad['atoms']
        diag = {}
        for lab, nm in ((1, '直し'), (0, '壊し'), (-1, '中立')):
            rates = []
            for seed in SEEDS:
                ps = [probs['atoms'][seed][id(e[3])]
                      for e in ad.entries if e[3]['label'] == lab]
                rates.append(np.mean([p > TH for p in ps]))
            diag[nm] = float(np.mean(rates))
        return out, diag


VARIANTS = ('neu025', 'teacher_rank', 'dev_atoms', 'dev_all',
            'shift_zero', 'dropout', 'pair_sd05', 'pair_sd20',
            'pair_label05')


def mean(ms, k):
    return float(np.mean([m[k] for m in ms]))


def rng(ms, k):
    vals = [m[k] for m in ms]
    return f'{min(vals)}-{max(vals)}'


def run():
    wanted = [a for a in sys.argv[1:]] or list(VARIANTS)
    bad = set(wanted) - set(VARIANTS)
    if bad:
        raise SystemExit(f'未知の変種: {bad}')
    if 'neu025' not in wanted:
        wanted = ['neu025'] + wanted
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
    build_bundles(data)
    log('候補構築完了')
    intr_names = {}
    for attr in ATTRS:
        for items in data.values():
            for it in items.values():
                intr_names[attr] = INTR_FN[attr](it)
    attr_data = {attr: AttrData(data, attr) for attr in ATTRS}
    for attr in ATTRS:
        lab = collections.Counter(int(v) for v in attr_data[attr].y)
        print(f'  {attr} 候補{sum(lab.values())} 直し{lab[1]}/'
              f'壊し{lab[0]}/中立{lab[-1]}')
    runner = Runner(data, attr_data, intr_names)
    # メモリ削減: 評価に不要な中間構造を落とす（並行実行時のOOM回避）
    for ad in attr_data.values():
        ad.base_X = ad.intr_X = None
    for items in data.values():
        for it in items.values():
            for k in ('bundles', 'edges', 'seg_edges', 'score_of',
                      'costs', 'teacher_paths', 'teachers', '_score0',
                      '_costk', '_margin_off', 'seg_sources'):
                it.pop(k, None)
            for attr in ATTRS:
                for c in it[attr]:
                    c.pop('feats', None)
                    c.pop('_intr', None)
                    c.pop('path', None)
                    c.pop('sources', None)
    import gc
    gc.collect()
    log('中間構造を解放')

    results = {}
    for variant in wanted:
        res, diag = runner.evaluate(variant)
        results[variant] = res
        for part in ('bigDP', 'mpDP', '切替'):
            ms = res[part]
            extra = f' 対両側{mean(ms, "both"):.1f}({rng(ms, "both")})/126' \
                if part == 'mpDP' else ''
            print(f'[{variant}] {part} exact{mean(ms, "exact"):.1f}'
                  f'({rng(ms, "exact")}) 高い{mean(ms, "high"):.1f}'
                  f'({rng(ms, "high")}) 全部かな{mean(ms, "allkana"):.1f} '
                  f'直し{mean(ms, "fix"):.1f}({rng(ms, "fix")})/'
                  f'壊し{mean(ms, "brk"):.1f}({rng(ms, "brk")}) '
                  f'重み付き{mean(ms, "weighted"):.1f}'
                  f'({rng(ms, "weighted")}){extra}', flush=True)
        print(f'[{variant}] atoms p>0.75率 直し{diag["直し"]:.3f} '
              f'壊し{diag["壊し"]:.3f} 中立{diag["中立"]:.3f}', flush=True)
        log(f'評価 {variant} 完了')

    base = results['neu025']
    print('\n== neu025とのseed対応差分（平均。高い/壊しは負が良い）')
    print(f'{"変種":<14} {"切替exact":>9} {"切替高い":>8} {"切替直":>7} '
          f'{"切替壊":>7} {"切替重":>7} {"重差範囲":>12} | '
          f'{"big高い":>8} {"big重":>7} | {"mp対両側":>8}')
    for variant in wanted:
        res = results[variant]

        def diff(part, k):
            return float(np.mean([a[k] - b[k] for a, b in
                                  zip(res[part], base[part])]))
        wdiffs = [a['weighted'] - b['weighted']
                  for a, b in zip(res['切替'], base['切替'])]
        print(f'{variant:<14} {diff("切替", "exact"):>+9.1f} '
              f'{diff("切替", "high"):>+8.1f} {diff("切替", "fix"):>+7.1f} '
              f'{diff("切替", "brk"):>+7.1f} '
              f'{diff("切替", "weighted"):>+7.1f} '
              f'{min(wdiffs):+d}..{max(wdiffs):+d} | '
              f'{diff("bigDP", "high"):>+8.1f} '
              f'{diff("bigDP", "weighted"):>+7.1f} | '
              f'{diff("mpDP", "both"):>+8.1f}')
    log('完了')


if __name__ == '__main__':
    run()
