"""nk.py: SUMIRE-LM 表（packed1 の PTable / typed1）の Python 版。Kotlin の SumireLmTyped / SumireLmReranker と同じ計算。
- 64bit の鍵は Python int（0..2^64-1）で扱う。表引きはまとめて numpy（find_batch）。
- Typed.features(sents) : sents = [(context, [Cand...])]、Cand = (surface, cost, rank, tokens[list], readings[list])
  → 各文の候補ごとの特徴量 dict のリスト。表引きは「足りない鍵を集めて一括で引く」を繰り返す（依存: vf → id → n-gram 等）。
"""
import os, math, unicodedata, re
import numpy as np

M64 = (1 << 64) - 1
P = 0x9E3779B97F4A7C15            # -7046029254386353131
C1 = 0xBF58476D1CE4E5B9           # -4658895280553007687
C2 = 0x94D049BB133111EB           # -7723592293110705685
MULT = 0xD6E8FEB86659FD93         # -2960836687051489901
FNV0 = 0xCBF29CE484222325         # -3750763034362895579
FNVP = 1099511628211

def splitmix(h):
    x = (h + P) & M64
    x = ((x ^ (x >> 30)) * C1) & M64
    x = ((x ^ (x >> 27)) * C2) & M64
    return x ^ (x >> 31)

def utf16(s):
    b = s.encode('utf-16-le')
    return [b[i] | (b[i + 1] << 8) for i in range(0, len(b), 2)]

def strhash(s):
    h = FNV0
    for c in utf16(s):
        h = ((h ^ c) * FNVP) & M64
    return splitmix(h)

def fold(ids):
    h = ids[0] & M64
    for x in ids[1:]:
        h = (h * P + x) & M64
    return h

def mixk(t, a, b, c):
    x = ((((t * P + a) & M64) * P + b) & M64) * P + c
    x &= M64
    x ^= x >> 31; x = (x * C1) & M64; x ^= x >> 29
    return x

def prkey(a, b):
    return ((((min(a, b) << 23) | max(a, b)) & M64) * MULT) & M64

# numpy 版（uint64 の折り返し演算）
def np_splitmix(h):
    with np.errstate(over='ignore'):
        x = h + np.uint64(P)
        x = (x ^ (x >> np.uint64(30))) * np.uint64(C1)
        x = (x ^ (x >> np.uint64(27))) * np.uint64(C2)
        return x ^ (x >> np.uint64(31))


