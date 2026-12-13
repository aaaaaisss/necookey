"""verify.py DUMPDIR N : h56 の v3 特徴を Python で再計算して .fall と比べる（文脈なしの集合で）。"""
import sys, struct, time, numpy as np
sys.path.insert(0, '/workspace/work/h57')
import nk

def read_psc(fn):
    d = {}
    for l in open(fn, encoding='utf-8'):
        f = l.rstrip('\n').split('\t')
        if len(f) < 8: f += [''] * (8 - len(f))
        d.setdefault(f[0], []).append((int(f[1]), int(f[2]), f[3], int(f[4]), f[6], f[7]))
    return d

def read_fall(fn, keys, maxn):
    out = []
    with open(fn, 'rb') as fh:
        while len(out) < maxn:
            h = fh.read(2)
            if len(h) < 2: break
            L = struct.unpack('>H', h)[0]; i = fh.read(L).decode('utf-8')
            n, K = struct.unpack('>ii', fh.read(8))
            a = np.frombuffer(fh.read(4 * n * K), dtype='>f4').reshape(n, K)
            out.append((i, a))
    return out

if __name__ == '__main__':
    D = sys.argv[1]; N = int(sys.argv[2])
    keys = open(D + '/cands.tsv.fall.keys', encoding='utf-8').read().split()
    psc = read_psc(D + '/cands.tsv.psc'); fall = read_fall(D + '/cands.tsv.fall', keys, N)
    T = nk.Typed('/workspace/work/ime/slm_h56')
    sents = []
    for i, a in fall:
        rows = sorted(psc[i], key=lambda r: r[0])
        sents.append(('', [(r[2], r[3], r[0], r[4].split('|') if r[4] else [], r[5].split('|') if r[5] else []) for r in rows]))
    t0 = time.time(); F = T.features(sents); dt = time.time() - t0
    bad = {}; tot = 0
    for (i, a), fs in zip(fall, F):
        for ci, f in enumerate(fs):
            for k, v in f.items():
                if k not in keys: continue
                ref = float(a[ci, keys.index(k)]); tot += 1
                if abs(ref - v) > 1e-3 * max(1, abs(ref)):
                    bad.setdefault(k, []).append((i, ci, ref, v))
    print('sents', len(sents), 'cands', sum(len(s[1]) for s in sents), 'sec %.1f' % dt, 'checked', tot)
    for k, l in sorted(bad.items()): print(k, len(l), l[:3])
