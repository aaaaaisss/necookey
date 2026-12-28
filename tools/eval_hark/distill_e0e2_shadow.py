#!/usr/bin/env python3
"""先生蒸留 E0・E1・E2 の影評価（docs/TEACHER_DISTILL_DEVICE.md §5）。

既定挙動は変えない。報告用80対は使わない。個人ログは使わない。
再推論なし: Exner latfbキャッシュ（margin offset学習・先生経路）、
S9出力キャッシュ、pool200区間記録（eval-out14 segments.tsv）を再利用する。
E3（cue表）は教師コーパス拡充が前提の中期課題、E4はExner v2待ちのため範囲外。

E0 先生なし静的offset: score = -α×古典辺コスト/1000 + w・φ_base(辺) を
   pool200区間記録の辺グラフでViterbi（文全体）＋k-best20（候補順位）。
   wは (a) margin offset（c=0.2、coef-0.157、OOF）重みの転用、
        (b) gold教師で再学習（同じ構造化パーセプトロン条件＋margin c=0.2、
            学習グラフも区間記録辺のみ、αごとに再学習）。
   α掃引は同一データ上の感度確認であり、α選択の楽観性を含む。
   注意: 区間記録の latticeCost は「その区間を含む候補全体のコストの最小値」
   （SegmentCandidates.kt）で辺コストではない。ここで使う辺コストは
   ラティス由来（オフラインのみ）であり、実機接続には辺コストの
   書き出し口が別途要る（E0の実機再現ギャップ）。さらに adjustedScore
   単独では接続コスト・h57再順位が欠け古典経路を再現しないため、
   追加対照として土台を区間記録の bestPoolRank に替えた版も測る。
E1 実機候補のみ部分採用DP: 候補は古典1位＋S9 1位のみ。原子は
   s9_discriminator.extract と同じ表面diffチャンク（S9出力に読み対応が
   無いため。実機AiMarksも表面切り）。区間記録か画面にある表記だけを
   原子化し、保護区間はveto。経路判別器 p>閾値 のゲートを通ったら
   原子判別器 logit＋連続ボーナス0.5 で部分集合をDP選択、空集合・
   ゲート不通過はチャンク採用（原子 p>閾値）へ戻す。全部かなガード付き。
   素性は実機で作れるもののみ（既存32素性＋静的offset差＋原子数等）。
   切り分け: S9区間マージン（オフラインキャッシュにはあるが実機
   AiTop.spanMargins は未充填）あり／文全体marginのみ（実機条件）。
   pool支持数（何候補に現れるか）は区間記録TSVに無く再現できないため
   入れていない（bestPoolRank/bestScoreが代理として既存素性にある）。
E2 判別器への先生蒸留: 先生（margin offset経路）の原子支持を
   (w) 学習サンプル重み（goldラベルと先生が一致×2／不一致×0.5）、
   (aux) 中立原子への補助ラベル（先生支持=+1→1／-1→0、重み0.5）
   として使う。素性に先生由来値は入れない。同一fold・同一seedで
   E1のdevice条件と比較する。経路ゲートはE1と共通に固定し、
   原子判別器だけを変える。

判別器は wlogreg（同一文・同ラベル候補数で重みを落とし、壊し2倍）、
5-fold CV × 3seed、big+mp合算学習、閾値 p>0.75（主）/0.5（併記）。
評価は exact・高い・全部かな・直し/壊し生件数・重み付き（壊し2倍）、
mp対両側。文脈切替は big=DP / mp=S9文全体（先生文全体は実機に無い）。
"""
import collections
import math
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from boundary_free_shadow import load_data
from chunk_diff_shadow import classical_tiling, fold_of, sentence_metrics
from constrained_viterbi_shadow import train_weighted_logreg
from lattice_teacher_shadow import SETS, is_exact, is_high, is_lenient, load_rows
from multi_teacher_shadow import KANJI, PRIMARY, edge_phi, path_surface
from s9_discriminator import (extract, load_segment_records, predict,
                              screen_quality_feats, surface_kind)
from s9_verify import load_pool, load_s9
from teacher_score_probe import (build_phi, phi_offset, prepare_items,
                                 train_oof, viterbi)
from ev2 import nfkc

T0 = time.time()
ALPHAS = (0.0, 0.02, 0.05, 0.1, 0.157, 0.2, 0.4, 0.8)
DP_BONUS = 0.5


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


def rng(vals):
    return f'{min(vals)}-{max(vals)}' if min(vals) != max(vals) else str(vals[0])


