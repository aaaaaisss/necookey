#!/usr/bin/env python3
"""高い誤り30件以下へ: 候補単位を経路全体へ変える影評価（2026-12-28）。

既定挙動は変えない。報告用80対は使わない。再推論なし
（Exner latfbキャッシュ再利用）。ベースは前回最良級
辺offset後 seg3+bnd3crosslat+近傍both チャンク + 重なり束ね学習 wlogreg
（big p>0.75 高い80-82、p>0.5 高い75-77）。

問い: 区間置換の組合せでなく、経路全体を1候補として採用判定すると
複数区間同時修正が要る高い誤りに届くか。

文単位候補の生成（表記で重複除去、support=生成源の重なり）:
- teacher5: 係数違い先生経路5本（辺offset後）
- nbhd: 制約付きViterbi近傍経路（辺強制上位20＋辺禁止）
- latk: 全ラティスの先生スコア k-best 経路（k=10）
- segk: pool区間辺の先生スコア k-best 経路（k=10）
- chunkdp: チャンク候補の非重複組合せを先生スコア差-1.0/チャンクで
  DP k-best（k=10）した文。複数区間同時修正を1候補に束ねる形。

採用判定は文単位判別器（差分チャンク集約素性、wlogreg=同一文・
同ラベル候補数で学習重みを落とす、5-fold CV x 3seed、
p>0.75/p>0.5事前固定）。最高確率候補が閾値を超えたら文全体を置換。
比較として (a) チャンク採用のみ (b) 経路候補のみ
(c) 経路優先ハイブリッド（経路p>閾値なら経路、他はチャンク）
(d) 文脈切替（big=ハイブリッド / mp=先生文全体coef-0.30）を出す。

高い誤りの型別再分解も出す: 正解タイリング有無、古典との差分
チャンク数（1/2/3+）、単独チャンク・チャンク組合せ・経路候補集合の
どれで exact に届くか。
"""
import collections
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from boundary_free_shadow import (apply_offset, boundary_outs,
                                  boundary_reachability, evaluate_switch,
                                  load_data, train_offset_weights)
from chunk_diff_shadow import diff_chunks, fold_of, sentence_metrics
from constrained_viterbi_shadow import (build_base,
                                       build_neighborhood_candidates,
                                       cv_probs_mode, neighborhood_paths,
                                       train_weighted_logreg)
from lattice_teacher_shadow import is_exact, is_high, is_lenient
from multi_teacher_shadow import DIGIT, KANJI, kbest_tilings, path_surface
from s9_discriminator import predict, surface_kind
from ev2 import nfkc

KBEST = 10
CHUNK_PENALTY = 1.0


# ---------- 文単位候補の生成 ----------
def chunk_dp_surfaces(it, k=KBEST):
    """チャンク候補の非重複組合せ DP k-best。[(score, surf, [chunks])]"""
    m = len(it['classical'])
    by_ci = collections.defaultdict(list)
    for ch in it['cands']:
        by_ci[ch['ci']].append(ch)
    # best[ci] = [(score, surf, chunks)] ci以降の上位k
    best = {m: [(0.0, '', [])]}
    for ci in range(m - 1, -1, -1):
        cand = []
        base_surf = it['classical'][ci][2]
        for sc, surf, chs in best.get(ci + 1, []):
            cand.append((sc, base_surf + surf, chs))
        for ch in by_ci.get(ci, []):
            for sc, surf, chs in best.get(ch['cj'], []):
                cand.append((ch['feats'][0] - CHUNK_PENALTY + sc,
                             ch['t_surf'] + surf, [ch] + chs))
        cand.sort(key=lambda x: -x[0])
        seen, kept = set(), []
        for item in cand:
            key = nfkc(item[1])
            if key in seen:
                continue
            seen.add(key)
            kept.append(item)
            if len(kept) >= k:
                break
        best[ci] = kept
    return best.get(0, [])


