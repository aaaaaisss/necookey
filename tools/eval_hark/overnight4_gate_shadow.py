#!/usr/bin/env python3
"""候補競合ゲートと先生アンサンブル（影評価、2026-12-29）。

既定挙動は変えない。報告用80対は使わない。端末ログ原文は使わない。
push/コミットなし。再推論なし（Exner latfbキャッシュ再利用）。
画面文は話者分離済み前提（長さだけ使う。原文は出力しない）。

基盤（base、overnight2_adoption_shadow と同一・事前固定）:
  マージンoffset(c=0.2,OOF seed0 fold) + seg3+bnd3crosslat+近傍both
  チャンク + 経路候補 + 原子部分採用DP(ボーナス0.5・全部かなガード)
  + 文脈切替(big=DP / mp=先生文全体coef-0.30)。
  判別器は出典+内在素性(intr_neu025_atoms: cands/pcands plain・
  atomsのみ中立罰則0.25)、wlogreg、5-fold CV x seed0-2、big+mp合算、
  p>0.75固定。目安 bigDP exact約2622/高い72.3/重46.3、
  切替 exact2805.7/高い76.3/重81.3、全部かな60。
  壊しは2倍（重み付き=直し-2*壊し）。目標は高い30以下。
  既に不発: 較正/条件付き閾値(チャンク数)、3クラス、出典除去、
  agree/h57/post素性、整合結合。内在素性には既にスコア空間の
  rival/marginが入っているため、ここでは確率空間の競合を測る。

事前に固定した変種（結果を見る前に決定。閾値掃引・事後選択なし）:
(a) 候補競合ゲート（baseのOOF確率の決定的変換のみ、再学習なし）
  競合単位: pcands=文内、cands=同一区間(ci,cj)、atoms=同一区間(s,e)。
  近重複クラスタ: pcandsは差分チャンク三つ組(s,e,t_surf)の
  Jaccard>=0.5で連結成分化、cands/atomsは同一区間・同一表記。
  クラスタ代表=最大p。非代表は0.74へキャップ（代表化）。
  rival = 自クラスタ外の代表pの最大（無ければ競合なし）。
  - comp_rep: 代表化のみ（対照。競合罰則なし）。
  - comp_share_sent: クラスタ化せず文内の別表記最大pをrivalとし
    p' = p * sigmoid(logit(p)-logit(rival))（近重複で自滅するか対照）。
    cands/atomsは同一区間内の別表記最大pがrival。
  - comp_share: クラスタ代表に同じshare式（主案。係数なし）。
  - comp_margin1: 代表に logit(p')=logit(p)-max(0, 1-(logit(p)
    -logit(rival)))。2位とのlogit差1未満の分だけ罰する事前固定値。
(b) 先生アンサンブル（係数平均は score=score0+coef*costk+off の
  線形性より単一coefと同値なので、経路投票の形だけ測る。
  draft反復固定点は真にはExner再推論が要り、キャッシュスコアへの
  自己バイアスは現経路が常に勝つ自明な固定点になるため測らない）
  - vote_gate: 投票者=先生5係数経路+S9（欠ければ5）。経路候補へ
    logit(p')=logit(p)+(候補表記の投票率-古典表記の投票率)。
    単位係数・事前固定。cands/atoms不変（帰属分離）。
  - vote_whole: 投票者=先生5係数+S9+古典の多数決表記を文全体出力に
    し、切替のmp側を置換（bigDP/mpDPはbase同一、big文全体は診断）。
    同点は teacher-0.30 > S9 > 古典 > -0.157 > -0.05 > -0.60 > 0.0。
  - vote_medoid: 投票表記の重み付きmedoid（類似度距離最小）を文全体に。
  - coef_switch: 文全体coefを群（文脈有無 x 読み長>16）ごとに
    nested OOF選択（5-fold、学習側で効用 直し-2*壊し 最大、同点は
    -0.30優先）。切替mp側を置換、big文全体は診断。
  - src_switch: 文全体の出所（teacher-0.30 / S9 / 古典）を画面文長
    群（0 / 1-80 / >80字）ごとにnested OOF選択（効用・同点順は上記）。
    画面が長いほどS9文脈を信頼するか、の離散版。
  - comp_vote: comp_share + vote_gate の事前宣言の組合せ。

評価: p>0.75固定、bigDP/mpDP/切替の exact/高い/全部かな/直し/壊し/
重み付き、mp対両側/126。seed平均と範囲、baseとのseed対応差分。
診断(seed0): pcands高p帯のラベル内訳、競合マージン帯xラベル、
各ゲートで保留/昇格した候補のラベル内訳、投票・切替の選択内訳。
使い方: overnight4_gate_shadow.py [--seeds 0,1,2]
"""
import collections
import difflib
import math
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from boundary_free_shadow import load_data
from chunk_diff_shadow import fold_of, sentence_metrics
from lattice_teacher_shadow import is_lenient
import overnight2_adoption_shadow as ov2
import overnight_adoption_shadow as ov
from path_unit_shadow import cand_ok
from source_free_signal_shadow import ATTRS
from teacher_bundle_shadow import apply_custom_offset, whole_outs_coef
from teacher_score_probe import build_phi, phi_offset, prepare_items, train_oof
from ev2 import nfkc

