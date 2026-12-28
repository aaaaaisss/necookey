#!/usr/bin/env python3
"""実験B: 採用ゲートの較正と条件付き閾値（影評価、2026-12-29）。

既定挙動は変えない。報告用80対は使わない。端末ログ原文は使わない。
push/コミットなし。再推論なし（Exner latfbキャッシュ再利用）。

基盤（base、overnight2_adoption_shadow と同一）:
  マージンoffset(c=0.2,OOF seed0 fold) + seg3+bnd3crosslat+近傍both
  チャンク + 経路候補 + 原子部分採用DP(ボーナス0.5・全部かなガード)
  + 文脈切替(big=DP / mp=先生文全体coef-0.30)。
  判別器は出典+内在素性、cands/pcands plain・atomsのみ中立罰則0.25、
  wlogreg（壊し重み2）、5-fold CV x seed0-2、big+mp合算学習、p>0.75固定。
  素性・fold・seed・候補はbaseと同一。変えるのは確率の較正・ゲート・
  原子DP値だけ。

事前に固定した変種（結果を見る前に決定。外側結果で掃引しない）:
  較正は全て厳密nested: 外側fold f のテスト確率には、f を除いた
  内側fold g!=f について「f,g 両方を除いて学習した判別器」の内側OOF
  確率とそのラベルだけで較正器/閾値を学習し、f の生確率へ適用する。
  (生確率はbaseのOOFと同一手順。extra重みが既存方式と一致することは
  起動時に検証する。)
- base: 生p、ゲート p>0.75、原子DP値 logit(p_atom)。
- platt75: Platt較正 q=P(直し|直し∪壊し)（中立は較正学習から除外。
  生pは壊し重み2の重み付き学習なので q とは尺度がずれるはず）。
  全判別器ゲート q>0.75、原子DP値 logit(q_atom)。
- iso75: 同じ対象をisotonic回帰（PAV）で較正。ゲート/DPはplatt75と同じ。
- eu_gate: 効用 u（直し+1/壊し-2/中立-0.2）を生pへisotonic回帰した
  期待効用 EU(p)（中立の質量も含む）。ゲート EU>0（壊し2倍の下で
  正の期待効用）、原子DP値 EU_atom、チャンク順序もEU。
  実装は擬似確率 sigmoid(EU) を渡し閾値0.5・logit=EU とする。
- cond_chunk: 生pのまま、経路ゲートだけチャンク数条件付き。
  1チャンク th=0.75、2チャンク以上 th=0.65（事前固定）。
  理由: 多チャンク経路の生pは「経路全体が直し」の確率に寄り、
  部分採用で救える価値より低く出やすい。下流の原子DPが部分集合を
  絞るのでゲートは緩められるはず。cands/atomsは0.75不変。
  ゲート通過候補の中で最大pの経路を選ぶ（baseの一般化）。
- cond_nested: 経路ゲート閾値をチャンク群（1 / 2以上）ごとに内側foldで
  選ぶnested版。候補格子 {0.55,0.65,0.75,0.85} から、内側OOFで
  文ごとの最大p経路がその群に属し p>th のとき効用u(best) を得る
  合計が最大のthを選ぶ（同点は高いth）。cands/atomsは0.75不変。
- atom_eu_dp: ゲートは生p>0.75のまま、原子DP値だけ
  logit(p_atom) -> 較正済み EU_atom（eu_gateと同じisotonic）。
  ボーナス0.5は不変（尺度差はそのまま観察する）。
- platt_cond: platt75 + cond_chunk の組合せ（qで経路th 0.75/0.65）。

注意（解釈の前提）: 単一スコアの較正は判別器ごとに単調変換なので、
順位は変えられず、変えられるのは判別器別の動作点とDP値の形だけ。
cond_* は群で動作点を分ける分だけ単調変換の外に出る。

評価: bigDP/mpDP/切替の exact/高い/全部かな/直し/壊し/重み付き
（直し-2*壊し）、mp対両側/126。seed平均と範囲、baseとのseed対応差分。
診断: 生pの較正表（seed0）、Platt係数と q=0.75 に対応する生p閾値、
EU>0 に対応する生p閾値、cond_nested の選択閾値、経路ゲート通過候補の
ラベル内訳（seed0）。
使い方: overnight3b_calib_shadow.py [--seeds 0,1,2]
"""
import collections
import gc
import math
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from boundary_free_shadow import boundary_outs, load_data
from bundle_partial_probe import (apply_replacements, is_allkana_result)
from chunk_diff_shadow import sentence_metrics
import intr_neutral_shadow
from intr_neutral_shadow import extra_weights, train_weighted_logreg_gen
import overnight2_adoption_shadow as ov2
import overnight_adoption_shadow as ov
from path_unit_shadow import cand_ok
from source_free_signal_shadow import ATTRS, AttrData
from teacher_bundle_shadow import apply_custom_offset, whole_outs_coef
from teacher_score_probe import build_phi, phi_offset, prepare_items, train_oof
from ev2 import nfkc

