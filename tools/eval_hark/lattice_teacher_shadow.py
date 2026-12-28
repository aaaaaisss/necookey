#!/usr/bin/env python3
"""Exner/S9区間採点を全ラティス辺・区間再結合へ広げた場合の上限の影測定（2026-12-28）。

既定挙動は変えない（オフラインのみ、ローカル推論のみ、報告用80対は使わない）。

問い: 先生採点の対象をプール由来区間（segments.tsv）から
全ラティス辺（.lattice.tsv）＋かなフォールバック辺の再結合候補へ広げると、
高い誤り（repair_cost='high'）をどれだけ救済でき、直し/壊し（壊し2倍重み）はどうなるか。

測定は3層:
1. oracle到達可能性: 正解表記が区間辺のタイリングで作れるか
   （プール候補内 / プール区間再結合 / 全ラティス再結合 / +かなフォールバック）。
   先生が完璧でも超えられない上限。
2. Exner実採点: 区間集合ごとに辺スコアを付けViterbi。
   seg=プール区間だけ / lat=全ラティス辺 / latfb=lat+かなフォールバック全スパン。
   変換は raw / bias(draft+fallback) / bias+cost(cost_scale*adjustedScore/1000)。
   採用は無条件と、古典draft経路とのスコア差マージンによるゲートを掃引。
   スコアはキャッシュし、掃引は再推論なしで行う。
3. S9緩和: 既存S9出力の検証・修正（s9_verify.correct）で、
   修正chunkの読み対応条件（区間候補集合にあること）を
   全ラティス表記集合へ緩めた場合／外した場合。S9は辺採点器ではないため
   この形がS9側の「候補を広げる」に対応する。

データの出所:
- big4000: sets/big.tsv（左文脈なし）+ eval-out14/pool200_big.{pool,segments}.tsv
  （現行 exact2519）。全ラティスは eval-out7/big_enum256_pool200.lattice.tsv。
  eval-out14/big1000_base.lattice.tsv と先頭1000件の辺集合が完全一致することを
  確認済みのため、現行コードのラティスとして流用できる。
- 最小対調整用252件（notation除く、報告用80対ではない）:
  eval-out6/minimal_pairs_tune.tsv + eval-out14/mp_base.{pool,segments}.tsv
  + eval-out7/mp_enum256_pool200.lattice.tsv。文脈は左+画面。
- S9出力: big=eval-out9/big_s9.out.tsv / mp=eval-out8/s9_ctx.out.tsv（左+画面）。
- Exner: ~/workspace/tools/exner/model.int8.onnx（ローカルONNX推論のみ）。

使い方:
  lattice_teacher_shadow.py oracle
  lattice_teacher_shadow.py score mp|big seg|latfb   # キャッシュ作成（推論）
  lattice_teacher_shadow.py exner mp|big             # キャッシュから掃引
  lattice_teacher_shadow.py s9 mp|big
キャッシュと変更事例は ~/workspace/tools/eval-out16/ へ置く（リポジトリ外）。
"""
import collections
import csv
import os
import pickle
import re
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'eval_border'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from ev2 import lenient_eq, nfkc
from repair_cost import repair_cost
from s9_verify import load_s9, correct as s9_correct

TOOLS = os.path.expanduser('~/workspace/tools')
REPO = os.path.expanduser('~/workspace/projects/necookey-hark')
OUT = os.path.join(TOOLS, 'eval-out16')
KANJI = re.compile(r'[㐀-䶿一-鿿豈-﫿々]')

SETS = {
    'big': dict(
        pool=f'{TOOLS}/eval-out14/pool200_big.pool.tsv',
        segments=f'{TOOLS}/eval-out14/pool200_big.segments.tsv',
        lattice=f'{TOOLS}/eval-out7/big_enum256_pool200.lattice.tsv',
        s9=f'{TOOLS}/eval-out9/big_s9.out.tsv',
    ),
    'mp': dict(
        pool=f'{TOOLS}/eval-out14/mp_base.pool.tsv',
        segments=f'{TOOLS}/eval-out14/mp_base.segments.tsv',
        lattice=f'{TOOLS}/eval-out7/mp_enum256_pool200.lattice.tsv',
        s9=f'{TOOLS}/eval-out8/s9_ctx.out.tsv',
    ),
}