T0 = time.time()
TH = 0.75  # 事前固定。掃引しない
CAP = 0.74  # 非代表キャップ（事前固定）


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


def logit(p):
    p = min(max(float(p), 1e-9), 1 - 1e-9)
    return math.log(p / (1 - p))


def sigmoid(z):
    return 1.0 / (1.0 + math.exp(-min(max(z, -30.0), 30.0)))


# ---------- (a) 競合クラスタ ----------
def pcand_clusters(it):
    """適格pcandsの近重複クラスタ（差分三つ組Jaccard>=0.5の連結成分）。
    戻り値: (適格候補list, クラスタid list)。"""
    cands = [c for c in it['pcands'] if cand_ok(c, guard_allkana=True)]
    triples = [frozenset((dc['s'], dc['e'], nfkc(dc['t_surf']))
                         for dc in c['dchunks']) for c in cands]
    parent = list(range(len(cands)))

    def find(x):
        while parent[x] != x:
            parent[x] = parent[parent[x]]
            x = parent[x]
        return x

    for a in range(len(cands)):
        for b in range(a + 1, len(cands)):
            inter = len(triples[a] & triples[b])
            union = len(triples[a] | triples[b])
            if union and inter / union >= 0.5:
                ra, rb = find(a), find(b)
                if ra != rb:
                    parent[ra] = rb
    return cands, [find(k) for k in range(len(cands))]


def comp_groups(it, attr, clustered):
    """競合単位ごとの (候補list, クラスタキーlist) のlist。
    pcandsは文全体が1単位、cands/atomsは同一区間が1単位。"""
    if attr == 'pcands':
        if clustered:
            cands, cl = pcand_clusters(it)
            return [(cands, cl)]
        cands = [c for c in it['pcands'] if cand_ok(c, guard_allkana=True)]
        return [(cands, [nfkc(c['surf']) for c in cands])]
    groups = collections.defaultdict(list)
    if attr == 'cands':
        for c in it['cands']:
            groups[(c['ci'], c['cj'])].append(c)
        return [(cs, [nfkc(c['t_surf']) for c in cs])
                for cs in groups.values()]
    for c in it['atoms']:
        s, e, _t = c['reps'][0]
        groups[(s, e)].append(c)
    return [(cs, [nfkc(c['reps'][0][2]) for c in cs])
            for cs in groups.values()]


def comp_transform(data, probs_by_attr, seeds, mode):
    """mode: rep / share_sent / share / margin1。"""
    clustered = mode != 'share_sent'
    out = {attr: {seed: dict(probs_by_attr[attr][seed]) for seed in seeds}
           for attr in ATTRS}
    for seed in seeds:
        for attr in ATTRS:
            src = probs_by_attr[attr][seed]
            dst = out[attr][seed]
            for items in data.values():
                for it in items.values():
                    for cands, keys in comp_groups(it, attr, clustered):
                        # クラスタ代表（最大p）と代表p一覧
                        rep = {}
                        for c, k in zip(cands, keys):
                            p = src.get(id(c))
                            if p is None:
                                continue
                            if k not in rep or p > rep[k][0]:
                                rep[k] = (p, c)
                        for c, k in zip(cands, keys):
                            p = src.get(id(c))
                            if p is None:
                                continue
                            if rep[k][1] is not c:
                                dst[id(c)] = min(p, CAP)
                                continue
                            if mode == 'rep':
                                continue
                            others = [q for kk, (q, _c) in rep.items()
                                      if kk != k]
                            rival = max(others) if others else None
                            if rival is None:
                                continue
                            if mode in ('share', 'share_sent'):
                                dst[id(c)] = p * sigmoid(logit(p)
                                                         - logit(rival))
                            elif mode == 'margin1':
                                pen = max(0.0, 1.0 - (logit(p)
                                                      - logit(rival)))
                                dst[id(c)] = sigmoid(logit(p) - pen)
    return out


