#!/usr/bin/env python3
"""残り高い誤りの型別分解 + 古典プール再順位スコア融合の影評価（2026-12-29）。

既定挙動は変えない。報告用80対は使わない。端末ログ原文は使わない。
再推論なし（Exner latfbキャッシュ・h57 scores/segments再利用）。

基盤（overnight_adoption_shadow.py と同一、base再現を併記）:
  マージンoffset(c=0.2,OOF seed0 fold) + seg3+bnd3crosslat+近傍both
  チャンク + 経路候補 + 原子部分採用DP(ボーナス0.5・全部かなガード)
  + 文脈切替(big=DP / mp=先生文全体coef-0.30)。
  base = intr_neu025_atoms（cands/pcands plain、atomsのみ中立罰則0.25）、
  判別器 wlogreg 5-fold CV、閾値 p>0.75 事前固定。壊しは2倍。

角度:
1. 残り高い誤り（bigDP）の型別再分解:
   主型（排他）+ 多重ラベル旗（同音異義/区切り/かな化/固有名詞proxy/
   口語proxy/数字/未知語absent）× 律速段階（候補到達性→ゲート→
   競合中立→原子DP部分採用）。古典高い90の救済/残存、新規高いも分離。
   型は機械的proxyであり目視分類ではない（固有名詞・口語は特にproxy）。
2. 古典プール再順位のスコア融合（学習）:
   プール候補（big最大200/mp最大50）ごとに h57点・古典コスト・
   先生(Exner, offset後 coef0/-0.157/-0.30)点・S9一致/類似・
   区間margin/rank/expr・表記種等を素性化し、文内listwise softmax
   （正解表記が複数あれば多正例）で重みをOOF学習する。係数掃引ではない。
   pool内gold順位 top1/5/20・高い90の順位・融合top1をそのまま出した
   場合の exact/高い/直し壊し重み付き/mp対両側を測る。
   mp崩壊回避条件: 文脈有無交互作用・長さ交互作用・bigのみ学習・
   mp重みx8・先生/S9 ablation を比較する（big=文脈なし/mp=文脈ありで
   データセットと交絡する点に注意）。
3. 下流: 融合順位/点差を判別器素性へ追加（入れ子OOF: 外側fold f の
   学習行は融合学習から f と自foldを除外、テスト行は f を除外）。
   seed0で base と対比較する。

使い方:
  overnight4_pool_shadow.py [--seeds 0,1,2] [--skip-downstream]
                            [--no-cache] [--fusion-only]
                            [--downstream-only]
  --fusion-only: 候補構築・分解・下流を省き融合のみ（要キャッシュで軽量）。
  --downstream-only: 分解・融合変種評価を省き base(seed0)+下流のみ。
プール素性キャッシュは ~/workspace/tools/eval-out16/ へ置く（リポジトリ外）。
"""
import collections
import difflib
import math
import os
import pickle
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from boundary_free_shadow import boundary_outs, load_data
from bundle_partial_probe import (build_bundles, build_pcands_with_chunks,
                                  combo_reachability, partial_dp_outs)
from chunk_diff_shadow import fold_of, sentence_metrics
from constrained_viterbi_shadow import (build_base,
                                       build_neighborhood_candidates)
from lattice_teacher_shadow import SETS, is_exact, is_high, is_lenient
from minimal_pairs import kana_kind
from multi_teacher_shadow import DIGIT, KANJI, gold_tiling
from path_unit_shadow import cand_ok
from source_free_signal_shadow import ATTRS, INTR_FN, AttrData
from teacher_bundle_shadow import apply_custom_offset, whole_outs_coef
from teacher_score_probe import build_phi, phi_offset, prepare_items, train_oof
import overnight_adoption_shadow as ov
from ev2 import nfkc

T0 = time.time()
TH = 0.75
CACHE = os.path.expanduser(
    '~/workspace/tools/eval-out16/overnight4_pool_feats_v1.pkl')
KATA = re.compile(r'[ァ-ヺー]')
HIRA = re.compile(r'[ぁ-ゖ]')
LATIN = re.compile(r'[A-Za-z]')
COLLOQ = ('じゃん', 'だろ', 'てか', 'めっちゃ', 'やば', 'すげ', 'っぽ',
          'んだ', 'だよ', 'だね', 'かよ', 'じゃね', 'まじ', 'うざ',
          'きも', 'だし', 'けどね', 'よね', 'かなぁ', 'だぁ')


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


# ---------- 共通小物 ----------
def sim_fast(a, b):
    """共通接頭辞+接尾辞による類似度proxy（difflibの高速代替）。"""
    if not a or not b:
        return 0.0
    a, b = nfkc(a), nfkc(b)
    if a == b:
        return 1.0
    p = 0
    while p < min(len(a), len(b)) and a[p] == b[p]:
        p += 1
    s = 0
    while (s < min(len(a), len(b)) - p
           and a[len(a) - 1 - s] == b[len(b) - 1 - s]):
        s += 1
    return (p + s) / max(len(a), len(b))


def closest_exp(out, exp):
    o = nfkc(out)
    best, best_chunks = exp[0], 99
    for gold in exp:
        g = nfkc(gold)
        chunks = sum(1 for op, *_ in difflib.SequenceMatcher(
            None, o, g, autojunk=False).get_opcodes() if op != 'equal')
        if chunks < best_chunks:
            best, best_chunks = gold, chunks
    return best, best_chunks


def diff_ops(out, gold):
    o, g = nfkc(out), nfkc(gold)
    return [(o[i1:i2], g[j1:j2]) for op, i1, i2, j1, j2 in
            difflib.SequenceMatcher(None, o, g, autojunk=False)
            .get_opcodes() if op != 'equal']


# ---------- 1. 型別分解 ----------
def load_pool_cats():
    cats = {}
    for name in ('big', 'mp'):
        d = {}
        with open(SETS[name]['pool'], encoding='utf-8') as fh:
            next(fh)
            for line in fh:
                f = line.rstrip('\n').split('\t')
                if len(f) >= 7:
                    d[f[0]] = f[1]
        cats[name] = d
    return cats