def build_path_candidates(data):
    stats = collections.Counter()
    for name, items in data.items():
        for i, it in items.items():
            r = it['row']
            base_ok = is_lenient(it['base'], r['exp'])
            base_high = is_high(it['base'], r['exp'], it['pool']['rank'])
            screen = r.get('screen') or ''
            has_ctx = bool(screen or r.get('ctx'))
            bounds = [e[0] for e in it['classical']] + [it['n']]
            raw = []  # (surf, path or None, chunks or None, source, dev)
            for coef, p in it['teacher_paths'].items():
                if p:
                    raw.append((path_surface(p), p, None,
                                f'teacher{coef}', 0.0))
            for path, kind, dev in neighborhood_paths(it, 'both'):
                raw.append((path_surface(path), path, None,
                            f'nbhd-{kind}', dev))
            for sc, surf, edges in kbest_tilings(
                    0, it['n'], it['edges'], it['score_of'], KBEST):
                raw.append((surf, edges, None, 'latk',
                            it['best_t'] - sc))
            for sc, surf, edges in kbest_tilings(
                    0, it['n'], it['seg_edges'], it['score_of'], KBEST):
                raw.append((surf, edges, None, 'segk',
                            it['best_t'] - sc))
            for sc, surf, chs in chunk_dp_surfaces(it):
                if chs:
                    raw.append((surf, None, chs, 'chunkdp', -sc))
            # 表記で束ねる
            bundled = {}
            for surf, path, chs, source, dev in raw:
                if nfkc(surf) == nfkc(it['base']):
                    continue
                key = nfkc(surf)
                cur = bundled.get(key)
                if cur is None:
                    bundled[key] = dict(surf=surf, path=path, chunks=chs,
                                        sources={source}, support=1,
                                        min_dev=dev)
                else:
                    cur['sources'].add(source)
                    cur['support'] += 1
                    cur['min_dev'] = min(cur['min_dev'], dev)
                    if cur['path'] is None and path is not None:
                        cur['path'] = path
                    if cur['chunks'] is None and chs is not None:
                        cur['chunks'] = chs
            c_score = sum(it['score_of'].get(e, -20.0)
                          for e in it['classical'])
            c_cost = sum(it['costs'].get(e, 8000 * (e[1] - e[0]))
                         for e in it['classical']) / 1000.0
            c_bounds = {e[1] for e in it['classical']}
            pcands = []
            for b in bundled.values():
                surf = b['surf']
                if b['path'] is not None:
                    _, dchunks = diff_chunks(it['classical'], b['path'])
                    t_score = sum(it['score_of'].get(e, -20.0)
                                  for e in b['path'])
                    t_cost = sum(it['costs'].get(e, 8000 * (e[1] - e[0]))
                                 for e in b['path']) / 1000.0
                    p_bounds = {e[1] for e in b['path']}
                    n_edges = len(b['path'])
                else:
                    dchunks = [dict(s=ch['s'], e=ch['e'],
                                    c_surf=ch['c_surf'],
                                    t_surf=ch['t_surf'],
                                    c_edges=[], t_edges=[])
                               for ch in b['chunks']]
                    t_score = c_score + sum(ch['feats'][0]
                                            for ch in b['chunks'])
                    t_cost = c_cost
                    p_bounds = c_bounds
                    n_edges = len(it['classical'])
                if not dchunks:
                    continue
                chunk_diffs = []
                for dc in dchunks:
                    if dc['t_edges'] or dc['c_edges']:
                        chunk_diffs.append(
                            sum(it['score_of'].get(e, -20.0)
                                for e in dc['t_edges']) -
                            sum(it['score_of'].get(e, -20.0)
                                for e in dc['c_edges']))
                if not chunk_diffs and b['chunks']:
                    chunk_diffs = [ch['feats'][0] for ch in b['chunks']]
                span = sum(dc['e'] - dc['s'] for dc in dchunks)
                protected = any(
                    it['seg_sources'].get(e, set()) &
                    {'user_dictionary', 'learned_dictionary'}
                    for dc in dchunks for e in dc['c_edges'])
                applied_ok = is_lenient(surf, r['exp'])
                label = 1 if (applied_ok and not base_ok) else \
                    0 if (base_ok and not applied_ok) else -1
                src = b['sources']
                feats = [
                    t_score - c_score,
                    (t_score - c_score) / max(len(dchunks), 1),
                    min(chunk_diffs) if chunk_diffs else 0.0,
                    max(chunk_diffs) if chunk_diffs else 0.0,
                    c_cost - t_cost,
                    len(dchunks), span, span / max(it['n'], 1),
                    len(surf), len(surf) - len(it['base']),
                    n_edges - len(it['classical']),
                    len(c_bounds ^ p_bounds),
                    b['support'], len(src), -b['min_dev'],
                    1.0 if any(s.startswith('teacher') for s in src) else 0.0,
                    1.0 if 'teacher-0.157' in src else 0.0,
                    1.0 if 'teacher-0.3' in src else 0.0,
                    1.0 if any(s.startswith('nbhd') for s in src) else 0.0,
                    1.0 if 'latk' in src else 0.0,
                    1.0 if 'segk' in src else 0.0,
                    1.0 if 'chunkdp' in src else 0.0,
                    1.0 if has_ctx else 0.0,
                    it['n'] / 32.0,
                    1.0 if DIGIT.search(it['base'] + surf) else 0.0,
                    1.0 if surf and not KANJI.search(surf) else 0.0,
                    1.0 if it['base'] and not KANJI.search(it['base']) else 0.0,
                    1.0 if protected else 0.0,
                    1.0 if surf and surf in screen else 0.0,
                    1.0 if it['s9'] and nfkc(surf) == nfkc(it['s9']) else 0.0,
                    1.0 if dchunks[-1]['e'] == it['n'] else 0.0,
                    1.0 if dchunks[0]['s'] == 0 else 0.0,
                    sum(1 for ch in surf if KANJI.search(ch)) -
                    sum(1 for ch in it['base'] if KANJI.search(ch)),
                    (sum(1 for ch in surf if 'ぁ' <= ch <= 'ん') /
                     max(len(surf), 1) -
                     sum(1 for ch in it['base'] if 'ぁ' <= ch <= 'ん') /
                     max(len(it['base']), 1)),
                ] + surface_kind(surf) + surface_kind(it['base'])
                pcands.append(dict(surf=surf, label=label, feats=feats,
                                   sources=src, support=b['support'],
                                   n_chunks=len(dchunks),
                                   base_high=base_high,
                                   applied_high=is_high(
                                       surf, r['exp'], it['pool']['rank']),
                                   allkana=bool(KANJI.search(it['base']) and not KANJI.search(surf))))
            it['pcands'] = pcands
            stats[f'{name}_cands'] += len(pcands)
            stats[f'{name}_fix'] += sum(1 for c in pcands
                                        if c['label'] == 1)
            stats[f'{name}_brk'] += sum(1 for c in pcands
                                        if c['label'] == 0)
            stats[f'{name}_high_fix'] += sum(
                1 for c in pcands if c['base_high']
                and not c['applied_high'] and c['label'] == 1)
    for name in data:
        print(f'  {name} 経路候補{stats[f"{name}_cands"]} '
              f'直し{stats[f"{name}_fix"]}/壊し{stats[f"{name}_brk"]}/'
              f'高い単独救済{stats[f"{name}_high_fix"]}')
    return data


