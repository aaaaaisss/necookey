#!/usr/bin/env python3
"""高い誤り30件以下へ: 制約付きViterbi全経路近傍候補＋構造化学習の影評価。

既定挙動は変えない。報告用80対は使わない。再推論なし
（Exner latfbキャッシュ再利用）。

前回最良級 seg3+bnd3crosslat（big p>0.75 高い84-85、p>0.5+offset 高い78-80）
に対し、高い誤りを直接狙う候補生成と採用学習を足す。

候補生成（先生スコア coef=-0.157 の全ラティス）:
- 辺強制: 古典経路に無い辺 e について、e を含む最良経路
  (fwd[s]+score(e)+bwd[e]) の全体最良からの偏差が小さい順に上位K辺を強制。
  前向き/後ろ向き最良部分経路を接いで経路を復元する（O(E+K*n)）。
- 辺禁止: 古典辺・先生主経路の辺を1つずつ禁止して Viterbi を引き直す。
- 得た経路と古典経路の差分チャンク（共通境界区間）を候補化し、
  同一区間・同一表記は束ねて support（何本の近傍経路に現れたか）を素性化。
  区間ごとに先生スコア差上位3件まで残す（候補爆発の抑制、事前固定）。

採用学習の比較（いずれも 5-fold CV x 3seed、big+mp合算、p>0.75/0.5事前固定）:
- logreg: 従来どおり候補単位ロジスティック回帰（壊し2倍）。
- wlogreg: 重なり候補の束ね。同一文で重なる同ラベル候補が多いほど
  学習重みを 1/sqrt(重なり数) に落とす（重複ラベル水増しの抑制）。
- structured: 非重複選択を織り込んだ構造化パーセプトロン。
  文ごとに「非重複候補集合」の効用（直し+1 / 壊し-2 / 高い救済+1 /
  高い新規-2、単独適用ラベルと高い判定から近似）で、
  予測集合が金集合（直し候補の非重複貪欲集合）より劣れば重みを更新する。
  推論はスコアのシグモイドを確率として従来の貪欲非重複選択に渡す。

文脈切替（big=チャンク / mp=先生文全体 coef-0.30）も併記する。
"""
import collections
import copy
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from boundary_free_shadow import (apply_offset, boundary_outs,
                                  boundary_reachability,
                                  build_boundary_candidates, evaluate_switch,
                                  load_data, train_offset_weights)
from chunk_diff_shadow import diff_chunks, fold_of, sentence_metrics
from lattice_teacher_shadow import is_high, is_lenient
from multi_teacher_shadow import DIGIT, KANJI, build_candidates, path_surface
from s9_discriminator import predict, surface_kind, train_logreg
from ev2 import nfkc

FORCE_K = 20
PER_INTERVAL_CAP = 3
MIN_SCORE_DIFF = -12.0


# ---------- ベース候補（seg3 + bnd3crosslat、前回最良級） ----------
def build_base(data):
    build_candidates(data, 'multi+seg3')
    seg_cands = {}
    for name, items in data.items():
        for i, it in items.items():
            bounds = [e[0] for e in it['classical']] + [it['n']]
            pos2ci = {p: ci for ci, p in enumerate(bounds)}
            kept = []
            for ch in it['cands']:
                if ch['s'] not in pos2ci or ch['e'] not in pos2ci:
                    continue
                ch = dict(ch)
                ch['ci'], ch['cj'] = pos2ci[ch['s']], pos2ci[ch['e']]
                ch['feats'] = ch['feats'][:-8] + [0.0, ch['cj'] - ch['ci']] \
                    + ch['feats'][-8:]
                kept.append(ch)
            seg_cands[(name, i)] = kept
    build_boundary_candidates(data, max_classical_edges=3, k=3, source='lat')
    for name, items in data.items():
        for i, it in items.items():
            crossing = [ch for ch in it['cands'] if ch['feats'][-10] > 0]
            seen = {(ch['s'], ch['e'], nfkc(ch['t_surf']))
                    for ch in seg_cands[(name, i)]}
            crossing = [ch for ch in crossing
                        if (ch['s'], ch['e'], nfkc(ch['t_surf'])) not in seen]
            it['cands'] = seg_cands[(name, i)] + crossing
            it['base_cands'] = it['cands']
    return data


