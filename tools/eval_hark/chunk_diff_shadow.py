#!/usr/bin/env python3
"""先生Viterbi差分チャンク＋チャンク判別器の影検証（2026-12-28）。

手伝いAIの設計レビュー（ラティス作り直さない／替えるのは列挙と採用判定、
推奨A=先生Viterbi差分＋B=max-marginal素性）の反証可能な予測を測定する。
既定挙動は変えない（オフラインのみ、報告用80対は使わない、再推論なし）。

予測（レビュー側）:
 P1 到達性: 「古典1位＋先生差分の部分集合」の到達性 >= pool200再結合3875/4000、
    高い誤り中で届くもの 41 -> 60以上。
 P2 チャンク判定: 交差検証で重み付き（直し-2*壊し）が正、壊しは直しの1/3以下。
    ゲートは p>0.75、差分3チャンク以上・区切り変更は印だけ、一文2単位まで、
    保護区間（辞書・学習・確定・数字・画面表記そのもの）は判別器の前で硬く守る。
 P3 最小対の対両側が検証側でも 59->66 の半分以上残る（係数in-sample選択の検証）。
    ここでは設定値 cost_scale=-0.157（事前に固定された値）を主条件とし、
    係数掃引は感度確認として分けて出す。

方法:
- 先生経路: 全ラティス辺+かなフォールバック+seg辺（latfbキャッシュ、eval-out16）の
  Exner辺スコア + coef*adjustedScore/1000（コスト無し辺は8000*読み長と置く、
  lattice_teacher_shadow sweep と同じ慣例）でViterbi 1回。
  Exner点は固定したdraft・文脈の下で辺ごとに独立に出るため経路スコアは辺和に分解でき、
  Viterbiは厳密（draft依存性・辺順序不変性は別途実測しレポートに記録）。
- 古典経路: 現行final表記を読みへタイリングし直したもの（latfb辺で表記一致、
  コスト最小）。作れない件はdraftタイリングで代替し件数を出す。
- 差分チャンク: 古典・先生タイリングの共通境界で区切った差分区間。
  到達性はチャンクごとに古典/先生どちらかを選ぶ組合せで正解（exact/lenient）が
  作れるかをDPで判定（辺単位の細かい混ぜ合わせは数えない）。
- max-marginal: 先生スコア系（Exner+coef*cost）と古典コスト系（-cost/1000）の
  前向き・後ろ向きDPから、古典辺・先生辺の「含む最良経路 - 全体最良」を素性化。
  先生辺は先生スコア系では定義上0になるため、古典辺側の値と古典コスト系での
  先生辺側の値が情報を持つ。
- 判別器: ロジスティック回帰（壊し2倍重み、s9_discriminator.train_logreg）。
  ラベルはチャンク単独適用でlenient判定が変わるか（直し=1/壊し=0、中立は学習除外）。
  CVは5-fold（bigは文単位、最小対は対単位）、big+最小対を合わせて学習し
  データセット別に文単位指標を出す。閾値・ゲート規則は事前に固定し掃引で選ばない
  （p>0.5/0.75は併記のみ）。

データ: lattice_teacher_shadow と同一（big4000左文脈なし現行pool200 final、
最小対調整用252件左+画面、notation除く）。S9出力は一致素性にのみ使う。

使い方: chunk_diff_shadow.py [coef ...]   # 既定 -0.157 -0.4 -0.6 -1.0
"""
import collections
import hashlib
import math
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from lattice_teacher_shadow import (load_all, load_cache, is_exact, is_lenient,
                                   is_high, SETS)
from minimal_pairs import kana_kind
from s9_discriminator import train_logreg, predict, surface_kind
from s9_verify import load_s9
from ev2 import nfkc

KANJI = re.compile(r'[㐀-䶿一-鿿豈-﫿々]')
DIGIT = re.compile(r'[0-9０-９]')


def edge_cost(cost, s, e):
    return cost if cost is not None else 8000 * (e - s)


