#!/usr/bin/env python3
"""高い誤り30件以下へ: seg再結合×文脈切替 / 辺offset後先生経路 /
共通境界に縛られない候補生成 の影評価（2026-12-28）。

既定挙動は変えない。報告用80対は使わない。再推論なし
（Exner latfbキャッシュ再利用）。

問い:
1. seg再結合チャンク（multi+seg3）を文脈切替ポリシー
   （文脈なし=チャンク / 文脈あり=先生文全体 coef-0.30）に入れると、
   前回の lat3 基準の切替（対両側70/126・重み付き+59〜+61）を上回るか。
2. 辺コストoffset（構造化パーセプトロン OOF）適用後の先生経路で
   チャンク候補を作り直すと、offset前の multi+seg3 より良くなるか。
   offsetは coef=-0.157 で学習し全係数の経路に同じ補正を足す。
   文脈切替側（mp文全体）も offset後 coef=-0.30 で評価する。
3. 共通境界（古典∩先生経路の境界）に縛られない候補:
   古典境界で区切った最大3古典辺・読み12字までの区間について
   pool区間(seg)の局所k-bestタイリングを候補化する。区間内部の
   区切り変更を含む差分が作れる。採用は確率降順の貪欲な
   非重複選択。seg3（共通境界区間内のみ）と比較する。

判別器は従来どおりロジスティック回帰 5-fold CV x 3seed、
big+mp合算、閾値 p>0.75 / p>0.5 事前固定。
"""
import collections
import copy
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from chunk_diff_shadow import best_path, fold_of, forward_backward, fmt, sentence_metrics
from lattice_teacher_shadow import is_high, is_lenient
from multi_teacher_shadow import (COEFS, DIGIT, KANJI, PRIMARY, build_candidates,
                                  chunk_outs, cv_probs, edge_phi, gold_tiling,
                                  kbest_tilings, path_surface, prepare,
                                  reachability, segment_edges, segment_surface)
from s9_discriminator import surface_kind
from ev2 import nfkc


def load_data():
    data = {}
    for name in ('big', 'mp'):
        items, n_fb = prepare(name)
        data[name] = items
        base = {i: it['base'] for i, it in items.items()}
        print(fmt(f'{name} 古典(代替{n_fb}件)',
                  sentence_metrics(name, items, base), len(items)))
    return data


def evaluate_chunks(data, label, outs_fn=chunk_outs):
    """候補チャンク判別器をCV評価し、(seed,th,name)->outs を返す。"""
    for name, items in data.items():
        lab = collections.Counter(ch['label'] for it in items.values()
                                  for ch in it['cands'])
        print(f'  {name} 候補{sum(lab.values())} '
              f'直し{lab[1]}/壊し{lab[0]}/中立{lab[-1]}')
    probs_by_seed = {seed: cv_probs(data, seed) for seed in range(3)}
    results = {}
    for th in (0.75, 0.5):
        for name in ('big', 'mp'):
            ms = []
            for seed in range(3):
                outs, _ = outs_fn(data[name], probs_by_seed[seed], th)
                results[(seed, th, name)] = outs
                ms.append(sentence_metrics(name, data[name], outs))
            def rng(key):
                vals = [m[key] for m in ms]
                return (f"{min(vals)}-{max(vals)}"
                        if min(vals) != max(vals) else str(vals[0]))
            print(f'  [{label}] {name} p>{th} exact {rng("exact")} 誤{rng("err")} '
                  f'高い{rng("high")} 全部かな{rng("allkana")} '
                  f'直し{rng("fix")}/壊し{rng("brk")} 重み付き{rng("weighted")} '
                  f'高い救済{rng("rescued")}/新規{rng("newhigh")}'
                  + (f' 対両側{rng("both")}/126' if name == 'mp' else ''))
    return results


