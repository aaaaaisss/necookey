#!/usr/bin/env python3
"""接頭Viterbi安定度・揺れの影評価（Hark提案の検証、2026-12-29）。

既定挙動は変えない（オフラインのみ、報告用80対は使わない、原文は
出力しない）。big4000 の既存 lattice.tsv / conn.tsv だけを使う。

定義:
- 接頭1位 P_k: 読み長 k=2..n について、終端が k 以下のノードだけで
  Viterbi を取り、文末接続コスト conn[r,0] を足して終端 k で閉じた
  経路。前向きDPは k によらないので1回だけ回し、位置ごとに閉じる。
  実機の打鍵ごと表示（並べ替え込み）とは別物である点に注意。
- 安定区間候補 g=(s,e,surf): P_k に連続して現れた区間。
  安定度 s_d = run のうち k>=e+d-1 を満たす連続打鍵数
  （Hark式 k>=i+d を i=e-1 で読んだもの。d=1 は区間が閉じた直後から、
  d=2 は1文字先まで生き残った時点から数える）。
- 最終1位 F: まずラティス1位（P_n）、ついで現行最終（pool200 final）。
  食い違い = g が F の区間列に無いこと。
- 区間の正誤: 正解表記をラティス辺+かなフォールバックでタイリング
  する経路の中に、その区間を含むものがあるか（代替表記含む）。
  表記ゆれ・部分かなはこの定義では誤り側に入りうる（近似と明記）。
- 戻す規則: s_d>=S の候補を重ならないよう貪欲に選び、
  Fの区間列のうち候補区間と重なる読み範囲だけを候補表記へ差し替える。
  F区間が部分的に重なる端の読み範囲は、その範囲の最良タイリング
  表記で埋める（局所スプライス。文全体の再変換はしない）。
- 揺れ: 位置 i を含む区間が P_k（k=i+1..n）で変わった回数。

見る数字:
1. 食い違い候補の接頭正解/F正解/両方/どちらも違う（d・s_run帯別）。
   区切り操作が要る誤りのうち安定接頭が正解な割合（予測2割以上）。
2. 戻す規則の直し/壊し生件数・壊し2倍・三分類・全部かな
   （予測 d>=2 で壊しは直しの1/3以下、d=1 は赤字）。
3. 揺れのAUC（区間誤り・文誤り）、古典マージン・判別器max pとの比較、
   既存素性に足した交差検証の伸び（予測 揺れAUC>古典マージン）。

使い方: prefix_stability_shadow.py
"""
import collections
import math
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                '..', 'eval_border'))
import numpy as np
from chip_cost_shadow import load_items, tiling_of, to_katakana
from chunk_diff_shadow import classical_tiling
from ev2 import nfkc
from lattice_teacher_shadow import SETS, is_exact, is_lenient
from minimal_pairs import kana_kind
from three_class_shadow import classify

T0 = time.time()
INF = 10 ** 15


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


def load_conn(path):
    conn = {}
    conflicts = 0
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 4:
            continue
        key = (int(f[1]), int(f[2]))
        v = int(f[3])
        old = conn.get(key)
        if old is None:
            conn[key] = v
        elif old != v:
            conflicts += 1
    return conn, conflicts


def load_pool_extra(path):
    d = {}
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) >= 7 and f[0] != 'id':
            d[f[0]] = dict(rank=int(f[3]), lattice=f[5], final=f[6])
    return d