def load_rows(name):
    rows = {}
    if name == 'big':
        for line in open(f'{REPO}/tools/eval_hark/sets/big.tsv', encoding='utf-8'):
            c = line.rstrip('\n').split('\t')
            rows[c[0]] = dict(ctx=c[2], reading=c[3], exp=c[4].split('|'), screen='')
    else:
        for r in csv.DictReader(open(f'{TOOLS}/eval-out6/minimal_pairs_tune.tsv',
                                     encoding='utf-8'), delimiter='\t'):
            if r['subtype'] == 'notation':
                continue
            rows[r['id']] = dict(ctx=r['context'], reading=r['reading'],
                                 exp=r['expected'].split('|'), screen=r['screen'],
                                 pair=r['pair_id'], kind=r['kind'])
    return rows


def load_pool(path):
    d = {}
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 7:
            continue
        d[f[0]] = dict(rank=int(f[3]), final=f[6])
    return d


def load_segments(path):
    """id -> {(start,end,surface): dict(cost, rank)} と draft（bestPoolRank0のタイリング）。"""
    segs = collections.defaultdict(dict)
    draft = collections.defaultdict(list)
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 12:
            continue
        key = (int(f[1]), int(f[2]), f[4])
        rec = dict(cost=int(f[8]), rank=int(f[6]))
        old = segs[f[0]].get(key)
        if old is None or rec['rank'] < old['rank']:
            segs[f[0]][key] = rec
        if f[6] == '0':
            draft[f[0]].append(key)
    for i in draft:
        draft[i] = sorted(set(draft[i]))
    return segs, draft


def load_lattice(path, ids):
    """id -> {(start,end,surface): min adjustedScore}。BOS/EOSは除く。"""
    lat = collections.defaultdict(dict)
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 11 or f[9] in ('BOS', 'EOS') or f[0] not in ids:
            continue
        key = (int(f[1]), int(f[2]), f[4])
        c = int(f[5])
        old = lat[f[0]].get(key)
        if old is None or c < old:
            lat[f[0]][key] = c
    return lat


def fallback_edges(reading):
    n = len(reading)
    return {(s, e, reading[s:e]) for s in range(n) for e in range(s + 1, n + 1)}


def load_all(name):
    rows = load_rows(name)
    pool = load_pool(SETS[name]['pool'])
    segs, draft = load_segments(SETS[name]['segments'])
    lat = load_lattice(SETS[name]['lattice'], set(rows))
    return rows, pool, segs, draft, lat


# ---------- 判定 ----------
def is_exact(s, exp):
    return nfkc(s) in {nfkc(x) for x in exp}


def is_lenient(s, exp):
    return any(lenient_eq(s, x) for x in exp)


def is_high(s, exp, rank):
    return (not is_lenient(s, exp)
            and repair_cost(s, exp, rank) == 'high')


def metrics_dict(rows, pool, outs, base=None):
    m = dict(exact=0, err=0, high=0, fix=0, brk=0, changed=0,
             rescued=0, newhigh=0, both=None)
    for i, r in rows.items():
        o = outs[i]
        if is_exact(o, r['exp']):
            m['exact'] += 1
        elif not is_lenient(o, r['exp']):
            m['err'] += 1
        if is_high(o, r['exp'], pool[i]['rank']):
            m['high'] += 1
        if base is not None and nfkc(base[i]) != nfkc(o):
            m['changed'] += 1
            bok, ook = is_lenient(base[i], r['exp']), is_lenient(o, r['exp'])
            if ook and not bok:
                m['fix'] += 1
            elif bok and not ook:
                m['brk'] += 1
            if is_high(base[i], r['exp'], pool[i]['rank']) and ook:
                m['rescued'] += 1
            if is_high(o, r['exp'], pool[i]['rank']) and not is_high(
                    base[i], r['exp'], pool[i]['rank']):
                m['newhigh'] += 1
    m['weighted'] = m['fix'] - 2 * m['brk']
    if rows and 'pair' in next(iter(rows.values())):
        pairs = collections.defaultdict(list)
        for i, r in rows.items():
            pairs[r['pair']].append(is_exact(outs[i], r['exp']))
        m['both'] = sum(1 for v in pairs.values() if len(v) == 2 and all(v))
        m['npairs'] = len(pairs)
    return m