def fmt_ms(label, ms, name):
    s = (f'{label} {name}: exact {rng([m["exact"] for m in ms])} '
         f'誤{rng([m["err"] for m in ms])} 高い{rng([m["high"] for m in ms])} '
         f'全部かな{rng([m["allkana"] for m in ms])} '
         f'直し{rng([m["fix"] for m in ms])}/壊し{rng([m["brk"] for m in ms])} '
         f'重み付き{rng([m["weighted"] for m in ms])} '
         f'高い救済{rng([m["rescued"] for m in ms])}/'
         f'新規{rng([m["newhigh"] for m in ms])}')
    if name == 'mp':
        s += f' 対両側{rng([m["both"] for m in ms])}/126'
    print(s)


def fmt_m(label, m, name, extra=''):
    fmt_ms(label + extra, [m], name)


# ---------- 共通準備: margin offset重み・先生経路 ----------
def prepare_teacher(data):
    prepare_items(data)
    f_base, _ = build_phi(data, 'base')
    w_margin = train_oof(data, 'base', f_dim=f_base, margin_c=0.2)
    # build_phi('base') の素性id割当を再現して名前->id を得る
    # （ブロック素性なし、出現順にidが付く。転用重みを区間辺へ当てるため）
    name_id = {}
    for items in data.values():
        for it in items.values():
            reading = it['row']['reading']
            for s, e, surf in it['edges']:
                rd = reading[s:e]
                for nm in edge_phi((0, len(rd), surf), rd):
                    if nm not in name_id:
                        name_id[nm] = len(name_id)
    assert len(name_id) == f_base, (len(name_id), f_base)
    for name, items in data.items():
        for i, it in items.items():
            w = w_margin[it['_fold']]
            it['_margin_off'] = phi_offset(it, 'base', w)
            it['_w_margin'] = w
            for coef in (PRIMARY, -0.30):
                scores = it['_score0'] + coef * it['_costk'] + it['_margin_off']
                path, _ = viterbi(it, scores.tolist())
                it.setdefault('_teacher_path', {})[coef] = \
                    [it['edges'][j] for j in path]
                it.setdefault('_teacher_surf', {})[coef] = \
                    path_surface(it['_teacher_path'][coef]) or it['base']
    # 名前->id再現の検証: 区間辺のoffsetが phi_offset と一致するか
    checked = 0
    for items in data.values():
        for it in items.values():
            reading = it['row']['reading']
            for e in it['seg_edges'][:5]:
                j = it['_edge_idx'].get(e)
                if j is None:
                    continue
                mine = sum(it['_w_margin'][name_id[nm]]
                           for nm in edge_phi(e, reading))
                assert abs(mine - it['_margin_off'][j]) < 1e-9
                checked += 1
    log(f'margin offset学習完了 素性{len(name_id)}種 名前id検証{checked}辺')
    top = sorted(name_id, key=lambda nm: -abs(w_margin[0][name_id[nm]]))[:8]
    print('  margin重み上位(fold0): '
          + ', '.join(f'{nm}:{w_margin[0][name_id[nm]]:+.3f}' for nm in top))
    return name_id


# ---------- E0 ----------
def seg_prepare(data, name_id):
    """区間記録辺グラフの前計算（辺コスト・φ・goldタイリング）。"""
    vocab = {}
    for items in data.values():
        for it in items.values():
            reading = it['row']['reading']
            edges = it['seg_edges']
            it['_seg_costk'] = np.array([it['costs'][e] / 1000.0
                                         for e in edges])
            it['_seg_rank'] = np.array([it['seg_rank'].get(e, 200)
                                        for e in edges], dtype=float)
            it['_seg_phi_names'] = [edge_phi(e, reading) for e in edges]
            for names in it['_seg_phi_names']:
                for nm in names:
                    if nm not in vocab:
                        vocab[nm] = len(vocab)
            by_start = collections.defaultdict(list)
            for j, e in enumerate(edges):
                by_start[e[0]].append(j)
            it['_seg_by_start'] = by_start
            gold = None
            for exp in it['row']['exp']:
                p = classical_tiling(reading, exp, edges,
                                     [it['costs'][e] for e in edges])
                if p is not None:
                    c = sum(it['costs'][e] for e in p)
                    if gold is None or c < gold[0]:
                        gold = (c, p)
            if gold is not None:
                idx = {e: j for j, e in enumerate(edges)}
                it['_seg_gold_idx'] = [idx[e] for e in gold[1]]
                it['_seg_gold_surf'] = path_surface(gold[1])
            else:
                it['_seg_gold_idx'] = None
                it['_seg_gold_surf'] = None
    for items in data.values():
        for it in items.values():
            it['_seg_phi_ids'] = [[vocab[nm] for nm in names]
                                  for names in it['_seg_phi_names']]
            it['_seg_phi_margin_ids'] = [
                [name_id[nm] for nm in names if nm in name_id]
                for names in it['_seg_phi_names']]
    for name, items in data.items():
        ng = sum(1 for it in items.values() if it['_seg_gold_idx'] is not None)
        print(f'  {name} 区間辺でgoldタイリング可能 {ng}/{len(items)}')
    return vocab


