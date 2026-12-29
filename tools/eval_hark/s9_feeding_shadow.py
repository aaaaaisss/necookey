#!/usr/bin/env python3
"""S9が間違えにくい使い方の影評価（2026-12-29）。

問い: 文脈で判断できる誤りをS9が拾えるのに、印ゲートで止まって
活用しきれていない。S9自体の間違いを減らす渡し方と、間違いを
古典で直せる順序・ゲートはどれか。

A) データの渡し方（新規S9推論、キャッシュ ~/workspace/tools/eval-out-s9feed/）
   最小対252件（調整用、報告用80対は不使用）で ctx の作り方を振る:
   なし / 左+画面（現行キャッシュ相当）/ 手がかり文の位置（末尾・先頭、
   無関係文1・3文を挟む）/ 区切り（空白・改行・なし・「」・名前+時刻）/
   句点除去 / 末尾10・20字切り詰め / UIノイズ前・後 / 手がかり繰り返し /
   古典draftをctxへ混ぜる（錨付け）/ 読みかなをctxへ混ぜる。
   big4000（左文脈なしが実条件）では draft混ぜ・かな混ぜだけ測る。
   実機現行は left=入力欄左文脈のみで、画面の相手文はS9へ渡っていない
   （IMEService.scheduleS9Marks）。mpの「左+画面」はその未配線分を含む。

B) 順序とゲート（既存S9出力、big=文脈なし / mp=左+画面）
   古典のみ / S9文全体 / 検証・修正chunk（margin閾値・候補必須の有無）/
   文全体marginゲート / chunk数・長さ上限 / かな化chunk禁止 /
   同音（同じ読み区間の表記替え）だけ許可 / 古典h57マージン条件 /
   古典段の一致（stages.tsv の lattice〜final 一致）で保護 /
   文脈ありだけ閾値を緩める / S9先行→古典区間marginで巻き戻し /
   2回一致（ctx有無でS9が同じchunkを出す）ゲート。

古典基準は eval-out14 pool200_big/mp_base（big exact2519）。
判定: exact / lenient直し・壊し生件数と壊し2倍重み付き / 全部かな /
三分類（three_class_shadow.Classifier、高い・安い・許容・全部かな別枚）/
最小対対両側。原文は出力しない（集計のみ）。既定挙動は変えない。

使い方: s9_feeding_shadow.py [--skip-big-feed] [--skip-three-class]
"""
import collections
import hashlib
import difflib
import os
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                '..', 'eval_border'))
from ev2 import lenient_eq, nfkc  # noqa: E402
from s9_verify import (TOOLS, correct, fix_break, is_all_kana, load_big,  # noqa: E402
                       load_mp, load_pool, load_s9, load_segments, metrics,
                       span_margins)

CACHE = os.path.expanduser('~/workspace/tools/eval-out-s9feed')
T0 = time.time()
UI = ('音声通話を開始 その他のオプション フィード アイデア 目標 '
      'Museネットワーク マル コピー 共有 送信 設定 メニュー 戻る 閉じる '
      '検索 ホーム 通知')
# 手がかりと無関係な中立文（合成。実頻度ではない）
NEUTRAL = ['今日はいい天気だね。', 'あとで買い物に行くよ。',
           '電車が少し遅れてるみたい。']


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


def s9_run(name, ctxs, readings):
    os.makedirs(CACHE, exist_ok=True)
    path = os.path.join(CACHE, f'{name}.out.tsv')
    if not os.path.exists(path):
        inp = ''.join(f'{i}\t{ctxs[i]}\t{readings[i]}\n' for i in ctxs)
        r = subprocess.run(
            [os.path.expanduser('~/workspace/tools/s9/s9batch'),
             os.path.expanduser('~/workspace/tools/s9/kkc_lex_v6.bin'),
             os.path.expanduser('~/workspace/tools/s9/kkc_model_s9v5.bin')],
            input=inp.encode(), capture_output=True, check=True)
        with open(path, 'w', encoding='utf-8') as fh:
            fh.write(r.stdout.decode('utf-8', 'replace'))
    return load_s9(path)


