#!/usr/bin/env python3
"""話者分離・表記同調の下流測定（2026-12-29、影評価のみ）。

進捗13-14の続き。合成画面アーキタイプの混合期待値ではなく、可能な限り
実評価条件で下流効果を測る:
  A) 最小対調整用126対（主指標252件＋notation別枠12件）: S9 top1 と
     検証・修正型（th500/1000）を通した clean/mixed(順序2種)/誤帰属/
     文脈なし/UI混在/中立な自分の文/相手重複 の直し・壊し・重み付き
     （壊し2倍）・対両側。既存キャッシュ再利用、新規推論なし。
  B) 相手表記同調（記録タイリング緩和=進捗14移植版）: 同条件で
     mp_not12 / hira46 / mp_main252損傷 / extra screen+names損傷。
  C) big4000（文脈なしが実条件）: フォールバック（文脈なし）の価値と、
     ゲート誤通過の代償。無関係な実文（md5順の前行の正解文）を相手文脈
     として渡したS9（新規推論、キャッシュ ~/workspace/tools/eval-out-ctxdown/）
     と、無関係実文・自分の古典出力を画面とした表記同調の誤発火。
     bigに相手画面は無いので clean 条件は測れない（測れるのは誤通過の害）。
  D) strong確信ゲート閾値の感度: 合成アーキタイプ（等重み、実頻度では
     ない）で抽出結果の汚染分類を閾値ごとに求め、A/Bの実測条件別
     重み付きへ流す。あわせて「通過画面のうちcleanが何%あればプラスか」
     の解析的損益分岐を出す（こちらは頻度仮定なし）。

既定挙動不変、本番コード不編集、報告用80対未使用、端末ログ原文未使用。
直し/壊しは最小対ではexact基準、bigではlenient基準を主とし併記する。

実行: PYTHONDONTWRITEBYTECODE=1 python3 tools/eval_hark/context_downstream_shadow.py
"""
import collections
import glob
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from context_notation_shadow import (  # noqa: E402
    NEUTRAL_OWN, NotationSets, UI, apply_notation_param, exact_ok,
    is_all_kana, lenient_ok, load_mp)
from notation_shadow import load_classical_segments, load_records  # noqa: E402
from overnight_context_shadow import (  # noqa: E402
    archetypes, classify_current, classify_proposed)
from s9_verify import (  # noqa: E402
    TOOLS, correct, fix_break, load_big, load_pool, load_s9, load_segments,
    metrics)

CACHE = os.path.expanduser('~/workspace/tools/eval-out-ctxdown')


def stats(rows, outs, classical):
    """rows: list of dict(id,exp,pair?)。exact/対両側/exact直壊/lenient直壊。"""
    ok = sum(exact_ok(outs[r['id']], r['exp']) for r in rows)
    efix = sum(exact_ok(outs[r['id']], r['exp'])
               and not exact_ok(classical[r['id']], r['exp']) for r in rows)
    ebrk = sum(exact_ok(classical[r['id']], r['exp'])
               and not exact_ok(outs[r['id']], r['exp']) for r in rows)
    lfix = sum(lenient_ok(outs[r['id']], r['exp'])
               and not lenient_ok(classical[r['id']], r['exp']) for r in rows)
    lbrk = sum(lenient_ok(classical[r['id']], r['exp'])
               and not lenient_ok(outs[r['id']], r['exp']) for r in rows)
    both = npair = None
    if rows and 'pair' in rows[0]:
        pairs = collections.defaultdict(list)
        for r in rows:
            pairs[r['pair']].append(exact_ok(outs[r['id']], r['exp']))
        both = sum(all(v) for v in pairs.values() if len(v) == 2)
        npair = sum(1 for v in pairs.values() if len(v) == 2)
    return dict(ok=ok, both=both, npair=npair, efix=efix, ebrk=ebrk,
                ew=efix - 2 * ebrk, lfix=lfix, lbrk=lbrk,
                lw=lfix - 2 * lbrk)


def fmt(s, n):
    pair = f" 対両側{s['both']}/{s['npair']}" if s['npair'] else ''
    return (f"件{s['ok']}/{n}{pair} exact直/壊={s['efix']}/{s['ebrk']} "
            f"重み付き{s['ew']:+d} (lenient直/壊={s['lfix']}/{s['lbrk']} "
            f"重み付き{s['lw']:+d})")


