#!/usr/bin/env python3
"""prep_cas.py ljset | part NN : 口語コーパス（casual-corpus/tok、UniDic 短単位）の train 分割 → 数え用の列。
ljset: clean/o2_lj*.tsv の文の md5 → cas/lj.npy（なんJ の印）。
part NN: tok/part.NN.tsv の split=train の行のうち、評価セットの節（6 字以上）を含む文と学習対の文を除いて
  cas/wNN.npy（局所 id、0 = 行頭）・wNN.voc（局所語彙）・cNN.npy（文字、0 = 行頭）・dNN.npy（行ごとの領域 1=なんJ 2=その他）・
  rsNN.pkl（(読み, 表層) の回数、全形態素に読みがある行だけ）・posNN.pkl（(表層, 品詞類) の回数）。"""
import sys, os, glob, pickle, time, collections, numpy as np
from array import array
sys.path.insert(0, '/workspace/work/h57')
import common
O = '/workspace/work/h57/cas'; os.makedirs(O, exist_ok=True)
C = '/workspace/work/casual-corpus'

def pcls(p):
    a = p.split('-')[0]; b = p.split('-')[1] if '-' in p else ''
    if a in ('名詞', '代名詞', '形状詞'): return 1
    if a == '助詞' and b in ('格助詞', '係助詞'): return 2
    if a == '動詞': return 3
    if a == '形容詞': return 4
    if a == '副詞': return 5
    return 0

if sys.argv[1] == 'ljset':
    hs = []
    for fn in sorted(glob.glob(C + '/clean/o2_lj.*.tsv')):
        for l in open(fn, encoding='utf-8'):
            f = l.rstrip('\n').split('\t')
            if len(f) >= 4: hs.append(common.h8(f[3]))
        print(fn, len(hs), flush=True)
    a = np.unique(np.array(hs, dtype=np.uint64)); np.save(O + '/lj.npy', a); print('lj', len(a))
    sys.exit()

NN = sys.argv[2]
if os.path.exists(f'{O}/d{NN}.npy'): print('skip', NN); sys.exit()
t0 = time.time()
A = common.automaton(); TR = common.train_pair_hashes(); LJ = np.load(O + '/lj.npy')
voc = {'<s>': 0}; wids = array('I'); cids = array('I'); dom = []; rs = collections.Counter(); pos = collections.Counter()
nl = ntrain = nev = ntr = 0
for l in open(f'{C}/tok/part.{NN}.tsv', encoding='utf-8'):
    nl += 1
    f = l.rstrip('\n').split('\t')
    if len(f) < 8 or f[2] != 'train': continue
    ntrain += 1
    s = f[4]
    if common.hit(A, common.nf(s)): nev += 1; continue
    h = common.h8(s)
    if h in TR: ntr += 1; continue
    i = np.searchsorted(LJ, np.uint64(h))
    dom.append(1 if i < len(LJ) and LJ[i] == h else 2)
    toks = [t.split('\x1f') for t in f[7].split('\x1e') if t]
    wids.append(0); cids.append(0)
    allr = True
    for t in toks:
        sf = common.nf(t[0])
        j = voc.get(sf)
        if j is None: j = voc[sf] = len(voc)
        wids.append(j)
        if len(t) > 2: pos[(sf, pcls(t[2]))] += 1
        if len(t) < 2 or not t[1]: allr = False
    cids.extend(map(ord, ''.join(common.nf(t[0]) for t in toks)))
    if allr and f[6] == 'ok':
        for t in toks: rs[(t[1], common.nf(t[0]))] += 1
inv = [None] * len(voc)
for k, v in voc.items(): inv[v] = k
np.save(f'{O}/w{NN}.npy', np.frombuffer(wids, dtype=np.uint32)); pickle.dump(inv, open(f'{O}/w{NN}.voc', 'wb'))
np.save(f'{O}/c{NN}.npy', np.frombuffer(cids, dtype=np.uint32))
pickle.dump(rs, open(f'{O}/rs{NN}.pkl', 'wb')); pickle.dump(pos, open(f'{O}/pos{NN}.pkl', 'wb'))
np.save(f'{O}/d{NN}.npy', np.array(dom, np.uint8))
print(NN, 'lines', nl, 'train', ntrain, 'evaldrop', nev, 'trdrop', ntr, 'kept', len(dom), 'lj', sum(1 for d in dom if d == 1),
      'words', len(wids), 'chars', len(cids), 'V', len(voc), '%.0fs' % (time.time() - t0), flush=True)
