#!/usr/bin/env python3
"""間違いを高い・安い・許容の三つに仕分ける影評価（2026-12-29）。

物差しはチップUIの推定手数（chip_cost_shadow.py の measure を再利用）。
全出力は exact + 許容 + 安い + 高い = 全件 に割る。

定義（主分類）:
  exact : 正解表記（代替含む）にNFKC一致。間違いではないので別枠。
  許容  : exactでないが lenient可（差分がかな化／表記ゆれの範囲）で、
          全部かな化でないもの。直さなくても送れる側。
          内訳に部分かな化と表記ゆれ（variant）を分ける。
          全部かなは「逃げ」として許容に入れず、誤り側で手数分類する
          （旧lenientでは許容側に入っていた。感度として併記）。
          送り仮名の違いは現行lenientでは許容側に残る（感覚が弱い
          というユーザー指摘があるため、絶対値でなく内訳で読む）。
  安い  : 許容でない誤りのうち、チップ手数が高い側の条件に当たらない
          もの。内訳に「安い（区切り操作0・手数4以下・下段順位24以内）」
          と「中くらい（それ以外。手数5-8、区切り操作1、3チップ等）」
          を分ける。三分類の見出しでは両方を安いに入れるが、
          中くらいを安いと呼び切らないよう常時内訳を出す。
  高い  : absent（正解がチップ候補に無く打ち直し・登録が要る）／
          区切り操作2以上／間違ったチップ4以上／推定手数9以上。
          内訳に absent とそれ以外を分ける。

感度（高いの閾値）:
  B厳しめ: absent／区切り操作1以上／間違い3チップ以上／手数7以上。
  C上限  : aligned（区切り操作なし）かつ間違い2チップ以下かつ
           下段順位24以内だけを安いとし、残りの誤りを全部高いとする。

旧定義との対応: repair_cost（cheap/medium/high、正解はNone）との
クロス表を出す。旧highは文候補poolに正解が無いか差分3chunk以上。

対象:
  古典1位（現行final）、影最良級DP seed0-2（Exner先生前提）、
  E1実機候補 s9+segチャンク seed0-2（p>0.75、実機で作れる候補のみ）。
  最小対は切替側（影=先生文全体coef-0.30、E1=S9文全体）も併記。
  big4000（左文脈なし）と最小対調整用252件（報告用80対は不使用）。
  原文は出力しない（集計のみ）。既定挙動は変えない。

使い方: three_class_shadow.py [--skip-shadow] [--skip-e1]
"""
import collections
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import chip_cost_shadow as ccmod
from chip_cost_shadow import ChipCost, chip_class, load_items, tiling_of
from lattice_teacher_shadow import SETS, is_exact, is_high, is_lenient
from minimal_pairs import kana_kind
from repair_cost import repair_cost
from s9_verify import load_s9

T0 = time.time()


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


def classify(out, exp, measure):
    """(主分類, 内訳) を返す。measure は誤り側でのみ必要。"""
    if is_exact(out, exp):
        return 'exact', 'exact'
    kk = kana_kind(out, exp)
    if is_lenient(out, exp) and kk != 'all':
        return '許容', '許容・部分かな' if kk == 'partial' else '許容・表記ゆれ'
    cls = chip_class(measure)
    if cls == 'chip_high_absent':
        return '高い', '高い・absent'
    if cls == 'chip_high':
        return '高い', '高い・手数/区切り'
    if cls == 'chip_cheap':
        return '安い', '安い'
    return '安い', '中くらい'


def classify_err(measure):
    return '高い' if chip_class(measure).startswith('chip_high') else '安い'


def high_variant(measure, variant):
    """感度用の高い判定（誤り側のみ）。"""
    if measure['absent']:
        return True
    if variant == 'B':
        return (measure['boundary_ops'] >= 1
                or measure['wrong_chips'] >= 3 or measure['taps'] >= 7)
    if variant == 'C':
        return not (measure['aligned']
                    and measure['aligned_wrong'] <= 2
                    and measure['aligned_max_rank'] <= 24)
    raise ValueError(variant)