def path_reachability(items):
    exact = high_exact = 0
    high_ids = {i for i, it in items.items()
                if is_high(it['base'], it['row']['exp'], it['pool']['rank'])}
    for i, it in items.items():
        surfs = [it['base']] + [c['surf'] for c in it['pcands']]
        ok = any(is_exact(s, it['row']['exp']) for s in surfs)
        exact += ok
        if i in high_ids:
            high_exact += ok
    return exact, high_exact, len(high_ids)


# ---------- 高い誤りの型別再分解 ----------
def decompose_high(data):
    from multi_teacher_shadow import gold_tiling
    print('== 高い誤りの型別再分解（big）')
    items = data['big']
    cnt = collections.Counter()
    for i, it in items.items():
        if not is_high(it['base'], it['row']['exp'], it['pool']['rank']):
            continue
        cnt['total'] += 1
        gold = gold_tiling(it)
        if gold is None:
            cnt['経路なし'] += 1
            nch = None
        else:
            _, dchunks = diff_chunks(it['classical'], gold)
            nch = len(dchunks)
            cnt[f'差分{nch if nch < 3 else "3+"}チャンク'] += 1
        # 単独チャンク候補で exact に届くか
        bounds = [e[0] for e in it['classical']] + [it['n']]
        single = False
        for ch in it['cands']:
            parts = [e[2] for e in it['classical'][:ch['ci']]] + \
                [ch['t_surf']] + \
                [e[2] for e in it['classical'][ch['cj']:]]
            if is_exact(''.join(parts), it['row']['exp']):
                single = True
                break
        cnt['単独チャンクで届く' if single else '単独チャンクで届かない'] += 1
        # チャンク組合せ到達性は文単位で別途（boundary_reachability相当を
        # 個別に判定）
        cand_by_start = collections.defaultdict(list)
        for ch in it['cands']:
            cand_by_start[ch['ci']].append((ch['cj'], nfkc(ch['t_surf'])))
        combo = False
        for g0 in it['row']['exp']:
            g = nfkc(g0)
            seen, stack = {(0, 0)}, [(0, 0)]
            while stack and not combo:
                ci, gi = stack.pop()
                if ci == len(it['classical']) and gi == len(g):
                    combo = True
                    break
                if ci >= len(it['classical']):
                    continue
                moves = [(ci + 1, nfkc(it['classical'][ci][2]))] + \
                    cand_by_start.get(ci, [])
                for cj, surf in moves:
                    if g.startswith(surf, gi):
                        st = (cj, gi + len(surf))
                        if st not in seen:
                            seen.add(st)
                            stack.append(st)
            if combo:
                break
        cnt['チャンク組合せで届く' if combo else 'チャンク組合せで届かない'] += 1
        path_ok = any(is_exact(c['surf'], it['row']['exp'])
                      for c in it['pcands'])
        cnt['経路候補で届く' if path_ok else '経路候補で届かない'] += 1
        if combo and not single:
            cnt['複数チャンク組合せのみ'] += 1
        if path_ok and not combo:
            cnt['経路候補のみ（組合せ外）'] += 1
        if gold is not None and not combo and not path_ok:
            cnt['経路はあるが候補に無い'] += 1
    for k, v in cnt.most_common():
        print(f'  {k}: {v}')