T0 = time.time()
TH = 0.75
UTIL = {1: 1.0, 0: -2.0, -1: -0.2}


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


def sigmoid(z):
    return 1.0 / (1.0 + np.exp(-np.clip(z, -30, 30)))


def logit(p):
    p = min(max(float(p), 1e-9), 1 - 1e-9)
    return math.log(p / (1 - p))


# ---------- extra重み（任意の学習部分集合版。既存方式と同一式） ----------
def extra_for_subset(ad, train_idx):
    if ad.attr == 'cands':
        by_item = collections.defaultdict(list)
        for pos, idx in enumerate(train_idx):
            e = ad.entries[idx]
            by_item[(e[0], e[1])].append(pos)
        extra = np.ones(len(train_idx))
        for poss in by_item.values():
            ci = np.array([ad.entries[train_idx[p]][3]['ci'] for p in poss])
            cj = np.array([ad.entries[train_idx[p]][3]['cj'] for p in poss])
            lab = np.array([ad.entries[train_idx[p]][3]['label']
                            for p in poss])
            overlap = ((lab[None, :] == lab[:, None]) &
                       (ci[:, None] < cj[None, :]) &
                       (ci[None, :] < cj[:, None])).sum(1)
            for p, ov_ in zip(poss, overlap):
                extra[p] = 1.0 / math.sqrt(max(int(ov_), 1))
        return extra
    counts = collections.Counter(
        (ad.entries[idx][0], ad.entries[idx][1],
         ad.entries[idx][3]['label']) for idx in train_idx)
    return np.array([
        1.0 / math.sqrt(counts[(ad.entries[idx][0], ad.entries[idx][1],
                                ad.entries[idx][3]['label'])])
        for idx in train_idx])


def verify_extra(ad, seed=0, fold=0):
    """外側foldでは既存 extra_weights と一致すること。"""
    neu = ad.attr == 'atoms'
    train_idx, extra = extra_weights(ad, seed, fold, include_neutral=neu)
    mine = extra_for_subset(ad, train_idx)
    assert np.allclose(mine, extra), (ad.attr, 'extra mismatch')


def train_predict(ad, X, train_idx, test_idx):
    extra = extra_for_subset(ad, train_idx)
    neu_w = 0.25 if ad.attr == 'atoms' else None
    w, b, mu, sd = train_weighted_logreg_gen(
        X[train_idx], ad.y[train_idx], extra, brk_w=2.0, neu_w=neu_w)
    return sigmoid(((X[test_idx] - mu) / sd) @ w + b)


# ---------- 較正器 ----------
def fit_platt(p_inner, y_inner):
    """q=P(直し|直し∪壊し)。1次元logistic（中立除外、重みなし）。"""
    z = np.array([logit(p) for p in p_inner]).reshape(-1, 1)
    model = train_weighted_logreg_gen(
        z, np.asarray(y_inner, dtype=float), np.ones(len(z)),
        brk_w=1.0, neu_w=None)
    return model


def apply_platt(model, p):
    w, b, mu, sd = model
    z = np.array([logit(x) for x in p]).reshape(-1, 1)
    return sigmoid(((z - mu) / sd) @ w + b)