def seg_viterbi(it, scores):
    n = it['n']
    edges = it['seg_edges']
    best = [-1e18] * (n + 1)
    best[0] = 0.0
    back = [None] * (n + 1)
    for pos in range(n):
        if best[pos] <= -1e17:
            continue
        for j in it['_seg_by_start'].get(pos, []):
            e = edges[j][1]
            v = best[pos] + scores[j]
            if v > best[e]:
                best[e] = v
                back[e] = (pos, j)
    if back[n] is None:
        return []
    path, j = [], n
    while j > 0:
        pos, ej = back[j]
        path.append(ej)
        j = pos
    return path[::-1]


def seg_kbest(it, scores, k=20):
    """区間辺グラフのk-best表記（重複除去、降順）。"""
    n = it['n']
    edges = it['seg_edges']
    best_at = [None] * (n + 1)
    best_at[n] = [(0.0, '')]
    for pos in range(n - 1, -1, -1):
        cand = []
        for j in it['_seg_by_start'].get(pos, []):
            rest = best_at[edges[j][1]]
            if not rest:
                continue
            for sc, surf in rest:
                cand.append((scores[j] + sc, edges[j][2] + surf))
        cand.sort(key=lambda x: -x[0])
        seen, kept = set(), []
        for sc, surf in cand:
            key = nfkc(surf)
            if key in seen:
                continue
            seen.add(key)
            kept.append((sc, surf))
            if len(kept) >= k:
                break
        best_at[pos] = kept
    return best_at[0] or []


def train_student_oof(data, alpha, vocab_size, epochs=2, lr=0.05,
                      shrink=0.999, margin_c=0.2, base_of=None):
    """gold再学習: 区間辺グラフ、-αコスト+w・φ、margin損失c。fold別平均重み。"""
    all_items = [(name, it) for name, items in data.items()
                 for it in items.values() if it['_seg_gold_idx'] is not None]
    weights = {}
    for fold in range(5):
        w = np.zeros(vocab_size)
        wsum = np.zeros(vocab_size)
        steps = 0
        train = [it for _, it in all_items if it['_fold'] != fold]
        for _ in range(epochs):
            for it in train:
                off = np.array([sum(w[f] for f in ids)
                                for ids in it['_seg_phi_ids']])
                base = base_of(it) if base_of else -alpha * it['_seg_costk']
                scores = base + off
                if margin_c:
                    scores = scores.copy()
                    mask = np.ones(len(scores), dtype=bool)
                    mask[it['_seg_gold_idx']] = False
                    scores[mask] += margin_c
                path = seg_viterbi(it, scores.tolist())
                pred = ''.join(it['seg_edges'][j][2] for j in path)
                if pred != it['_seg_gold_surf']:
                    for j in it['_seg_gold_idx']:
                        for f in it['_seg_phi_ids'][j]:
                            w[f] += lr
                    for j in path:
                        for f in it['_seg_phi_ids'][j]:
                            w[f] -= lr
                    w = np.clip(w * shrink, -2.0, 2.0)
                steps += 1
                wsum += w
        weights[fold] = wsum / max(steps, 1)
    return weights


def eval_student(data, label, score_fn):
    """score_fn(name,it)->scores list。文全体＋候補順位を出す。"""
    for name, items in data.items():
        outs = {}
        ranks, high_ranks = [], []
        for i, it in items.items():
            kb = seg_kbest(it, score_fn(name, it))
            outs[i] = kb[0][1] if kb else it['base']
            rank = next((r + 1 for r, (_, s) in enumerate(kb)
                         if is_exact(s, it['row']['exp'])), None)
            ranks.append(rank)
            if is_high(it['base'], it['row']['exp'], it['pool']['rank']):
                high_ranks.append(rank)
        m = sentence_metrics(name, items, outs)
        def top(rs, k):
            return sum(1 for r in rs if r is not None and r <= k)
        print(f'{label} {name}: exact {m["exact"]} 誤{m["err"]} '
              f'高い{m["high"]} 全部かな{m["allkana"]} '
              f'直し{m["fix"]}/壊し{m["brk"]} 重み付き{m["weighted"]} '
              f'高い救済{m["rescued"]}/新規{m["newhigh"]}'
              + (f' 対両側{m["both"]}/126' if name == 'mp' else '')
              + f' | 順位 top1 {top(ranks,1)} top5 {top(ranks,5)} '
              f'top20 {top(ranks,20)}/{len(ranks)} '
              f'高い{len(high_ranks)}中top20 {top(high_ranks,20)}')


