"""nks.py: reference forced scorer over exported model (exact semantics the app's NkScore implements). score(rd, target) -> float or None."""
import struct, numpy as np, json, re, sys, unicodedata, math
sys.path.insert(0, '/workspace/work/nk-dia/h1216/engine')
from num import parse as numparse
KATA = re.compile(r'^[ァ-ヺー]{2,}$'); KAN1 = re.compile(r'^[\u4e00-\u9fff々]$')
W = json.load(open('/workspace/work/nk-dia/h1216/engine/w4_1.json'))
L = 16
def rd_strtab(b, p):
    n = struct.unpack_from('<i', b, p)[0]; p += 4; off = np.frombuffer(b, np.int32, n + 1, p); p += 4 * (n + 1)
    blob = b[p:p + 2 * int(off[-1])].decode('utf-16-le'); p += 2 * int(off[-1])
    return [blob[off[i]:off[i + 1]] for i in range(n)], p
class LMf:
    def __init__(self, path):
        b = open(path, 'rb').read(); V, nb, nt = struct.unpack_from('<iii', b, 4); p = 16
        def take(dt, n):
            nonlocal p; a = np.frombuffer(b, dt, n, p); p += a.nbytes; return a
        self.QA = take(np.float32, 256).astype(np.float64); self.QB = take(np.float32, 256).astype(np.float64)
        self.p1 = take(np.float32, V).astype(np.float64); self.bow2 = take(np.float32, V).astype(np.float64); self.boff = take(np.int32, V + 1)
        bw = take(np.int32, nb).view(np.uint32); self.bq = take(np.uint8, nb); self.toff = take(np.int32, nb + 1); tw = take(np.int32, nt).view(np.uint32)
        self.bwk = (bw & 0xFFFFFF).astype(np.int32); self.bwq = (bw >> 24).astype(np.int32); self.twk = (tw & 0xFFFFFF).astype(np.int32); self.twq = (tw >> 24).astype(np.int32)
        self.cache = {}
    def _find(self, keys, lo, hi, x):
        i = lo + int(np.searchsorted(keys[lo:hi], x))
        return i if i < hi and keys[i] == x else -1
    def logp(self, u, v, w, unk=False):
        k = (u, v, w)
        r = self.cache.get(k)
        if r is not None: return r
        p1 = 1.0 if (unk and w == 2) else float(self.p1[w])
        i = self._find(self.bwk, int(self.boff[v]), int(self.boff[v + 1]), w)
        a2 = self.QA[self.bwq[i]] if i >= 0 else 0.0
        p2 = a2 + float(self.bow2[v]) * p1
        c = self._find(self.bwk, int(self.boff[u]), int(self.boff[u + 1]), v)
        if c >= 0:
            bw3 = self.QB[self.bq[c]]; t = self._find(self.twk, int(self.toff[c]), int(self.toff[c + 1]), w); a3 = self.QA[self.twq[t]] if t >= 0 else 0.0
        else: bw3, a3 = 1.0, 0.0
        r = math.log(max(a3 + bw3 * p2, 1e-300)); self.cache[k] = r; return r
class Lex:
    def __init__(self, path):
        b = open(path, 'rb').read(); self.V, self.K, self.NUM, ne = struct.unpack_from('<iiii', b, 4); p = 20
        self.surf, p = rd_strtab(b, p); rds, p = rd_strtab(b, p); roff = np.frombuffer(b, np.int32, len(rds) + 1, p); p += roff.nbytes
        def take(dt, n):
            nonlocal p; a = np.frombuffer(b, dt, n, p); p += a.nbytes; return a
        wid = take(np.int32, ne); lid = take(np.int16, ne); rid = take(np.int16, ne); mc = take(np.int32, ne); al = take(np.int8, ne)
        self.ucls = take(np.int32, self.V); self.pwc = take(np.float32, self.V).astype(np.float64); bys, p = rd_strtab(b, p)
        self.RL = {r: [(int(wid[k]), int(lid[k]), int(rid[k]), int(mc[k]), int(al[k])) for k in range(roff[i], roff[i + 1])] for i, r in enumerate(rds)}
        self.bys = set(bys)