# ---------- 制約付きViterbi近傍経路 ----------
def prefix_suffix_paths(it):
    """先生スコアでの前向き最良部分経路と後ろ向き最良部分経路。"""
    n, edges, score_of = it['n'], it['edges'], it['score_of']
    by_start = collections.defaultdict(list)
    for e in edges:
        if 0 <= e[0] < e[1] <= n:
            by_start[e[0]].append(e)
    fwd = [-1e18] * (n + 1)
    fwd[0] = 0.0
    fback = [None] * (n + 1)
    for pos in range(n):
        if fwd[pos] <= -1e17:
            continue
        for e in by_start[pos]:
            v = fwd[pos] + score_of[e]
            if v > fwd[e[1]]:
                fwd[e[1]] = v
                fback[e[1]] = (pos, e)
    bwd = [-1e18] * (n + 1)
    bwd[n] = 0.0
    bnext = [None] * (n + 1)
    for pos in range(n - 1, -1, -1):
        for e in by_start[pos]:
            if bwd[e[1]] <= -1e17:
                continue
            v = score_of[e] + bwd[e[1]]
            if v > bwd[pos]:
                bwd[pos] = v
                bnext[pos] = e
    prefix = {}
    for pos in range(n + 1):
        if fwd[pos] <= -1e17:
            continue
        path, j = [], pos
        while j > 0:
            p, e = fback[j]
            path.append(e)
            j = p
        prefix[pos] = path[::-1]
    suffix = {}
    for pos in range(n + 1):
        if bwd[pos] <= -1e17:
            continue
        path, j = [], pos
        while j < n:
            e = bnext[j]
            if e is None:
                path = None
                break
            path.append(e)
            j = e[1]
        if path is not None:
            suffix[pos] = path
    return by_start, fwd, bwd, prefix, suffix


def viterbi_banned(it, by_start, banned):
    n, score_of = it['n'], it['score_of']
    best = [-1e18] * (n + 1)
    best[0] = 0.0
    back = [None] * (n + 1)
    for pos in range(n):
        if best[pos] <= -1e17:
            continue
        for e in by_start[pos]:
            if e == banned:
                continue
            v = best[pos] + score_of[e]
            if v > best[e[1]]:
                best[e[1]] = v
                back[e[1]] = (pos, e)
    if back[n] is None:
        return None
    path, j = [], n
    while j > 0:
        p, e = back[j]
        path.append(e)
        j = p
    return path[::-1]


def neighborhood_paths(it, mode):
    """(path, kind, deviation) のリスト。表記で重複除去。"""
    by_start, fwd, bwd, prefix, suffix = prefix_suffix_paths(it)
    best = fwd[it['n']]
    classical_set = set(it['classical'])
    out = []
    seen = {nfkc(it['base'])}
    if mode in ('force', 'both'):
        forced = []
        for e in it['edges']:
            if e in classical_set:
                continue
            s, en, _ = e
            if s not in prefix or en not in suffix:
                continue
            dev = best - (fwd[s] + it['score_of'][e] + bwd[en])
            forced.append((dev, e))
        forced.sort(key=lambda x: x[0])
        for dev, e in forced[:FORCE_K]:
            path = prefix[e[0]] + [e] + suffix[e[1]]
            surf = nfkc(path_surface(path))
            if surf in seen:
                continue
            seen.add(surf)
            out.append((path, 'force', dev))
    if mode in ('forbid', 'both'):
        ban_targets = list(dict.fromkeys(
            list(it['classical']) +
            list(it['teacher_paths'].get(-0.157, []))))
        for banned in ban_targets:
            path = viterbi_banned(it, by_start, banned)
            if not path:
                continue
            surf = nfkc(path_surface(path))
            if surf in seen:
                continue
            seen.add(surf)
            dev = best - sum(it['score_of'][e] for e in path)
            out.append((path, 'forbid', dev))
    return out