def platt_raw_threshold(model, q=0.75):
    """q に対応する生p。傾きが非正なら None。"""
    w, b, mu, sd = model
    if w[0] <= 0:
        return None
    z = mu[0] + sd[0] * (logit(q) - b) / w[0]
    return float(sigmoid(np.array([z]))[0])


class Isotonic:
    """PAV。x昇順のブロック平均を階段関数として予測する。"""

    def __init__(self, x, y):
        order = np.argsort(np.asarray(x), kind='mergesort')
        xs = np.asarray(x, dtype=float)[order]
        ys = np.asarray(y, dtype=float)[order]
        sums, counts, xmax = [], [], []
        for xv, yv in zip(xs, ys):
            sums.append(yv)
            counts.append(1)
            xmax.append(xv)
            while len(sums) >= 2 and \
                    sums[-2] / counts[-2] > sums[-1] / counts[-1]:
                sums[-2] += sums[-1]
                counts[-2] += counts[-1]
                xmax[-2] = xmax[-1]
                sums.pop()
                counts.pop()
                xmax.pop()
        self.means = np.array([s / c for s, c in zip(sums, counts)])
        self.xmax = np.array(xmax)

    def predict(self, x):
        idx = np.searchsorted(self.xmax, np.asarray(x, dtype=float),
                              side='left')
        idx = np.clip(idx, 0, len(self.means) - 1)
        return self.means[idx]

    def crossing(self, level):
        """予測値が level を初めて超える生pの目安（ブロック右端）。"""
        hit = np.where(self.means > level)[0]
        if len(hit) == 0:
            return None
        return float(self.xmax[hit[0]])


# ---------- nested較正つき確率の構築 ----------
def nested_probs(data, seeds):
    """戻り値: probs[variant][attr][seed]=entries順の確率配列、診断dict、
    cond_nested閾値 {seed:{outer_fold:{group:th}}}、
    pcand fold対応 {seed:{id:fold}}、ids[attr]、labels[attr]。
    確率はdictでなく配列で保持する（メモリ対策。評価時に変種ごと辞書化）。"""
    intr_neutral_shadow._extra_cache.clear()
    variants = ('base', 'platt', 'iso', 'eu')
    probs = {v: {attr: {} for attr in ATTRS} for v in variants}
    diag = collections.defaultdict(list)
    cond_th = {}
    pcand_fold = {}
    ids, labels = {}, {}
    for attr in ATTRS:
        ad = AttrData(data, attr)
        verify_extra(ad)
        lab = collections.Counter(int(v) for v in ad.y)
        print(f'  {attr} 候補{len(ad.entries)} 直し{lab[1]}/壊し{lab[0]}/'
              f'中立{lab[-1]}')
        ids[attr] = [id(e[3]) for e in ad.entries]
        labels[attr] = ad.y.copy()
        X = np.hstack([ad.base_X, ad.intr_X])
        for seed in seeds:
            fold_arr = ad.folds(seed)
            if attr == 'pcands':
                pcand_fold[seed] = {id(ad.entries[k][3]): int(fold_arr[k])
                                    for k in range(len(ad.entries))}
            out = {v: np.zeros(len(ad.entries)) for v in variants}
            for f in range(5):
                test_idx = np.where(fold_arr == f)[0]
                train_idx = np.where(fold_arr != f)[0]
                p_test = train_predict(ad, X, train_idx, test_idx)
                # 内側OOF（f,g 両方を除いて学習）
                inner_idx, inner_p = [], []
                for g in range(5):
                    if g == f:
                        continue
                    g_idx = np.where(fold_arr == g)[0]
                    tr = np.where((fold_arr != f) & (fold_arr != g))[0]
                    inner_idx.append(g_idx)
                    inner_p.append(train_predict(ad, X, tr, g_idx))
                inner_idx = np.concatenate(inner_idx)
                inner_p = np.concatenate(inner_p)
                y_inner = ad.y[inner_idx]
                # Platt / isotonic（直し vs 壊し）
                platt = fit_platt(inner_p, y_inner)
                q_platt = apply_platt(platt, p_test)
                keep = y_inner >= 0
                iso = Isotonic(inner_p[keep], y_inner[keep])
                q_iso = np.clip(iso.predict(p_test), 0.001, 0.999)
                # EU isotonic（全ラベル）
                u_inner = np.array([UTIL[int(v)] for v in y_inner])
                eu_iso = Isotonic(inner_p, u_inner)
                eu_test = eu_iso.predict(p_test)
                out['base'][test_idx] = p_test
                out['platt'][test_idx] = q_platt
                out['iso'][test_idx] = q_iso
                out['eu'][test_idx] = sigmoid(eu_test)
                diag[f'{attr}_platt_rawth75'].append(
                    platt_raw_threshold(platt))
                diag[f'{attr}_iso_rawth75'].append(iso.crossing(0.75))
                diag[f'{attr}_eu_rawth0'].append(eu_iso.crossing(0.0))
                if attr == 'pcands':
                    cond_th.setdefault(seed, {})[f] = select_cond_th(
                        ad, inner_idx, inner_p)
            for v in variants:
                probs[v][attr][seed] = out[v]
            log(f'nested学習 {attr} seed{seed} 完了')
        del ad, X
        gc.collect()
    return probs, diag, cond_th, pcand_fold, ids, labels