def exact_ok(out, exp):
    return nfkc(out) in {nfkc(x) for x in exp}


def lenient_ok(out, exp):
    return any(lenient_eq(out, x) for x in exp)


def stats(rows, outs, classical):
    """exact/対両側/lenient直壊/全部かな新規。rows: id->row(pair任意)。"""
    ok = sum(exact_ok(outs[i], r['exp']) for i, r in rows.items())
    fix = sum(lenient_ok(outs[i], r['exp'])
              and not lenient_ok(classical[i], r['exp'])
              for i, r in rows.items())
    brk = sum(lenient_ok(classical[i], r['exp'])
              and not lenient_ok(outs[i], r['exp'])
              for i, r in rows.items())
    efix = sum(exact_ok(outs[i], r['exp'])
               and not exact_ok(classical[i], r['exp'])
               for i, r in rows.items())
    ebrk = sum(exact_ok(classical[i], r['exp'])
               and not exact_ok(outs[i], r['exp'])
               for i, r in rows.items())
    kana = sum(is_all_kana(outs[i]) and not is_all_kana(classical[i])
               for i, r in rows.items())
    both = None
    if rows and 'pair' in next(iter(rows.values())):
        pairs = collections.defaultdict(list)
        for i, r in rows.items():
            pairs[r['pair']].append(exact_ok(outs[i], r['exp']))
        both = sum(all(v) for v in pairs.values() if len(v) == 2)
    return dict(ok=ok, both=both, fix=fix, brk=brk, w=fix - 2 * brk,
                efix=efix, ebrk=ebrk, ew=efix - 2 * ebrk, kana_new=kana,
                changed=sum(outs[i] != classical[i] for i in rows))


def fmt(s, n):
    pair = f" 対両側{s['both']}" if s['both'] is not None else ''
    return (f"exact{s['ok']}/{n}{pair} 変更{s['changed']} "
            f"lenient直/壊={s['fix']}/{s['brk']} 重{s['w']:+d} "
            f"(exact直/壊={s['efix']}/{s['ebrk']} 重{s['ew']:+d}) "
            f"全部かな新規{s['kana_new']}")


# ---------- 共通ロード ----------
def load_set(name):
    if name == 'big':
        rows = load_big()
        pool = load_pool(f'{TOOLS}/eval-out14/pool200_big.pool.tsv')
        segs = load_segments(f'{TOOLS}/eval-out14/pool200_big.segments.tsv')
        s9 = load_s9(f'{TOOLS}/eval-out9/big_s9.out.tsv')
    else:
        rows = load_mp()
        pool = load_pool(f'{TOOLS}/eval-out14/mp_base.pool.tsv')
        segs = load_segments(f'{TOOLS}/eval-out14/mp_base.segments.tsv')
        s9 = load_s9(f'{TOOLS}/eval-out8/s9_ctx.out.tsv')
    classical = {i: pool[i]['final'] for i in rows}
    return rows, pool, segs, classical, s9


def load_seg_spans(path):
    """id -> {(start,end): {surface: marginVsRival最大}}（読み区間つき）。"""
    d = collections.defaultdict(dict)
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 12:
            continue
        try:
            key = (int(f[1]), int(f[2]))
            m = float(f[11]) if f[11] else 0.0
        except ValueError:
            continue
        slot = d[f[0]].setdefault(key, {})
        surf = nfkc(f[4])
        slot[surf] = max(slot.get(surf, -1e18), m)
    return d


def load_h57_margin(path):
    """id -> h57score 1位-2位（古典の自信の代理）。"""
    scores = collections.defaultdict(list)
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 4:
            continue
        try:
            scores[f[0]].append(float(f[3]))
        except ValueError:
            pass
    out = {}
    for i, v in scores.items():
        v.sort(reverse=True)
        out[i] = v[0] - v[1] if len(v) > 1 else 99.0
    return out