def run_e0(data, name_id):
    print('== E0 先生なし静的offset（区間記録辺グラフ）')
    for name, items in data.items():
        fmt_m('古典', sentence_metrics(
            name, items, {i: it['base'] for i, it in items.items()}), name)
        for coef in (PRIMARY, -0.30):
            fmt_m(f'先生margin文全体 coef{coef}（参考・ラティス辺）',
                  sentence_metrics(name, items,
                                   {i: it['_teacher_surf'][coef]
                                    for i, it in items.items()}), name)
    vocab = seg_prepare(data, name_id)
    # 対照: コストのみ（w=0）
    eval_student(data, 'E0 対照 コストのみ w=0',
                 lambda name, it: (-it['_seg_costk']).tolist())
    # (a) margin重み転用
    for alpha in ALPHAS:
        def score_fn(name, it, alpha=alpha):
            w = it['_w_margin']
            off = [sum(w[f] for f in ids)
                   for ids in it['_seg_phi_margin_ids']]
            return (-alpha * it['_seg_costk'] + np.array(off)).tolist()
        eval_student(data, f'E0 転用 α={alpha}', score_fn)
    log('E0 転用完了')
    # (b) gold再学習
    for alpha in ALPHAS:
        weights = train_student_oof(data, alpha, len(vocab))

        def score_fn(name, it, alpha=alpha, weights=weights):
            w = weights[it['_fold']]
            off = [sum(w[f] for f in ids) for ids in it['_seg_phi_ids']]
            return (-alpha * it['_seg_costk'] + np.array(off)).tolist()
        eval_student(data, f'E0 再学習 α={alpha}', score_fn)
    log('E0 再学習完了')
    # 追加対照（設計外）: 土台を区間記録で作れる bestPoolRank に替える。
    # adjustedScore単独の土台が古典経路を再現しないため、静的offsetが
    # 「まともな土台への系統補正」として効くかを切り分ける。
    print('== E0追加対照 rank土台 score=-γlog1p(bestPoolRank)-αcost/1000+w・φ')
    # γ>0 の一様倍率は順位を変えないため γ=1 のみ
    eval_student(data, 'E0 rank土台 w=0 γ=1',
                 lambda name, it: (-np.log1p(it['_seg_rank'])).tolist())
    for alpha in (0.0, 0.05):
        def score_fn(name, it, alpha=alpha):
            w = it['_w_margin']
            off = [sum(w[f] for f in ids)
                   for ids in it['_seg_phi_margin_ids']]
            return (-np.log1p(it['_seg_rank'])
                    - alpha * it['_seg_costk'] + np.array(off)).tolist()
        eval_student(data, f'E0 rank土台 転用 γ=1 α={alpha}', score_fn)
    for alpha in (0.0, 0.05):
        weights = train_student_oof(
            data, alpha, len(vocab),
            base_of=lambda it, alpha=alpha:
            -np.log1p(it['_seg_rank']) - alpha * it['_seg_costk'])

        def score_fn(name, it, alpha=alpha, weights=weights):
            w = weights[it['_fold']]
            off = [sum(w[f] for f in ids) for ids in it['_seg_phi_ids']]
            return (-np.log1p(it['_seg_rank'])
                    - alpha * it['_seg_costk'] + np.array(off)).tolist()
        eval_student(data, f'E0 rank土台 再学習 γ=1 α={alpha}', score_fn)
    log('E0 rank土台完了')