def load_mz(lex, path='/workspace/work/nk-dia/h1118/t5/sysdict.tsv'):
    MZ = {}
    for l in open(path, encoding='utf-8'):
        f = l.rstrip('\n').split('\t')
        if len(f) < 5 or not f[2].isdigit(): continue
        k = (f[0], f[1]); c = int(f[4])
        if k not in MZ or c < MZ[k][2]: MZ[k] = (int(f[2]), int(f[3]), c)
    out = {}
    for (r, s), (a, b, c) in MZ.items():
        if s in lex.bys: continue
        out.setdefault(r, []).append((s, a, b, c))
    return out
_conn = None
def conn():
    global _conn
    if _conn is None: _conn = np.frombuffer(open('/workspace/work/nk-dia/h1216/engine/mz/connectionId.dat', 'rb').read(), dtype='>i2').astype(np.int64).reshape(2672, 2672)
    return _conn
def z(s):
    s = unicodedata.normalize('NFKC', s)
    return s.replace('?', '？').replace('!', '！').replace(',', '、').replace('~', '〜').replace('(', '（').replace(')', '）')
class Scorer:
    def __init__(self, d='model', mz=None):
        self.lex = Lex(d + '/lex.bin'); self.lm = LMf(d + '/o2c.lm'); self.lm2 = LMf(d + '/cc.lm'); self.lmc = LMf(d + '/cls.lm')
        self.MZ = mz if mz is not None else load_mz(self.lex); self.C = conn()
    def edges(self, rd):
        """per start i: list of (j, wid, surf, lid, rid, static_score, cls, pw)"""
        n = len(rd); E = [[] for _ in range(n)]; lx = self.lex; K = lx.K
        for i in range(n):
            for j in range(i + 1, min(n, i + L) + 1):
                r = rd[i:j]
                for wid, a, b, c, al in lx.RL.get(r, ()):
                    s = lx.surf[wid]
                    st = (W[3] * (c / 1000) if c >= 0 else W[4]) + W[7] + (W[8] if KATA.match(s) else 0) + (W[9] if KAN1.match(s) else 0) + W[12] * al
                    E[i].append((j, wid, s, a, b, st, int(lx.ucls[wid]), float(lx.pwc[wid])))
                for s, a, b, c in self.MZ.get(r, ()):
                    st = W[1] + W[2] * (c / 1000) + W[7] + (W[8] if KATA.match(s) else 0) + (W[9] if KAN1.match(s) else 0)
                    E[i].append((j, 2, s, a, b, st, K + a if a >= 0 else K + 2672, 0.0))
            for j, val, nt in sorted(set(numparse(rd, i))):
                if j - i <= L: E[i].append((j, lx.NUM, str(val), -1, -1, W[4] + W[7] + W[13], int(lx.ucls[lx.NUM]), float(lx.pwc[lx.NUM])))
            if not any(e[0] == i + 1 for e in E[i]):
                E[i].append((i + 1, 2, rd[i], -1, -1, W[1] + W[4] + W[7] + W[10], K + 2672, 0.0))
        return E
    def score(self, rd, target, E=None):
        if E is None: E = self.edges(rd)
        n = len(rd); K = self.lex.K; BC = K + 2673; T = len(target)
        H = [dict() for _ in range(n + 1)]; H[0][(0, 0, 0, -1, BC, BC)] = 0.0
        for i in range(n):
            for (tp, u, v, rid, c1, c2), sc in H[i].items():
                for (j, wid, s, a, b, st, cw, pw) in E[i]:
                    if not target.startswith(s, tp): continue
                    unk = True
                    t = sc + st + W[0] * self.lm.logp(u, v, wid, True) + W[11] * self.lm2.logp(u, v, wid, True) + W[14] * (self.lmc.logp(c1, c2, cw) + pw)
                    if rid >= 0 and a >= 0: t += W[5] * (self.C[rid, a] / 1000.0)
                    else: t += W[6]
                    key = (tp + len(s), v, wid, b, c2, cw); o = H[j].get(key)
                    if o is None or t > o: H[j][key] = t
        best = None
        for (tp, u, v, rid, c1, c2), sc in H[n].items():
            if tp != T: continue
            t = sc + W[0] * self.lm.logp(u, v, 1, True) + W[11] * self.lm2.logp(u, v, 1, True) + W[14] * self.lmc.logp(c1, c2, K + 2674)
            if best is None or t > best: best = t
        return best
