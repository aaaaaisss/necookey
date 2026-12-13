#!/usr/bin/env python3
"""train57.py FEATDIR TABLEDIR [grid] : 新しい表の特徴（featdump.py）で並べ替えの線形重みを listwise softmax（正解=完全一致）で学ぶ。
学習: 口語 tr03..（TRS）＋書き言葉 tf00（重み WF 倍）。held: tr02（口語）・tf01（書き言葉）。
評価セットの近似（s2lib.evalsets と同じ考え: h56 の点の 1 位が端末の 1 位と同じ文だけ、新しい 1 位に替えて 誤漢字 lenient / exact の直し・壊し）。
かな化（漢字数が減る）・カタカナ減の替え方も数える。grid を付けると λ × WF の格子、無ければ環境変数の 1 設定で model.tsv を TABLEDIR に書く。"""
import sys, os, glob, pickle, re, unicodedata, numpy as np
sys.path.insert(0, '/workspace/work/necookey-overnight-1209/tools'); sys.path.append('/workspace/work/ime/lm/py')
FD, TD = sys.argv[1], sys.argv[2]
nf = lambda s: re.sub(r'\s', '', unicodedata.normalize('NFKC', s))
PAIRS = '/workspace/work/disc-train/pairs'
def gold_of(name):
    g = {}
    fn = f'{PAIRS}/{name}.tsv'
    for l in open(fn, encoding='utf-8'):
        c = l.rstrip('\n').split('\t'); g[c[0]] = [nf(x) for x in c[4].split('|')]
    return g
def load(name, gold=True):
    z = np.load(f'{FD}/{name}.npz'); C = pickle.load(open(f'{FD}/{name}.cands.pkl', 'rb'))
    d = dict(X=z['X'], M=z['M'], S0=z['S0'], ids=[str(i) for i in z['ids']], names=list(z['names']), C=C)
    if gold:
        g = gold_of(name); G = np.zeros(d['M'].shape, bool)
        for n, (i, cs) in enumerate(zip(d['ids'], C)):
            gg = g.get(i, [])
            for k, c in enumerate(cs): G[n, k] = nf(c) in gg
        d['G'] = G
    return d
TRS = os.environ.get('TRS', 'tr03,tr04,tr05,tr06,tr07').split(',')
WF = float(os.environ.get('WF', '3')); LAM = float(os.environ.get('LAM', '1'))
tr = [load(n) for n in TRS + ['trf00']]
names = tr[0]['names']
X = np.concatenate([d['X'] for d in tr]); M = np.concatenate([d['M'] for d in tr]); G = np.concatenate([d['G'] for d in tr])
isf = np.concatenate([np.full(len(d['ids']), d is tr[-1]) for d in tr])
keep = G.any(1); X, M, G, isf = X[keep], M[keep], G[keep], isf[keep]
mu = X[M].mean(0); sd = X[M].std(0) + 1e-6
sd[sd < 1e-5] = 1.0
Z = ((X - mu) / sd).astype(np.float32); Z[~M] = 0; del X
print('train sents', len(Z), 'formal', int(isf.sum()), 'F', len(names), flush=True)
def fit(lam, wf, iters=400, lr=0.03):
    wgt = np.where(isf, wf, 1.0).astype(np.float32); wn = wgt / wgt.sum()
    w = np.zeros(Z.shape[2], np.float32); ci = names.index('cost') if 'cost' in names else None
    m = np.zeros_like(w); v = np.zeros_like(w)
    for t in range(1, iters + 1):
        s = Z @ w; s = np.where(M, s, -1e9); s -= s.max(1, keepdims=True)
        e = np.exp(s); p = e / e.sum(1, keepdims=True)
        pg = np.where(G, p, 0); q = pg / (pg.sum(1, keepdims=True) + 1e-30)
        gr = np.einsum('npk,np->k', Z, (p - q) * wn[:, None]) + lam * w / 1000
        m = .9 * m + .1 * gr; v = .999 * v + .001 * gr * gr
        w -= lr * (m / (1 - .9 ** t)) / (np.sqrt(v / (1 - .999 ** t)) + 1e-8)
    return w.astype(np.float64)
def score(d, w):
    Zd = (d['X'] - mu) / sd
    return np.where(d['M'], Zd @ w, -1e9)