# ---------- E1/E2 原子構築 ----------
def build_atoms(data, name_id):
    """古典1位 vs S9 1位の表面diff原子＋実機素性＋先生支持（素性には入れない）。"""
    atoms = []          # 全原子（dataset/id付き）
    by_item = {}        # (name,id) -> [atom,...]
    s9_all = {}
    for name in ('big', 'mp'):
        rows = load_rows(name)
        pool = load_pool(SETS[name]['pool'])
        segrec = load_segment_records(SETS[name]['segments'])
        s9 = load_s9(SETS[name]['s9'])
        s9_all[name] = s9
        items = extract(rows, pool, segrec, s9, name == 'mp', name)
        # 静的offset差・先生支持の付与
        for a in items:
            it = data[name][a['id']]
            w = it['_w_margin']
            s_rec = segrec.get(a['id'], {}).get(nfkc(a['s_chunk'])) \
                if a['s_chunk'] else None
            c_rec = segrec.get(a['id'], {}).get(nfkc(a['c_chunk'])) \
                if a['c_chunk'] else None

            def phi_sum(rec, surf):
                if rec is None:
                    return None
                rd = rec['reading']
                return sum(w[name_id[nm]] for nm in
                           edge_phi((0, len(rd), surf), rd) if nm in name_id)
            s_off, c_off = phi_sum(s_rec, a['s_chunk']), phi_sum(c_rec, a['c_chunk'])
            offset_diff = (s_off - c_off) if (s_off is not None
                                              and c_off is not None) else 0.0
            offset_known = 1.0 if (s_off is not None
                                   and c_off is not None) else 0.0
            # 先生支持: 先生経路の該当読み区間表記、無ければ部分文字列
            teacher = it['_teacher_surf'][PRIMARY]
            tpath = it['_teacher_path'][PRIMARY]

            def teacher_span(rec):
                if rec is None:
                    return None
                parts = [surf for s, e, surf in tpath
                         if rec['start'] <= s and e <= rec['end']]
                covered = sum(e - s for s, e, _ in tpath
                              if rec['start'] <= s and e <= rec['end'])
                if covered != rec['end'] - rec['start']:
                    return None
                return ''.join(parts)
            support = 0
            ts, tc = teacher_span(s_rec), teacher_span(c_rec)
            if ts is not None and nfkc(ts) == nfkc(a['s_chunk']):
                support = 1
            elif tc is not None and nfkc(tc) == nfkc(a['c_chunk']):
                support = -1
            elif a['s_chunk'] and a['s_chunk'] in teacher \
                    and not (a['c_chunk'] and a['c_chunk'] in teacher):
                support = 1
            elif a['c_chunk'] and a['c_chunk'] in teacher \
                    and not (a['s_chunk'] and a['s_chunk'] in teacher):
                support = -1
            a['support'] = support
            a['offset_diff'] = offset_diff
            a['offset_known'] = offset_known
            a['s_known'] = 1.0 if s_rec is not None else 0.0
            a['c_known'] = 1.0 if c_rec is not None else 0.0
            a['group'] = it['row'].get('pair', a['id'])
            atoms.append(a)
            by_item.setdefault((name, a['id']), []).append(a)
    # 原子数・位置・全部かな素性を足し、device/span 2種の素性を作る
    for (name, i), lst in by_item.items():
        lst.sort(key=lambda a: a['i1'])
        base = data[name][i]['base']
        for idx, a in enumerate(lst):
            applied = base[:a['i1']] + a['s_chunk'] + base[a['i2']:]
            extra = [len(lst), idx, 1.0 if idx == 0 else 0.0,
                     1.0 if idx == len(lst) - 1 else 0.0,
                     1.0 if (KANJI.search(base)
                             and not KANJI.search(applied)) else 0.0,
                     a['offset_diff'], a['offset_known'],
                     a['s_known'], a['c_known']]
            a['feats_span'] = list(a['feats']) + extra
            margin = s9_all[name][i]['margin']
            device = list(a['feats'])
            device[0] = math.log1p(max(margin, 0.0))
            device[1] = 1.0 if margin >= 500 else 0.0
            device[2] = 1.0 if margin >= 2000 else 0.0
            a['feats_device'] = device + extra
    for name in ('big', 'mp'):
        sub = [a for a in atoms if a['dataset'] == name]
        lab = collections.Counter(a['label'] for a in sub)
        sup = collections.Counter((a['label'], a['support']) for a in sub)
        print(f'  {name} 原子{len(sub)} 直し{lab[1]}/壊し{lab[0]}/中立{lab[-1]} '
              f'保護{sum(a["protected"] for a in sub)} '
              f'S9側記録known{sum(a["s_known"] for a in sub):.0f} '
              f'古典側known{sum(a["c_known"] for a in sub):.0f} '
              f'offset既知{sum(a["offset_known"] for a in sub):.0f}')
        print(f'    先生支持×ラベル: '
              + ' '.join(f'label{l}/sup{s}:{sup[(l, s)]}'
                         for l in (1, 0, -1) for s in (1, 0, -1)))
    return atoms, by_item, s9_all


def build_paths(data, by_item, s9_all):
    """経路（S9文全体）判別器の項目。素性は実機で作れるもののみ。"""
    paths = {}
    for name, items in data.items():
        for i, it in items.items():
            lst = by_item.get((name, i), [])
            if not lst:
                continue
            s9 = s9_all[name][i]
            surf = s9['out']
            screen = it['row'].get('screen') or ''
            base_ok = is_lenient(it['base'], it['row']['exp'])
            s9_ok = is_lenient(surf, it['row']['exp'])
            label = 1 if (s9_ok and not base_ok) else \
                0 if (base_ok and not s9_ok) else -1
            feats = [
                math.log1p(max(s9['margin'], 0.0)),
                1.0 if s9['margin'] >= 500 else 0.0,
                1.0 if s9['margin'] >= 2000 else 0.0,
                len(lst), len(surf) - len(it['base']),
                it['n'] / 32.0, 1.0 if screen or it['row'].get('ctx') else 0.0,
                1.0 if surf and not KANJI.search(surf) else 0.0,
                1.0 if it['base'] and not KANJI.search(it['base']) else 0.0,
                1.0 if surf and surf in screen else 0.0,
                1.0 if it['base'] and it['base'] in screen else 0.0,
                min(a['feats_device'][5] for a in lst),
                sum(a['feats_device'][5] for a in lst) / len(lst),
                min(a['feats_device'][6] for a in lst),
                sum(a['offset_diff'] for a in lst) / len(lst),
                sum(a['offset_known'] for a in lst) / len(lst),
                1.0 if any(a['protected'] for a in lst) else 0.0,
                sum(a['s_known'] for a in lst) / len(lst),
            ] + surface_kind(surf) + surface_kind(it['base']) \
                + screen_quality_feats(screen, it['base'], surf, it['base'])
            paths[(name, i)] = dict(dataset=name, id=i, label=label,
                                    feats=feats,
                                    group=it['row'].get('pair', i),
                                    surf=surf)
    for name in ('big', 'mp'):
        sub = [p for p in paths.values() if p['dataset'] == name]
        lab = collections.Counter(p['label'] for p in sub)
        print(f'  {name} 経路項目{len(sub)} 直し{lab[1]}/壊し{lab[0]}/中立{lab[-1]}')
    return paths


