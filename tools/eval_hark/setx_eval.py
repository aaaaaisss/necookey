#!/usr/bin/env python3
"""setx_eval.py BASE NEW SET SETFILE [--private] : 画面ありセット（id split context reading expected screen、_b=画面なし）を
種類別に base→new で比べる。--private では文字列を出さず id と判定だけ（訂正ログは私的データ）。"""
import sys, os, collections
sys.path.insert(0, '/workspace/work/necookey-overnight-1209/tools')
from ev3 import load_meta, final_tops, judge
D = '/workspace/work/nk-port-eval/dump'
B, N, S, F = sys.argv[1:5]; priv = '--private' in sys.argv
kinds = {l.split('\t')[0]: l.split('\t')[1] for l in open(F, encoding='utf-8') if not l.startswith('#') and l.strip()}
m = load_meta(F)
tb = final_tops(os.path.join(D, B, S)); tn = final_tops(os.path.join(D, N, S))
c = collections.Counter(); fix = []; brk = []; chg = []
for i, v in m.items():
    k = kinds[i]
    jb = judge(tb.get(i, ''), v['exp']); jn = judge(tn.get(i, ''), v['exp'])
    c[k + 'n'] += 1; c[k + 'b'] += jb['exact']; c[k + 'e'] += jn['exact']
    c[k + 'lb'] += jb['lenient']; c[k + 'ln'] += jn['lenient']
    if tb.get(i) != tn.get(i):
        c[k + 'chg'] += 1
        rec = i if priv else '%s:%s→%s' % (i, tb.get(i), tn.get(i))
        if jn['exact'] and not jb['exact']: fix.append(rec)
        elif jb['exact'] and not jn['exact']: brk.append(rec)
        else: chg.append(rec + ('' if priv else '(期待 %s)' % '|'.join(v['exp'])))
    if not k == 'base' and (i + '_b') in m and tn.get(i) != tn.get(i + '_b'): c[k + 'scr'] += 1
for k in sorted(set(kinds.values())):
    print('%-5s n=%2d exact %2d→%2d lenient %2d→%2d 変化 %d 画面なしとの違い(new) %d' % (
        k, c[k + 'n'], c[k + 'b'], c[k + 'e'], c[k + 'lb'], c[k + 'ln'], c[k + 'chg'], c[k + 'scr']))
print('直し %d: %s' % (len(fix), ' '.join(fix)))
print('壊し %d: %s' % (len(brk), ' '.join(brk)))
print('その他の変化 %d: %s' % (len(chg), ' '.join(chg)))
