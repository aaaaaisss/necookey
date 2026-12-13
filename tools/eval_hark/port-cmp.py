#!/usr/bin/env python3
"""port-cmp.py BASE NEW : nk-port-eval/dump の 2 つを比べる（in/reg/dia/dev 誤漢字・exact・variant、corr conv、画面セット、名前セット）。"""
import sys, os, subprocess
sys.path.insert(0, '/workspace/work/necookey-overnight-1209/tools')
B, N = sys.argv[1:3]; D = '/workspace/work/nk-port-eval/dump'; S = '/workspace/work/necookey-overnight-1209/sets'
T = '/workspace/work/necookey-overnight-1209/tools'; up = '/workspace/work/bin/up_cmp.py'
def run(*a): print(subprocess.run(['python3', *a], capture_output=True, text=True).stdout.rstrip())
print('#### %s → %s' % (B, N))
if not os.path.isdir(os.path.join(D, N, 'in')): print('dump missing'); sys.exit()
for s in ('in', 'reg', 'dia', 'dev'): run(up, D + '/' + B, D + '/' + N, s, S + '/' + s + '.tsv')
run(up, D + '/' + B, D + '/' + N, 'corr', '/workspace/work/nk-corr-eval/sets/corr.tsv', 'conv')
run(T + '/gate_cmp.py', D + '/' + B, D + '/' + N, 'in', 'reg', 'dia', 'dev')
print('-- screen (%s)' % N); run(T + '/screen_eval.py', D + '/' + N)
print('-- names (%s)' % N); run(T + '/names_eval.py', D + '/' + N, 'names')
print('-- corr ana (%s)' % N); run('/workspace/work/nk-corr-eval/ana.py', D + '/' + N)
print('-- hai probe (%s)' % N)
from ev3 import final_tops
sys.path.insert(0, T)
for k, v in sorted(final_tops(os.path.join(D, N, 'hai'), 'classical').items()): print(' ', k, v)
lg = '/workspace/work/logs/pe-%s.log' % N
if os.path.exists(lg):
    print('-- tests'); print(subprocess.run("grep -E 'FAILED|tests completed|BUILD ' " + lg, shell=True, capture_output=True, text=True).stdout.rstrip())
x = '/workspace/work/nk-corr/app/build/test-results/testFullStandardDebugUnitTest/TEST-com.kazumaproject.markdownhelperkeyboard.converter.quality.CorrectionRankEvalTest.xml'
if os.path.exists(x):
    print('-- 学習評価 (%s)' % N); print(subprocess.run("grep -o 'learning [0-9][^<]*' " + x, shell=True, capture_output=True, text=True).stdout.rstrip())
