#!/usr/bin/env python3
"""count.py : n-gram の数え（片ごと → ディスクで併合）。鍵は端末と同じ折り畳み（h = h*P + x、uint64 の折り返し）。
  count.py A CORPUS KIND PIECE   片 PIECE を数える（CORPUS: G=CC-100 / A=口語なんJ / B=口語その他、KIND: w=語 c=文字）
        → cnt/{CORPUS}{KIND}/p{PIECE}s{S}k{K}.npz（keys 昇順 uint64・cnt uint32・suf=後ろ k-1 語の鍵・ctx=前 k-1 語の鍵）
  count.py B CORPUS KIND K       次数 K を全片で併合 → kept/{CORPUS}{KIND}k{K}r{R}.npz（cnt ≥ CMIN）＋ hist
語: 0 = 行頭（文頭記号、n-gram の先頭にだけ許す）。文字: 0 を含む n-gram は数えない（端末の文字 LM は文頭記号なし）。"""
import sys, os, glob, pickle, time, numpy as np
H = '/workspace/work/h57'; LM = '/workspace/work/ime/slm/lm'
P = np.uint64(0x9E3779B97F4A7C15)
SUB = 30_000_000
KMAX = {'w': 4, 'c': 5}
CMIN = {'G': {1: 1, 2: 3, 3: 3, 4: 3, 5: 3}, 'A': {1: 1, 2: 2, 3: 2, 4: 2, 5: 2}, 'B': {1: 1, 2: 2, 3: 2, 4: 2, 5: 2}}
R = 32

def stream(corpus, kind, piece):
    if corpus == 'G':
        I = int(piece)
        ex = np.load(f'{H}/cc/{"exc" if kind == "c" else "ex"}{I}.npy')
        if kind == 'c': x = np.load(f'{LM}/c{I}.npy')
        else:
            gmap = np.load(f'{H}/vocab/gmap.npy'); x = gmap[np.load(f'{LM}/wg{I}.npy')]
        li = np.cumsum(x == 0) - 1
        x = x[~ex[li]]
    else:
        d = np.load(f'{H}/cas/d{piece}.npy')
        if kind == 'c': x = np.load(f'{H}/cas/c{piece}.npy')
        else:
            m = np.load(f'{H}/vocab/cmap{piece}.npy'); x = m[np.load(f'{H}/cas/w{piece}.npy')]
        li = np.cumsum(x == 0) - 1
        x = x[d[li] == (1 if corpus == 'A' else 2)]
    return x.astype(np.uint64)

def passA(corpus, kind, piece):
    od = f'{H}/cnt/{corpus}{kind}'; os.makedirs(od, exist_ok=True)
    K = KMAX[kind]
    if os.path.exists(f'{od}/p{piece}.done'): print('skip', corpus, kind, piece); return
    t0 = time.time(); X = stream(corpus, kind, piece)
    starts = np.nonzero(X == 0)[0]
    cuts = [0]
    while cuts[-1] + SUB < len(X):
        j = np.searchsorted(starts, cuts[-1] + SUB); cuts.append(int(starts[j - 1]) if j > 0 else cuts[-1] + SUB)
    cuts.append(len(X)); tot = 0
    for s in range(len(cuts) - 1):
        x = X[cuts[s]:cuts[s + 1]]; n = len(x)
        z = x == 0; cz = np.concatenate([[0], np.cumsum(z, dtype=np.int64)])  # cz[i] = zeros in x[0:i]
        j = np.arange(n)
        prev = None
        with np.errstate(over='ignore'):
            for k in range(1, K + 1):
                if k == 1:
                    fk = x.copy(); valid = ~z if kind == 'c' else np.ones(n, bool)
                    suf = ctx = np.zeros(n, np.uint64)
                else:
                    fk = np.zeros(n, np.uint64); fk[1:] = prev[:-1] * P + x[1:]
                    ctx = np.zeros(n, np.uint64); ctx[1:] = prev[:-1]; suf = prev
                    lo = j - k + 1
                    if kind == 'c': valid = (lo >= 0) & ((cz[j + 1] - cz[np.maximum(lo, 0)]) == 0)
                    else: valid = (lo >= 0) & ((cz[j + 1] - cz[np.maximum(lo + 1, 0)]) == 0)
                sel = np.nonzero(valid)[0]
                keys = fk[sel]
                o = np.argsort(keys, kind='stable'); ks = keys[o]
                b = np.concatenate([[True], ks[1:] != ks[:-1]]); first = np.nonzero(b)[0]
                cnt = np.diff(np.concatenate([first, [len(ks)]])).astype(np.uint32)
                src = sel[o[first]]
                for c, v in (('keys', ks[first]), ('cnt', cnt), ('suf', suf[src]), ('ctx', ctx[src])): np.save(f'{od}/p{piece}s{s}k{k}.{c}.npy', v)
                tot += len(first)
                del keys, o, ks, b, first, src
                prev = fk
    open(f'{od}/p{piece}.done', 'w').write('ok')
    print(corpus, kind, piece, 'pos', len(X), 'subs', len(cuts) - 1, 'records', tot, '%.0fs' % (time.time() - t0), flush=True)

