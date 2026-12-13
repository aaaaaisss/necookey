#!/usr/bin/env python3
"""prep_cc.py I : CC-100 all.clean の I 片（ime/slm/lm/c{I}.npy、行頭 0）の各行が評価セットの節（6 字以上）を含むか → cc/ex{I}.npy（bool、行ごと）。
wg{I}.npy と c{I}.npy は同じ行の並び（prep_chunk.py）なので、この印で両方の行を落とせる。"""
import sys, os, time, numpy as np
sys.path.insert(0, '/workspace/work/h57')
import common
I = sys.argv[1]; O = '/workspace/work/h57/cc'; os.makedirs(O, exist_ok=True)
if os.path.exists(f'{O}/ex{I}.npy'): print('skip', I); sys.exit()
t0 = time.time(); A = common.automaton()
c = np.load(f'/workspace/work/ime/slm/lm/c{I}.npy')
s = c.astype('<u4').tobytes().decode('utf-32-le')
lines = s.split('\x00')[1:]
ex = np.fromiter((common.hit(A, l) for l in lines), dtype=bool, count=len(lines))
np.save(f'{O}/exc{I}.npy', ex)
# 語の列（wg）の行: c には本文中の NUL で余分な区切りがあり得るので、語の列から本文を作り直して別に判定する
import pickle
voc = pickle.load(open('/workspace/work/ime/slm/lm/voc.pkl', 'rb'))
inv = np.empty(len(voc), object)
for k, v in voc.items(): inv[v] = k
inv[0] = '\x00'
w = np.load(f'/workspace/work/ime/slm/lm/wg{I}.npy')
txt = ''.join(inv[w].tolist()); del w
wl = txt.split('\x00')[1:]; del txt
exw = np.fromiter((common.hit(A, l) for l in wl), dtype=bool, count=len(wl))
np.save(f'{O}/ex{I}.npy', exw)
print(I, 'c-lines', len(lines), 'excluded', int(ex.sum()), 'w-lines', len(wl), 'excluded', int(exw.sum()), '%.0fs' % (time.time() - t0), flush=True)
