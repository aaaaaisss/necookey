#!/usr/bin/env python3
"""E1 oracle と最小対 E1 の明示（Hark検証指摘3）。

実機で作れる候補（古典1位 + S9 1位 + 停止時pool再結合 + 区間原子）の中に
正解がある率（oracle）と、判別器採用後の exact を並べ、
「候補が無いのか、判定が拾えていないのか」を切り分ける。
big（左文脈なし）だけでなく最小対（左+画面、対両側）も出す。
Exner先生経路・先生素性は入れない。報告用80対は不使用。原文は出さない。

使い方: e1_oracle_shadow.py
"""
import collections
import os
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                '..', 'eval_border'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from ev2 import nfkc
from e1_device_pool_shadow import (Metrics, atoms_by_item, build_pool_paths,
                                   build_s9, build_seg_atoms, chunk_out_item,
                                   cv_probs, fmt_ms, load_dataset, paths_by_item)
from lattice_teacher_shadow import is_exact, is_high, is_lenient

T0 = time.time()


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


def reach_item(it, atoms):
    """古典表記+原子の非重複組合せで exact に届くか（保護原子は除く）。"""
    base = it['base']
    by_start = collections.defaultdict(list)
    for a in atoms:
        if not a['protected']:
            by_start[a['i1']].append(a)
    for gold in it['row']['exp']:
        g = nfkc(gold)
        seen, stack = {(0, 0)}, [(0, 0)]
        while stack:
            pos, gi = stack.pop()
            if pos == len(base) and gi == len(g):
                return True
            if pos >= len(base):
                continue
            if gi < len(g) and nfkc(base[pos]) == g[gi]:
                st = (pos + 1, gi + 1)
                if st not in seen:
                    seen.add(st)
                    stack.append(st)
            for a in by_start.get(pos, []):
                t = nfkc(a['t_chunk'])
                if g.startswith(t, gi):
                    st = (a['i2'], gi + len(t))
                    if st not in seen:
                        seen.add(st)
                        stack.append(st)
    return False


def oracle_report(data, name, label, atoms, path_surfaces):
    """atoms: 原子組合せoracle、path_surfaces: {id: [表記]} 文全体候補oracle。"""
    items = data[name]
    abi = atoms_by_item(atoms)
    exact = lenient_lb = high_n = high_exact = 0
    path_exact = path_lenient = 0
    per_item = {}
    for i, it in items.items():
        ok = reach_item(it, abi.get((name, i), []))
        per_item[i] = ok
        exact += ok
        # 原子組合せの lenient oracle は下限（exact到達 or 古典lenient）。
        lenient_lb += ok or is_lenient(it['base'], it['row']['exp'])
        if is_high(it['base'], it['row']['exp'], it['pool']['rank']):
            high_n += 1
            high_exact += ok
        surfaces = path_surfaces.get(i, [])
        path_exact += any(is_exact(s, it['row']['exp']) for s in surfaces)
        path_lenient += any(is_lenient(s, it['row']['exp']) for s in surfaces)
    both = None
    if name == 'mp':
        pairs = collections.defaultdict(list)
        for i, it in items.items():
            pairs[it['row']['pair']].append(per_item[i])
        both = sum(1 for v in pairs.values() if len(v) == 2 and all(v))
    print(f'  {label} {name}: 原子組合せexact oracle {exact}/{len(items)} '
          f'lenient下限 {lenient_lb} 旧高い{high_n}中到達 {high_exact} '
          f'文全体候補exact oracle {path_exact} lenient {path_lenient}'
          + (f' 対両側oracle {both}/126' if both is not None else ''))
    return exact, both


def main():
    print('E1 oracle（実機候補のみ、Exnerなし）報告用80対不使用')
    data = {name: load_dataset(name) for name in ('big', 'mp')}
    metrics = Metrics(data)
    for name, items in data.items():
        fmt_ms('古典', [metrics(name, {i: it['base']
                                      for i, it in items.items()})], name)
        fmt_ms('S9文全体（無条件）',
               [metrics(name, {i: it['s9']['out']
                               for i, it in items.items()})], name)
    log('データ読み込み完了')
    s9_paths, s9_atoms = build_s9(data, 'sentence')
    pool_paths, pool_atoms, _ = build_pool_paths(data, 'margin_rank', 5)
    seg_atoms = build_seg_atoms(data)
    log('候補構築完了')

    def surfaces(paths, extra_s9=False):
        out = collections.defaultdict(list)
        for name, items in data.items():
            for i, it in items.items():
                out[(name, i)].append(it['base'])
                if extra_s9:
                    out[(name, i)].append(it['s9']['out'])
        for p in paths:
            out[(p['dataset'], p['id'])].append(p['surf'])
        return out

    combos = [
        ('s9原子', s9_atoms, surfaces(s9_paths, extra_s9=True)),
        ('pool5原子', pool_atoms, surfaces(pool_paths)),
        ('seg原子', seg_atoms, surfaces([])),
        ('s9+seg原子', s9_atoms + seg_atoms, surfaces(s9_paths, extra_s9=True)),
        ('s9+pool5+seg原子', s9_atoms + pool_atoms + seg_atoms,
         surfaces(s9_paths + pool_paths, extra_s9=True)),
    ]
    oracle = {}
    print('== E1 oracle（候補の中に正解があるか）')
    for label, atoms, surf in combos:
        for name in ('big', 'mp'):
            sub_surf = {i: surf.get((name, i), []) for i in data[name]}
            oracle[(label, name)] = oracle_report(
                data, name, label, atoms, sub_surf)

    # 採用後（判別器 p>0.75、3seed）と oracle の差 = 判定が拾えていない分。
    print('== 採用後 vs oracle（候補不足か判定不足か）')
    for label, atoms in (('s9+seg', s9_atoms + seg_atoms),
                         ('s9+pool5+seg', s9_atoms + pool_atoms + seg_atoms)):
        abi = atoms_by_item(atoms)
        for name in ('big', 'mp'):
            ms = []
            for seed in (0, 1, 2):
                probs = cv_probs(atoms, seed)
                outs = {}
                for i, it in data[name].items():
                    outs[i], _ = chunk_out_item(
                        it, abi.get((name, i), []), probs, 0.75)
                ms.append(metrics(name, outs))
            fmt_ms(f'E1 {label} チャンク p>0.75', ms, name)
            base_exact = sum(is_exact(it['base'], it['row']['exp'])
                             for it in data[name].values())
            o_exact, o_both = oracle[(label + '原子', name)]
            adopted = [m['exact'] for m in ms]
            print(f'    {name}: 古典exact {base_exact} -> 採用 {min(adopted)}-{max(adopted)} '
                  f'/ oracle {o_exact}（候補の伸びしろ {o_exact - base_exact}、'
                  f'判定で落としている分 {o_exact - max(adopted)}-{o_exact - min(adopted)}）'
                  + (f' 対両側 採用 {min(m["both"] for m in ms)}-{max(m["both"] for m in ms)}'
                     f' / oracle {o_both}' if name == 'mp' else ''))
    log('完了')


if __name__ == '__main__':
    main()