def type_flags(it, out, pool_cat):
    """(主型, 旗set) 。機械的proxy。"""
    exp = it['row']['exp']
    gold, nchunks = closest_exp(out, exp)
    ops = diff_ops(out, gold)
    flags = set()
    if it['pool']['rank'] < 0:
        flags.add('absent(プール外)')
        flags.add(f'absent内訳:{pool_cat}')
    if DIGIT.search(gold + out):
        flags.add('数字')
    if kana_kind(out, exp) == 'all':
        flags.add('全部かな化')
    # 部分かな化: 正解漢字区間が出力でかな
    if any(KANJI.search(g) and g and not KANJI.search(o)
           and (HIRA.search(o) or KATA.search(o)) for o, g in ops):
        flags.add('部分かな化')
    # 区切り: goldタイリング境界 vs 古典境界
    gt = gold_tiling(it)
    if gt is None:
        flags.add('未知語(goldタイリング不能)')
        boundary = None
    else:
        gb = {e[1] for e in gt}
        cb = {e[1] for e in it['classical']}
        boundary = gb != cb
        if boundary:
            flags.add('区切り違い')
        # gold辺が区間候補(seg)に無い = 未知語寄り
        seg = set(it['seg_edges'])
        if any(e not in seg for e in gt):
            flags.add('gold辺がseg外')
        # 固有名詞proxy: gold辺の出典が辞書系
        if any(it['seg_sources'].get(e, set()) &
               {'user_dictionary', 'learned_dictionary'} for e in gt):
            flags.add('固有名詞proxy(辞書出典)')
    # 同音異義proxy: 漢字→別漢字の置換
    if any(KANJI.search(o) and KANJI.search(g) for o, g in ops):
        flags.add('同音異義proxy(漢字置換)')
    # 固有名詞proxy: 正解差分にカタカナ2字以上/英字
    if any(len(KATA.findall(g)) >= 2 or LATIN.search(g) for o, g in ops):
        flags.add('固有名詞proxy(カタカナ/英字)')
    if any(KATA.search(g) for o, g in ops):
        flags.add('カタカナ差分')
    # 口語proxy
    rd = it['row']['reading']
    if any(m in rd or m in gold for m in COLLOQ) or \
            re.search(r'[ぁぃぅぇぉ]', rd):
        flags.add('口語proxy')
    if nchunks >= 3:
        flags.add('差分3chunk以上')
    # 表層主型（absentを除いた排他分類）
    if '数字' in flags:
        surface = '数字'
    elif '全部かな化' in flags:
        surface = '全部かな化'
    elif '区切り違い' in flags:
        surface = '区切り'
    elif '同音異義proxy(漢字置換)' in flags:
        surface = '同音異義'
    elif '部分かな化' in flags:
        surface = '部分かな化'
    elif any(f.startswith('固有名詞') for f in flags):
        surface = '固有名詞proxy'
    elif '口語proxy' in flags:
        surface = '口語proxy'
    else:
        surface = 'その他'
    # 主型（排他、優先順）
    if it['pool']['rank'] < 0:
        primary = 'absent(プール外)'
    elif '数字' in flags:
        primary = '数字'
    elif '全部かな化' in flags:
        primary = '全部かな化'
    elif '区切り違い' in flags:
        primary = '区切り'
    elif '同音異義proxy(漢字置換)' in flags:
        primary = '同音異義'
    elif '部分かな化' in flags:
        primary = '部分かな化'
    elif any(f.startswith('固有名詞') for f in flags):
        primary = '固有名詞proxy'
    elif '口語proxy' in flags:
        primary = '口語proxy'
    else:
        primary = 'その他'
    return primary, surface, flags


def combo_exact(it, moves):
    """古典+move組合せでexact到達するか（combo_reachabilityの1件版）。"""
    by_start = collections.defaultdict(list)
    for s, e, surf in it['classical']:
        by_start[s].append((e, nfkc(surf)))
    for s, e, surf in moves:
        by_start[s].append((e, nfkc(surf)))
    for gold in it['row']['exp']:
        g = nfkc(gold)
        seen, stack = {(0, 0)}, [(0, 0)]
        while stack:
            pos, gi = stack.pop()
            if pos == it['n'] and gi == len(g):
                return True
            for e, surf in by_start.get(pos, []):
                if surf and g.startswith(surf, gi):
                    st = (e, gi + len(surf))
                    if st not in seen:
                        seen.add(st)
                        stack.append(st)
    return False


def bottleneck(it, out, pcand_probs, chunk_probs):
    """律速段階（排他）と診断dict。"""
    cands = [c for c in it['pcands'] if cand_ok(c, guard_allkana=True)]
    fix = [c for c in cands if c['label'] == 1]
    exact_c = [c for c in cands if is_exact(c['surf'], it['row']['exp'])]
    best = max(cands, key=lambda c: pcand_probs.get(id(c), 0.0),
               default=None)
    best_p = pcand_probs.get(id(best), 0.0) if best else 0.0
    fix_p = max((pcand_probs.get(id(c), 0.0) for c in fix), default=0.0)
    neu = [c for c in cands if c['label'] == -1]
    neu_p = max((pcand_probs.get(id(c), 0.0) for c in neu), default=0.0)
    brk_p = max((pcand_probs.get(id(c), 0.0) for c in cands
                 if c['label'] == 0), default=0.0)
    chunk_fix = [c for c in it['cands'] if c['label'] == 1]
    chunk_fix_p = max((chunk_probs.get(id(c), 0.0) for c in chunk_fix),
                      default=0.0)
    atom_combo = combo_exact(
        it, [(c['reps'][0][0], c['reps'][0][1], c['reps'][0][2])
             for c in it['atoms']])
    chunk_combo = combo_exact(
        it, [(c['s'], c['e'], c['t_surf']) for c in it['cands']])
    diag = dict(
        fix_pcand=bool(fix), exact_pcand=bool(exact_c),
        atom_combo=atom_combo, chunk_combo=chunk_combo,
        fix_p=fix_p, best_p=best_p, neu_p=neu_p, brk_p=brk_p,
        best_label=best['label'] if best else None,
        chunk_fix=bool(chunk_fix), chunk_fix_p=chunk_fix_p,
        changed=nfkc(out) != nfkc(it['base']),
        teacher_exact=is_exact(it['teachers'][-0.157], it['row']['exp']),
        teacher30_exact=is_exact(it['teachers'][-0.30], it['row']['exp']),
        s9_exact=bool(it['s9']) and is_exact(it['s9'], it['row']['exp']),
        gold_rank=it['pool']['rank'],
    )
    if not fix and not chunk_fix and not atom_combo and not chunk_combo:
        stage = '到達不能(直し候補なし)'
    elif not fix and (atom_combo or chunk_combo):
        # 組合せでは届くが単独経路候補が直しにならない
        if chunk_fix and chunk_fix_p > TH:
            stage = 'チャンク競合/組合せ敗北'
        elif chunk_fix:
            stage = 'ゲート不通過(チャンクのみ直し)'
        else:
            stage = '到達可だが単独直し候補なし(組合せのみ)'
    elif best_p <= TH:
        stage = 'ゲート不通過(全候補p<=0.75)'
    elif best is not None and best['label'] == 1:
        stage = '原子DP部分採用で未完(経路は直し)'
    elif best is not None and best['label'] == -1:
        stage = '競合中立に敗北(最良が中立)'
    else:
        stage = '競合壊しに敗北(最良が壊し)'
    return stage, diag


