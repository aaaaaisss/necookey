"""build.py : 数え（kept/）から端末形式の LM 表（ARPA 後退: lp・bw）を作る部品。
平滑化は Witten-Bell 型の補間: p(w|h) = (c(hw) + β·N(h)·p_low(w|h')) / (c(h) + β·N(h))、
N(h) = 数えの下限（CMIN）以上で現れた続きの種類数 + 1、後退の重み bw(h) = log(β·N(h)/(c(h)+β·N(h)))。
削った n-gram は bw(h)·p_low に落ちる（見ていない語の確率は正確、削った語は少し低めになる）。
混合: 口語 = α·c(なんJ) + c(その他)（領域ごとの数え、α は held で選ぶ）。"""
import os, glob, math, numpy as np
H = '/workspace/work/h57'; K = '/workspace/work/h57/kept'
P = np.uint64(0x9E3779B97F4A7C15)

def ranges(name, k):
    return sorted(glob.glob(f'{K}/{name}k{k}r*.npz'))

def load_order(corp, kind, k, cut, alpha=1.0, need_ctx=True):
    """corp: 'G' か 'C'（A,B を α で混ぜる）。cut 以上の項目: keys（昇順）, c（float）, suf, ctx。"""
    names = ['G'] if corp == 'G' else ['A', 'B']
    out = {c: [] for c in ('keys', 'c', 'suf', 'ctx')}
    for r in range(32):
        parts = []
        for nm in names:
            f = f'{K}/{nm}{kind}k{k}r{r:02d}.npz'
            z = dict(np.load(f))
            w = alpha if nm == 'A' else 1.0
            parts.append((z['keys'], z['cnt'].astype(np.float64) * w, z['suf'], z['ctx']))
        if len(parts) == 1:
            kk, cc, sf, cx = parts[0]
        else:
            kk = np.concatenate([p[0] for p in parts]); o = np.argsort(kk, kind='stable'); kk = kk[o]
            cc = np.concatenate([p[1] for p in parts])[o]; sf = np.concatenate([p[2] for p in parts])[o]; cx = np.concatenate([p[3] for p in parts])[o]
            b = np.concatenate([[True], kk[1:] != kk[:-1]]) if len(kk) else np.zeros(0, bool); fi = np.nonzero(b)[0]
            cc = np.add.reduceat(cc, fi) if len(fi) else cc; kk, sf, cx = kk[fi], sf[fi], cx[fi]
        m = cc >= cut
        out['keys'].append(kk[m]); out['c'].append(cc[m]); out['suf'].append(sf[m]); out['ctx'].append(cx[m])
    return {c: np.concatenate(v) for c, v in out.items()}

def nvar(corp, kind, k, ctxkeys, alpha=1.0):
    """次数 k の（下限 CMIN の）項目の ctx ごとの種類数を、ctxkeys（次数 k-1 の残す項目、昇順）について数える。"""
    n = np.zeros(len(ctxkeys), np.float64)
    names = ['G'] if corp == 'G' else ['A', 'B']
    seen = None
    for r in range(32):
        cx = []; ks = []
        for nm in names:
            z = np.load(f'{K}/{nm}{kind}k{k}r{r:02d}.npz')
            ks.append(z['keys']); cx.append(z['ctx'])
        kk = np.concatenate(ks); cx = np.concatenate(cx)
        if len(names) > 1:
            kk, fi = np.unique(kk, return_index=True); cx = cx[fi]
        i = np.searchsorted(ctxkeys, cx); i = np.minimum(i, len(ctxkeys) - 1)
        ok = ctxkeys[i] == cx
        n += np.bincount(i[ok], minlength=len(ctxkeys))
    return n

