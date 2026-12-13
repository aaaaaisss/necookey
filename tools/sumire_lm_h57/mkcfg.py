import json
t = json.load(open('/workspace/work/h57/tune.json'))
base = dict(alpha=t['w']['alpha'], beta_w=t['w']['beta'], beta_c=t['c']['beta'], q=5, fp=13, beta_note='G beta %s/%s' % (t['w']['beta_G'], t['c']['beta_G']))
S = dict(Gw=[400000, 1600000, 1700000, 1300000], Cw=[300000, 1300000, 1400000, 1000000],
         Gc=[20000, 600000, 1000000, 800000, 600000], Cc=[15000, 500000, 800000, 700000, 500000], fr=1000000, pr=1200000, rs=400000)
for name, f in (('s', 1.0), ('l', 1.9)):
    c = dict(base); c['cuts'] = {}
    for k in ('Gw', 'Cw', 'Gc', 'Cc'):
        c['cuts'][k] = {'T': [S[k][0]] + [int(x * f) for x in S[k][1:]]}
    c['fr_cut'] = {'T': int(S['fr'] * f)}; c['pr_cut'] = {'T': int(S['pr'] * f)}; c['rs_cut'] = {'T': int(S['rs'] * f)}
    json.dump(c, open('/workspace/work/h57/cfg_%s.json' % name, 'w'), indent=1)
print('ok')