def build_neighborhood_candidates(data, mode):
    """近傍経路の差分チャンクを候補化し、ベース候補へ足す。"""
    stats = collections.Counter()
    for name, items in data.items():
        for i, it in items.items():
            r = it['row']
            base_ok = is_lenient(it['base'], r['exp'])
            base_high = is_high(it['base'], r['exp'], it['pool']['rank'])
            screen = r.get('screen') or ''
            has_ctx = bool(screen or r.get('ctx'))
            bounds = [e[0] for e in it['classical']] + [it['n']]
            pos2ci = {p: ci for ci, p in enumerate(bounds)}
            prefix_surf = ['']
            for e in it['classical']:
                prefix_surf.append(prefix_surf[-1] + e[2])
            paths = neighborhood_paths(it, mode)
            stats['paths'] += len(paths)
            # 同一区間・同一表記を束ねる
            bundled = {}
            for rank, (path, kind, dev) in enumerate(paths):
                _, chunks = diff_chunks(it['classical'], path)
                for ch in chunks:
                    if ch['s'] not in pos2ci or ch['e'] not in pos2ci:
                        continue
                    if is_lenient(ch['t_surf'], [ch['c_surf']]):
                        continue
                    key = (ch['s'], ch['e'], nfkc(ch['t_surf']))
                    cur = bundled.get(key)
                    if cur is None:
                        bundled[key] = dict(
                            s=ch['s'], e=ch['e'], c_surf=ch['c_surf'],
                            t_surf=ch['t_surf'], c_edges=ch['c_edges'],
                            t_edges=ch['t_edges'], support=1,
                            kinds={kind}, min_dev=dev, min_rank=rank)
                    else:
                        cur['support'] += 1
                        cur['kinds'].add(kind)
                        cur['min_dev'] = min(cur['min_dev'], dev)
                        cur['min_rank'] = min(cur['min_rank'], rank)
            existing = {(ch['s'], ch['e'], nfkc(ch['t_surf']))
                        for ch in it['base_cands']}
            new_cands = []
            for key, b in bundled.items():
                if key in existing:
                    stats['dup_base'] += 1
                    continue
                ci, cj = pos2ci[b['s']], pos2ci[b['e']]
                c_score = sum(it['score_of'].get(e, -20.0)
                              for e in b['c_edges'])
                t_score = sum(it['score_of'].get(e, -20.0)
                              for e in b['t_edges'])
                if t_score - c_score < MIN_SCORE_DIFF:
                    stats['score_cut'] += 1
                    continue
                applied = (prefix_surf[ci] + b['t_surf'] +
                           prefix_surf[len(it['classical'])][len(prefix_surf[cj]):])
                applied_ok = is_lenient(applied, r['exp'])
                label = 1 if (applied_ok and not base_ok) else \
                    0 if (base_ok and not applied_ok) else -1
                c_cost = sum(it['costs'].get(e, 8000 * (e[1] - e[0]))
                             for e in b['c_edges']) / 1000.0
                t_cost = sum(it['costs'].get(e, 8000 * (e[1] - e[0]))
                             for e in b['t_edges']) / 1000.0
                mm = [it['fwd_t'][e[0]] + it['score_of'][e] + it['bwd_t'][e[1]]
                      - it['best_t'] for e in b['c_edges']
                      if e in it['score_of']]
                protected = any(
                    it['seg_sources'].get(e, set()) &
                    {'user_dictionary', 'learned_dictionary'}
                    for e in b['c_edges'])
                seg_ranks = [it['seg_rank'][e] for e in b['t_edges']
                             if e in it['seg_rank']]
                crosses = 0.0
                for x, y in it['segments']:
                    if b['s'] < x < b['e'] or b['s'] < y < b['e']:
                        crosses = 1.0
                        break
                feats = [
                    t_score - c_score,
                    min(mm) if mm else 0.0,
                    sum(mm) / len(mm) if mm else 0.0,
                    c_cost - t_cost,
                    len(b['t_surf']), len(b['c_surf']),
                    len(b['t_surf']) - len(b['c_surf']),
                    b['e'] - b['s'], len(b['t_edges']), len(b['c_edges']),
                    1.0 if [x[1] for x in b['t_edges']] !=
                    [x[1] for x in b['c_edges']] else 0.0,
                    1.0 if b['t_surf'] and b['t_surf'] in screen else 0.0,
                    1.0 if b['c_surf'] and b['c_surf'] in screen else 0.0,
                    1.0 if has_ctx else 0.0,
                    b['s'] / max(it['n'], 1), it['n'] / 32.0,
                    1.0 if b['e'] == it['n'] else 0.0,
                    1.0 if DIGIT.search(b['c_surf'] + b['t_surf']) else 0.0,
                    1.0 if b['t_surf'] and not KANJI.search(b['t_surf']) else 0.0,
                    1.0 if b['c_surf'] and not KANJI.search(b['c_surf']) else 0.0,
                    1.0 if (b['t_surf'] and b['t_surf'] in it['s9']
                            and b['c_surf'] not in it['s9']) else 0.0,
                    1.0 if (b['c_surf'] and b['c_surf'] in it['s9']
                            and b['t_surf'] not in it['s9']) else 0.0,
                    b['min_rank'], len(paths), b['support'],
                    1.0 if 'force' in b['kinds'] else 0.0,
                    1.0 if 'forbid' in b['kinds'] else 0.0,
                    -b['min_dev'],
                    min(seg_ranks) if seg_ranks else 200.0,
                    1.0 if protected else 0.0,
                    crosses, cj - ci,
                ] + surface_kind(b['t_surf']) + surface_kind(b['c_surf'])
                new_cands.append(dict(
                    s=b['s'], e=b['e'], c_surf=b['c_surf'],
                    t_surf=b['t_surf'], label=label, feats=feats,
                    sources={'nbhd'} | b['kinds'], ci=ci, cj=cj,
                    support=b['support'], base_high=base_high,
                    applied_high=is_high(applied, r['exp'],
                                         it['pool']['rank'])))
            # 区間ごとに先生スコア差上位まで（候補爆発抑制）
            by_interval = collections.defaultdict(list)
            for ch in new_cands:
                by_interval[(ch['ci'], ch['cj'])].append(ch)
            kept = []
            for lst in by_interval.values():
                lst.sort(key=lambda ch: -ch['feats'][0])
                kept.extend(lst[:PER_INTERVAL_CAP])
                stats['interval_cut'] += max(0, len(lst) - PER_INTERVAL_CAP)
            stats['new_cands'] += len(kept)
            stats['new_fix'] += sum(1 for ch in kept if ch['label'] == 1)
            stats['new_brk'] += sum(1 for ch in kept if ch['label'] == 0)
            stats['new_high_fix'] += sum(
                1 for ch in kept if ch['base_high'] and not ch['applied_high']
                and ch['label'] == 1)
            it['cands'] = it['base_cands'] + kept
    print(f'  近傍[{mode}] 経路{stats["paths"]} 新規候補{stats["new_cands"]} '
          f'(直し{stats["new_fix"]}/壊し{stats["new_brk"]}/'
          f'高い単独救済{stats["new_high_fix"]}) '
          f'ベース重複{stats["dup_base"]} スコア切り{stats["score_cut"]} '
          f'区間上限切り{stats["interval_cut"]}')
    return data