# ================= A) S9下流（最小対126対） =================
def mp_conditions(rows):
    """{条件名: (s9キャッシュpath, screen種の画面文字列fn)}"""
    mate = {}
    by_pair = collections.defaultdict(list)
    for r in rows.values():
        by_pair[r['pair']].append(r)
    for prs in by_pair.values():
        for r in prs:
            mate[r['id']] = [x['screen'] for x in prs
                             if x['id'] != r['id']][0]

    def cond_file(n):
        hits = glob.glob(f'{TOOLS}/eval-out17/mp_cond{n:02d}_*.out.tsv')
        assert hits, f'cond{n:02d} キャッシュなし'
        return hits[0]

    P = lambda r: r['screen']                      # noqa: E731
    O = lambda r: mate[r['id']]                    # noqa: E731
    return mate, {
        'clean(相手のみ)': (f'{TOOLS}/eval-out8/s9_ctx.out.tsv', P),
        'mixed(相手+自分競合)': (cond_file(4), lambda r: f"{P(r)} {O(r)}"),
        'mixed(自分競合+相手)': (cond_file(5), lambda r: f"{O(r)} {P(r)}"),
        '誤帰属(自分競合のみ)': (cond_file(6), O),
        'ui+mixed+ui': (cond_file(7), lambda r: f"{UI} {P(r)} {O(r)} {UI}"),
        '相手+中立な自分': (cond_file(8), lambda r: f"{P(r)} {NEUTRAL_OWN}"),
        '中立な自分+相手': (cond_file(9), lambda r: f"{NEUTRAL_OWN} {P(r)}"),
        '相手+自分競合+相手': (cond_file(12),
                                lambda r: f"{P(r)} {O(r)} {P(r)}"),
        'ui_raw(除去なし)': (f'{TOOLS}/eval-out9/mp_uinoisy_s9.out.tsv',
                             lambda r: f"{UI} {P(r)} {UI}"),
        'ui_filtered(除去後)': (f'{TOOLS}/eval-out9/mp_filtered_s9.out.tsv', P),
        '左文脈のみ(画面なし)': (f'{TOOLS}/eval-out8/s9_left.out.tsv',
                                 lambda r: ''),
        '文脈なし': (f'{TOOLS}/eval-out8/s9_none.out.tsv', lambda r: ''),
    }


def part_a(rows):
    print('== A) S9下流: 最小対調整用126対（主指標252件、screen種82件=41対）')
    print('   自分の文=対の相手側screen（競合支持文）という敵対的合成。'
          '実画面で自分の文が常に競合支持なわけではない（害は上限側）。')
    pool = load_pool(f'{TOOLS}/eval-out6/mp_tune_base.pool.tsv')
    classical = {i: p['final'] for i, p in pool.items()}
    segsets = load_segments(f'{TOOLS}/eval-out6/mp_tune_base.segments.tsv')
    main = [r for r in rows.values() if r['subtype'] != 'notation']
    scr = [r for r in main if r['kind'] == 'screen']
    print(f"   古典最終: 全体 {fmt(stats(main, classical, classical), 252)} | "
          f"screen種 {fmt(stats(scr, classical, classical), 82)}")
    _, conds = mp_conditions(rows)
    results = {}
    for name, (path, screen_fn) in conds.items():
        s9 = load_s9(path)
        top1 = {r['id']: s9[r['id']]['out'] for r in main}
        entry = {'top1_all': stats(main, top1, classical),
                 'top1_scr': stats(scr, top1, classical)}
        for th in (500, 1000):
            outs = {}
            for r in main:
                screen = screen_fn(r) if r['kind'] == 'screen' else ''
                outs[r['id']], _ = correct(classical[r['id']], s9[r['id']],
                                           segsets.get(r['id'], set()),
                                           screen, th)
            entry[f'verify{th}_all'] = stats(main, outs, classical)
            entry[f'verify{th}_scr'] = stats(scr, outs, classical)
        results[name] = entry
        print(f"  {name:22s} top1 全体{fmt(entry['top1_all'], 252)}")
        print(f"  {'':22s}      screen{fmt(entry['top1_scr'], 82)}")
        for th in (500, 1000):
            print(f"  {'':22s} 検証th{th} 全体{fmt(entry[f'verify{th}_all'], 252)}"
                  f" | screen{fmt(entry[f'verify{th}_scr'], 82)}")
    # 話者分離が効く条件: screen種を古典正誤・subtypeで層別（top1 exact）
    print('  -- 層別（screen種82件、S9 top1 exact件数）')
    s9outs = {name: {r['id']: load_s9(p)[r['id']]['out'] for r in main}
              for name, (p, _) in conds.items()
              if name.startswith(('clean', 'mixed(相手', '誤帰属', '文脈なし'))}
    strata = {
        '古典正解': [r for r in scr
                     if exact_ok(classical[r['id']], r['exp'])],
        '古典不正解': [r for r in scr
                       if not exact_ok(classical[r['id']], r['exp'])],
        'homophone': [r for r in scr if r['subtype'] == 'homophone'],
        'intra/segmentation': [r for r in main if r['subtype'] == 'segmentation'],
        'left種(分離無関係)': [r for r in main if r['kind'] == 'left'],
        'intra種(分離無関係)': [r for r in main if r['kind'] == 'intra'],
    }
    for sname, sel in strata.items():
        cells = ' '.join(
            f"{name.split('(')[0]}{sum(exact_ok(o[r['id']], r['exp']) for r in sel)}"
            for name, o in s9outs.items())
        cok = sum(exact_ok(classical[r['id']], r['exp']) for r in sel)
        print(f"    {sname:20s} n={len(sel):3d} 古典{cok} | {cells}")
    return results