class Classifier:
    def __init__(self, name, items):
        self.name = name
        self.items = items
        self.cache = {}  # (id, out) -> measure

    def measure(self, i, out):
        key = (i, out)
        if key not in self.cache:
            it = self.items[i]
            chips = tiling_of(it['cc'], it['row']['reading'], out,
                              it['draft'])
            self.cache[key] = it['cc'].measure(chips, it['row']['exp'])
        return self.cache[key]

    def rows(self, outs):
        out_rows = []
        for i, it in self.items.items():
            r, o = it['row'], outs[i]
            kk = kana_kind(o, r['exp'])
            # 感度（部分かなを誤り側へ）でも使うため非exactは全て測る
            m = self.measure(i, o) if not is_exact(o, r['exp']) else None
            main, sub = classify(o, r['exp'], m)
            out_rows.append(dict(
                id=i, main=main, sub=sub, measure=m,
                old=repair_cost(o, r['exp'], it['pool']['rank']),
                old_high_err=is_high(o, r['exp'], it['pool']['rank']),
                allkana=kk == 'all', pair=r.get('pair')))
        return out_rows


def summarize(label, rows):
    n = len(rows)
    main = collections.Counter(r['main'] for r in rows)
    sub = collections.Counter(r['sub'] for r in rows)
    err = main['安い'] + main['高い']
    print(f'== {label} n={n}')
    print(f'  exact{main["exact"]} 許容{main["許容"]}'
          f'（部分かな{sub["許容・部分かな"]}/表記ゆれ{sub["許容・表記ゆれ"]}）'
          f' 安い{main["安い"]}（安い{sub["安い"]}/中くらい{sub["中くらい"]}）'
          f' 高い{main["高い"]}（absent{sub["高い・absent"]}'
          f'/手数・区切り{sub["高い・手数/区切り"]}）')
    if err:
        print(f'  誤り（安い+高い）{err} のうち高い {main["高い"]}'
              f' ({main["高い"] / err:.1%})'
              f' 全部かな{sum(r["allkana"] for r in rows)}'
              f'（誤り側に算入）')
    # 感度: 高いの閾値B/C、全部かなを許容に戻した場合
    for variant, desc in (('B', '区切り1+/3チップ+/7手+'),
                          ('C', 'aligned・2チップ以下・順位24以内だけ安い')):
        hi = sum(1 for r in rows if r['main'] in ('安い', '高い')
                 and high_variant(r['measure'], variant))
        print(f'  感度{variant}（{desc}）: 高い{hi}')
    ak = [r for r in rows if r['allkana']]
    if ak:
        ak_main = collections.Counter(r['main'] for r in ak)
        print(f'  感度・全部かなを許容に戻す: 許容{main["許容"] + len(ak)}'
              f' 安い{main["安い"] - ak_main["安い"]}'
              f' 高い{main["高い"] - ak_main["高い"]}'
              f'（全部かなの主分類内訳{dict(sorted(ak_main.items()))}）')
    # 感度D: 許容を表記ゆれのみとし、部分かなも誤り側で手数分類
    part = [r for r in rows if r['sub'] == '許容・部分かな']
    if part:
        pc = collections.Counter(classify_err(r['measure']) for r in part)
        print(f'  感度D（許容=表記ゆれのみ）: 許容{sub["許容・表記ゆれ"]}'
              f' 安い{main["安い"] + pc["安い"]} 高い{main["高い"] + pc["高い"]}'
              f'（部分かな{len(part)}の手数分類{dict(sorted(pc.items()))}）')
    # 旧定義との対応（exact以外）。repair_cost単独はlenient可も含む点に注意。
    # 従来の「旧高い誤り」は not lenient かつ repair_cost=high。
    cross = collections.defaultdict(collections.Counter)
    for r in rows:
        if r['main'] == 'exact':
            continue
        cross[r['old'] or 'exact扱い'][r['main']] += 1
    for old in ('cheap', 'medium', 'high', 'exact扱い'):
        if old in cross:
            tot = sum(cross[old].values())
            part = ' '.join(f'{k}{cross[old][k]}'
                            for k in ('許容', '安い', '高い')
                            if cross[old][k])
            print(f'  旧repair_cost={old}{tot} -> {part}')
    old_high = [r for r in rows if r['old_high_err']]
    if old_high:
        sub_h = collections.Counter(r['sub'] for r in old_high)
        print(f'  旧高い誤り（not lenient & repair_cost=high）{len(old_high)}'
              f' 内訳: {dict(sorted(sub_h.items()))}')
    # 最小対: 対両側 exact / exact+許容
    if rows and rows[0]['pair']:
        pairs = collections.defaultdict(list)
        for r in rows:
            pairs[r['pair']].append(r)
        both_exact = sum(1 for v in pairs.values()
                         if all(r['main'] == 'exact' for r in v))
        both_tol = sum(1 for v in pairs.values()
                       if all(r['main'] in ('exact', '許容') for r in v))
        print(f'  対両側 exact{both_exact}/{len(pairs)}'
              f' exact+許容{both_tol}/{len(pairs)}')
    return main


