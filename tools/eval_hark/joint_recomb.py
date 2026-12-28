#!/usr/bin/env python3
"""joint_recomb.py: プール由来区間の再結合（joint recall）と選別影評価。

区間候補記録（segments.tsv、文候補プールに現れた読み範囲×表記の集約）を
再結合すれば正解タイリングが作れる率と、高い誤りの救済上限を測る。
あわせて、再結合候補を区間代理点（bestPoolRank / marginVsRival / bestScore /
プール内出現頻度・平均h57点、S9区間一致ボーナス）の加算DPで選ぶ影評価を行う。
h57点そのものはプール内文字列にしか無い（scores.tsv）ため、プール外の
再結合文字列は h57 では直接採点できない。その代替が上記代理点である。

使い方:
  joint_recomb.py recall   [PREFIX ...]   # 既定 combined/pool200/pool500 (eval-out14)
  joint_recomb.py selector [PREFIX]       # 既定 pool200_big。scores.tsv と big_s9.out.tsv が要る

判定は root_measure と同じ（定義した誤り = lenient不可 + 全部かな化、
高い = repair_cost high）。報告用80対は使わない。原文は出さない。
"""
import sys, os, collections, math, statistics, heapq
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'eval_border'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from ev2 import load_meta, nfkc
from root_measure import state, is_exact
from repair_cost import repair_cost

REPO = os.path.expanduser('~/workspace/projects/necookey-hark')
TOOLS = os.path.expanduser('~/workspace/tools')
META = load_meta(os.path.join(REPO, 'tools/eval_hark/sets/big.tsv'))