def load_stage_agree(path):
    """id -> lattice..final の段出力が全部同じか（古典の一致度）。"""
    out = {}
    with open(path, encoding='utf-8') as fh:
        header = fh.readline().rstrip('\n').split('\t')
        cols = [k for k, h in enumerate(header)
                if h not in ('id', 'gold')]
        for line in fh:
            f = line.rstrip('\n').split('\t')
            if len(f) <= max(cols):
                continue
            vals = {nfkc(f[k]) for k in cols}
            out[f[0]] = len(vals) == 1
    return out


# ---------- A) 渡し方 ----------
def part_a_mp():
    print('== A) 渡し方: 最小対252件（手がかり=左文脈or画面文）')
    rows, pool, segs, classical, _ = load_set('mp')
    cue = {i: (r['ctx'] or r['screen']) for i, r in rows.items()}
    readings = {i: r['reading'] for i, r in rows.items()}
    scr = {i: r for i, r in rows.items() if r['kind'] == 'screen'}
    variants = {
        'なし': {i: '' for i in rows},
        '手がかりのみ(現行相当)': cue,
        '無関係1文+手がかり': {i: NEUTRAL[0] + cue[i] if cue[i] else ''
                                for i in rows},
        '手がかり+無関係1文': {i: cue[i] + NEUTRAL[0] if cue[i] else ''
                                for i in rows},
        '無関係3文+手がかり': {i: ''.join(NEUTRAL) + cue[i] if cue[i] else ''
                                for i in rows},
        '手がかり+無関係3文': {i: cue[i] + ''.join(NEUTRAL) if cue[i] else ''
                                for i in rows},
        '空白区切り(無関係 手がかり)': {
            i: f'{NEUTRAL[0]} {cue[i]}' if cue[i] else '' for i in rows},
        '手がかり+空白': {i: cue[i] + ' ' if cue[i] else '' for i in rows},
        '「手がかり」': {i: f'「{cue[i]}」' if cue[i] else '' for i in rows},
        '名前+時刻+手がかり': {i: f'相手 12:34 {cue[i]}' if cue[i] else ''
                                for i in rows},
        '句点除去': {i: cue[i].replace('。', '') for i in rows},
        '末尾10字': {i: cue[i][-10:] for i in rows},
        '末尾20字': {i: cue[i][-20:] for i in rows},
        'UI+手がかり': {i: f'{UI} {cue[i]}' if cue[i] else '' for i in rows},
        '手がかり+UI': {i: f'{cue[i]} {UI}' if cue[i] else '' for i in rows},
        '手がかりx2': {i: cue[i] + cue[i] for i in rows},
        '手がかり+古典draft': {i: cue[i] + classical[i] for i in rows},
        '古典draftのみ': dict(classical),
        '手がかりx3': {i: cue[i] * 3 for i in rows},
        '無関係1文+手がかりx2': {i: NEUTRAL[0] + cue[i] * 2 if cue[i] else ''
                                for i in rows},
        '名前+時刻+手がかりx2': {i: f'相手 12:34 {cue[i]}{cue[i]}'
                                if cue[i] else '' for i in rows},
        '手がかり+読みかな': {i: cue[i] + readings[i] for i in rows},
    }
    print(f"  古典 {fmt(stats(rows, classical, classical), len(rows))} | "
          f"screen種exact{sum(exact_ok(classical[i], r['exp']) for i, r in scr.items())}/{len(scr)}")
    results = {}
    for name, ctxs in variants.items():
        # 改行はTSV入力で壊れるので空白化済み（実機も空白化して渡す想定）
        s9 = s9_run(f"mp_feed2_{hashlib.md5(name.encode()).hexdigest()[:10]}", ctxs, readings)
        top1 = {i: s9[i]['out'] for i in rows}
        ver = {i: correct(classical[i], s9[i], segs.get(i, set()),
                          cue[i], 500)[0] for i in rows}
        results[name] = (s9, top1, ver)
        s_scr = sum(exact_ok(top1[i], r['exp']) for i, r in scr.items())
        print(f"  {name:26s} top1 {fmt(stats(rows, top1, classical), len(rows))}"
              f" screenExact{s_scr}/{len(scr)}")
        print(f"  {'':26s} 検証th500 {fmt(stats(rows, ver, classical), len(rows))}")
    return rows, classical, results