def shadow_outs():
    """影最良級DP（先生前提）seed0-2 と mp先生文全体。chip_cost と同一手順。"""
    from boundary_free_shadow import boundary_outs, load_data
    from bundle_partial_probe import partial_dp_outs
    import overnight2_adoption_shadow as ov2
    from teacher_bundle_shadow import apply_custom_offset, whole_outs_coef
    from teacher_score_probe import (build_phi, phi_offset, prepare_items,
                                     train_oof)
    data = load_data()
    prepare_items(data)
    f_base, _ = build_phi(data, 'base')
    w_margin = train_oof(data, 'base', f_dim=f_base, margin_c=0.2)
    for items in data.values():
        for it in items.values():
            it['_margin_off'] = phi_offset(it, 'base', w_margin[it['_fold']])
    apply_custom_offset(data, lambda it: it['_margin_off'])
    ov2.build_candidates(data)
    whole = whole_outs_coef(data, -0.30)
    probs = ov2.train_base_probs(data, [0, 1, 2])
    log('影DP候補・判別器完了')
    outs = {}
    for name in ('big', 'mp'):
        for seed in (0, 1, 2):
            chunk_outs, _ = boundary_outs(data[name],
                                          probs['cands'][seed], 0.75)
            dp_outs, _ = partial_dp_outs(data[name], probs['pcands'][seed],
                                         probs['atoms'][seed], 0.75,
                                         bonus=0.5,
                                         chunk_outs_map=chunk_outs)
            outs[(name, seed)] = dp_outs
    return outs, whole['mp']


def e1_outs():
    """E1実機候補 s9+segチャンク seed0-2（p>0.75）。"""
    import e1_device_pool_shadow as e1
    data = {name: e1.load_dataset(name) for name in ('big', 'mp')}
    s9_paths, s9_atoms = e1.build_s9(data, 'sentence')
    seg_atoms = e1.build_seg_atoms(data)
    atoms = s9_atoms + seg_atoms
    abi = e1.atoms_by_item(atoms)
    outs = {}
    for seed in (0, 1, 2):
        probs = e1.cv_probs(atoms, seed)
        for name in ('big', 'mp'):
            o = {}
            for i, it in data[name].items():
                o[i], _taken = e1.chunk_out_item(
                    it, abi.get((name, i), []), probs, 0.75)
            outs[(name, seed)] = o
    log('E1 s9+segチャンク完了')
    return outs


def main():
    skip_shadow = '--skip-shadow' in sys.argv
    skip_e1 = '--skip-e1' in sys.argv
    ccmod.GROUP_MODE = 'bunsetsu'
    ChipCost.rank_mode = 'delta'
    classifiers = {}
    classical = {}
    s9whole = {}
    for name in ('big', 'mp'):
        items = load_items(name)
        classifiers[name] = Classifier(name, items)
        classical[name] = {i: it['pool']['final']
                           for i, it in items.items()}
        s9 = load_s9(SETS[name]['s9'])
        s9whole[name] = {i: (s9.get(i, {}).get('out')
                             or it['pool']['final'])
                         for i, it in items.items()}
        log(f'{name} 読み込み完了 {len(items)}件')
        summarize(f'{name} 古典1位（現行）',
                  classifiers[name].rows(classical[name]))
    if not skip_shadow:
        outs, mp_whole = shadow_outs()
        for name in ('big', 'mp'):
            for seed in (0, 1, 2):
                summarize(f'{name} 影最良DP seed{seed}（先生前提）',
                          classifiers[name].rows(outs[(name, seed)]))
        summarize('mp 先生文全体coef-0.30（切替側・先生前提）',
                  classifiers['mp'].rows(mp_whole))
    if not skip_e1:
        outs = e1_outs()
        for name in ('big', 'mp'):
            for seed in (0, 1, 2):
                summarize(f'{name} E1 s9+segチャンク seed{seed}（実機候補）',
                          classifiers[name].rows(outs[(name, seed)]))
        summarize('mp S9文全体（E1切替側）',
                  classifiers['mp'].rows(s9whole['mp']))
    log('完了')


if __name__ == '__main__':
    main()