# ---------- 文単位判別器 ----------
def cand_ok(c, multi_only=False, guard_allkana=False, no_kbest=False):
    if multi_only and c['n_chunks'] < 2:
        return False
    if guard_allkana and c.get('allkana'):
        return False
    if no_kbest and c['sources'] <= {'latk', 'segk'}:
        return False
    return True


def path_cv_probs(data, seed, multi_only=False, guard_allkana=False,
                  no_kbest=False):
    entries = []
    for name, items in data.items():
        for i, it in items.items():
            group = it['row'].get('pair', i)
            for c in it['pcands']:
                if not cand_ok(c, multi_only, guard_allkana, no_kbest):
                    continue
                entries.append((name, i, group, it, c))
    probs = {}
    for fold in range(5):
        train = [e for e in entries
                 if fold_of(e[0], e[2], seed) != fold and e[4]['label'] >= 0]
        test = [e for e in entries if fold_of(e[0], e[2], seed) == fold]
        if not train or not test:
            continue
        # wlogreg: 同一文・同ラベル候補数で重みを落とす
        label_counts = collections.Counter(
            (e[0], e[1], e[4]['label']) for e in train)
        extra_w = np.array([
            1.0 / math.sqrt(label_counts[(e[0], e[1], e[4]['label'])])
            for e in train])
        X = np.array([e[4]['feats'] for e in train], dtype=float)
        y = np.array([e[4]['label'] for e in train], dtype=float)
        model = train_weighted_logreg(X, y, extra_w)
        Xt = np.array([e[4]['feats'] for e in test], dtype=float)
        for e, p in zip(test, predict(model, Xt)):
            probs[id(e[4])] = float(p)
    return probs