# ---------- 学習（logreg / 重なり重み / 構造化） ----------
def all_candidates(data):
    out = []
    for name, items in data.items():
        for i, it in items.items():
            group = it['row'].get('pair', i)
            for ch in it['cands']:
                out.append((name, i, group, it, ch))
    return out


def train_weighted_logreg(X, y, extra_w, l2=1.0, iters=300, lr=0.5):
    mu, sd = X.mean(0), X.std(0) + 1e-9
    Xs = (X - mu) / sd
    w = np.zeros(X.shape[1])
    b = 0.0
    sw = np.where(y == 1, 1.0, 2.0) * extra_w
    for _ in range(iters):
        p = 1 / (1 + np.exp(-(Xs @ w + b)))
        g = (p - y) * sw
        w -= lr * (Xs.T @ g / sw.sum() + l2 * w / len(y))
        b -= lr * g.sum() / sw.sum()
    return w, b, mu, sd


def overlap_weights(entries):
    """同一文で重なる同ラベル候補数から学習重みを落とす。"""
    by_item = collections.defaultdict(list)
    for idx, (name, i, g, it, ch) in enumerate(entries):
        by_item[(name, i)].append(idx)
    w = np.ones(len(entries))
    for idxs in by_item.values():
        for a in idxs:
            cha = entries[a][4]
            if cha['label'] < 0:
                continue
            overlap = 0
            for b in idxs:
                chb = entries[b][4]
                if chb['label'] == cha['label'] and \
                        cha['ci'] < chb['cj'] and chb['ci'] < cha['cj']:
                    overlap += 1
            w[a] = 1.0 / math.sqrt(max(overlap, 1))
    return w


