#!/usr/bin/env python3
"""featdump.py TABLEDIR OUTDIR NAME DUMPDIR [SETFILE] : 端末ダンプ（.psc の候補・語分割・読み・経路コスト）に新しい表の特徴を Python で付ける。
左文脈は SETFILE の 3 列目（無ければ空）。→ OUTDIR/NAME.npz（X[n,50,F] float32, M, S0=h56 の点, ids）と NAME.cands.pkl（候補の表記）。"""
import sys, os, time, pickle, numpy as np
sys.path.insert(0, '/workspace/work/h57')
import nk
TD, OD, NAME, DD = sys.argv[1:5]; SF = sys.argv[5] if len(sys.argv) > 5 else None
os.makedirs(OD, exist_ok=True)
out = f'{OD}/{NAME}.npz'
if os.path.exists(out): print('skip', NAME); sys.exit()
ctx = {}
if SF:
    for l in open(SF, encoding='utf-8'):
        f = l.rstrip('\n').split('\t')
        if len(f) >= 3 and not l.startswith('#'): ctx[f[0]] = f[2]
psc = {}; order = []
for l in open(DD + '/cands.tsv.psc', encoding='utf-8'):
    f = l.rstrip('\n').split('\t')
    if len(f) < 8: f += [''] * (8 - len(f))
    if f[0] not in psc: psc[f[0]] = []; order.append(f[0])
    try: rec = (int(f[1]), int(f[2]), f[3], int(f[4]), float(f[5]), f[6], f[7])
    except ValueError: continue
    psc[f[0]].append(rec)
T = nk.Typed(TD); t0 = time.time()
PB = 4000; parts = []
for p0 in range(0, len(order), PB):
    pf = f'{OD}/{NAME}.part{p0 // PB:03d}.pkl'; parts.append(pf)
    if os.path.exists(pf): continue
    names = None; Xs = []; Ms = []; S0 = []; C = []; ids = []
    for b0 in range(p0, min(p0 + PB, len(order)), 400):
        batch = []
        for i in order[b0:min(b0 + 400, p0 + PB)]:
            rows = sorted(psc[i], key=lambda r: r[0])[:50]
            batch.append((ctx.get(i, ''), [(r[2], r[3], r[0], r[5].split('|') if r[5] else [], r[6].split('|') if r[6] else []) for r in rows]))
            ids.append(i); C.append([r[2] for r in rows]); S0.append([r[4] for r in rows])
        F = T.features(batch); T.trim(4_000_000)
        for fs in F:
            if names is None: names = sorted(fs[0].keys())
            x = np.zeros((50, len(names)), np.float32); m = np.zeros(50, bool)
            for k, f in enumerate(fs): x[k] = [f.get(nm, 0.0) for nm in names]; m[k] = True
            Xs.append(x); Ms.append(m)
    s0 = np.full((len(S0), 50), np.nan, np.float32)
    for n, sv in enumerate(S0): s0[n, :len(sv)] = sv
    pickle.dump(dict(X=np.stack(Xs), M=np.stack(Ms), S0=s0, ids=ids, names=names, C=C), open(pf + '.tmp', 'wb'), protocol=4)
    os.rename(pf + '.tmp', pf)
    print(NAME, p0 + len(ids), '/', len(order), '%.0fs' % (time.time() - t0), flush=True)
P = [pickle.load(open(pf, 'rb')) for pf in parts]
np.savez(out, X=np.concatenate([p['X'] for p in P]), M=np.concatenate([p['M'] for p in P]), S0=np.concatenate([p['S0'] for p in P]),
         ids=np.array(sum((p['ids'] for p in P), [])), names=np.array(P[0]['names']))
pickle.dump(sum((p['C'] for p in P), []), open(f'{OD}/{NAME}.cands.pkl', 'wb'))
for pf in parts: os.remove(pf)
print('done', NAME, len(order), '%.0fs' % (time.time() - t0), flush=True)
