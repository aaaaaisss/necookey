#!/usr/bin/env python3
"""中立候補への部分クレジット学習の影評価（2026-12-28）。

既定挙動は変えない。報告用80対は使わない。個人ログは使わない。
再推論なし（Exner latfbキャッシュ再利用）。ベースは現行最良級
teacher_bundle_shadow の統合条件:
マージンoffset(c=0.2,OOF) + チャンク判別器 + 経路ゲート判別器
+ 原子判別器の経路部分採用DP(ボーナス0.5・全部かなガード)
+ 文脈切替(big=DP / mp=先生文全体coef-0.30)。
判別器は全て wlogreg 系、5-fold CV x 3seed、big+mp合算学習、
閾値 p>0.75 / p>0.5 事前固定。

背景: 束判別器は中立束が多数派で不発だった。現行ラベルは単独適用の
lenient判定変化（直し=1/壊し=0/中立は学習除外）で、「途中まで直す」
候補（複数誤りのうち一部だけ直す）は中立として捨てられる。
高い誤りは複数区間同時修正が要るものが多く、この信号が欠けている
可能性がある。

部分クレジットの定義（事前固定）:
誤り量 E(s) = 正解表記との差分opcodeのうち lenient免除
（ひらがな化一致・どちらかが全部かな）でないものの文字量
max(len(a),len(b)) の合計（exp代替の最小値）。E=0 <=> lenient一致。
単に悪いチャンク数で数えると隣接誤りが1 opcodeに融合して途中修正が
見えない（原子の中立53,555件中、悪いチャンク数が減るのは125件のみ）
ため、文字量で測る。かな化による救済は免除としてEが減る。
候補適用で dE = E(base)-E(applied)、進捗率 r = dE/max(E(base),1)。

比較案（直しy=1・壊しy=0 は全案共通。クラス重みは 2-y で
直し1/壊し2 の既存重みを一般化。同一文・同クラス候補数で
1/sqrt(n) に落とす既存の重なり重みも、クラスを
直し/壊し/中立-進捗/中立-横ばい/中立-悪化 に分けて踏襲）:
- base: 中立は全て除外（現行の再現）。
- prog_frac: 古典が誤りの中立のうち dE>0（途中まで直す）だけを
  y=clip(r,0,1)（直した誤り量の割合そのまま）で追加。
- prog_comp: 同じ対象を y=0.5+0.5*clip(r,0,1) で追加。
  部品としては正しい候補なので、文全体が直らなくても
  採用価値は0.5超という成分セマンティクス（主案）。
- full_sym: 古典が誤りの中立を全て追加。
  y=clip(0.5+0.5*clip(r,-1,1),0,1)（横ばい0.5・悪化は0.5未満）、
  中立の学習重みは0.5倍（直し/壊しより効用が小さいため）。
  感度として重み1.0倍（full_sym1）も併記。
古典が lenient一致している文の中立（表記・かな化の変更）は
全案で除外する。表記の好みは誤りではなく学習の仕事であり、
exact喪失を罰する信号と混ぜないため（件数は診断で出す）。

適用先: チャンク/経路ゲート/原子の3判別器へ同時適用した統合結果を
主比較とし、主案 prog_comp は1判別器ずつの帰属分離も出す。
束判別器（束優先ハイブリッド）にも同じクレジットを入れて、
中立多数が束不発の原因だったかを診断する。

クレジットは学習fold内の候補にだけ使う（fold分割は既存どおり
文/対単位）。テスト側候補のクレジットは診断集計にのみ使う。
"""
import collections
import difflib
import math
import os
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from boundary_free_shadow import boundary_outs, load_data
from bundle_partial_probe import (build_bundles, build_pcands_with_chunks,
                                  bundle_outs, evaluate_variant,
                                  partial_dp_outs)
from chunk_diff_shadow import fold_of, sentence_metrics
from constrained_viterbi_shadow import (build_base,
                                       build_neighborhood_candidates)
from lattice_teacher_shadow import is_exact, is_high, is_lenient
from path_unit_shadow import cand_ok, fmt_rng
from s9_discriminator import predict
from teacher_bundle_shadow import apply_custom_offset, whole_outs_coef
from teacher_score_probe import build_phi, phi_offset, prepare_items, train_oof
from ev2 import KANA, hira, nfkc

T0 = time.time()
CONFIGS = ('base', 'prog_frac', 'prog_comp', 'full_sym', 'full_sym1')


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