def cv_probs(entries, seed, feat_key='feats_device', variant='base'):
    """entries: label/feats/group/dataset/id(/support) を持つdict列。

    variant: base（goldラベルのみ）/ e2w（先生一致で重み付け）/
             e2aux（中立へ先生補助ラベル）。戻り値 id(entry)->p。
    """
    probs = {}
    for fold in range(5):
        train, test = [], []
        for e in entries:
            if fold_of(e['dataset'], e['group'], seed) == fold:
                test.append(e)
            elif e['label'] >= 0 and not e.get('protected'):
                y = e['label']
                wmul = 1.0
                if variant == 'e2w':
                    agree = (y == 1 and e['support'] == 1) or \
                        (y == 0 and e['support'] == -1)
                    disagree = (y == 1 and e['support'] == -1) or \
                        (y == 0 and e['support'] == 1)
                    wmul = 2.0 if agree else 0.5 if disagree else 1.0
                train.append((e, y, wmul))
            elif variant == 'e2aux' and e['label'] < 0 \
                    and e.get('support', 0) != 0 and not e.get('protected'):
                train.append((e, 1 if e['support'] == 1 else 0, 0.5))
        if not train or not test:
            continue
        counts = collections.Counter(
            (e['dataset'], e['id'], y) for e, y, _ in train)
        extra_w = np.array([
            wmul / math.sqrt(counts[(e['dataset'], e['id'], y)])
            for e, y, wmul in train])
        X = np.array([e[feat_key] for e, _, _ in train], dtype=float)
        y = np.array([y for _, y, _ in train], dtype=float)
        model = train_weighted_logreg(X, y, extra_w)
        Xt = np.array([e[feat_key] for e in test], dtype=float)
        for e, p in zip(test, predict(model, Xt)):
            probs[id(e)] = float(p)
    return probs


def apply_atoms(base, taken):
    parts, pos = [], 0
    for a in sorted(taken, key=lambda x: x['i1']):
        parts.append(base[pos:a['i1']])
        parts.append(a['s_chunk'])
        pos = a['i2']
    parts.append(base[pos:])
    return ''.join(parts)


def is_allkana(base, surf):
    return bool(KANJI.search(base) and surf and not KANJI.search(surf))


def chunk_out_item(it, lst_all, atom_probs, th, guard=True):
    taken = [a for a in lst_all
             if not a['protected'] and atom_probs.get(id(a), 0.0) > th]
    while guard and taken and is_allkana(it['base'],
                                         apply_atoms(it['base'], taken)):
        taken.remove(min(taken, key=lambda a: atom_probs.get(id(a), 0.0)))
    return apply_atoms(it['base'], taken) if taken else it['base']


def chunk_outs(data, name, by_item, atom_probs, th, guard=True):
    return {i: chunk_out_item(it, by_item.get((name, i), []),
                              atom_probs, th, guard)
            for i, it in data[name].items()}


def logit(p):
    p = min(max(p, 1e-6), 1 - 1e-6)
    return math.log(p / (1 - p))


