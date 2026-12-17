"""export.py OUTDIR: pruned + 8-bit quantized trigram LMs (o2c tri>=2, cc tri>=3, cls tri>=3; bi>=2), lexicon -> binary (little endian) for app NkScore.
LM file (.lm): 'NKL1' V nb nt | f32 qa[256] f32 qb[256] (dequant: a = qa[q], bow3 = qb[q]) | f32 p1[V] f32 bow2[V] i32 boff[V+1] i32 bw[nb] (w | q<<24) u8 bq[nb] i32 toff[nb+1] i32 tw[nt]"""
import sys, os, struct, pickle, numpy as np, json
EN = '/workspace/work/nk-dia/h1216/engine'; OUT = sys.argv[1]; os.makedirs(OUT, exist_ok=True)
B = 1 << 20
AMIN = -16.0
QA = np.array([0.0] + list(np.exp(np.linspace(AMIN, 0, 255))), np.float32)   # q=0 -> 0 (unused), q 1..255 log-uniform
def qa(a):
    la = np.log(np.maximum(a, 1e-30)); q = np.rint((la - AMIN) / (-AMIN) * 254).astype(np.int64) + 1
    return np.clip(q, 1, 255)
def export(src, dst, tri_min, bi_min=2):
    z = np.load(EN + '/' + src); uni = z['uni'].astype(np.float64); bu, bc = z['bu'], z['bc'].astype(np.float64); tu, tc = z['tu'], z['tc'].astype(np.float64); V = len(uni)
    def disc(c):
        n1 = (c == 1).sum(); n2 = (c == 2).sum(); return n1 / (n1 + 2 * n2)
    D2, D3 = disc(bc), disc(tc)
    w2 = bu % B; cont = np.bincount(w2, minlength=V).astype(np.float64); cont[0] = 0; p1 = (cont + 0.5) / (cont.sum() + 0.5 * V); p1[0] = 0
    v2 = bu // B; cs = np.bincount(v2, weights=bc, minlength=V); cn = np.bincount(v2, minlength=V).astype(np.float64)
    bow2 = np.where(cs > 0, D2 * cn / np.maximum(cs, 1), 1.0)
    keep = bc >= bi_min; bk = bu[keep]; ba = np.maximum(bc[keep] - D2, 0) / cs[v2[keep]]
    o = np.argsort(bk, kind='stable'); bk = bk[o]; ba = ba[o]
    c3 = tu // B; uc3, inv = np.unique(c3, return_inverse=True); cs3 = np.bincount(inv, weights=tc); cn3 = np.bincount(inv).astype(np.float64); bow3c = D3 * cn3 / cs3
    tk = tu[tc >= tri_min]; ta = (np.maximum(tc - D3, 0) / cs3[inv])[tc >= tri_min]; o = np.argsort(tk, kind='stable'); tk = tk[o]; ta = ta[o]
    # bow3 per kept bigram (ctx = bigram key u*B+v)
    i = np.searchsorted(uc3, bk); i = np.minimum(i, len(uc3) - 1); hit = uc3[i] == bk
    bow3 = np.where(hit, bow3c[i], 1.0)
    QB = np.array(list(np.exp(np.linspace(-12, 0, 255))) + [1.0], np.float32)   # q 0..254 log-uniform, 255 = 1.0 exactly
    lb = np.log(np.maximum(bow3, 1e-30)); bq = np.where(bow3 >= 1.0, 255, np.clip(np.rint((lb + 12) / 12 * 254), 0, 254)).astype(np.uint8)
    # trigram contexts must be kept bigrams
    tctx = tk // B; j = np.searchsorted(bk, tctx); j = np.minimum(j, len(bk) - 1); ok = bk[j] == tctx; tk, ta, j = tk[ok], ta[ok], j[ok]
    toff = np.zeros(len(bk) + 1, np.int64); np.add.at(toff, j + 1, 1); toff = np.cumsum(toff)
    boff = np.zeros(V + 1, np.int64); np.add.at(boff, (bk // B) + 1, 1); boff = np.cumsum(boff)
    bw = (bk % B) | (qa(ba) << 24); tw = (tk % B) | (qa(ta) << 24)
    with open(OUT + '/' + dst, 'wb') as f:
        f.write(b'NKL1' + struct.pack('<iii', V, len(bk), len(tk)))
        f.write(QA.tobytes()); f.write(QB.tobytes())
        for a, t in [(p1, np.float32), (bow2, np.float32), (boff, np.int32), (bw.astype(np.uint32).view(np.int32), np.int32), (bq, np.uint8), (toff, np.int32), (tw.astype(np.uint32).view(np.int32), np.int32)]:
            f.write(np.asarray(a).astype(t).tobytes())
    print(dst, V, len(bk), len(tk), os.path.getsize(OUT + '/' + dst))
def u16(s): return s.encode('utf-16-le')
def strtab(strs):
    """i32 n | i32 off[n+1] (char offsets) | utf16 chars"""
    off = [0]; blob = bytearray()
    for s in strs: b = u16(s); blob += b; off.append(off[-1] + len(b) // 2)
    return struct.pack('<i', len(strs)) + np.array(off, np.int32).tobytes() + bytes(blob)
def key(s): return s.encode('utf-16-be')
if __name__ == '__main__':
    V, RL, MZ = pickle.load(open(EN + '/lex3.pkl', 'rb'))
    ucls = np.load(EN + '/ucls.npy'); pwc = np.load(EN + '/pwc.npy'); K = int(np.load(EN + '/cls.npy').max()) + 1
    surf = [u.split('\x1f')[0] if i >= 3 else '' for i, u in enumerate(V)]
    NUM = V.index('<NUM>\x1f<NUM>')
    # lexicon: readings sorted (utf16 order), entries
    rds = sorted(RL, key=key); ent = []; roff = [0]
    for r in rds:
        for wid, a, b, c, al in RL[r]: ent.append((wid, a, b, c, al))
        roff.append(len(ent))
    E = np.array(ent, np.int64)
    bys = sorted({surf[i] for i in range(3, len(V)) if i != NUM}, key=key)
    with open(OUT + '/lex.bin', 'wb') as f:
        f.write(b'NKX1' + struct.pack('<iiii', len(V), K, NUM, len(ent)))
        f.write(strtab(surf)); f.write(strtab(rds)); f.write(np.array(roff, np.int32).tobytes())
        f.write(E[:, 0].astype(np.int32).tobytes()); f.write(E[:, 1].astype(np.int16).tobytes()); f.write(E[:, 2].astype(np.int16).tobytes())
        f.write(E[:, 3].astype(np.int32).tobytes()); f.write(E[:, 4].astype(np.int8).tobytes())
        f.write(ucls.astype(np.int32).tobytes()); f.write(pwc.astype(np.float32).tobytes()); f.write(strtab(bys))
    print('lex', len(V), len(rds), len(ent), len(bys), os.path.getsize(OUT + '/lex.bin'))
    export('ng_o2c.npz', 'o2c.lm', 2); export('ng_cc.npz', 'cc.lm', 3); export('ng_cls.npz', 'cls.lm', 3)