def forward_backward(n, edges, scores):
    """max-marginal用: fwd[i]=0..i最良, bwd[i]=i..n最良, best=全体最良。"""
    by_start = collections.defaultdict(list)
    by_end = collections.defaultdict(list)
    for (s, e, surf), sc in zip(edges, scores):
        if 0 <= s < e <= n:
            by_start[s].append((e, sc))
            by_end[e].append((s, sc))
    fwd = [-1e18] * (n + 1)
    fwd[0] = 0.0
    for i in range(n):
        if fwd[i] <= -1e17:
            continue
        for e, sc in by_start[i]:
            if fwd[i] + sc > fwd[e]:
                fwd[e] = fwd[i] + sc
    bwd = [-1e18] * (n + 1)
    bwd[n] = 0.0
    for i in range(n - 1, -1, -1):
        for e, sc in by_start[i]:
            if bwd[e] > -1e17 and sc + bwd[e] > bwd[i]:
                bwd[i] = sc + bwd[e]
    return fwd, bwd, fwd[n]


def best_path(n, edges, scores):
    by_start = collections.defaultdict(list)
    for (s, e, surf), sc in zip(edges, scores):
        if 0 <= s < e <= n:
            by_start[s].append((e, surf, sc))
    best = [-1e18] * (n + 1)
    best[0] = 0.0
    back = [None] * (n + 1)
    for i in range(n):
        if best[i] <= -1e17:
            continue
        for e, surf, sc in by_start[i]:
            v = best[i] + sc
            if v > best[e]:
                best[e] = v
                back[e] = (i, surf)
    if back[n] is None:
        return None
    path = []
    j = n
    while j > 0:
        i, surf = back[j]
        path.append((i, j, surf))
        j = i
    return path[::-1]


def classical_tiling(reading, final, edges, costs):
    """final表記を読みへタイリング（表記一致・コスト最小）。作れなければNone。"""
    n = len(reading)
    target = nfkc(final)
    by_start = collections.defaultdict(list)
    for (s, e, surf), cost in zip(edges, costs):
        if 0 <= s < e <= n:
            by_start[s].append((e, surf, edge_cost(cost, s, e)))
    # DP over (reading pos, target pos), minimize cost
    INF = float('inf')
    dist = {(0, 0): 0}
    back = {}
    for pos in range(n + 1):
        for (p, g), d in list(dist.items()):
            if p != pos:
                continue
            for e, surf, c in by_start.get(p, []):
                ns = nfkc(surf)
                if target.startswith(ns, g):
                    st = (e, g + len(ns))
                    if d + c < dist.get(st, INF):
                        dist[st] = d + c
                        back[st] = ((p, g), (p, e, surf))
    end = (n, len(target))
    if end not in dist:
        return None
    path = []
    st = end
    while st != (0, 0):
        prev, edge = back[st]
        path.append(edge)
        st = prev
    return path[::-1]


def diff_chunks(classical_path, teacher_path):
    """共通境界で区切った差分チャンク列。各要素は
    dict(s,e,c_edges,t_edges,c_surf,t_surf) で、一致区間は含めない。
    全区間列（一致含む）は segments として別に返す。"""
    c_bounds = {0}
    for s, e, _ in classical_path:
        c_bounds.add(e)
    t_bounds = {0}
    for s, e, _ in teacher_path:
        t_bounds.add(e)
    common = sorted(c_bounds & t_bounds)
    segments = []  # (s, e, c_edges, t_edges)
    for a, b in zip(common, common[1:]):
        ce = [x for x in classical_path if a <= x[0] and x[1] <= b]
        te = [x for x in teacher_path if a <= x[0] and x[1] <= b]
        segments.append((a, b, ce, te))
    chunks = []
    for idx, (a, b, ce, te) in enumerate(segments):
        c_surf = ''.join(x[2] for x in ce)
        t_surf = ''.join(x[2] for x in te)
        if nfkc(c_surf) == nfkc(t_surf):
            continue
        chunks.append(dict(seg_idx=idx, s=a, e=b, c_edges=ce, t_edges=te,
                           c_surf=c_surf, t_surf=t_surf))
    return segments, chunks