def select_cond_th(ad, inner_idx, inner_p):
    """チャンク群ごとの経路ゲート閾値を内側OOFで選ぶ（事前固定格子）。"""
    best = {}  # (name,i) -> (p, group, label)
    for k, idx in enumerate(inner_idx):
        name, i, _g, c, _bh = ad.entries[idx]
        group = 1 if c['n_chunks'] == 1 else 2
        cur = best.get((name, i))
        if cur is None or inner_p[k] > cur[0]:
            best[(name, i)] = (float(inner_p[k]), group, c['label'])
    ths = {}
    for group in (1, 2):
        rows = [(p, UTIL[lab]) for p, g, lab in best.values() if g == group]
        scored = [(sum(u for p, u in rows if p > th), th)
                  for th in (0.55, 0.65, 0.75, 0.85)]
        # 効用最大、同点は高いth
        ths[group] = max(scored)[1]
    return ths


# ---------- 評価（ゲート一般化版partial DP） ----------
def partial_dp_general(items, path_probs, atom_probs, gate_fn, bonus,
                       chunk_outs_map):
    """bundle_partial_probe.partial_dp_outs の一般化。
    gate_fn(cand, p)->bool を通過した経路の中で最大pを選ぶ。
    原子DP値は logit(atom_p)（擬似確率でEUも表現できる）。"""
    outs = {}
    for i, it in items.items():
        cands = [c for c in it['pcands']
                 if cand_ok(c, guard_allkana=True)
                 and gate_fn(c, path_probs.get(id(c), 0.0))]
        best = max(cands, key=lambda c: path_probs.get(id(c), 0.0),
                   default=None)
        if best is None:
            outs[i] = chunk_outs_map[i]
            continue
        dcs = best['dchunks']
        atom_p = []
        for dc in dcs:
            atom = it['atom_by_key'].get(
                (dc['s'], dc['e'], nfkc(dc['t_surf'])))
            atom_p.append(atom_probs.get(id(atom), 0.5)
                          if atom is not None else 0.5)
        states = {False: (0.0, ())}
        for idx, p in enumerate(atom_p):
            new_states = {}
            for prev_taken, (val, taken) in states.items():
                cur = new_states.get(False)
                if cur is None or val > cur[0]:
                    new_states[False] = (val, taken)
                v = val + logit(p) + (bonus if prev_taken else 0.0)
                cur = new_states.get(True)
                if cur is None or v > cur[0]:
                    new_states[True] = (v, taken + (idx,))
            states = new_states
        _, taken = max(states.values(), key=lambda x: x[0])
        if not taken:
            outs[i] = chunk_outs_map[i]
            continue
        taken = list(taken)
        applied = apply_replacements(
            it, [(dcs[k]['s'], dcs[k]['e'], dcs[k]['t_surf'])
                 for k in taken])
        while applied is not None and is_allkana_result(it, applied) \
                and taken:
            drop = min(taken, key=lambda k: atom_p[k])
            taken.remove(drop)
            applied = apply_replacements(
                it, [(dcs[k]['s'], dcs[k]['e'], dcs[k]['t_surf'])
                     for k in taken]) if taken else None
        outs[i] = applied if (taken and applied is not None) \
            else chunk_outs_map[i]
    return outs


