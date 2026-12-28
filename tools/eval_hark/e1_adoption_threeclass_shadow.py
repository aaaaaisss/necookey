#!/usr/bin/env python3
"""E1実機候補の採用改善を三分類で測る影評価（2026-12-29）。

背景: big古典 exact2519/許容993/安い465/高い23、
E1実機候補(s9+segチャンクp>0.75) exact2535-2538/安い440/高い21、
影最良(先生前提) 安い399-402/高い15-16。判別器の素性・損失・較正・
3クラス等は影側で総当たり済みで全てbase以下。ここでは判別器は
現行E1のまま固定し、採用の仕方だけを変えて安い+高いを直接減らせるか見る。

実験:
  1. ハイブリッド: S9文全体margin >= 閾値ならS9文全体、未満なら
     E1 s9+segチャンク(p>0.75)出力。margin閾値 500/1000/2000/4000 の
     格子を全て報告（最良だけ拾わない）。big（文脈なしS9）・mp（文脈ありS9）
     とも同じ格子。
  2. 出典別閾値: 判別器は現行E1（s9+seg原子を合算学習）のまま、
     採用閾値だけ s9原子 0.6/0.75 × seg原子 0.6/0.75/0.85 に分ける。
     格子6条件を全て報告し、傾向で判断する（過学習注意）。
  3. pool原子追加の再確認を三分類で: s9+seg vs s9+pool5+seg
     （どちらもチャンク p>0.75、判別器は各候補集合で合算学習）。
  4. E1現行条件（s9+segチャンク p>0.75）で、古典の三分類から
     どう動いたかの遷移行列（安い→許容/exact、許容/exact→安い/高い等）。

評価: 三分類 exact/許容/安い/高い（three_class_shadow.classify、
全部かなは許容に入れず誤り側）+ 全部かな併記 + 直し/壊し生件数
（lenient判定の変化、e1 Metricsと同一）+ 壊し2倍重み付き（直し-2*壊し）。
big/mp別、seed0-2（5-fold CV、big+mp合算学習）。差分はseed対応で
E1現行との差（exact/安い+高い/高い/重み付き）を併記する。
報告用80対は使わない。原文は出力しない（集計のみ）。既定挙動は変えない。
再推論なし（既存キャッシュのみ）。

使い方: e1_adoption_threeclass_shadow.py
"""
import collections
import os
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                '..', 'eval_border'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import chip_cost_shadow as ccmod
from chip_cost_shadow import ChipCost, load_items
import e1_device_pool_shadow as e1
from ev2 import nfkc
from lattice_teacher_shadow import is_lenient
from three_class_shadow import Classifier

T0 = time.time()
SEEDS = (0, 1, 2)
CLASSES = ('exact', '許容', '安い', '高い')


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


def rng(vals):
    return f'{min(vals)}-{max(vals)}' if min(vals) != max(vals) else str(vals[0])


# ---------- 出典別閾値のチャンク採用 ----------
def chunk_out_src(it, atoms, atom_probs, th_by_source):
    """e1.chunk_out_item と同一手順で、閾値だけ出典別にする。"""
    best = {}
    for a in atoms:
        if a['protected']:
            continue
        p = atom_probs.get(id(a), 0.0)
        if p <= th_by_source[a['source']]:
            continue
        key = (a['i1'], a['i2'], nfkc(a['t_chunk']))
        if key not in best or p > best[key][0]:
            best[key] = (p, a)
    ranked = sorted(best.values(), key=lambda x: -x[0])
    taken, used = [], []
    for p, a in ranked:
        if any(a['i1'] < u2 and u1 < a['i2'] for u1, u2 in used):
            continue
        used.append((a['i1'], a['i2']))
        taken.append(a)
    while taken and e1.is_allkana(it['base'],
                                  e1.apply_atoms(it['base'], taken)):
        taken.remove(min(taken, key=lambda a: atom_probs.get(id(a), 0.0)))
    return (e1.apply_atoms(it['base'], taken) if taken else it['base']), taken


# ---------- 三分類評価 ----------
class ThreeClassEval:
    def __init__(self, data):
        ccmod.GROUP_MODE = 'bunsetsu'
        ChipCost.rank_mode = 'delta'
        self.data = data
        self.classifiers = {}
        self.base_lenient = {}
        for name in ('big', 'mp'):
            items = load_items(name)
            assert set(items) == set(data[name]), name
            self.classifiers[name] = Classifier(name, items)
            for i, it in data[name].items():
                self.base_lenient[(name, i)] = is_lenient(
                    it['base'], it['row']['exp'])

    def evaluate(self, name, outs):
        rows = self.classifiers[name].rows(outs)
        m = collections.Counter(r['main'] for r in rows)
        fix = brk = changed = 0
        for i, it in self.data[name].items():
            o = outs[i]
            if nfkc(o) == nfkc(it['base']):
                continue
            changed += 1
            ok = is_lenient(o, it['row']['exp'])
            bok = self.base_lenient[(name, i)]
            fix += ok and not bok
            brk += bok and not ok
        pairs = collections.defaultdict(list)
        for r in rows:
            if r['pair']:
                pairs[r['pair']].append(r['main'])
        return dict(
            exact=m['exact'], tol=m['許容'], cheap=m['安い'], high=m['高い'],
            err=m['安い'] + m['高い'],
            allkana=sum(r['allkana'] for r in rows),
            fix=fix, brk=brk, weighted=fix - 2 * brk, changed=changed,
            both_exact=(sum(1 for v in pairs.values()
                            if all(c == 'exact' for c in v))
                        if pairs else None),
            both_tol=(sum(1 for v in pairs.values()
                          if all(c in ('exact', '許容') for c in v))
                      if pairs else None),
            rows=rows,
        )