# ---------- 誤り量とクレジット ----------
def err_mag(s, exp):
    c = re.sub(r'\s', '', nfkc(s))
    best = None
    for gold in exp:
        g = re.sub(r'\s', '', nfkc(gold))
        mag = 0
        for op, i1, i2, j1, j2 in difflib.SequenceMatcher(
                None, c, g, autojunk=False).get_opcodes():
            if op == 'equal':
                continue
            a, b = c[i1:i2], g[j1:j2]
            if hira(a) == hira(b):
                continue
            if (a and KANA.match(a)) or (b and KANA.match(b)):
                continue
            mag += max(len(a), len(b))
        if best is None or mag < best:
            best = mag
    return best


def applied_chunk(it, ch):
    return ''.join([e[2] for e in it['classical'][:ch['ci']]]
                   + [ch['t_surf']]
                   + [e[2] for e in it['classical'][ch['cj']:]])


def annotate_credit(data):
    """各候補に _dE/_Eb/_base_ok を付ける。内訳も出す。"""
    for attr in ('cands', 'pcands', 'atoms', 'bundles'):
        for name, items in data.items():
            cnt = collections.Counter()
            for it in items.values():
                exp = it['row']['exp']
                base_ok = is_lenient(it['base'], exp)
                base_high = is_high(it['base'], exp, it['pool']['rank'])
                eb = err_mag(it['base'], exp)
                cache = it.setdefault('_err_cache', {})
                for c in it[attr]:
                    surf = applied_chunk(it, c) if attr == 'cands' \
                        else c['surf']
                    if surf not in cache:
                        cache[surf] = err_mag(surf, exp)
                    c['_dE'] = eb - cache[surf]
                    c['_Eb'] = eb
                    c['_base_ok'] = base_ok
                    cnt[('label', c['label'])] += 1
                    if c['label'] == -1 and not base_ok:
                        cnt['neu_wrong'] += 1
                        cnt[('neu_wrong_dE', (c['_dE'] > 0)
                             - (c['_dE'] < 0))] += 1
                        if base_high:
                            cnt['neu_high'] += 1
                            cnt[('neu_high_dE', (c['_dE'] > 0)
                                 - (c['_dE'] < 0))] += 1
                    elif c['label'] == -1:
                        cnt['neu_ok'] += 1
                        cnt[('neu_ok_exact_delta',
                             int(is_exact(surf, exp))
                             - int(is_exact(it['base'], exp)))] += 1
            log(f'{attr} {name} ' + ' '.join(
                f'{k}={v}' for k, v in sorted(cnt.items(), key=str)))


def credit_of(c, config):
    """(y, 重み倍率, クラスbucket) または None（学習除外）。"""
    if c['label'] == 1:
        return 1.0, 1.0, 'fix'
    if c['label'] == 0:
        return 0.0, 1.0, 'brk'
    if config == 'base' or c['_base_ok']:
        return None
    r = c['_dE'] / max(c['_Eb'], 1)
    if config in ('prog_frac', 'prog_comp'):
        if c['_dE'] <= 0:
            return None
        rc = min(max(r, 0.0), 1.0)
        y = rc if config == 'prog_frac' else 0.5 + 0.5 * rc
        return y, 1.0, 'neu_prog'
    # full_sym / full_sym1
    rc = min(max(r, -1.0), 1.0)
    y = min(max(0.5 + 0.5 * rc, 0.0), 1.0)
    bucket = 'neu_prog' if c['_dE'] > 0 else \
        'neu_lat' if c['_dE'] == 0 else 'neu_worse'
    return y, (0.5 if config == 'full_sym' else 1.0), bucket


# ---------- 判別器（soft label版 wlogreg） ----------
def train_soft_logreg(X, y, extra_w, l2=1.0, iters=300, lr=0.5):
    """constrained_viterbi_shadow.train_weighted_logreg の一般化。

    クラス重み where(y==1,1,2) を 2-y に置き換えただけで、
    y が 0/1 のときは既存と同一。"""
    mu, sd = X.mean(0), X.std(0) + 1e-9
    Xs = (X - mu) / sd
    w = np.zeros(X.shape[1])
    b = 0.0
    sw = (2.0 - y) * extra_w
    for _ in range(iters):
        p = 1 / (1 + np.exp(-(Xs @ w + b)))
        g = (p - y) * sw
        w -= lr * (Xs.T @ g / sw.sum() + l2 * w / len(y))
        b -= lr * g.sum() / sw.sum()
    return w, b, mu, sd