def decompose(data, dp_outs_by_seed, probs_by_attr, seeds, pool_cats):
    print('\n== 1. 残り高い誤りの型別分解（bigDP）')
    items = data['big']
    # 古典高い90の内訳（seed非依存の型 + seed平均の救済）
    classical_high = [i for i, it in items.items()
                      if is_high(it['base'], it['row']['exp'],
                                 it['pool']['rank'])]
    print(f'古典高い {len(classical_high)}件')
    prim_c = collections.Counter()
    flag_c = collections.Counter()
    for i in classical_high:
        p, surf_p, f = type_flags(items[i], items[i]['base'], pool_cats['big'][i])
        prim_c[p] += 1
        flag_c.update(f)
    print(' 古典高い90 主型:', dict(prim_c.most_common()))
    print(' 古典高い90 旗(多重):', dict(flag_c.most_common()))

    agg_prim, agg_flag, agg_stage = (collections.Counter(),
                                     collections.Counter(),
                                     collections.Counter())
    agg_surf = collections.Counter()
    cross_surf = collections.Counter()
    fix_ps, best_ps = [], []
    cross = collections.Counter()
    diag_agg = collections.Counter()
    n_res = []
    for seed in seeds:
        outs = dp_outs_by_seed[seed]
        residual = [i for i, it in items.items()
                    if is_high(outs[i], it['row']['exp'],
                               it['pool']['rank'])]
        n_res.append(len(residual))
        rescued = sum(1 for i in classical_high
                      if is_lenient(outs[i], items[i]['row']['exp']))
        still = sum(1 for i in residual if i in set(classical_high))
        print(f' seed{seed}: bigDP高い{len(residual)} '
              f'(古典高い残存{still} 新規高い{len(residual) - still} '
              f'古典高い救済{rescued}/{len(classical_high)})')
        for i in residual:
            it = items[i]
            p, surf_p, f = type_flags(it, outs[i], pool_cats['big'][i])
            stage, diag = bottleneck(it, outs[i],
                                     probs_by_attr['pcands'][seed],
                                     probs_by_attr['cands'][seed])
            agg_prim[p] += 1 / len(seeds)
            agg_surf[surf_p] += 1 / len(seeds)
            cross_surf[(surf_p, stage)] += 1 / len(seeds)
            if diag['fix_pcand']:
                fix_ps.append(diag['fix_p'])
            best_ps.append(diag['best_p'])
            agg_flag.update({k: 1 / len(seeds) for k in f})
            agg_stage[stage] += 1 / len(seeds)
            cross[(p, stage)] += 1 / len(seeds)
            for k in ('fix_pcand', 'exact_pcand', 'atom_combo',
                      'chunk_combo', 'chunk_fix', 'changed',
                      'teacher_exact', 'teacher30_exact', 's9_exact'):
                diag_agg[k] += diag[k] / len(seeds)
            diag_agg['fix_p>0.75'] += (diag['fix_p'] > TH) / len(seeds)
            diag_agg['best_p>0.75'] += (diag['best_p'] > TH) / len(seeds)
            diag_agg['neu_p>fix_p'] += (diag['neu_p'] > diag['fix_p']) \
                / len(seeds)
            diag_agg['neu_p>0.75'] += (diag['neu_p'] > TH) / len(seeds)
            diag_agg['gold_rank<0'] += (diag['gold_rank'] < 0) / len(seeds)
            diag_agg['gold_rank0-4'] += (0 <= diag['gold_rank'] <= 4) \
                / len(seeds)
            diag_agg['gold_rank5-19'] += (5 <= diag['gold_rank'] <= 19) \
                / len(seeds)
            diag_agg['gold_rank20+'] += (diag['gold_rank'] >= 20) \
                / len(seeds)
    print(f' 残り高い seed平均 {np.mean(n_res):.1f}件')
    print(' 主型(排他,seed平均):',
          {k: round(v, 1) for k, v in agg_prim.most_common()})
    print(' 表層主型(absent除く排他,seed平均):',
          {k: round(v, 1) for k, v in agg_surf.most_common()})
    print(' 表層主型×律速:')
    for p, _ in agg_surf.most_common():
        row = {s: round(cross_surf[(p, s)], 1)
               for s, _ in agg_stage.most_common()
               if cross_surf[(p, s)] >= 0.5}
        print(f'   {p}: {row}')
    if fix_ps:
        q = np.quantile(fix_ps, [0.25, 0.5, 0.75, 0.9])
        print(f' 直し候補max p 分位(直し候補あり{len(fix_ps)}件・seed合算): '
              f'25%{q[0]:.3f} 中央{q[1]:.3f} 75%{q[2]:.3f} 90%{q[3]:.3f}')
    q = np.quantile(best_ps, [0.25, 0.5, 0.75, 0.9])
    print(f' 最良候補p 分位: 25%{q[0]:.3f} 中央{q[1]:.3f} '
          f'75%{q[2]:.3f} 90%{q[3]:.3f}')
    print(' 旗(多重,seed平均):',
          {k: round(v, 1) for k, v in agg_flag.most_common()})
    print(' 律速段階(排他,seed平均):',
          {k: round(v, 1) for k, v in agg_stage.most_common()})
    print(' 到達性/ゲート/競合(seed平均件数):',
          {k: round(v, 1) for k, v in sorted(diag_agg.items())})
    print(' 主型×律速:')
    stages = [s for s, _ in agg_stage.most_common()]
    for p, _ in agg_prim.most_common():
        row = {s: round(cross[(p, s)], 1) for s in stages
               if cross[(p, s)] >= 0.5}
        print(f'   {p}: {row}')
    # 型別の救済率（古典高い90、型は古典出力基準、seed平均）
    print(' 古典高い90 型別救済(seed平均):')
    by_type = collections.defaultdict(lambda: [0, 0.0])
    for i in classical_high:
        p, _sp, _f = type_flags(items[i], items[i]['base'], pool_cats['big'][i])
        by_type[p][0] += 1
        by_type[p][1] += np.mean([
            is_lenient(dp_outs_by_seed[s][i], items[i]['row']['exp'])
            for s in seeds])
    for p, (n, r) in sorted(by_type.items(), key=lambda kv: -kv[1][0]):
        print(f'   {p}: {n}件中救済{r:.1f} ({r / n:.0%})')
    return classical_high


