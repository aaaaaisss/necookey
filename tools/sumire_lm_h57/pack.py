"""pack.py : 端末の packed1 表（SumireLmReranker.PTable）の書き出しと符号表（1 次元 k-means）。"""
import os, math, numpy as np
import nk

def kmeans1d(v, q, logdom=False, iters=25, seed=0):
    v = np.asarray(v, np.float64)
    x = np.log(np.maximum(v, 1e-12)) if logdom else v
    if len(x) > 3_000_000:
        x = np.random.default_rng(seed).choice(x, 3_000_000, replace=False)
    L = 1 << q
    c = np.unique(np.quantile(x, (np.arange(L) + 0.5) / L))
    for _ in range(iters):
        mid = (c[1:] + c[:-1]) / 2; a = np.searchsorted(mid, x)
        s = np.bincount(a, weights=x, minlength=len(c)); n = np.bincount(a, minlength=len(c))
        nc = np.where(n > 0, s / np.maximum(n, 1), c)
        if np.allclose(nc, c): break
        c = np.unique(nc)
    return np.exp(c) if logdom else c

def encode(v, cb, logdom=False):
    v = np.asarray(v, np.float64)
    if logdom:
        x = np.log(np.maximum(v, 1e-12)); c = np.log(cb)
    else:
        x = v; c = cb
    mid = (c[1:] + c[:-1]) / 2
    return np.searchsorted(mid, x).astype(np.int64)

def _packbits(vals, width, n):
    """n 個の width ビットの値をリトルエンディアンのビット列に詰める（末尾 8 バイト余白）。"""
    nbits = n * width; nw = (nbits + 63) // 64 + 2
    out = np.zeros(nw, np.uint64)
    pos = np.arange(n, dtype=np.int64) * width
    wi = pos >> 6; sh = (pos & 63).astype(np.uint64)
    v = vals.astype(np.uint64)
    lo = v << sh
    np.bitwise_or.at(out, wi, lo)
    spill = (sh.astype(np.int64) + width) > 64
    if spill.any():
        hi = v[spill] >> (np.uint64(64) - sh[spill])
        np.bitwise_or.at(out, wi[spill] + 1, hi)
    b = out.astype('<u8').tobytes()
    need = (nbits + 7) // 8 + 8
    return b[:need]

def write_ptable(d, name, keys, fields, fp, G=64, load=8):
    """fields = [(欄名, 幅, 値の符号 int 配列)]。meta の tab.NAME の文字列を返す。"""
    keys = np.asarray(keys, np.uint64); n = len(keys)
    B = max(1, int(math.ceil(n / load)))
    m = nk.np_splitmix(keys)
    bk = ((m >> np.uint64(32)) * np.uint64(B)) >> np.uint64(32)
    bk = bk.astype(np.int64)
    f = (m & np.uint64((1 << fp) - 1)).astype(np.uint64)
    o = np.argsort(bk, kind='stable')
    bk = bk[o]; f = f[o]
    cnt = np.bincount(bk, minlength=B); start = np.concatenate([[0], np.cumsum(cnt)])[:B]
    ng = (B + G - 1) // G
    pd = np.concatenate([start[::G], [n]]).astype('<i4')
    rel = start - np.repeat(start[::G], G)[:B]
    rb = max(1, int(rel.max()).bit_length())
    rec = fp + sum(w for _, w, _ in fields)
    assert rec <= 57, rec
    val = f.copy(); sh = fp
    for nm, w, codes in fields:
        c = np.asarray(codes, np.int64)[o]
        assert c.min() >= 0 and c.max() < (1 << w), (name, nm, c.min(), c.max())
        val |= c.astype(np.uint64) << np.uint64(sh); sh += w
    pd.tofile(os.path.join(d, name + '.pd'))
    open(os.path.join(d, name + '.pr'), 'wb').write(_packbits(rel, rb, B))
    open(os.path.join(d, name + '.pe'), 'wb').write(_packbits(val, rec, n))
    spec = '%d,%d,%d,%d,%d,%s' % (B, n, fp, rb, rec, ';'.join('%s:%d' % (nm, w) for nm, w, _ in fields))
    return spec