def fmt(label, ms_by_name, ref_by_name=None):
    """ms_by_name: name -> seed別metrics（古典等は1件）。"""
    for name in ('big', 'mp'):
        ms = ms_by_name[name]
        s = (f'{label} {name}: exact{rng([m["exact"] for m in ms])} '
             f'許容{rng([m["tol"] for m in ms])} '
             f'安い{rng([m["cheap"] for m in ms])} '
             f'高い{rng([m["high"] for m in ms])} '
             f'安い+高い{rng([m["err"] for m in ms])} '
             f'全部かな{rng([m["allkana"] for m in ms])} '
             f'直し{rng([m["fix"] for m in ms])}/壊し{rng([m["brk"] for m in ms])} '
             f'重み付き{rng([m["weighted"] for m in ms])} '
             f'変更{rng([m["changed"] for m in ms])}')
        if name == 'mp':
            s += (f' 対両側exact{rng([m["both_exact"] for m in ms])}/126'
                  f' exact+許容{rng([m["both_tol"] for m in ms])}/126')
        print(s)
        if ref_by_name is not None and len(ms) == len(ref_by_name[name]):
            diffs = []
            for m, r in zip(ms, ref_by_name[name]):
                diffs.append(
                    f'exact{m["exact"] - r["exact"]:+d}/'
                    f'安高{m["err"] - r["err"]:+d}/'
                    f'高い{m["high"] - r["high"]:+d}/'
                    f'重み{m["weighted"] - r["weighted"]:+d}')
            print(f'  └ E1現行との差（seed対応）: ' + '  '.join(diffs))