# ---------- 2. プール融合 ----------
FEAT_NAMES = [
    'h57_c', 'h57_perchar_c', 'log_idx', 'idx_le4', 'idx_le19',
    'costk_c', 'cost_perchar_c', 'teacher157_c', 'teacher0_c',
    'teacher30_c', 'teacher_miss', 'seg_score_c', 'seg_margin_mean',
    'seg_margin_min', 'seg_rank_log', 'expr_sum', 'seg_miss',
    's9_exact', 's9_sim', 'teacher157_exact', 'teacher30_exact',
    'classical_exact', 'sim_classical', 'sim_teacher157',
    'len_surf', 'len_diff', 'ntokens', 'kanji_ratio', 'kana_ratio',
    'kata_ratio', 'digit', 'allkana', 'in_screen', 'has_ctx',
    'len_norm',
]
IDX = {n: j for j, n in enumerate(FEAT_NAMES)}
CENTER = ['h57_c', 'h57_perchar_c', 'costk_c', 'cost_perchar_c',
          'teacher157_c', 'teacher0_c', 'teacher30_c', 'seg_score_c']


def build_pool_data(data, seg_map, use_cache=True):
    if use_cache and os.path.exists(CACHE):
        with open(CACHE, 'rb') as fh:
            blob = pickle.load(fh)
        if blob.get('version') == 1 and \
                blob['feat_names'] == FEAT_NAMES:
            log(f'プール素性キャッシュ読込 {blob["X"].shape}')
            return blob
    rows, surfs, item_keys, exact = [], [], [], []
    starts = []
    miss_stats = collections.Counter()
    for name in ('big', 'mp'):
        prefix = SETS[name]['pool'].replace('.pool.tsv', '')
        pool_rows = collections.defaultdict(list)
        with open(prefix + '.scores.tsv', encoding='utf-8') as fh:
            next(fh)
            for line in fh:
                f = line.rstrip('\n').split('\t')
                if len(f) >= 6 and f[0] in data[name]:
                    pool_rows[f[0]].append(f)
        for i, it in data[name].items():
            cand_rows = sorted(pool_rows.get(i, []),
                               key=lambda f: int(f[1]))
            if not cand_rows:
                continue
            starts.append(len(rows))
            item_keys.append((name, i))
            exp_nfkc = {nfkc(x) for x in it['row']['exp']}
            screen = it['row'].get('screen') or ''
            has_ctx = 1.0 if (screen or it['row'].get('ctx')) else 0.0
            sm = seg_map[name].get(i, {})
            raw_score = {e: float(it['_score0'][j])
                         for e, j in it['_edge_idx'].items()}
            for f in cand_rows:
                idx, surf, h57 = int(f[1]), f[2], float(f[3])
                tokens, readings = f[4].split('/'), f[5].split('/')
                costk = t157 = t0 = t30 = seg_score = expr = 0.0
                margins, ranks = [], []
                t_miss = seg_miss = 0
                pos = 0
                if len(tokens) == len(readings) and \
                        sum(len(r) for r in readings) == it['n']:
                    for tok, rd in zip(tokens, readings):
                        e = (pos, pos + len(rd), tok)
                        pos += len(rd)
                        if e in it['costs']:
                            costk += it['costs'][e] / 1000.0
                            t157 += it['score_of'].get(e, -20.0)
                            t0 += raw_score.get(e, -20.0)
                            t30 += it['score_by_coef'][-0.30].get(e, -20.0)
                        else:
                            miss_stats['edge_miss'] += 1
                            t_miss += 1
                            costk += 8.0 * len(rd)
                            t157 += -20.0
                            t0 += -20.0
                            t30 += -20.0
                        rec = sm.get((e[0], e[1], nfkc(tok)))
                        if rec is None:
                            seg_miss += 1
                        else:
                            seg_score += rec['score']
                            margins.append(rec['margin'])
                            ranks.append(math.log1p(rec['rank']))
                            expr += rec['expr']
                    ntok = len(tokens)
                else:
                    miss_stats['token_mismatch'] += 1
                    ntok = max(len(tokens), 1)
                    t_miss = seg_miss = ntok
                    costk, t157, t0, t30 = 8.0 * it['n'], -20.0, -20.0, -20.0
                ns = max(len(surf), 1)
                rows.append([
                    h57, h57 / ns, math.log1p(idx),
                    1.0 if idx <= 4 else 0.0, 1.0 if idx <= 19 else 0.0,
                    costk, costk / max(it['n'], 1), t157, t0, t30,
                    t_miss / ntok, seg_score,
                    float(np.mean(margins)) if margins else 0.0,
                    float(np.min(margins)) if margins else 0.0,
                    float(np.mean(ranks)) if ranks else math.log1p(200),
                    expr, seg_miss / ntok,
                    1.0 if it['s9'] and nfkc(surf) == nfkc(it['s9']) else 0.0,
                    sim_fast(surf, it['s9']) if it['s9'] else 0.0,
                    1.0 if nfkc(surf) == nfkc(it['teachers'][-0.157])
                    else 0.0,
                    1.0 if nfkc(surf) == nfkc(it['teachers'][-0.30])
                    else 0.0,
                    1.0 if nfkc(surf) == nfkc(it['base']) else 0.0,
                    sim_fast(surf, it['base']),
                    sim_fast(surf, it['teachers'][-0.157]),
                    len(surf), len(surf) - len(it['base']), ntok,
                    sum(1 for ch in surf if KANJI.search(ch)) / ns,
                    sum(1 for ch in surf if HIRA.search(ch)) / ns,
                    sum(1 for ch in surf if KATA.search(ch)) / ns,
                    1.0 if DIGIT.search(surf) else 0.0,
                    1.0 if surf and not KANJI.search(surf) else 0.0,
                    1.0 if surf and surf in screen else 0.0,
                    has_ctx, it['n'] / 32.0,
                ])
                surfs.append(surf)
                exact.append(nfkc(surf) in exp_nfkc)
    X = np.array(rows, dtype=np.float32)
    starts = np.array(starts, dtype=int)
    ends = np.append(starts[1:], len(rows))
    # 文内中心化（softmaxは文内定数に不変だが交互作用と標準化のため）
    for nm in CENTER:
        j = IDX[nm]
        sums = np.add.reduceat(X[:, j].astype(np.float64), starts)
        means = sums / (ends - starts)
        X[:, j] -= np.repeat(means, ends - starts).astype(np.float32)
    blob = dict(version=1, X=X, surfs=surfs, item_keys=item_keys,
                starts=starts, ends=ends,
                exact=np.array(exact, dtype=bool),
                feat_names=FEAT_NAMES)
    log(f'プール素性構築 {X.shape} items{len(item_keys)} '
        f'欠落{dict(miss_stats)}')
    if use_cache:
        os.makedirs(os.path.dirname(CACHE), exist_ok=True)
        with open(CACHE, 'wb') as fh:
            pickle.dump(blob, fh)
    return blob