def build_lm(corp, kind, Kmax, cuts, beta, alpha=1.0, nv_scale=1.0, log=print):
    """→ tabs[k] = dict(keys, lp, bw|None, cnt)、unk。cuts[k-1] は次数 k の下限（非減少であること）。"""
    T = []
    for k in range(1, Kmax + 1):
        d = load_order(corp, kind, k, cuts[k - 1], alpha)
        if k == 1:
            N = d['c'][d['keys'] != 0].sum()
            d['lp'] = np.log(np.maximum(d['c'], 1e-9) / N); unk = math.log(0.5 / N)
        else:
            pv = T[-1]
            i = np.minimum(np.searchsorted(pv['keys'], d['ctx']), len(pv['keys']) - 1); okc = pv['keys'][i] == d['ctx']
            j = np.minimum(np.searchsorted(pv['keys'], d['suf']), len(pv['keys']) - 1); oks = pv['keys'][j] == d['suf']
            ch = np.where(okc, pv['c'][i], d['c']); nh = np.where(okc, pv['nv'][i], 1.0)
            pl = np.where(oks, np.exp(pv['lp'][j]), math.exp(unk))
            lam = beta * nh
            d['lp'] = np.log((d['c'] + lam * pl) / (ch + lam))
            log('  k%d entries %d ctx-miss %d suf-miss %d' % (k, len(d['keys']), int((~okc).sum()), int((~oks).sum())))
        if k < Kmax:
            d['nv'] = nvar(corp, kind, k + 1, d['keys'], alpha) * nv_scale + 1.0
            d['bw'] = np.log(beta * d['nv'] / (d['c'] + beta * d['nv']))
        else:
            d['nv'] = None; d['bw'] = None
        T.append(d)
    return T, unk

def lookup(tab, keys):
    i = np.minimum(np.searchsorted(tab['keys'], keys), len(tab['keys']) - 1)
    return np.where(tab['keys'][i] == keys, i, -1)

def score_stream(T, unk, x, kind, cap):
    """端末の lm() と同じ後退で、行頭 0 区切りの id 列 x の各位置の log p（予測するのは 0 以外の位置。文字は行頭の次から）。
    返り値: 合計 log p と予測数。"""
    x = x.astype(np.uint64); n = len(x); Kx = len(T)
    z = x == 0; cz = np.concatenate([[0], np.cumsum(z)]); j = np.arange(n)
    found = []; prev = None
    with np.errstate(over='ignore'):
        for k in range(1, Kx + 1):
            if k == 1: fk = x.copy(); lo = j
            else: fk = np.zeros(n, np.uint64); fk[1:] = prev[:-1] * P + x[1:]; lo = j - k + 1
            if kind == 'c': valid = (lo >= 0) & ((cz[j + 1] - cz[np.maximum(lo, 0)]) == 0)
            else: valid = (lo >= 0) & ((cz[j + 1] - cz[np.maximum(lo + 1, 0)]) == 0)
            f = np.where(valid, lookup(T[k - 1], fk), -1); found.append(f); prev = fk
    tgt = ~z
    if kind == 'c':
        tgt &= np.concatenate([[False], ~z[:-1]])  # 行の最初の文字は予測しない（文脈なし）
    kj = np.minimum(cap, np.minimum(j - (np.maximum.accumulate(np.where(z, j, 0))) + (0 if kind == 'w' else 0), cap))
    # 行頭からの距離で使える最大次数（語: 行頭 0 を含めて j-start+1、文字: j-start）
    st = np.maximum.accumulate(np.where(z, j, 0))
    kj = np.minimum(cap, (j - st + 1) if kind == 'w' else (j - st))
    m = np.zeros(n, np.int64)
    for k in range(Kx, 0, -1):
        m = np.where((m == 0) & (k <= kj) & (found[k - 1] >= 0), k, m)
    v = np.full(n, unk)
    for k in range(1, Kx + 1):
        sel = m == k; v[sel] = T[k - 1]['lp'][found[k - 1][sel]]
    for k in range(1, Kx):
        fprev = np.concatenate([[-1], found[k - 1][:-1]])
        add = (k >= np.maximum(m, 1)) & (k < kj) & (fprev >= 0)
        if T[k - 1]['bw'] is not None:
            v[add] += T[k - 1]['bw'][fprev[add]]
    v = v[tgt]
    return float(v.sum()), int(tgt.sum())
