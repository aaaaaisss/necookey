#!/usr/bin/env python3
"""neu025_atoms の独立fold確認 + E2-auxをchunk判別器へ（影評価）。

既定挙動は変えない。報告用80対は使わない。個人ログは使わない。
再推論なし（Exner latfbキャッシュ再利用）。基盤は
intr_neutral_shadow と同一（出典+内在素性、3判別器
cands/pcands/atoms、wlogreg、big+mp合算学習、原子DPボーナス0.5・
全部かなガード、文脈切替 big=DP / mp=先生文全体coef-0.30）。

背景: intr_neu025_atoms（atomsのみ中立を重み0.25の負例として学習）は
seed0-2 の事後選択で切替 重み付き80-84（base75.0/base_intr73.3平均）と
有望だったが、選択バイアスが疑われる。本スクリプトは選択に使っていない
fold seed 10-14（5seed）で事前固定のまま再測する。閾値は p>0.75 のみ
（事前固定、掃引なし）。なお項目自体は同一データであり、独立なのは
fold割当のみ。margin offset は従来どおり seed0 fold のOOFで固定
（判別器foldとは独立に既存条件を維持）。

foldのグループ性: AttrData.folds は fold_of(dataset, group, seed) で、
group は mp では pair_id、big では項目id。同一項目・同一対の候補は
決して train/test に割れない（既にitem/pair-group split）。
追加の厳格化として、big は同一読み（reading）を同一foldに寄せる
reading-group split でも base_intr / intr_neu025_atoms を測る
（mp は pair のまま）。bigに family 欄は無い。

比較案（seed10-14、p>0.75固定）:
- base / base_intr: 対照。
- intr_neu025_atoms: atomsのみ中立罰則0.25（本命の独立確認）。
- intr_neu05_atoms: 用量対照0.5。
- intr_cands_e2aux: chunk(cands)判別器にE2-auxのみ（帰属分離）。
- intr_neu025_atoms+cands_e2aux: 本命+chunk E2-aux の組合せ。

E2-aux（distill_e0e2_shadow の定義をchunkへ移植）:
中立候補のうち先生（margin offset経路、coef PRIMARY=-0.157）が
候補表記 t_surf を支持すれば補助ラベル1、古典表記 c_surf を支持
すれば0、どちらでもなければ学習除外。支持判定は先生経路の該当
読み区間表記との一致を主とし、区間が先生経路境界と合わない場合は
先生文全体への部分文字列一致（片方のみ含まれる場合）で判定する
（distill版の原子支持判定と同型）。補助行の重みは distill版と同一
意味論: extra_w へ0.5倍し、壊し2倍のクラス重みは補助負例にも掛かる
（実効: 補助正例0.5 / 補助負例1.0、extra_w込み）。直し1・壊し2は不変。
素性は base_intr のまま変更しない（先生由来値を素性へ追加しない。
既存素性中の先生スコア差等は従来条件として全案共通）。
extra_w は intr_neutral と同方式（cands: 同一文で重なる同ラベル数
1/sqrt）だが、auxでは実効ラベル（補助ラベル込み）で数える
（distill版が実効ラベルで数えるのと同型）。

評価: big/mp それぞれ chunk形式（boundary_outs）と DP形式、
文脈切替。exact/高い/全部かな/直し/壊し/重み付き（直し-2*壊し）、
mp対両側/126。seed平均と範囲、seed対応の対差分を出す。
"""
import collections
import hashlib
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
from intr_neutral_shadow import cv_probs as intr_cv_probs
from multi_teacher_shadow import PRIMARY
from source_free_signal_shadow import ATTRS, INTR_FN, AttrData
from teacher_bundle_shadow import apply_custom_offset, whole_outs_coef
from teacher_score_probe import build_phi, phi_offset, prepare_items, train_oof
from ev2 import nfkc

T0 = time.time()
SEEDS = tuple(range(10, 15))  # 選択に未使用のfold seed（事前固定）
TH = 0.75                     # 事前固定。掃引しない


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


# ---------- 学習（intr_neutral の一般化と同一式・クラス重みを明示） ----------
def train_gen(X, y, class_w, extra_w, l2=1.0, iters=300, lr=0.5):
    X = np.asarray(X, dtype=float)
    y = np.asarray(y, dtype=float)
    sw = np.asarray(class_w, dtype=float) * np.asarray(extra_w, dtype=float)
    mu, sd = X.mean(0), X.std(0) + 1e-9
    Xs = (X - mu) / sd
    w = np.zeros(X.shape[1])
    b = 0.0
    for _ in range(iters):
        p = 1 / (1 + np.exp(-(Xs @ w + b)))
        g = (p - y) * sw
        w -= lr * (Xs.T @ g / sw.sum() + l2 * w / len(y))
        b -= lr * g.sum() / sw.sum()
    return w, b, mu, sd