def summarize(label, rows, pool, outs, base=None):
    m = metrics_dict(rows, pool, outs, base)
    msg = f"{label}: exact {m['exact']}/{len(rows)} 誤 {m['err']} 高い {m['high']}"
    if base is not None:
        msg += (f" | 変更{m['changed']} 直し{m['fix']}/壊し{m['brk']} "
                f"重み付き{m['weighted']} 高い救済{m['rescued']} 高い新規{m['newhigh']}")
    if m['both'] is not None:
        msg += f" | 対両側 {m['both']}/{m['npairs']}"
    print(msg)
    return m


# ---------- 1. oracle到達可能性 ----------
def tileable(edges, reading, exp):
    """edges={(s,e,surf)} で正解（代替表記のいずれか、NFKC）が作れるか。"""
    by_start = collections.defaultdict(list)
    for s, e, surf in edges:
        if 0 <= s < e <= len(reading):
            by_start[s].append((e, nfkc(surf)))
    for gold in exp:
        g = nfkc(gold)
        seen = {(0, 0)}
        stack = [(0, 0)]
        while stack:
            pos, gi = stack.pop()
            if pos == len(reading) and gi == len(g):
                return True
            for e, surf in by_start.get(pos, []):
                if g.startswith(surf, gi):
                    st = (e, gi + len(surf))
                    if st not in seen:
                        seen.add(st)
                        stack.append(st)
    return False


def cmd_oracle():
    for name in ('big', 'mp'):
        rows, pool, segs, draft, lat = load_all(name)
        base = {i: pool[i]['final'] for i in rows}
        print(f'== oracle {name} n={len(rows)}')
        summarize('現行final', rows, pool, base)
        kinds = {}
        for i, r in rows.items():
            fb = fallback_edges(r['reading'])
            kinds[i] = dict(
                pool=pool[i]['rank'] >= 0,
                seg=tileable(set(segs[i]), r['reading'], r['exp']),
                segfb=tileable(set(segs[i]) | fb, r['reading'], r['exp']),
                lat=tileable(set(lat[i]), r['reading'], r['exp']),
                latfb=tileable(set(lat[i]) | fb, r['reading'], r['exp']),
            )
        groups = {
            '全体': list(rows),
            '現行がlenient誤': [i for i, r in rows.items() if not is_lenient(base[i], r['exp'])],
            '現行が高い': [i for i, r in rows.items()
                           if is_high(base[i], r['exp'], pool[i]['rank'])],
        }
        for gname, ids in groups.items():
            if not ids:
                continue
            cells = ' '.join(
                f"{k} {sum(kinds[i][k] for i in ids)}/{len(ids)}"
                for k in ('pool', 'seg', 'segfb', 'lat', 'latfb'))
            print(f'  正解到達可能 [{gname} n={len(ids)}] {cells}')
        ids = groups['現行が高い']
        print(f"  高いのうち latで到達可だがsegで不可: "
              f"{sum(1 for i in ids if kinds[i]['lat'] and not kinds[i]['seg'])}"
              f" / latfbでも不可: {sum(1 for i in ids if not kinds[i]['latfb'])}")
        # 辺数
        for label, get in (('seg', lambda i: len(segs[i])),
                           ('lat', lambda i: len(lat[i]))):
            ns = [get(i) for i in rows]
            print(f'  {label}辺/件 平均{sum(ns)/len(ns):.1f} 最大{max(ns)}')
        seg_in_lat = sum(1 for i in rows for e in segs[i] if e in lat[i])
        seg_tot = sum(len(segs[i]) for i in rows)
        print(f'  seg辺がlatに含まれる割合 {seg_in_lat}/{seg_tot}')


