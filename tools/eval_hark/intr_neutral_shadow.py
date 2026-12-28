#!/usr/bin/env python3
"""base_intr の壊し増を、壊し学習重み増と中立明示罰則で抑えられるか（影評価）。

既定挙動は変えない。報告用80対は使わない。個人ログは使わない。
再推論なし（Exner latfbキャッシュ再利用）。基盤は
source_free_signal_shadow の base / base_intr と同一:
出典素性+内在素性、3判別器 cands/pcands/atoms、wlogreg、
5-fold CV x 3seed（同一fold・同一seed）、big+mp合算学習、
閾値 p>0.75（主・事前固定）/ p>0.5（参考）。
評価は既存 evaluate と同じ形: big DP / mp DP / 文脈切替
(big=DP, mp=先生文全体coef-0.30)、原子DPボーナス0.5・全部かなガード。

背景: base_intr は big高い 78-79→72-73、切替高い 82-83→76-77 と
高い誤りを減らすが、壊しが増え（切替 40-42、base 34-37）、
重み付き（直し-2*壊し）は +71〜+75 と微減。ラベルは
1=直し / 0=壊し / -1=中立で、現行学習は y>=0 のみ（中立除外）、
壊し重み2倍。競合候補の74%は中立で、出典合意が中立との
切り分けを担っていた可能性がある。

比較案（素性は base_intr 固定。学習の重み・対象だけ変える）:
- base / base_intr: 再現（壊し重み2、中立除外）。
- intr_brk{3,4,6}: 壊し学習重み 2→3/4/6（直し1固定、全3判別器）。
- intr_neu{025,05,10}: 中立を負例 (y=0) として学習に入れ、
  中立重み 0.25/0.5/1.0（直し1・壊し2維持、全3判別器）。
  中立の重なり/同ラベル重みは既存方式に準ずる
  （cands: 同一文で重なる同ラベル候補数 1/sqrt、
    pcands/atoms: 同一文同ラベル数 1/sqrt。
    中立を入れても直し/壊しの extra_w は変わらない）。
- intr_neu05_{cands,pcands,atoms,path}: 中立罰則 (0.5) の
  判別器範囲の切り分け（path=pcands+atoms、それ以外は base_intr）。
- intr_brk{3,4}_neu{025,05}: 壊し抑制+中立罰則の組合せ格子。
- intr_neu{025,10}_atoms / intr_brk3_atoms /
  intr_brk3_neu05_atoms: atomsのみ中立罰則が有望だったため追加した
  用量反応と、atoms限定の壊し抑制・組合せ（他判別器は base_intr）。

採用判断基準: 高いが base_intr 水準（big 72-73 / 切替 76-77）を
保ちつつ壊しが base 水準（切替 34-37）以下に戻るか、
重み付きが base を上回るか。閾値の事後最適化では結論を出さない
（p>0.75固定が主。p>0.5は参考表示のみで、掃引はしない）。

学習関数は constrained_viterbi_shadow.train_weighted_logreg の
一般化を自前実装（既存ファイルは変更しない）:
sw = class_w * extra_w（直し1 / 壊しbrk_w / 中立neu_w）、
勾配・l2・反復数・lr・標準化は元の式そのまま。
brk_w=2・中立除外では元関数と一致することを起動時に検証する。
中立を入れると len(y) と sw.sum() が増えるため、l2項と勾配の
分母も元の式のまま追随する（追加の正規化はしない）。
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
                                       build_neighborhood_candidates,
                                       train_weighted_logreg)
from source_free_signal_shadow import ATTRS, INTR_FN, AttrData
from teacher_bundle_shadow import apply_custom_offset, whole_outs_coef
from teacher_score_probe import build_phi, phi_offset, prepare_items, train_oof

T0 = time.time()


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


# ---------- 学習（train_weighted_logreg の一般化） ----------
def train_weighted_logreg_gen(X, y_label, extra_w, brk_w=2.0, neu_w=None,
                              l2=1.0, iters=300, lr=0.5):
    """y_label は 1/0/-1。-1（中立）は neu_w が None なら学習除外、
    そうでなければ y=0・重み neu_w の負例として入れる。
    戻り値は元関数と同じ (w, b, mu, sd)。"""
    X = np.asarray(X, dtype=float)
    y_label = np.asarray(y_label, dtype=float)
    extra_w = np.asarray(extra_w, dtype=float)
    if neu_w is None:
        keep = y_label >= 0
    else:
        keep = np.ones(len(y_label), dtype=bool)
    X, y_label, extra_w = X[keep], y_label[keep], extra_w[keep]
    y = np.where(y_label == 1, 1.0, 0.0)
    class_w = np.where(y_label == 1, 1.0,
                       np.where(y_label == 0, brk_w,
                                neu_w if neu_w is not None else 0.0))
    mu, sd = X.mean(0), X.std(0) + 1e-9
    Xs = (X - mu) / sd
    w = np.zeros(X.shape[1])
    b = 0.0
    sw = class_w * extra_w
    for _ in range(iters):
        p = 1 / (1 + np.exp(-(Xs @ w + b)))
        g = (p - y) * sw
        w -= lr * (Xs.T @ g / sw.sum() + l2 * w / len(y))
        b -= lr * g.sum() / sw.sum()
    return w, b, mu, sd


def _self_check():
    """brk_w=2・中立除外で元関数と一致することの検証（合成データ）。"""
    rng = np.random.default_rng(0)
    X = rng.normal(size=(200, 7))
    y = (rng.random(200) > 0.5).astype(float)
    extra = rng.random(200) + 0.5
    m0 = train_weighted_logreg(X, y, extra)
    m1 = train_weighted_logreg_gen(X, y, extra, brk_w=2.0, neu_w=None)
    for a, b in zip(m0, m1):
        assert np.allclose(a, b), 'generalized logreg != original'
    # 中立行を足しても neu_w=None なら不変
    X2 = np.vstack([X, rng.normal(size=(50, 7))])
    y2 = np.concatenate([y, -np.ones(50)])
    e2 = np.concatenate([extra, np.ones(50)])
    m2 = train_weighted_logreg_gen(X2, y2, e2, brk_w=2.0, neu_w=None)
    for a, b in zip(m0, m2):
        assert np.allclose(a, b), 'neutral rows leaked into training'


# ---------- extra_w（AttrData.train_weights と同一方式・自前キャッシュ） ----------
# AttrData.train_weights はキャッシュキーが (seed, fold) のみで、
# 中立入り/なしの train_idx を区別できないため使わない。
_extra_cache = {}


def extra_weights(attr_data, seed, fold, include_neutral):
    key = (attr_data.attr, seed, fold, include_neutral)
    if key in _extra_cache:
        return _extra_cache[key]
    fold_arr = attr_data.folds(seed)
    if include_neutral:
        train_idx = np.where(fold_arr != fold)[0]
    else:
        train_idx = np.where((fold_arr != fold) & (attr_data.y >= 0))[0]
    if attr_data.attr == 'cands':
        by_item = collections.defaultdict(list)
        for pos, idx in enumerate(train_idx):
            e = attr_data.entries[idx]
            by_item[(e[0], e[1])].append(pos)
        extra = np.ones(len(train_idx))
        for poss in by_item.values():
            for a in poss:
                ca = attr_data.entries[train_idx[a]][3]
                overlap = 0
                for b in poss:
                    cb = attr_data.entries[train_idx[b]][3]
                    if cb['label'] == ca['label'] and \
                            ca['ci'] < cb['cj'] and cb['ci'] < ca['cj']:
                        overlap += 1
                extra[a] = 1.0 / math.sqrt(max(overlap, 1))
    else:
        counts = collections.Counter(
            (attr_data.entries[idx][0], attr_data.entries[idx][1],
             attr_data.entries[idx][3]['label']) for idx in train_idx)
        extra = np.array([
            1.0 / math.sqrt(counts[(attr_data.entries[idx][0],
                                    attr_data.entries[idx][1],
                                    attr_data.entries[idx][3]['label'])])
            for idx in train_idx])
    _extra_cache[key] = (train_idx, extra)
    return train_idx, extra


def cv_probs(attr_data, matrix_config, intr_names, seed, brk_w, neu_w):
    """AttrData.cv_probs と同一fold。学習だけ一般化版に差し替え。"""
    X, _ = attr_data.matrix(matrix_config, intr_names)
    X = X.astype(float)
    fold_arr = attr_data.folds(seed)
    probs = {}
    for fold in range(5):
        train_idx, extra = extra_weights(attr_data, seed, fold,
                                         include_neutral=neu_w is not None)
        test_idx = np.where(fold_arr == fold)[0]
        w, b, mu, sd = train_weighted_logreg_gen(
            X[train_idx], attr_data.y[train_idx], extra,
            brk_w=brk_w, neu_w=neu_w)
        p = 1 / (1 + np.exp(-(((X[test_idx] - mu) / sd) @ w + b)))
        for idx, pi in zip(test_idx, p):
            probs[id(attr_data.entries[idx][3])] = float(pi)
    return probs


# ---------- 変種定義 ----------
# 各変種: attr -> (matrix_config, brk_w, neu_w)。未指定attrは base_intr。
BASE_INTR = ('base_intr', 2.0, None)


def _all(spec):
    return {attr: spec for attr in ATTRS}


def _only(attrs, spec):
    return {attr: (spec if attr in attrs else BASE_INTR) for attr in ATTRS}


VARIANTS = [
    ('base', _all(('base', 2.0, None))),
    ('base_intr', _all(BASE_INTR)),
    ('intr_brk3', _all(('base_intr', 3.0, None))),
    ('intr_brk4', _all(('base_intr', 4.0, None))),
    ('intr_brk6', _all(('base_intr', 6.0, None))),
    ('intr_neu025', _all(('base_intr', 2.0, 0.25))),
    ('intr_neu05', _all(('base_intr', 2.0, 0.5))),
    ('intr_neu10', _all(('base_intr', 2.0, 1.0))),
    ('intr_neu05_cands', _only(('cands',), ('base_intr', 2.0, 0.5))),
    ('intr_neu05_pcands', _only(('pcands',), ('base_intr', 2.0, 0.5))),
    ('intr_neu05_atoms', _only(('atoms',), ('base_intr', 2.0, 0.5))),
    ('intr_neu05_path', _only(('pcands', 'atoms'),
                               ('base_intr', 2.0, 0.5))),
    ('intr_brk3_neu025', _all(('base_intr', 3.0, 0.25))),
    ('intr_brk3_neu05', _all(('base_intr', 3.0, 0.5))),
    ('intr_brk4_neu025', _all(('base_intr', 4.0, 0.25))),
    ('intr_brk4_neu05', _all(('base_intr', 4.0, 0.5))),
    ('intr_neu025_atoms', _only(('atoms',), ('base_intr', 2.0, 0.25))),
    ('intr_neu10_atoms', _only(('atoms',), ('base_intr', 2.0, 1.0))),
    ('intr_brk3_atoms', _only(('atoms',), ('base_intr', 3.0, None))),
    ('intr_brk3_neu05_atoms', _only(('atoms',), ('base_intr', 3.0, 0.5))),
]


# ---------- 評価（既存 evaluate と同じ形・構造化して返す） ----------
def evaluate_variant(data, probs_by_attr, whole, ths=(0.75, 0.5)):
    """戻り値: {th: {'bigDP'|'mpDP'|'切替': [seed別metrics]}}"""
    out = {}
    chunk_results = {}
    for th in ths:
        for name in ('big', 'mp'):
            for seed in range(3):
                outs, _ = boundary_outs(data[name],
                                        probs_by_attr['cands'][seed], th)
                chunk_results[(seed, th, name)] = outs
    for th in ths:
        dp, dp_ms = {}, {}
        for name in ('big', 'mp'):
            ms = []
            for seed in range(3):
                outs, _ = partial_dp_outs(
                    data[name], probs_by_attr['pcands'][seed],
                    probs_by_attr['atoms'][seed], th, bonus=0.5,
                    chunk_outs_map=chunk_results[(seed, th, name)])
                dp[(seed, name)] = outs
                ms.append(sentence_metrics(name, data[name], outs))
            dp_ms[name] = ms
        agg = []
        for seed in range(3):
            tot = collections.Counter()
            for name in ('big', 'mp'):
                outs = whole[name] if name == 'mp' else dp[(seed, name)]
                m = sentence_metrics(name, data[name], outs)
                for k in ('exact', 'high', 'allkana', 'fix', 'brk',
                          'weighted'):
                    tot[k] += m[k]
            agg.append(dict(tot))
        out[th] = {'bigDP': dp_ms['big'], 'mpDP': dp_ms['mp'], '切替': agg}
    return out


def rng_str(ms, key):
    vals = [m[key] for m in ms]
    return f'{min(vals)}-{max(vals)}' if min(vals) != max(vals) \
        else str(vals[0])


def mean_str(ms, key):
    return f'{np.mean([m[key] for m in ms]):.1f}'


def print_variant(label, res):
    for th in (0.75, 0.5):
        parts = []
        for part in ('bigDP', 'mpDP', '切替'):
            ms = res[th][part]
            extra = f' 対両側{rng_str(ms, "both")}/126' \
                if part == 'mpDP' else ''
            parts.append(
                f'{part} exact{rng_str(ms, "exact")} '
                f'高い{rng_str(ms, "high")} かな{rng_str(ms, "allkana")} '
                f'直{rng_str(ms, "fix")}/壊{rng_str(ms, "brk")} '
                f'重{rng_str(ms, "weighted")}{extra}')
        tag = '主' if th == 0.75 else '参考'
        print(f'[{label}] p>{th}({tag}) | ' + ' | '.join(parts), flush=True)


def print_summary_table(results):
    """p>0.75 主表: 切替とbigDPの平均（範囲は上の行別出力参照）。"""
    print('\n== 要約表 p>0.75（3seed平均。高い/壊しは小さいほど良い）')
    print(f'{"変種":<20} {"切替exact":>9} {"切替高い":>8} {"切替かな":>8} '
          f'{"切替直":>7} {"切替壊":>7} {"切替重":>7} | '
          f'{"big高い":>8} {"big壊":>6} {"big重":>7} | '
          f'{"mp高い":>7} {"mp壊":>6} {"mp重":>7} {"mp対両側":>8}')
    for label, res in results:
        sw, big, mp = (res[0.75]['切替'], res[0.75]['bigDP'],
                       res[0.75]['mpDP'])
        print(f'{label:<20} {mean_str(sw, "exact"):>9} '
              f'{mean_str(sw, "high"):>8} {mean_str(sw, "allkana"):>8} '
              f'{mean_str(sw, "fix"):>7} {mean_str(sw, "brk"):>7} '
              f'{mean_str(sw, "weighted"):>7} | '
              f'{mean_str(big, "high"):>8} {mean_str(big, "brk"):>6} '
              f'{mean_str(big, "weighted"):>7} | '
              f'{mean_str(mp, "high"):>7} {mean_str(mp, "brk"):>6} '
              f'{mean_str(mp, "weighted"):>7} {mean_str(mp, "both"):>8}')


def run():
    _self_check()
    wanted = [a for a in sys.argv[1:]]
    variants = [(n, s) for n, s in VARIANTS
                if not wanted or n in wanted]
    if wanted and len(variants) != len(wanted):
        raise SystemExit(f'未知の変種: {set(wanted) - {n for n, _ in VARIANTS}}')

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
    build_bundles(data)  # atoms生成のため
    log('候補構築完了')
    intr_names = {}
    for attr in ATTRS:
        for items in data.values():
            for it in items.values():
                intr_names[attr] = INTR_FN[attr](it)
    log('内在素性完了')
    whole = whole_outs_coef(data, -0.30)
    m_whole_mp = sentence_metrics('mp', data['mp'], whole['mp'])
    print(f'  切替のmp側（先生文全体coef-0.30・全変種共通）: '
          f'exact{m_whole_mp["exact"]} 高い{m_whole_mp["high"]} '
          f'かな{m_whole_mp["allkana"]} 直{m_whole_mp["fix"]}/'
          f'壊{m_whole_mp["brk"]} 重{m_whole_mp["weighted"]} '
          f'対両側{m_whole_mp["both"]}/126')
    attr_data = {attr: AttrData(data, attr) for attr in ATTRS}
    for attr in ATTRS:
        ad = attr_data[attr]
        lab = collections.Counter(int(v) for v in ad.y)
        tot = sum(lab.values())
        print(f'  {attr} 候補{tot} 直し{lab[1]}/壊し{lab[0]}/中立{lab[-1]}'
              f'（中立{lab[-1] / tot:.1%}）')

    # 学習は (attr, matrix, brk_w, neu_w) で重複排除して再利用
    probs_cache = {}

    def probs_for(attr, spec):
        key = (attr,) + spec
        if key not in probs_cache:
            matrix_config, brk_w, neu_w = spec
            probs_cache[key] = {
                seed: cv_probs(attr_data[attr], matrix_config,
                               intr_names[attr], seed, brk_w, neu_w)
                for seed in range(3)}
            log(f'判別器学習 {attr} matrix={matrix_config} '
                f'brk_w={brk_w} neu_w={neu_w} 完了')
        return probs_cache[key]

    results = []
    for label, spec_by_attr in variants:
        probs_by_attr = {attr: probs_for(attr, spec_by_attr[attr])
                         for attr in ATTRS}
        res = evaluate_variant(data, probs_by_attr, whole)
        print_variant(label, res)
        results.append((label, res))
        log(f'評価 {label} 完了')

    print_summary_table(results)
    log('完了')


if __name__ == '__main__':
    run()
