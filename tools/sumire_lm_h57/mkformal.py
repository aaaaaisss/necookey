#!/usr/bin/env python3
"""mkformal.py : 書き言葉の学習対（重みの学習で書き言葉を忘れないように）。CC-100 の all.clean より後ろ（ime/daily/cc_tail.txt の 50 万行目以降、
held 用の先頭 1 万行とは別）を文に切り、casual-corpus/tools/tok.py の analyze で読み（status ok だけ）。build_pairs.py と同じ条件
（漢字を含む、読み 5〜32 字・ひらがな/ー/、。！？だけ、評価セットの節を含まない）。→ disc-train/pairs/trf00.tsv（学習 15,000）・trf01.tsv（held 5,000）"""
import sys, re, hashlib
sys.path.insert(0, '/workspace/work/h57'); sys.path.insert(0, '/workspace/work/casual-corpus/tools'); sys.path.append('/workspace/work/ime/lm/py')
import common, tok
tok.load_mozc()
A = common.automaton(); TR = common.train_pair_hashes()
KAN = re.compile(r'[\u4e00-\u9fff々]'); RD = re.compile(r'^[ぁ-ゖー、。！？]+$')
rows = []; seen = set()
for n, l in enumerate(open('/workspace/work/ime/daily/cc_tail.txt', encoding='utf-8', errors='ignore')):
    if n < 500000: continue
    for sent in re.findall(r'[^。！？!?]+[。！？!?]?', common.nf(l.strip())):
        sent = sent.strip()
        if not (6 <= len(sent) <= 40) or not KAN.search(sent) or sent in seen or common.hit(A, sent): continue
        h = int(hashlib.md5(sent.encode()).hexdigest()[:8], 16)
        if h % 7: continue
        seen.add(sent)
        r = tok.analyze(sent)
        if not r: continue
        rd, flag = r[0], r[1]
        if flag != 'ok' or not (5 <= len(rd) <= 32) or not RD.match(rd): continue
        rows.append((rd, sent))
    if len(rows) >= 20000: break
for s, (a, b) in ((0, (0, 15000)), (1, (15000, 20000))):
    with open('/workspace/work/disc-train/pairs/trf%02d.tsv' % s, 'w', encoding='utf-8') as w:
        for j, (rd, t) in enumerate(rows[a:b]): w.write('f%02d_%05d\ttrain\t\t%s\t%s\n' % (s, j, rd, t))
print('rows', len(rows), 'lines read', n)