def extra_weights(attr_data, train_idx, eff_label):
    """intr_neutral.extra_weights と同方式。eff_label は全候補分の
    実効ラベル（plain/neu では元の 1/0/-1、aux では補助込み 1/0）。"""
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
                    if eff_label[train_idx[b]] == eff_label[train_idx[a]] \
                            and ca['ci'] < cb['cj'] and cb['ci'] < ca['cj']:
                        overlap += 1
                extra[a] = 1.0 / math.sqrt(max(overlap, 1))
        return extra
    counts = collections.Counter(
        (attr_data.entries[idx][0], attr_data.entries[idx][1],
         eff_label[idx]) for idx in train_idx)
    return np.array([
        1.0 / math.sqrt(counts[(attr_data.entries[idx][0],
                                attr_data.entries[idx][1],
                                eff_label[idx])])
        for idx in train_idx])


def cv_probs_gen(attr_data, matrix_config, intr_names, seed, mode,
                 support=None, fold_arr=None):
    """mode: ('plain',) / ('neu', neu_w) / ('aux',)。
    support は aux 時のみ全候補分の先生支持 (+1/0/-1)。
    fold_arr を渡すと AttrData.folds(seed) の代わりに使う。"""
    X, _ = attr_data.matrix(matrix_config, intr_names)
    X = X.astype(float)
    y0 = attr_data.y
    if fold_arr is None:
        fold_arr = attr_data.folds(seed)
    # 実効ラベル・クラス重み・学習対象マスク（全候補分）
    if mode[0] == 'plain':
        eff = y0.copy()
        y = np.where(y0 == 1, 1.0, 0.0)
        class_w = np.where(y0 == 1, 1.0, 2.0)
        usable = y0 >= 0
    elif mode[0] == 'neu':
        eff = y0.copy()  # extra_w の数え方は元ラベル（intr_neutralと同一）
        y = np.where(y0 == 1, 1.0, 0.0)
        class_w = np.where(y0 == 1, 1.0,
                           np.where(y0 == 0, 2.0, mode[1]))
        usable = np.ones(len(y0), dtype=bool)
    elif mode[0] == 'aux':
        assert support is not None
        eff = np.where(y0 >= 0, y0, np.where(support == 1, 1.0, 0.0))
        y = eff.copy()
        # distill版意味論: 補助行は extra_w へ0.5倍、壊し2倍は実効ラベルで
        class_w = np.where(y == 1, 1.0, 2.0) * \
            np.where(y0 < 0, 0.5, 1.0)
        usable = (y0 >= 0) | (support != 0)
    else:
        raise ValueError(mode)
    probs = {}
    for fold in range(5):
        train_idx = np.where((fold_arr != fold) & usable)[0]
        test_idx = np.where(fold_arr == fold)[0]
        extra = extra_weights(attr_data, train_idx, eff)
        w, b, mu, sd = train_gen(X[train_idx], y[train_idx],
                                 class_w[train_idx], extra)
        p = 1 / (1 + np.exp(-(((X[test_idx] - mu) / sd) @ w + b)))
        for idx, pi in zip(test_idx, p):
            probs[id(attr_data.entries[idx][3])] = float(pi)
    return probs


# ---------- chunk候補への先生支持（E2-aux移植） ----------
def teacher_support_cands(data, attr_data):
    """cands全候補分の先生支持 +1/0/-1 を entries 順に返す。"""
    support = np.zeros(len(attr_data.entries), dtype=int)
    for idx, (name, i, _group, ch, _bh) in enumerate(attr_data.entries):
        it = data[name][i]
        tpath = it['teacher_paths'][PRIMARY]
        teacher = it['teachers'][PRIMARY]
        parts = [surf for s, e, surf in tpath
                 if ch['s'] <= s and e <= ch['e']]
        covered = sum(e - s for s, e, _ in tpath
                      if ch['s'] <= s and e <= ch['e'])
        span = ''.join(parts) if covered == ch['e'] - ch['s'] else None
        if span is not None and nfkc(span) == nfkc(ch['t_surf']):
            support[idx] = 1
        elif span is not None and nfkc(span) == nfkc(ch['c_surf']):
            support[idx] = -1
        elif ch['t_surf'] and ch['t_surf'] in teacher \
                and not (ch['c_surf'] and ch['c_surf'] in teacher):
            support[idx] = 1
        elif ch['c_surf'] and ch['c_surf'] in teacher \
                and not (ch['t_surf'] and ch['t_surf'] in teacher):
            support[idx] = -1
    return support


