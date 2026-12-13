#!/usr/bin/env python3
"""export.py CONFIG.json OUTDIR : 数えから typed1 の表一式（meta/cb/feats/表）を書く。model.tsv は train.py が書く（ここでは仮）。
CONFIG: alpha（なんJ の重み）, beta_w, beta_c（Witten-Bell 型の強さ）, cuts: {"Gw":[..4], "Cw":[..4], "Gc":[..5], "Cc":[..5]},
        fr_cut, pr_cut, rs_cut, q, fp"""
import sys, os, json, math, pickle, glob, collections, numpy as np
sys.path.insert(0, '/workspace/work/h57')
import nk, pack, build
H = '/workspace/work/h57'
cfg = json.load(open(sys.argv[1])); D = sys.argv[2]; os.makedirs(D, exist_ok=True)
q = cfg.get('q', 5); fp = cfg.get('fp', 13); alpha = cfg['alpha']
meta = {'format': 'typed1', 'G': '64', 'maxlex': '12', 'unk_cost': '20.0', 'q': str(q), 'fp': str(fp)}
cb = {}; feats = []
def log(*a): print(*a, flush=True)
# 語彙
W = [l.rstrip('\n').split('\t') for l in open(H + '/vocab/words.tsv', encoding='utf-8')]
keys = np.array([nk.strhash(w[0]) for w in W], np.uint64)
meta['tab.vf'] = pack.write_ptable(D, 'vf', keys, [('id', 20, np.array([int(w[1]) for w in W])), ('cls', 3, np.array([int(w[2]) for w in W])),
                                                   ('cost', 12, np.array([int(w[3]) for w in W]))], 22)
log('vf', len(W))
# 総数（混合の尺度）
def unigram(name):
    z = build.load_order('G' if name == 'G' else 'C', 'w', 1, 1, alpha)
    return z
uG = build.load_order('G', 'w', 1, 1); uC = build.load_order('C', 'w', 1, 1, alpha)
NG = uG['c'][uG['keys'] != 0].sum(); NC = uC['c'][uC['keys'] != 0].sum(); s = NG / NC
log('NG %.0f NC(alpha) %.0f scale %.3f' % (NG, NC, s))
# 混合の unigram 回数表 u1（フレーム・自己 PMI の ucount）
uk = np.union1d(uG['keys'], uC['keys'])
def at(z, k):
    i = np.minimum(np.searchsorted(z['keys'], k), len(z['keys']) - 1); return np.where(z['keys'][i] == k, z['c'][i], 0.0)
uc = at(uG, uk) + s * at(uC, uk)
m = uc >= 1; uk, uc = uk[m], uc[m]
c = pack.kmeans1d(uc, q, logdom=True); cb['u1.cnt'] = c
meta['tab.u1'] = pack.write_ptable(D, 'u1', uk, [('cnt', q, pack.encode(uc, c, True))], fp)
lognt = math.log(NG * 2)
# 下限の自動決め（cfg の cuts が {"T": [各次数の項目数の目安]} のとき）: 非減少で、項目数が目安以下になる最小の下限
def resolve(corp, kind, K, spec):
    if isinstance(spec, list): return spec
    T = spec['T']; cuts = []; prev = 1
    for k in range(1, K + 1):
        if corp == 'G':
            h = np.load(f'{H}/kept/G{kind}k{k}.hist.npy').astype(np.int64); ge = np.cumsum(h[::-1])[::-1]  # ge[c] = 回数 c 以上の数
            c = prev
            while c < 1000 and ge[c] > T[k - 1]: c += 1
        else:
            z = build.load_order('C', kind, k, 1, alpha); v = np.sort(z['c'])[::-1]; del z
            c = prev
            if len(v) > T[k - 1]: c = max(prev, float(v[T[k - 1]]) + 1e-9)
        cuts.append(c); prev = c
    log('cuts', corp, kind, cuts); return cuts