class Sentence:
    """1文分のラティスDP（前向き・後ろ向き・接頭経路）。"""

    def __init__(self, nodes, conn, n):
        # nodes: [(s,e,surf,cost,l,r)] 重複は最小コストだけ残す
        dedup = {}
        for nd in nodes:
            if nd[1] <= nd[0] or nd[1] > n:
                continue
            key = (nd[0], nd[1], nd[2], nd[4], nd[5])
            old = dedup.get(key)
            if old is None or nd[3] < old[3]:
                dedup[key] = nd
        self.nodes = sorted(dedup.values(), key=lambda x: (x[0], x[1]))
        self.starts_l = collections.defaultdict(set)
        self.ends_r = collections.defaultdict(set)
        for nd in self.nodes:
            self.starts_l[nd[0]].add(nd[4])
            self.ends_r[nd[1]].add(nd[5])
        self.conn = conn
        self.n = n
        self.dp = [INF] * len(self.nodes)     # ノードまでの最小コスト（自コスト含む）
        self.prev = [-1] * len(self.nodes)
        self.bw = [INF] * len(self.nodes)     # ノードから文末まで（自コスト含む）
        self._forward()
        self._backward()
        self.span_totals = collections.defaultdict(list)
        for idx, (s, e, surf, cost, l, r) in enumerate(self.nodes):
            if self.dp[idx] < INF and self.bw[idx] < INF:
                self.span_totals[(s, e)].append(
                    (surf, self.dp[idx] + self.bw[idx] - cost))

    def _forward(self, forced=()):
        conn, nodes = self.conn, self.nodes
        dp = [INF] * len(nodes)
        prev = [-1] * len(nodes)
        best_at = collections.defaultdict(dict)  # pos -> r -> (cost, idx)
        trans = {}  # pos -> {l: (base, prev_idx)}
        for idx, (s, e, surf, cost, l, r) in enumerate(nodes):
            if forced and not self._allowed(s, e, surf, forced):
                continue
            if s == 0:
                base, pidx = conn.get((0, l), INF), -1
            else:
                if s not in trans:
                    # この時点で終端sのノードは全て処理済み
                    ls = self.starts_l[s]
                    trans[s] = {}
                    for ll in ls:
                        bb, pp = INF, -1
                        for pr, (pc, pi) in best_at[s].items():
                            v = pc + conn.get((pr, ll), INF)
                            if v < bb:
                                bb, pp = v, pi
                        trans[s][ll] = (bb, pp)
                base, pidx = trans[s].get(l, (INF, -1))
            if base >= INF:
                continue
            tot = base + cost
            dp[idx] = tot
            prev[idx] = pidx
            d = best_at[e]
            if r not in d or tot < d[r][0]:
                d[r] = (tot, idx)
        return dp, prev

    @staticmethod
    def _allowed(s, e, surf, forced):
        for fs, fe, fsurf in forced:
            if e <= fs or s >= fe:
                continue
            if (s, e, surf) == (fs, fe, fsurf):
                continue
            return False
        return True

    def _backward(self):
        conn, nodes, n = self.conn, self.nodes, self.n
        best_next = collections.defaultdict(dict)  # pos -> l -> min bw
        trans = {}  # pos -> {r: tail}
        for idx in range(len(nodes) - 1, -1, -1):
            s, e, surf, cost, l, r = nodes[idx]
            if e == n:
                tail = conn.get((r, 0), INF)
            else:
                if e not in trans:
                    rs = self.ends_r[e]
                    trans[e] = {}
                    for rr in rs:
                        trans[e][rr] = min(
                            (conn.get((rr, nl), INF) + nb
                             for nl, nb in best_next[e].items()),
                            default=INF)
                tail = trans[e].get(r, INF)
            if tail >= INF:
                continue
            self.bw[idx] = cost + tail
            d = best_next[s]
            if l not in d or self.bw[idx] < d[l]:
                d[l] = self.bw[idx]
        self.dp, self.prev = self._forward()

    def path_to(self, idx, prev=None):
        prev = self.prev if prev is None else prev
        path = []
        while idx >= 0:
            s, e, surf = self.nodes[idx][:3]
            path.append((s, e, surf))
            idx = prev[idx]
        return path[::-1]

    def prefix_path(self, k):
        """終端 k で閉じた接頭1位の区間列。無ければ None。"""
        best, best_idx = INF, -1
        for idx, (s, e, surf, cost, l, r) in enumerate(self.nodes):
            if e != k or self.dp[idx] >= INF:
                continue
            v = self.dp[idx] + self.conn.get((r, 0), INF)
            if v < best:
                best, best_idx = v, idx
        if best_idx < 0:
            return None
        return self.path_to(best_idx)

    def forced_path(self, forced):
        dp, prev = self._forward(forced=forced)
        best, best_idx = INF, -1
        for idx, (s, e, surf, cost, l, r) in enumerate(self.nodes):
            if e != self.n or dp[idx] >= INF:
                continue
            v = dp[idx] + self.conn.get((r, 0), INF)
            if v < best:
                best, best_idx = v, idx
        if best_idx < 0:
            return None
        return self.path_to(best_idx, prev)

    def segment_margin(self, seg):
        """区間 seg を通る最良経路と、同スパン別表記を通る最良経路の差。"""
        s, e, surf = seg
        mine, alt = INF, INF
        for nsurf, tot in self.span_totals.get((s, e), []):
            if nsurf == surf:
                mine = min(mine, tot)
            else:
                alt = min(alt, tot)
        if mine >= INF:
            return None
        if alt >= INF:
            return 99999
        return alt - mine