def main():
    print('E1採用改善 三分類影評価 seeds=0,1,2 5-fold CV '
          '報告用80対不使用 原文出力なし')
    data = {name: e1.load_dataset(name) for name in ('big', 'mp')}
    log('データ読み込み完了',
        {name: len(items) for name, items in data.items()})

    s9_paths, s9_atoms = e1.build_s9(data, 'sentence')
    seg_atoms = e1.build_seg_atoms(data)
    pool_paths, pool_atoms, _raw = e1.build_pool_paths(
        data, 'margin_rank', 5)
    log('候補構築完了', f's9原子{len(s9_atoms)} seg原子{len(seg_atoms)} '
        f'pool5原子{len(pool_atoms)}')

    e1_atoms = s9_atoms + seg_atoms
    pool_all_atoms = s9_atoms + pool_atoms + seg_atoms
    e1_abi = e1.atoms_by_item(e1_atoms)
    pool_abi = e1.atoms_by_item(pool_all_atoms)
    e1_probs = {seed: e1.cv_probs(e1_atoms, seed) for seed in SEEDS}
    pool_probs = {seed: e1.cv_probs(pool_all_atoms, seed) for seed in SEEDS}
    log('判別器CV完了（E1 / s9+pool5+seg）')

    ev = ThreeClassEval(data)
    log('三分類器読み込み完了')

    # --- 基準: 古典 / S9文全体 / E1現行 ---
    classical_outs = {name: {i: it['base'] for i, it in data[name].items()}
                      for name in ('big', 'mp')}
    s9whole_outs = {name: {i: it['s9']['out'] for i, it in data[name].items()}
                    for name in ('big', 'mp')}
    classical_ms = {name: [ev.evaluate(name, classical_outs[name])]
                    for name in ('big', 'mp')}
    fmt('古典1位', classical_ms)
    fmt('S9文全体（無条件）',
        {name: [ev.evaluate(name, s9whole_outs[name])]
         for name in ('big', 'mp')})

    # E1現行出力（seed別）。以降の実験の基準。
    e1_outs = {}   # (seed, name) -> outs
    for seed in SEEDS:
        for name in ('big', 'mp'):
            outs = {}
            for i, it in data[name].items():
                outs[i], _ = e1.chunk_out_item(
                    it, e1_abi.get((name, i), []), e1_probs[seed], 0.75)
            e1_outs[(seed, name)] = outs
    e1_ms = {name: [ev.evaluate(name, e1_outs[(seed, name)])
                    for seed in SEEDS] for name in ('big', 'mp')}
    fmt('E1現行 s9+segチャンク p>0.75', e1_ms)
    log('基準評価完了')

    # --- 1. ハイブリッド（margin格子を全報告） ---
    print('== 1. ハイブリッド: margin>=閾値でS9文全体、未満でE1現行')
    for name in ('big', 'mp'):
        parts = []
        for th in (500, 1000, 2000, 4000):
            n_sw = sum(1 for it in data[name].values()
                       if it['s9']['margin'] >= th)
            n_diff = sum(1 for it in data[name].values()
                         if it['s9']['margin'] >= th
                         and nfkc(it['s9']['out']) != nfkc(it['base']))
            parts.append(f'>={th}: {n_sw}件(古典と異なる{n_diff})')
        print(f'  {name} margin分布 ' + ' '.join(parts)
              + f' / 全{len(data[name])}件')
    for th in (500, 1000, 2000, 4000):
        ms_by_name = {}
        for name in ('big', 'mp'):
            ms = []
            for seed in SEEDS:
                outs = {
                    i: (it['s9']['out'] if it['s9']['margin'] >= th
                        else e1_outs[(seed, name)][i])
                    for i, it in data[name].items()}
                ms.append(ev.evaluate(name, outs))
            ms_by_name[name] = ms
        fmt(f'ハイブリッド margin>={th}', ms_by_name, ref_by_name=e1_ms)
    log('実験1完了')

    # --- 2. 出典別閾値（格子6条件を全報告） ---
    print('== 2. 出典別閾値（判別器はE1現行のまま、採用閾値のみ分離）')
    for s9_th in (0.6, 0.75):
        for seg_th in (0.6, 0.75, 0.85):
            ms_by_name = {}
            for name in ('big', 'mp'):
                ms = []
                for seed in SEEDS:
                    outs = {}
                    for i, it in data[name].items():
                        outs[i], _ = chunk_out_src(
                            it, e1_abi.get((name, i), []), e1_probs[seed],
                            {'s9': s9_th, 'seg': seg_th})
                    ms.append(ev.evaluate(name, outs))
                ms_by_name[name] = ms
            fmt(f'出典別 s9>{s9_th} seg>{seg_th}', ms_by_name,
                ref_by_name=e1_ms)
    log('実験2完了')

    # --- 3. pool原子追加の再確認 ---
    print('== 3. pool原子追加（チャンク p>0.75、判別器は各集合で学習）')
    fmt('s9+seg（=E1現行）', e1_ms)
    pool_ms = {}
    for name in ('big', 'mp'):
        ms = []
        for seed in SEEDS:
            outs = {}
            for i, it in data[name].items():
                outs[i], _ = e1.chunk_out_item(
                    it, pool_abi.get((name, i), []), pool_probs[seed], 0.75)
            ms.append(ev.evaluate(name, outs))
        pool_ms[name] = ms
    fmt('s9+pool5+seg', pool_ms, ref_by_name=e1_ms)
    log('実験3完了')

    # --- 4. E1現行の遷移内訳（古典 -> E1） ---
    print('== 4. 遷移内訳 古典 -> E1現行（seed0-2の範囲）')
    for name in ('big', 'mp'):
        base_rows = {r['id']: r for r in classical_ms[name][0]['rows']}
        trans = collections.defaultdict(list)  # (from,to) -> seed別件数
        agg = collections.defaultdict(list)
        for seed in SEEDS:
            cnt = collections.Counter()
            for r in e1_ms[name][seed]['rows']:
                cnt[(base_rows[r['id']]['main'], r['main'])] += 1
            for frm in CLASSES:
                for to in CLASSES:
                    trans[(frm, to)].append(cnt[(frm, to)])
            agg['安い→許容/exact'].append(
                cnt[('安い', '許容')] + cnt[('安い', 'exact')])
            agg['高い→許容/exact'].append(
                cnt[('高い', '許容')] + cnt[('高い', 'exact')])
            agg['高い→安い'].append(cnt[('高い', '安い')])
            agg['許容/exact→安い/高い'].append(
                cnt[('許容', '安い')] + cnt[('許容', '高い')]
                + cnt[('exact', '安い')] + cnt[('exact', '高い')])
            agg['安い→高い'].append(cnt[('安い', '高い')])
            agg['許容→exact'].append(cnt[('許容', 'exact')])
            agg['exact→許容'].append(cnt[('exact', '許容')])
        print(f'  {name} 遷移行列（行=古典, 列=E1現行）')
        print('    ' + ' '.join(f'{c:>9}' for c in CLASSES))
        for frm in CLASSES:
            print(f'    {frm:>4} ' + ' '.join(
                f'{rng(trans[(frm, to)]):>9}' for to in CLASSES))
        print(f'  {name} 要約: ' + ' '.join(
            f'{k} {rng(v)}' for k, v in agg.items()))
    log('完了')


if __name__ == '__main__':
    main()
