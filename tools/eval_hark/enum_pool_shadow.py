#!/usr/bin/env python3
"""enum_pool_shadow.py SET.tsv BASE_PREFIX PREFIX... : enum_cut 側 pool 列挙/順位付けの影測定集計。

各 PREFIX.pool.tsv（RootMeasureTest 出力）を基準 BASE と比べ、exact / oracle（pool内）/
カテゴリ / 誤り・高い（repair_cost）/ 全部かな化 / 最終1位の直し・壊し（壊し2倍）/ 実行時間
（PREFIX.log の JUnit Time）を出す。報告用80対は使わない（big 4000 / 最小対調整用のみ）。
判定は root_measure.py と同じ（lenient + 全部かな化を誤り側）。
"""
import collections
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'eval_border'))
from ev2 import load_meta  # noqa: E402
from repair_cost import repair_cost  # noqa: E402
from root_measure import is_all_kana_escape, is_exact, state  # noqa: E402


def load(prefix):
    d = {}
    for line in open(os.path.expanduser(prefix + '.pool.tsv'), encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) >= 7 and f[0] != 'id':
            d[f[0]] = f
    return d


def elapsed(prefix):
    try:
        log = open(os.path.expanduser(prefix + '.log'), encoding='utf-8', errors='ignore').read()
    except OSError:
        return None
    m = re.findall(r'^Time: ([\d.]+)', log, re.M)
    return float(m[-1]) if m else None


def summarize(name, d, meta):
    ids = [i for i in meta if i in d]
    exact = sum(is_exact(d[i][6], meta[i]['exp']) for i in ids)
    cats = collections.Counter(d[i][1] for i in ids)
    err = [i for i in ids if state(d[i][6], meta[i]['exp']) != 'ok']
    rc = collections.Counter(repair_cost(d[i][6], meta[i]['exp'], int(d[i][3])) for i in err)
    kana = sum(is_all_kana_escape(d[i][6], meta[i]['exp']) for i in ids)
    t = elapsed(name)
    print(f"{os.path.basename(name)}: n={len(ids)} exact={exact} oracle={cats.get('pool', 0)} "
          f"({cats.get('pool', 0) / len(ids):.2%}) cats={dict(sorted(cats.items()))} "
          f"誤り={len(err)} 高い={rc.get('high', 0)} 中={rc.get('medium', 0)} 安い={rc.get('cheap', 0)} "
          f"全部かな={kana}" + (f" time={t:.0f}s" if t is not None else ""))
    return ids


def main():
    meta = load_meta(sys.argv[1])
    base_name, names = sys.argv[2], sys.argv[3:]
    base = load(base_name)
    summarize(base_name, base, meta)
    for name in names:
        d = load(name)
        summarize(name, d, meta)
        fix = brk = neu = 0
        examples = []
        for i, f in d.items():
            if i not in base or base[i][6] == f[6]:
                continue
            exp = meta[i]['exp']
            a, b = state(base[i][6], exp), state(f[6], exp)
            if a != 'ok' and b == 'ok':
                fix += 1
                examples.append(('直し', i, base[i][6], f[6], exp[0]))
            elif a == 'ok' and b != 'ok':
                brk += 1
                examples.append(('壊し', i, base[i][6], f[6], exp[0]))
            else:
                neu += 1
        # 基準で enum_cut だった件の行方（oracle 入りしたか）
        ec = [i for i, f in base.items() if f[1] == 'enum_cut' and i in d]
        dest = collections.Counter(d[i][1] for i in ec)
        print(f"  vs {os.path.basename(base_name)}: 直し={fix} 壊し={brk} 中立変化={neu} "
              f"重み付き={fix - 2 * brk:+d} | 基準enum_cut{len(ec)}件の行方={dict(sorted(dest.items()))}")
        for e in examples[:10]:
            print('   ', e)


if __name__ == '__main__':
    main()