def dp_outs(data, name, by_item, paths, atom_probs, path_probs, th):
    outs, stats = {}, collections.Counter()
    for i, it in data[name].items():
        lst = [a for a in by_item.get((name, i), []) if not a['protected']]
        path = paths.get((name, i))
        if path is None or path_probs.get(id(path), 0.0) <= th or not lst:
            outs[i] = chunk_out_item(it, by_item.get((name, i), []),
                                     atom_probs, th)
            stats['fallback_gate'] += 1
            continue
        ps = [atom_probs.get(id(a), 0.5) for a in lst]
        states = {False: (0.0, ())}
        for idx, p in enumerate(ps):
            new = {}
            for prev, (val, taken) in states.items():
                if False not in new or val > new[False][0]:
                    new[False] = (val, taken)
                v = val + logit(p) + (DP_BONUS if prev else 0.0)
                if True not in new or v > new[True][0]:
                    new[True] = (v, taken + (idx,))
            states = new
        _, taken_idx = max(states.values(), key=lambda x: x[0])
        if not taken_idx:
            outs[i] = chunk_out_item(it, by_item.get((name, i), []),
                                     atom_probs, th)
            stats['fallback_empty'] += 1
            continue
        taken = [lst[k] for k in taken_idx]
        while taken and is_allkana(it['base'],
                                   apply_atoms(it['base'], taken)):
            taken.remove(min(taken, key=lambda a: atom_probs.get(id(a), 0.0)))
            stats['guard_drop'] += 1
        if not taken:
            outs[i] = chunk_out_item(it, by_item.get((name, i), []),
                                     atom_probs, th)
            stats['fallback_guard'] += 1
            continue
        outs[i] = apply_atoms(it['base'], taken)
        stats['full' if len(taken) == len(lst) else 'proper'] += 1
    return outs, stats


def gated_whole_outs(data, name, by_item, paths, atom_probs, path_probs, th):
    outs = {}
    for i, it in data[name].items():
        path = paths.get((name, i))
        if path is not None and path_probs.get(id(path), 0.0) > th:
            outs[i] = path['surf']
        else:
            outs[i] = chunk_out_item(it, by_item.get((name, i), []),
                                     atom_probs, th)
    return outs


def evaluate(data, label, outs_fn, ths=(0.75, 0.5)):
    """outs_fn(seed,th,name)->outs。結果dictを返す。"""
    results = {}
    for th in ths:
        for name in ('big', 'mp'):
            ms = []
            for seed in range(3):
                outs = outs_fn(seed, th, name)
                results[(seed, th, name)] = outs
                ms.append(sentence_metrics(name, data[name], outs))
            fmt_ms(f'{label} p>{th}', ms, name)
    return results