# ================= B) 表記同調下流 =================
def notation_eval(rows_d, pool, segs, recs, screen_fn, tiling):
    outs, changed, kana_new = {}, 0, 0
    for i, r in rows_d.items():
        classical = pool[i]['final']
        screen = screen_fn(i, r)
        # 事前フィルタ: 読み3gramも記録表記も画面に無ければ候補は生えない
        rd = r['reading']
        if not screen or not (
                any(rd[k:k + 3] in screen for k in range(len(rd) - 2))
                or any(surf in screen for _, _, _, surf in recs.get(i, [])
                       if len(surf) >= 2)):
            outs[i] = classical
            continue
        out, n = apply_notation_param(rd, classical, segs.get(i),
                                      recs.get(i, []), screen,
                                      tiling=tiling)
        outs[i] = out
        changed += bool(n)
        kana_new += bool(n) and is_all_kana(out) and not is_all_kana(classical)
    sel = list(rows_d.values())
    classical = {i: pool[i]['final'] for i in rows_d}
    s = stats(sel, outs, classical)
    s.update(changed=changed, kana_new=kana_new, n=len(sel),
             exact0=sum(exact_ok(classical[r['id']], r['exp']) for r in sel))
    return s


def part_b(rows):
    print('== B) 相手表記同調下流（記録タイリング緩和、exact基準）')
    ns = NotationSets()
    mate = {}
    by_pair = collections.defaultdict(list)
    for r in rows.values():
        by_pair[r['pair']].append(r)
    for prs in by_pair.values():
        for r in prs:
            mate[r['id']] = [x['screen'] for x in prs
                             if x['id'] != r['id']][0]
    conds = {
        'partnerのみ': lambda i, r: r['screen'],
        'mixed(相手+自分)': lambda i, r: (
            f"{r['screen']} {mate[i]}" if i in mate and r['screen']
            else r['screen']),
        'mixed(自分+相手)': lambda i, r: (
            f"{mate[i]} {r['screen']}" if i in mate and r['screen']
            else r['screen']),
        '誤帰属(自分のみ)': lambda i, r: (
            mate[i] if i in mate and r['screen'] else ''),
        'ui+partner+ui': lambda i, r: (
            f"{UI} {r['screen']} {UI}" if r['screen'] else ''),
        'none(ゲート落とし)': lambda i, r: '',
    }
    groups = {g[0]: g[1:] for g in ns.groups()}
    results = {}
    for tiling in (True, False):
        for cname, fn in conds.items():
            if not tiling and cname not in ('partnerのみ', 'mixed(相手+自分)',
                                            '誤帰属(自分のみ)'):
                continue
            line = []
            for gname in ('mp_not12', 'hira46', 'mp_main252',
                          'ex_scr+names'):
                rows_d, pool, segs, recs = groups[gname]
                if gname in ('hira46', 'ex_scr+names') and \
                        cname.startswith(('mixed', '誤帰属')):
                    continue  # 対の相手側画面が無い
                s = notation_eval(rows_d, pool, segs, recs, fn, tiling)
                results[(tiling, cname, gname)] = s
                pair = f" 対{s['both']}/{s['npair']}" if s['npair'] else ''
                line.append(f"{gname} exact{s['exact0']}->{s['ok']}{pair} "
                            f"変更{s['changed']} 直/壊={s['efix']}/{s['ebrk']} "
                            f"重{s['ew']:+d} かな新規{s['kana_new']}")
            print(f"  tiling={'有' if tiling else '無'} {cname:18s} "
                  + ' | '.join(line))
    # hira46 内訳（rel/top=相手側が正解、adv=古典側が正解の設計）
    rows_d, pool, segs, recs = groups['hira46']
    for sub in ('rel', 'top', 'adv', 'base'):
        sel = {i: r for i, r in rows_d.items() if ns.meta[i][1] == sub}
        if not sel:
            continue
        s = notation_eval(sel, pool, segs, recs, conds['partnerのみ'], True)
        print(f"    hira46/{sub}: n={s['n']} exact{s['exact0']}->{s['ok']} "
              f"変更{s['changed']} 直/壊={s['efix']}/{s['ebrk']} 重{s['ew']:+d}")
    print('  注: hira46/exは対の相手側画面が無くmixed/誤帰属を測れない。'
          'mp_not12は6対のみで小さい。')
    return results