KAN = re.compile(r'[一-龠々]'); KAT = re.compile(r'[ァ-ヺ]')
def held_stats(d, s):
    a = s.argmax(1); a0 = np.where(d['M'], np.nan_to_num(d['S0'], nan=-1e9), -1e9).argmax(1)
    G = d['G']; n = len(a)
    new = G[np.arange(n), a]; old = G[np.arange(n), a0]; lat = G[:, 0]
    kanaz = sum(1 for i in range(n) if a[i] != a0[i] and len(KAN.findall(d['C'][i][a[i]])) < len(KAN.findall(d['C'][i][a0[i]])))
    return 'lat %.3f h56 %.3f new %.3f fix %d break %d (kana-ize changes %d)' % (lat.mean(), old.mean(), new.mean(), int((new & ~old).sum()), int((old & ~new).sum()), kanaz)
held = [load('tr02'), load('trf01')]
# 評価セット
EV = None
def evsets():
    global EV
    if EV is not None: return EV
    from ev3 import load_meta, judge
    S = '/workspace/work/necookey-overnight-1209/sets'
    sets = [('in', S + '/in.tsv'), ('reg', S + '/reg.tsv'), ('dia', S + '/dia.tsv'), ('dev', S + '/dev.tsv'), ('corr', '/workspace/work/nk-corr-eval/sets/corr.tsv'),
            ('screen', S + '/screen1209.tsv'), ('names', S + '/screen_names.tsv')]
    EV = []
    for nm, f in sets:
        if not os.path.exists(f'{FD}/ev_{nm}.npz'): continue
        d = load('ev_' + nm, gold=False); meta = load_meta(f)
        # 端末の 1 位（歯止め後）: .psc の rerank 順 0 の候補
        o0 = {}
        for l in open(f'/workspace/work/disc-train/dump/s1/{nm}/cands.tsv.psc', encoding='utf-8'):
            c = l.split('\t')
            if c[2] == '0': o0[c[0]] = int(c[1])
        EV.append((nm, d, meta, o0, judge))
    return EV
JC = {}
def evaluate(w, show=False):
    tot = [0, 0, 0, 0, 0]; lines = []
    for nm, d, meta, o0, judge in evsets():
        s = score(d, w); s0 = np.where(d['M'], np.nan_to_num(d['S0'], nan=-1e9), -1e9)
        fx, br, fxe, bre, kz = [], [], 0, 0, 0
        for n, i in enumerate(d['ids']):
            if i not in meta or i not in o0: continue
            o = o0[i]
            if s0[n].argmax() != o: continue
            a = int(s[n].argmax())
            if a == o: continue
            old, new = d['C'][n][o], d['C'][n][a]
            def J(x):
                k = (x, tuple(meta[i]['exp']))
                if k not in JC: JC[k] = judge(x, meta[i]['exp'])
                return JC[k]
            jo, jn = J(old), J(new)
            if jn['lenient'] and not jo['lenient']: fx.append('%s:%s→%s' % (i, old, new))
            if jo['lenient'] and not jn['lenient']: br.append('%s:%s→%s' % (i, old, new))
            fxe += jn['exact'] and not jo['exact']; bre += jo['exact'] and not jn['exact']
            if jo['exact'] and not jn['exact'] and len(KAN.findall(new)) < len(KAN.findall(old)): kz += 1
        for j, v in enumerate((len(fx), len(br), fxe, bre, kz)): tot[j] += v
        lines.append('  %-6s 誤漢字 +%d/-%d exact +%d/-%d かな化壊し %d  %s || %s' % (nm, len(fx), len(br), fxe, bre, kz, ' '.join(fx[:6]), ' '.join(br[:6])))
    if show: print('\n'.join(lines))
    return tot
def write_model(w, path):
    with open(path, 'w') as f:
        for nm, a, b, c in zip(names, mu, sd, w): f.write('%s\t%r\t%r\t%r\n' % (nm, float(a), float(b), float(c)))
if len(sys.argv) > 3 and sys.argv[3] == 'grid':
    for lam in (0.3, 1, 3, 10):
        for wf in (1, 3, 10):
            w = fit(lam, wf)
            print('lam', lam, 'wf', wf, '| tr02', held_stats(held[0], score(held[0], w)), '| tf01', held_stats(held[1], score(held[1], w)), '| eval', evaluate(w), flush=True)
else:
    w = fit(LAM, WF)
    print('lam', LAM, 'wf', WF, '| tr02', held_stats(held[0], score(held[0], w)), '| tf01', held_stats(held[1], score(held[1], w)), flush=True)
    print('eval', evaluate(w, show=True))
    write_model(w, TD + '/model.tsv'); np.save(TD + '/w.npy', w); print('wrote', TD + '/model.tsv')
    for nm, x in sorted(zip(names, w), key=lambda t: -abs(t[1]))[:20]: print('  %s %.3f' % (nm, x))