# ---------- (b) 先生投票 ----------
def voter_surfs(it, with_classical=False):
    """[(優先順位, 表記)] 投票者。優先順位が小さいほど同点で勝つ。"""
    order = [(-0.30, 0), (None, 1), ('base', 2), (-0.157, 3),
             (-0.05, 4), (-0.60, 5), (0.0, 6)]
    voters = []
    for key, prio in order:
        if key is None:
            if it['s9']:
                voters.append((prio, it['s9']))
        elif key == 'base':
            if with_classical:
                voters.append((prio, it['base']))
        else:
            voters.append((prio, it['teachers'][key]))
    return voters


def vote_gate_transform(data, probs_by_attr, seeds):
    out = {attr: {seed: dict(probs_by_attr[attr][seed]) for seed in seeds}
           for attr in ATTRS}
    for items in data.values():
        for it in items.values():
            voters = voter_surfs(it)
            counts = collections.Counter(nfkc(s) for _p, s in voters)
            base_share = counts.get(nfkc(it['base']), 0) / len(voters)
            for c in it['pcands']:
                share = counts.get(nfkc(c['surf']), 0) / len(voters)
                shift = share - base_share
                if shift == 0.0:
                    continue
                for seed in seeds:
                    p = probs_by_attr['pcands'][seed].get(id(c))
                    if p is not None:
                        out['pcands'][seed][id(c)] = sigmoid(logit(p)
                                                             + shift)
    return out


def plurality_out(it):
    voters = voter_surfs(it, with_classical=True)
    counts = collections.Counter(nfkc(s) for _p, s in voters)
    best_prio = {}
    surf_of = {}
    for prio, s in voters:
        k = nfkc(s)
        surf_of.setdefault(k, s)
        if k not in best_prio or prio < best_prio[k]:
            best_prio[k] = prio
    key = max(counts, key=lambda k: (counts[k], -best_prio[k]))
    return surf_of[key]


def medoid_out(it):
    voters = voter_surfs(it, with_classical=True)
    counts = collections.Counter(nfkc(s) for _p, s in voters)
    surf_of, best_prio = {}, {}
    for prio, s in voters:
        k = nfkc(s)
        surf_of.setdefault(k, s)
        if k not in best_prio or prio < best_prio[k]:
            best_prio[k] = prio
    keys = list(counts)

    def dist(a, b):
        if a == b:
            return 0.0
        return 1.0 - difflib.SequenceMatcher(None, a, b,
                                             autojunk=False).ratio()

    return surf_of[min(keys, key=lambda k: (
        sum(counts[o] * dist(k, o) for o in keys), best_prio[k]))]


def whole_from_fn(data, fn):
    return {name: {i: fn(it) for i, it in items.items()}
            for name, items in data.items()}


# ---------- (b) nested OOF切替 ----------
def sentence_util(it, out):
    base_ok = is_lenient(it['base'], it['row']['exp'])
    ok = is_lenient(out, it['row']['exp'])
    if ok and not base_ok:
        return 1.0
    if base_ok and not ok:
        return -2.0
    return 0.0


def oof_switch(data, name, options, group_fn, label):
    """options=[(名前, outs dict)] 先頭優先の同点順。group_fn(it)->群。
    5-fold nested: 学習側（同一群、空なら全体）で効用最大の選択肢を選ぶ。"""
    items = data[name]
    folds = {i: fold_of(name, it['row'].get('pair', i), 0)
             for i, it in items.items()}
    groups = {i: group_fn(it) for i, it in items.items()}
    util = {opt: {i: sentence_util(it, outs[i])
                  for i, it in items.items()}
            for opt, outs in options}
    outs, choices = {}, collections.Counter()
    for fold in range(5):
        train = [i for i in items if folds[i] != fold]
        for i in items:
            if folds[i] != fold:
                continue
            same = [j for j in train if groups[j] == groups[i]]
            pool = same if same else train
            best = max(options, key=lambda o: (
                sum(util[o[0]][j] for j in pool),
                -[x[0] for x in options].index(o[0])))
            outs[i] = best[1][i]
            choices[(groups[i], best[0])] += 1
    gcount = collections.Counter(groups.values())
    print(f'  [{label}] {name} 群内訳{dict(sorted(gcount.items(), key=str))} '
          f'選択{dict(sorted(choices.items(), key=str))}')
    return outs


