#!/usr/bin/env python3
"""calib_summary.py SET.tsv BASE_PREFIX PREFIX...: コスト校正グリッドの1行集計。
exact/誤漢字/全部かな化/高い誤り/oracle と、基準比の直し/壊し（新基準 state）・重み付き。
2次チェックは別途目視（ここは生件数）。"""
import sys, os, collections
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'eval_border'))
from ev2 import load_meta
from root_measure import is_exact, is_lenient, is_all_kana_escape, state
from repair_cost import repair_cost, summarize as repair_summarize


def load_pool(prefix):
    d = {}
    for line in open(prefix + '.pool.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) >= 7 and f[0] != 'id':
            d[f[0]] = dict(cat=f[1], rank=int(f[3]), final=f[6])
    return d


def main():
    meta = load_meta(sys.argv[1])
    base = load_pool(sys.argv[2])
    for prefix in sys.argv[3:]:
        pool = load_pool(prefix)
        ids = [i for i in meta if i in pool]
        exact = sum(is_exact(pool[i]['final'], meta[i]['exp']) for i in ids)
        wrong = sum(not is_lenient(pool[i]['final'], meta[i]['exp']) for i in ids)
        allk = sum(is_all_kana_escape(pool[i]['final'], meta[i]['exp']) for i in ids)
        err = [i for i in ids if state(pool[i]['final'], meta[i]['exp']) != 'ok']
        rc = repair_summarize(repair_cost(pool[i]['final'], meta[i]['exp'], pool[i]['rank']) for i in err)
        cats = collections.Counter(pool[i]['cat'] for i in ids)
        fix = brk = 0
        for i in ids:
            if i not in base:
                continue
            sa = state(base[i]['final'], meta[i]['exp'])
            sb = state(pool[i]['final'], meta[i]['exp'])
            if sa == 'ng' and sb == 'ok':
                fix += 1
            elif sa == 'ok' and sb in ('ng', 'allkana'):
                brk += 1
        print(f"{os.path.basename(prefix):28s} exact={exact} 誤={wrong} 全部かな={allk} "
              f"高い={rc.get('high',0)} 安い={rc.get('cheap',0)} 中={rc.get('medium',0)} "
              f"oracle={cats.get('pool',0)/len(ids):.2%} absent={cats.get('absent',0)} "
              f"beam={cats.get('beam',0)} enum={cats.get('enum_cut',0)} rank50={cats.get('rank50',0)} "
              f"基準比 直し={fix} 壊し={brk} 重み付き={fix-2*brk:+d}")


if __name__ == '__main__':
    main()