def add_interactions(X):
    """文脈・長さ交互作用列を末尾へ追加した行列と列名を返す。"""
    ctx = X[:, IDX['has_ctx']]
    ln = X[:, IDX['len_norm']]
    short = (ln <= 0.35).astype(np.float32)
    cols, names = [], []
    for nm in ('h57_c', 'teacher157_c', 'costk_c', 's9_exact', 's9_sim',
               'seg_margin_mean'):
        cols.append(X[:, IDX[nm]] * ctx)
        names.append(f'ctx_x_{nm}')
    for nm in ('h57_c', 'teacher157_c', 'costk_c', 's9_exact'):
        cols.append(X[:, IDX[nm]] * ln)
        names.append(f'len_x_{nm}')
        cols.append(X[:, IDX[nm]] * short)
        names.append(f'short_x_{nm}')
    return np.hstack([X] + [c[:, None] for c in cols]), \
        FEAT_NAMES + names


# 変種: (列選択関数名, 学習条件)
def variant_cols(names):
    pos = {n: j for j, n in enumerate(names)}
    base = [n for n in FEAT_NAMES if n not in ('has_ctx', 'len_norm')]
    classical = ['h57_c', 'h57_perchar_c', 'log_idx', 'idx_le4',
                 'idx_le19', 'costk_c', 'cost_perchar_c', 'seg_score_c',
                 'seg_margin_mean', 'seg_margin_min', 'seg_rank_log',
                 'expr_sum', 'seg_miss', 'classical_exact', 'sim_classical',
                 'len_surf', 'len_diff', 'ntokens', 'kanji_ratio',
                 'kana_ratio', 'kata_ratio', 'digit', 'allkana']
    teacher = ['teacher157_c', 'teacher0_c', 'teacher30_c',
               'teacher_miss', 'teacher157_exact', 'teacher30_exact',
               'sim_teacher157']
    s9 = ['s9_exact', 's9_sim', 'in_screen']
    return {
        'h57only': [pos['h57_c']],
        'classical': [pos[n] for n in classical],
        'cls+teacher': [pos[n] for n in classical + teacher],
        'full': [pos[n] for n in base],
        'full_nos9': [pos[n] for n in base if n not in s9],
        'full_noteacher': [pos[n] for n in base if n not in teacher],
        'full_ctx': [pos[n] for n in base] +
                    [pos[n] for n in names if n.startswith('ctx_x_')],
        'full_len': [pos[n] for n in base] +
                    [pos[n] for n in names
                     if n.startswith(('len_x_', 'short_x_'))],
        'full_ctxlen': [pos[n] for n in base] +
                       [pos[n] for n in names if '_x_' in n],
    }


def train_listwise(X, starts, ends, exact, item_mask, item_weight,
                   iters=400, lr=0.05, l2=1e-4):
    """文内softmax多正例。item_mask/weightは文単位。戻り値 (w,mu,sd)。"""
    sel_items = np.where(item_mask & (np.add.reduceat(
        exact.astype(np.int64), starts) > 0))[0]
    # 候補行の選択マスク
    row_item = np.repeat(np.arange(len(starts)), ends - starts)
    row_mask = np.isin(row_item, sel_items)
    Xsel = X[row_mask]
    mu = Xsel.mean(0, dtype=np.float64)
    sd = Xsel.std(0, dtype=np.float64) + 1e-9
    Xs = ((Xsel - mu) / sd).astype(np.float32)
    del Xsel
    # 選択文の開始位置（選択行内）
    counts = (ends - starts)[sel_items]
    gstarts = np.zeros(len(sel_items), dtype=int)
    gstarts[1:] = np.cumsum(counts)[:-1]
    ex = exact[row_mask].astype(np.float64)
    w_item = item_weight[sel_items]
    w_item = w_item / w_item.mean()
    row_w = np.repeat(w_item, counts)
    w = np.zeros(X.shape[1], dtype=np.float64)
    m = np.zeros_like(w)
    v = np.zeros_like(w)
    for t in range(1, iters + 1):
        s = (Xs @ w.astype(np.float32)).astype(np.float64)
        gmax = np.maximum.reduceat(s, gstarts)
        e = np.exp(s - np.repeat(gmax, counts))
        denom = np.add.reduceat(e, gstarts)
        p = e / np.repeat(denom, counts)
        # 多正例目標 q: 正例内でsoftmax
        e_pos = np.where(ex > 0, e, 0.0)
        denom_pos = np.add.reduceat(e_pos, gstarts)
        q = e_pos / np.maximum(np.repeat(denom_pos, counts), 1e-300)
        g = (Xs.T @ ((p - q) * row_w).astype(np.float32)).astype(
            np.float64) / len(sel_items) + l2 * w
        m = 0.9 * m + 0.1 * g
        v = 0.999 * v + 0.001 * g * g
        w -= lr * (m / (1 - 0.9 ** t)) / (np.sqrt(v / (1 - 0.999 ** t))
                                          + 1e-8)
    return w, mu, sd


def predict_scores(X, model):
    w, mu, sd = model
    return (((X - mu) / sd).astype(np.float32)
            @ w.astype(np.float32)).astype(np.float64)


