#!/usr/bin/env python3
"""segment_recall.py SET.tsv OUT_PREFIX: 区間候補記録から joint recall を出す（段階2）。

joint recall = 記録された区間候補の組み合わせで正解表記列を再現できる文の率。
区間recall単独は定義次第で高くできるため報告せず、文単位のこの値と
候補予算（1文あたり区間候補数）を対で出す。
"""
import sys, os, collections, unicodedata
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'eval_border'))
from ev2 import load_meta, nfkc


def main():
    meta = load_meta(sys.argv[1])
    prefix = sys.argv[2]
    segs = collections.defaultdict(list)
    for line in open(prefix + '.segments.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) < 6 or f[0] == 'id':
            continue
        segs[f[0]].append((int(f[1]), int(f[2]), f[4], f[5]))
    ids = [i for i in meta if i != 'id']
    ok = 0
    total = 0
    budget = []
    src_counts = collections.Counter()
    for i in ids:
        rows = segs.get(i, [])
        budget.append(len(rows))
        for _, _, _, src in rows:
            for s in src.split('+'):
                src_counts[s] += 1
        golds = {nfkc(g) for g in meta[i]['exp']}
        # DP: 位置 -> 到達可能な表記列の集合（正解に一致するかだけ見るため接頭辞で枝刈り）
        reach = {0: {''}}
        max_end = len(meta[i]['rd'])
        by_start = collections.defaultdict(list)
        for s, e, surf, _ in rows:
            by_start[s].append((e, surf))
        for pos in range(max_end + 1):
            cur = reach.get(pos)
            if not cur:
                continue
            for e, surf in by_start.get(pos, []):
                nxt = reach.setdefault(e, set())
                for prefix_text in cur:
                    cand = prefix_text + surf
                    if any(g.startswith(nfkc(cand)) for g in golds):
                        nxt.add(cand)
        total += 1
        if any(nfkc(t) in golds for t in reach.get(max_end, set())):
            ok += 1
    budget.sort()
    med = budget[len(budget) // 2] if budget else 0
    print(f'joint recall = {ok}/{total} ({ok/max(total,1):.2%})  '
          f'区間候補数 中央値={med} 平均={sum(budget)/max(len(budget),1):.1f} 最大={max(budget, default=0)}')
    print(f'出典別区間数: {dict(src_counts)}')


if __name__ == '__main__':
    main()