def candidate_utility(it, ch):
    """単独適用の効用近似: 直し+1/壊し-2、高い救済+1/高い新規-2。"""
    r = it['row']
    base_ok = is_lenient(it['base'], r['exp'])
    # label は単独適用で判定済み。高いは近傍候補にのみ付くため再計算する
    bounds = [e[0] for e in it['classical']] + [it['n']]
    pos2ci = {p: ci for ci, p in enumerate(bounds)}
    if ch['s'] not in pos2ci or ch['e'] not in pos2ci:
        return 0.0
    ci, cj = pos2ci[ch['s']], pos2ci[ch['e']]
    parts = [e[2] for e in it['classical'][:ci]] + [ch['t_surf']] + \
        [e[2] for e in it['classical'][cj:]]
    applied = ''.join(parts)
    u = 0.0
    if ch['label'] == 1:
        u += 1.0
    elif ch['label'] == 0:
        u -= 2.0
    base_high = is_high(it['base'], r['exp'], it['pool']['rank'])
    applied_high = is_high(applied, r['exp'], it['pool']['rank'])
    if base_high and not applied_high and is_lenient(applied, r['exp']):
        u += 1.0
    if applied_high and not base_high:
        u -= 2.0
    return u


def train_structured(train_entries, epochs=3, lr=0.1):
    """非重複選択を織り込んだ構造化パーセプトロン（平均重み）。"""
    X = np.array([ch['feats'] for *_, ch in train_entries], dtype=float)
    mu, sd = X.mean(0), X.std(0) + 1e-9
    # 文ごとに候補をまとめる（効用は前計算）
    by_item = collections.defaultdict(list)
    for name, i, g, it, ch in train_entries:
        if 'utility' not in ch:
            ch['utility'] = candidate_utility(it, ch)
        by_item[(name, i)].append(ch)
    items_list = list(by_item.values())
    w = np.zeros(X.shape[1])
    b = 0.0
    wsum = np.zeros_like(w)
    bsum = 0.0
    steps = 0

    def select(cands, score_fn):
        ranked = sorted(cands, key=lambda ch: -score_fn(ch))
        taken, used = [], []
        for ch in ranked:
            if score_fn(ch) <= 0:
                continue
            if any(ch['ci'] < cj and ci < ch['cj'] for ci, cj in used):
                continue
            used.append((ch['ci'], ch['cj']))
            taken.append(ch)
        return taken

    for _ in range(epochs):
        for cands in items_list:
            def score_fn(ch, w=w, b=b):
                x = (np.array(ch['feats'], dtype=float) - mu) / sd
                return float(x @ w + b)
            pred = select(cands, score_fn)
            gold_cands = [ch for ch in cands if ch['utility'] > 0]
            gold = select(gold_cands, lambda ch: ch['utility'])
            pred_u = sum(ch['utility'] for ch in pred)
            gold_u = sum(ch['utility'] for ch in gold)
            if gold_u > pred_u:
                for ch in gold:
                    x = (np.array(ch['feats'], dtype=float) - mu) / sd
                    w += lr * x
                    b += lr
                for ch in pred:
                    x = (np.array(ch['feats'], dtype=float) - mu) / sd
                    w -= lr * x
                    b -= lr
            steps += 1
            wsum += w
            bsum += b
    return (wsum / max(steps, 1), bsum / max(steps, 1), mu, sd)


def cv_probs_mode(data, seed, mode):
    entries = all_candidates(data)
    probs = {}
    for fold in range(5):
        train = [e for e in entries
                 if fold_of(e[0], e[2], seed) != fold and e[4]['label'] >= 0]
        test = [e for e in entries if fold_of(e[0], e[2], seed) == fold]
        if not train or not test:
            continue
        if mode == 'structured':
            model = train_structured(train)
        elif mode == 'wlogreg':
            X = np.array([e[4]['feats'] for e in train], dtype=float)
            y = np.array([e[4]['label'] for e in train], dtype=float)
            model = train_weighted_logreg(X, y, overlap_weights(train))
        else:
            X = np.array([e[4]['feats'] for e in train], dtype=float)
            y = np.array([e[4]['label'] for e in train], dtype=float)
            model = train_logreg(X, y)
        Xt = np.array([e[4]['feats'] for e in test], dtype=float)
        for e, p in zip(test, predict(model, Xt)):
            probs[id(e[4])] = float(p)
    return probs