# ---------- reading-group fold（追加の厳格化） ----------
def reading_group_folds(data, attr_data, seed):
    """big: 同一読みを同一fold。mp: pair（既存group）のまま。"""
    out = []
    for name, i, group, _c, _bh in attr_data.entries:
        key = group if name == 'mp' else data[name][i]['row']['reading']
        h = hashlib.md5(f'{seed}:{name}:reading:{key}'.encode()).hexdigest()
        out.append(int(h[:8], 16) % 5)
    return np.array(out)


# ---------- 評価 ----------
def evaluate_variant(data, probs_by_attr, whole, seeds=SEEDS):
    """{part: [seed別metrics]}。part=bigChunk/mpChunk/bigDP/mpDP/切替。"""
    chunk_outs, dp_outs = {}, {}
    for name in ('big', 'mp'):
        for seed in seeds:
            outs, _ = boundary_outs(data[name],
                                    probs_by_attr['cands'][seed], TH)
            chunk_outs[(seed, name)] = outs
            outs, _ = partial_dp_outs(
                data[name], probs_by_attr['pcands'][seed],
                probs_by_attr['atoms'][seed], TH, bonus=0.5,
                chunk_outs_map=chunk_outs[(seed, name)])
            dp_outs[(seed, name)] = outs
    res = {}
    for part, src in (('bigChunk', chunk_outs), ('mpChunk', chunk_outs),
                      ('bigDP', dp_outs), ('mpDP', dp_outs)):
        name = part[:2] if part.startswith('mp') else 'big'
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


def mr(ms, key):
    vals = [m[key] for m in ms]
    return f'{np.mean(vals):.1f}({min(vals)}-{max(vals)})'


def print_variant(label, res):
    for part in ('bigChunk', 'mpChunk', 'bigDP', 'mpDP', '切替'):
        ms = res[part]
        extra = f' 対両側{mr(ms, "both")}/126' if part.startswith('mp') \
            else ''
        print(f'[{label}] p>{TH} {part:<8} exact{mr(ms, "exact")} '
              f'高い{mr(ms, "high")} かな{mr(ms, "allkana")} '
              f'直{mr(ms, "fix")}/壊{mr(ms, "brk")} '
              f'重{mr(ms, "weighted")}{extra}', flush=True)


def print_paired(results, a, b):
    """a-b の seed対応差分（切替とbigDP、exact/高い/壊し/重み付き）。"""
    for part in ('切替', 'bigDP', 'bigChunk'):
        diffs = []
        for ma, mb in zip(results[a][part], results[b][part]):
            diffs.append('/'.join(f'{ma[k] - mb[k]:+d}' for k in
                                  ('exact', 'high', 'brk', 'weighted')))
        mean = {k: np.mean([ma[k] - mb[k] for ma, mb in
                            zip(results[a][part], results[b][part])])
                for k in ('exact', 'high', 'brk', 'weighted')}
        print(f'  対差分 {a} - {b} {part}: 平均 exact{mean["exact"]:+.1f} '
              f'高い{mean["high"]:+.1f} 壊{mean["brk"]:+.1f} '
              f'重{mean["weighted"]:+.1f} | seed別(exact/高い/壊/重) '
              + ' '.join(diffs))