def cv_probs_credit(data, seed, attr, config):
    """attr の判別器を config のクレジットで CV 学習し OOF 確率を返す。

    重なり重みは既存方式を踏襲: cands は重なる同クラス候補数、
    他は同一文・同クラス候補数で 1/sqrt(n)。pcands は経路ゲートと
    同じく全部かな候補を学習・予測対象から外す。"""
    entries = []
    for name, items in data.items():
        for i, it in items.items():
            group = it['row'].get('pair', i)
            for c in it[attr]:
                if attr == 'pcands' and not cand_ok(c, guard_allkana=True):
                    continue
                entries.append((name, i, group, c))
    probs = {}
    for fold in range(5):
        train = []
        for e in entries:
            if fold_of(e[0], e[2], seed) == fold:
                continue
            cr = credit_of(e[3], config)
            if cr is not None:
                train.append((e, cr))
        test = [e for e in entries if fold_of(e[0], e[2], seed) == fold]
        if not train or not test:
            continue
        if attr == 'cands':
            by_item = collections.defaultdict(list)
            for idx, (e, cr) in enumerate(train):
                by_item[(e[0], e[1])].append(idx)
            extra = np.ones(len(train))
            for idxs in by_item.values():
                for a in idxs:
                    ca, ba = train[a][0][3], train[a][1][2]
                    overlap = sum(
                        1 for b in idxs
                        if train[b][1][2] == ba
                        and ca['ci'] < train[b][0][3]['cj']
                        and train[b][0][3]['ci'] < ca['cj'])
                    extra[a] = 1.0 / math.sqrt(max(overlap, 1))
        else:
            counts = collections.Counter(
                (e[0], e[1], cr[2]) for e, cr in train)
            extra = np.array([
                1.0 / math.sqrt(counts[(e[0], e[1], cr[2])])
                for e, cr in train])
        extra = extra * np.array([cr[1] for _, cr in train])
        X = np.array([e[3]['feats'] for e, _ in train], dtype=float)
        y = np.array([cr[0] for _, cr in train], dtype=float)
        model = train_soft_logreg(X, y, extra)
        Xt = np.array([e[3]['feats'] for e in test], dtype=float)
        for e, p in zip(test, predict(model, Xt)):
            probs[id(e[3])] = float(p)
    return probs


# ---------- 評価 ----------
def switch_summary(data, results, whole, label):
    """文脈切替（big=方式 / mp=先生文全体coef-0.30）の合算。"""
    for th in (0.75, 0.5):
        agg = []
        for seed in range(3):
            tot = collections.Counter()
            for name in ('big', 'mp'):
                outs = whole[name] if name == 'mp' \
                    else results[(seed, th, name)]
                m = sentence_metrics(name, data[name], outs)
                for k in ('exact', 'err', 'high', 'allkana', 'fix', 'brk',
                          'weighted', 'rescued', 'newhigh'):
                    tot[k] += m[k]
                tot['both'] = m['both'] if name == 'mp' else tot['both']
            agg.append(tot)

        def rng(key):
            vals = [a[key] for a in agg]
            return f'{min(vals)}-{max(vals)}' if min(vals) != max(vals) \
                else str(vals[0])
        print(f'  切替[{label}] p>{th} 合算exact {rng("exact")} '
              f'誤{rng("err")} 高い{rng("high")} 全部かな{rng("allkana")} '
              f'直し{rng("fix")}/壊し{rng("brk")} 重み付き{rng("weighted")} '
              f'高い救済{rng("rescued")}/新規{rng("newhigh")} '
              f'対両側{agg[0]["both"]}/126')


def run_pipeline(data, label, chunk_probs, path_probs, atom_probs, whole):
    """チャンクのみ / 部分採用DP / 文脈切替 を評価する。"""
    chunk_results = {}
    for th in (0.75, 0.5):
        for name in ('big', 'mp'):
            ms = []
            for seed in range(3):
                outs, _ = boundary_outs(data[name], chunk_probs[seed], th)
                chunk_results[(seed, th, name)] = outs
                ms.append(sentence_metrics(name, data[name], outs))
            fmt_rng(f'[{label}] チャンクのみ p>{th}', ms, name)
    dp_results = evaluate_variant(
        data, f'[{label}] 部分採用DP',
        lambda seed, th, name: partial_dp_outs(
            data[name], path_probs[seed], atom_probs[seed], th,
            bonus=0.5, chunk_outs_map=chunk_results[(seed, th, name)]))
    switch_summary(data, dp_results, whole, label)
    return chunk_results, dp_results