# ================= C) big4000 =================
def s9_run_big(name, ctxs, readings):
    os.makedirs(CACHE, exist_ok=True)
    path = os.path.join(CACHE, f'big_s9_{name}.out.tsv')
    if not os.path.exists(path):
        inp = ''.join(f'{i}\t{ctxs[i]}\t{readings[i]}\n' for i in ctxs)
        r = subprocess.run(
            [os.path.expanduser('~/workspace/tools/s9/s9batch'),
             os.path.expanduser('~/workspace/tools/s9/kkc_lex_v6.bin'),
             os.path.expanduser('~/workspace/tools/s9/kkc_model_s9v5.bin')],
            input=inp, capture_output=True, text=True, check=True)
        with open(path, 'w', encoding='utf-8') as fh:
            fh.write(r.stdout)
    return load_s9(path)


def part_c():
    print('== C) big4000: 文脈なしフォールバックの価値とゲート誤通過の害')
    rows = load_big()
    for i, r in rows.items():
        r['id'] = i
    order = list(rows)
    pool = load_pool(f'{TOOLS}/eval-out6/big_base.pool.tsv')
    classical = {i: pool[i]['final'] for i in rows}
    segsets = load_segments(f'{TOOLS}/eval-out6/big_base.segments.tsv')
    prev_gold = {order[k]: rows[order[k - 1]]['exp'][0]
                 for k in range(len(order))}
    prev2_gold = {order[k]: rows[order[k - 2]]['exp'][0]
                  for k in range(len(order))}
    readings = {i: rows[i]['reading'] for i in rows}
    ctxs = {
        '文脈なし(既存)': {i: '' for i in rows},
        '無関係実文1文(誤通過)': prev_gold,
        '無関係実文2文(mixed相当)': {i: f'{prev_gold[i]} {prev2_gold[i]}'
                                     for i in rows},
        'ui+無関係実文+ui': {i: f'{UI} {prev_gold[i]} {UI}' for i in rows},
    }
    s9s = {'文脈なし(既存)': load_s9(f'{TOOLS}/eval-out9/big_s9.out.tsv'),
           '無関係実文1文(誤通過)': s9_run_big('irrel', prev_gold, readings),
           '無関係実文2文(mixed相当)': s9_run_big(
               'irrel2', ctxs['無関係実文2文(mixed相当)'], readings),
           'ui+無関係実文+ui': s9_run_big(
               'ui_irrel', ctxs['ui+無関係実文+ui'], readings)}
    print(f"   古典最終 exact/誤/全部かな化/高い={metrics(rows, classical, pool)}")
    for name, s9 in s9s.items():
        top1 = {i: s9[i]['out'] for i in rows}
        fix, brk, _ = fix_break(rows, classical, top1)
        print(f"  {name:24s} S9top1 exact/誤/かな/高い={metrics(rows, top1, pool)} "
              f"lenient直/壊={fix}/{brk} 重{fix - 2 * brk:+d}")
        for th in (500, 1000, 2000):
            outs = {}
            for i in rows:
                outs[i], _ = correct(classical[i], s9[i],
                                     segsets.get(i, set()), ctxs[name][i], th)
            fix, brk, _ = fix_break(rows, classical, outs)
            print(f"  {'':24s} 検証th{th} exact/誤/かな/高い="
                  f"{metrics(rows, outs, pool)} lenient直/壊={fix}/{brk} "
                  f"重{fix - 2 * brk:+d}")
    # 表記同調の誤発火（big、画面=無関係実文/自分の古典出力/なし）
    segs = load_classical_segments(f'{TOOLS}/eval-out6/big_base.scores.tsv',
                                   pool)
    recs = load_records(f'{TOOLS}/eval-out6/big_base.segments.tsv')
    prev_classical = {order[k]: classical[order[k - 1]]
                      for k in range(len(order))}
    def prev_k_gold(k):
        return {order[j]: ' '.join(rows[order[j - t]]['exp'][0]
                                   for t in range(1, k + 1))
                for j in range(len(order))}
    prev10, prev30 = prev_k_gold(10), prev_k_gold(30)
    screens = {
        'none': lambda i, r: '',
        '無関係実文(前行正解)': lambda i, r: prev_gold[i],
        '無関係実文10文(画面密度)': lambda i, r: prev10[i],
        '無関係実文30文(画面密度)': lambda i, r: prev30[i],
        '無関係古典出力(前行)': lambda i, r: prev_classical[i],
        '自分の古典出力(誤帰属)': lambda i, r: classical[i],
    }
    for tiling in (True, False):
        for name, fn in screens.items():
            s = notation_eval(rows, pool, segs, recs, fn, tiling)
            print(f"  表記 tiling={'有' if tiling else '無'} 画面={name:22s} "
                  f"exact{s['exact0']}->{s['ok']} 変更{s['changed']} "
                  f"exact直/壊={s['efix']}/{s['ebrk']} 重{s['ew']:+d} "
                  f"lenient直/壊={s['lfix']}/{s['lbrk']} 重{s['lw']:+d} "
                  f"かな新規{s['kana_new']}")
    print('  注: bigの前行はmd5順で無関係。無関係実文は「相手文だが話題が'
          '違う」条件で、競合支持文（mpの誤帰属）より害は小さいはずの条件。')


