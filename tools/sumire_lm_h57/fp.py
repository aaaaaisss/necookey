#!/usr/bin/env python3
"""fp.py CORPUS PIECE : 格フレーム（fr）と内容語の共起対（pr）を数える。端末の SumireLmTyped.frame / spmi と同じ鍵。
語の cls・内容語かどうかは vocab/words.tsv（端末の vf と同じ）。行（0 区切り）をまたがない。
共起対は同じ行の内容語で、内容語の並びで 10 語以内（距離 1..10）。
出力は count.py の passA と同じ形（cnt/{CORPUS}fr/…k1.*.npy, cnt/{CORPUS}pr/…）→ count.py B CORPUS fr 1 で併合。"""
import sys, os, re, numpy as np
sys.path.insert(0, '/workspace/work/h57')
import count, nk
H = '/workspace/work/h57'
P = np.uint64(nk.P); C1 = np.uint64(nk.C1); MULT = np.uint64(nk.MULT)
corpus, piece = sys.argv[1], sys.argv[2]
for kd in ('fr', 'pr'): os.makedirs(f'{H}/cnt/{corpus}{kd}', exist_ok=True)
if os.path.exists(f'{H}/cnt/{corpus}pr/p{piece}.done'): print('skip'); sys.exit()
W = [l.rstrip('\n').split('\t') for l in open(H + '/vocab/words.tsv', encoding='utf-8')]
V = max(int(w[1]) for w in W) + 1
cls = np.zeros(V, np.int8); cont = np.zeros(V, bool); casep = np.zeros(V, bool); NO = -1
for w, i, c, _ in W:
    i = int(i); c = int(c); cls[i] = c
    cont[i] = c in (1, 3, 4) and nk.CONT.search(w) is not None and nk.NUM.match(w) is None
    if w in nk.CASEP: casep[i] = True
    if w == 'の': NO = i
XX = count.stream(corpus, 'w', piece)
starts = np.nonzero(XX == 0)[0]; cuts = [0]
while cuts[-1] + count.SUB < len(XX):
    q = np.searchsorted(starts, cuts[-1] + count.SUB); cuts.append(int(starts[q - 1]))
cuts.append(len(XX))
for sub in range(len(cuts) - 1):
    X = XX[cuts[sub]:cuts[sub + 1]]
    xi = X.astype(np.int64); n = len(xi); cl = cls[xi]; z = xi == 0
    cz = np.concatenate([[0], np.cumsum(z)])
    def mixk(t, a, b, c):
        with np.errstate(over='ignore'):
            x = ((np.uint64(t) * P + a) * P + b) * P + c
            x ^= x >> np.uint64(31); x *= C1; x ^= x >> np.uint64(29)
        return x
    def first_after(cond, i, lo, hi):
        """i の各位置について i+lo..i+hi で最初に cond を満たす位置（行をまたがない）、無ければ -1。"""
        j = np.full(len(i), -1, np.int64)
        for d in range(hi, lo - 1, -1):
            q = i + d; ok = q < n
            qq = np.minimum(q, n - 1)
            ok &= cond[qq] & ((cz[qq + 1] - cz[i + 1]) == 0)
            j = np.where(ok, qq, j)
        return j
    keys = []
    i = np.arange(n - 1)
    s1 = np.nonzero((cl[:-1] == 1) & (cl[1:] == 2) & casep[xi[1:]])[0]
    isP = (cl == 3) | (cl == 4)
    j = first_after(isP, s1, 2, 5); m = j >= 0
    keys.append(mixk(1, X[s1[m]], X[s1[m] + 1], X[j[m]]))
    s2 = np.nonzero((cl[:-1] == 1) & (xi[1:] == NO))[0]
    j = first_after(cl == 1, s2, 2, 3); m = j >= 0
    keys.append(mixk(2, X[s2[m]], X[s2[m] + 1], X[j[m]]))
    s3 = np.nonzero((cl == 4) | (cl == 5))[0]; s3 = s3[s3 < n - 1]
    j = first_after(isP, s3, 1, 3); m = j >= 0
    keys.append(mixk(3, X[s3[m]], np.uint64(0), X[j[m]]))
    def save(kd, k):
        k = np.sort(k); b = np.concatenate([[True], k[1:] != k[:-1]]) if len(k) else np.zeros(0, bool); fi = np.nonzero(b)[0]
        cnt = np.diff(np.concatenate([fi, [len(k)]])).astype(np.uint32); zz = np.zeros(len(fi), np.uint64)
        for c, v in (('keys', k[fi]), ('cnt', cnt), ('suf', zz), ('ctx', zz)): np.save(f'{H}/cnt/{corpus}{kd}/p{piece}s{sub}k1.{c}.npy', v)
        return len(k), len(fi)
    a = save('fr', np.concatenate(keys)); del keys
    # 共起対
    cp = np.nonzero(cont[xi])[0]; ca = X[cp]; line = cz[cp + 1]
    pk = []
    with np.errstate(over='ignore'):
        for d in range(1, 11):
            u = ca[:-d]; v = ca[d:]; ok = (line[:-d] == line[d:]) & (u != v)
            lo = np.minimum(u[ok], v[ok]); hi = np.maximum(u[ok], v[ok])
            pk.append(((lo << np.uint64(23)) | hi) * MULT)
    b = save('pr', np.concatenate(pk))

open(f'{H}/cnt/{corpus}fr/p{piece}.done', 'w').write('ok'); open(f'{H}/cnt/{corpus}pr/p{piece}.done', 'w').write('ok')
print(corpus, piece, 'frames', a, 'pairs', b, flush=True)