def prob_diag(data, attr, probs_by_config):
    """候補クラス別の OOF p 平均と p>0.75 率（seed0、big+mp）。"""
    print(f'== 候補クラス別 p 診断 [{attr}] seed0')
    classes = collections.defaultdict(list)
    for items in data.values():
        for it in items.values():
            for c in it[attr]:
                if attr == 'pcands' and not cand_ok(c, guard_allkana=True):
                    continue
                if c['label'] == 1:
                    cls = '直し'
                elif c['label'] == 0:
                    cls = '壊し'
                elif c['_base_ok']:
                    cls = '中立-古典一致'
                elif c['_dE'] > 0:
                    cls = '中立-進捗'
                elif c['_dE'] == 0:
                    cls = '中立-横ばい'
                else:
                    cls = '中立-悪化'
                classes[cls].append(c)
    for cls in ('直し', '壊し', '中立-進捗', '中立-横ばい', '中立-悪化',
                '中立-古典一致'):
        cs = classes.get(cls, [])
        if not cs:
            continue
        parts = []
        for config, probs in probs_by_config.items():
            ps = [probs[id(c)] for c in cs if id(c) in probs]
            if ps:
                parts.append(f'{config}: 平均{np.mean(ps):.3f} '
                             f'p>.75 {np.mean([p > 0.75 for p in ps]):.3f}')
        print(f'  {cls} n={len(cs)} | ' + ' | '.join(parts))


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
    build_bundles(data)
    log('候補構築完了')
    annotate_credit(data)
    log('クレジット注釈完了')
    whole = whole_outs_coef(data, -0.30)

    probs = {}  # (config, attr) -> {seed: probs}
    for config in CONFIGS:
        for attr in ('cands', 'pcands', 'atoms'):
            probs[(config, attr)] = {
                seed: cv_probs_credit(data, seed, attr, config)
                for seed in range(3)}
            log(f'判別器学習 {config} {attr} 完了')
    for config in ('base', 'prog_comp', 'full_sym'):
        probs[(config, 'bundles')] = {
            seed: cv_probs_credit(data, seed, 'bundles', config)
            for seed in range(3)}
        log(f'判別器学習 {config} bundles 完了')

    for attr in ('atoms', 'bundles', 'pcands', 'cands'):
        prob_diag(data, attr, {
            cfg: probs[(cfg, attr)][0]
            for cfg in ('base', 'prog_comp', 'full_sym')
            if (cfg, attr) in probs})

    # 主比較: 3判別器同時適用
    for config in CONFIGS:
        print(f'== 統合 [{config}]（チャンク+経路+原子に同時適用）')
        run_pipeline(data, config, probs[(config, 'cands')],
                     probs[(config, 'pcands')], probs[(config, 'atoms')],
                     whole)

    # 帰属分離: prog_comp を1判別器だけ
    for attr, jp in (('cands', 'チャンクのみ'), ('pcands', '経路のみ'),
                     ('atoms', '原子のみ')):
        print(f'== 帰属分離 [prog_comp {jp}]')
        run_pipeline(
            data, f'prog_comp-{attr}',
            probs[('prog_comp' if attr == 'cands' else 'base', 'cands')],
            probs[('prog_comp' if attr == 'pcands' else 'base', 'pcands')],
            probs[('prog_comp' if attr == 'atoms' else 'base', 'atoms')],
            whole)

    # 束判別器の診断: 束優先ハイブリッド+全部かなガード
    for config in ('base', 'prog_comp', 'full_sym'):
        print(f'== 束診断 [{config}] 束優先ハイブリッド+ガード'
              f'（チャンク側も同config）')
        results = evaluate_variant(
            data, f'[{config}] 束優先ハイブリッド+ガード',
            lambda seed, th, name, cfg=config: bundle_outs(
                data[name], probs[(cfg, 'bundles')][seed], th, guard=True,
                chunk_probs=probs[(cfg, 'cands')][seed]))
        switch_summary(data, results, whole, f'{config}-束')
    log('完了')


if __name__ == '__main__':
    run()