def coef_switch_whole(data):
    whole = {}
    for name in ('big', 'mp'):
        options = [(f'coef{c}', {i: it['teachers'][c]
                                 for i, it in data[name].items()})
                   for c in (-0.30, -0.157, -0.05, -0.60, 0.0)]
        whole[name] = oof_switch(
            data, name, options,
            lambda it: (bool((it['row'].get('screen') or '')
                             or it['row'].get('ctx')), it['n'] > 16),
            'coef_switch')
    return whole


def src_switch_whole(data):
    whole = {}
    for name in ('big', 'mp'):
        options = [
            ('teacher-0.30', {i: it['teachers'][-0.30]
                              for i, it in data[name].items()}),
            ('s9', {i: (it['s9'] or it['teachers'][-0.30])
                    for i, it in data[name].items()}),
            ('classical', {i: it['base'] for i, it in data[name].items()}),
        ]

        def screen_bin(it):
            ln = len(it['row'].get('screen') or '')
            return 0 if ln == 0 else 1 if ln <= 80 else 2

        whole[name] = oof_switch(data, name, options, screen_bin,
                                 'src_switch')
    return whole


# ---------- 診断 ----------
def diagnostics(data, probs, transformed, seed):
    """seed0のpcands競合診断（ラベル内訳のみ、原文なし）。"""
    bins = [(0.75, 0.85), (0.85, 0.95), (0.95, 1.01)]
    for name in ('big', 'mp'):
        for lo, hi in bins:
            lab = collections.Counter()
            for it in data[name].values():
                for c in it['pcands']:
                    if not cand_ok(c, guard_allkana=True):
                        continue
                    p = probs['pcands'][seed].get(id(c), 0.0)
                    if p > TH and lo <= p < hi:
                        lab[c['label']] += 1
            print(f'  診断 pcands {name} p({lo},{hi}) 直{lab[1]}/壊{lab[0]}'
                  f'/中{lab[-1]}')
    # 競合マージン帯 x ラベル（p>0.75のクラスタ代表、big+mp）
    margin_bins = [(-99, 0), (0, 0.5), (0.5, 1), (1, 2), (2, 99)]
    for clustered, tag in ((True, 'クラスタ'), (False, '文内素朴')):
        table = {b: collections.Counter() for b in margin_bins}
        norival = collections.Counter()
        nonrep = collections.Counter()
        n_cl = n_multi = 0
        for items in data.values():
            for it in items.values():
                for cands, keys in comp_groups(it, 'pcands', clustered):
                    rep = {}
                    for c, k in zip(cands, keys):
                        p = probs['pcands'][seed].get(id(c))
                        if p is None:
                            continue
                        if k not in rep or p > rep[k][0]:
                            rep[k] = (p, c)
                    n_cl += len(rep)
                    sizes = collections.Counter(keys)
                    n_multi += sum(1 for v in sizes.values() if v > 1)
                    for c, k in zip(cands, keys):
                        p = probs['pcands'][seed].get(id(c), 0.0)
                        if rep[k][1] is not c:
                            if p > TH:
                                nonrep[c['label']] += 1
                            continue
                        if p <= TH:
                            continue
                        others = [q for kk, (q, _c) in rep.items()
                                  if kk != k]
                        if not others:
                            norival[c['label']] += 1
                            continue
                        m = logit(p) - logit(max(others))
                        for b in margin_bins:
                            if b[0] <= m < b[1]:
                                table[b][c['label']] += 1
        print(f'  診断 競合[{tag}] クラスタ{n_cl} 複数候補{n_multi} '
              f'非代表p>0.75 直{nonrep[1]}/壊{nonrep[0]}/中{nonrep[-1]} '
              f'rivalなし代表 直{norival[1]}/壊{norival[0]}/中{norival[-1]}')
        for b in margin_bins:
            lab = table[b]
            print(f'    margin{b} 代表 直{lab[1]}/壊{lab[0]}/中{lab[-1]}')
    # 各変換で保留/昇格した候補（全attr、big+mp）
    for label, trans in transformed.items():
        for attr in ATTRS:
            held, promoted = collections.Counter(), collections.Counter()
            for items in data.values():
                for it in items.values():
                    for c in it[attr]:
                        p0 = probs[attr][seed].get(id(c))
                        p1 = trans[attr][seed].get(id(c))
                        if p0 is None or p1 is None:
                            continue
                        if p0 > TH >= p1:
                            held[c['label']] += 1
                        elif p0 <= TH < p1:
                            promoted[c['label']] += 1
            if held or promoted:
                print(f'  診断 [{label}] {attr} 保留 直{held[1]}/壊{held[0]}'
                      f'/中{held[-1]} 昇格 直{promoted[1]}/壊{promoted[0]}'
                      f'/中{promoted[-1]}')
    # 投票・画面長
    for name in ('big', 'mp'):
        agree = collections.Counter()
        screen_lens = []
        for it in data[name].values():
            out = plurality_out(it)
            agree['base'] += nfkc(out) == nfkc(it['base'])
            agree['teacher-0.30'] += nfkc(out) == nfkc(it['teachers'][-0.30])
            agree['s9'] += bool(it['s9']) and nfkc(out) == nfkc(it['s9'])
            screen_lens.append(len(it['row'].get('screen') or ''))
        sl = np.array(screen_lens)
        print(f'  診断 投票多数決 {name} 一致{dict(agree)}/{len(sl)} '
              f'画面長 中央{np.median(sl):.0f} p90{np.percentile(sl, 90):.0f} '
              f'最大{sl.max()} 非空{(sl > 0).sum()}')


