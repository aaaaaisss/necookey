"""rr.py: classical-only rerank (app-feasible): classical top-K by new-model forced score + rank feats; conditional logit with break penalty; small12 2-fold."""
import sys, json, glob, math, pickle, collections, zlib, torch
sys.path.insert(0, '/workspace/work/nk-dia/h1215/pain'); import pain
EN = '/workspace/work/nk-dia/h1216/engine'
OPT = dict(a.split('=') for a in sys.argv[1:]); FS = OPT.get('fs', EN + '/o/fs'); K = int(OPT.get('K', 5)); LAM = float(OPT.get('lam', 1)); L2 = float(OPT.get('l2', 1e-3))
SMALL = 'ul np in reg dia screen names hira hai rdev long probe'.split(); GUARD = set(OPT.get('guard', 'reg in probe long rdev dia ul np hai screen names hira').split(','))
rows = pickle.load(open(EN + '/rows.pkl', 'rb'))
R = [json.loads(l) for fn in glob.glob(FS + '.*.jsonl') for l in open(fn)]
def fold(i): return zlib.crc32(i.encode()) % 2
def grp(s, i):
    if s == 'big': return 'big_tr' if int(i[1:]) % 2 == 0 else 'big_te'
    if s.startswith('tro2'): return 'tr'
    return 'pairs' if s == 'pairs' else ('small12' if s in SMALL else None)
def feats(cs):
    mys = [c['my'] for c in cs if c['my'] is not None]; mx = max(mys) if mys else 0
    F = []
    for c in cs:
        g = (c['my'] - mx) if c['my'] is not None else -30.0
        F.append([g, 1.0 if c['my'] is None else 0.0, 1.0 if c['cr'] == 0 else 0.0, math.log1p(c['cr']), 1.0 if c['cr'] == 1 else 0.0, max(g, -10.0)])
    return F
def cl(r): return sorted([c for c in r['c'] if c['cr'] is not None], key=lambda c: c['cr'])[:K]
def train(ex):
    X, Y, G, Wt = [], [], [], []
    for g, r in enumerate(ex):
        cs = cl(r)
        if not any(c['ok'] for c in cs): continue
        wt = 1.0 + (LAM if cs[0]['ok'] and cs[0]['cr'] == 0 else 0.0)
        for f, c in zip(feats(cs), cs): X.append(f); Y.append(c['ok']); G.append(g)
        Wt.append(wt)
    X = torch.tensor(X, dtype=torch.float64); Y = torch.tensor(Y, dtype=torch.float64); _, G = torch.unique(torch.tensor(G), return_inverse=True); ng = int(G.max()) + 1
    Wt = torch.tensor(Wt, dtype=torch.float64)
    w = torch.zeros(X.shape[1], dtype=torch.float64, requires_grad=True); opt = torch.optim.LBFGS([w], max_iter=200, line_search_fn='strong_wolfe')
    def lse(v):
        mx = torch.zeros(ng, dtype=v.dtype).scatter_reduce(0, G, v, 'amax', include_self=False)
        return mx + torch.log(torch.zeros(ng, dtype=v.dtype).index_add(0, G, torch.exp(v - mx[G])))
    def loss():
        opt.zero_grad(); s = X @ w; L = (Wt * (lse(s) - lse(torch.where(Y > 0, s, torch.full_like(s, -1e9))))).sum() / Wt.sum() + L2 * (w ** 2).sum(); L.backward(); return L
    for _ in range(3): opt.step(loss)
    return w.detach().numpy().tolist()
base = [r for r in R if grp(r['set'], r['id']) in ('big_tr', 'tr')]
sm = [r for r in R if grp(r['set'], r['id']) == 'small12' and r['set'] in GUARD]
Ws = {f: train(base + [r for r in sm if fold(r['id']) != f]) for f in (0, 1)}
Wall = train(base + sm)
print('w_all', [round(x, 3) for x in Wall], file=sys.stderr)
agg = collections.defaultdict(collections.Counter); out = open(OPT.get('out', 'rr') + '.rows.tsv', 'w')
for r in R:
    k = (r['set'], r['id']); g = grp(*k)
    if g not in ('big_te', 'pairs', 'small12') or k not in rows: continue
    W = Ws[fold(r['id'])] if g == 'small12' else Wall
    cs = cl(r); sc = [sum(a * b for a, b in zip(W, f)) for f in feats(cs)]
    order = [c.get('orig', c['s']) for _, c in sorted(zip(sc, cs), key=lambda t: (-t[0], t[1]['cr']))]
    row, cb = rows[k]['b0']; pool = []; seen = set()
    for s in order + [p[0] for p in row.pool]:
        if s not in seen: seen.add(s); pool.append((s, None))
    c = pain.classify(pool[0][0], None, row._replace(top=pool[0][0], pool=pool))[0]
    A = agg[g]; A['n'] += 1; A['pain'] += pain.W0[c]; A['b0'] += pain.W0[cb]; A['ok'] += c == 'ok'; A['okb'] += cb == 'ok'
    A['brk'] += cb == 'ok' and c != 'ok'; A['fix'] += cb != 'ok' and c == 'ok'
    if g == 'small12': S = agg['s:' + k[0]]; S['pain'] += pain.W0[c]; S['b0'] += pain.W0[cb]; S['brk'] += cb == 'ok' and c != 'ok'
    print(g, k[0], k[1], cb, c, row.top, pool[0][0], sep='\t', file=out)
for g in ['big_te', 'pairs', 'small12']:
    A = agg[g]; print(f"{g} n={A['n']} pain={A['pain']} b0={A['b0']} ({100*(A['pain']-A['b0'])/A['b0']:+.1f}%) ok={A['ok']}/{A['okb']} fix={A['fix']} brk={A['brk']}")
print(' '.join(f"{g[2:]}:{A['pain']}/{A['b0']}/b{A['brk']}" for g, A in sorted(agg.items()) if g.startswith('s:')))
json.dump(Wall, open(OPT.get('out', 'rr') + '.w.json', 'w'))
