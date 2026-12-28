#!/usr/bin/env python3
"""E1拡張: 実機候補のみ（古典+S9+停止時pool200）での部分採用DP影評価。

既存 distill_e0e2_shadow.py の E1 は候補が古典1位+S9 1位のみで、
pool200区間記録は素性/veto止まりだった。ここでは候補生成自体を
停止時pool200まで広げ、同じ評価軸で拡張する。既定挙動は変えない。
報告用80対は使わない。原文は出力しない。再推論なし（既存キャッシュのみ）。

候補（すべて実機で作れるものだけ。Exner先生経路は候補にも素性にも入れない。
静的offset差のような先生蒸留素性も入れない）:
  s9      : S9 1位の表面diff原子（既存E1の再現。ただしoffset素性は除去し、
            素性スキーマは他候補と共通化したため数字は既存E1と一致しない）
  pool    : pool200区間記録の再結合k-best経路（辺点 = clip(marginVsRival)
            - log1p(bestPoolRank)、joint_recomb.py の margin_rank 代理点。
            区間記録だけで作れる）。古典と同表記を除いた上位1本/5本。
            感度として rank代理点 / combo_s9代理点（support+margin+rank
            +S9語一致）でも s9+pool1 を測る。
  seg     : 古典タイリング最大3辺・読み12字までの区間について、区間記録
            タイリング上位3件を原子化（boundary_free_shadow の seg候補の
            実機版。順位付けは margin_rank 代理点のみ）。
  learned : 区間記録辺の学習辺スコア（構造化パーセプトロン、goldタイリング
            教師、素性は rank/margin/bestScore/latticeCost/expr/support/
            平均h57/出典/表記種/S9語一致/画面一致/古典辺か、のみ）で
            Viterbi再結合した経路。辺モデルの学習リークを避けるため
            入れ子OOF: 外側fold f のテスト経路は f 除外で学習した辺モデル、
            学習行（fold g≠f）の経路は f,g 除外で学習した辺モデルで作る。
            support/平均h57 は停止時pool候補列を保持すれば実機で作れる
            （区間記録への追加が要る点は報告に明記する）。

採用: 既存E1と同じく経路ゲート（文単位判別器 p>閾値で最高確率経路）→
原子判別器 logit + 連続ボーナス0.5 の部分集合DP、空集合・ゲート不通過は
チャンク採用（原子 p>閾値、重なりは確率降順の貪欲非重複）へ戻す。
全部かなガード・保護区間veto付き。seg原子は経路が無いのでチャンク採用のみ。
判別器は wlogreg（同一文で重なる同ラベル候補数で重みを落とし、壊し2倍）、
5-fold CV × 3seed、big+mp合算学習、閾値 p>0.75（主）/0.5（併記）。
中立原子・中立経路は学習から除外する（plain条件）。
評価は exact/誤り/旧高い（repair_cost high）/全部かな/直し・壊し生件数/
壊し2倍重み付き、mp対両側。文脈切替（big=DP / mp=S9文全体）も併記する。

データ: big4000（左文脈なし、pool200）+ 最小対調整用252件（左+画面、
pool記録は50件分しか無い点に注意）。S9出力・区間記録・pool候補列は
eval-out14/9/8 の既存キャッシュ。
使い方: e1_device_pool_shadow.py [--seeds 0,1,2] [--skip-seg] [--skip-learned]
"""
import collections
import difflib
import hashlib
import math
import os
import re
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                '..', 'eval_border'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from ev2 import lenient_eq, nfkc
from lattice_teacher_shadow import SETS, is_exact, is_high, is_lenient, load_rows
from minimal_pairs import kana_kind
from s9_discriminator import (extract, load_segment_records, predict,
                              screen_quality_feats, surface_kind)
from s9_verify import load_pool, load_s9

T0 = time.time()
DP_BONUS = 0.5
KANJI = re.compile(r'[㐀-䶿一-鿿豈-﫿々]')
KATA = re.compile(r'[ァ-ヺー]')
HIRA = re.compile(r'[ぁ-ゖ]')
DIGIT = re.compile(r'[0-9０-９]')
SOURCES = ('s9', 'pool', 'seg', 'learned')


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


def fold_of(dataset, group, seed=0):
    h = hashlib.md5(f'{seed}:{dataset}:{group}'.encode()).hexdigest()
    return int(h[:8], 16) % 5


def rng(vals):
    return f'{min(vals)}-{max(vals)}' if min(vals) != max(vals) else str(vals[0])