def oof_fusion(blob, X, cols, seed, train_filter=None, mp_weight=1.0):
    """5-fold OOF融合スコア（全候補行）。train_filter: 文key->bool。"""
    starts, ends, exact = blob['starts'], blob['ends'], blob['exact']
    keys = blob['item_keys']
    folds = np.array([fold_of(nm, i, seed) if nm == 'big' else
                      fold_of(nm, _pair_of(nm, i), seed)
                      for nm, i in keys])
    scores = np.zeros(len(blob['surfs']))
    weights = np.array([mp_weight if nm == 'mp' else 1.0
                        for nm, _ in keys])
    for fold in range(5):
        train_mask = folds != fold
        if train_filter is not None:
            train_mask &= np.array([train_filter(k) for k in keys])
        model = train_listwise(X[:, cols], starts, ends, exact,
                               train_mask, weights)
        test_items = np.where(folds == fold)[0]
        row_item = np.repeat(np.arange(len(starts)), ends - starts)
        test_rows = np.isin(row_item, test_items)
        scores[test_rows] = predict_scores(X[test_rows][:, cols], model)
    return scores


_PAIR = {}


def _pair_of(name, i):
    return _PAIR.get((name, i), i)


def rank_metrics(data, blob, scores, label, classical_high):
    """pool内gold順位と融合top1出力の指標。"""
    starts, ends, exact = blob['starts'], blob['ends'], blob['exact']
    surfs, keys = blob['surfs'], blob['item_keys']
    out = {}
    for name in ('big', 'mp'):
        idxs = [k for k, (nm, _) in enumerate(keys) if nm == name]
        top1 = top5 = top20 = lenient1 = 0
        ranks = []
        outs = {}
        outs_g50, outs_g75 = {}, {}
        for k in idxs:
            s, e = starts[k], ends[k]
            order = np.argsort(-scores[s:e]) + s
            outs[keys[k][1]] = surfs[order[0]]
            sc = scores[s:e]
            p_top = 1.0 / np.exp(sc - sc.max()).sum()
            base_surf = data[name][keys[k][1]]['base']
            outs_g50[keys[k][1]] = surfs[order[0]] if p_top > 0.5 \
                else base_surf
            outs_g75[keys[k][1]] = surfs[order[0]] if p_top > 0.75 \
                else base_surf
            gold_pos = np.where(exact[order])[0]
            if len(gold_pos):
                r = int(gold_pos[0]) + 1
                ranks.append(r)
                top1 += r == 1
                top5 += r <= 5
                top20 += r <= 20
            else:
                ranks.append(999)
            if is_lenient(surfs[order[0]],
                          data[name][keys[k][1]]['row']['exp']):
                lenient1 += 1
        m = sentence_metrics(name, data[name], outs)
        gated_lines = []
        for glabel, gouts in (('p_top>0.5採用', outs_g50),
                              ('p_top>0.75採用', outs_g75)):
            gm = sentence_metrics(name, data[name], gouts)
            gextra = f' 対両側{gm["both"]}/126' if name == 'mp' else ''
            gated_lines.append(f'[{label}] {name} {glabel}: exact{gm["exact"]} '
                  f'高い{gm["high"]} かな{gm["allkana"]} '
                  f'直{gm["fix"]}/壊{gm["brk"]} 重{gm["weighted"]}{gextra}')
        out[name] = dict(top1=top1, top5=top5, top20=top20,
                         lenient1=lenient1, n=len(idxs), metrics=m,
                         ranks=ranks, idxs=idxs)
        extra = f' 対両側{m["both"]}/126' if name == 'mp' else ''
        print(f'[{label}] {name} gold順位 top1 {top1} top5 {top5} '
              f'top20 {top20} /{len(idxs)} lenientTop1 {lenient1} | '
              f'top1出力 exact{m["exact"]} 高い{m["high"]} '
              f'かな{m["allkana"]} 直{m["fix"]}/壊{m["brk"]} '
              f'重{m["weighted"]}{extra}')
        for line in gated_lines:
            print(line)
    # 高い90の順位
    key_pos = {k: j for j, k in enumerate(keys)}
    hr = []
    for i in classical_high:
        k = key_pos[('big', i)]
        s, e = starts[k], ends[k]
        order = np.argsort(-scores[s:e]) + s
        gold_pos = np.where(exact[order])[0]
        hr.append(int(gold_pos[0]) + 1 if len(gold_pos) else 999)
    hr = np.array(hr)
    print(f'[{label}] 高い90 gold順位 top1 {(hr == 1).sum()} '
          f'top5 {(hr <= 5).sum()} top20 {(hr <= 20).sum()} '
          f'プール外 {(hr == 999).sum()} 中央値(プール内) '
          f'{np.median(hr[hr < 999]) if (hr < 999).any() else "-"}')
    # 長さ別（big top1 exact / mp top1 exact）
    for name in ('big', 'mp'):
        buckets = collections.defaultdict(lambda: [0, 0])
        for k, r in zip(out[name]['idxs'], out[name]['ranks']):
            n = data[name][keys[k][1]]['n']
            b = '短(<=8)' if n <= 8 else '中(9-16)' if n <= 16 else '長(17+)'
            buckets[b][0] += r == 1
            buckets[b][1] += 1
        print(f'[{label}] {name} 長さ別top1: ' +
              ' '.join(f'{b} {v[0]}/{v[1]}' for b, v in
                       sorted(buckets.items())))
    # mp kind別 top1
    buckets = collections.defaultdict(lambda: [0, 0])
    for k, r in zip(out['mp']['idxs'], out['mp']['ranks']):
        kind = data['mp'][keys[k][1]]['row'].get('kind', '?')
        buckets[kind][0] += r == 1
        buckets[kind][1] += 1
    print(f'[{label}] mp kind別top1: ' +
          ' '.join(f'{b} {v[0]}/{v[1]}' for b, v in
                   sorted(buckets.items())))
    return out


# ---------- 3. 下流（判別器素性、入れ子OOF seed0） ----------
def fusion_feats_for_items(blob, scores, want_keys):
    """item key -> {nfkc表記: (融合点, 順位0始まり)} と古典点/最高点。"""
    starts, ends, surfs, keys = (blob['starts'], blob['ends'],
                                 blob['surfs'], blob['item_keys'])
    out = {}
    for k, key in enumerate(keys):
        if key not in want_keys:
            continue
        s, e = starts[k], ends[k]
        order = np.argsort(-scores[s:e]) + s
        d = {}
        for rank, row in enumerate(order):
            d.setdefault(nfkc(surfs[row]), (float(scores[row]), rank))
        out[key] = (d, float(scores[order[0]]))
    return out


