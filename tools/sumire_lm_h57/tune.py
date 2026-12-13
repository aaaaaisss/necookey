#!/usr/bin/env python3
"""tune.py : 口語 LM の混ぜ方（なんJ の重み α）と平滑化の強さ β を held の対数尤度で選ぶ。
held = 口語 held のなんJ 1 万行（ha）とその他 1 万行（hb）を同じ重みで（ユーザーの入力はなんJ 寄りではないので）、
β は語・文字それぞれ。CC-100 の LM の β は CC-100 の後ろの 1 万行（hg）で確かめる。結果は tune.json。"""
import sys, json, numpy as np
sys.path.insert(0, '/workspace/work/h57')
import build
H = '/workspace/work/h57/held'
hs = {n: {k: np.load(f'{H}/{n}_{k}.npy') for k in 'wc'} for n in ('ha', 'hb', 'hg')}
CW = [1, 2, 2, 3]; CC = [1, 2, 2, 3, 3]; GW = [1, 5, 8, 12]; GC = [1, 5, 8, 12, 16]
res = {}
def ll(corp, kind, beta, alpha, sets):
    K = 4 if kind == 'w' else 5
    cuts = (CW if kind == 'w' else CC) if corp == 'C' else (GW if kind == 'w' else GC)
    T, unk = build.build_lm(corp, kind, K, cuts, beta, alpha, log=lambda *a: None)
    out = {}
    for s in sets:
        t, n = build.score_stream(T, unk, hs[s][kind], kind, K); out[s] = t / n
    return out
best = {}
for kind in 'wc':
    r = {}
    for beta in (0.5, 1, 2, 4):
        o = ll('C', kind, beta, best['w']['alpha'] if kind == 'c' else 1.0, ('ha', 'hb')); r[beta] = (o['ha'] + o['hb']) / 2
        print(kind, 'alpha 1 beta', beta, o, flush=True)
    bb = max(r, key=r.get); ra = {}
    for alpha in ((1.0, 0.5, 0.25, 0.1) if kind == 'w' else ()):
        o = ll('C', kind, bb, alpha, ('ha', 'hb')); ra[alpha] = (o['ha'] + o['hb']) / 2
        print(kind, 'beta', bb, 'alpha', alpha, o, flush=True)
    best[kind] = dict(beta=bb, alpha=max(ra, key=ra.get) if ra else None, ll_beta=r, ll_alpha=ra)
    g = {}
    for beta in (0.5, 1, 2, 4):
        o = ll('G', kind, beta, 1.0, ('hg',)); g[beta] = o['hg']; print(kind, 'G beta', beta, o, flush=True)
    best[kind]['beta_G'] = max(g, key=g.get)
json.dump(best, open('/workspace/work/h57/tune.json', 'w'), indent=1, default=str)
print(best)