def path_outs(items, probs, th, multi_only=False, guard_allkana=False,
              no_kbest=False):
    outs = {}
    for i, it in items.items():
        cands = [c for c in it['pcands']
                 if cand_ok(c, multi_only, guard_allkana, no_kbest)]
        if cands:
            best = max(cands, key=lambda c: probs.get(id(c), 0.0))
            if probs.get(id(best), 0.0) > th:
                outs[i] = best['surf']
                continue
        outs[i] = it['base']
    return outs


def fmt_rng(label, ms, name):
    def rng(key):
        vals = [m[key] for m in ms]
        return (f"{min(vals)}-{max(vals)}"
                if min(vals) != max(vals) else str(vals[0]))
    print(f'  [{label}] {name} exact {rng("exact")} 誤{rng("err")} '
          f'高い{rng("high")} 全部かな{rng("allkana")} '
          f'直し{rng("fix")}/壊し{rng("brk")} 重み付き{rng("weighted")} '
          f'高い救済{rng("rescued")}/新規{rng("newhigh")}'
          + (f' 対両側{rng("both")}/126' if name == 'mp' else ''))


def run():
    data = load_data()
    weights = train_offset_weights(data)
    apply_offset(data, weights)
    build_base(data)
    build_neighborhood_candidates(data, 'both')
    print('== チャンク到達性（ベース+近傍）')
    for name, items in data.items():
        ex, hex_, nh = boundary_reachability(items)
        print(f'  {name} 到達性exact {ex}/{len(items)} 高い{nh}中 {hex_}')
    print('== 経路候補の生成')
    build_path_candidates(data)
    for name, items in data.items():
        ex, hex_, nh = path_reachability(items)
        print(f'  {name} 経路到達性exact {ex}/{len(items)} 高い{nh}中 {hex_}')
    decompose_high(data)

    # チャンク側 wlogreg（比較・ハイブリッド用）
    chunk_probs = {seed: cv_probs_mode(data, seed, 'wlogreg')
                   for seed in range(3)}
    chunk_results = {}
    for th in (0.75, 0.5):
        for name in ('big', 'mp'):
            ms = []
            for seed in range(3):
                outs, _ = boundary_outs(data[name], chunk_probs[seed], th)
                chunk_results[(seed, th, name)] = outs
                ms.append(sentence_metrics(name, data[name], outs))
            fmt_rng(f'チャンクのみ p>{th}', ms, name)

    variants = [
        ('経路のみ', False, False, False),
        ('経路のみ+全部かなガード', False, True, False),
        ('経路のみ+ガード+kbest除外', False, True, True),
        ('経路のみ(複数区間限定)+ガード', True, True, False),
    ]
    for tag, multi_only, guard, no_kbest in variants:
        probs = {seed: path_cv_probs(data, seed, multi_only, guard, no_kbest)
                 for seed in range(3)}
        path_results = {}
        for th in (0.75, 0.5):
            for name in ('big', 'mp'):
                ms = []
                for seed in range(3):
                    outs = path_outs(data[name], probs[seed], th, multi_only,
                                     guard, no_kbest)
                    path_results[(seed, th, name)] = outs
                    ms.append(sentence_metrics(name, data[name], outs))
                fmt_rng(f'{tag} p>{th}', ms, name)
        # ハイブリッド: 経路p>thなら経路、他はチャンク
        hybrid_results = {}
        for th in (0.75, 0.5):
            for name in ('big', 'mp'):
                ms = []
                for seed in range(3):
                    outs = {}
                    for i, it in data[name].items():
                        p_out = path_results[(seed, th, name)][i]
                        outs[i] = p_out if nfkc(p_out) != nfkc(it['base']) \
                            else chunk_results[(seed, th, name)][i]
                    hybrid_results[(seed, th, name)] = outs
                    ms.append(sentence_metrics(name, data[name], outs))
                fmt_rng(f'ハイブリッド({tag}優先) p>{th}', ms, name)
        evaluate_switch(
            data, hybrid_results, f'ハイブリッド({tag})',
            whole_outs={name: {i: it['teachers'][-0.30]
                               for i, it in data[name].items()}
                        for name in data})


if __name__ == '__main__':
    run()
