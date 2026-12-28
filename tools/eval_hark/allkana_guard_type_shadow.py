#!/usr/bin/env python3
"""全部かなガードの表記型別影評価（2026-12-28）。

既定挙動は変えない。報告用80対は使わない。再推論なし
（Exner latfbキャッシュ再利用）。基盤は進捗11/12の影候補
intr_neu025_atoms（cands/pcands=base_intr、atoms=中立罰則0.25、
判別器5-fold CV x 3seed、p>0.75主・事前固定、原子DPボーナス0.5）。
古典 big exact2519/高い90/全部かな60、mp対両側19/126。

現行全部かなガード: 古典に漢字があり候補結果に漢字が無い文を
経路候補（pcands）から外し、部分採用DPの結果が全部かななら
確率の低い原子から落とす。チャンクfallback（boundary_outs）には
ガードが無い。

ここではガード述語を表記型で緩和/強化して差し替える:
- 緩和: 結果にカタカナがある（カタカナ語はかな逃げでない）/
  古典の漢字が1字だけ / 読みが短い / 画面に結果表記がある（相手表記）等
- 強化: 漢字が1字でも減る結果を弾く / 漢字が2字以上減る・全部消えるを弾く /
  ひらがな比率が高い結果を弾く / チャンクfallbackにも累積ガードを付ける
型は実行時に判定可能なもの（古典・候補・読み・画面）だけを使う。
正解表記の型は内訳分析にのみ使う。

あわせて (a) 古典全部かな60件の型別内訳と候補での救済可能性、
(b) 現行ガードで弾かれている経路候補の型別ラベル内訳、
(c) 採用結果の漢字減少の型別内訳を出す。

事後スイープの選択バイアス: 型別条件の格子は結果を見て選んだ最良点を
既定化根拠にしない。効く方向/壊れる方向の切り分けが目的。
"""
import collections
import math
import os
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np  # noqa: E402
from boundary_free_shadow import boundary_outs, load_data  # noqa: E402
from bundle_partial_probe import (apply_replacements, build_bundles,  # noqa: E402
                                  build_pcands_with_chunks, is_allkana_result,
                                  logit)
from chunk_diff_shadow import sentence_metrics  # noqa: E402
from constrained_viterbi_shadow import (build_base,  # noqa: E402
                                       build_neighborhood_candidates)
from ev2 import nfkc  # noqa: E402
from intr_neutral_shadow import cv_probs  # noqa: E402
from lattice_teacher_shadow import is_exact, is_lenient  # noqa: E402
from minimal_pairs import kana_kind  # noqa: E402
from multi_teacher_shadow import KANJI  # noqa: E402
from source_free_signal_shadow import ATTRS, INTR_FN, AttrData  # noqa: E402
from teacher_bundle_shadow import apply_custom_offset, whole_outs_coef  # noqa: E402
from teacher_score_probe import build_phi, phi_offset, prepare_items, train_oof  # noqa: E402

T0 = time.time()
KATA = re.compile(r'[ァ-ヺ]')
HIRA = re.compile(r'[ぁ-ゖ]')


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


def kanji_count(s):
    return sum(1 for c in s if KANJI.search(c))


def surf_type(s):
    """表記型: 漢字語/かな語/カタカナ語/混在（漢字+かな）/その他。"""
    k = kanji_count(s)
    h = len(HIRA.findall(s))
    t = len(KATA.findall(s))
    if k and h:
        return '混在(漢字+かな)'
    if k and t:
        return '混在(漢字+カタ)'
    if k:
        return '漢字語'
    if t and not h:
        return 'カタカナ語'
    if h and not t:
        return 'かな語'
    if h and t:
        return '混在(かな+カタ)'
    return 'その他'


# ---------- ガード述語（True=弾く） ----------
def g_current(it, surf):
    return is_allkana_result(it, surf)


def g_none(it, surf):
    return False


def g_relax_kata(it, surf):
    # 結果にカタカナがあれば全部かな逃げとみなさない
    return g_current(it, surf) and not KATA.search(surf)


def g_relax_kanji1(it, surf):
    return g_current(it, surf) and kanji_count(it['base']) > 1


def g_relax_short(it, surf):
    return g_current(it, surf) and it['n'] > 8


def g_relax_kata_kanji1(it, surf):
    return g_current(it, surf) and not KATA.search(surf) \
        and kanji_count(it['base']) > 1