def evaluate_switch(data, chunk_results, label, whole_coef=-0.30,
                    whole_outs=None):
    """文脈切替ポリシー比較。whole_outs[name] が無ければ先生文全体。"""
    if whole_outs is None:
        whole_outs = {name: {i: it['teachers'][whole_coef]
                             for i, it in data[name].items()}
                      for name in data}
    print(f'== 文脈切替 [{label}]（big=文脈なし / mp=文脈あり、交絡に注意）')
    for th in (0.75, 0.5):
        for policy in ('chunk統一', '文全体統一',
                       '文脈あり文全体・なしチャンク',
                       '文脈ありチャンク・なし文全体'):
            agg = []
            for seed in range(3):
                tot = collections.Counter()
                both = 0
                for name in ('big', 'mp'):
                    if policy == 'chunk統一':
                        outs = chunk_results[(seed, th, name)]
                    elif policy == '文全体統一':
                        outs = whole_outs[name]
                    elif policy == '文脈あり文全体・なしチャンク':
                        outs = whole_outs[name] if name == 'mp' \
                            else chunk_results[(seed, th, name)]
                    else:
                        outs = chunk_results[(seed, th, name)] \
                            if name == 'mp' else whole_outs[name]
                    m = sentence_metrics(name, data[name], outs)
                    for k in ('exact', 'err', 'high', 'allkana', 'fix',
                              'brk', 'weighted', 'rescued', 'newhigh'):
                        tot[k] += m[k]
                    both += m['both'] or 0
                agg.append((tot, both))
            def rng2(key):
                vals = [a[0][key] for a in agg]
                return (f"{min(vals)}-{max(vals)}"
                        if min(vals) != max(vals) else str(vals[0]))
            print(f'  p>{th} {policy}: 合算exact {rng2("exact")} '
                  f'誤{rng2("err")} 高い{rng2("high")} 全部かな{rng2("allkana")} '
                  f'直し{rng2("fix")}/壊し{rng2("brk")} 重み付き{rng2("weighted")} '
                  f'対両側{agg[0][1]}/126')


# ---------- 1. seg再結合 × 文脈切替 ----------
def run_seg_switch():
    print('== 1. multi+seg3 チャンク + 文脈切替')
    data = load_data()
    build_candidates(data, 'multi+seg3')
    for name, items in data.items():
        ex, hex_, nh = reachability(items)
        print(f'  {name} 到達性exact {ex}/{len(items)} 高い{nh}中 {hex_}')
    results = evaluate_chunks(data, 'seg3')
    evaluate_switch(data, results, 'seg3チャンク')
    return data, results


# ---------- 2. 辺offset後の先生経路でチャンク候補を作り直す ----------
def train_offset_weights(data, coef=PRIMARY, epochs=2, lr=0.05, shrink=0.999):
    """multi_teacher_shadow.run_edge_offset と同じ学習で fold別平均重みを返す。"""
    for items in data.values():
        for it in items.values():
            if 'phi' not in it:
                it['phi'] = {e: edge_phi(e, it['row']['reading'])
                             for e in it['edges']}
                it['gold_path'] = gold_tiling(it)
                by_start = collections.defaultdict(list)
                for idx, e in enumerate(it['edges']):
                    by_start[e[0]].append(idx)
                it['by_start_idx'] = by_start

    def fast_best(it, scores):
        n = it['n']
        best = [-1e18] * (n + 1)
        best[0] = 0.0
        back = [None] * (n + 1)
        for pos in range(n):
            if best[pos] <= -1e17:
                continue
            for idx in it['by_start_idx'].get(pos, []):
                e = it['edges'][idx]
                v = best[pos] + scores[idx]
                if v > best[e[1]]:
                    best[e[1]] = v
                    back[e[1]] = (pos, e)
        if back[n] is None:
            return []
        path, j = [], n
        while j > 0:
            pos, e = back[j]
            path.append(e)
            j = pos
        return path[::-1]

    weights = {}
    for fold in range(5):
        w = collections.defaultdict(float)
        wsum = collections.defaultdict(float)
        steps = 0
        train = []
        for nm, its in data.items():
            for i, it in its.items():
                if fold_of(nm, it['row'].get('pair', i), 0) != fold \
                        and it['gold_path'] is not None:
                    train.append(it)
        for _ in range(epochs):
            for it in train:
                scores = [it['score_by_coef'][coef][e]
                          + sum(w[f] for f in it['phi'][e])
                          for e in it['edges']]
                pred = fast_best(it, scores)
                if path_surface(pred) != path_surface(it['gold_path']):
                    for e in it['gold_path']:
                        for f in it['phi'][e]:
                            w[f] += lr
                    for e in pred:
                        for f in it['phi'][e]:
                            w[f] -= lr
                    for f in list(w):
                        w[f] = max(-2.0, min(2.0, w[f] * shrink))
                steps += 1
                for f, v in w.items():
                    wsum[f] += v
        weights[fold] = {f: v / max(steps, 1) for f, v in wsum.items()}
        top = sorted(weights[fold].items(), key=lambda x: -abs(x[1]))[:5]
        print(f'  offset fold{fold} 上位素性: '
              + ', '.join(f'{f}:{v:+.3f}' for f, v in top))
    return weights


