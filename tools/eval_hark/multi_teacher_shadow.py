#!/usr/bin/env python3
"""先生経路複数本・区間再結合・文脈切替・辺コストoffsetの影評価（2026-12-28）。

既定挙動は変えない。報告用80対は使わない。再推論はせず、既存の
Exner latfb辺スコアキャッシュを使う。

問い:
1. 先生経路1本（coef=-0.157）の差分チャンクに、係数違いの先生経路複数本と
   区間再結合（pool区間seg / 全ラティスlat の局所k-bestタイリング）を足すと、
   到達性とチャンク判別器の直し/壊し・高い誤りはどうなるか。
2. 文脈あり（最小対）では先生文全体、文脈なし（big）ではチャンク、という
   採用単位切替は、どちらか一方に統一するより良いか。
   注意: big=文脈なし、mp=文脈ありでデータセットと交絡するため、
   因果ではなく運用ポリシーの比較として読む。mp内 kind別も併記する。
3. 辺コスト改善として、Exner辺スコアへ表記型・読み長・かなfallback等の
   offsetを構造化パーセプトロンで学ぶと、OOFの先生経路は良くなるか。
   offsetは辺コストの補正（負=コスト増）に相当する。

判別器は chunk_diff_shadow と同じくロジスティック回帰、5-fold CV x 3seed、
big+mp合算学習、閾値 p>0.5 / p>0.75 を事前に固定して併記する。
"""
import collections
import math
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from chunk_diff_shadow import (best_path, classical_tiling, edge_cost,
                               fold_of, forward_backward, fmt,
                               sentence_metrics)
from lattice_teacher_shadow import SETS, is_exact, is_high, is_lenient, load_all, load_cache
from minimal_pairs import kana_kind
from s9_discriminator import predict, surface_kind, train_logreg
from s9_verify import load_s9
from ev2 import nfkc

KANJI = re.compile(r'[㐀-䶿一-鿿豈-﫿々]')
DIGIT = re.compile(r'[0-9０-９]')
COEFS = [0.0, -0.05, -0.157, -0.30, -0.60]
PRIMARY = -0.157


def path_surface(path):
    return ''.join(x[2] for x in path)


def segment_surface(path, a, b):
    return ''.join(x[2] for x in path if a <= x[0] and x[1] <= b)


def segment_edges(path, a, b):
    return [x for x in path if a <= x[0] and x[1] <= b]


def kbest_tilings(a, b, edges, score_of, k):
    """区間[a,b)をちょうど覆うタイリングの上位k件（表記で重複除去）。

    戻り値 [(score, surface, edges)] 降順。DPで各位置上位k件だけ保持する。
    """
    by_start = collections.defaultdict(list)
    for e in edges:
        if a <= e[0] < e[1] <= b:
            by_start[e[0]].append(e)
    best = {b: [(0.0, '', [])]}
    for pos in range(b - 1, a - 1, -1):
        cand = []
        for e in by_start.get(pos, []):
            for sc, surf, rest in best.get(e[1], []):
                cand.append((score_of.get(e, -20.0) + sc, e[2] + surf, [e] + rest))
        cand.sort(key=lambda x: -x[0])
        seen = set()
        kept = []
        for item in cand:
            key = nfkc(item[1])
            if key in seen:
                continue
            seen.add(key)
            kept.append(item)
            if len(kept) >= k:
                break
        best[pos] = kept
    return best.get(a, [])