def load_pool(pref):
    pool = {}
    for line in open(pref + '.pool.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) >= 7 and f[0] != 'id':
            pool[f[0]] = dict(cat=f[1], rank=int(f[3]), final=f[6],
                              diff=int(f[12]) if len(f) > 12 and f[12] else -1)
    return pool


def load_segs(pref):
    segs = collections.defaultdict(list)
    for line in open(pref + '.segments.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) < 12 or f[0] == 'id':
            continue
        segs[f[0]].append(dict(s=int(f[1]), e=int(f[2]), surf=f[4], rank=int(f[6]),
                               best=float(f[7]), cost=int(f[8]),
                               margin=float(f[11]) if f[11] else None))
    return segs


def tileable(i, segs, rank_cap=None):
    """区間再結合で正解（代替表記のいずれか、NFKC一致）のタイリングが作れるか。"""
    golds = [nfkc(g) for g in META[i]['exp']]
    L = len(META[i]['rd'])
    by_start = collections.defaultdict(list)
    for sg in segs:
        if rank_cap is None or sg['rank'] < rank_cap:
            by_start[sg['s']].append(sg)
    frontier = collections.defaultdict(set)
    frontier[0] = {(gi, 0) for gi in range(len(golds))}
    for pos in range(L + 1):
        for gi, off in list(frontier.get(pos, ())):
            g = golds[gi]
            for sg in by_start.get(pos, []):
                ns = nfkc(sg['surf'])
                if g.startswith(ns, off):
                    frontier[sg['e']].add((gi, off + len(ns)))
    return any(off == len(golds[gi]) for gi, off in frontier.get(L, ()))


def gold_minimax_rank(i, segs):
    """正解タイリング中で最も悪い bestPoolRank の最小化値（下限の目安）。"""
    golds = [nfkc(g) for g in META[i]['exp']]
    L = len(META[i]['rd'])
    by_start = collections.defaultdict(list)
    for sg in segs:
        by_start[sg['s']].append(sg)
    dp = {(0, gi, 0): 0 for gi in range(len(golds))}
    for pos in range(L + 1):
        for (p, gi, off), v in [(k, v) for k, v in dp.items() if k[0] == pos]:
            g = golds[gi]
            for sg in by_start.get(pos, []):
                ns = nfkc(sg['surf'])
                if g.startswith(ns, off):
                    k = (sg['e'], gi, off + len(ns))
                    nv = max(v, sg['rank'])
                    if k not in dp or nv < dp[k]:
                        dp[k] = nv
    ends = [v for (p, gi, off), v in dp.items() if p == L and off == len(golds[gi])]
    return min(ends) if ends else None


def tiling_count(segs, L, cap=10 ** 7):
    by_start = collections.defaultdict(list)
    seen = set()
    for sg in segs:
        key = (sg['s'], sg['e'], sg['surf'])
        if key not in seen:
            seen.add(key)
            by_start[sg['s']].append(sg['e'])
    cnt = [0] * (L + 1)
    cnt[0] = 1
    for pos in range(L):
        for e in by_start.get(pos, []):
            cnt[e] = min(cap, cnt[e] + cnt[pos])
    return cnt[L]


def recall(pref):
    pool, segs = load_pool(pref), load_segs(pref)
    ids = [i for i in META if i in pool]
    tile = {i: tileable(i, segs[i]) for i in ids}
    err = [i for i in ids if state(pool[i]['final'], META[i]['exp']) != 'ok']
    high = [i for i in err if repair_cost(pool[i]['final'], META[i]['exp'], pool[i]['rank']) == 'high']
    allk = [i for i in ids if state(pool[i]['final'], META[i]['exp']) == 'allkana']
    budget = sorted(len(segs[i]) for i in ids)
    print(f"\n== {os.path.basename(pref)} joint recall={sum(tile.values())}/{len(ids)} "
          f"({sum(tile.values())/len(ids):.2%}) pool内={sum(pool[i]['cat']=='pool' for i in ids)} "
          f"区間数 中央値={budget[len(budget)//2]} 平均={sum(budget)/len(budget):.1f}")
    print(f"  定義した誤り{len(err)}: tileable={sum(tile[i] for i in err)} "
          f"うち再結合のみ(pool外)={sum(tile[i] and pool[i]['cat']!='pool' for i in err)}")
    print(f"  高い{len(high)}: tileable={sum(tile[i] for i in high)} "
          f"うち再結合のみ={sum(tile[i] and pool[i]['cat']!='pool' for i in high)} "
          f"（救済上限。pool内は既存候補の順位付けで届く分）")
    for cat in sorted(set(pool[i]['cat'] for i in high)):
        sub = [i for i in high if pool[i]['cat'] == cat]
        print(f"    高い cat={cat}: {len(sub)}件 tileable={sum(tile[i] for i in sub)}")
    print(f"  全部かな{len(allk)}: tileable={sum(tile[i] for i in allk)} "
          f"うち再結合のみ={sum(tile[i] and pool[i]['cat']!='pool' for i in allk)}")
    for cap in (5, 10, 20, 50, 100):
        t = sum(tileable(i, segs[i], cap) for i in ids)
        th = sum(tileable(i, segs[i], cap) for i in high)
        med = statistics.median([sum(1 for sg in segs[i] if sg['rank'] < cap) for i in ids])
        print(f"  bestPoolRank<{cap}の区間だけ: joint={t} 高いtileable={th}/{len(high)} 区間数中央値={med:.0f}")
    counts = sorted(tiling_count(segs[i], len(META[i]['rd'])) for i in ids)
    print(f"  タイリング総数 中央値={counts[len(counts)//2]} p90={counts[int(len(counts)*0.9)]} "
          f">=100万={sum(c>=10**6 for c in counts)}件")
    hd = [pool[i]['diff'] for i in high if tile[i] and pool[i]['diff'] >= 0]
    if hd:
        print(f"  高いtileableのdiffSpans(ラティス1位と違う区間数、記録ある分{len(hd)}件): "
              f">=2が{sum(d>=2 for d in hd)}件 中央値={statistics.median(hd):.0f}")
    mm = [gold_minimax_rank(i, segs[i]) for i in high if tile[i]]
    if mm:
        print(f"  高いtileableの正解タイリング minimax bestPoolRank: 中央値={statistics.median(mm):.0f} "
              f"<=9:{sum(v<=9 for v in mm)} <=19:{sum(v<=19 for v in mm)} <=49:{sum(v<=49 for v in mm)}/{len(mm)}")


# ---------------- 選別影評価 ----------------

def selector(pref):
    pool, segs = load_pool(pref), load_segs(pref)
    ids = [i for i in META if i in pool]
    # scores.tsv: 区間のプール内出現頻度・平均h57点、プール文字列集合、最終の区間列
    freq = collections.defaultdict(dict)
    poolstr = collections.defaultdict(set)
    final_seg = {}
    for line in open(pref + '.scores.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) < 6 or f[0] == 'id':
            continue
        i, s, sc = f[0], f[2], float(f[3])
        poolstr[i].add(nfkc(s))
        toks, reads = f[4].split('/'), f[5].split('/')
        pos, lst = 0, []
        d = freq[i]
        for tok, rd in zip(toks, reads):
            lst.append((pos, pos + len(rd), tok))
            e = d.get(lst[-1])
            if e is None:
                d[lst[-1]] = [1, sc]
            else:
                e[0] += 1
                e[1] += sc
            pos += len(rd)
        if nfkc(s) == nfkc(pool[i]['final']):
            final_seg[i] = lst
    s9 = {}
    for line in open(f'{TOOLS}/eval-out9/big_s9.out.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        spans = []
        if len(f) > 3 and f[3]:
            for part in f[3].split('/'):
                surf, _, m = part.rpartition(':')
                spans.append((surf, float(m) if m else 0.0))
        s9[f[0]] = dict(out=f[1], margin=float(f[2]), spans=spans)

    s9surf = {i: {nfkc(x) for x, _ in s9[i]['spans']} for i in ids}

    def weights(i, sg):
        cnt, ssum = freq[i].get((sg['s'], sg['e'], sg['surf']), (0, 0.0))
        mean = ssum / cnt if cnt else -20.0
        marg = max(-4.0, min(4.0, sg['margin'])) if sg['margin'] is not None else 0.0
        in_s9 = 1.0 if nfkc(sg['surf']) in s9surf[i] else 0.0
        return (
            -math.log1p(sg['rank']),                                        # rank
            marg - math.log1p(sg['rank']),                                  # margin_rank
            sg['best'],                                                     # best
            math.log1p(cnt) - 1.5,                                          # freq_pen
            mean,                                                           # mean
            math.log1p(cnt) + 0.5 * marg - 0.5 * math.log1p(sg['rank']),   # combo
            math.log1p(cnt) + 0.5 * marg - 0.5 * math.log1p(sg['rank']) + 2.0 * in_s9,  # combo_s9
            -math.log1p(sg['rank']) + 2.0 * in_s9,                          # rank_s9
        )
    proxies = ['rank', 'margin_rank', 'best', 'freq_pen', 'mean', 'combo', 'combo_s9', 'rank_s9']
    by_start, seg_w = {}, {}
    for i in ids:
        bs = collections.defaultdict(list)
        for sg in segs[i]:
            w = weights(i, sg)
            seg_w[(i, sg['s'], sg['e'], sg['surf'])] = w
            bs[sg['s']].append((sg['e'], sg['surf'], w))
        by_start[i] = bs
    final_score = {p: {} for p in range(len(proxies))}
    for i in ids:
        for p in range(len(proxies)):
            tot, ok = 0.0, True
            for (s, e, tok) in final_seg.get(i, []):
                w = seg_w.get((i, s, e, tok))
                if w is None:
                    ok = False
                    break
                tot += w[p]
            final_score[p][i] = tot if ok else None

    def beam_topk(i, p, K=50):
        L = len(META[i]['rd'])
        partials = {0: [(0.0, '')]}
        for pos in range(L + 1):
            cur = partials.get(pos)
            if not cur:
                continue
            if len(cur) > K:
                d = {}
                for sc, txt in cur:
                    if txt not in d or sc > d[txt]:
                        d[txt] = sc
                cur = partials[pos] = heapq.nlargest(K, [(sc, txt) for txt, sc in d.items()])
            for e, surf, w in by_start[i].get(pos, []):
                lst = partials.setdefault(e, [])
                wv = w[p]
                lst.extend((sc + wv, txt + surf) for sc, txt in cur)
        d = {}
        for sc, txt in partials.get(L, []):
            if txt not in d or sc > d[txt]:
                d[txt] = sc
        return heapq.nlargest(K, [(sc, txt) for txt, sc in d.items()])

    err = [i for i in ids if state(pool[i]['final'], META[i]['exp']) != 'ok']
    high = [i for i in err if repair_cost(pool[i]['final'], META[i]['exp'], pool[i]['rank']) == 'high']
    tile_high = [i for i in high if tileable(i, segs[i])]
    print(f"== selector {os.path.basename(pref)} 高い{len(high)} tileable={len(tile_high)}")
    def viterbi_top1(i, p):
        # 加算型代理点では位置ごとの最良部分解だけ残すDPが厳密
        L = len(META[i]['rd'])
        dp = {0: (0.0, '')}
        for pos in range(L + 1):
            cur = dp.get(pos)
            if cur is None:
                continue
            for e, surf, w in by_start[i].get(pos, []):
                nv = (cur[0] + w[p], cur[1] + surf)
                if e not in dp or nv[0] > dp[e][0]:
                    dp[e] = nv
        return dp.get(L, (0.0, ''))

    for p, name in enumerate(proxies):
        top1s = {i: viterbi_top1(i, p) for i in ids}
        topk = {i: beam_topk(i, p) for i in tile_high}  # gold@k は高いtileableだけ
        top1 = {i: top1s[i][1] for i in ids}
        exact = sum(is_exact(top1[i], META[i]['exp']) for i in ids)
        fix = sum(state(pool[i]['final'], META[i]['exp']) != 'ok'
                  and state(top1[i], META[i]['exp']) == 'ok' for i in ids)
        brk = sum(state(pool[i]['final'], META[i]['exp']) == 'ok'
                  and state(top1[i], META[i]['exp']) != 'ok' for i in ids)
        novel = sum(nfkc(top1[i]) not in poolstr[i] for i in ids)

        def gold_rank(i):
            golds = {nfkc(g) for g in META[i]['exp']}
            for r, (sc, txt) in enumerate(topk[i]):
                if nfkc(txt) in golds:
                    return r
            return None
        gr = [gold_rank(i) for i in tile_high]
        print(f"{name:12s} 無条件top1 exact={exact} 直し/壊し={fix}/{brk} 重み付き={fix-2*brk:+d} "
              f"pool外top1={novel} 高いtileable正解@1={sum(r==0 for r in gr)} "
              f"@5={sum(r is not None and r<5 for r in gr)} @10={sum(r is not None and r<10 for r in gr)} "
              f"@50={sum(r is not None for r in gr)}/{len(tile_high)}")
        # 門付き: pool外top1だけを、最終との代理点差が閾値超のとき採用（閾値は同データ内最適=楽観的）
        rows = []
        for i in ids:
            sc, txt = top1s[i]
            if nfkc(txt) in poolstr[i] or nfkc(txt) == nfkc(pool[i]['final']):
                continue
            fs = final_score[p][i]
            if fs is not None:
                rows.append((sc - fs, i, txt))
        # 点差の大きい順に累積して閾値を振る（直し/壊しラベルは先に確定）
        labelled = []
        for dlt, i, txt in rows:
            a, b = state(pool[i]['final'], META[i]['exp']), state(txt, META[i]['exp'])
            labelled.append((dlt, 1 if a != 'ok' and b == 'ok' else 0,
                             1 if a == 'ok' and b != 'ok' else 0))
        labelled.sort(key=lambda r: -r[0])
        best, fix, brk = None, 0, 0
        for n, (dlt, fx, bk) in enumerate(labelled, 1):
            fix += fx
            brk += bk
            if best is None or fix - 2 * brk > best[0]:
                best = (fix - 2 * brk, round(dlt, 2), n, fix, brk)
        if best:
            print(f"{'':12s} 門付き(pool外top1・点差>閾値) 最良 重み付き={best[0]:+d} 閾値>{best[1]} "
                  f"適用={best[2]} 直し/壊し={best[3]}/{best[4]}（候補{len(rows)}件、閾値は同データ内最適）")

    # S9全体採用（tileable条件付き/なし、マージン門）
    s9_tile = {}
    for i in ids:
        saved = META[i]['exp']
        META[i]['exp'] = [s9[i]['out']]
        s9_tile[i] = tileable(i, segs[i])
        META[i]['exp'] = saved
    print(f"S9出力が区間再結合で作れる文: {sum(s9_tile.values())}/{len(ids)}")
    for require_tile in (False, True):
        for th in (0, 500, 1000, 2000):
            fix = brk = n = 0
            for i in ids:
                if s9[i]['margin'] < th or nfkc(s9[i]['out']) == nfkc(pool[i]['final']):
                    continue
                if require_tile and not s9_tile[i]:
                    continue
                n += 1
                a, b = state(pool[i]['final'], META[i]['exp']), state(s9[i]['out'], META[i]['exp'])
                if a != 'ok' and b == 'ok':
                    fix += 1
                elif a == 'ok' and b != 'ok':
                    brk += 1
            print(f"S9全体採用 tileable必須={require_tile} margin>={th}: 適用={n} 直し/壊し={fix}/{brk} "
                  f"重み付き={fix-2*brk:+d}")


if __name__ == '__main__':
    mode = sys.argv[1] if len(sys.argv) > 1 else 'recall'
    if mode == 'recall':
        prefs = sys.argv[2:] or [f'{TOOLS}/eval-out14/{n}'
                                 for n in ('combined_big', 'pool200_big', 'pool500_big')]
        for pref in prefs:
            recall(pref)
    elif mode == 'selector':
        selector(sys.argv[2] if len(sys.argv) > 2 else f'{TOOLS}/eval-out14/pool200_big')
    else:
        sys.exit(__doc__)