def g_relax_screen(it, surf):
    # 画面（相手表記）に結果そのものがある場合は同調として許す
    screen = it['row'].get('screen') or ''
    return g_current(it, surf) and not (surf and surf in screen)


def g_strong_loss_any(it, surf):
    return kanji_count(surf) < kanji_count(it['base'])


def g_strong_loss2(it, surf):
    return g_current(it, surf) or \
        kanji_count(it['base']) - kanji_count(surf) >= 2


def g_strong_hira_ratio(it, surf):
    if g_current(it, surf):
        return True
    core = [c for c in surf if HIRA.search(c) or KANJI.search(c)
            or KATA.search(c)]
    if not core or kanji_count(it['base']) < 2:
        return False
    return len(HIRA.findall(surf)) / len(core) >= 0.8


GUARDS = [
    ('現行', g_current, False),
    ('ガードなし', g_none, False),
    ('緩和:カタカナ許容', g_relax_kata, False),
    ('緩和:古典漢字1字許容', g_relax_kanji1, False),
    ('緩和:読み8字以下許容', g_relax_short, False),
    ('緩和:カタor漢字1字', g_relax_kata_kanji1, False),
    ('緩和:画面表記一致許容', g_relax_screen, False),
    ('強化:漢字減少は全て弾く', g_strong_loss_any, False),
    ('強化:漢字2字以上減少を弾く', g_strong_loss2, False),
    ('強化:ひらがな比率0.8以上を弾く', g_strong_hira_ratio, False),
    ('強化:チャンクfallbackにも現行ガード', g_current, True),
    ('緩和カタ+強化漢字2字減少',
     lambda it, s: g_strong_loss2(it, s) and not KATA.search(s), False),
]


# ---------- ガード差し替え版の採用 ----------
def chunk_outs_guarded(items, probs, th, guard_fn):
    """boundary_outs の貪欲選択に累積ガードを付けた版。"""
    outs = {}
    for i, it in items.items():
        ranked = sorted(
            ((probs.get(id(ch), 0.0), ch) for ch in it['cands']
             if probs.get(id(ch), 0.0) > th),
            key=lambda x: -x[0])
        taken, used = [], [False] * len(it['classical'])
        for p, ch in ranked:
            if any(used[ci] for ci in range(ch['ci'], ch['cj'])):
                continue
            trial_take = {c['ci']: c for c in taken + [ch]}
            parts, ci = [], 0
            while ci < len(it['classical']):
                if ci in trial_take:
                    parts.append(trial_take[ci]['t_surf'])
                    ci = trial_take[ci]['cj']
                else:
                    parts.append(it['classical'][ci][2])
                    ci += 1
            if guard_fn(it, ''.join(parts)):
                continue
            for ci in range(ch['ci'], ch['cj']):
                used[ci] = True
            taken.append(ch)
        take = {ch['ci']: ch for ch in taken}
        parts, ci = [], 0
        while ci < len(it['classical']):
            if ci in take:
                parts.append(take[ci]['t_surf'])
                ci = take[ci]['cj']
            else:
                parts.append(it['classical'][ci][2])
                ci += 1
        outs[i] = ''.join(parts)
    return outs


