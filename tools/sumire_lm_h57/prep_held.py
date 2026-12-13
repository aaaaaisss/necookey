#!/usr/bin/env python3
"""prep_held.py : 混合の重み・平滑化を選ぶための held 列。口語 held（split=held）からなんJ 1 万行・その他 1 万行、
CC-100 の all.clean より後ろ（ime/daily/cc_tail.txt）から 1 万行。語は vocab の id（語彙外は文字種）、文字はコードポイント、行頭 0。"""
import sys, os, numpy as np
sys.path.insert(0, '/workspace/work/h57'); sys.path.append('/workspace/work/ime/lm/py')
import common, nk
H = '/workspace/work/h57'; O = H + '/held'; os.makedirs(O, exist_ok=True)
ids = {}
for l in open(H + '/vocab/words.tsv', encoding='utf-8'):
    f = l.rstrip('\n').split('\t'); ids[f[0]] = int(f[1])
def wid(w): return ids.get(w) or (5 if not w else nk.charcls(w[0]))
LJ = np.load(H + '/cas/lj.npy'); A = common.automaton()
def emit(name, lines):
    w = []; c = []
    for toks in lines:
        w.append(0); w.extend(wid(t) for t in toks); c.append(0); c.extend(ord(ch) for ch in ''.join(toks))
    np.save(f'{O}/{name}_w.npy', np.array(w, np.uint32)); np.save(f'{O}/{name}_c.npy', np.array(c, np.uint32))
    print(name, len(lines), len(w), len(c), flush=True)
ha, hb = [], []
for p in range(24):
    for l in open('/workspace/work/casual-corpus/tok/part.%02d.tsv' % p, encoding='utf-8'):
        f = l.rstrip('\n').split('\t')
        if len(f) < 8 or f[2] != 'held': continue
        h = common.h8(f[4]); i = np.searchsorted(LJ, np.uint64(h)); lj = i < len(LJ) and LJ[i] == h
        toks = [common.nf(t.split('\x1f')[0]) for t in f[7].split('\x1e') if t]
        (ha if lj else hb).append(toks)
    if len(ha) >= 10000 and len(hb) >= 10000: break
emit('ha', ha[:10000]); emit('hb', hb[:10000])
import fugashi
T = fugashi.Tagger('-Owakati'); hg = []
for l in open('/workspace/work/ime/daily/cc_tail.txt', encoding='utf-8', errors='ignore'):
    l = common.nf(l.strip())
    if len(l) < 8 or common.hit(A, l): continue
    hg.append(T.parse(l).split())
    if len(hg) >= 10000: break
emit('hg', hg)