def apply_offset(data, weights):
    """offset補正後の先生経路・スコア・共通境界区間へ差し替える。"""
    for name, items in data.items():
        for i, it in items.items():
            w = weights[fold_of(name, it['row'].get('pair', i), 0)]
            offset = {e: sum(w.get(f, 0.0) for f in it['phi'][e])
                      for e in it['edges']}
            it['score_by_coef'] = {
                coef: {e: s + offset[e] for e, s in scores.items()}
                for coef, scores in it['score_by_coef'].items()}
            it['teacher_paths'] = {}
            for coef in COEFS:
                scores = [it['score_by_coef'][coef][e] for e in it['edges']]
                it['teacher_paths'][coef] = best_path(it['n'], it['edges'],
                                                      scores) or []
            it['teachers'] = {c: path_surface(p)
                              for c, p in it['teacher_paths'].items()}
            it['score_of'] = it['score_by_coef'][PRIMARY]
            bound_sets = []
            for p in [it['classical']] + list(it['teacher_paths'].values()):
                bs = {0, it['n']}
                for s, e, _ in p:
                    bs.add(s)
                    bs.add(e)
                bound_sets.append(bs)
            common = sorted(set.intersection(*bound_sets))
            it['segments'] = list(zip(common, common[1:]))
            primary_scores = [it['score_of'][e] for e in it['edges']]
            it['fwd_t'], it['bwd_t'], it['best_t'] = forward_backward(
                it['n'], it['edges'], primary_scores)


def run_offset():
    print('== 2. 辺offset後の先生経路で multi+seg3 チャンクを作り直す')
    data = load_data()
    weights = train_offset_weights(data)
    apply_offset(data, weights)
    for name, items in data.items():
        for coef in (PRIMARY, -0.30):
            outs = {i: it['teachers'][coef] for i, it in items.items()}
            print(fmt(f'{name} 先生文全体+offset coef{coef}',
                      sentence_metrics(name, items, outs), len(items)))
    build_candidates(data, 'multi+seg3')
    for name, items in data.items():
        ex, hex_, nh = reachability(items)
        print(f'  {name} 到達性exact {ex}/{len(items)} 高い{nh}中 {hex_}')
    results = evaluate_chunks(data, 'offset+seg3')
    evaluate_switch(data, results, 'offset+seg3チャンク / mp文全体もoffset後')
    return data, results


