#!/usr/bin/env python3
"""build_held.py N : casual-corpus の held（学習対に使っていない）board/ok 文から 大検証セット big.tsv（id cat left reading exp）。
条件は build_pairs.py と同じ（漢字を含む・読み 5〜32 字ひらがな/ー/、。！？・評価セット除外・重複除去）。読み=UniDic 仮名形。"""
import sys, re, glob, hashlib, unicodedata
N = int(sys.argv[1])
S = '/workspace/work/necookey-overnight-1209/sets'
evf = glob.glob(S + '/*.tsv') + glob.glob('/workspace/work/nk-corr-eval/sets/*.tsv') + ['/workspace/work/nk-port-eval/sets/hai.tsv']
nf = lambda s: re.sub(r'\s', '', unicodedata.normalize('NFKC', s))
evr, ev6 = set(), set()
for f in evf:
    for l in open(f, encoding='utf-8'):
        c = l.rstrip('\n').split('\t')
        if len(c) < 5: continue
        evr.add(c[3])
        for g in c[4].split('|'):
            g = nf(g)
            for i in range(len(g) - 5): ev6.add(g[i:i + 6])
KAN = re.compile(r'[\u4e00-\u9fff々]'); RD = re.compile(r'^[ぁ-ゖー、。！？]+$'); BAD = re.compile(r'[A-Za-z0-9０-９Ａ-Ｚａ-ｚw]')
seen = set(); rows = []
for fn in sorted(glob.glob('/workspace/work/casual-corpus/tok/part.*.tsv')):
    for l in open(fn, encoding='utf-8'):
        c = l.split('\t', 7)
        if len(c) < 7 or c[2] != 'held' or c[6] != 'ok' or c[0] != 'board': continue
        t, r = c[4], c[5]
        if not (5 <= len(r) <= 32) or not RD.match(r) or not KAN.search(t) or BAD.search(t): continue
        tn = nf(t)
        if tn in seen: continue
        if r in evr or any(tn[i:i + 6] in ev6 for i in range(len(tn) - 5)): continue
        seen.add(tn); rows.append((int(hashlib.md5(t.encode()).hexdigest()[:8], 16), r, t))
rows.sort(); rows = rows[:N]
with open('big.tsv', 'w', encoding='utf-8') as w:
    for j, (h, r, t) in enumerate(rows): w.write('b%05d\tbig\t\t%s\t%s\n' % (j, r, t))
print('pool', len(seen), 'wrote', len(rows))