# LM
def lm_tables(corp, kind, K, cuts, beta, prefix, out):
    cuts = resolve(corp, kind, K, cuts); cfg.setdefault('resolved', {})[corp + kind] = cuts
    T, unk = build.build_lm(corp, kind, K, cuts, beta, alpha, log=log)
    for k, t in enumerate(T, 1):
        nm = '%s%d' % (prefix, k); fl = []
        c = pack.kmeans1d(t['lp'], q); cb[nm + '.lp'] = c; fl.append(('lp', q, pack.encode(t['lp'], c)))
        if t['bw'] is not None:
            c = pack.kmeans1d(t['bw'], q); cb[nm + '.bw'] = c; fl.append(('bw', q, pack.encode(t['bw'], c)))
        meta['tab.' + nm] = pack.write_ptable(D, nm, t['keys'], fl, fp)
        log(nm, len(t['keys']))
    caps = '4,3,2,1' if kind == 'w' else '5,3'
    feats.append('lm\tout=%s\ttok=%s\ttables=%s\tcaps=%s\tunk=%r' % (out, 'word' if kind == 'w' else 'char', ','.join('%s%d' % (prefix, k) for k in range(1, K + 1)), caps, unk))
    del T
lm_tables('G', 'w', 4, cfg['cuts']['Gw'], cfg['beta_w'], 'w', 'wlp')
lm_tables('C', 'w', 4, cfg['cuts']['Cw'], cfg['beta_w'], 'v', 'vlp')
lm_tables('G', 'c', 5, cfg['cuts']['Gc'], cfg['beta_c'], 'x', 'xlp')
lm_tables('C', 'c', 5, cfg['cuts']['Cc'], cfg['beta_c'], 'k', 'klp')
# フレーム・共起対（混合: G + s·(α A + B)）
def mixtab(kind, cut, name):
    zg = build.load_order('G', kind, 1, 0); zc = build.load_order('C', kind, 1, 0, alpha)
    k = np.union1d(zg['keys'], zc['keys']); v = at(zg, k) + s * at(zc, k); del zg, zc
    if isinstance(cut, dict):
        vv = np.sort(v)[::-1]; cut = float(vv[cut['T']]) + 1e-9 if len(vv) > cut['T'] else 0
        log('cut', name, cut)
    m = v >= cut; k, v = k[m], v[m]
    c = pack.kmeans1d(v, q, logdom=True); cb[name + '.cnt'] = c
    meta['tab.' + name] = pack.write_ptable(D, name, k, [('cnt', q, pack.encode(v, c, True))], fp)
    log(name, len(k))
mixtab('fr', cfg['fr_cut'], 'fr'); feats.append('frame\tout=fr\ttable=fr\tuni=u1\tlognt=%r' % lognt)
mixtab('pr', cfg['pr_cut'], 'pr'); feats.append('spmi\tout=sp\ttable=pr\tuni=u1\tlognt=%r' % lognt)
# 読み|表記（口語の UniDic 読み）
rs = collections.Counter()
for f in sorted(glob.glob(H + '/cas/rs??.pkl')): rs.update(pickle.load(open(f, 'rb')))
cr = collections.Counter()
for (r, sf), n in rs.items(): cr[r] += n
rc = cfg['rs_cut']
if isinstance(rc, dict):
    vv = sorted(rs.values(), reverse=True); rc = vv[rc['T']] + 1 if len(vv) > rc['T'] else 1
items = [(r, sf, n) for (r, sf), n in rs.items() if n >= rc]
k = np.array([nk.strhash(r + '\t' + sf) for r, sf, n in items], np.uint64)
v = np.array([math.log(n / cr[r]) for r, sf, n in items])
c = pack.kmeans1d(v, q); cb['rs.lp'] = c
meta['tab.rs'] = pack.write_ptable(D, 'rs', k, [('lp', q, pack.encode(v, c))], fp)
feats.append('rs\tout=rs\ttable=rs'); log('rs', len(items))
with open(D + '/meta.tsv', 'w') as f:
    for kk, vv in meta.items(): f.write('%s\t%s\n' % (kk, vv))
with open(D + '/cb.tsv', 'w') as f:
    for kk, vv in cb.items(): f.write('%s\t%s\n' % (kk, ','.join(repr(float(x)) for x in vv)))
open(D + '/feats.tsv', 'w').write('\n'.join(feats) + '\n')
if not os.path.exists(D + '/model.tsv'):
    open(D + '/model.tsv', 'w').write('cost\t0\t1\t0\n')
tot = sum(os.path.getsize(os.path.join(D, x)) for x in os.listdir(D))
json.dump(cfg, open(D + '/config.json', 'w'))
log('total bytes', tot)