# ---------- データ読み込み（実機で取れる記録だけ） ----------
def load_dataset(name):
    rows = load_rows(name)
    pool = load_pool(SETS[name]['pool'])
    s9 = load_s9(SETS[name]['s9'])
    prefix = SETS[name]['pool'].replace('.pool.tsv', '')
    # pool候補列: support/平均h57、表記->(最良idx,h57)、古典タイリング
    support = collections.defaultdict(dict)
    poolmap = collections.defaultdict(dict)
    final_tiling = {}
    for line in open(prefix + '.scores.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or f[0] not in rows or len(f) < 6:
            continue
        i, idx, surf, h57 = f[0], int(f[1]), f[2], float(f[3])
        key = nfkc(surf)
        if key not in poolmap[i] or idx < poolmap[i][key][0]:
            poolmap[i][key] = (idx, h57)
        toks, reads = f[4].split('/'), f[5].split('/')
        pos, edges = 0, []
        for tok, rd in zip(toks, reads):
            e = (pos, pos + len(rd), tok)
            edges.append(e)
            pos += len(rd)
            a = support[i].get(e)
            if a is None:
                support[i][e] = [1, h57]
            else:
                a[0] += 1
                a[1] += h57
        if key == nfkc(pool[i]['final']):
            final_tiling[i] = edges
    # 区間記録
    segs = collections.defaultdict(list)
    seg_by_key = collections.defaultdict(dict)
    for line in open(SETS[name]['segments'], encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or f[0] not in rows or len(f) < 12:
            continue
        rec = dict(s=int(f[1]), e=int(f[2]), surf=f[4],
                   sources=set(f[5].split('+')), rank=int(f[6]),
                   score=float(f[7]), cost=int(f[8]), type=int(f[9]),
                   expr=float(f[10]),
                   margin=float(f[11]) if f[11] else None)
        segs[f[0]].append(rec)
        seg_by_key[f[0]][(rec['s'], rec['e'], rec['surf'])] = rec
    items = {}
    for i, r in rows.items():
        for rec in segs[i]:
            cnt, ssum = support[i].get((rec['s'], rec['e'], rec['surf']),
                                       (0, 0.0))
            rec['support'] = cnt
            rec['mean_h57'] = ssum / cnt if cnt else -20.0
        classical = final_tiling.get(i, [])
        items[i] = dict(
            row=r, pool=pool[i], base=pool[i]['final'], classical=classical,
            n=len(r['reading']), group=r.get('pair', i),
            s9=s9[i], segs=segs[i], seg_by_key=seg_by_key[i],
            poolmap=poolmap[i],
            s9_span_surfs={nfkc(x) for x, _ in s9[i]['spans']},
            classical_set=set(classical),
        )
        by_start = collections.defaultdict(list)
        for rec in segs[i]:
            by_start[rec['s']].append(rec)
        items[i]['seg_by_start'] = by_start
    return items


# ---------- 指標（キャッシュ付き） ----------
class Metrics:
    def __init__(self, data):
        self.data = data
        self.cache = {}
        self.base_flags = {}
        for name, items in data.items():
            for i, it in items.items():
                self.base_flags[(name, i)] = self.flags(name, i, it['base'])

    def flags(self, name, i, out):
        key = (name, i, nfkc(out))
        v = self.cache.get(key)
        if v is None:
            it = self.data[name][i]
            exp = it['row']['exp']
            v = (is_exact(out, exp), is_lenient(out, exp),
                 is_high(out, exp, it['pool']['rank']),
                 kana_kind(out, exp) == 'all')
            self.cache[key] = v
        return v

    def __call__(self, name, outs):
        m = collections.Counter()
        pairs = collections.defaultdict(list)
        for i, it in self.data[name].items():
            o = outs[i]
            ex, ok, high, allk = self.flags(name, i, o)
            _, bok, bhigh, _ = self.base_flags[(name, i)]
            m['exact'] += ex
            m['err'] += not ok
            m['high'] += high
            m['allkana'] += allk
            if nfkc(o) != nfkc(it['base']):
                m['changed'] += 1
                m['fix'] += ok and not bok
                m['brk'] += bok and not ok
                m['rescued'] += bhigh and ok
                m['newhigh'] += high and not bhigh
            if 'pair' in it['row']:
                pairs[it['row']['pair']].append(ex)
        m['weighted'] = m['fix'] - 2 * m['brk']
        m['both'] = (sum(1 for v in pairs.values() if len(v) == 2 and all(v))
                     if pairs else None)
        return m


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


# ---------- 区間記録の集約素性 ----------
def agg_records(recs):
    """区間記録列 -> 集約dict（無ければ known=0）。"""
    if not recs:
        return dict(known=0.0, rank_min=200.0, rank_log=math.log1p(200),
                    score=0.0, margin=0.0, margin_known=0.0, expr=0.0,
                    support_log=0.0, mean_h57=-20.0, costk=0.0,
                    protected=0.0, expr_bank=0.0)
    margins = [r['margin'] for r in recs if r['margin'] is not None]
    return dict(
        known=1.0,
        rank_min=float(min(r['rank'] for r in recs)),
        rank_log=float(np.mean([math.log1p(r['rank']) for r in recs])),
        score=float(np.mean([r['score'] for r in recs])),
        margin=float(np.mean(margins)) if margins else 0.0,
        margin_known=1.0 if margins else 0.0,
        expr=float(max(r['expr'] for r in recs)),
        support_log=float(np.mean([math.log1p(r['support']) for r in recs])),
        mean_h57=float(np.mean([r['mean_h57'] for r in recs])),
        costk=float(np.mean([r['cost'] for r in recs])) / 1000.0,
        protected=1.0 if any(r['sources'] &
                             {'user_dictionary', 'learned_dictionary'}
                             for r in recs) else 0.0,
        expr_bank=1.0 if any('expression_bank' in r['sources']
                             for r in recs) else 0.0,
    )


def records_for_edges(it, edges):
    return [it['seg_by_key'][e] for e in edges if e in it['seg_by_key']]


# ---------- 原子・経路の素性 ----------
def atom_feats(it, source, c_chunk, t_chunk, i1, i2, margin, c_agg, t_agg,
               atom_count, atom_idx, path_rank, path_score_diff,
               boundary_change, alt_edges_n, cls_edges_n, span_len):
    base = it['base']
    screen = it['row'].get('screen') or ''
    has_ctx = bool(screen or it['row'].get('ctx'))
    applied = base[:i1] + t_chunk + base[i2:]
    hit = it['poolmap'].get(nfkc(applied))
    base_hit = it['poolmap'].get(nfkc(base))
    margin_c = min(max(margin, 0.0), 1e6)
    feats = [
        math.log1p(margin_c),
        1.0 if margin_c >= 500 else 0.0,
        1.0 if margin_c >= 2000 else 0.0,
        c_agg['margin'], c_agg['margin_known'],
        (t_agg['score'] - c_agg['score'])
        if t_agg['known'] and c_agg['known'] else 0.0,
        t_agg['rank_min'] / 50.0 if t_agg['known'] else 1.0,
        c_agg['rank_min'] / 50.0 if c_agg['known'] else 1.0,
        len(t_chunk), len(c_chunk), len(t_chunk) - len(c_chunk),
        t_agg['expr'],
        1.0 if t_chunk and t_chunk in screen else 0.0,
        1.0 if has_ctx else 0.0,
        i1 / max(len(base), 1),
        it['n'] / 32.0,
    ] + surface_kind(t_chunk) + surface_kind(c_chunk) + [
        1.0 if c_chunk and c_chunk in screen else 0.0,
    ] + screen_quality_feats(screen, c_chunk, t_chunk, base, i1, i2) + [
        # 候補源と pool200 由来の追加素性（すべて実機で作れる）
        1.0 if source == 's9' else 0.0,
        1.0 if source == 'pool' else 0.0,
        1.0 if source == 'seg' else 0.0,
        1.0 if source == 'learned' else 0.0,
        min(atom_count, 20) / 5.0,
        atom_idx / max(atom_count - 1, 1) if atom_count > 1 else 0.0,
        1.0 if atom_idx == 0 else 0.0,
        1.0 if atom_idx == atom_count - 1 else 0.0,
        1.0 if (KANJI.search(base) and applied
                and not KANJI.search(applied)) else 0.0,
        t_agg['known'], c_agg['known'],
        t_agg['support_log'] - c_agg['support_log'],
        t_agg['mean_h57'] - c_agg['mean_h57'],
        t_agg['margin'] - c_agg['margin'],
        t_agg['expr'] - c_agg['expr'],
        c_agg['costk'] - t_agg['costk'],
        c_agg['rank_log'] - t_agg['rank_log'],
        t_agg['expr_bank'], c_agg['expr_bank'],
        1.0 if boundary_change else 0.0,
        alt_edges_n, cls_edges_n,
        span_len / 8.0 if span_len is not None else 0.0,
        1.0 if span_len is not None else 0.0,
        min(path_rank, 20) / 5.0,
        path_score_diff if path_score_diff is not None else 0.0,
        1.0 if path_score_diff is not None else 0.0,
        1.0 if t_chunk and nfkc(t_chunk) in it['s9_span_surfs'] else 0.0,
        1.0 if c_chunk and nfkc(c_chunk) in it['s9_span_surfs'] else 0.0,
        1.0 if t_chunk and t_chunk in it['s9']['out'] else 0.0,
        1.0 if hit else 0.0,
        math.log1p(hit[0]) if hit else math.log1p(200),
        (hit[1] - base_hit[1]) if hit and base_hit else 0.0,
    ]
    return feats


def make_atom(name, i, it, source, path_id, i1, i2, c_chunk, t_chunk,
              margin, c_agg, t_agg, atom_count, atom_idx, path_rank,
              path_score_diff, boundary_change, alt_edges_n, cls_edges_n,
              span_len, protected):
    base = it['base']
    applied = base[:i1] + t_chunk + base[i2:]
    base_ok = is_lenient(base, it['row']['exp'])
    applied_ok = is_lenient(applied, it['row']['exp'])
    label = 1 if (applied_ok and not base_ok) else \
        0 if (base_ok and not applied_ok) else -1
    return dict(dataset=name, id=i, group=it['group'], source=source,
                path_id=path_id, i1=i1, i2=i2, c_chunk=c_chunk,
                t_chunk=t_chunk, label=label, protected=bool(protected),
                feats=atom_feats(it, source, c_chunk, t_chunk, i1, i2,
                                 margin, c_agg, t_agg, atom_count, atom_idx,
                                 path_rank, path_score_diff, boundary_change,
                                 alt_edges_n, cls_edges_n, span_len))


def path_entry(name, i, it, source, path_id, surf, atoms, margin, path_rank,
               path_score_diff):
    base = it['base']
    screen = it['row'].get('screen') or ''
    has_ctx = bool(screen or it['row'].get('ctx'))
    base_ok = is_lenient(base, it['row']['exp'])
    ok = is_lenient(surf, it['row']['exp'])
    label = 1 if (ok and not base_ok) else 0 if (base_ok and not ok) else -1
    hit = it['poolmap'].get(nfkc(surf))
    base_hit = it['poolmap'].get(nfkc(base))
    margin_c = min(max(margin, 0.0), 1e6)
    # 原子素性のうち score差(5)・alt rank(6)・support差・pool hit等を集約
    def col(j, fn):
        return fn([a['feats'][j] for a in atoms]) if atoms else 0.0
    feats = [
        math.log1p(margin_c),
        1.0 if margin_c >= 500 else 0.0,
        1.0 if margin_c >= 2000 else 0.0,
        1.0 if source == 's9' else 0.0,
        1.0 if source == 'pool' else 0.0,
        1.0 if source == 'learned' else 0.0,
        min(path_rank, 20) / 5.0,
        path_score_diff if path_score_diff is not None else 0.0,
        1.0 if path_score_diff is not None else 0.0,
        len(atoms), len(surf) - len(base), it['n'] / 32.0,
        1.0 if has_ctx else 0.0,
        1.0 if surf and not KANJI.search(surf) else 0.0,
        1.0 if base and not KANJI.search(base) else 0.0,
        1.0 if surf and surf in screen else 0.0,
        1.0 if base and base in screen else 0.0,
        col(5, min), col(5, lambda v: sum(v) / len(v)),
        col(6, min), col(6, lambda v: sum(v) / len(v)),
        col(45, lambda v: sum(v) / len(v)),   # support_log差
        col(43, lambda v: sum(v) / len(v)),   # alt known率
        1.0 if any(a['protected'] for a in atoms) else 0.0,
        1.0 if hit else 0.0,
        math.log1p(hit[0]) if hit else math.log1p(200),
        (hit[1] - base_hit[1]) if hit and base_hit else 0.0,
        1.0 if nfkc(surf) == nfkc(it['s9']['out']) else 0.0,
        sum(1 for a in atoms
            if nfkc(a['t_chunk']) in it['s9_span_surfs'])
        / max(len(atoms), 1),
    ] + surface_kind(surf) + surface_kind(base) \
        + screen_quality_feats(screen, base, surf, base)
    return dict(dataset=name, id=i, group=it['group'], source=source,
                path_id=path_id, surf=surf, label=label, feats=feats,
                atoms=atoms)


# ---------- 候補生成: S9 ----------
def build_s9(data, margin_mode='sentence'):
    """margin_mode: sentence（既存E1 device条件）/ span（区間margin）。"""
    paths, atoms = [], []
    for name, items in data.items():
        rows = {i: it['row'] for i, it in items.items()}
        pool = {i: it['pool'] for i, it in items.items()}
        segrec = load_segment_records(SETS[name]['segments'])
        s9 = {i: it['s9'] for i, it in items.items()}
        raw = extract(rows, pool, segrec, s9, name == 'mp', name)
        by_item = collections.defaultdict(list)
        for a in raw:
            by_item[a['id']].append(a)
        for i, it in items.items():
            lst = sorted(by_item.get(i, []), key=lambda a: a['i1'])
            if not lst or nfkc(it['s9']['out']) == nfkc(it['base']):
                continue
            path_id = f'{name}:{i}:s9'
            patoms = []
            for idx, a in enumerate(lst):
                def rec_agg(chunk):
                    rec = segrec.get(i, {}).get(nfkc(chunk)) if chunk else None
                    if rec is None:
                        return agg_records([])
                    full = it['seg_by_key'].get(
                        (rec['start'], rec['end'], rec['surface']))
                    return agg_records([full] if full else [])
                if margin_mode == 'span':
                    # extract の素性[0] は log1p(区間margin)
                    margin = math.expm1(a['feats'][0])
                else:
                    margin = it['s9']['margin']
                patoms.append(make_atom(
                    name, i, it, 's9', path_id, a['i1'], a['i2'],
                    a['c_chunk'], a['s_chunk'], margin,
                    rec_agg(a['c_chunk']), rec_agg(a['s_chunk']),
                    len(lst), idx, 0, None, False, 0, 0, None,
                    a['protected']))
            atoms.extend(patoms)
            paths.append(path_entry(name, i, it, 's9', path_id,
                                    it['s9']['out'], patoms,
                                    it['s9']['margin'], 0, None))
    return paths, atoms


# ---------- 候補生成: pool再結合（代理点） ----------
def proxy_weight(rec, scorer, it):
    if scorer == 'rank':
        return -math.log1p(rec['rank'])
    if scorer == 'margin_rank':
        return max(-4.0, min(4.0, rec['margin'] or 0.0)) \
            - math.log1p(rec['rank'])
    if scorer == 'combo_s9':
        return (math.log1p(rec['support'])
                + 0.5 * max(-4.0, min(4.0, rec['margin'] or 0.0))
                - 0.5 * math.log1p(rec['rank'])
                + (2.0 if nfkc(rec['surf']) in it['s9_span_surfs'] else 0.0))
    raise ValueError(scorer)


def kbest_tilings(it, a, b, weight_of, k):
    """区間[a,b) のタイリング上位k件 [(score, surf, edges)] 表記重複除去。"""
    by_start = {pos: [r for r in recs if r['e'] <= b]
                for pos, recs in it['seg_by_start'].items()
                if a <= pos < b}
    best = {b: [(0.0, '', ())]}
    for pos in range(b - 1, a - 1, -1):
        cand = []
        for rec in by_start.get(pos, []):
            for sc, surf, edges in best.get(rec['e'], []):
                cand.append((weight_of(rec) + sc, rec['surf'] + surf,
                             ((rec['s'], rec['e'], rec['surf']),) + edges))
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
        best[pos] = kept
    return best.get(a, [])


def tiling_atoms(name, i, it, source, path_id, alt_edges, margin,
                 path_rank, path_score_diff):
    """古典タイリングと alt タイリングの共通境界diff原子。"""
    classical = it['classical']
    if not classical or not alt_edges:
        return []
    c_bounds = {0, it['n']}
    for s, e, _ in classical:
        c_bounds.add(s)
        c_bounds.add(e)
    a_bounds = {0, it['n']}
    for s, e, _ in alt_edges:
        a_bounds.add(s)
        a_bounds.add(e)
    common = sorted(c_bounds & a_bounds)
    # 古典表面の接頭辞（読み位置 -> 表面位置）
    surf_pos = {0: 0}
    pos = 0
    for s, e, surf in classical:
        pos += len(surf)
        surf_pos[e] = pos
    chunks = []
    for a, b in zip(common, common[1:]):
        c_edges = [x for x in classical if a <= x[0] and x[1] <= b]
        t_edges = [x for x in alt_edges if a <= x[0] and x[1] <= b]
        c_surf = ''.join(x[2] for x in c_edges)
        t_surf = ''.join(x[2] for x in t_edges)
        if nfkc(c_surf) == nfkc(t_surf):
            continue
        if c_surf and t_surf and lenient_eq(t_surf, c_surf):
            continue
        chunks.append((a, b, c_edges, t_edges, c_surf, t_surf))
    atoms = []
    for idx, (a, b, c_edges, t_edges, c_surf, t_surf) in enumerate(chunks):
        c_agg = agg_records(records_for_edges(it, c_edges))
        t_agg = agg_records(records_for_edges(it, t_edges))
        atoms.append(make_atom(
            name, i, it, source, path_id,
            surf_pos[a], surf_pos[a] + len(c_surf), c_surf, t_surf,
            margin, c_agg, t_agg, len(chunks), idx, path_rank,
            path_score_diff,
            [x[1] for x in t_edges] != [x[1] for x in c_edges],
            len(t_edges), len(c_edges), b - a,
            c_agg['protected'] > 0))
    return atoms


def build_pool_paths(data, scorer='margin_rank', kmax=5):
    """再結合k-best（古典同表記を除く上位kmax本）の経路+原子。"""
    paths, atoms, raw_top1 = [], [], {}
    for name, items in data.items():
        raw_top1[name] = {}
        for i, it in items.items():
            kb = kbest_tilings(it, 0, it['n'],
                               lambda rec, it=it: proxy_weight(rec, scorer, it),
                               kmax + 3)
            raw_top1[name][i] = kb[0][1] if kb else it['base']
            cls_score = sum(proxy_weight(it['seg_by_key'][e], scorer, it)
                            for e in it['classical']
                            if e in it['seg_by_key'])
            rank = 0
            for sc, surf, edges in kb:
                if nfkc(surf) == nfkc(it['base']):
                    continue
                if rank >= kmax:
                    break
                path_id = f'{name}:{i}:pool{rank}'
                patoms = tiling_atoms(name, i, it, 'pool', path_id,
                                      list(edges), 0.0, rank, sc - cls_score)
                if patoms:
                    atoms.extend(patoms)
                    paths.append(path_entry(name, i, it, 'pool', path_id,
                                            surf, patoms, 0.0, rank,
                                            sc - cls_score))
                rank += 1
    return paths, atoms, raw_top1


# ---------- 候補生成: 区間原子（seg） ----------
def build_seg_atoms(data, max_edges=3, topk=3, max_span=12):
    atoms = []
    for name, items in data.items():
        for i, it in items.items():
            classical = it['classical']
            if not classical:
                continue
            prefix = ['']
            for e in classical:
                prefix.append(prefix[-1] + e[2])
            weight_of = lambda rec, it=it: proxy_weight(rec, 'margin_rank', it)
            cand = []
            for ci in range(len(classical)):
                for cj in range(ci + 1,
                                min(len(classical), ci + max_edges) + 1):
                    a, b = classical[ci][0], classical[cj - 1][1]
                    if b - a > max_span:
                        continue
                    c_edges = classical[ci:cj]
                    c_surf = ''.join(x[2] for x in c_edges)
                    cls_score = sum(
                        weight_of(it['seg_by_key'][e]) for e in c_edges
                        if e in it['seg_by_key'])
                    alts = []
                    for sc, surf, edges in kbest_tilings(it, a, b, weight_of,
                                                         topk + 5):
                        if nfkc(surf) == nfkc(c_surf):
                            continue
                        if surf and c_surf and lenient_eq(surf, c_surf):
                            continue
                        alts.append((sc, surf, edges))
                        if len(alts) >= topk:
                            break
                    for alt_rank, (sc, surf, edges) in enumerate(alts):
                        cand.append((ci, cj, a, b, c_edges, c_surf,
                                     sc - cls_score, surf, list(edges),
                                     alt_rank))
            for idx, (ci, cj, a, b, c_edges, c_surf, score_diff, surf,
                      edges, alt_rank) in enumerate(cand):
                c_agg = agg_records(records_for_edges(it, c_edges))
                t_agg = agg_records(records_for_edges(it, edges))
                atoms.append(make_atom(
                    name, i, it, 'seg', f'{name}:{i}:seg',
                    len(prefix[ci]), len(prefix[ci]) + len(c_surf),
                    c_surf, surf, 0.0, c_agg, t_agg,
                    topk, alt_rank, alt_rank, score_diff,
                    [x[1] for x in edges] != [x[1] for x in c_edges],
                    len(edges), len(c_edges), b - a,
                    c_agg['protected'] > 0))
    return atoms


# ---------- 候補生成: 学習辺スコア再結合（入れ子OOF） ----------
def edge_feats(it, rec, center):
    surf = rec['surf']
    rd = it['row']['reading'][rec['s']:rec['e']]
    screen = it['row'].get('screen') or ''
    mb, mc, mm = center
    return np.array([
        1.0, -math.log1p(rec['rank']),
        1.0 if rec['rank'] <= 4 else 0.0,
        1.0 if rec['rank'] <= 19 else 0.0,
        max(-4.0, min(4.0, rec['margin'] or 0.0)),
        1.0 if rec['margin'] is not None else 0.0,
        rec['score'] - mb, -(rec['cost'] / 1000.0 - mc), rec['expr'],
        math.log1p(rec['support']), rec['mean_h57'] - mm,
        1.0 if 'expression_bank' in rec['sources'] else 0.0,
        1.0 if rec['sources'] & {'user_dictionary',
                                 'learned_dictionary'} else 0.0,
        1.0 if surf == rd else 0.0,
        1.0 if len(surf) == 1 and KANJI.search(surf) else 0.0,
        (rec['e'] - rec['s']) / 8.0, len(surf) / 8.0,
        (len(surf) - (rec['e'] - rec['s'])) / 4.0,
        1.0 if nfkc(surf) in it['s9_span_surfs'] else 0.0,
        1.0 if surf and surf in screen else 0.0,
        1.0 if (rec['s'], rec['e'], surf) in it['classical_set'] else 0.0,
    ] + surface_kind(surf))


def prepare_learned(data):
    """辺素性行列・goldタイリング（区間グラフで作れる正解のうち
    sum log1p(rank) 最小）を前計算する。"""
    for name, items in data.items():
        for i, it in items.items():
            recs = it['segs']
            if recs:
                center = (float(np.mean([r['score'] for r in recs])),
                          float(np.mean([r['cost'] / 1000.0 for r in recs])),
                          float(np.mean([r['mean_h57'] for r in recs])))
            else:
                center = (0.0, 0.0, 0.0)
            it['_edge_X'] = np.array([edge_feats(it, r, center)
                                      for r in recs]) if recs \
                else np.zeros((0, 25))
            by_start = collections.defaultdict(list)
            for idx, r in enumerate(recs):
                by_start[r['s']].append(idx)
            it['_edge_by_start'] = by_start
            n = it['n']
            gold = None
            for exp in it['row']['exp']:
                g = nfkc(exp)
                dist = {(0, 0): 0.0}
                back = {}
                for pos in range(n + 1):
                    for (p, gi), d in list(dist.items()):
                        if p != pos:
                            continue
                        for idx in by_start.get(p, []):
                            r = recs[idx]
                            ns = nfkc(r['surf'])
                            if g.startswith(ns, gi):
                                st = (r['e'], gi + len(ns))
                                nd = d + math.log1p(r['rank'])
                                if st not in dist or nd < dist[st]:
                                    dist[st] = nd
                                    back[st] = ((p, gi), idx)
                end = (n, len(g))
                if end in dist and (gold is None or dist[end] < gold[0]):
                    path, st = [], end
                    while st != (0, 0):
                        prev, idx = back[st]
                        path.append(idx)
                        st = prev
                    gold = (dist[end], path[::-1])
            it['_gold_edges'] = gold[1] if gold else None


def viterbi_edges(it, scores):
    n = it['n']
    best = [-1e18] * (n + 1)
    best[0] = 0.0
    back = [None] * (n + 1)
    for pos in range(n):
        if best[pos] <= -1e17:
            continue
        for idx in it['_edge_by_start'].get(pos, []):
            r = it['segs'][idx]
            v = best[pos] + scores[idx]
            if v > best[r['e']]:
                best[r['e']] = v
                back[r['e']] = (pos, idx)
    if back[n] is None:
        return []
    path, j = [], n
    while j > 0:
        pos, idx = back[j]
        path.append(idx)
        j = pos
    return path[::-1]


def train_edge_model(train_items, epochs=2, lr=0.05, margin_c=0.2,
                     shrink=0.999):
    """構造化パーセプトロン（margin損失・平均重み）。既存offset学習と同条件。"""
    dim = 25
    w = np.zeros(dim)
    wsum = np.zeros(dim)
    steps = 0
    for _ in range(epochs):
        for it in train_items:
            if it['_gold_edges'] is None or len(it['segs']) == 0:
                continue
            scores = it['_edge_X'] @ w
            if margin_c:
                scores = scores.copy()
                mask = np.ones(len(scores), dtype=bool)
                mask[it['_gold_edges']] = False
                scores[mask] += margin_c
            pred = viterbi_edges(it, scores)
            gold_surf = ''.join(it['segs'][j]['surf']
                                for j in it['_gold_edges'])
            pred_surf = ''.join(it['segs'][j]['surf'] for j in pred)
            if nfkc(pred_surf) != nfkc(gold_surf):
                for j in it['_gold_edges']:
                    w += lr * it['_edge_X'][j]
                for j in pred:
                    w -= lr * it['_edge_X'][j]
                w = np.clip(w * shrink, -3.0, 3.0)
            steps += 1
            wsum += w
    return wsum / max(steps, 1)


def learned_path_for(name, i, it, w):
    """学習辺スコアのViterbi経路 -> (surf, atoms, path) or None。"""
    if len(it['segs']) == 0:
        return None
    scores = it['_edge_X'] @ w
    pred = viterbi_edges(it, scores)
    if not pred:
        return None
    edges = [(it['segs'][j]['s'], it['segs'][j]['e'], it['segs'][j]['surf'])
             for j in pred]
    surf = ''.join(e[2] for e in edges)
    if nfkc(surf) == nfkc(it['base']):
        return surf, [], None
    cls_idx = [j for j, r in enumerate(it['segs'])
               if (r['s'], r['e'], r['surf']) in it['classical_set']]
    score_diff = float(sum(scores[j] for j in pred)
                       - sum(scores[j] for j in cls_idx))
    path_id = f'{name}:{i}:learned'
    atoms = tiling_atoms(name, i, it, 'learned', path_id, edges, 0.0, 0,
                         score_diff)
    if not atoms:
        return surf, [], None
    return surf, atoms, path_entry(name, i, it, 'learned', path_id, surf,
                                   atoms, 0.0, 0, score_diff)


EDGE_MODEL_CACHE = {}


# ---------- 判別器CV ----------
def train_weighted_logreg(X, y, extra_w, l2=1.0, iters=300, lr=0.5):
    """constrained_viterbi_shadow と同一（壊し2倍+extra_w）。"""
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
    """同一文で重なる同ラベル候補数から学習重みを落とす（学習行のみで計算）。"""
    import bisect
    by_item = collections.defaultdict(list)
    for idx, e in enumerate(entries):
        by_item[(e['dataset'], e['id'])].append(idx)
    w = np.ones(len(entries))
    for idxs in by_item.values():
        # ラベル別の開始/終了位置（原子）と比較対象数（経路）
        starts = collections.defaultdict(list)
        ends = collections.defaultdict(list)
        counts = collections.Counter()
        for b in idxs:
            eb = entries[b]
            if eb['label'] < 0:
                continue
            counts[eb['label']] += 1
            if 'i1' in eb:
                starts[eb['label']].append(eb['i1'])
                ends[eb['label']].append(eb['i2'])
        for lab in starts:
            starts[lab].sort()
            ends[lab].sort()
        for a in idxs:
            ea = entries[a]
            if ea['label'] < 0:
                continue
            if 'i1' in ea:
                lab = ea['label']
                overlap = (bisect.bisect_left(starts[lab], ea['i2'])
                           - bisect.bisect_right(ends[lab], ea['i1']))
            else:
                overlap = counts[ea['label']]
            w[a] = 1.0 / math.sqrt(max(overlap, 1))
    return w


def cv_probs(entries, seed):
    """5-fold CV。戻り値 id(entry)->p（全entryに付く）。"""
    probs = {}
    for fold in range(5):
        train = [e for e in entries
                 if fold_of(e['dataset'], e['group'], seed) != fold
                 and e['label'] >= 0 and not e.get('protected')]
        test = [e for e in entries
                if fold_of(e['dataset'], e['group'], seed) == fold]
        if not train or not test:
            continue
        X = np.array([e['feats'] for e in train], dtype=float)
        y = np.array([e['label'] for e in train], dtype=float)
        model = train_weighted_logreg(X, y, overlap_weights(train))
        Xt = np.array([e['feats'] for e in test], dtype=float)
        for e, p in zip(test, predict(model, Xt)):
            probs[id(e)] = float(p)
    return probs


# ---------- 採用 ----------
def apply_atoms(base, taken):
    parts, pos = [], 0
    for a in sorted(taken, key=lambda x: x['i1']):
        parts.append(base[pos:a['i1']])
        parts.append(a['t_chunk'])
        pos = a['i2']
    parts.append(base[pos:])
    return ''.join(parts)


def is_allkana(base, surf):
    return bool(KANJI.search(base) and surf and not KANJI.search(surf))


def chunk_out_item(it, atoms, atom_probs, th):
    """原子 p>th を確率降順の貪欲非重複で採用（重複原子は最高pを残す）。"""
    best = {}
    for a in atoms:
        if a['protected']:
            continue
        p = atom_probs.get(id(a), 0.0)
        if p <= th:
            continue
        key = (a['i1'], a['i2'], nfkc(a['t_chunk']))
        if key not in best or p > best[key][0]:
            best[key] = (p, a)
    ranked = sorted(best.values(), key=lambda x: -x[0])
    taken, used = [], []
    for p, a in ranked:
        if any(a['i1'] < u2 and u1 < a['i2'] for u1, u2 in used):
            continue
        used.append((a['i1'], a['i2']))
        taken.append(a)
    while taken and is_allkana(it['base'], apply_atoms(it['base'], taken)):
        taken.remove(min(taken, key=lambda a: atom_probs.get(id(a), 0.0)))
    return (apply_atoms(it['base'], taken) if taken else it['base']), taken


def logit(p):
    p = min(max(p, 1e-6), 1 - 1e-6)
    return math.log(p / (1 - p))


def dp_out_item(it, paths, atom_probs, path_probs, th):
    """経路ゲート→最高確率経路の原子DP。戻り値 (out, taken, chosen_source)。"""
    all_atoms = [a for p in paths for a in p['atoms']]
    gated = [p for p in paths if path_probs.get(id(p), 0.0) > th]
    if not gated:
        out, taken = chunk_out_item(it, all_atoms, atom_probs, th)
        return out, taken, 'fallback_gate'
    chosen = max(gated, key=lambda p: path_probs.get(id(p), 0.0))
    lst = [a for a in chosen['atoms'] if not a['protected']]
    if not lst:
        out, taken = chunk_out_item(it, all_atoms, atom_probs, th)
        return out, taken, 'fallback_empty'
    states = {False: (0.0, ())}
    for idx, a in enumerate(lst):
        p = atom_probs.get(id(a), 0.5)
        new = {}
        for prev, (val, taken_idx) in states.items():
            if False not in new or val > new[False][0]:
                new[False] = (val, taken_idx)
            v = val + logit(p) + (DP_BONUS if prev else 0.0)
            if True not in new or v > new[True][0]:
                new[True] = (v, taken_idx + (idx,))
        states = new
    _, taken_idx = max(states.values(), key=lambda x: x[0])
    if not taken_idx:
        out, taken = chunk_out_item(it, all_atoms, atom_probs, th)
        return out, taken, 'fallback_empty'
    taken = [lst[k] for k in taken_idx]
    while taken and is_allkana(it['base'], apply_atoms(it['base'], taken)):
        taken.remove(min(taken, key=lambda a: atom_probs.get(id(a), 0.0)))
    if not taken:
        out, taken = chunk_out_item(it, all_atoms, atom_probs, th)
        return out, taken, 'fallback_guard'
    return apply_atoms(it['base'], taken), taken, chosen['source']


def gated_whole_out_item(it, paths, atom_probs, path_probs, th):
    gated = [p for p in paths if path_probs.get(id(p), 0.0) > th]
    if gated:
        chosen = max(gated, key=lambda p: path_probs.get(id(p), 0.0))
        if not is_allkana(it['base'], chosen['surf']):
            return chosen['surf'], chosen['atoms'], chosen['source']
    all_atoms = [a for p in paths for a in p['atoms']]
    out, taken = chunk_out_item(it, all_atoms, atom_probs, th)
    return out, taken, 'fallback'


# ---------- 到達性 ----------
def atom_reachability(data, name, atoms_by_item):
    exact = high_exact = high_n = 0
    for i, it in data[name].items():
        base = it['base']
        atoms = atoms_by_item.get(i, [])
        by_start = collections.defaultdict(list)
        for a in atoms:
            if not a['protected']:
                by_start[a['i1']].append(a)
        ok = False
        for gold in it['row']['exp']:
            g = nfkc(gold)
            seen, stack = {(0, 0)}, [(0, 0)]
            while stack and not ok:
                pos, gi = stack.pop()
                if pos == len(base) and gi == len(g):
                    ok = True
                    break
                if pos >= len(base):
                    continue
                # 古典側を1文字進める
                if gi < len(g) and nfkc(base[pos]) == g[gi]:
                    st = (pos + 1, gi + 1)
                    if st not in seen:
                        seen.add(st)
                        stack.append(st)
                for a in by_start.get(pos, []):
                    t = nfkc(a['t_chunk'])
                    if g.startswith(t, gi):
                        st = (a['i2'], gi + len(t))
                        if st not in seen:
                            seen.add(st)
                            stack.append(st)
            if ok:
                break
        exact += ok
        if is_high(base, it['row']['exp'], it['pool']['rank']):
            high_n += 1
            high_exact += ok
    return exact, high_exact, high_n


# ---------- 評価ドライバ ----------
class Evaluator:
    def __init__(self, data, metrics, seeds):
        self.data = data
        self.metrics = metrics
        self.seeds = seeds
        self.results = {}   # label -> {(seed, th, name): outs}

    def evaluate(self, label, outs_fn, ths=(0.75, 0.5)):
        """outs_fn(seed, th, name) -> (outs, taken_by_item, chosen_counter)"""
        self.results[label] = {}
        for th in ths:
            for name in ('big', 'mp'):
                ms = []
                for seed in self.seeds:
                    outs, taken, chosen = outs_fn(seed, th, name)
                    self.results[label][(seed, th, name)] = outs
                    ms.append(self.metrics(name, outs))
                    if th == 0.75:
                        self._adoption(label, name, seed, taken, chosen)
                fmt_ms(f'{label} p>{th}', ms, name)
        return self.results[label]

    _adopt = collections.defaultdict(collections.Counter)

    def _adoption(self, label, name, seed, taken, chosen):
        agg = self._adopt[(label, name)]
        for lst in taken.values():
            for a in lst:
                agg[(a['source'], a['label'])] += 1 / len(self.seeds)
        for k, v in chosen.items():
            agg[('chosen', k)] += v / len(self.seeds)

    def print_adoption(self, label):
        for name in ('big', 'mp'):
            agg = self._adopt.get((label, name))
            if not agg:
                continue
            parts = []
            for src in SOURCES:
                if any((src, lab) in agg for lab in (1, 0, -1)):
                    parts.append(
                        f'{src}原子 直{agg[(src, 1)]:.1f}/壊{agg[(src, 0)]:.1f}'
                        f'/中{agg[(src, -1)]:.1f}')
            chosen = {k: round(v, 1) for (kind, k), v in sorted(agg.items())
                      if kind == 'chosen'}
            print(f'  採用内訳 p>0.75 [{label}] {name}（seed平均）: '
                  + ' '.join(parts) + f' 経路選択{chosen}')

    def paired_diff(self, label, base_label, th=0.75):
        for name in ('big', 'mp'):
            diffs = []
            for seed in self.seeds:
                m = self.metrics(name, self.results[label][(seed, th, name)])
                b = self.metrics(
                    name, self.results[base_label][(seed, th, name)])
                diffs.append('/'.join(f'{m[k] - b[k]:+d}' for k in
                                      ('exact', 'high', 'allkana',
                                       'weighted')))
            print(f'  {label} - {base_label} {name} p>{th} '
                  f'(exact/高い/全部かな/重み付き): ' + '  '.join(diffs))

    def context_switch(self, label, th=0.75):
        """big=DP / mp=S9文全体（無条件）との合算。"""
        agg, boths = [], []
        for seed in self.seeds:
            tot = collections.Counter()
            for name, outs in (
                    ('big', self.results[label][(seed, th, 'big')]),
                    ('mp', {i: it['s9']['out']
                            for i, it in self.data['mp'].items()})):
                m = self.metrics(name, outs)
                for k in ('exact', 'err', 'high', 'allkana', 'fix', 'brk',
                          'weighted', 'rescued', 'newhigh'):
                    tot[k] += m[k]
                if name == 'mp':
                    boths.append(m['both'])
            agg.append(tot)
        print(f'  文脈切替 big=[{label}] / mp=S9文全体 p>{th}: '
              f'合算exact {rng([a["exact"] for a in agg])} '
              f'誤{rng([a["err"] for a in agg])} '
              f'高い{rng([a["high"] for a in agg])} '
              f'全部かな{rng([a["allkana"] for a in agg])} '
              f'直し{rng([a["fix"] for a in agg])}/'
              f'壊し{rng([a["brk"] for a in agg])} '
              f'重み付き{rng([a["weighted"] for a in agg])} '
              f'対両側{rng(boths)}/126')


def paths_by_item(paths):
    d = collections.defaultdict(list)
    for p in paths:
        d[(p['dataset'], p['id'])].append(p)
    return d


def atoms_by_item(atoms):
    d = collections.defaultdict(list)
    for a in atoms:
        d[(a['dataset'], a['id'])].append(a)
    return d


def label_counts(entries, kind):
    for name in ('big', 'mp'):
        sub = [e for e in entries if e['dataset'] == name]
        lab = collections.Counter(e['label'] for e in sub)
        src = collections.Counter(e['source'] for e in sub)
        print(f'  {name} {kind}{len(sub)} 直し{lab[1]}/壊し{lab[0]}/'
              f'中立{lab[-1]} 源{dict(sorted(src.items()))} '
              f'保護{sum(1 for e in sub if e.get("protected"))}')


def run_variant(ev, label, paths, atoms, seeds, modes=('dp', 'chunk')):
    """決定論的候補集合の評価。atoms/paths は学習対象そのもの。"""
    atom_probs = {seed: cv_probs(atoms, seed) for seed in seeds}
    path_probs = {seed: cv_probs(paths, seed) for seed in seeds} if paths \
        else {seed: {} for seed in seeds}
    pbi = paths_by_item(paths)
    abi = atoms_by_item(atoms)
    out_labels = {}
    if 'dp' in modes and paths:
        def dp_fn(seed, th, name):
            outs, taken, chosen = {}, {}, collections.Counter()
            for i, it in ev.data[name].items():
                outs[i], taken[i], src = dp_out_item(
                    it, pbi.get((name, i), []), atom_probs[seed],
                    path_probs[seed], th)
                chosen[src] += 1
            return outs, taken, chosen
        ev.evaluate(label + ' DP', dp_fn)
        ev.print_adoption(label + ' DP')
        out_labels['dp'] = label + ' DP'
    if 'chunk' in modes:
        def chunk_fn(seed, th, name):
            outs, taken = {}, {}
            for i, it in ev.data[name].items():
                outs[i], taken[i] = chunk_out_item(
                    it, abi.get((name, i), []), atom_probs[seed], th)
            return outs, taken, collections.Counter()
        ev.evaluate(label + ' チャンク', chunk_fn)
        ev.print_adoption(label + ' チャンク')
        out_labels['chunk'] = label + ' チャンク'
    if 'whole' in modes and paths:
        def whole_fn(seed, th, name):
            outs, taken, chosen = {}, {}, collections.Counter()
            for i, it in ev.data[name].items():
                outs[i], taken[i], src = gated_whole_out_item(
                    it, pbi.get((name, i), []), atom_probs[seed],
                    path_probs[seed], th)
                chosen[src] += 1
            return outs, taken, chosen
        ev.evaluate(label + ' ゲート文全体', whole_fn)
        out_labels['whole'] = label + ' ゲート文全体'
    log(f'{label} 完了')
    return out_labels


def run_learned_variant(ev, label, s9_paths, s9_atoms, seeds,
                        include_s9=True):
    """学習辺スコア経路（入れ子OOF）の評価。

    seed×外側foldごとに、学習行・テスト行それぞれリーク無しの経路で
    原子/経路を作り直して判別器を学習する。
    """
    data = ev.data
    # 辺モデル: (seed, 除外fold集合) -> w（変種間で共有）
    edge_models = EDGE_MODEL_CACHE

    def edge_model(seed, excluded):
        key = (seed, excluded)
        if key not in edge_models:
            train = [it for name, items in data.items()
                     for i, it in items.items()
                     if fold_of(name, it['group'], seed) not in excluded]
            edge_models[key] = train_edge_model(train)
        return edge_models[key]

    # seed -> {name: {i: outs}} を th ごとに作るため、確率を先に全て出す
    # probs[(seed, th)] は不要: 原子/経路オブジェクトと確率を seed ごとに保持
    per_seed = {}
    raw_outs = {name: {} for name in data}
    for seed in seeds:
        atom_probs, path_probs = {}, {}
        paths_all, atoms_all = [], []
        for fold in range(5):
            # この外側fold用の候補集合（学習行は f,g 除外、テスト行は f 除外）
            fold_paths, fold_atoms = [], []
            for name, items in data.items():
                for i, it in items.items():
                    g = fold_of(name, it['group'], seed)
                    excluded = frozenset({fold}) if g == fold \
                        else frozenset({fold, g})
                    w = edge_model(seed, excluded)
                    res = learned_path_for(name, i, it, w)
                    if res is None:
                        continue
                    surf, patoms, path = res
                    if g == fold and seed == seeds[0]:
                        raw_outs[name][i] = surf
                    if path is not None:
                        fold_paths.append(path)
                        fold_atoms.extend(patoms)
            if include_s9:
                fold_paths = fold_paths + s9_paths
                fold_atoms = fold_atoms + s9_atoms
            # 判別器: 学習行 fold≠f、テスト行 fold=f（cv_probs の1fold分）
            for entries, probs in ((fold_atoms, atom_probs),
                                   (fold_paths, path_probs)):
                train = [e for e in entries
                         if fold_of(e['dataset'], e['group'], seed) != fold
                         and e['label'] >= 0 and not e.get('protected')]
                test = [e for e in entries
                        if fold_of(e['dataset'], e['group'], seed) == fold]
                if not train or not test:
                    continue
                X = np.array([e['feats'] for e in train], dtype=float)
                y = np.array([e['label'] for e in train], dtype=float)
                model = train_weighted_logreg(X, y, overlap_weights(train))
                Xt = np.array([e['feats'] for e in test], dtype=float)
                for e, p in zip(test, predict(model, Xt)):
                    probs[id(e)] = float(p)
            # テスト行の候補だけ残す（採用時に使う）
            paths_all.extend(p for p in fold_paths
                             if fold_of(p['dataset'], p['group'], seed)
                             == fold)
            atoms_all.extend(a for a in fold_atoms
                             if fold_of(a['dataset'], a['group'], seed)
                             == fold)
        per_seed[seed] = (paths_all, atoms_all, atom_probs, path_probs)
        log(f'{label} seed{seed} 入れ子OOF候補+判別器 完了')
    # 原子/経路ラベル内訳（seed0のテスト候補）
    label_counts(per_seed[seeds[0]][1], '原子(seed0)')
    label_counts(per_seed[seeds[0]][0], '経路(seed0)')

    def make_fn(mode):
        def fn(seed, th, name):
            paths_all, atoms_all, atom_probs, path_probs = per_seed[seed]
            pbi = paths_by_item(paths_all)
            abi = atoms_by_item(atoms_all)
            outs, taken, chosen = {}, {}, collections.Counter()
            for i, it in data[name].items():
                if mode == 'dp':
                    outs[i], taken[i], src = dp_out_item(
                        it, pbi.get((name, i), []), atom_probs, path_probs, th)
                    chosen[src] += 1
                else:
                    outs[i], taken[i] = chunk_out_item(
                        it, abi.get((name, i), []), atom_probs, th)
            return outs, taken, chosen
        return fn
    ev.evaluate(label + ' DP', make_fn('dp'))
    ev.print_adoption(label + ' DP')
    ev.evaluate(label + ' チャンク', make_fn('chunk'))
    ev.print_adoption(label + ' チャンク')
    return raw_outs


def main():
    seeds = [0, 1, 2]
    args = sys.argv[1:]
    if '--seeds' in args:
        seeds = [int(x) for x in args[args.index('--seeds') + 1].split(',')]
    skip_seg = '--skip-seg' in args
    skip_learned = '--skip-learned' in args
    print(f'E1拡張 実機候補のみ seeds={seeds} 5-fold CV p>0.75主/0.5併記 '
          f'報告用80対不使用 Exner候補・素性なし')
    data = {name: load_dataset(name) for name in ('big', 'mp')}
    metrics = Metrics(data)
    ev = Evaluator(data, metrics, seeds)
    for name, items in data.items():
        fmt_ms('古典', [metrics(name, {i: it['base']
                                      for i, it in items.items()})], name)
        fmt_ms('S9文全体（無条件）',
               [metrics(name, {i: it['s9']['out']
                               for i, it in items.items()})], name)
    log('データ読み込み完了')

    # --- S9のみ（厳密E1再現、offset素性なし） ---
    s9_paths, s9_atoms = build_s9(data, 'sentence')
    label_counts(s9_atoms, 'S9原子')
    label_counts(s9_paths, 'S9経路')
    run_variant(ev, 'E1 s9のみ', s9_paths, s9_atoms, seeds,
                modes=('dp', 'chunk', 'whole'))
    # 区間margin感度
    s9s_paths, s9s_atoms = build_s9(data, 'span')
    run_variant(ev, 'E1 s9のみ spanmargin', s9s_paths, s9s_atoms, seeds,
                modes=('dp',))

    # --- pool再結合経路（margin_rank） ---
    pool_paths, pool_atoms, raw_top1 = build_pool_paths(data, 'margin_rank', 5)
    for name, items in data.items():
        fmt_ms('pool再結合top1（古典同表記含む・無条件）',
               [metrics(name, raw_top1[name])], name)
    pool1_paths = [p for p in pool_paths if p['path_id'].endswith('pool0')]
    pool1_atoms = [a for a in pool_atoms if a['path_id'].endswith('pool0')]
    label_counts(pool1_atoms, 'pool1原子')
    label_counts(pool1_paths, 'pool1経路')
    label_counts(pool_atoms, 'pool5原子')
    run_variant(ev, 'pool1のみ', pool1_paths, pool1_atoms, seeds,
                modes=('dp', 'chunk'))
    run_variant(ev, 's9+pool1', s9_paths + pool1_paths,
                s9_atoms + pool1_atoms, seeds, modes=('dp', 'chunk', 'whole'))
    run_variant(ev, 's9+pool5', s9_paths + pool_paths,
                s9_atoms + pool_atoms, seeds, modes=('dp', 'chunk'))
    # 代理点感度
    for scorer in ('rank', 'combo_s9'):
        sp, sa, sraw = build_pool_paths(data, scorer, 1)
        for name in data:
            fmt_ms(f'pool再結合top1[{scorer}]（無条件）',
                   [metrics(name, sraw[name])], name)
        run_variant(ev, f's9+pool1[{scorer}]', s9_paths + sp,
                    s9_atoms + sa, seeds, modes=('dp',))

    # --- 区間原子 ---
    seg_atoms = []
    if not skip_seg:
        seg_atoms = build_seg_atoms(data)
        label_counts(seg_atoms, 'seg原子')
        log('seg原子構築完了')
        run_variant(ev, 'segのみ', [], seg_atoms, seeds, modes=('chunk',))
        run_variant(ev, 's9+seg', [], s9_atoms + seg_atoms, seeds,
                    modes=('chunk',))
        run_variant(ev, 's9+pool5+seg', [],
                    s9_atoms + pool_atoms + seg_atoms, seeds,
                    modes=('chunk',))

    # --- 学習辺スコア再結合（入れ子OOF） ---
    learned_raw = None
    if not skip_learned:
        prepare_learned(data)
        for name, items in data.items():
            ng = sum(1 for it in items.values()
                     if it['_gold_edges'] is not None)
            print(f'  {name} 区間グラフでgoldタイリング可能 {ng}/{len(items)}')
        run_learned_variant(ev, 'learnedのみ', [], [], seeds,
                            include_s9=False)
        learned_raw = run_learned_variant(ev, 's9+learned', s9_paths,
                                          s9_atoms, seeds, include_s9=True)
        for name, items in data.items():
            outs = {i: learned_raw[name].get(i, it['base'])
                    for i, it in items.items()}
            fmt_ms('learned再結合top1（seed0 OOF・無条件）',
                   [metrics(name, outs)], name)

    # --- 到達性 ---
    print('== 原子組合せ到達性 exact（古典+原子の非重複組合せ）')
    reach_sets = [('s9原子', s9_atoms), ('pool1原子', pool1_atoms),
                  ('s9+pool1原子', s9_atoms + pool1_atoms),
                  ('s9+pool5原子', s9_atoms + pool_atoms)]
    if seg_atoms:
        reach_sets += [('seg原子', seg_atoms),
                       ('s9+seg原子', s9_atoms + seg_atoms)]
    for label, atoms in reach_sets:
        abi = atoms_by_item(atoms)
        for name in ('big', 'mp'):
            sub = {i: abi.get((name, i), []) for i in data[name]}
            ex, hex_, hn = atom_reachability(data, name, sub)
            print(f'  {label} {name}: exact到達 {ex}/{len(data[name])} '
                  f'高い{hn}中 {hex_}')

    # --- seed対応差分・文脈切替 ---
    print('== seed対応差分（exact/高い/全部かな/重み付き）')
    for label in ('s9+pool1 DP', 's9+pool5 DP', 's9+pool1 チャンク',
                  's9+seg チャンク', 's9+pool5+seg チャンク', 's9+learned DP', 's9+learned チャンク'):
        if label in ev.results:
            ev.paired_diff(label, 'E1 s9のみ DP')
    print('== 文脈切替（big=文脈なし / mp=文脈あり、交絡に注意）')
    for label in ('E1 s9のみ DP', 's9+pool1 DP', 's9+pool5 DP',
                  's9+seg チャンク', 's9+pool5+seg チャンク',
                  's9+learned DP'):
        if label in ev.results:
            ev.context_switch(label)
    print('参考（影最良級・Exner先生経路、docs/TEACHER_DISTILL_DEVICE.md §1.1）: '
          'big p>0.75 exact 2618-2621 高い78-80 重み付き+36〜+45 '
          '（候補・素性に先生を使う条件で、本評価とは条件が違う）')
    log('完了')


if __name__ == '__main__':
    main()