def downstream(data, blob, X, cols, attr_data, whole, base_res_seed0):
    print('\n== 3. 下流: 融合順位を判別器素性へ（入れ子OOF seed0, full_ctx）')
    starts, ends, exact, keys = (blob['starts'], blob['ends'],
                                 blob['exact'], blob['item_keys'])
    folds = np.array([fold_of(nm, _pair_of(nm, i), 0) for nm, i in keys])
    row_item = np.repeat(np.arange(len(starts)), ends - starts)
    weights = np.ones(len(keys))
    # fold別スコア: scores_by_outer[f] = 外側fold f 用（学習行は f,g 除外）
    scores_by_outer = {}
    for f in range(5):
        scores = np.zeros(len(blob['surfs']))
        # テスト行（fold f）: f除外で学習
        model = train_listwise(X[:, cols], starts, ends, exact,
                               folds != f, weights)
        test_rows = np.isin(row_item, np.where(folds == f)[0])
        scores[test_rows] = predict_scores(X[test_rows][:, cols], model)
        # 学習行（fold g!=f）: f,g除外で学習
        for g in range(5):
            if g == f:
                continue
            model = train_listwise(X[:, cols], starts, ends, exact,
                                   (folds != f) & (folds != g), weights)
            rows_g = np.isin(row_item, np.where(folds == g)[0])
            scores[rows_g] = predict_scores(X[rows_g][:, cols], model)
        scores_by_outer[f] = scores
        log(f'入れ子融合 outer fold{f} 完了')
    # 候補素性化
    probs_by_attr = {}
    for attr in ATTRS:
        ad = attr_data[attr]
        base_X = np.hstack([ad.base_X, ad.intr_X])
        X_by_fold = {}
        for f in range(5):
            want = {(e[0], e[1]) for e in ad.entries}
            fmap = fusion_feats_for_items(blob, scores_by_outer[f], want)
            rows = []
            for name, i, _g, c, _bh in ad.entries:
                it = data[name][i]
                applied, _diffs = ov.cand_applied_diffs(it, attr, c)
                d, top_score = fmap.get((name, i), ({}, 0.0))
                hit = d.get(nfkc(applied))
                base_hit = d.get(nfkc(it['base']))
                if hit:
                    fscore, frank = hit
                    rows.append([1.0, math.log1p(frank),
                                 fscore - (base_hit[0] if base_hit else 0.0),
                                 fscore - top_score,
                                 1.0 if frank <= 4 else 0.0,
                                 1.0 if frank <= 19 else 0.0])
                else:
                    rows.append([0.0, math.log1p(200),
                                 (base_hit[0] if base_hit else 0.0)
                                 - top_score - 5.0,
                                 -5.0, 0.0, 0.0])
            X_by_fold[f] = np.hstack([base_X, np.array(rows)])
        mode = 'neu025' if attr == 'atoms' else 'plain'
        probs_by_attr[attr] = {0: ov.cv_probs(attr_data, X_by_fold, 0,
                                              mode, attr)}
        log(f'下流判別器 {attr} 完了')
    res = ov.evaluate(data, probs_by_attr, whole, [0])
    ov.print_variant('fusionfeat(seed0)', res)
    print('  参考 base(seed0のみ):')
    ov.print_variant('base(seed0)', base_res_seed0)
    ov.print_paired({'fusionfeat': res, 'base': base_res_seed0},
                    'fusionfeat', 'base')
    return res


def drop_heavy(data):
    """辺・コスト・スコア辞書等、候補構築/分解後に不要な大物を解放。"""
    for items in data.values():
        for it in items.values():
            for k in ('edges', 'costs', 'score_of', 'score_by_coef',
                      'seg_edges', 'seg_rank', 'seg_sources',
                      'teacher_paths', 'fwd_t', 'bwd_t', '_score0',
                      '_costk', '_edge_idx', '_by_start', '_margin_off',
                      '_gold', '_not_gold', 'segments'):
                it.pop(k, None)


def _base_and_decomp(data, whole, seeds, pool_cats, downstream_only):
    """base再現と型別分解。重い辺辞書は最後に解放する。"""
    # base再現（INTR_FNは候補へ _intr を付与する副作用を持つ）
    for attr in ATTRS:
        for items in data.values():
            for it in items.values():
                INTR_FN[attr](it)
    log('内在素性完了')
    attr_data = {attr: AttrData(data, attr) for attr in ATTRS}
    for ad in attr_data.values():
        ad.base_X = ad.base_X.astype(np.float32)
        ad.intr_X = ad.intr_X.astype(np.float32)
        for _nm, _i, _g, c, _bh in ad.entries:
            c.pop('feats', None)
            c.pop('_intr', None)
    probs_by_attr = {}
    for attr in ATTRS:
        X = np.hstack([attr_data[attr].base_X, attr_data[attr].intr_X])
        mode = 'neu025' if attr == 'atoms' else 'plain'
        probs_by_attr[attr] = {
            seed: ov.cv_probs(attr_data, X, seed, mode, attr)
            for seed in seeds}
    log('base判別器完了')
    base_res = ov.evaluate(data, probs_by_attr, whole, seeds)
    ov.print_variant('base(再現)', base_res)
    # DP出力（分解用）
    dp_outs_by_seed = {}
    for seed in seeds:
        chunk_outs, _ = boundary_outs(data['big'],
                                      probs_by_attr['cands'][seed], TH)
        outs, _ = partial_dp_outs(data['big'],
                                  probs_by_attr['pcands'][seed],
                                  probs_by_attr['atoms'][seed], TH,
                                  bonus=0.5, chunk_outs_map=chunk_outs)
        dp_outs_by_seed[seed] = outs

    classical_high = None
    if not downstream_only:
        classical_high = decompose(data, dp_outs_by_seed, probs_by_attr,
                                   seeds, pool_cats)
    drop_heavy(data)
    return attr_data, probs_by_attr, classical_high