# ================= D) strongゲート閾値感度 =================
def part_d(rows, s9_results, notation_results):
    print('== D) strong確信ゲート閾値の感度')
    print('   conf=0.5+0.45*margin/(margin+2)。margin1=0.650 / 2=0.725 / '
          '3=0.770 / 4=0.800 / 6=0.838 / 10=0.875。')
    # 実測条件別重み付き（頻度仮定なしの損益分岐用）
    w_s9 = {  # screen種82件、検証th500、exact重み付き
        'clean': s9_results['clean(相手のみ)']['verify500_scr']['ew'],
        'mixed': s9_results['mixed(相手+自分競合)']['verify500_scr']['ew'],
        'own_only': s9_results['誤帰属(自分競合のみ)']['verify500_scr']['ew'],
        'none': s9_results['文脈なし']['verify500_scr']['ew'],
    }
    w_not = {  # mp_not12、tiling有、exact重み付き
        'clean': notation_results[(True, 'partnerのみ', 'mp_not12')]['ew'],
        'mixed': notation_results[(True, 'mixed(相手+自分)', 'mp_not12')]['ew'],
        'own_only': notation_results[(True, '誤帰属(自分のみ)', 'mp_not12')]['ew'],
        'none': 0,
    }
    print(f'   実測重み付き S9検証th500(screen82): {w_s9}')
    print(f'   実測重み付き 表記同調(mp_not12): {w_not}')
    for label, w in (('S9', w_s9), ('表記', w_not)):
        for bad in ('mixed', 'own_only'):
            # 通過画面のうちclean割合q、残りbad。none（落とした場合）より
            # 良い条件: q*Wclean+(1-q)*Wbad > Wnone
            denom = w['clean'] - w[bad]
            if denom > 0:
                q = (w['none'] - w[bad]) / denom
                print(f'   損益分岐 {label}: 通過画面のclean割合が {q:.0%} 超で'
                      f'文脈なしより良い（残りは{bad}想定）')
            q0 = -w[bad] / denom if denom > 0 else float('nan')
            print(f'   損益分岐 {label}: clean割合 {q0:.0%} 超で重み付きプラス'
                  f'（残りは{bad}想定）')
    # 合成アーキタイプ等重みでの閾値掃引（実頻度ではない）
    scr_not = [r for r in rows.values() if r['screen']]
    by_pair = collections.defaultdict(list)
    for r in rows.values():
        by_pair[r['pair']].append(r)
    mate = {r['id']: [x['screen'] for x in by_pair[r['pair']]
                      if x['id'] != r['id']][0] for r in scr_not}
    screens = []
    for r in scr_not:
        for name, (nodes, editor_present) in \
                archetypes(r['screen'], mate[r['id']]).items():
            if name == 'id_geometry_conflict':
                continue
            judged, tier, _ = classify_proposed(nodes, editor_present)
            partner_nodes = [(n.text, judged[id(n)][1]) for n in nodes
                             if judged.get(id(n), ('',))[0] == 'partner']
            screens.append((name, r['screen'], mate[r['id']], partner_nodes))
    print(f'   合成画面 {len(screens)}枚（{len(scr_not)}行×13型、等重みは'
          '実頻度ではない）: 閾値th以上の相手ノードだけ通した場合の汚染分類と、'
          '実測重み付きへの流し込み期待値')
    for th in (0.50, 0.60, 0.65, 0.70, 0.725, 0.77, 0.80, 0.85, 0.90):
        outcome = collections.Counter()
        for name, p_text, o_text, pnodes in screens:
            got = [t for t, c in pnodes if c >= th]
            has_p = any(p_text in t or t in p_text for t in got if t.strip())
            has_o = any(o_text in t for t in got)
            outcome['mixed' if has_p and has_o else 'clean' if has_p
                    else 'own_only' if has_o else 'none'] += 1
        total = sum(outcome.values())
        probs = {k: outcome[k] / total for k in
                 ('clean', 'mixed', 'own_only', 'none')}
        exp_s9 = sum(probs[k] * w_s9[k] for k in probs)
        exp_not = sum(probs[k] * w_not[k] for k in probs)
        print(f"    th={th:.3f}: " + ' '.join(
            f"{k}{probs[k]:.0%}" for k in probs)
            + f" | 期待重み付き S9{exp_s9:+.1f} 表記{exp_not:+.1f}")
    # 閾値0.65→0.60で追加通過する弱確信ノード（合成では全て真の相手だが
    # 実画面では全幅の自分文等が混ざりうる）の損益分岐: 追加通過分のうち
    # 悪い画面（mixed/own）の割合がこれを超えると下げる方が損。
    for label, w in (('S9', w_s9), ('表記', w_not)):
        gain = w['clean'] - w['none']
        for bad in ('mixed', 'own_only'):
            loss = w['none'] - w[bad]
            print(f'   追加通過の損益分岐 {label}: 追加分の{bad}割合が '
                  f'{gain / (gain + loss):.0%} を超えると閾値を下げる方が損'
                  f'（clean利得{gain:+d} / {bad}損失{-loss:+d}、実測重み付き差）')
    # 現行判定（ゲートなし）との比較は進捗14既測のため、conf分布だけ出す
    confs = collections.Counter()
    for name, p_text, o_text, pnodes in screens:
        for t, c in pnodes:
            truth = 'partner' if (p_text in t or t in p_text) else \
                'other' if o_text in t else 'label等'
            confs[(round(c, 3), truth)] += 1
    print('   相手判定ノードのconf分布（合成、真値別）: '
          + ', '.join(f'conf{c}:{truth}={n}'
                      for (c, truth), n in sorted(confs.items())))


def main():
    rows = load_mp()
    s9_results = part_a(rows)
    notation_results = part_b(rows)
    part_c()
    part_d(rows, s9_results, notation_results)


if __name__ == '__main__':
    main()