def evaluate_general(data, probs_by_attr, whole, seeds, chunk_th, gate_fn):
    """gate_fn(seed, cand, p)->bool。ov.evaluate と同じ集計。"""
    dp_outs = {}
    for name in ('big', 'mp'):
        for seed in seeds:
            chunk_outs, _ = boundary_outs(
                data[name], probs_by_attr['cands'][seed], chunk_th)
            dp_outs[(seed, name)] = partial_dp_general(
                data[name], probs_by_attr['pcands'][seed],
                probs_by_attr['atoms'][seed],
                lambda c, p, s=seed: gate_fn(s, c, p),
                bonus=0.5, chunk_outs_map=chunk_outs)
    res = {}
    for part in ('bigDP', 'mpDP'):
        name = 'mp' if part.startswith('mp') else 'big'
        res[part] = [sentence_metrics(name, data[name], dp_outs[(seed, name)])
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


def print_variant(label, note, res):
    for part in ('bigDP', 'mpDP', '切替'):
        ms = res[part]
        extra = f' 対両側{ov.mr(ms, "both")}/126' if part == 'mpDP' else ''
        print(f'[{label}] {note} {part:<6} exact{ov.mr(ms, "exact")} '
              f'高い{ov.mr(ms, "high")} かな{ov.mr(ms, "allkana")} '
              f'直{ov.mr(ms, "fix")}/壊{ov.mr(ms, "brk")} '
              f'重{ov.mr(ms, "weighted")}{extra}', flush=True)


def gate_admission_diag(data, probs_pcands, gate_fn, label):
    """経路ゲート通過候補と、文ごと最大p通過経路のラベル内訳（1seed）。"""
    for name in ('big', 'mp'):
        passed = collections.Counter()
        best_lab = collections.Counter()
        for it in data[name].values():
            cands = [c for c in it['pcands']
                     if cand_ok(c, guard_allkana=True)
                     and gate_fn(c, probs_pcands.get(id(c), 0.0))]
            for c in cands:
                passed[c['label']] += 1
            if cands:
                best = max(cands,
                           key=lambda c: probs_pcands.get(id(c), 0.0))
                best_lab[best['label']] += 1
        print(f'  ゲート通過[{label}] {name} 候補 直{passed[1]}/壊{passed[0]}/'
              f'中{passed[-1]} 文ごと最良 直{best_lab[1]}/壊{best_lab[0]}/'
              f'中{best_lab[-1]}')


def calib_table(labels, probs, seed):
    """生pビンごとの経験的 直し/(直し+壊し)（診断）。"""
    bins = [0.0, 0.1, 0.3, 0.5, 0.65, 0.75, 0.85, 0.95, 1.0001]
    for attr in ATTRS:
        p = probs['base'][attr][seed]
        y = labels[attr]
        rows = []
        for lo, hi in zip(bins, bins[1:]):
            m = (p >= lo) & (p < hi)
            fix = int(((y == 1) & m).sum())
            brk = int(((y == 0) & m).sum())
            neu = int(((y == -1) & m).sum())
            if fix + brk:
                rows.append(f'[{lo:.2f},{hi:.2f}) 直{fix}/壊{brk}/中{neu} '
                            f'直率{fix / (fix + brk):.2f}')
        print(f'  較正表[{attr}] seed{seed} ' + ' | '.join(rows))


def run(seeds):
    print(f'seeds={seeds} 実験B 較正・条件付き閾値（変種は事前固定）')
    data = load_data()
    prepare_items(data)
    f_base, _ = build_phi(data, 'base')
    w_margin = train_oof(data, 'base', f_dim=f_base, margin_c=0.2)
    for items in data.values():
        for it in items.values():
            it['_margin_off'] = phi_offset(it, 'base', w_margin[it['_fold']])
    apply_custom_offset(data, lambda it: it['_margin_off'])
    ov2.build_candidates(data)
    # 束は原子生成後は不要。メモリ対策で解放する（評価は使わない）。
    for items in data.values():
        for it in items.values():
            it.pop('bundles', None)
    gc.collect()
    log('候補構築完了')
    whole = whole_outs_coef(data, -0.30)
    ov2.whole_metrics(data, whole, 'base margin0.2')
    ov.oracle_diag(data, '通常候補')

    probs, diag, cond_th, pcand_fold, ids, labels = nested_probs(data, seeds)

    print('== 較正診断（内側fold学習、外側fold/seed平均）')
    for attr in ATTRS:
        for kind, label in (('platt_rawth75', 'Platt q=0.75→生p'),
                            ('iso_rawth75', 'iso q>0.75→生p'),
                            ('eu_rawth0', 'EU>0→生p')):
            vals = [v for v in diag[f'{attr}_{kind}'] if v is not None]
            if vals:
                print(f'  {attr} {label}: 平均{np.mean(vals):.3f} '
                      f'範囲{min(vals):.3f}-{max(vals):.3f} '
                      f'({len(vals)}/{len(diag[f"{attr}_{kind}"])}fold)')
            else:
                print(f'  {attr} {label}: 到達なし')
    for seed in seeds:
        print(f'  cond_nested選択th seed{seed}: ' +
              ' '.join(f'fold{f} 1chunk={cond_th[seed][f][1]} '
                       f'2+chunk={cond_th[seed][f][2]}'
                       for f in range(5)))
    calib_table(labels, probs, seeds[0])

    def mix(cands_v, pcands_v, atoms_v):
        """配列保持の確率を評価用dictへ（変種ごとに作って解放する）。"""
        spec = {'cands': cands_v, 'pcands': pcands_v, 'atoms': atoms_v}
        return {attr: {seed: dict(zip(ids[attr],
                                      probs[spec[attr]][attr][seed]))
                       for seed in seeds}
                for attr in ATTRS}

    gate75 = lambda seed, c, p: p > TH
    gate50 = lambda seed, c, p: p > 0.5
    gate_cond = lambda seed, c, p: p > (0.75 if c['n_chunks'] == 1
                                        else 0.65)
    gate_nested = lambda seed, c, p: p > cond_th[seed][
        pcand_fold[seed][id(c)]][1 if c['n_chunks'] == 1 else 2]
    variants = [
        ('base', 'p>0.75', ('base', 'base', 'base'), TH, gate75),
        ('platt75', 'q>0.75', ('platt', 'platt', 'platt'), TH, gate75),
        ('iso75', 'q>0.75', ('iso', 'iso', 'iso'), TH, gate75),
        ('eu_gate', 'EU>0', ('eu', 'eu', 'eu'), 0.5, gate50),
        ('cond_chunk', '経路th1:0.75/2+:0.65',
         ('base', 'base', 'base'), TH, gate_cond),
        ('cond_nested', '経路th内側選択',
         ('base', 'base', 'base'), TH, gate_nested),
        ('atom_eu_dp', 'p>0.75/原子DP=EU',
         ('base', 'base', 'eu'), TH, gate75),
        ('platt_cond', 'q経路th1:0.75/2+:0.65',
         ('platt', 'platt', 'platt'), TH, gate_cond),
    ]
    results = {}
    for label, note, spec, chunk_th, gate_fn in variants:
        probs_by_attr = mix(*spec)
        results[label] = evaluate_general(
            data, probs_by_attr, whole, seeds, chunk_th, gate_fn)
        print_variant(label, note, results[label])
        gate_admission_diag(
            data, probs_by_attr['pcands'][seeds[0]],
            lambda c, p, s=seeds[0], g=gate_fn: g(s, c, p), label)
        del probs_by_attr
        gc.collect()
        log(f'評価 {label} 完了')

    # base再現の自己検証: 既存 ov.evaluate と一致すること
    ref = ov.evaluate(data, mix('base', 'base', 'base'), whole, seeds)
    for part in ('bigDP', 'mpDP', '切替'):
        for a, b in zip(results['base'][part], ref[part]):
            for k in ('exact', 'high', 'allkana', 'fix', 'brk', 'weighted'):
                assert a[k] == b[k], (part, k, a, b)
    print('  自己検証: base が既存 evaluate と完全一致')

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
