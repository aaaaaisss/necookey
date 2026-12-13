#!/usr/bin/env python3
"""up_cmp.py NKDIR UPDIR SETNAME SETFILE [CATFILTER]: necookey 古典 vs 本家。誤漢字（lenient 不可）数・exact・variant、直し/壊し（誤漢字基準）。"""
import sys, os
sys.path.insert(0, '/workspace/work/necookey-overnight-1209/tools')
from ev3 import load_meta, final_tops, judge
nk, up, s, sf = sys.argv[1:5]; cat = sys.argv[5] if len(sys.argv) > 5 else None
meta = load_meta(sf)
if cat:
    keep = set()
    for l in open('/workspace/work/nk-corr-eval/rows-dv2.tsv'):
        f = l.split('\t')
        if len(f) > 1 and f[1] == cat: keep.add(f[0])
    meta = {i: m for i, m in meta.items() if i in keep}
a = final_tops(os.path.join(nk, s), 'classical'); b = final_tops(os.path.join(up, s), 'classical')
ids = [i for i in meta if i in a and i in b]
t = {k: [0, 0] for k in ('exact', 'variant', 'wrongkanji', 'odd')}; fx = []; br = []; ofx = []; obr = []
for i in ids:
    ja, jb = judge(a[i], meta[i]['exp']), judge(b[i], meta[i]['exp'])
    t['exact'][0] += ja['exact']; t['exact'][1] += jb['exact']
    t['variant'][0] += ja['variant']; t['variant'][1] += jb['variant']
    t['wrongkanji'][0] += not ja['lenient']; t['wrongkanji'][1] += not jb['lenient']
    t['odd'][0] += ja['odd']; t['odd'][1] += jb['odd']
    if jb['odd'] and not ja['odd'] and jb['lenient']: obr.append('%s:%s→%s' % (i, a[i], b[i]))
    if ja['odd'] and not jb['odd'] and ja['lenient']: ofx.append('%s:%s→%s' % (i, a[i], b[i]))
    if ja['lenient'] and not jb['lenient']: br.append('%s:%s→%s' % (i, a[i], b[i]))
    if jb['lenient'] and not ja['lenient']: fx.append('%s:%s→%s' % (i, a[i], b[i]))
print('%s%s n=%d (共通 %d)  necookey→本家  exact %d→%d  variant %d→%d  誤漢字 %d→%d' % (s, '/' + cat if cat else '', len(meta), len(ids), *t['exact'], *t['variant'], *t['wrongkanji']))
print('  区切り/ありえない(lenient が通す) %d→%d  消えた %d: %s  増えた %d: %s' % (*t['odd'], len(ofx), ' '.join(ofx[:15]), len(obr), ' '.join(obr[:15])))
print('  本家で直る(necookey誤字→本家正) %d: %s' % (len(fx), ' '.join(fx[:15])))
print('  本家で壊れる(necookey正→本家誤字) %d: %s' % (len(br), ' '.join(br[:15])))