def gold_checker(reading, exp_list, edges):
    """区間が正解タイリングに含まれうるかの判定器を返す。"""
    n = len(reading)
    by_start = collections.defaultdict(list)
    for (s, e, surf) in edges:
        if 0 <= s < e <= n:
            by_start[s].append((e, nfkc(surf)))
    for i in range(n):
        by_start[i].append((i + 1, reading[i]))
        by_start[i].append((i + 1, to_katakana(reading[i])))
    checkers = []
    for exp0 in exp_list:
        exp = nfkc(exp0)
        fwd = {(0, 0)}
        for pos in range(n + 1):
            for (p, g) in list(fwd):
                if p != pos:
                    continue
                for e, surf in by_start.get(p, []):
                    if exp.startswith(surf, g):
                        fwd.add((e, g + len(surf)))
        bwd = {(n, len(exp))}
        for pos in range(n, -1, -1):
            for (p, g) in list(bwd):
                if p != pos:
                    continue
                for s in range(p):
                    for e, surf in by_start.get(s, []):
                        if e == p and g >= len(surf) and \
                                exp[g - len(surf):g] == surf:
                            bwd.add((s, g - len(surf)))
        checkers.append((exp, fwd, bwd))

    def correct(seg):
        s, e, surf = seg
        ns = nfkc(surf)
        for exp, fwd, bwd in checkers:
            g = 0
            while True:
                g = exp.find(ns, g)
                if g < 0:
                    break
                if (s, g) in fwd and (e, g + len(ns)) in bwd:
                    return True
                g += 1
        return False

    return correct


def auc(scores, labels):
    """Mann-Whitney AUC（同点は0.5）。"""
    pos = [s for s, y in zip(scores, labels) if y]
    neg = [s for s, y in zip(scores, labels) if not y]
    if not pos or not neg:
        return float('nan')
    order = sorted(zip(scores, labels))
    ranks = {}
    i = 0
    rank_sum_pos = 0.0
    # 同点平均順位
    vals = [s for s, _ in order]
    avg_rank = [0.0] * len(order)
    while i < len(order):
        j = i
        while j + 1 < len(order) and vals[j + 1] == vals[i]:
            j += 1
        r = (i + j) / 2.0 + 1.0
        for t in range(i, j + 1):
            avg_rank[t] = r
        i = j + 1
    for (_, y), r in zip(order, avg_rank):
        if y:
            rank_sum_pos += r
    return (rank_sum_pos - len(pos) * (len(pos) + 1) / 2.0) / (len(pos) * len(neg))


def logreg_cv_auc(X, y, groups, seed=0):
    X = np.asarray(X, dtype=float)
    y = np.asarray(y, dtype=float)
    uniq = sorted(set(groups))
    rng = np.random.RandomState(seed)
    rng.shuffle(uniq)
    fold_of = {g: k % 5 for k, g in enumerate(uniq)}
    folds = np.array([fold_of[g] for g in groups])
    oof = np.zeros(len(y))
    for k in range(5):
        tr, te = folds != k, folds == k
        if te.sum() == 0 or y[tr].sum() in (0, tr.sum()):
            continue
        mu, sd = X[tr].mean(0), X[tr].std(0) + 1e-9
        Xs = (X - mu) / sd
        w = np.zeros(X.shape[1])
        b = 0.0
        for _ in range(300):
            p = 1 / (1 + np.exp(-(Xs[tr] @ w + b)))
            g = p - y[tr]
            w -= 0.5 * (Xs[tr].T @ g / tr.sum() + 1.0 * w / tr.sum())
            b -= 0.5 * g.sum() / tr.sum()
        oof[te] = 1 / (1 + np.exp(-(Xs[te] @ w + b)))
    return auc(list(oof), list(y)), oof