def run():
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
        groups = {(e[0], e[2]) for e in ad.entries}
        print(f'  {attr} 候補{len(ad.entries)} 直し{lab[1]}/壊し{lab[0]}/'
              f'中立{lab[-1]}（中立{lab[-1] / len(ad.entries):.1%}） '
              f'foldグループ数{len(groups)}（mp=pair, big=項目id）')
    readings = [it['row']['reading'] for it in data['big'].values()]
    print(f'  big項目{len(readings)} 異なる読み{len(set(readings))} '
          f'（reading-group厳格化の効き具合）')

    support = teacher_support_cands(data, attr_data['cands'])
    neu = attr_data['cands'].y < 0
    sup_neu = collections.Counter(int(v) for v in support[neu])
    sup_all = collections.Counter(
        (int(y), int(s)) for y, s in zip(attr_data['cands'].y, support))
    print(f'  cands先生支持×ラベル: '
          + ' '.join(f'label{l}/sup{s}:{sup_all[(l, s)]}'
                     for l in (1, 0, -1) for s in (1, 0, -1)))
    print(f'  中立cands{int(neu.sum())}中 aux対象 支持+1:{sup_neu[1]} '
          f'支持-1:{sup_neu[-1]} 支持なし(除外):{sup_neu[0]}')

    # 機械の等価性検証: plain が intr_neutral.cv_probs と一致するか
    ref = intr_cv_probs(attr_data['cands'], 'base_intr',
                        intr_names['cands'], SEEDS[0], 2.0, None)
    mine = cv_probs_gen(attr_data['cands'], 'base_intr',
                        intr_names['cands'], SEEDS[0], ('plain',))
    maxdiff = max(abs(ref[k] - mine[k]) for k in ref)
    print(f'  等価性検証 cands/base_intr seed{SEEDS[0]} plain vs '
          f'intr_neutral.cv_probs: max|dp|={maxdiff:.2e}')
    assert maxdiff < 1e-9

    # 学習は (attr, matrix, mode, fold方式) で重複排除
    probs_cache = {}

    def probs_for(attr, matrix_config, mode, fold_mode='group'):
        key = (attr, matrix_config, mode, fold_mode)
        if key not in probs_cache:
            probs_cache[key] = {}
            for seed in SEEDS:
                fold_arr = reading_group_folds(data, attr_data[attr], seed) \
                    if fold_mode == 'reading' else None
                probs_cache[key][seed] = cv_probs_gen(
                    attr_data[attr], matrix_config, intr_names[attr], seed,
                    mode,
                    support=support if mode[0] == 'aux' else None,
                    fold_arr=fold_arr)
            log(f'判別器学習 {attr} matrix={matrix_config} mode={mode} '
                f'fold={fold_mode} 完了')
        return probs_cache[key]

    plain, neu025, neu05, aux = ('plain',), ('neu', 0.25), ('neu', 0.5), \
        ('aux',)
    variants = [
        ('base', {a: ('base', plain) for a in ATTRS}),
        ('base_intr', {a: ('base_intr', plain) for a in ATTRS}),
        ('intr_neu025_atoms',
         {'cands': ('base_intr', plain), 'pcands': ('base_intr', plain),
          'atoms': ('base_intr', neu025)}),
        ('intr_neu05_atoms',
         {'cands': ('base_intr', plain), 'pcands': ('base_intr', plain),
          'atoms': ('base_intr', neu05)}),
        ('intr_cands_e2aux',
         {'cands': ('base_intr', aux), 'pcands': ('base_intr', plain),
          'atoms': ('base_intr', plain)}),
        ('intr_neu025_atoms+cands_e2aux',
         {'cands': ('base_intr', aux), 'pcands': ('base_intr', plain),
          'atoms': ('base_intr', neu025)}),
    ]
    results = {}
    for label, spec in variants:
        probs_by_attr = {attr: probs_for(attr, *spec[attr])
                         for attr in ATTRS}
        results[label] = evaluate_variant(data, probs_by_attr, whole)
        print_variant(label, results[label])
        log(f'評価 {label} 完了')

    print('\n== seed対応対差分（seed10-14、p>0.75）')
    for a, b in (('intr_neu025_atoms', 'base_intr'),
                 ('intr_neu025_atoms', 'base'),
                 ('intr_neu05_atoms', 'intr_neu025_atoms'),
                 ('intr_cands_e2aux', 'base_intr'),
                 ('intr_neu025_atoms+cands_e2aux', 'intr_neu025_atoms')):
        print_paired(results, a, b)

    print('\n== reading-group split（big同一読み同一fold、mp=pair、'
          'seed10-14、p>0.75）')
    rg_results = {}
    for label, spec in variants[1:3]:  # base_intr / intr_neu025_atoms
        probs_by_attr = {attr: probs_for(attr, *spec[attr],
                                         fold_mode='reading')
                         for attr in ATTRS}
        rg_results[label] = evaluate_variant(data, probs_by_attr, whole)
        print_variant(label + ' [reading-group]', rg_results[label])
    print_paired(rg_results, 'intr_neu025_atoms', 'base_intr')
    log('完了')


if __name__ == '__main__':
    run()