def combo_reachable(segments, exp, lenient=False):
    """チャンク単位の組合せで正解が作れるか。lenient時はかな化許容で判定するため
    全組合せ列挙が要るが、差分チャンク数が多い件は上限で打ち切る。"""
    choices = []
    for a, b, ce, te in segments:
        c = nfkc(''.join(x[2] for x in ce))
        t = nfkc(''.join(x[2] for x in te))
        choices.append({c, t})
    for gold in exp:
        g = nfkc(gold)
        seen = {(0, 0)}
        stack = [(0, 0)]
        while stack:
            i, gi = stack.pop()
            if i == len(choices) and gi == len(g):
                return True
            if i >= len(choices):
                continue
            for surf in choices[i]:
                if g.startswith(surf, gi):
                    st = (i + 1, gi + len(surf))
                    if st not in seen:
                        seen.add(st)
                        stack.append(st)
    if not lenient:
        return False
    # lenient: 差分チャンクだけ列挙（一致区間は固定）。多すぎる件は数えない。
    diff_idx = [i for i, ch in enumerate(choices) if len(choices[i]) > 1]
    if len(diff_idx) > 16:
        return False
    base = [next(iter(ch)) if len(ch) == 1 else None for ch in choices]
    for mask in range(1 << len(diff_idx)):
        parts = list(base)
        for k, i in enumerate(diff_idx):
            parts[i] = sorted(choices[i])[mask >> k & 1]
        if is_lenient(''.join(parts), exp):
            return True
    return False