def whole_diag(data, whole, label):
    for name in ('big', 'mp'):
        m = sentence_metrics(name, data[name], whole[name])
        print(f'  [{label}] 文全体 {name} exact{m["exact"]} 高い{m["high"]} '
              f'かな{m["allkana"]} 直{m["fix"]}/壊{m["brk"]} '
              f'重{m["weighted"]}'
              + (f' 対両側{m["both"]}/126' if name == 'mp' else ''))


def run(seeds):
    print(f'seeds={seeds} p>{TH}固定 変種はdocstringで事前固定')
    data = load_data()
    prepare_items(data)
    f_base, _ = build_phi(data, 'base')
    w_margin = train_oof(data, 'base', f_dim=f_base, margin_c=0.2)
    for items in data.values():
        for it in items.values():
            it['_margin_off'] = phi_offset(it, 'base',
                                          w_margin[it['_fold']])
    apply_custom_offset(data, lambda it: it['_margin_off'])
    # margin学習用の一時構造を解放（並行実行時のメモリ圧迫対策）
    for items in data.values():
        for it in items.values():
            it.pop('_phi', None)
            it.pop('_gold_trans', None)
            it.pop('_not_gold', None)
    import gc
    gc.collect()
    ov2.build_candidates(data)
    log('候補構築完了 [base]')
    whole = whole_outs_coef(data, -0.30)
    ov2.whole_metrics(data, whole, 'base margin0.2')
    probs = ov2.train_base_probs(data, seeds)
    results = {}

    def evaluate_and_store(label, probs_by_attr, whole_):
        results[label] = ov.evaluate(data, probs_by_attr, whole_, seeds)
        ov.print_variant(label, results[label])
        log(f'評価 {label} 完了')

    evaluate_and_store('base', probs, whole)

    transformed = {}
    for mode, label in (('rep', 'comp_rep'),
                        ('share_sent', 'comp_share_sent'),
                        ('share', 'comp_share'),
                        ('margin1', 'comp_margin1')):
        transformed[label] = comp_transform(data, probs, seeds, mode)
        evaluate_and_store(label, transformed[label], whole)
    transformed['vote_gate'] = vote_gate_transform(data, probs, seeds)
    evaluate_and_store('vote_gate', transformed['vote_gate'], whole)
    # 事前宣言の組合せ: comp_share の上に vote_gate（pcandsのみ加算）
    combo = {attr: {seed: dict(transformed['comp_share'][attr][seed])
                    for seed in seeds} for attr in ATTRS}
    for items in data.values():
        for it in items.values():
            voters = voter_surfs(it)
            counts = collections.Counter(nfkc(s) for _p, s in voters)
            base_share = counts.get(nfkc(it['base']), 0) / len(voters)
            for c in it['pcands']:
                shift = counts.get(nfkc(c['surf']), 0) / len(voters) \
                    - base_share
                if shift == 0.0:
                    continue
                for seed in seeds:
                    p = combo['pcands'][seed].get(id(c))
                    if p is not None:
                        combo['pcands'][seed][id(c)] = sigmoid(logit(p)
                                                               + shift)
    transformed['comp_vote'] = combo
    evaluate_and_store('comp_vote', combo, whole)

    for label, whole_ in (
            ('vote_whole', whole_from_fn(data, plurality_out)),
            ('vote_medoid', whole_from_fn(data, medoid_out)),
            ('coef_switch', coef_switch_whole(data)),
            ('src_switch', src_switch_whole(data))):
        whole_diag(data, whole_, label)
        evaluate_and_store(label, probs, whole_)

    diagnostics(data, probs, transformed, seeds[0])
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