def run_e1e2(data, name_id):
    print('== E1 実機候補のみ部分採用DP / E2 先生蒸留')
    atoms, by_item, s9_all = build_atoms(data, name_id)
    paths = build_paths(data, by_item, s9_all)
    path_entries = list(paths.values())
    for p in path_entries:
        p['feats_device'] = p['feats']
    path_probs = {seed: cv_probs(path_entries, seed) for seed in range(3)}

    for name, items in data.items():
        fmt_m('古典', sentence_metrics(
            name, items, {i: it['base'] for i, it in items.items()}), name)
        fmt_m('S9文全体（無条件）', sentence_metrics(
            name, items, {i: s9_all[name][i]['out']
                          for i in items}), name)

    probs = {}
    probs['device'] = {seed: cv_probs(atoms, seed, 'feats_device')
                       for seed in range(3)}
    probs['span'] = {seed: cv_probs(atoms, seed, 'feats_span')
                     for seed in range(3)}
    probs['e2w'] = {seed: cv_probs(atoms, seed, 'feats_device', 'e2w')
                    for seed in range(3)}
    probs['e2aux'] = {seed: cv_probs(atoms, seed, 'feats_device', 'e2aux')
                      for seed in range(3)}
    log('判別器学習完了')

    # 原子レベル採用内訳（p>0.75、ラベル付き原子、3seed平均）
    for key in ('device', 'span', 'e2w', 'e2aux'):
        fix = brk = neu = 0.0
        for seed in range(3):
            for a in atoms:
                if a['protected'] or probs[key][seed].get(id(a), 0.0) <= 0.75:
                    continue
                if a['label'] == 1:
                    fix += 1 / 3
                elif a['label'] == 0:
                    brk += 1 / 3
                else:
                    neu += 1 / 3
        print(f'  原子採用 p>0.75 [{key}] 直し{fix:.1f}/壊し{brk:.1f}/'
              f'中立{neu:.1f} 重み付き{fix - 2 * brk:+.1f}（3seed平均）')

    results = {}
    results['chunk_device'] = evaluate(
        data, 'E1 チャンクのみ device',
        lambda seed, th, name: chunk_outs(data, name, by_item,
                                          probs['device'][seed], th))
    results['dp_device'] = evaluate(
        data, 'E1 部分採用DP device（文marginのみ）',
        lambda seed, th, name: dp_outs(data, name, by_item, paths,
                                       probs['device'][seed],
                                       path_probs[seed], th)[0])
    # DP内訳（p>0.75、3seed合計）
    for name in ('big', 'mp'):
        agg = collections.Counter()
        for seed in range(3):
            _, st = dp_outs(data, name, by_item, paths, probs['device'][seed],
                            path_probs[seed], 0.75)
            agg.update(st)
        print(f'  E1 DP内訳 p>0.75 {name}（3seed合計） {dict(sorted(agg.items()))}')
    results['dp_span'] = evaluate(
        data, 'E1 部分採用DP span（区間marginあり・実機未充填）',
        lambda seed, th, name: dp_outs(data, name, by_item, paths,
                                       probs['span'][seed],
                                       path_probs[seed], th)[0])
    results['gated_whole'] = evaluate(
        data, 'E1 経路ゲート文全体+チャンク device',
        lambda seed, th, name: gated_whole_outs(
            data, name, by_item, paths, probs['device'][seed],
            path_probs[seed], th))

    print('== E2 先生蒸留（device素性、経路ゲート共通）')
    results['dp_e2w'] = evaluate(
        data, 'E2-w 重み付け DP',
        lambda seed, th, name: dp_outs(data, name, by_item, paths,
                                       probs['e2w'][seed],
                                       path_probs[seed], th)[0])
    results['dp_e2aux'] = evaluate(
        data, 'E2-aux 補助ラベル DP',
        lambda seed, th, name: dp_outs(data, name, by_item, paths,
                                       probs['e2aux'][seed],
                                       path_probs[seed], th)[0])
    results['chunk_e2w'] = evaluate(
        data, 'E2-w 重み付け チャンク',
        lambda seed, th, name: chunk_outs(data, name, by_item,
                                          probs['e2w'][seed], th),
        ths=(0.75,))
    results['chunk_e2aux'] = evaluate(
        data, 'E2-aux 補助ラベル チャンク',
        lambda seed, th, name: chunk_outs(data, name, by_item,
                                          probs['e2aux'][seed], th),
        ths=(0.75,))

    # seed対応差分（同一fold・同一seedの対比較、p>0.75）
    print('== seed対応差分 p>0.75（各seedの差、exact/高い/全部かな/重み付き）')
    for label, key, base_key in (
            ('DP device - チャンク device', 'dp_device', 'chunk_device'),
            ('DP span - DP device', 'dp_span', 'dp_device'),
            ('E2-w DP - DP device', 'dp_e2w', 'dp_device'),
            ('E2-aux DP - DP device', 'dp_e2aux', 'dp_device'),
            ('E2-w チャンク - チャンク device', 'chunk_e2w', 'chunk_device'),
            ('E2-aux チャンク - チャンク device', 'chunk_e2aux',
             'chunk_device')):
        for name in ('big', 'mp'):
            diffs = []
            for seed in range(3):
                m = sentence_metrics(name, data[name],
                                     results[key][(seed, 0.75, name)])
                b = sentence_metrics(name, data[name],
                                     results[base_key][(seed, 0.75, name)])
                diffs.append('/'.join(f'{m[k] - b[k]:+d}' for k in
                                      ('exact', 'high', 'allkana',
                                       'weighted')))
            print(f'  {label} {name}: ' + '  '.join(diffs))

    # 文脈切替: big=DP / mp=S9文全体（無条件・ゲート付き）vs 統一
    print('== 文脈切替（big=文脈なし / mp=文脈あり、交絡に注意）p>0.75')
    s9_whole = {name: {i: s9_all[name][i]['out'] for i in data[name]}
                for name in data}
    for label, mp_outs_fn in (
            ('DP統一', lambda seed: results['dp_device'][(seed, 0.75, 'mp')]),
            ('big=DP/mp=S9文全体無条件', lambda seed: s9_whole['mp']),
            ('big=DP/mp=ゲート文全体',
             lambda seed: results['gated_whole'][(seed, 0.75, 'mp')])):
        agg, boths = [], []
        for seed in range(3):
            tot = collections.Counter()
            for name, outs in (('big', results['dp_device'][(seed, 0.75, 'big')]),
                               ('mp', mp_outs_fn(seed))):
                m = sentence_metrics(name, data[name], outs)
                for k in ('exact', 'err', 'high', 'allkana', 'fix', 'brk',
                          'weighted', 'rescued', 'newhigh'):
                    tot[k] += m[k]
                if name == 'mp':
                    boths.append(m['both'])
            agg.append(tot)
        print(f'  {label}: 合算exact {rng([a["exact"] for a in agg])} '
              f'誤{rng([a["err"] for a in agg])} '
              f'高い{rng([a["high"] for a in agg])} '
              f'全部かな{rng([a["allkana"] for a in agg])} '
              f'直し{rng([a["fix"] for a in agg])}/壊し{rng([a["brk"] for a in agg])} '
              f'重み付き{rng([a["weighted"] for a in agg])} '
              f'対両側{rng(boths)}/126')
    log('E1/E2完了')


def main():
    data = load_data()
    name_id = prepare_teacher(data)
    which = sys.argv[1] if len(sys.argv) > 1 else 'all'
    if which in ('all', 'e0'):
        run_e0(data, name_id)
    if which in ('all', 'e1e2'):
        run_e1e2(data, name_id)
    log('完了')


if __name__ == '__main__':
    main()