def prepare(name, coef):
    """1データセット分の古典/先生経路・チャンク・素性を構築する。"""
    rows, pool, segs, draft, lat = load_all(name)
    cache = load_cache(name, 'latfb')
    s9 = load_s9(SETS[name]['s9'])
    # seg辺の出典（保護判定用）
    seg_sources = {}
    for i in rows:
        seg_sources[i] = {}
    # segments.tsv の sources は load_segments が落とすため直接読む
    from lattice_teacher_shadow import SETS as _S
    for line in open(_S[name]['segments'], encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 12 or f[0] not in seg_sources:
            continue
        key = (int(f[1]), int(f[2]), f[4])
        seg_sources[f[0]].setdefault(key, set()).update(f[5].split('+'))
    items = {}
    n_fallback_tiling = 0
    for i, r in rows.items():
        rec = cache[i]
        edges = rec['edges']
        costs = [lat[i].get(e) for e in edges]
        n = len(r['reading'])
        t_scores = [sc + coef * edge_cost(c, e[0], e[1]) / 1000.0
                    for e, sc, c in zip(edges, rec['scores'], costs)]
        c_scores = [-edge_cost(c, e[0], e[1]) / 1000.0
                    for e, c in zip(edges, costs)]
        teacher_path = best_path(n, edges, t_scores)
        final = pool[i]['final']
        classical_path = classical_tiling(r['reading'], final, edges, costs)
        if classical_path is None:
            classical_path = sorted(set(draft[i]))
            n_fallback_tiling += 1
        if teacher_path is None:
            teacher_path = classical_path
        score_of = {e: (ts, cs) for e, ts, cs in zip(edges, t_scores, c_scores)}
        fwd_t, bwd_t, best_t = forward_backward(n, edges, t_scores)
        fwd_c, bwd_c, best_c = forward_backward(n, edges, c_scores)

        def mm(edge, which):
            s, e, _ = edge
            if edge not in score_of:
                return None
            ts, cs = score_of[edge]
            if which == 't':
                return fwd_t[s] + ts + bwd_t[e] - best_t
            return fwd_c[s] + cs + bwd_c[e] - best_c

        segments, chunks = diff_chunks(classical_path, teacher_path)
        base = ''.join(x[2] for x in classical_path)
        base_ok = is_lenient(base, r['exp'])
        screen = r.get('screen') or ''
        has_ctx = bool(screen or r.get('ctx'))
        for ci, ch in enumerate(chunks):
            # 単独適用ラベル
            parts = []
            for a, b, ce, te in segments:
                if a == ch['s'] and b == ch['e']:
                    parts.append(ch['t_surf'])
                else:
                    parts.append(''.join(x[2] for x in ce))
            applied = ''.join(parts)
            applied_ok = is_lenient(applied, r['exp'])
            ch['label'] = 1 if (applied_ok and not base_ok) else \
                0 if (base_ok and not applied_ok) else -1
            ch['lenient_same'] = is_lenient(ch['t_surf'], [ch['c_surf']]) \
                if ch['c_surf'] and ch['t_surf'] else False
            c_mm_t = [mm(e, 't') for e in ch['c_edges']]
            t_mm_c = [mm(e, 'c') for e in ch['t_edges']]
            c_mm_t = [x for x in c_mm_t if x is not None]
            t_mm_c = [x for x in t_mm_c if x is not None]
            t_score = sum(score_of[e][0] for e in ch['t_edges'] if e in score_of)
            c_score = sum(score_of[e][0] for e in ch['c_edges'] if e in score_of)
            t_cost = sum(edge_cost(lat[i].get(e), e[0], e[1])
                         for e in ch['t_edges']) / 1000.0
            c_cost = sum(edge_cost(lat[i].get(e), e[0], e[1])
                         for e in ch['c_edges']) / 1000.0
            protected = any(
                seg_sources[i].get(e, set()) &
                {'user_dictionary', 'learned_dictionary'}
                for e in ch['c_edges'])
            ch['protected'] = protected
            ch['digit'] = bool(DIGIT.search(ch['c_surf'] + ch['t_surf']))
            # 数字列そのものが変わる場合だけ（助数詞等の直しは止めない）
            ch['digit_change'] = (
                ''.join(DIGIT.findall(ch['c_surf']))
                != ''.join(DIGIT.findall(ch['t_surf'])))
            ch['c_in_screen'] = bool(ch['c_surf']) and ch['c_surf'] in screen
            ch['boundary_change'] = (
                [x[1] for x in ch['c_edges']] != [x[1] for x in ch['t_edges']])
            s9_out = s9.get(i, {}).get('out', '')
            ch['feats'] = [
                t_score - c_score,
                min(c_mm_t) if c_mm_t else 0.0,
                sum(c_mm_t) / len(c_mm_t) if c_mm_t else 0.0,
                min(t_mm_c) if t_mm_c else 0.0,
                c_cost - t_cost,
                len(ch['t_surf']), len(ch['c_surf']),
                len(ch['t_surf']) - len(ch['c_surf']),
                ch['e'] - ch['s'],
                len(ch['t_edges']), len(ch['c_edges']),
                1.0 if ch['boundary_change'] else 0.0,
                1.0 if ch['t_surf'] and ch['t_surf'] in screen else 0.0,
                1.0 if ch['c_in_screen'] else 0.0,
                1.0 if has_ctx else 0.0,
                ch['s'] / max(n, 1),
                n / 32.0,
                len(chunks),
                1.0 if len(chunks) >= 3 else 0.0,
                1.0 if ch['e'] == n else 0.0,
                1.0 if ch['digit'] else 0.0,
                1.0 if ch['t_surf'] and not KANJI.search(ch['t_surf']) else 0.0,
                1.0 if ch['c_surf'] and not KANJI.search(ch['c_surf']) else 0.0,
                1.0 if (ch['t_surf'] and ch['t_surf'] in s9_out
                        and ch['c_surf'] not in s9_out) else 0.0,
                1.0 if (ch['c_surf'] and ch['c_surf'] in s9_out
                        and ch['t_surf'] not in s9_out) else 0.0,
            ] + surface_kind(ch['t_surf']) + surface_kind(ch['c_surf'])
        items[i] = dict(row=r, pool=pool[i], segments=segments, chunks=chunks,
                        base=base, final=final,
                        teacher=''.join(x[2] for x in teacher_path))
    return items, n_fallback_tiling


def sentence_metrics(name, items, outs):
    exact = err = high = allkana = fix = brk = changed = rescued = newhigh = 0
    pairs = collections.defaultdict(list)
    for i, it in items.items():
        r, o, base = it['row'], outs[i], it['base']
        ex = is_exact(o, r['exp'])
        ok = is_lenient(o, r['exp'])
        exact += ex
        err += (not ok)
        h = is_high(o, r['exp'], it['pool']['rank'])
        high += h
        allkana += kana_kind(o, r['exp']) == 'all'
        if nfkc(o) != nfkc(base):
            changed += 1
            bok = is_lenient(base, r['exp'])
            if ok and not bok:
                fix += 1
            elif bok and not ok:
                brk += 1
            if is_high(base, r['exp'], it['pool']['rank']) and ok:
                rescued += 1
            if h and not is_high(base, r['exp'], it['pool']['rank']):
                newhigh += 1
        if 'pair' in r:
            pairs[r['pair']].append(ex)
    both = sum(1 for v in pairs.values() if len(v) == 2 and all(v)) if pairs else None
    return dict(exact=exact, err=err, high=high, allkana=allkana, fix=fix,
                brk=brk, weighted=fix - 2 * brk, changed=changed,
                rescued=rescued, newhigh=newhigh, both=both,
                npairs=len(pairs) if pairs else None)


def fmt(label, m, n):
    s = (f"{label}: exact {m['exact']}/{n} 誤{m['err']} 高い{m['high']} "
         f"全部かな{m['allkana']} | 変更{m['changed']} 直し{m['fix']}/壊し{m['brk']} "
         f"重み付き{m['weighted']} 高い救済{m['rescued']} 高い新規{m['newhigh']}")
    if m['both'] is not None:
        s += f" | 対両側 {m['both']}/{m['npairs']}"
    return s


def fold_of(dataset, group, seed=0):
    h = hashlib.md5(f'{seed}:{dataset}:{group}'.encode()).hexdigest()
    return int(h[:8], 16) % 5


def run(coef):
    print(f'== coef {coef}')
    data = {}
    for name in ('big', 'mp'):
        items, n_fb = prepare(name, coef)
        data[name] = items
        base_outs = {i: it['base'] for i, it in items.items()}
        teacher_outs = {i: it['teacher'] for i, it in items.items()}
        print(fmt(f'{name} 古典(final再タイリング, 代替{n_fb}件)',
                  sentence_metrics(name, items, base_outs), len(items)))
        print(fmt(f'{name} 先生文全体採用',
                  sentence_metrics(name, items, teacher_outs), len(items)))
        # P1 到達性
        reach_exact = reach_lenient = 0
        high_ids = [i for i, it in items.items()
                    if is_high(it['base'], it['row']['exp'], it['pool']['rank'])]
        reach_high = reach_high_lenient = 0
        for i, it in items.items():
            re_ = combo_reachable(it['segments'], it['row']['exp'])
            rl = re_ or combo_reachable(it['segments'], it['row']['exp'],
                                        lenient=True)
            reach_exact += re_
            reach_lenient += rl
            if i in high_ids:
                reach_high += re_
                reach_high_lenient += rl
        print(f'{name} P1到達性 チャンク組合せ exact {reach_exact}/{len(items)} '
              f'lenient {reach_lenient} | 高い{len(high_ids)}中 exact {reach_high} '
              f'lenient {reach_high_lenient}')
        nch = [len(it['chunks']) for it in items.values()]
        lab = collections.Counter(ch['label'] for it in items.values()
                                  for ch in it['chunks'])
        print(f'{name} 差分チャンク総数{sum(nch)} 件平均{sum(nch)/len(nch):.2f} '
              f'3以上{sum(1 for x in nch if x >= 3)}件 '
              f'ラベル 直し{lab[1]}/壊し{lab[0]}/中立{lab[-1]}')
    # P2/P3 チャンク判別器 CV（big+mp合算学習、seed 0..2）
    all_chunks = []
    for name in ('big', 'mp'):
        for i, it in data[name].items():
            group = it['row'].get('pair', i)
            for ch in it['chunks']:
                if ch['lenient_same']:
                    continue  # 表記ゆれだけの差分は表記レイヤー（学習・採用とも除外）
                all_chunks.append((name, i, group, ch))
    rules = {
        'p>0.75のみ': lambda ch, p, rank: p > 0.75,
        'p>0.5のみ': lambda ch, p, rank: p > 0.5,
        'p>0.75+保護': lambda ch, p, rank: p > 0.75 and not (
            ch['protected'] or ch['digit'] or ch['c_in_screen']),
        'p>0.75+保護+2単位まで': lambda ch, p, rank: p > 0.75 and rank < 2 and not (
            ch['protected'] or ch['digit'] or ch['c_in_screen']),
        'レビュー規則全部': lambda ch, p, rank: p > 0.75 and rank < 2 and not (
            ch['protected'] or ch['digit'] or ch['c_in_screen']
            or ch['boundary_change']),
        # 保護規則の内訳分離（どれが効いてどれが害か）
        'p>0.75+辞書学習のみ': lambda ch, p, rank: p > 0.75 and not ch['protected'],
        'p>0.75+数字のみ': lambda ch, p, rank: p > 0.75 and not ch['digit'],
        'p>0.75+画面表記のみ': lambda ch, p, rank: p > 0.75 and not ch['c_in_screen'],
        'p>0.75+区切り変更のみ': lambda ch, p, rank: p > 0.75 and not ch['boundary_change'],
        'p>0.75+数字列変化のみ': lambda ch, p, rank: p > 0.75 and not ch['digit_change'],
    }
    # レビュー規則全部には「差分3チャンク以上の文は印だけ」も含める（文単位で別途適用）
    for seed in range(3):
        probs = {}
        for fold in range(5):
            train = [(nm, i, ch) for nm, i, g, ch in all_chunks
                     if fold_of(nm, g, seed) != fold and ch['label'] >= 0]
            test = [(nm, i, ch) for nm, i, g, ch in all_chunks
                    if fold_of(nm, g, seed) == fold]
            X = np.array([ch['feats'] for _, _, ch in train], dtype=float)
            y = np.array([ch['label'] for _, _, ch in train], dtype=float)
            model = train_logreg(X, y)
            if test:
                Xt = np.array([ch['feats'] for _, _, ch in test], dtype=float)
                for (nm, i, ch), p in zip(test, predict(model, Xt)):
                    probs[id(ch)] = float(p)
        for rule_name, rule in rules.items():
            for name in ('big', 'mp'):
                outs = {}
                adopted = collections.Counter()
                for i, it in data[name].items():
                    cand = [ch for ch in it['chunks'] if not ch['lenient_same']]
                    cand_sorted = sorted(cand, key=lambda ch: -probs.get(id(ch), 0))
                    rank = {id(ch): k for k, ch in enumerate(cand_sorted)}
                    take = set()
                    if not (rule_name == 'レビュー規則全部' and len(cand) >= 3):
                        for ch in cand:
                            if rule(ch, probs.get(id(ch), 0.0), rank[id(ch)]):
                                take.add((ch['s'], ch['e']))
                                adopted[ch['label']] += 1
                    parts = []
                    for a, b, ce, te in it['segments']:
                        if (a, b) in take:
                            parts.append(''.join(x[2] for x in te))
                        else:
                            parts.append(''.join(x[2] for x in ce))
                    outs[i] = ''.join(parts)
                m = sentence_metrics(name, data[name], outs)
                print(fmt(f'  seed{seed} {name} {rule_name} '
                          f'(採用chunk 直し{adopted[1]}/壊し{adopted[0]}/中立{adopted[-1]})',
                          m, len(data[name])))


if __name__ == '__main__':
    coefs = [float(x) for x in sys.argv[1:]] or [-0.157, -0.4, -0.6, -1.0]
    for coef in coefs:
        run(coef)