def discriminator_max_p():
    """現行S9判別器chunkのOOF pを文ごとに最大化（bigのみ、無い文は0）。"""
    try:
        from s9_discriminator import extract, load_segment_records, \
            predict, train_logreg
        from s9_verify import TOOLS, load_big, load_mp, load_pool, load_s9
        big_rows, mp_rows = load_big(), load_mp()
        items = extract(big_rows, load_pool(f'{TOOLS}/eval-out6/big_base.pool.tsv'),
                        load_segment_records(f'{TOOLS}/eval-out6/big_base.segments.tsv'),
                        load_s9(f'{TOOLS}/eval-out9/big_s9.out.tsv'), False, 'big')
        items += extract(mp_rows, load_pool(f'{TOOLS}/eval-out6/mp_tune_base.pool.tsv'),
                         load_segment_records(f'{TOOLS}/eval-out6/mp_tune_base.segments.tsv'),
                         load_s9(f'{TOOLS}/eval-out8/s9_ctx.out.tsv'), True, 'mp')
    except Exception as exc:  # キャッシュが無い環境では比較から外す
        log(f'判別器max p取得失敗: {exc}')
        return {}
    lab = [it for it in items if it['label'] >= 0 and not it['protected']]
    X = np.array([it['feats'] for it in lab], dtype=float)
    y = np.array([it['label'] for it in lab], dtype=float)
    groups = [f"{it['dataset']}:{it['group']}" for it in lab]
    uniq = sorted(set(groups))
    rng = np.random.RandomState(0)
    rng.shuffle(uniq)
    fold_of = {g: k % 5 for k, g in enumerate(uniq)}
    models = {}
    for k in range(5):
        tr = np.array([fold_of[g] != k for g in groups])
        models[k] = train_logreg(X[tr], y[tr])
    out = {}
    for it in items:
        if it['dataset'] != 'big':
            continue
        k = fold_of.get(f"big:{it['group']}", 0)
        p = float(predict(models[k], np.array([it['feats']], dtype=float))[0])
        out[it['id']] = max(out.get(it['id'], 0.0), p)
    log(f'判別器max p: chunkのある文{len(out)}')
    return out


def splice_out(f_segs, forced, cc, reading):
    """F区間列へ安定区間を局所的に差し替えた表記を返す。"""
    forced = sorted(forced)
    n = len(reading)

    def f_surface(a, b):
        if a >= b:
            return ''
        parts = []
        for fs, fe, fsurf in f_segs:
            lo, hi = max(a, fs), min(b, fe)
            if lo >= hi:
                continue
            if lo == fs and hi == fe:
                parts.append(fsurf)
            else:
                kb = cc.kbest_surfaces(lo, hi, k=1)
                parts.append(kb[0][1] if kb else reading[lo:hi])
        return ''.join(parts)

    parts = []
    pos = 0
    for gs, ge, gsurf in forced:
        parts.append(f_surface(pos, gs))
        parts.append(gsurf)
        pos = ge
    parts.append(f_surface(pos, n))
    return ''.join(parts)