def passB(corpus, kind, k):
    od = f'{H}/kept'; os.makedirs(od, exist_ok=True)
    if os.path.exists(f'{od}/{corpus}{kind}k{k}.done'): print('skip B', corpus, kind, k); return
    t0 = time.time(); cmin = CMIN[corpus][k] if kind in ('w', 'c') else (3 if corpus == 'G' else 2)
    fs = sorted(glob.glob(f'{H}/cnt/{corpus}{kind}/p*s*k{k}.keys.npy'))
    bnd = np.array([np.uint64(r) << np.uint64(59) for r in range(1, R)], np.uint64)
    Z = [{c: np.load(f.replace('.keys.', '.%s.' % c), mmap_mode='r') for c in ('keys', 'cnt', 'suf', 'ctx')} for f in fs]
    pos = [np.concatenate([[0], np.searchsorted(z['keys'], bnd), [len(z['keys'])]]) for z in Z]
    hist = np.zeros(1001, np.int64); nk = 0
    for r in range(R):
        hf = f'{od}/{corpus}{kind}k{k}r{r:02d}.h.npy'
        if os.path.exists(hf):
            hh = np.load(hf); hist += hh[:1001]; nk += int(hh[1001]); continue
        parts = {c: [] for c in ('keys', 'cnt', 'suf', 'ctx')}
        for z, p in zip(Z, pos):
            a, e = p[r], p[r + 1]
            if e > a:
                for c in parts: parts[c].append(z[c][a:e])
        if not parts['keys']:
            np.savez(f'{od}/{corpus}{kind}k{k}r{r:02d}.npz', keys=np.zeros(0, np.uint64), cnt=np.zeros(0, np.uint32), suf=np.zeros(0, np.uint64), ctx=np.zeros(0, np.uint64)); np.save(hf, np.zeros(1002, np.int64)); continue
        kk = np.concatenate(parts['keys']); o = np.argsort(kk, kind='stable'); kk = kk[o]
        cc = np.concatenate(parts['cnt'])[o].astype(np.int64)
        b = np.concatenate([[True], kk[1:] != kk[:-1]]); first = np.nonzero(b)[0]
        cs = np.add.reduceat(cc, first)
        hist += np.bincount(np.minimum(cs, 1000), minlength=1001)
        keep = cs >= cmin; fi = first[keep]
        sf = np.concatenate(parts['suf'])[o][fi]; cx = np.concatenate(parts['ctx'])[o][fi]
        np.savez(f'{od}/{corpus}{kind}k{k}r{r:02d}.npz', keys=kk[fi], cnt=np.minimum(cs[keep], 2**32 - 1).astype(np.uint32), suf=sf, ctx=cx)
        nk += int(keep.sum())
        hh = np.bincount(np.minimum(cs, 1000), minlength=1001).astype(np.int64); np.save(hf, np.concatenate([hh, [int(keep.sum())]]))
        del kk, o, cc, b, first, cs, keep, fi, sf, cx, parts
    np.save(f'{od}/{corpus}{kind}k{k}.hist.npy', hist)
    open(f'{od}/{corpus}{kind}k{k}.done', 'w').write(str(nk))
    print('B', corpus, kind, k, 'files', len(fs), 'distinct', int(hist.sum()), 'kept', nk, '%.0fs' % (time.time() - t0), flush=True)

if __name__ == '__main__':
    if sys.argv[1] == 'A': passA(sys.argv[2], sys.argv[3], sys.argv[4])
    else: passB(sys.argv[2], sys.argv[3], int(sys.argv[4]))