# ---------- 2. Exner採点 ----------
def edge_set(name, kind, i, rows, segs, lat):
    """(edges list, costs list) を返す。costはadjustedScore（無ければNone）。"""
    if kind == 'seg':
        edges = sorted(segs[i])
        return edges, [segs[i][e]['cost'] for e in edges]
    if kind == 'latfb':
        d = dict(lat[i])
        for e in fallback_edges(rows[i]['reading']):
            d.setdefault(e, None)
        # seg辺のうちlatに無いもの（表現バンク等）も再結合候補に含める
        for e in segs[i]:
            d.setdefault(e, None)  # latticeCostは経路総コストなので使わない
        edges = sorted(d)
        return edges, [d[e] for e in edges]
    raise ValueError(kind)


def load_cache(name, kind):
    """単体キャッシュ、無ければシャード（score ... IDX N の出力）を統合して返す。"""
    import glob
    path = os.path.join(OUT, f'exner_{name}_{kind}.pkl')
    if os.path.exists(path):
        return pickle.load(open(path, 'rb'))
    shards = sorted(glob.glob(os.path.join(OUT, f'exner_{name}_{kind}_s*of*.pkl')))
    if not shards:
        return None
    cache = {}
    for p in shards:
        cache.update(pickle.load(open(p, 'rb')))
    return cache


def cmd_score(name, kind, shard_idx=0, shard_n=1):
    from exner_eval import Exner
    rows, pool, segs, draft, lat = load_all(name)
    ids = list(rows)[shard_idx::shard_n]
    ex = Exner()
    os.makedirs(OUT, exist_ok=True)
    suffix = f'_s{shard_idx}of{shard_n}' if shard_n > 1 else ''
    path = os.path.join(OUT, f'exner_{name}_{kind}{suffix}.pkl')
    cache = {}
    if os.path.exists(path):  # チェックポイントから再開
        cache = pickle.load(open(path, 'rb'))
        print(f'  resume {len(cache)}/{len(ids)}', flush=True)
    t0 = time.time()
    for n, i in enumerate(ids):
        if i in cache:
            continue
        r = rows[i]
        edges, costs = edge_set(name, kind, i, rows, segs, lat)
        ctx = (r['screen'] + r['ctx']) if name == 'mp' else r['ctx']
        sc = ex.edge_scores(ctx, draft[i], r['reading'], edges)
        cache[i] = dict(edges=edges, costs=costs,
                        scores=[float(x) for x in sc], draft=draft[i])
        if (n + 1) % 250 == 0:
            print(f'  {n+1}/{len(ids)} {time.time()-t0:.0f}s', flush=True)
            with open(path, 'wb') as fh:  # チェックポイント
                pickle.dump(cache, fh)
    with open(path, 'wb') as fh:
        pickle.dump(cache, fh)
    print(f'{name} {kind}: {len(cache)}件 {time.time()-t0:.0f}s '
          f'({(time.time()-t0)/len(cache)*1000:.0f}ms/件) -> {path}')


def viterbi(reading, edges, scores):
    n = len(reading)
    best = [-1e18] * (n + 1)
    best[0] = 0.0
    back = [None] * (n + 1)
    by_start = collections.defaultdict(list)
    for (s, e, surf), sc in zip(edges, scores):
        if 0 <= s < e <= n:
            by_start[s].append((e, surf, sc))
    for i in range(n):
        if best[i] <= -1e17:
            continue
        for e, surf, sc in by_start[i]:
            v = best[i] + sc
            if v > best[e]:
                best[e] = v
                back[e] = (i, surf)
    if back[n] is None:
        return None, None
    parts = []
    j = n
    while j > 0:
        i, surf = back[j]
        parts.append(surf)
        j = i
    return ''.join(parts[::-1]), best[n]


def transform(rec, reading, mode, cfg):
    draftset = set(rec['draft'])
    out = []
    for (s, e, surf), sc, cost in zip(rec['edges'], rec['scores'], rec['costs']):
        v = sc
        if mode in ('bias', 'biascost'):
            if (s, e, surf) in draftset:
                v += cfg['draft_bias']
            if surf == reading[s:e]:
                v += cfg['fallback_bias']
        if mode == 'biascost' and cost is not None:
            v += cfg['cost_scale'] * cost / 1000.0
        out.append(v)
    return out