def main():
    items = load_items('big')
    pool_extra = load_pool_extra(SETS['big']['pool'])
    lat_path = SETS['big']['lattice']
    conn_path = lat_path.replace('.lattice.tsv', '.conn.tsv')
    conn, conflicts = load_conn(conn_path)
    log(f'conn {len(conn)}組 競合{conflicts}')
    max_p = discriminator_max_p()

    measure_cache = {}
    classify_cache = {}

    def measure(i, out):
        key = (i, out)
        if key not in measure_cache:
            it = items[i]
            if is_exact(out, it['row']['exp']):
                measure_cache[key] = dict(taps=0, boundary_ops=0, wrong_chips=0,
                                          max_rank=0, absent=False, aligned=True,
                                          aligned_wrong=0, aligned_max_rank=0)
            else:
                chips = tiling_of(it['cc'], it['row']['reading'], out,
                                  it['draft'], initial=it['pool']['final'])
                measure_cache[key] = it['cc'].measure(
                    chips, it['row']['exp'],
                    use_real_lower=nfkc(out) == nfkc(it['pool']['final']))
        return measure_cache[key]

    # 文ごとの集計を溜める
    sent = {}          # id -> dict
    seg_rows = []      # 区間レベル（ラティスF）
    disagree = collections.Counter()   # (F種別,d,s帯,分類)
    disagree_sent = collections.Counter()
    rule_outs = {}     # (F種別,d,S) -> {id: out}
    variants = [(ft, d, s, mode) for ft in ('lattice', 'final')
                for d in (1, 2, 3) for s in (2, 3, 4)
                for mode in ('all', 'boundary', 'best')]
    for v in variants:
        rule_outs[v] = {}
    lattice_match = 0
    final_tiling_none = 0
    prefix_none = 0

    def process(i, nodes):
        nonlocal lattice_match, final_tiling_none, prefix_none
        it = items[i]
        row = it['row']
        reading, exp = row['reading'], row['exp']
        n = len(reading)
        sent_obj = Sentence(nodes, conn, n)
        prefixes = {}
        for k in range(2, n + 1):
            p = sent_obj.prefix_path(k)
            if p is None:
                prefix_none += 1
            else:
                prefixes[k] = p
        if n not in prefixes:
            return
        lat_path_segs = prefixes[n]
        lat_out = ''.join(s for _, _, s in lat_path_segs)
        if nfkc(lat_out) == nfkc(pool_extra[i]['lattice']):
            lattice_match += 1
        final_out = pool_extra[i]['final']
        edges = sorted(it['cc'].edges)
        costs = [it['cc'].edges[e] for e in edges]
        final_segs = classical_tiling(reading, final_out, edges, costs)
        if final_segs is None:
            final_tiling_none += 1
            final_segs = list(it['draft'])
        correct = gold_checker(reading, exp, it['cc'].edges.keys())

        # 安定run
        seg_ks = collections.defaultdict(list)
        for k in sorted(prefixes):
            for seg in prefixes[k]:
                seg_ks[seg].append(k)
        runs = []  # (seg, run_start, last_k)
        for seg, ks in seg_ks.items():
            start = prev_k = ks[0]
            for k in ks[1:] + [None]:
                if k is None or k != prev_k + 1:
                    runs.append((seg, start, prev_k))
                    start = k
                prev_k = k if k is not None else prev_k

        # 揺れ（位置ごと）
        wobble_pos = [0] * n
        for pos in range(n):
            seq = []
            for k in range(max(2, pos + 1), n + 1):
                if k not in prefixes:
                    continue
                seg = next((sg for sg in prefixes[k]
                            if sg[0] <= pos < sg[1]), None)
                if seg is not None:
                    seq.append(seg)
            wobble_pos[pos] = sum(1 for a, b in zip(seq, seq[1:]) if a != b)

        f_segs = {'lattice': lat_path_segs, 'final': final_segs}
        f_outs = {'lattice': lat_out, 'final': final_out}
        cand_by_f = {}
        for ft, segs in f_segs.items():
            f_set = set(segs)
            cands = []
            f_bounds = {0, n}
            for sg in segs:
                f_bounds.add(sg[0]); f_bounds.add(sg[1])
            for seg, run_start, last_k in runs:
                if seg in f_set:
                    continue
                overlap = [sg for sg in segs
                           if sg[0] < seg[1] and seg[0] < sg[1]]
                if not overlap:
                    continue
                g_ok = correct(seg)
                f_ok = all(correct(sg) for sg in overlap)
                cls = ('both' if g_ok and f_ok else
                       'prefix' if g_ok else
                       'final' if f_ok else 'neither')
                # s_d: k>=e+d-1 の範囲での連続数
                s_by_d = {d: max(0, last_k - max(run_start, seg[1] + d - 1) + 1)
                          for d in (1, 2, 3)}
                boundary = seg[0] not in f_bounds or seg[1] not in f_bounds
                cands.append(dict(seg=seg, s_by_d=s_by_d, last_k=last_k,
                                  cls=cls, boundary=boundary))
                for d in (1, 2, 3):
                    s_run = s_by_d[d]
                    if s_run >= 1:
                        band = str(min(s_run, 4)) + ('+' if s_run >= 4 else '')
                        disagree[(ft, d, band, cls)] += 1
            cand_by_f[ft] = cands
            # 文単位: 最も安定した候補1件の分類
            for d in (1, 2, 3):
                for s_th in (2, 3):
                    sel = [c for c in cands if c['s_by_d'][d] >= s_th]
                    if sel:
                        best = max(sel, key=lambda c: (c['s_by_d'][d], c['seg'][1] - c['seg'][0]))
                        disagree_sent[(ft, d, s_th, best['cls'])] += 1

        # 戻す規則
        sorted_cand = {}
        for ft in ('lattice', 'final'):
            for d in (1, 2, 3):
                sorted_cand[(ft, d)] = sorted(
                    cand_by_f[ft],
                    key=lambda c: (-c['s_by_d'][d],
                                   -(c['seg'][1] - c['seg'][0]),
                                   c['seg'][0]))
        for ft, d, s_th, mode in variants:
            sel = [c for c in sorted_cand[(ft, d)]
                   if c['s_by_d'][d] >= s_th
                   and (mode != 'boundary' or c['boundary'])]
            if mode == 'best':
                sel = sel[:1]
            forced = []
            for c in sel:
                seg = c['seg']
                if any(seg[0] < f[1] and f[0] < seg[1] for f in forced):
                    continue
                forced.append(seg)
            if not forced:
                rule_outs[(ft, d, s_th, mode)][i] = f_outs[ft]
                continue
            rule_outs[(ft, d, s_th, mode)][i] = splice_out(
                f_segs[ft], forced, it['cc'], reading)

        # 区間レベル行（ラティスF）
        margins = []
        for seg in lat_path_segs:
            margin = sent_obj.segment_margin(seg)
            margins.append(margin if margin is not None else 99999)
            alt_s = max([c['s_by_d'][2] for c in cand_by_f['lattice']
                         if c['seg'][0] < seg[1] and seg[0] < c['seg'][1]]
                        or [0])
            own_run = max([last_k - run_start + 1
                           for sg, run_start, last_k in runs
                           if sg == seg and last_k == n] or [0])
            seg_rows.append(dict(
                id=i, err=0 if correct(seg) else 1,
                margin=margins[-1],
                wobble=max(wobble_pos[seg[0]:seg[1]] or [0]),
                wobble_mean=sum(wobble_pos[seg[0]:seg[1]]) / max(seg[1] - seg[0], 1),
                alt_s=alt_s, own_run=own_run,
                seg_len=seg[1] - seg[0], pos=seg[0] / max(n, 1),
                surf_len=len(seg[2])))

        sent[i] = dict(
            reading=reading, exp=exp, n=n,
            lat_out=lat_out, final_out=final_out,
            lat_measure=measure(i, lat_out),
            final_measure=measure(i, final_out),
            wobble_max=max(wobble_pos or [0]),
            wobble_mean=sum(wobble_pos) / max(n, 1),
            margin_min=min(margins or [99999]),
            margin_mean=sum(margins) / max(len(margins), 1),
            alt_s_max=max([c['s_by_d'][2] for c in cand_by_f['lattice']]
                          or [0]),
            own_run_min=min([max([last_k - run_start + 1
                                  for sg, run_start, last_k in runs
                                  if sg == seg and last_k == n] or [0])
                             for seg in lat_path_segs] or [0]),
            max_p=max_p.get(i, 0.0),
            cand=cand_by_f,
        )

    # ラティスを文ごとにストリーム処理
    cur_id, cur_nodes = None, []
    for line in open(lat_path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 11:
            continue
        if cur_id is not None and f[0] != cur_id:
            if cur_id in items:
                process(cur_id, cur_nodes)
            cur_nodes = []
        cur_id = f[0]
        if f[9] not in ('BOS', 'EOS'):
            cur_nodes.append((int(f[1]), int(f[2]), f[4], int(f[5]),
                              int(f[6]), int(f[7])))
    if cur_id in items:
        process(cur_id, cur_nodes)
    log(f'処理完了 {len(sent)}文 ラティス1位一致{lattice_match} '
        f'最終タイリング不可{final_tiling_none} 接頭なし{prefix_none}')

    ids = sorted(sent)
    # ---- 1. 食い違い ----
    print('\n== 1. 食い違い候補（区間単位、候補総数）')
    for ft in ('lattice', 'final'):
        for d in (1, 2, 3):
            for band in ('1', '2', '3', '4+'):
                tot = sum(disagree[(ft, d, band, c)]
                          for c in ('prefix', 'final', 'both', 'neither'))
                if not tot:
                    continue
                parts = {c: disagree[(ft, d, band, c)]
                         for c in ('prefix', 'final', 'both', 'neither')}
                print(f'  F={ft} d>={d} s={band}: 候補{tot} '
                      f'接頭正解{parts["prefix"]} F正解{parts["final"]} '
                      f'両方{parts["both"]} どちらも違う{parts["neither"]}')
    print('== 1b. 食い違い（文単位、最も安定した候補）')
    for ft in ('lattice', 'final'):
        for d in (1, 2, 3):
            for s_th in (2, 3):
                tot = sum(disagree_sent[(ft, d, s_th, c)]
                          for c in ('prefix', 'final', 'both', 'neither'))
                if not tot:
                    continue
                parts = {c: disagree_sent[(ft, d, s_th, c)]
                         for c in ('prefix', 'final', 'both', 'neither')}
                print(f'  F={ft} d>={d} s>={s_th}: 文{tot} '
                      f'接頭正解{parts["prefix"]} F正解{parts["final"]} '
                      f'両方{parts["both"]} どちらも違う{parts["neither"]}')

    # 区切り操作が要る誤りのうち安定接頭が正解な割合
    print('== 1c. 区切り操作が要る誤り（boundary_ops>=1、lenient不可）')
    for ft, out_key, m_key in (('lattice', 'lat_out', 'lat_measure'),
                               ('final', 'final_out', 'final_measure')):
        base = [i for i in ids
                if not is_lenient(sent[i][out_key], sent[i]['exp'])
                and not sent[i][m_key]['absent']
                and sent[i][m_key]['boundary_ops'] >= 1]
        print(f'  F={ft}: 対象{len(base)}文')
        for d, s_th in ((1, 2), (2, 2), (2, 3), (3, 2)):
            hit = sum(1 for i in base
                      if any(c['s_by_d'][d] >= s_th
                             and c['cls'] == 'prefix'
                             for c in sent[i]['cand'][ft]))
            any_c = sum(1 for i in base
                        if any(c['s_by_d'][d] >= s_th
                               for c in sent[i]['cand'][ft]))
            print(f'    d>={d} s>={s_th}: 安定接頭が正解{hit} '
                  f'({hit / max(len(base), 1):.1%}) 候補あり{any_c}')

    # ---- 2. 戻す規則 ----
    def three_class_totals(outs, base_outs=None):
        tot = collections.Counter()
        for i in ids:
            o = outs[i]
            key = (i, o)
            if key not in classify_cache:
                classify_cache[key] = classify(
                    o, sent[i]['exp'], measure(i, o))[0]
            tot[classify_cache[key]] += 1
        return tot

    print('\n== 2. 戻す規則（直し/壊しはlenient基準、壊し2倍）')
    for ft, out_key in (('lattice', 'lat_out'), ('final', 'final_out')):
        base_outs = {i: sent[i][out_key] for i in ids}
        base_tot = three_class_totals(base_outs)
        base_exact = sum(is_exact(base_outs[i], sent[i]['exp']) for i in ids)
        base_allkana = sum(kana_kind(base_outs[i], sent[i]['exp']) == 'all'
                           for i in ids)
        print(f'  F={ft} 基準: exact{base_exact} 全部かな{base_allkana} '
              f'三分類 exact{base_tot["exact"]} 許容{base_tot["許容"]} '
              f'安い{base_tot["安い"]} 高い{base_tot["高い"]} '
              f'全部かな別枚{base_tot["全部かな"]}')
        for d in (1, 2, 3):
          for mode in ('all', 'boundary', 'best'):
            for s_th in (2, 3, 4):
                outs = rule_outs[(ft, d, s_th, mode)]
                changed = fix = brk = neu = 0
                for i in ids:
                    if nfkc(outs[i]) == nfkc(base_outs[i]):
                        continue
                    changed += 1
                    b_ok = is_lenient(base_outs[i], sent[i]['exp'])
                    o_ok = is_lenient(outs[i], sent[i]['exp'])
                    if o_ok and not b_ok:
                        fix += 1
                    elif b_ok and not o_ok:
                        brk += 1
                    else:
                        neu += 1
                exact = sum(is_exact(outs[i], sent[i]['exp']) for i in ids)
                allkana = sum(kana_kind(outs[i], sent[i]['exp']) == 'all'
                              for i in ids)
                # 三分類は代表条件（s<=3）だけ数える（measureが重いため）
                if s_th <= 3 and (mode != 'all' or d == 2):
                    tot = three_class_totals(outs)
                    tc = (f'安い{tot["安い"]} 高い{tot["高い"]} '
                          f'許容{tot["許容"]}')
                else:
                    tc = '三分類省略'
                print(f'  F={ft} d={d} mode={mode} s>={s_th}: 変更{changed} '
                      f'直し{fix} 壊し{brk} 中立{neu} '
                      f'重み付き{fix - 2 * brk:+d} exact{exact} '
                      f'全部かな{allkana} {tc}')

    # ---- 3. 揺れAUC ----
    print('\n== 3. 揺れAUC（区間レベル、ラティスF区間）')
    y = [r['err'] for r in seg_rows]
    print(f'  区間{len(seg_rows)} 誤り区間{sum(y)} ({sum(y)/len(y):.1%})')
    for name, scores in (
            ('揺れmax', [r['wobble'] for r in seg_rows]),
            ('揺れmean', [r['wobble_mean'] for r in seg_rows]),
            ('古典マージン(-)', [-r['margin'] for r in seg_rows]),
            ('代替安定s', [r['alt_s'] for r in seg_rows]),
            ('自区間run(-)', [-r['own_run'] for r in seg_rows])):
        print(f'  {name}: AUC {auc(scores, y):.3f}')
    groups = [r['id'] for r in seg_rows]
    base_X = [[math.log1p(min(r['margin'], 99999)), r['seg_len'], r['pos'],
               r['surf_len']] for r in seg_rows]
    wob_X = [row + [r['wobble'], r['wobble_mean'], r['alt_s'], r['own_run']]
             for row, r in zip(base_X, seg_rows)]
    for name, X in (('既存素性（マージン・長さ・位置）', base_X),
                    ('既存+揺れ', wob_X)):
        a, _ = logreg_cv_auc(X, y, groups)
        print(f'  CV {name}: AUC {a:.3f}')

    print('== 3b. 揺れAUC（文レベル）')
    for ft, out_key in (('lattice', 'lat_out'), ('final', 'final_out')):
        yv = [0 if is_lenient(sent[i][out_key], sent[i]['exp']) else 1
              for i in ids]
        print(f'  F={ft} 誤り文{sum(yv)}/{len(yv)}')
        for name, scores in (
                ('揺れmax', [sent[i]['wobble_max'] for i in ids]),
                ('揺れmean', [sent[i]['wobble_mean'] for i in ids]),
                ('古典マージンmin(-)', [-sent[i]['margin_min'] for i in ids]),
                ('判別器max p', [sent[i]['max_p'] for i in ids]),
                ('代替安定s max', [sent[i]['alt_s_max'] for i in ids])):
            print(f'    {name}: AUC {auc(scores, yv):.3f}')
        base_X = [[math.log1p(min(sent[i]['margin_min'], 99999)),
                   math.log1p(min(sent[i]['margin_mean'], 99999)),
                   sent[i]['n'], sent[i]['max_p']] for i in ids]
        wob_X = [row + [sent[i]['wobble_max'], sent[i]['wobble_mean'],
                        sent[i]['alt_s_max'], sent[i]['own_run_min']]
                 for row, i in zip(base_X, ids)]
        for name, X in (('既存素性（マージン・長さ・max p）', base_X),
                        ('既存+揺れ', wob_X)):
            a, _ = logreg_cv_auc(X, yv, ids)
            print(f'    CV {name}: AUC {a:.3f}')
    log('完了')


if __name__ == '__main__':
    main()