def part_a_big():
    print('== A2) 渡し方: big4000（文脈なし実条件、draft/かな混ぜのみ）')
    rows, pool, segs, classical, s9base = load_set('big')
    readings = {i: r['reading'] for i, r in rows.items()}
    variants = {
        'なし(既存)': None,
        '古典draft': dict(classical),
        '読みかな': dict(readings),
        '無関係1文': {i: NEUTRAL[0] for i in rows},
    }
    for name, ctxs in variants.items():
        s9 = s9base if ctxs is None else s9_run(
            f"big_feed2_{hashlib.md5(name.encode()).hexdigest()[:10]}", ctxs, readings)
        top1 = {i: s9[i]['out'] for i in rows}
        ver = {i: correct(classical[i], s9[i], segs.get(i, set()), '', 500)[0]
               for i in rows}
        print(f"  {name:14s} top1 {fmt(stats(rows, top1, classical), len(rows))}")
        print(f"  {'':14s} 検証th500 {fmt(stats(rows, ver, classical), len(rows))}")


# ---------- B) 順序とゲート ----------
def chunk_ops(classical, s9):
    """食い違いchunk列: (c_chunk, s_chunk, chunk_margin)。"""
    if nfkc(classical) == nfkc(s9['out']):
        return []
    sm = difflib.SequenceMatcher(None, classical, s9['out'], autojunk=False)
    margins = span_margins(s9)
    ops = []
    for op, i1, i2, j1, j2 in sm.get_opcodes():
        if op == 'equal':
            continue
        m = min(margins[j1:j2]) if j2 > j1 and margins else s9['margin']
        ops.append((classical[i1:i2], s9['out'][j1:j2], m, i1, i2))
    return ops


def apply_ops(classical, s9, keep):
    """keep(c_chunk,s_chunk,margin)->bool のchunkだけS9側へ。"""
    if nfkc(classical) == nfkc(s9['out']):
        return classical
    sm = difflib.SequenceMatcher(None, classical, s9['out'], autojunk=False)
    margins = span_margins(s9)
    out = []
    for op, i1, i2, j1, j2 in sm.get_opcodes():
        if op == 'equal':
            out.append(classical[i1:i2])
            continue
        c, s = classical[i1:i2], s9['out'][j1:j2]
        m = min(margins[j1:j2]) if j2 > j1 and margins else s9['margin']
        out.append(s if keep(c, s, m) else c)
    return ''.join(out)


KANA_ONLY = __import__('re').compile(r'^[ぁ-ゖァ-ヺー・]+$')