def cmd_exner(name):
    import json
    cfg = json.load(open(os.path.join(TOOLS, 'exner/exner-lm.json')))
    rows, pool, segs, draft, lat = load_all(name)
    base = {i: pool[i]['final'] for i in rows}
    print(f'== Exner {name} n={len(rows)} 文脈={"左+画面" if name == "mp" else "なし"}')
    summarize('現行final', rows, pool, base)
    for kind in ('seg', 'latfb'):
        cache = load_cache(name, kind)
        if cache is None:
            print(f'  {kind}: キャッシュ無し（score {name} {kind} を先に実行）')
            continue
        # segments.tsvのlatticeCostは経路総コストで辺コストではない。
        # コスト項にはラティスのadjustedScoreを使う（無ければNone=フォールバック扱い）。
        for i in rows:
            cache[i]['costs'] = [lat[i].get(e) for e in cache[i]['edges']]
        for mode in ('raw', 'bias', 'biascost'):
            if kind == 'latfb' and mode == 'biascost':
                label_mode = 'bias+cost(lat辺のみ)'
            else:
                label_mode = mode
            teacher, margin = {}, {}
            for i, r in rows.items():
                rec = cache[i]
                scores = transform(rec, r['reading'], mode, cfg)
                out, best = viterbi(r['reading'], rec['edges'], scores)
                teacher[i] = out if out is not None else base[i]
                # draft経路スコア（同じ変換で）
                smap = {e: s for e, s in zip(rec['edges'], scores)}
                if all(e in smap for e in rec['draft']):
                    margin[i] = best - sum(smap[e] for e in rec['draft'])
                else:
                    margin[i] = float('inf')
            summarize(f'{kind} {label_mode} 無条件採用', rows, pool, teacher, base)
            for th in (0.0, 1.0, 2.0, 3.0, 5.0):
                outs = {i: (teacher[i] if margin[i] >= th else base[i]) for i in rows}
                summarize(f'{kind} {label_mode} ゲート>={th:g}', rows, pool, outs, base)
            # oracleゲート上限: 直す場合だけ採用
            outs = {}
            for i, r in rows.items():
                fix = (is_lenient(teacher[i], r['exp'])
                       and not is_lenient(base[i], r['exp']))
                outs[i] = teacher[i] if fix else base[i]
            summarize(f'{kind} {label_mode} oracleゲート上限', rows, pool, outs, base)
            if name == 'big':
                for lab, ids in (('読み<=20', [i for i, r in rows.items()
                                               if len(r['reading']) <= 20]),
                                 ('読み>20', [i for i, r in rows.items()
                                              if len(r['reading']) > 20])):
                    sub = {i: rows[i] for i in ids}
                    summarize(f'  {kind} {label_mode} 無条件 [{lab} n={len(ids)}]',
                              sub, pool, {i: teacher[i] for i in ids},
                              {i: base[i] for i in ids})
            # 変更事例（無条件採用）を2次チェック用に保存
            cpath = os.path.join(OUT, f'exner_{name}_{kind}_{mode}_cases.tsv')
            with open(cpath, 'w', encoding='utf-8') as fh:
                for i, r in rows.items():
                    if nfkc(base[i]) == nfkc(teacher[i]):
                        continue
                    bok = is_lenient(base[i], r['exp'])
                    ook = is_lenient(teacher[i], r['exp'])
                    tag = 'fix' if ook and not bok else 'break' if bok and not ook else 'neutral'
                    fh.write(f"{tag}\t{i}\t{r['reading']}\t{'|'.join(r['exp'])}\t"
                             f"{base[i]}\t{teacher[i]}\t{margin[i]:.2f}\n")
    # seg採点とlatfb採点で共通辺のスコアがどれだけ動くか
    c1 = load_cache(name, 'seg')
    c2 = load_cache(name, 'latfb')
    if c1 is not None and c2 is not None:
        diffs = []
        for i in rows:
            m2 = {e: s for e, s in zip(c2[i]['edges'], c2[i]['scores'])}
            for e, s in zip(c1[i]['edges'], c1[i]['scores']):
                if e in m2:
                    diffs.append(abs(s - m2[e]))
        if diffs:
            diffs.sort()
            print(f'共通辺スコア差 |seg-latfb| 平均{sum(diffs)/len(diffs):.3f} '
                  f'中央値{diffs[len(diffs)//2]:.3f} p90{diffs[int(len(diffs)*0.9)]:.3f} '
                  f'(n={len(diffs)})')