# ---------- 3. 共通境界に縛られない候補生成 ----------
def build_boundary_candidates(data, max_classical_edges=3, max_reading=12,
                              k=3, min_score_diff=-12.0, source='seg'):
    """古典境界区間（最大3古典辺）内の seg k-best タイリングを候補化。

    共通境界区間より広い区間では、先生経路と境界が一致しない
    区切り変更を含む差分が候補になる。
    """
    for name, items in data.items():
        for i, it in items.items():
            r = it['row']
            base_ok = is_lenient(it['base'], r['exp'])
            screen = r.get('screen') or ''
            has_ctx = bool(screen or r.get('ctx'))
            classical = it['classical']
            # 古典表面の接頭辞（区間置換のラベル付け用）
            prefix = ['']
            for e in classical:
                prefix.append(prefix[-1] + e[2])
            cands = []
            for ci in range(len(classical)):
                for cj in range(ci + 1,
                                min(len(classical), ci + max_classical_edges) + 1):
                    a, b = classical[ci][0], classical[cj - 1][1]
                    if b - a > max_reading:
                        continue
                    c_edges = classical[ci:cj]
                    c_surf = ''.join(x[2] for x in c_edges)
                    c_score = sum(it['score_of'].get(e, -20.0) for e in c_edges)
                    c_cost = sum(it['costs'].get(e, 8000 * (e[1] - e[0]))
                                 for e in c_edges) / 1000.0
                    tilings = kbest_tilings(a, b, it['seg_edges'] if source == 'seg' else it['edges'],
                                            it['score_of'], k)
                    alt_list = []
                    for sc, surf, ed in tilings:
                        if nfkc(surf) == nfkc(c_surf):
                            continue
                        if is_lenient(surf, [c_surf]):
                            continue
                        if sc - c_score < min_score_diff:
                            continue
                        alt_list.append((sc, surf, ed))
                    for rank, (sc, t_surf, alt_edges) in enumerate(alt_list):
                        applied = prefix[ci] + t_surf + prefix[len(classical)][len(prefix[cj]):]
                        applied_ok = is_lenient(applied, r['exp'])
                        label = 1 if (applied_ok and not base_ok) else \
                            0 if (base_ok and not applied_ok) else -1
                        t_cost = sum(it['costs'].get(e, 8000 * (e[1] - e[0]))
                                     for e in alt_edges) / 1000.0
                        mm = []
                        for e in c_edges:
                            if e in it['score_of']:
                                mm.append(it['fwd_t'][e[0]] + it['score_of'][e]
                                          + it['bwd_t'][e[1]] - it['best_t'])
                        protected = any(
                            it['seg_sources'].get(e, set()) &
                            {'user_dictionary', 'learned_dictionary'}
                            for e in c_edges)
                        seg_ranks = [it['seg_rank'][e] for e in alt_edges
                                     if e in it['seg_rank']]
                        # 共通境界区間をまたぐか（新規性の素性）
                        crosses = 0.0
                        for x, y in it['segments']:
                            if a < x < b or a < y < b:
                                crosses = 1.0
                                break
                        feats = [
                            sc - c_score,
                            min(mm) if mm else 0.0,
                            sum(mm) / len(mm) if mm else 0.0,
                            c_cost - t_cost,
                            len(t_surf), len(c_surf), len(t_surf) - len(c_surf),
                            b - a, len(alt_edges), len(c_edges),
                            1.0 if [x[1] for x in alt_edges] !=
                            [x[1] for x in c_edges] else 0.0,
                            1.0 if t_surf and t_surf in screen else 0.0,
                            1.0 if c_surf and c_surf in screen else 0.0,
                            1.0 if has_ctx else 0.0,
                            a / max(it['n'], 1), it['n'] / 32.0,
                            1.0 if b == it['n'] else 0.0,
                            1.0 if DIGIT.search(c_surf + t_surf) else 0.0,
                            1.0 if t_surf and not KANJI.search(t_surf) else 0.0,
                            1.0 if c_surf and not KANJI.search(c_surf) else 0.0,
                            1.0 if (t_surf and t_surf in it['s9']
                                    and c_surf not in it['s9']) else 0.0,
                            1.0 if (c_surf and c_surf in it['s9']
                                    and t_surf not in it['s9']) else 0.0,
                            rank, len(alt_list), 1.0,
                            1.0, 0.0, 0.0,
                            min(seg_ranks) if seg_ranks else 200.0,
                            1.0 if protected else 0.0,
                            crosses, cj - ci,
                        ] + surface_kind(t_surf) + surface_kind(c_surf)
                        cands.append(dict(s=a, e=b, c_surf=c_surf,
                                          t_surf=t_surf, label=label,
                                          feats=feats, sources={'bnd'},
                                          ci=ci, cj=cj))
            it['cands'] = cands
    return data


def boundary_outs(items, probs, th):
    """確率降順の貪欲な非重複選択で区間置換を適用する。"""
    outs = {}
    adopted = collections.Counter()
    for i, it in items.items():
        ranked = sorted(
            ((probs.get(id(ch), 0.0), ch) for ch in it['cands']
             if probs.get(id(ch), 0.0) > th),
            key=lambda x: -x[0])
        taken = []
        used = [False] * len(it['classical'])
        for p, ch in ranked:
            if any(used[ci] for ci in range(ch['ci'], ch['cj'])):
                continue
            for ci in range(ch['ci'], ch['cj']):
                used[ci] = True
            taken.append(ch)
            adopted[ch['label']] += 1
        take = {ch['ci']: ch for ch in taken}
        parts = []
        ci = 0
        while ci < len(it['classical']):
            if ci in take:
                parts.append(take[ci]['t_surf'])
                ci = take[ci]['cj']
            else:
                parts.append(it['classical'][ci][2])
                ci += 1
        outs[i] = ''.join(parts)
    return outs, adopted