def part_b(name):
    label = 'big4000 文脈なし' if name == 'big' else '最小対252 左+画面'
    print(f'== B) 順序とゲート: {label}')
    rows, pool, segs, classical, s9 = load_set(name)
    seg_spans = load_seg_spans(
        f'{TOOLS}/eval-out14/{"pool200_big" if name == "big" else "mp_base"}.segments.tsv')
    h57m = load_h57_margin(
        f'{TOOLS}/eval-out14/{"pool200_big" if name == "big" else "mp_base"}.scores.tsv')
    agree = load_stage_agree(
        f'{TOOLS}/eval-out14/{"pool200_big" if name == "big" else "mp_base"}.stages.tsv')
    has_ctx = {i: bool(r['ctx'] or r['screen']) for i, r in rows.items()}

    def base_keep(i, th=500, require_cand=True):
        def keep(c, s, m):
            if m < th:
                return False
            if c and s and lenient_eq(c, s):
                return False
            if require_cand and s and nfkc(s) not in segs.get(i, set()) \
                    and s not in ((rows[i]['ctx'] or rows[i]['screen']) or ''):
                return False
            return True
        return keep

    policies = {}

    def add(pname, fn):
        policies[pname] = {i: fn(i) for i in rows}

    add('古典のみ', lambda i: classical[i])
    add('S9文全体(無条件)', lambda i: s9[i]['out'])
    for th in (0, 100, 300, 500, 1000, 2000):
        add(f'検証chunk th{th}',
            lambda i, th=th: apply_ops(classical[i], s9[i], base_keep(i, th)))
    add('検証th500 候補必須なし',
        lambda i: apply_ops(classical[i], s9[i],
                            base_keep(i, 500, require_cand=False)))
    for th in (500, 1000, 2000):
        add(f'文全体margin>={th}',
            lambda i, th=th: s9[i]['out'] if s9[i]['margin'] >= th
            else classical[i])
    # chunk数上限（th500で通るchunkが上限超なら文ごと見送り）
    for cap in (1, 2):
        def capped(i, cap=cap):
            ops = [o for o in chunk_ops(classical[i], s9[i])
                   if base_keep(i)(o[0], o[1], o[2])]
            if len(ops) > cap:
                return classical[i]
            return apply_ops(classical[i], s9[i], base_keep(i))
        add(f'検証th500 chunk<={cap}', capped)
    # かな化chunk禁止（S9側がかなだけ・古典側に漢字）
    add('検証th500 かな化禁止', lambda i: apply_ops(
        classical[i], s9[i],
        lambda c, s, m: base_keep(i)(c, s, m)
        and not (s and KANA_ONLY.match(s) and not KANA_ONLY.match(c or 'あ'))))
    # 同音だけ: 古典chunkとS9chunkが同じ読み区間の候補同士
    def homophone_only(i):
        spans = seg_spans.get(i, {})
        surf2spans = collections.defaultdict(set)
        for key, slot in spans.items():
            for surf in slot:
                surf2spans[surf].add(key)

        def keep(c, s, m):
            if not base_keep(i)(c, s, m):
                return False
            return bool(surf2spans.get(nfkc(c), set())
                        & surf2spans.get(nfkc(s), set()))
        return apply_ops(classical[i], s9[i], keep)
    add('検証th500 同音のみ', homophone_only)
    # 古典h57マージン条件: 古典が迷っている文だけS9を許す／逆
    for lim in (0.5, 1.0, 2.0):
        add(f'検証th500 h57margin<{lim}',
            lambda i, lim=lim: apply_ops(classical[i], s9[i], base_keep(i))
            if h57m.get(i, 99) < lim else classical[i])
        add(f'検証th500 h57margin>={lim}',
            lambda i, lim=lim: apply_ops(classical[i], s9[i], base_keep(i))
            if h57m.get(i, 99) >= lim else classical[i])
    # 古典段一致で保護（全段一致なら触らない／不一致だけ許す）
    add('検証th500 段不一致のみ',
        lambda i: classical[i] if agree.get(i, False)
        else apply_ops(classical[i], s9[i], base_keep(i)))
    add('検証th500 段一致のみ',
        lambda i: apply_ops(classical[i], s9[i], base_keep(i))
        if agree.get(i, False) else classical[i])
    # 文脈ありだけ緩める（mpで意味を持つ。bigは全件文脈なし=th1000側）
    add('文脈ありth100/なしth1000', lambda i: apply_ops(
        classical[i], s9[i], base_keep(i, 100 if has_ctx[i] else 1000)))
    add('文脈ありth0/なしth500', lambda i: apply_ops(
        classical[i], s9[i], base_keep(i, 0 if has_ctx[i] else 500)))
    # S9先行→古典で巻き戻し: S9 top1から、古典chunkが区間候補で
    # marginVsRivalが高い（古典が強く推す）chunkだけ古典へ戻す
    def s9_first(i, rival_th=2.0):
        spans = seg_spans.get(i, {})
        surf_margin = {}
        for slot in spans.values():
            for surf, m in slot.items():
                surf_margin[surf] = max(surf_margin.get(surf, -1e18), m)

        def keep(c, s, m):
            # keep=True はS9側を残す。古典が強い区間は戻す。
            if c and s and lenient_eq(c, s):
                return False
            return surf_margin.get(nfkc(c), -1e18) < rival_th
        return apply_ops(classical[i], s9[i], keep)
    for rt in (0.0, 2.0, 5.0):
        add(f'S9先行→古典巻戻し rival<{rt}', lambda i, rt=rt: s9_first(i, rt))
    # marginをchunk長で割る（長いchunkほど厳しく）
    add('検証 margin/字>=500', lambda i: apply_ops(
        classical[i], s9[i],
        lambda c, s, m: base_keep(i, 0)(c, s, m)
        and m / max(1, len(s)) >= 500))

    for pname, outs in policies.items():
        print(f"  {pname:32s} {fmt(stats(rows, outs, classical), len(rows))}")
    return rows, classical, policies