def cmd_sweep(name):
    """latfbキャッシュから辺部分集合×コスト係数×draft_biasを掃引（再推論なし）。

    全ラティスでは古典コストの事前分布が候補生成による枝刈りとして効かなくなるため、
    adjustedScoreへの係数（cost_scale=-0.157が設定値）で補う形を測る。
    フォールバック辺のコストはcrf_shadowの慣例で8000*読み長と置く。
    ゲート最適値は同一セット内での選択（in-sample）として明記する。
    """
    import json
    cfg = json.load(open(os.path.join(TOOLS, 'exner/exner-lm.json')))
    rows, pool, segs, draft, lat = load_all(name)
    base = {i: pool[i]['final'] for i in rows}
    print(f'== Exner掃引 {name} n={len(rows)}（キャッシュ再利用）')
    summarize('現行final', rows, pool, base)
    caches = {}
    for kind in ('seg', 'latfb'):
        c = load_cache(name, kind)
        if c is not None:
            caches[kind] = c
    # segments.tsvのlatticeCostは経路総コスト。辺コストはadjustedScoreで統一。
    for cache in caches.values():
        for i in rows:
            cache[i]['costs'] = [lat[i].get(e) for e in cache[i]['edges']]
    # 高速化: base側の判定を事前計算し、ゲート掃引ではteacher側判定と合成するだけにする
    base_flags = {i: (is_exact(base[i], r['exp']), is_lenient(base[i], r['exp']),
                      is_high(base[i], r['exp'], pool[i]['rank']))
                  for i, r in rows.items()}

    def fast_metrics(teacher, tflags, adopt):
        m = dict(exact=0, err=0, high=0, fix=0, brk=0, changed=0,
                 rescued=0, newhigh=0)
        for i, r in rows.items():
            bex, bok, bhigh = base_flags[i]
            if adopt(i):
                o = teacher[i]
                ex, ok, high = tflags[i]
                if nfkc(o) != nfkc(base[i]):
                    m['changed'] += 1
                    if ok and not bok:
                        m['fix'] += 1
                    elif bok and not ok:
                        m['brk'] += 1
                    if bhigh and ok:
                        m['rescued'] += 1
                    if high and not bhigh:
                        m['newhigh'] += 1
            else:
                ex, ok, high = bex, bok, bhigh
            m['exact'] += ex
            m['err'] += (not ok)
            m['high'] += high
        m['weighted'] = m['fix'] - 2 * m['brk']
        return m
    for subset in ('seg', 'seginlat', 'latonly', 'latfb'):
        cache = caches.get('seg' if subset == 'seg' else 'latfb')
        if cache is None:
            continue
        for coef in (0.0, -0.05, -0.10, cfg['cost_scale'], -0.25, -0.40,
                     -0.60, -1.00):
            for dbias in (0.0, cfg['draft_bias']):
                teacher, margin = {}, {}
                for i, r in rows.items():
                    rec = cache[i]
                    draftset = set(rec['draft'])
                    edges, scores = [], []
                    for (s, e, surf), sc, cost in zip(
                            rec['edges'], rec['scores'], rec['costs']):
                        if subset == 'latonly' and cost is None:
                            continue
                        if subset == 'seginlat' and (s, e, surf) not in segs[i]:
                            continue
                        c = cost if cost is not None else 8000 * (e - s)
                        v = sc + coef * c / 1000.0
                        if (s, e, surf) in draftset:
                            v += dbias
                        edges.append((s, e, surf))
                        scores.append(v)
                    out, best = viterbi(r['reading'], edges, scores)
                    teacher[i] = out if out is not None else base[i]
                    smap = {e: s for e, s in zip(edges, scores)}
                    margin[i] = (best - sum(smap[e] for e in rec['draft'])
                                 if all(e in smap for e in rec['draft'])
                                 else float('inf'))
                label = f'{subset} cost係数{coef:.3f} draft_bias{dbias:.2f}'
                tflags = {}
                for i, r in rows.items():
                    ex = is_exact(teacher[i], r['exp'])
                    ok = ex or is_lenient(teacher[i], r['exp'])
                    tflags[i] = (ex, ok,
                                 is_high(teacher[i], r['exp'], pool[i]['rank']))
                m0 = fast_metrics(teacher, tflags, lambda i: True)
                pairs_msg = ''
                if 'pair' in next(iter(rows.values())):
                    pairs = collections.defaultdict(list)
                    for i, r in rows.items():
                        pairs[r['pair']].append(tflags[i][0])
                    both = sum(1 for v in pairs.values()
                               if len(v) == 2 and all(v))
                    pairs_msg = f' | 対両側 {both}/{len(pairs)}'
                print(f"{label} 無条件: exact {m0['exact']}/{len(rows)} "
                      f"誤 {m0['err']} 高い {m0['high']} | 変更{m0['changed']} "
                      f"直し{m0['fix']}/壊し{m0['brk']} 重み付き{m0['weighted']} "
                      f"高い救済{m0['rescued']} 高い新規{m0['newhigh']}{pairs_msg}",
                      flush=True)
                best_gate = None
                for th in (0.0, 0.5, 1.0, 1.5, 2.0, 3.0, 4.0, 5.0, 7.0):
                    m = fast_metrics(teacher, tflags,
                                     lambda i, th=th: margin[i] >= th)
                    if best_gate is None or m['weighted'] > best_gate[1]['weighted']:
                        best_gate = (th, m)
                th, m = best_gate
                print(f'  └ ゲート最適(in-sample) th={th:g}: exact {m["exact"]} '
                      f'高い {m["high"]} 直し{m["fix"]}/壊し{m["brk"]} '
                      f'重み付き{m["weighted"]} 高い救済{m["rescued"]} '
                      f'高い新規{m["newhigh"]}')