def boundary_reachability(items):
    """古典辺＋候補区間置換の組合せで正解表記に届くか。"""
    exact = high_exact = 0
    high_ids = {i for i, it in items.items()
                if is_high(it['base'], it['row']['exp'], it['pool']['rank'])}
    for i, it in items.items():
        cand_by_start = collections.defaultdict(list)
        for ch in it['cands']:
            cand_by_start[ch['ci']].append((ch['cj'], nfkc(ch['t_surf'])))
        ok = False
        for gold in it['row']['exp']:
            g = nfkc(gold)
            seen = {(0, 0)}
            stack = [(0, 0)]
            while stack and not ok:
                ci, gi = stack.pop()
                if ci == len(it['classical']) and gi == len(g):
                    ok = True
                    break
                if ci >= len(it['classical']):
                    continue
                moves = [(ci + 1, nfkc(it['classical'][ci][2]))]
                moves += cand_by_start.get(ci, [])
                for cj, surf in moves:
                    if g.startswith(surf, gi):
                        st = (cj, gi + len(surf))
                        if st not in seen:
                            seen.add(st)
                            stack.append(st)
            if ok:
                break
        exact += ok
        if i in high_ids:
            high_exact += ok
    return exact, high_exact, len(high_ids)


def run_boundary(max_edges=3, k=3, source='seg'):
    print(f'== 3. 共通境界に縛られない候補（古典最大{max_edges}辺・{source} k={k}）')
    data = load_data()
    build_boundary_candidates(data, max_classical_edges=max_edges, k=k, source=source)
    for name, items in data.items():
        ex, hex_, nh = boundary_reachability(items)
        print(f'  {name} 到達性exact {ex}/{len(items)} 高い{nh}中 {hex_}')
    results = evaluate_chunks(data, f'bnd{max_edges}k{k}{source}',
                              outs_fn=boundary_outs)
    evaluate_switch(data, results, f'bnd{max_edges}k{k}{source}チャンク')
    return data, results


def run_combined(use_offset=False, max_edges=3, source='seg', k=3):
    label = ('offset+' if use_offset else '') + f'seg3+bnd{max_edges}cross{source}k{k}'
    print(f'== 4. 併用 [{label}]（seg3候補＋共通境界をまたぐ候補のみ）')
    data = load_data()
    if use_offset:
        weights = train_offset_weights(data)
        apply_offset(data, weights)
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
                # boundary候補と素性次元をそろえる（crosses=0, 古典辺数）
                ch['feats'] = ch['feats'][:-8] + [0.0, ch['cj'] - ch['ci']] \
                    + ch['feats'][-8:]
                kept.append(ch)
            seg_cands[(name, i)] = kept
    build_boundary_candidates(data, max_classical_edges=max_edges, k=k, source=source)
    for name, items in data.items():
        for i, it in items.items():
            crossing = [ch for ch in it['cands'] if ch['feats'][-10] > 0]
            # seg候補と同一区間・同一表記は重複除去
            seen = {(ch['s'], ch['e'], nfkc(ch['t_surf']))
                    for ch in seg_cands[(name, i)]}
            crossing = [ch for ch in crossing
                        if (ch['s'], ch['e'], nfkc(ch['t_surf'])) not in seen]
            it['cands'] = seg_cands[(name, i)] + crossing
    for name, items in data.items():
        ex, hex_, nh = boundary_reachability(items)
        print(f'  {name} 到達性exact {ex}/{len(items)} 高い{nh}中 {hex_}')
    results = evaluate_chunks(data, label, outs_fn=boundary_outs)
    evaluate_switch(data, results, label + 'チャンク')
    return data, results


if __name__ == '__main__':
    which = sys.argv[1] if len(sys.argv) > 1 else 'all'
    if which in ('all', 'seg'):
        run_seg_switch()
    if which in ('all', 'offset'):
        run_offset()
    if which in ('all', 'boundary'):
        run_boundary()
    if which == 'boundary2':
        run_boundary(max_edges=2, k=3)
    if which == 'boundary4':
        run_boundary(max_edges=4, k=3)
    if which == 'combined':
        run_combined(use_offset=False)
    if which == 'offset-combined':
        run_combined(use_offset=True)
    if which == 'combined-lat':
        run_combined(use_offset=False, source='lat')
    if which == 'offset-combined-lat':
        run_combined(use_offset=True, source='lat')
    if which == 'combined-k8':
        run_combined(use_offset=False, k=8)
    if which == 'boundary-lat':
        run_boundary(source='lat')