# ---------- main ----------
def run():
    args = sys.argv[1:]
    seeds = [0, 1, 2]
    skip_down = '--skip-downstream' in args
    fusion_only = '--fusion-only' in args
    downstream_only = '--downstream-only' in args
    use_cache = '--no-cache' not in args
    if fusion_only:
        skip_down = True
    if downstream_only:
        seeds = [0]
    if '--seeds' in args:
        seeds = [int(x) for x in
                 args[args.index('--seeds') + 1].split(',')]
    if downstream_only:
        seeds = [0]
    print(f'seeds={seeds} p>{TH}固定 下流={"省略" if skip_down else "実施"}')

    data = load_data()
    prepare_items(data)
    for name, items in data.items():
        for i, it in items.items():
            _PAIR[(name, i)] = it['row'].get('pair', i)
    f_base, _ = build_phi(data, 'base')
    w_margin = train_oof(data, 'base', f_dim=f_base, margin_c=0.2)
    for items in data.values():
        for it in items.values():
            it['_margin_off'] = phi_offset(it, 'base',
                                          w_margin[it['_fold']])
    apply_custom_offset(data, lambda it: it['_margin_off'])
    for items in data.values():
        for it in items.values():
            it.pop('_phi', None)
            it.pop('_gold_trans', None)
            # 係数別辞書はプール融合用に-0.30だけ残す（score_ofは別途保持）
            it['score_by_coef'] = {-0.30: it['score_by_coef'][-0.30]}
    whole = whole_outs_coef(data, -0.30)
    if not fusion_only:
        build_base(data)
        build_neighborhood_candidates(data, 'both')
        build_pcands_with_chunks(data)
        build_bundles(data)
        for items in data.values():
            for it in items.values():
                it.pop('bundles', None)
        log('候補構築完了')
    if use_cache and os.path.exists(CACHE):
        seg_map = None  # キャッシュ命中時は区間記録不要
    else:
        _pool_map, seg_map = ov.load_h57()
        del _pool_map
    pool_cats = load_pool_cats()
    attr_data = probs_by_attr = None
    classical_high = [i for i, it in data['big'].items()
                      if is_high(it['base'], it['row']['exp'],
                                 it['pool']['rank'])]
    if fusion_only and use_cache and os.path.exists(CACHE):
        drop_heavy(data)
    if not fusion_only:
        attr_data, probs_by_attr, ch = _base_and_decomp(
            data, whole, seeds, pool_cats, downstream_only)
        if ch is not None:
            classical_high = ch

    # プール融合
    print('\n== 2. 古典プール再順位スコア融合（listwise学習, OOF）')
    blob = build_pool_data(data, seg_map, use_cache=use_cache)
    X_all, names = add_interactions(blob['X'])
    cols_map = variant_cols(names)
    if not downstream_only:
        # 基準順位: 古典idx / h57
        starts, ends = blob['starts'], blob['ends']
        row_item = np.repeat(np.arange(len(starts)), ends - starts)
        idx_scores = -blob['X'][:, IDX['log_idx']].astype(np.float64)
        # log_idxは単調なので順位は古典順と一致
        rank_metrics(data, blob, idx_scores, '基準:古典順(idx)',
                     classical_high)
        h57_scores = blob['X'][:, IDX['h57_c']].astype(np.float64)
        rank_metrics(data, blob, h57_scores, '基準:h57順', classical_high)
        # 先生/S9文全体（プール外含む参考）
        for label, outs_fn in (
                ('参考:先生-0.157文全体',
                 lambda nm: {i: it['teachers'][-0.157]
                             for i, it in data[nm].items()}),
                ('参考:先生-0.30文全体',
                 lambda nm: {i: it['teachers'][-0.30]
                             for i, it in data[nm].items()}),
                ('参考:S9文全体',
                 lambda nm: {i: (it['s9'] or it['base'])
                             for i, it in data[nm].items()})):
            for nm in ('big', 'mp'):
                m = sentence_metrics(nm, data[nm], outs_fn(nm))
                extra = f' 対両側{m["both"]}/126' if nm == 'mp' else ''
                print(f'[{label}] {nm} exact{m["exact"]} 高い{m["high"]} '
                      f'かな{m["allkana"]} 直{m["fix"]}/壊{m["brk"]} '
                      f'重{m["weighted"]}{extra}')

        variants = [
            ('h57only', {}),
            ('classical', {}),
            ('cls+teacher', {}),
            ('full_noteacher', {}),
            ('full', {}),
            ('full_ctx', {}),
            ('full_len', {}),
            ('full_ctxlen', {}),
            ('full_bigonly', dict(cols='full',
                                  train_filter=lambda k: k[0] == 'big')),
            ('full_mpweight8', dict(cols='full', mp_weight=8.0)),
            ('full_ctx_mpweight8', dict(cols='full_ctx', mp_weight=8.0)),
        ]
        fusion_scores = {}
        for label, kw in variants:
            cols = cols_map[kw.pop('cols', label)]
            scores = oof_fusion(blob, X_all, cols, seed=0, **kw)
            fusion_scores[label] = scores
            rank_metrics(data, blob, scores, f'融合:{label}(seed0)',
                         classical_high)
            log(f'融合 {label} 完了')
        # seed安定性（full / full_ctx）
        for label in ('full', 'full_ctx'):
            for seed in seeds:
                if seed == 0:
                    continue
                scores = oof_fusion(blob, X_all, cols_map[label], seed=seed)
                rank_metrics(data, blob, scores, f'融合:{label}(seed{seed})',
                             classical_high)
        # 重み（full_ctx, 全データ学習は参考表示のみ・評価には使わない）
        model = train_listwise(X_all[:, cols_map['full_ctx']], starts, ends,
                               blob['exact'],
                               np.ones(len(blob['item_keys']), dtype=bool),
                               np.ones(len(blob['item_keys'])))
        w = model[0]
        col_names = [names[j] for j in cols_map['full_ctx']]
        print(' 融合重み(full_ctx,標準化後,全学習・参考): ' +
              ' '.join(f'{n}={v:+.2f}' for n, v in
                       sorted(zip(col_names, w), key=lambda kv: -abs(kv[1]))))

    if not skip_down:
        base_res0 = ov.evaluate(
            data,
            {attr: {0: probs_by_attr[attr][0]} for attr in ATTRS}
            if 0 in seeds else
            {attr: {0: ov.cv_probs(
                attr_data,
                np.hstack([attr_data[attr].base_X,
                           attr_data[attr].intr_X]),
                0, 'neu025' if attr == 'atoms' else 'plain', attr)}
             for attr in ATTRS},
            whole, [0])
        downstream(data, blob, X_all, cols_map['full_ctx'], attr_data,
                   whole, base_res0)
    log('完了')


if __name__ == '__main__':
    run()