# ---------- 3. S9緩和 ----------
def cmd_s9(name):
    rows, pool, segs, draft, lat = load_all(name)
    base = {i: pool[i]['final'] for i in rows}
    s9 = load_s9(SETS[name]['s9'])
    print(f'== S9検証・修正の候補緩和 {name} n={len(rows)}')
    summarize('現行final', rows, pool, base)
    summarize('S9単独', rows, pool, {i: s9[i]['out'] for i in rows}, base)
    cand = {
        'seg候補のみ': {i: {nfkc(e[2]) for e in segs[i]} for i in rows},
        'lat表記まで': {i: {nfkc(e[2]) for e in lat[i]} for i in rows},
        '条件なし': None,
    }
    for label, cs in cand.items():
        for th in (0, 300, 500, 1000):
            outs = {}
            for i, r in rows.items():
                outs[i], _ = s9_correct(base[i], s9[i],
                                        cs[i] if cs else set(), r['screen'], th,
                                        require_cand=cs is not None)
            summarize(f'{label} th={th}', rows, pool, outs, base)


if __name__ == '__main__':
    cmd = sys.argv[1]
    if cmd == 'oracle':
        cmd_oracle()
    elif cmd == 'score':
        cmd_score(sys.argv[2], sys.argv[3],
                  int(sys.argv[4]) if len(sys.argv) > 5 else 0,
                  int(sys.argv[5]) if len(sys.argv) > 5 else 1)
    elif cmd == 'exner':
        cmd_exner(sys.argv[2])
    elif cmd == 'sweep':
        cmd_sweep(sys.argv[2])
    elif cmd == 's9':
        cmd_s9(sys.argv[2])
    else:
        print(__doc__)