def part_b_agree_mp():
    """2回一致ゲート: ctx有りS9とctx無しS9が同じ表記を出すchunkだけ緩める。"""
    print('== B2) 2回一致ゲート: 最小対252')
    rows, pool, segs, classical, s9ctx = load_set('mp')
    s9none = load_s9(f'{TOOLS}/eval-out8/s9_none.out.tsv')
    cue = {i: (r['ctx'] or r['screen']) for i, r in rows.items()}

    def policy(th_agree, th_dis):
        outs = {}
        for i in rows:
            agree_chunks = {o[1] for o in chunk_ops(classical[i], s9none[i])}

            def keep(c, s, m, i=i):
                th = th_agree if s in agree_chunks else th_dis
                if m < th:
                    return False
                if c and s and lenient_eq(c, s):
                    return False
                if s and nfkc(s) not in segs.get(i, set()) \
                        and s not in ((rows[i]['ctx'] or rows[i]['screen']) or ''):
                    return False
                return True
            outs[i] = apply_ops(classical[i], s9ctx[i], keep)
        return outs

    for ta, td in ((100, 1000), (0, 500), (100, 500), (500, 2000)):
        outs = policy(ta, td)
        print(f"  一致th{ta}/不一致th{td}: {fmt(stats(rows, outs, classical), len(rows))}")
    # ctx有無でtop1が一致する文だけ文全体採用
    outs = {i: s9ctx[i]['out'] if nfkc(s9ctx[i]['out']) == nfkc(s9none[i]['out'])
            else classical[i] for i in rows}
    print(f"  top1一致文だけ文全体: {fmt(stats(rows, outs, classical), len(rows))}")


def part_three_class(big_policies, mp_policies):
    print('== C) 三分類（高い・安い・許容・全部かな別枚）')
    from three_class_shadow import Classifier
    from chip_cost_shadow import load_items
    picks = {
        'big': ['古典のみ', 'S9文全体(無条件)', '検証chunk th500',
                '検証chunk th100', '検証th500 同音のみ',
                '検証th500 段不一致のみ', 'S9先行→古典巻戻し rival<2.0'],
        'mp': ['古典のみ', 'S9文全体(無条件)', '検証chunk th500',
               '検証chunk th100', '文脈ありth100/なしth1000',
               '検証th500 同音のみ'],
    }
    for name, pols in (('big', big_policies), ('mp', mp_policies)):
        items = load_items(name)
        clf = Classifier(name, items)
        for pname in picks[name]:
            if pname not in pols:
                continue
            rows = clf.rows(pols[pname])
            main = collections.Counter(r['main'] for r in rows)
            sub = collections.Counter(r['sub'] for r in rows)
            mid = (sub['中くらい（手数）']
                   + sub['中くらい（手数）・部分かな（内容語）'])
            print(f"  {name} {pname:32s} exact{main['exact']} 許容{main['許容']}"
                  f" 安い{main['安い']}(中くらい{mid}) 高い{main['高い']}"
                  f" 全部かな{main['全部かな']}")


def main():
    part_a_mp()
    if '--skip-big-feed' not in sys.argv:
        part_a_big()
    _, _, big_policies = part_b('big')
    _, _, mp_policies = part_b('mp')
    part_b_agree_mp()
    if '--skip-three-class' not in sys.argv:
        part_three_class(big_policies, mp_policies)
    log('完了')


if __name__ == '__main__':
    main()