def partial_dp_outs_guarded(items, path_probs, atom_probs, th, bonus,
                            chunk_outs_map, guard_fn):
    """bundle_partial_probe.partial_dp_outs のガード差し替え版。"""
    outs = {}
    stats = collections.Counter()
    for i, it in items.items():
        cands = [c for c in it['pcands'] if not guard_fn(it, c['surf'])]
        best = max(cands, key=lambda c: path_probs.get(id(c), 0.0),
                   default=None)
        if best is None or path_probs.get(id(best), 0.0) <= th:
            outs[i] = chunk_outs_map[i]
            stats['fallback_no_path'] += 1
            continue
        dcs = best['dchunks']
        atom_p = []
        for dc in dcs:
            atom = it['atom_by_key'].get(
                (dc['s'], dc['e'], nfkc(dc['t_surf'])))
            atom_p.append(atom_probs.get(id(atom), 0.5)
                          if atom is not None else 0.5)
        states = {False: (0.0, ())}
        for idx, p in enumerate(atom_p):
            new_states = {}
            for prev_taken, (val, taken) in states.items():
                cur = new_states.get(False)
                if cur is None or val > cur[0]:
                    new_states[False] = (val, taken)
                v = val + logit(p) + (bonus if prev_taken else 0.0)
                cur = new_states.get(True)
                if cur is None or v > cur[0]:
                    new_states[True] = (v, taken + (idx,))
            states = new_states
        _, taken = max(states.values(), key=lambda x: x[0])
        if not taken:
            outs[i] = chunk_outs_map[i]
            stats['fallback_empty_subset'] += 1
            continue
        taken = list(taken)
        applied = apply_replacements(
            it, [(dcs[k]['s'], dcs[k]['e'], dcs[k]['t_surf'])
                 for k in taken])
        while applied is not None and guard_fn(it, applied) and taken:
            drop = min(taken, key=lambda k: atom_p[k])
            taken.remove(drop)
            stats['guard_drop_atom'] += 1
            applied = apply_replacements(
                it, [(dcs[k]['s'], dcs[k]['e'], dcs[k]['t_surf'])
                     for k in taken]) if taken else None
        if not taken or applied is None:
            outs[i] = chunk_outs_map[i]
            stats['fallback_after_guard'] += 1
            continue
        outs[i] = applied
        stats['full' if len(taken) == len(dcs) else 'proper'] += 1
    return outs, stats


# ---------- 型別内訳 ----------
def breakdowns(data, probs_by_attr):
    print('== 型別内訳')
    for name in ('big', 'mp'):
        items = data[name]
        # (a) 古典全部かな（正解に漢字があり古典が全部かな）
        ak = [(i, it) for i, it in items.items()
              if kana_kind(it['base'], it['row']['exp']) == 'all']
        by_exp = collections.Counter(
            surf_type(it['row']['exp'][0]) for _, it in ak)
        by_len = collections.Counter(
            '読み<=8' if it['n'] <= 8 else '読み9-16' if it['n'] <= 16
            else '読み17+' for _, it in ak)
        # 候補（pcands/cands組合せは見ず単独）で exact に届くか
        pc_exact = sum(1 for _, it in ak
                       if any(is_exact(c['surf'], it['row']['exp'])
                              for c in it['pcands']))
        pc_exact_guarded = sum(
            1 for _, it in ak
            if any(is_exact(c['surf'], it['row']['exp'])
                   and not g_current(it, c['surf']) for c in it['pcands']))
        print(f'{name} 古典全部かな{len(ak)}件 正解型={dict(by_exp)} '
              f'読み長={dict(by_len)} 経路候補にexactあり={pc_exact} '
              f'（ガード通過exactあり={pc_exact_guarded}）')
        # (b) 現行ガードで弾かれる経路候補の型別ラベル
        blocked = collections.Counter()
        blocked_p = collections.Counter()
        for i, it in items.items():
            for c in it['pcands']:
                if not g_current(it, c['surf']):
                    continue
                key = (f"古典漢字{kanji_count(it['base'])}"
                       if kanji_count(it['base']) <= 2 else '古典漢字3+',
                       surf_type(c['surf']), c['label'])
                blocked[key] += 1
                p = np.mean([probs_by_attr['pcands'][seed].get(id(c), 0.0)
                             for seed in range(3)])
                if p > 0.75:
                    blocked_p[key] += 1
        print(f'{name} ガードで弾かれる経路候補（型×ラベル 1=直し/0=壊し/-1=中立）:')
        for key in sorted(blocked):
            print(f'    {key}: {blocked[key]}件 '
                  f'(平均p>0.75: {blocked_p[key]}件)')
        # (c) ガード通過候補の漢字減少型別ラベル（強化ガードの対象）
        loss = collections.Counter()
        loss_p = collections.Counter()
        for i, it in items.items():
            for c in it['pcands']:
                if g_current(it, c['surf']):
                    continue
                d = kanji_count(it['base']) - kanji_count(c['surf'])
                if d <= 0:
                    continue
                key = (f'漢字減少{d}' if d <= 2 else '漢字減少3+',
                       surf_type(c['surf']), c['label'])
                loss[key] += 1
                p = np.mean([probs_by_attr['pcands'][seed].get(id(c), 0.0)
                             for seed in range(3)])
                if p > 0.75:
                    loss_p[key] += 1
        print(f'{name} ガード通過だが漢字が減る経路候補:')
        for key in sorted(loss):
            print(f'    {key}: {loss[key]}件 (平均p>0.75: {loss_p[key]}件)')


