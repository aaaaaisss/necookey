#!/usr/bin/env python3
"""vocab.py : 語彙（vf）を CC-100 と口語 train の語の回数から作る。回数はコーパスごとに総数で割って足す（同じ重み）。
id は 6 から頻度順（1..5 は語彙外の文字種、0 は文頭）。cls は h56 の vf にある語はその値、無い語は口語の品詞の多数決、
それも無い語は UniDic で語だけを解析した品詞。cost = -ln p × 128（文脈の単語分割用）。
出力 vocab/words.tsv（語 id cls cost）、gmap.npy（CC-100 の大域 id → 新 id）、cmap{NN}.npy（口語の片の局所 id → 新 id）。"""
import sys, os, glob, pickle, math, collections, numpy as np
sys.path.insert(0, '/workspace/work/h57'); sys.path.append('/workspace/work/ime/lm/py')
import nk
H = '/workspace/work/h57'; LM = '/workspace/work/ime/slm/lm'; O = H + '/vocab'; os.makedirs(O, exist_ok=True)
VMAX = int(sys.argv[1]) if len(sys.argv) > 1 else 450000
voc = pickle.load(open(LM + '/voc.pkl', 'rb'))
uni = np.load(LM + '/uni_full.npy').astype(np.float64)
ginv = [None] * len(voc)
for w, i in voc.items(): ginv[i] = w
NG = uni[1:].sum()
cc = collections.Counter(); pos = collections.defaultdict(collections.Counter)
parts = sorted(p[-6:-4] for p in glob.glob(H + '/cas/w??.voc'))
for p in parts:
    inv = pickle.load(open(f'{H}/cas/w{p}.voc', 'rb')); b = np.bincount(np.load(f'{H}/cas/w{p}.npy'), minlength=len(inv))
    for w, c in zip(inv[1:], b[1:].tolist()):
        if c: cc[w] += c
    for (s, c), n in pickle.load(open(f'{H}/cas/pos{p}.pkl', 'rb')).items(): pos[s][c] += n
NC = sum(cc.values())
score = collections.Counter()
for i in range(1, len(ginv)):
    if uni[i] > 0: score[ginv[i]] += uni[i] / NG
for w, c in cc.items(): score[w] += c / NC
raw = {}
for i in range(1, len(ginv)): raw[ginv[i]] = uni[i]
for w, c in cc.items(): raw[w] = raw.get(w, 0) + c
cand = [w for w in score if raw[w] >= 3 and w and '\t' not in w and len(w) <= 24]
cand.sort(key=lambda w: -score[w]); cand = cand[:VMAX]
print('NG', NG, 'NC', NC, 'casual V', len(cc), 'vocab', len(cand), 'min score', score[cand[-1]] * 1e9, flush=True)
# 旧 vf の cls
old = nk.Typed('/workspace/work/ime/slm_h56')
hs = np.array([nk.strhash(w) for w in cand], dtype=np.uint64)
oi = old.tabs['vf'].find_batch(hs); ocls = np.where(oi >= 0, old.tabs['vf'].field('cls', np.maximum(oi, 0)), -1)
import fugashi
T = None
cls = []; nold = npos = nfg = 0
for w, oc in zip(cand, ocls.tolist()):
    if oc >= 0: cls.append(oc); nold += 1; continue
    if w in pos and sum(pos[w].values()) >= 3: cls.append(pos[w].most_common(1)[0][0]); npos += 1; continue
    if T is None:
        import unidic_lite
        T = fugashi.GenericTagger('-d %s -r %s/dicrc' % (unidic_lite.DICDIR, unidic_lite.DICDIR))
    r = T(w); c = 0
    if r:
        f = r[0].feature_raw.split(','); a = f[0]; b = f[1] if len(f) > 1 else ''
        c = 1 if a in ('名詞', '代名詞', '形状詞') else 2 if (a == '助詞' and b in ('格助詞', '係助詞')) else 3 if a == '動詞' else 4 if a == '形容詞' else 5 if a == '副詞' else 0
    cls.append(c); nfg += 1
tot = sum(score[w] for w in cand)
ids = {}
with open(O + '/words.tsv', 'w', encoding='utf-8') as f:
    for k, (w, c) in enumerate(zip(cand, cls)):
        i = 6 + k; ids[w] = i
        cost = int(min(4095, max(1, round(-math.log(score[w] / tot) * 128))))
        f.write('%s\t%d\t%d\t%d\n' % (w, i, c, cost))
print('cls from old vf', nold, 'casual pos', npos, 'fugashi', nfg, flush=True)
def oovid(w): return 5 if not w else nk.charcls(w[0])
gmap = np.array([0] + [ids.get(w) or oovid(w) for w in ginv[1:]], np.uint32); np.save(O + '/gmap.npy', gmap)
for p in parts:
    inv = pickle.load(open(f'{H}/cas/w{p}.voc', 'rb'))
    np.save(f'{O}/cmap{p}.npy', np.array([0] + [ids.get(w) or oovid(w) for w in inv[1:]], np.uint32))
print('done', flush=True)