class PTable:
    """packed1 の表（meta の tab.NAME = 'B,n,fp,rb,rec,欄:幅;...'）。"""
    def __init__(self, d, name, spec, g=64):
        f = spec.split(',')
        self.B, self.n, self.fp, self.rb, self.rec = int(f[0]), int(f[1]), int(f[2]), int(f[3]), int(f[4])
        self.off, self.wid = {}, {}
        o = self.fp
        if len(f) > 5 and f[5]:
            for fl in f[5].split(';'):
                k, w = fl.split(':'); self.off[k] = o; self.wid[k] = int(w); o += int(w)
        assert o == self.rec
        self.g = g
        self.pd = np.fromfile(os.path.join(d, name + '.pd'), dtype='<i4')
        self.pr = np.fromfile(os.path.join(d, name + '.pr'), dtype=np.uint8)
        self.pe = np.fromfile(os.path.join(d, name + '.pe'), dtype=np.uint8)
        self.name = name

    @staticmethod
    def _bits(buf, pos, w):
        pos = pos.astype(np.int64)
        by = pos >> 3; sh = (pos & 7).astype(np.uint64)
        v = np.zeros(len(pos), np.uint64)
        for t in range(8):
            v |= buf[by + t].astype(np.uint64) << np.uint64(8 * t)
        return ((v >> sh) & np.uint64((1 << w) - 1)).astype(np.int64)

    def _start(self, bk):
        return self.pd[bk // self.g].astype(np.int64) + self._bits(self.pr, bk * self.rb, self.rb)

    def find_batch(self, keys):
        keys = np.asarray(keys, dtype=np.uint64)
        out = np.full(len(keys), -1, np.int64)
        if self.B == 0 or self.n == 0 or len(keys) == 0: return out
        m = np_splitmix(keys)
        bk = (((m >> np.uint64(32)) * np.uint64(self.B)) >> np.uint64(32)).astype(np.int64)
        f = (m & np.uint64((1 << self.fp) - 1)).astype(np.int64)
        s = self._start(bk)
        nb = bk + 1
        e = np.where(nb < self.B, self._start(np.minimum(nb, self.B - 1)), self.n)
        cur = s.copy(); todo = np.arange(len(keys))
        while len(todo):
            act = cur[todo] < e[todo]
            todo = todo[act]
            if not len(todo): break
            fp = self._bits(self.pe, cur[todo] * self.rec, self.fp)
            hit = fp == f[todo]
            out[todo[hit]] = cur[todo[hit]]
            todo = todo[~hit]; cur[todo] += 1
        return out

    def field(self, name, idx):
        idx = np.asarray(idx, dtype=np.int64)
        return self._bits(self.pe, idx * self.rec + self.off[name], self.wid[name])


def read_kv(fn):
    d = {}
    for l in open(fn, encoding='utf-8'):
        if '\t' in l:
            a, b = l.rstrip('\n').split('\t', 1); d[a] = b
    return d


NUM = re.compile(r'^[0-9〇一二三四五六七八九十百千万億]+$')
CONT = re.compile(r'[一-龠々ァ-ヺ]')
CASEP = {"が", "を", "に", "で", "と", "へ", "から", "より", "まで", "は", "も"}

def nfkc(s): return unicodedata.normalize('NFKC', s)

def charcls(c):
    if 'ァ' <= c <= 'ヺ' or c == 'ー': return 1
    if 'A' <= c <= 'Z' or 'a' <= c <= 'z': return 2
    if '0' <= c <= '9': return 3
    if '一' <= c <= '龠' or c == '々': return 4
    return 5

def ishira(s): return len(s) > 0 and all('ぁ' <= c <= 'ゖ' for c in s)


class Lazy(Exception):
    pass


class Typed:
    """typed1 表（sub ブロックは扱わない: 新しい表は v2 を使わない。h56 の確認では v2.* は比較しない）。"""
    def __init__(self, d):
        self.d = d
        self.meta = read_kv(os.path.join(d, 'meta.tsv'))
        g = int(self.meta.get('G', 64))
        self.tabs = {k[4:]: PTable(d, k[4:], v, g) for k, v in self.meta.items() if k.startswith('tab.')}
        self.cb = {k: np.array([float(x) for x in v.split(',')]) for k, v in read_kv(os.path.join(d, 'cb.tsv')).items()}
        self.blocks = []
        for l in open(os.path.join(d, 'feats.tsv'), encoding='utf-8'):
            if not l.strip() or l.startswith('#'): continue
            f = l.rstrip('\n').split('\t'); b = {'type': f[0]}
            for kv in f[1:]:
                k, v = kv.split('=', 1); b[k] = v
            self.blocks.append(b)
        self.maxlex = int(self.meta.get('maxlex', 12)); self.unkcost = float(self.meta.get('unk_cost', 20.0))
        self.cache = {t: {} for t in self.tabs}   # 表 → {鍵: 項目番号}
        self.fcache = {}                           # (表, 欄, 項目) → 値（符号表を引いた後）
        self.miss = {t: set() for t in self.tabs}
        self.hcache = {}

    # ---- 表引き（足りなければ Lazy） ----
    def find(self, t, k):
        c = self.cache[t]
        v = c.get(k)
        if v is None:
            self.miss[t].add(k); raise Lazy()
        return v

    def resolve(self):
        n = 0
        for t, ks in self.miss.items():
            if not ks: continue
            ks = list(ks); n += len(ks)
            idx = self.tabs[t].find_batch(np.array(ks, dtype=np.uint64))
            c = self.cache[t]
            for k, i in zip(ks, idx.tolist()): c[k] = i
            ks.clear(); self.miss[t] = set()
        return n

    def fld(self, t, name, i):
        k = (t, name, i)
        v = self.fcache.get(k)
        if v is None:
            code = int(self.tabs[t].field(name, [i])[0])
            v = self.cb[t + '.' + name][code] if (t + '.' + name) in self.cb else code
            self.fcache[k] = v
        return v

    def sh(self, s):
        v = self.hcache.get(s)
        if v is None: v = self.hcache[s] = strhash(s)
        return v

    # ---- Kotlin と同じ処理 ----
    def tok(self, s, r):
        i = self.find('vf', self.sh(s))
        if i >= 0: return (s, self.fld('vf', 'id', i), self.fld('vf', 'cls', i), r)
        return (s, 5 if not s else charcls(s[0]), 0, r)

    def viterbi(self, s):
        n = len(s)
        best = [1e18] * (n + 1); bp = [0] * (n + 1); best[0] = 0.0
        lazy = False
        for i in range(n):
            if best[i] >= 1e18: continue
            for ln_ in range(1, min(self.maxlex, n - i) + 1):
                try:
                    j = self.find('vf', self.sh(s[i:i + ln_]))
                except Lazy:
                    lazy = True; continue
                c = self.fld('vf', 'cost', j) if j >= 0 else 0
                if c > 0: cst = c / 128.0
                elif ln_ == 1: cst = self.unkcost
                else: continue
                if best[i] + cst < best[i + ln_]: best[i + ln_] = best[i] + cst; bp[i + ln_] = i
        if lazy: raise Lazy()
        out = []; j = n
        while j > 0: out.append(s[bp[j]:j]); j = bp[j]
        return out[::-1]

    def lp(self, t, i): return self.fld(t, 'lp', i)
    def bw(self, t, i): return self.fld(t, 'bw', i)
    def cnt(self, t, i): return self.fld(t, 'cnt', i)
    def ucount(self, idv, t):
        i = self.find(t, idv)
        return self.cnt(t, i) if i >= 0 else 0.0

    def lm(self, b, x, frm, f):
        tn = b['tables'].split(','); k0 = len(tn); caps = [int(c) for c in b['caps'].split(',')]
        unk = float(b['unk']); out = b['out']; n = len(x)
        found = [[-1] * n for _ in range(k0)]
        lazy = False
        for j in range(max(0, frm - 1), n):
            for k in range(1, min(k0, j + 1) + 1):
                h = fold(x[j - k + 1:j + 1])
                try: found[k - 1][j] = self.find(tn[k - 1], h)
                except Lazy: lazy = True
        if lazy: raise Lazy()
        acc = [0.0] * len(caps); hit = [0] * (k0 + 1); oov = 0
        for j in range(frm, n):
            for ci, cap in enumerate(caps):
                kj = min(cap, j + 1); m = 0
                for k in range(kj, 0, -1):
                    if found[k - 1][j] >= 0: m = k; break
                v = self.lp(tn[m - 1], found[m - 1][j]) if m > 0 else unk
                for k in range(max(m, 1), kj):
                    idv = found[k - 1][j - 1]
                    if idv >= 0: v += self.bw(tn[k - 1], idv)
                acc[ci] += v
                if ci == 0:
                    hit[m] += 1
                    if found[0][j] < 0: oov += 1
        for ci, cap in enumerate(caps): f['%s%d' % (out, cap)] = acc[ci]
        for k in range(1, k0 + 1): f['%s_hit%d' % (out, k)] = float(hit[k])
        f[out + '_oov'] = float(oov)

    def frame(self, b, seq, p0, f):
        t = b['table']; u = b['uni']; lnt = float(b['lognt']); out = b['out']
        n = len(seq); st = {'fn': 0, 'fh': 0, 'lc': 0.0, 'pm': 0.0}
        items = []
        def nxt(s0, maxd, ok):
            for dd in range(1, maxd + 1):
                j = s0 + dd
                if j < n and ok(j): return j
            return -1
        isP = lambda j: seq[j][2] == 3 or seq[j][2] == 4
        for i in range(n - 1):
            if seq[i][2] == 1 and seq[i + 1][2] == 2 and seq[i + 1][0] in CASEP:
                j = nxt(i + 1, 4, isP)
                if j >= p0: items.append((mixk(1, seq[i][1], seq[i + 1][1], seq[j][1]), seq[i][1], seq[j][1]))
            if seq[i][2] == 1 and seq[i + 1][0] == 'の':
                j = nxt(i + 1, 2, lambda q: seq[q][2] == 1)
                if j >= p0: items.append((mixk(2, seq[i][1], seq[i + 1][1], seq[j][1]), seq[i][1], seq[j][1]))
            if seq[i][2] == 4 or seq[i][2] == 5:
                j = nxt(i, 3, isP)
                if j >= p0: items.append((mixk(3, seq[i][1], 0, seq[j][1]), seq[i][1], seq[j][1]))
        lazy = False
        for k, a, c in items:
            for q in ((t, k), (u, a), (u, c)):
                try: self.find(*q)
                except Lazy: lazy = True
        if lazy: raise Lazy()
        fn = fh = 0; lc = pm = 0.0
        for k, a, c in items:
            i = self.find(t, k); x = self.cnt(t, i) if i >= 0 else 0.0
            fn += 1
            if x > 0: fh += 1
            lc += math.log1p(x); pm += math.log(x + 0.5) + lnt - math.log(self.ucount(a, u) + 1) - math.log(self.ucount(c, u) + 1)
        f[out + '_n'] = float(fn); f[out + '_hit'] = float(fh); f[out + '_lc'] = lc; f[out + '_pmi'] = pm

    @staticmethod
    def iscontent(t):
        return t[2] in (1, 3, 4) and t[1] >= 6 and CONT.search(t[0]) is not None and NUM.match(t[0]) is None

    def spmi(self, b, cand, ctx, common, f):
        t = b['table']; u = b['uni']; lnt = float(b['lognt']); out = b['out']
        cw = [x[1] for x in cand if self.iscontent(x)]
        al = sorted(set(cw + [x[1] for x in ctx if self.iscontent(x)]))
        todo = []
        for bw in sorted(set(cw)):
            if bw in common: continue
            todo.append((bw, [(a, prkey(a, bw)) for a in al if a != bw]))
        lazy = False
        for bw, lst in todo:
            for a, k in lst:
                for q in ((t, k), (u, a), (u, bw)):
                    try: self.find(*q)
                    except Lazy: lazy = True
        if lazy: raise Lazy()
        ss = 0.0; sm = 0.0; sn = 0
        for bw, lst in todo:
            best = -math.inf
            for a, k in lst:
                i = self.find(t, k)
                if i < 0: continue
                x = self.cnt(t, i)
                if x <= 0: continue
                best = max(best, math.log(x) + lnt - math.log(self.ucount(a, u) + 1) - math.log(self.ucount(bw, u) + 1) - math.log(15.0))
            if best > -math.inf: ss += best; sm = max(sm, best); sn += 1
        f[out + '_sum'] = ss; f[out + '_max'] = sm; f[out + '_n'] = float(sn)

    def rs(self, b, cand, f):
        t = b['table']; out = b['out']; s = 0.0; mn = 0.0; kana = 0; anyv = False
        lazy = False
        for x in cand:
            if not x[3]: continue
            try: self.find(t, self.sh(x[3] + '\t' + x[0]))
            except Lazy: lazy = True
        if lazy: raise Lazy()
        for x in cand:
            if not x[3]: continue
            i = self.find(t, self.sh(x[3] + '\t' + x[0]))
            v = self.lp(t, i) if i >= 0 else 0.0
            s += v; mn = v if not anyv else min(mn, v); anyv = True
            if i >= 0 and all('ぁ' <= c <= 'ゖ' for c in x[0]): kana += 1
        f[out + '_sum'] = s; f[out + '_min'] = mn; f[out + '_kana'] = float(kana)

    def _sent(self, context, cands):
        nctx = nfkc(context)
        lazy = False
        ctxT = []
        if nctx:
            for w in self.viterbi(nctx):
                try: ctxT.append(self.tok(w, ''))
                except Lazy: lazy = True
        pre = ctxT[-3:] if ctxT else [('', 0, 0, '')]
        toks = []
        for c in cands:
            surf, cost, rank, tks, rds = c
            norm = nfkc(surf); t = [nfkc(x) for x in tks]
            ok = len(t) > 0 and ''.join(t) == norm
            try: ts = t if ok else self.viterbi(norm)
            except Lazy: lazy = True; continue
            tl = []
            for i, s in enumerate(ts):
                try: tl.append(self.tok(s, rds[i] if (ok and len(rds) == len(ts)) else ''))
                except Lazy: lazy = True
            toks.append(tl)
        if lazy: raise Lazy()
        common = set(x[1] for x in toks[0])
        for t in toks[1:]: common &= set(x[1] for x in t)
        cch = [ord(ch) for ch in nctx][-4:]
        c0 = cands[0][1]; res = []
        for ri, cd in enumerate(cands):
            f = {}; ct = toks[ri]; seq = pre + ct; st = nfkc(cd[0])
            for b in self.blocks:
              ty = b['type']
              try:
                if ty == 'lm':
                    if b.get('tok') == 'char': self.lm(b, cch + [ord(ch) for ch in st], len(cch), f)
                    else: self.lm(b, [x[1] for x in seq], len(pre), f)
                elif ty == 'frame': self.frame(b, seq, len(pre), f)
                elif ty == 'spmi': self.spmi(b, ct, ctxT[-3:], common, f)
                elif ty == 'rs': self.rs(b, ct, f)
              except Lazy: lazy = True
            if lazy: continue
            f['cost'] = cd[1] / 1000.0; f['dcost'] = (cd[1] - c0) / 1000.0; f['lrank'] = math.log1p(cd[2])
            f['ntok'] = float(len(ct)); f['nch'] = float(len(st.encode('utf-16-le')) // 2)
            f['nkan'] = float(sum(1 for ch in st if '一' <= ch <= '龠' or ch == '々'))
            f['nkata'] = float(sum(1 for ch in st if 'ァ' <= ch <= 'ヺ'))
            f['nhira'] = float(sum(1 for x in ct if ishira(x[0])))
            res.append(f)
        if lazy: raise Lazy()
        return res

    def features(self, sents):
        out = [None] * len(sents); todo = list(range(len(sents)))
        for it in range(16):
            nxt = []
            for si in todo:
                try: out[si] = self._sent(*sents[si])
                except Lazy: nxt.append(si)
            if not nxt: break
            self.resolve(); todo = nxt
        assert not todo or not nxt, 'unresolved'
        return out

    def trim(self, maxn=3_000_000):
        tot = sum(len(c) for c in self.cache.values())
        if tot > maxn:
            for c in self.cache.values(): c.clear()
            self.fcache.clear()
        if len(self.hcache) > maxn: self.hcache.clear()