def rng(ms, key):
    vals = [m[key] for m in ms]
    return f'{min(vals)}-{max(vals)}' if min(vals) != max(vals) \
        else str(vals[0])


def main():
    data = load_data()
    prepare_items(data)
    f_base, _ = build_phi(data, 'base')
    w_margin = train_oof(data, 'base', f_dim=f_base, margin_c=0.2)
    for items in data.values():
        for it in items.values():
            it['_margin_off'] = phi_offset(it, 'base', w_margin[it['_fold']])
    apply_custom_offset(data, lambda it: it['_margin_off'])
    build_base(data)
    build_neighborhood_candidates(data, 'both')
    build_pcands_with_chunks(data)
    build_bundles(data)
    log('候補構築完了')
    intr_names = {}
    for attr in ATTRS:
        for items in data.values():
            for it in items.values():
                intr_names[attr] = INTR_FN[attr](it)
    whole = whole_outs_coef(data, -0.30)
    attr_data = {attr: AttrData(data, attr) for attr in ATTRS}
    specs = {attr: ('base_intr', 2.0, 0.25 if attr == 'atoms' else None)
             for attr in ATTRS}
    probs_by_attr = {}
    for attr in ATTRS:
        matrix_config, brk_w, neu_w = specs[attr]
        probs_by_attr[attr] = {
            seed: cv_probs(attr_data[attr], matrix_config,
                           intr_names[attr], seed, brk_w, neu_w)
            for seed in range(3)}
        log(f'判別器学習 {attr} 完了（neu025_atoms構成）')

    breakdowns(data, probs_by_attr)

    print('== ガード型別変種（p>0.75主、3seed範囲）')
    for label, guard_fn, guard_chunk in GUARDS:
        for th in (0.75, 0.5):
            dp_ms, sw_ms = {}, []
            for name in ('big', 'mp'):
                ms = []
                for seed in range(3):
                    if guard_chunk:
                        chunk_outs = chunk_outs_guarded(
                            data[name], probs_by_attr['cands'][seed], th,
                            guard_fn)
                    else:
                        chunk_outs, _ = boundary_outs(
                            data[name], probs_by_attr['cands'][seed], th)
                    outs, _ = partial_dp_outs_guarded(
                        data[name], probs_by_attr['pcands'][seed],
                        probs_by_attr['atoms'][seed], th, bonus=0.5,
                        chunk_outs_map=chunk_outs, guard_fn=guard_fn)
                    ms.append(sentence_metrics(name, data[name], outs))
                    if name == 'big':
                        big_outs = outs
                    else:
                        # 切替: big=DP / mp=先生文全体coef-0.30
                        tot = collections.Counter()
                        for nm, o in (('big', big_outs), ('mp', whole['mp'])):
                            m = sentence_metrics(nm, data[nm], o)
                            for k in ('exact', 'high', 'allkana', 'fix',
                                      'brk', 'weighted'):
                                tot[k] += m[k]
                        sw_ms.append(dict(tot))
                dp_ms[name] = ms
            tag = '主' if th == 0.75 else '参考'
            print(f'[{label}] p>{th}({tag}) | '
                  f"bigDP exact{rng(dp_ms['big'],'exact')} "
                  f"高い{rng(dp_ms['big'],'high')} "
                  f"全部かな{rng(dp_ms['big'],'allkana')} "
                  f"直{rng(dp_ms['big'],'fix')}/壊{rng(dp_ms['big'],'brk')} "
                  f"重{rng(dp_ms['big'],'weighted')} | "
                  f"mpDP exact{rng(dp_ms['mp'],'exact')} "
                  f"対両側{rng(dp_ms['mp'],'both')}/126 "
                  f"全部かな{rng(dp_ms['mp'],'allkana')} "
                  f"直{rng(dp_ms['mp'],'fix')}/壊{rng(dp_ms['mp'],'brk')} "
                  f"重{rng(dp_ms['mp'],'weighted')} | "
                  f"切替 exact{rng(sw_ms,'exact')} 高い{rng(sw_ms,'high')} "
                  f"全部かな{rng(sw_ms,'allkana')} "
                  f"直{rng(sw_ms,'fix')}/壊{rng(sw_ms,'brk')} "
                  f"重{rng(sw_ms,'weighted')}")
    log('完了')


if __name__ == '__main__':
    main()