def prepare(name):
    rows, pool, segs, draft, lat = load_all(name)
    cache = load_cache(name, 'latfb')
    s9 = load_s9(SETS[name]['s9'])
    seg_sources = {i: {} for i in rows}
    for line in open(SETS[name]['segments'], encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 12 or f[0] not in seg_sources:
            continue
        key = (int(f[1]), int(f[2]), f[4])
        seg_sources[f[0]].setdefault(key, set()).update(f[5].split('+'))
    items = {}
    n_fb = 0
    for i, r in rows.items():
        rec = cache[i]
        edges = rec['edges']
        costs = [lat[i].get(e) for e in edges]
        n = len(r['reading'])
        score_by_coef = {}
        teacher_paths = {}
        for coef in COEFS:
            scores = [sc + coef * edge_cost(c, e[0], e[1]) / 1000.0
                      for e, sc, c in zip(edges, rec['scores'], costs)]
            score_by_coef[coef] = {e: s for e, s in zip(edges, scores)}
            teacher_paths[coef] = best_path(n, edges, scores) or []
        classical = classical_tiling(r['reading'], pool[i]['final'], edges, costs)
        if classical is None:
            classical = sorted(set(draft[i]))
            n_fb += 1
        # 共通境界で区切る（古典＋全先生経路）
        bounds = {0, n}
        for p in [classical] + list(teacher_paths.values()):
            for s, e, _ in p:
                bounds.add(s)
                bounds.add(e)
        # 共通境界だけ残す: 全経路に現れる境界
        bound_sets = []
        for p in [classical] + list(teacher_paths.values()):
            bs = {0, n}
            for s, e, _ in p:
                bs.add(s)
                bs.add(e)
            bound_sets.append(bs)
        common = sorted(set.intersection(*bound_sets)) if bound_sets else [0, n]
        segments = list(zip(common, common[1:]))
        primary_scores = [score_by_coef[PRIMARY][e] for e in edges]
        fwd_t, bwd_t, best_t = forward_backward(n, edges, primary_scores)
        seg_edges = sorted(segs[i])
        items[i] = dict(
            row=r, pool=pool[i], classical=classical,
            base=path_surface(classical), segments=segments,
            teacher_paths=teacher_paths,
            teachers={c: path_surface(p) for c, p in teacher_paths.items()},
            edges=edges, seg_edges=seg_edges,
            score_of=score_by_coef[PRIMARY],
            score_by_coef=score_by_coef,
            costs={e: edge_cost(lat[i].get(e), e[0], e[1]) for e in edges},
            seg_rank={e: segs[i][e]['rank'] for e in seg_edges},
            seg_sources=seg_sources[i], s9=s9.get(i, {}).get('out', ''),
            fwd_t=fwd_t, bwd_t=bwd_t, best_t=best_t, n=n,
        )
    return items, n_fb


def build_candidates(data, mode):
    """mode別に各文の候補チャンクを作る。data[name][i]['cands']へ入れる。"""
    for name, items in data.items():
        for i, it in items.items():
            r = it['row']
            base_ok = is_lenient(it['base'], r['exp'])
            screen = r.get('screen') or ''
            has_ctx = bool(screen or r.get('ctx'))
            cands = []
            for a, b in it['segments']:
                c_edges = segment_edges(it['classical'], a, b)
                c_surf = ''.join(x[2] for x in c_edges)
                alts = {}  # nfkc(surf) -> dict

                def add(surf, alt_edges, source):
                    if nfkc(surf) == nfkc(c_surf):
                        return
                    key = nfkc(surf)
                    cur = alts.get(key)
                    if cur is None:
                        alts[key] = dict(surf=surf, edges=list(alt_edges),
                                         sources={source})
                    else:
                        cur['sources'].add(source)

                coefs = [PRIMARY] if mode == 'single' else COEFS
                for coef in coefs:
                    p = it['teacher_paths'][coef]
                    add(segment_surface(p, a, b), segment_edges(p, a, b),
                        f'coef{coef}')
                if mode in ('multi+seg3', 'multi+seg8'):
                    k = 3 if mode.endswith('3') else 8
                    for sc, surf, ed in kbest_tilings(a, b, it['seg_edges'],
                                                      it['score_of'], k):
                        add(surf, ed, 'seg')
                if mode in ('multi+lat3', 'multi+lat8'):
                    k = 3 if mode.endswith('3') else 8
                    for sc, surf, ed in kbest_tilings(a, b, it['edges'],
                                                      it['score_of'], k):
                        add(surf, ed, 'lat')
                # 候補を先生スコア順に並べ、順位を素性にする
                c_score = sum(it['score_of'].get(e, -20.0) for e in c_edges)
                c_cost = sum(it['costs'].get(e, 8000 * (e[1] - e[0]))
                             for e in c_edges) / 1000.0
                alt_list = []
                for alt in alts.values():
                    alt['score'] = sum(it['score_of'].get(e, -20.0)
                                       for e in alt['edges'])
                    alt_list.append(alt)
                alt_list.sort(key=lambda x: -x['score'])
                for rank, alt in enumerate(alt_list):
                    t_surf = alt['surf']
                    # 単独適用ラベル
                    parts = []
                    for x, y in it['segments']:
                        if x == a and y == b:
                            parts.append(t_surf)
                        else:
                            parts.append(segment_surface(it['classical'], x, y))
                    applied_ok = is_lenient(''.join(parts), r['exp'])
                    label = 1 if (applied_ok and not base_ok) else \
                        0 if (base_ok and not applied_ok) else -1
                    if is_lenient(t_surf, [c_surf]):
                        continue  # 表記ゆれだけは表記レイヤー
                    t_cost = sum(it['costs'].get(e, 8000 * (e[1] - e[0]))
                                 for e in alt['edges']) / 1000.0
                    # max-marginal: 古典辺の先生系での不利さ
                    mm = []
                    for e in c_edges:
                        if e in it['score_of']:
                            mm.append(it['fwd_t'][e[0]] + it['score_of'][e]
                                      + it['bwd_t'][e[1]] - it['best_t'])
                    protected = any(
                        it['seg_sources'].get(e, set()) &
                        {'user_dictionary', 'learned_dictionary'}
                        for e in c_edges)
                    seg_ranks = [it['seg_rank'][e] for e in alt['edges']
                                 if e in it['seg_rank']]
                    feats = [
                        alt['score'] - c_score,
                        min(mm) if mm else 0.0,
                        sum(mm) / len(mm) if mm else 0.0,
                        c_cost - t_cost,
                        len(t_surf), len(c_surf), len(t_surf) - len(c_surf),
                        b - a, len(alt['edges']), len(c_edges),
                        1.0 if [x[1] for x in alt['edges']] !=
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
                        rank, len(alt_list), len(alt['sources']),
                        1.0 if 'seg' in alt['sources'] else 0.0,
                        1.0 if 'lat' in alt['sources'] else 0.0,
                        sum(1 for s in alt['sources'] if s.startswith('coef')),
                        min(seg_ranks) if seg_ranks else 200.0,
                        1.0 if protected else 0.0,
                    ] + surface_kind(t_surf) + surface_kind(c_surf)
                    cands.append(dict(s=a, e=b, c_surf=c_surf, t_surf=t_surf,
                                      label=label, feats=feats,
                                      sources=alt['sources']))
            it['cands'] = cands
    return data


def reachability(items):
    exact = high_exact = 0
    high_ids = [i for i, it in items.items()
                if is_high(it['base'], it['row']['exp'], it['pool']['rank'])]
    for i, it in items.items():
        choices = []
        cand_by_seg = collections.defaultdict(set)
        for ch in it['cands']:
            cand_by_seg[(ch['s'], ch['e'])].add(nfkc(ch['t_surf']))
        for a, b in it['segments']:
            c = nfkc(segment_surface(it['classical'], a, b))
            choices.append({c} | cand_by_seg.get((a, b), set()))
        ok = False
        for gold in it['row']['exp']:
            g = nfkc(gold)
            seen = {(0, 0)}
            stack = [(0, 0)]
            while stack and not ok:
                idx, gi = stack.pop()
                if idx == len(choices) and gi == len(g):
                    ok = True
                    break
                if idx >= len(choices):
                    continue
                for surf in choices[idx]:
                    if g.startswith(surf, gi):
                        st = (idx + 1, gi + len(surf))
                        if st not in seen:
                            seen.add(st)
                            stack.append(st)
            if ok:
                break
        exact += ok
        if i in high_ids:
            high_exact += ok
    return exact, high_exact, len(high_ids)


def cv_probs(data, seed):
    all_cands = []
    for name, items in data.items():
        for i, it in items.items():
            group = it['row'].get('pair', i)
            for ch in it['cands']:
                all_cands.append((name, i, group, ch))
    probs = {}
    for fold in range(5):
        train = [(nm, i, ch) for nm, i, g, ch in all_cands
                 if fold_of(nm, g, seed) != fold and ch['label'] >= 0]
        test = [(nm, i, ch) for nm, i, g, ch in all_cands
                if fold_of(nm, g, seed) == fold]
        if not train or not test:
            continue
        X = np.array([ch['feats'] for _, _, ch in train], dtype=float)
        y = np.array([ch['label'] for _, _, ch in train], dtype=float)
        model = train_logreg(X, y)
        Xt = np.array([ch['feats'] for _, _, ch in test], dtype=float)
        for (nm, i, ch), p in zip(test, predict(model, Xt)):
            probs[id(ch)] = float(p)
    return probs


def chunk_outs(items, probs, th):
    outs = {}
    adopted = collections.Counter()
    for i, it in items.items():
        best_by_seg = {}
        for ch in it['cands']:
            p = probs.get(id(ch), 0.0)
            if p <= th:
                continue
            key = (ch['s'], ch['e'])
            if key not in best_by_seg or p > best_by_seg[key][0]:
                best_by_seg[key] = (p, ch)
        take = {}
        for key, (p, ch) in best_by_seg.items():
            take[key] = ch['t_surf']
            adopted[ch['label']] += 1
        parts = []
        for a, b in it['segments']:
            parts.append(take.get((a, b),
                                  segment_surface(it['classical'], a, b)))
        outs[i] = ''.join(parts)
    return outs, adopted


def run_modes():
    data = {}
    for name in ('big', 'mp'):
        items, n_fb = prepare(name)
        data[name] = items
        base_outs = {i: it['base'] for i, it in items.items()}
        print(fmt(f'{name} 古典(代替{n_fb}件)',
                  sentence_metrics(name, items, base_outs), len(items)))
        for coef in COEFS:
            outs = {i: it['teachers'][coef] for i, it in items.items()}
            print(fmt(f'{name} 先生文全体 coef{coef}',
                      sentence_metrics(name, items, outs), len(items)))
    results = {}
    for mode in ('single', 'multi', 'multi+seg3', 'multi+lat3',
                 'multi+seg8', 'multi+lat8'):
        build_candidates(data, mode)
        print(f'== mode {mode}')
        for name, items in data.items():
            ex, hex_, nh = reachability(items)
            lab = collections.Counter(ch['label'] for it in items.values()
                                      for ch in it['cands'])
            print(f'  {name} 到達性exact {ex}/{len(items)} '
                  f'高い{nh}中 {hex_} | 候補{sum(lab.values())} '
                  f'直し{lab[1]}/壊し{lab[0]}/中立{lab[-1]}')
        probs_by_seed = {seed: cv_probs(data, seed) for seed in range(3)}
        for th in (0.75, 0.5):
            for name in ('big', 'mp'):
                ms = []
                for seed in range(3):
                    probs = probs_by_seed[seed]
                    outs, adopted = chunk_outs(data[name], probs, th)
                    m = sentence_metrics(name, data[name], outs)
                    ms.append(m)
                    if mode == 'multi+lat3':
                        results.setdefault((seed, th, name), outs)
                def rng(key):
                    vals = [m[key] for m in ms]
                    return f"{min(vals)}-{max(vals)}" if min(vals) != max(vals) else str(vals[0])
                print(f'  {name} p>{th} exact {rng("exact")} 誤{rng("err")} '
                      f'高い{rng("high")} 全部かな{rng("allkana")} '
                      f'直し{rng("fix")}/壊し{rng("brk")} 重み付き{rng("weighted")} '
                      f'高い救済{rng("rescued")}/新規{rng("newhigh")}'
                      + (f' 対両側{rng("both")}/126' if name == 'mp' else ''))
    # 文脈切替ポリシー（multi+lat3 のチャンク結果を使う）
    print('== 文脈切替ポリシー（big=文脈なし / mp=文脈あり、交絡に注意）')
    for th in (0.75, 0.5):
        for coef in (PRIMARY, -0.30):
            for policy in ('chunk統一', '文全体統一', '文脈あり文全体・なしチャンク',
                           '文脈ありチャンク・なし文全体'):
                agg = []
                for seed in range(3):
                    tot = collections.Counter()
                    both = 0
                    for name in ('big', 'mp'):
                        if policy == 'chunk統一':
                            outs = results[(seed, th, name)]
                        elif policy == '文全体統一':
                            outs = {i: it['teachers'][coef]
                                    for i, it in data[name].items()}
                        elif policy == '文脈あり文全体・なしチャンク':
                            outs = ({i: it['teachers'][coef]
                                     for i, it in data[name].items()}
                                    if name == 'mp' else results[(seed, th, name)])
                        else:
                            outs = (results[(seed, th, name)] if name == 'mp'
                                    else {i: it['teachers'][coef]
                                          for i, it in data[name].items()})
                        m = sentence_metrics(name, data[name], outs)
                        for k in ('exact', 'err', 'high', 'allkana', 'fix',
                                  'brk', 'weighted', 'rescued', 'newhigh'):
                            tot[k] += m[k]
                        if m['both']:
                            both += m['both']
                    agg.append((tot, both))
                def rng2(key):
                    vals = [a[0][key] for a in agg]
                    return f"{min(vals)}-{max(vals)}" if min(vals) != max(vals) else str(vals[0])
                print(f'  p>{th} coef{coef} {policy}: 合算exact {rng2("exact")} '
                      f'誤{rng2("err")} 高い{rng2("high")} 全部かな{rng2("allkana")} '
                      f'直し{rng2("fix")}/壊し{rng2("brk")} 重み付き{rng2("weighted")} '
                      f'対両側{agg[0][1]}/126')
    # mp内 kind別（文全体 vs チャンク）
    print('== mp kind別（coef-0.30文全体 vs multi+lat3チャンク p>0.5、seed0）')
    for kind in sorted({it['row'].get('kind') for it in data['mp'].values()}):
        sub = {i: it for i, it in data['mp'].items()
               if it['row'].get('kind') == kind}
        if not sub:
            continue
        whole = {i: it['teachers'][-0.30] for i, it in sub.items()}
        chunk = {i: results[(0, 0.5, 'mp')][i] for i in sub}
        print(fmt(f'  {kind} 文全体', sentence_metrics('mp', sub, whole), len(sub)))
        print(fmt(f'  {kind} チャンク', sentence_metrics('mp', sub, chunk), len(sub)))
    return data


# ---------- 辺コストoffset学習 ----------
COLLOQUIAL = ['んだけど', 'んだよね', 'んだよ', 'じゃん', 'ちゃう', 'ちゃった',
              'てる', 'てた', 'てく', 'だよ', 'だね', 'よね', 'かも', 'かな',
              'っす', 'みたい', 'っぽい', 'すぎ', 'くらい', 'ほど', 'なんて']


def edge_phi(edge, reading):
    s, e, surf = edge
    rd = reading[s:e]
    feats = ['bias']
    feats.append('len=' + str(min(e - s, 6)))
    for k, v in zip(('hira', 'kata', 'kanji', 'digit', 'alpha', 'other'),
                    surface_kind(surf)):
        if v:
            feats.append('type=' + k)
    if surf == rd:
        feats.append('fallback_kana')
    if len(surf) == 1 and KANJI.search(surf):
        feats.append('single_kanji')
    if DIGIT.search(surf):
        feats.append('digit_surf')
    if rd and rd[-1] in 'はがをにへとのも':
        feats.append('ends_particle')
    if rd and rd[0] in 'はがをにへとのも':
        feats.append('starts_particle')
    for pat in COLLOQUIAL:
        if rd.endswith(pat) and len(rd) > len(pat):
            feats.append('col=' + pat)
            break
    return feats


def gold_tiling(item):
    """正解表記の最安タイリング（辺列）。無ければNone。"""
    best = None
    for gold in item['row']['exp']:
        p = classical_tiling(item['row']['reading'], gold,
                             item['edges'],
                             [item['costs'][e] for e in item['edges']])
        if p is not None:
            c = sum(item['costs'][e] for e in p)
            if best is None or c < best[0]:
                best = (c, p)
    return best[1] if best else None


def run_edge_offset(data):
    print('== 辺コストoffset（構造化パーセプトロン、OOF）')
    # 全件の辺phiとgoldを前計算
    for name, items in data.items():
        for it in items.values():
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
        path = []
        j = n
        while j > 0:
            pos, e = back[j]
            path.append(e)
            j = pos
        return path[::-1]
    for coef in (PRIMARY, -0.30):
        for epochs, lr, shrink in ((2, 0.05, 0.999),):
            outs_by_name = {}
            for name, items in data.items():
                outs = {}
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
                    for ep in range(epochs):
                        for it in train:
                            scores = []
                            for e in it['edges']:
                                scores.append(
                                    it['score_by_coef'][coef][e]
                                    + sum(w[f] for f in it['phi'][e]))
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
                    wavg = {f: v / max(steps, 1) for f, v in wsum.items()}
                    for i, it in items.items():
                        if fold_of(name, it['row'].get('pair', i), 0) != fold:
                            continue
                        scores = [it['score_by_coef'][coef][e]
                                  + sum(wavg.get(f, 0.0) for f in it['phi'][e])
                                  for e in it['edges']]
                        pred = fast_best(it, scores)
                        outs[i] = path_surface(pred) or it['base']
                outs_by_name[name] = outs
                print(fmt(f'  coef{coef} ep{epochs} lr{lr} {name} 先生文全体+offset',
                          sentence_metrics(name, items, outs), len(items)))


if __name__ == '__main__':
    data = run_modes()
    run_edge_offset(data)