def evaluate(data, label, mode='logreg'):
    for name, items in data.items():
        lab = collections.Counter(ch['label'] for it in items.values()
                                  for ch in it['cands'])
        print(f'  {name} 候補{sum(lab.values())} '
              f'直し{lab[1]}/壊し{lab[0]}/中立{lab[-1]}')
    probs_by_seed = {seed: cv_probs_mode(data, seed, mode)
                     for seed in range(3)}
    results = {}
    for th in (0.75, 0.5):
        for name in ('big', 'mp'):
            ms = []
            for seed in range(3):
                outs, _ = boundary_outs(data[name], probs_by_seed[seed], th)
                results[(seed, th, name)] = outs
                ms.append(sentence_metrics(name, data[name], outs))
            def rng(key):
                vals = [m[key] for m in ms]
                return (f"{min(vals)}-{max(vals)}"
                        if min(vals) != max(vals) else str(vals[0]))
            print(f'  [{label}/{mode}] {name} p>{th} exact {rng("exact")} '
                  f'誤{rng("err")} 高い{rng("high")} 全部かな{rng("allkana")} '
                  f'直し{rng("fix")}/壊し{rng("brk")} 重み付き{rng("weighted")} '
                  f'高い救済{rng("rescued")}/新規{rng("newhigh")}'
                  + (f' 対両側{rng("both")}/126' if name == 'mp' else ''))
    return results


def run():
    data = load_data()
    build_base(data)
    print('== ベース seg3+bnd3crosslat（再現確認）')
    for name, items in data.items():
        ex, hex_, nh = boundary_reachability(items)
        print(f'  {name} 到達性exact {ex}/{len(items)} 高い{nh}中 {hex_}')
    base_results = evaluate(data, 'base', 'logreg')
    evaluate_switch(data, base_results, 'baseチャンク')

    for mode in ('force', 'forbid', 'both'):
        print(f'== 近傍候補 [{mode}]（強制上位{FORCE_K}辺 / 古典・先生辺禁止）')
        build_neighborhood_candidates(data, mode)
        for name, items in data.items():
            ex, hex_, nh = boundary_reachability(items)
            print(f'  {name} 到達性exact {ex}/{len(items)} 高い{nh}中 {hex_}')
        results = evaluate(data, f'nbhd-{mode}', 'logreg')
        if mode == 'both':
            evaluate_switch(data, results, 'nbhd-bothチャンク')
            print('== 重なり束ね学習 [both]')
            for learn in ('wlogreg', 'structured'):
                results2 = evaluate(data, 'nbhd-both', learn)
                evaluate_switch(data, results2, f'nbhd-both/{learn}チャンク')
    # ベース候補だけでも構造化学習が効くか（候補生成と学習の分離）
    print('== ベース候補のみ + 構造化学習（分離確認）')
    for items in data.values():
        for it in items.values():
            it['cands'] = it['base_cands']
    evaluate(data, 'base', 'structured')


def run_extra():
    # 学習側の寄与分離: ベース候補のみ + 重なり重みlogreg
    print('== ベース候補のみ + 重なり重みlogreg（分離確認）')
    data = load_data()
    build_base(data)
    results = evaluate(data, 'base', 'wlogreg')
    evaluate_switch(data, results, 'base/wlogregチャンク')
    # 辺offset後経路 + 近傍候補 + 重なり重みlogreg
    print('== 辺offset後 + 近傍both + 重なり重みlogreg')
    data = load_data()
    weights = train_offset_weights(data)
    apply_offset(data, weights)
    build_base(data)
    build_neighborhood_candidates(data, 'both')
    for name, items in data.items():
        ex, hex_, nh = boundary_reachability(items)
        print(f'  {name} 到達性exact {ex}/{len(items)} 高い{nh}中 {hex_}')
    results = evaluate(data, 'offset+nbhd-both', 'wlogreg')
    evaluate_switch(data, results, 'offset+nbhd-both/wlogregチャンク',
                    whole_outs={name: {i: it['teachers'][-0.30]
                                       for i, it in data[name].items()}
                                for name in data})


if __name__ == '__main__':
    if len(sys.argv) > 1 and sys.argv[1] == 'extra':
        run_extra()
    else:
        run()
