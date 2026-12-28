#!/usr/bin/env python3
"""文脈側＋表記の影評価（2026-12-28）: 画面構造化 / 相手表記同調 / 表記好みの文脈条件。

既定挙動は変えない。報告用80対は使わない。端末ログ原文は使わない。
最小対は調整用126対（主指標252件）＋notation別枠12件、extraは
hira46/screen96/names108（既存キャッシュ）。

1) 画面構造化: screen種の手がかり文を「相手文」とみなし、対の相手側
   （競合を支持する文）を「自分の文」として合成する。UIノイズ・話者分離・
   相手だけ/自分だけ/混在/順序/中立な自分の文/時刻・既読等の条件を
   S9 top1で比較する。既存キャッシュ（clean/UIノイズ/除去後/なし/左のみ）は
   再利用し、新条件だけ s9batch で再推論する（252件×条件、キャッシュは
   ~/workspace/tools/eval-out17/）。自分の文=競合支持文は敵対的合成であり、
   実画面での頻度を表さない（分離の価値の上限・誤帰属の害を見る条件）。
2) 相手表記同調の強度スイープ: notation_shadow.apply_notation の条件を
   パラメータ化（かな最小長・語境界・漢字境界・同音異義ガード・方向・
   区間境界の緩和=記録タイリング・出現回数・画面の出所）して、
   notation12＋extra-hira（rel/top/adv/base）＋損傷確認（主指標252・
   extra screen/names）で exact の直し/壊し（厳密一致基準）と
   lenient直し/壊し、全部かな化遷移を見る。表記ゆれは lenient では
   直し/壊しに出ないため、主指標は exact 差分。
3) 表記好みの文脈条件付き: (a) 実データ競合（相手表記 vs 自分の学習表記=
   競合表記を仮定）で無条件/相手優先/条件付きを比べる。mp notationと
   extra-hira rel/top は正解が相手側、adv は正解が古典側という設計のため、
   「相手優先が勝つ」自体は構成上自明で、見るのは adv を弾ける条件と
   rel/top を落とさない条件の両立。(b) 合成グリッド（読み長×明示回数×
   競合×経過日数×文脈一致×相手一致）で現行UserHistory条件・無条件・
   文脈条件付きの発火率を、安定した表記好み／文脈依存の同音／相手同調希望
   の3シナリオで比べる。グリッドの等重みは任意であり実頻度ではない。

事後スイープの選択バイアス: 2)3) の条件格子は結果を見て選んだ最良点を
既定化根拠にしない。ここでは効く方向と壊れる方向の切り分けだけを出す。
"""
import collections
import itertools
import os
import re
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                '..', 'eval_border'))
from ev2 import lenient_eq, nfkc  # noqa: E402
from notation_learning_shadow import current_best, proposed_weight  # noqa: E402
from notation_shadow import (KANJI, KANA_ONLY, kanji_occurrence,  # noqa: E402
                             kana_occurrence, kanji_stem,
                             load_classical_segments, load_records,
                             same_meaning_notation, to_hira)
from s9_verify import TOOLS, load_pool  # noqa: E402

CACHE = os.path.expanduser('~/workspace/tools/eval-out17')
UI = ('音声通話を開始 その他のオプション フィード アイデア 目標 '
      'Museネットワーク マル コピー 共有 送信 設定 メニュー 戻る 閉じる '
      '検索 ホーム 通知')
NEUTRAL_OWN = 'おはよう。今日もよろしくね。'


# ---------- 共通 ----------
def load_mp():
    rows = {}
    for line in open(f'{TOOLS}/eval-out6/minimal_pairs_tune.tsv',
                     encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id':
            continue
        rows[f[0]] = dict(id=f[0], ctx=f[2], reading=f[3],
                          exp=f[4].split('|'), screen=f[5], pair=f[6],
                          kind=f[7], subtype=f[8],
                          rivals=f[9].split('|') if f[9] else [])
    return rows


def load_extra():
    rows, meta = {}, {}
    for line in open(f'{TOOLS}/eval-out11/extra.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        rows[f[0]] = dict(id=f[0], ctx=f[2], reading=f[3],
                          exp=f[4].split('|'),
                          screen=f[5] if len(f) > 5 else '')
    for line in open(f'{TOOLS}/eval-out11/extra_meta.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        meta[f[0]] = (f[1], f[2])
    return rows, meta


def exact_ok(out, exp):
    return nfkc(out) in {nfkc(x) for x in exp}


def lenient_ok(out, exp):
    return any(lenient_eq(out, x) for x in exp)


def is_all_kana(s):
    core = re.sub(r'[^ぁ-ゖァ-ヺー㐀-䶿一-鿿豈-﫿々]', '', nfkc(s))
    return bool(core) and not KANJI.search(core)


# ---------- 1) 画面構造化 ----------
def load_s9_out(path):
    d = {}
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) >= 2:
            d[f[0]] = f[1]
    return d


def s9_run(name, inputs):
    """inputs: {id: (ctx, reading)}。キャッシュがあれば再利用。"""
    os.makedirs(CACHE, exist_ok=True)
    path = os.path.join(CACHE, f'mp_{name}_s9.out.tsv')
    if os.path.exists(path):
        return load_s9_out(path)
    inp = ''.join(f'{i}\t{ctx}\t{rd}\n' for i, (ctx, rd) in inputs.items())
    r = subprocess.run(
        [os.path.expanduser('~/workspace/tools/s9/s9batch'),
         os.path.expanduser('~/workspace/tools/s9/kkc_lex_v6.bin'),
         os.path.expanduser('~/workspace/tools/s9/kkc_model_s9v5.bin')],
        input=inp, capture_output=True, text=True, check=True)
    with open(path, 'w', encoding='utf-8') as fh:
        fh.write(r.stdout)
    return load_s9_out(path)


def screen_conditions(rows):
    """screen種だけ画面を合成し、left/intraは既存ctxのまま（条件間で不変）。

    戻り値 {条件名: {id: ctx}}。相手文=screen欄、自分の文=対の相手側screen
    （競合支持）。notation行も同じ合成（主指標集計からは外す）。
    """
    mate = {}
    by_pair = collections.defaultdict(list)
    for r in rows.values():
        by_pair[r['pair']].append(r)
    for pair_rows in by_pair.values():
        for r in pair_rows:
            others = [x for x in pair_rows if x['id'] != r['id']]
            mate[r['id']] = others[0]['screen'] if others else ''

    def build(fn):
        out = {}
        for i, r in rows.items():
            if r['kind'] == 'screen' and r['screen']:
                out[i] = fn(r['screen'], mate[i])
            else:
                out[i] = r['ctx'] or r['screen']
        return out

    return {
        # 既存キャッシュで測済み（再現確認用に併記、再推論しない）
        'clean_相手のみ(既存)': None,
        'ui_raw(既存)': None,
        'ui_filtered(既存)': None,
        'none(既存)': None,
        # 新条件（再推論）
        'partner+own競合': build(lambda p, o: f'{p} {o}'),
        'own競合+partner': build(lambda p, o: f'{o} {p}'),
        'own競合のみ(誤帰属)': build(lambda p, o: o),
        'ui+partner+own競合': build(lambda p, o: f'{UI} {p} {o} {UI}'),
        'partner+own中立': build(lambda p, o: f'{p} {NEUTRAL_OWN}'),
        'own中立+partner': build(lambda p, o: f'{NEUTRAL_OWN} {p}'),
        '時刻既読+partner': build(lambda p, o: f'12:34 既読 {p} 12:35'),
        'partner重複': build(lambda p, o: f'{p} {p}'),
        'partner+own競合+partner': build(lambda p, o: f'{p} {o} {p}'),
    }


def eval_s9_condition(name, outs, rows, classical):
    main = [r for r in rows.values() if r['subtype'] != 'notation']
    scr = [r for r in main if r['kind'] == 'screen']
    def stats(sel):
        ok = sum(exact_ok(outs[r['id']], r['exp']) for r in sel)
        rival = sum(any(nfkc(outs[r['id']]) == nfkc(x) for x in r['rivals'])
                    for r in sel)
        pairs = collections.defaultdict(list)
        for r in sel:
            pairs[r['pair']].append(exact_ok(outs[r['id']], r['exp']))
        both = sum(all(v) for v in pairs.values() if len(v) == 2)
        return ok, rival, both, len(pairs)
    ok, rival, both, npair = stats(main)
    sok, srival, sboth, snpair = stats(scr)
    fix = brk = 0
    for r in main:
        c_ok = exact_ok(classical[r['id']], r['exp'])
        o_ok = exact_ok(outs[r['id']], r['exp'])
        fix += o_ok and not c_ok
        brk += c_ok and not o_ok
    print(f'{name:26s} 全体 件{ok}/252 対両側{both}/126 競合{rival} '
          f'古典比直し/壊し={fix}/{brk} 重み付き={fix-2*brk:+d} | '
          f'screen種 件{sok}/{len(scr)} 対両側{sboth}/{snpair} 競合{srival}')


def part1(rows):
    print('== 1) 画面構造化（S9 top1、最小対調整用126対・主指標252件）')
    classical_pool = load_pool(f'{TOOLS}/eval-out6/mp_tune_base.pool.tsv')
    classical = {i: p['final'] for i, p in classical_pool.items()}
    main = [r for r in rows.values() if r['subtype'] != 'notation']
    ok = sum(exact_ok(classical[r['id']], r['exp']) for r in main)
    print(f'{"古典最終(参考)":26s} 全体 件{ok}/252')
    cached = {
        'clean_相手のみ(既存)': f'{TOOLS}/eval-out8/s9_ctx.out.tsv',
        'ui_raw(既存)': f'{TOOLS}/eval-out9/mp_uinoisy_s9.out.tsv',
        'ui_filtered(既存)': f'{TOOLS}/eval-out9/mp_filtered_s9.out.tsv',
        'none(既存)': f'{TOOLS}/eval-out8/s9_none.out.tsv',
    }
    conds = screen_conditions(rows)
    for name, ctxs in conds.items():
        if name in cached:
            outs = load_s9_out(cached[name])
        else:
            slug = re.sub(r'[^0-9A-Za-z]+', '_', name).strip('_')
            # 条件名の日本語が消えて衝突しないよう連番を付ける
            slug = f'cond{list(conds).index(name):02d}_{slug}'
            outs = s9_run(slug, {i: (ctxs[i], rows[i]['reading'])
                                 for i in rows})
        eval_s9_condition(name, outs, rows, classical)
    print('読み方: clean=話者分離済み相手のみ（オラクル構造化）、'
          'partner+own=UI除去済みだが話者混在、ui+partner+own=生画面相当、'
          'own競合のみ=相手文を落として自分の文を相手と誤帰属した下限。')


# ---------- 2) 相手表記同調スイープ ----------
def count_occurrences(screen, surface, kana):
    """語境界条件を満たす出現回数（min_occ用）。"""
    n, start = 0, 0
    while True:
        j = screen.find(surface, start)
        if j < 0:
            return n
        if kana:
            # kana_occurrence と同じ後方境界判定を1出現分だけ行う
            from notation_shadow import BOUNDARY_AFTER, PARTICLE_AFTER
            pos = j + len(surface)
            after = screen[pos] if pos < len(screen) else ''
            if not after or after in PARTICLE_AFTER or \
                    screen.startswith(BOUNDARY_AFTER, pos):
                n += 1
        else:
            before = screen[j - 1] if j > 0 else ''
            after = screen[j + len(surface)] \
                if j + len(surface) < len(screen) else ''
            if not (before and KANJI.match(before)) and \
                    not (after and KANJI.match(after)):
                n += 1
        start = j + 1


def apply_notation_param(reading, classical, segs, records, screen,
                         min_kana=3, kana_boundary=True,
                         kanji_boundary=True, family_guard=True,
                         direction='both', tiling=False, min_occ=1):
    """notation_shadow.apply_notation のパラメータ化版（既定値=現行）。"""
    if not screen or segs is None:
        return classical, 0
    cands = []
    if direction in ('both', 'kana'):
        for s in range(len(reading)):
            for e in range(s + min_kana, len(reading) + 1):
                kana = reading[s:e]
                hit = kana_occurrence(screen, kana) if kana_boundary \
                    else kana in screen
                if hit and count_occurrences(screen, kana, True) >= min_occ:
                    cands.append((s, e, kana))
    kanji_families = collections.defaultdict(set)
    for s, e, rd, surface in records:
        stem = kanji_stem(surface)
        if stem:
            kanji_families[(s, e)].add(stem)
    if direction in ('both', 'kanji'):
        for s, e, rd, surface in records:
            if e - s >= 2 and not KANA_ONLY.match(surface):
                hit = kanji_occurrence(screen, surface) if kanji_boundary \
                    else surface in screen
                if hit and count_occurrences(screen, surface, False) >= min_occ:
                    cands.append((s, e, surface))
    bounds = {s for _, _, s, _ in segs} | {e for _, _, _, e in segs}
    cands = [c for c in cands if c[0] in bounds and c[1] in bounds]
    if tiling:
        # 古典区間を記録で再タイリングし、片側だけ相手表記に替えた合成候補。
        # 例: 古典 優しい人（1区間）→ 記録 やさしい＋人。古典側の片側表記は
        # 残り部分が古典表記の接尾/接頭と一致するときだけ復元できる。
        rec_by_span = collections.defaultdict(set)
        for s, e, rd, surface in records:
            rec_by_span[(s, e)].add(surface)
        extra = []
        for tok, rd, s, e in segs:
            for mid in range(s + 1, e):
                for left in rec_by_span.get((s, mid), ()):
                    for right in rec_by_span.get((mid, e), ()):
                        if left + right == tok:
                            continue
                        # 左だけ相手表記（右は古典の接尾と一致、左片は意味束ね可）
                        if right and tok.endswith(right):
                            piece = tok[:len(tok) - len(right)]
                            if piece and piece != left and \
                                    same_meaning_notation(reading[s:mid],
                                                          piece, left) and \
                                    _piece_hit(screen, left, mid - s):
                                extra.append((s, e, left + right))
                        # 右だけ相手表記（左は古典の接頭と一致）
                        if left and tok.startswith(left):
                            piece = tok[len(left):]
                            if piece and piece != right and \
                                    same_meaning_notation(reading[mid:e],
                                                          piece, right) and \
                                    _piece_hit(screen, right, e - mid):
                                extra.append((s, e, left + right))
        cands += extra
    cands.sort(key=lambda c: (-(c[1] - c[0]), c[0]))
    chosen, used = [], [False] * len(reading)
    for s, e, surface in cands:
        if any(used[s:e]):
            continue
        classical_span = ''.join(t for t, _, ss, ee in segs
                                 if ss >= s and ee <= e)
        if not classical_span or classical_span == surface:
            continue
        if tiling and (s, e) in {(ss, ee) for _, _, ss, ee in segs}:
            # 合成候補は片側の意味束ねを生成時に確認済みとして扱う代わりに、
            # 全体がかな化/漢字化のどちらか一方への寄せであることだけ見る
            if not (KANA_ONLY.match(surface)
                    or KANA_ONLY.match(classical_span)
                    or same_meaning_notation(reading[s:e], classical_span,
                                             surface)
                    or _tiling_piece_ok(reading, s, e, classical_span,
                                        surface, records)):
                continue
        elif not same_meaning_notation(reading[s:e], classical_span, surface):
            continue
        if family_guard and KANA_ONLY.match(classical_span) \
                and not KANA_ONLY.match(surface) \
                and len(kanji_families.get((s, e), ())) > 1:
            continue
        chosen.append((s, e, surface))
        for k in range(s, e):
            used[k] = True
    if not chosen:
        return classical, 0
    out, pos = [], 0
    seg_by_start = {s: (t, e) for t, _, s, e in segs}
    chosen_by_start = {s: (e, surface) for s, e, surface in chosen}
    while pos < len(reading):
        if pos in chosen_by_start:
            e, surface = chosen_by_start[pos]
            out.append(surface)
            pos = e
        elif pos in seg_by_start:
            t, e = seg_by_start[pos]
            out.append(t)
            pos = e
        else:
            return classical, 0
    return ''.join(out), len(chosen)


def _piece_hit(screen, surface, reading_len):
    """タイリング片の相手出現。かな片は3字以上、漢字片は読み2字以上
    （1字片の偶然一致で 嬉いです のような合成をしない）。"""
    if KANA_ONLY.match(surface):
        return reading_len >= 3 and kana_occurrence(screen, surface)
    return reading_len >= 2 and kanji_occurrence(screen, surface)


def _tiling_piece_ok(reading, s, e, classical_span, surface, records):
    """合成候補の差分片が意味束ねできるか（記録タイリングで片側を特定）。"""
    rec_by_span = collections.defaultdict(set)
    for ss, ee, rd, surf in records:
        rec_by_span[(ss, ee)].add(surf)
    for mid in range(s + 1, e):
        for left in rec_by_span.get((s, mid), ()):
            for right in rec_by_span.get((mid, e), ()):
                if left + right != surface:
                    continue
                if classical_span.endswith(right):
                    piece = classical_span[:len(classical_span) - len(right)]
                    if same_meaning_notation(reading[s:mid], piece, left):
                        return True
                if classical_span.startswith(left):
                    piece = classical_span[len(left):]
                    if same_meaning_notation(reading[mid:e], piece, right):
                        return True
    return False


class NotationSets:
    def __init__(self):
        mp = load_mp()
        self.mp = mp
        self.mp_pool = load_pool(f'{TOOLS}/eval-out6/mp_tune_base.pool.tsv')
        self.mp_segs = load_classical_segments(
            f'{TOOLS}/eval-out6/mp_tune_base.scores.tsv', self.mp_pool)
        self.mp_recs = load_records(
            f'{TOOLS}/eval-out6/mp_tune_base.segments.tsv')
        ex, meta = load_extra()
        self.ex, self.meta = ex, meta
        self.ex_pool = load_pool(f'{TOOLS}/eval-out11/extra_base.pool.tsv')
        self.ex_segs = load_classical_segments(
            f'{TOOLS}/eval-out11/extra_base.scores.tsv', self.ex_pool)
        self.ex_recs = load_records(
            f'{TOOLS}/eval-out11/extra_base.segments.tsv')

    def groups(self):
        mp_not = {i: r for i, r in self.mp.items()
                  if r['subtype'] == 'notation'}
        mp_main = {i: r for i, r in self.mp.items()
                   if r['subtype'] != 'notation'}
        hira = {i: r for i, r in self.ex.items()
                if self.meta[i][0] == 'hira'}
        damage = {i: r for i, r in self.ex.items()
                  if self.meta[i][0] in ('screen', 'names')}
        return [('mp_not12', mp_not, self.mp_pool, self.mp_segs,
                 self.mp_recs),
                ('mp_main252', mp_main, self.mp_pool, self.mp_segs,
                 self.mp_recs),
                ('hira46', hira, self.ex_pool, self.ex_segs, self.ex_recs),
                ('ex_scr+names', damage, self.ex_pool, self.ex_segs,
                 self.ex_recs)]

    def run(self, screen_fn=None, **kw):
        """screen_fn(id,row)->画面文字列。既定はrowのscreen欄。"""
        res = {}
        for gname, rows, pool, segs, recs in self.groups():
            exact0 = exact1 = changed = efix = ebrk = lfix = lbrk = 0
            kana_new = 0
            sub = collections.Counter()
            for i, r in rows.items():
                classical = pool[i]['final']
                screen = screen_fn(i, r) if screen_fn else r['screen']
                out, n = apply_notation_param(
                    r['reading'], classical, segs.get(i), recs.get(i, []),
                    screen, **kw)
                ok0, ok1 = exact_ok(classical, r['exp']), exact_ok(out, r['exp'])
                exact0 += ok0
                exact1 += ok1
                if n:
                    changed += 1
                    efix += ok1 and not ok0
                    ebrk += ok0 and not ok1
                    l0 = lenient_ok(classical, r['exp'])
                    l1 = lenient_ok(out, r['exp'])
                    lfix += l1 and not l0
                    lbrk += l0 and not l1
                    kana_new += is_all_kana(out) and not is_all_kana(classical)
                    if gname == 'hira46':
                        sub[(self.meta[i][1], 'fix' if ok1 and not ok0 else
                             'brk' if ok0 and not ok1 else 'neu')] += 1
            res[gname] = dict(n=len(rows), exact0=exact0, exact1=exact1,
                              changed=changed, efix=efix, ebrk=ebrk,
                              lfix=lfix, lbrk=lbrk, kana_new=kana_new,
                              sub=dict(sub))
        return res


def print_notation(label, res):
    parts = []
    for g in ('mp_not12', 'hira46', 'mp_main252', 'ex_scr+names'):
        r = res[g]
        parts.append(f"{g} exact{r['exact0']}->{r['exact1']} "
                     f"変更{r['changed']} 直/壊={r['efix']}/{r['ebrk']} "
                     f"lenient{r['lfix']}/{r['lbrk']} 全部かな新規{r['kana_new']}")
    print(f"{label:34s} " + ' | '.join(parts))
    sub = res['hira46']['sub']
    if sub:
        print(f"{'':34s} hira内訳 " + ' '.join(
            f'{k[0]}:{k[1]}{v}' for k, v in sorted(sub.items())))


def part2(ns):
    print('== 2) 相手表記同調の強度スイープ（exact直し/壊し、現行=既定値）')
    variants = [
        ('現行', {}),
        ('min_kana=2', dict(min_kana=2)),
        ('min_kana=4', dict(min_kana=4)),
        ('かな境界なし(部分文字列)', dict(kana_boundary=False)),
        ('漢字境界なし', dict(kanji_boundary=False)),
        ('同音異義ガードなし', dict(family_guard=False)),
        ('かな方向のみ', dict(direction='kana')),
        ('漢字方向のみ', dict(direction='kanji')),
        ('記録タイリング緩和', dict(tiling=True)),
        ('タイリング+ガードなし', dict(tiling=True, family_guard=False)),
        ('出現2回以上', dict(min_occ=2)),
        ('min_kana=2+タイリング', dict(min_kana=2, tiling=True)),
    ]
    for label, kw in variants:
        print_notation(label, ns.run(**kw))
    # 画面の出所: 相手のみ vs 自分の競合表記と混在 vs UIノイズ入り
    print('-- 画面の出所（mp_not12/hira46のみ画面を合成）')
    mate_screen = {}
    by_pair = collections.defaultdict(list)
    for r in ns.mp.values():
        by_pair[r['pair']].append(r)
    for prs in by_pair.values():
        for r in prs:
            mate_screen[r['id']] = [x['screen'] for x in prs
                                    if x['id'] != r['id']][0]
    print_notation('相手のみ(現行画面)',
                   ns.run(screen_fn=lambda i, r: r['screen']))
    print_notation('相手+自分競合表記',
                   ns.run(screen_fn=lambda i, r: (
                       f"{r['screen']} {mate_screen[i]}"
                       if i in mate_screen and r['screen'] else r['screen'])))
    print_notation('自分競合+相手',
                   ns.run(screen_fn=lambda i, r: (
                       f"{mate_screen[i]} {r['screen']}"
                       if i in mate_screen and r['screen'] else r['screen'])))
    print_notation('UIノイズ+相手+UI',
                   ns.run(screen_fn=lambda i, r: (
                       f"{UI} {r['screen']} {UI}" if r['screen'] else '')))
    print_notation('相手表記2回出現',
                   ns.run(screen_fn=lambda i, r: (
                       f"{r['screen']} {r['screen']}" if r['screen'] else '')))
    print_notation('出現2回以上×相手2回',
                   ns.run(min_occ=2, screen_fn=lambda i, r: (
                       f"{r['screen']} {r['screen']}" if r['screen'] else '')))


# ---------- 3) 表記好みの文脈条件付き ----------
def part3a(ns):
    """実データ競合: 自分の学習表記=競合表記（mp notation）/古典表記（hira）
    と仮定し、相手同調とどちらを優先するかを条件で切り替える。

    政策は「同調を適用するか否か」だけが違い、適用しない場合は古典
    （=自分の学習表記と一致する側）に留まる。mp notationでは古典が
    競合側でない行もあるため、これは近似であることを明記する。
    """
    print('== 3a) 表記好み vs 相手同調（実データ、適用条件の比較）')
    policies = [
        ('無条件に自分の表記(同調なし)', lambda i, r, out, n: False),
        ('無条件に相手同調(現行)', lambda i, r, out, n: True),
        ('相手同調は読み4字以上のみ',
         lambda i, r, out, n: len(r['reading']) >= 4),
        ('相手同調は結果が全部かなのときのみ',
         lambda i, r, out, n: is_all_kana(out)),
        ('相手同調はかな方向のみ',
         lambda i, r, out, n: is_all_kana(out)),
        ('相手同調は漢字方向のみ',
         lambda i, r, out, n: not is_all_kana(out)),
        ('相手出現2回以上のみ(画面1回では不可)',
         lambda i, r, out, n: False),
    ]
    for label, gate in policies:
        res = {}
        for gname, rows, pool, segs, recs in ns.groups():
            if gname not in ('mp_not12', 'hira46'):
                continue
            exact0 = exact1 = changed = efix = ebrk = 0
            for i, r in rows.items():
                classical = pool[i]['final']
                out, n = apply_notation_param(
                    r['reading'], classical, segs.get(i), recs.get(i, []),
                    r['screen'])
                if n and not gate(i, r, out, n):
                    out, n = classical, 0
                ok0, ok1 = exact_ok(classical, r['exp']), exact_ok(out, r['exp'])
                exact0 += ok0
                exact1 += ok1
                changed += bool(n)
                efix += ok1 and not ok0
                ebrk += ok0 and not ok1
            res[gname] = (exact0, exact1, changed, efix, ebrk)
        print(f"{label:38s} mp_not12 exact{res['mp_not12'][0]}->"
              f"{res['mp_not12'][1]} 直/壊={res['mp_not12'][3]}/"
              f"{res['mp_not12'][4]} | hira46 exact{res['hira46'][0]}->"
              f"{res['hira46'][1]} 直/壊={res['hira46'][3]}/{res['hira46'][4]}")


def part3b():
    """合成グリッド: 政策の発火率をシナリオ別に見る（等重み・任意）。"""
    print('== 3b) 表記好み政策の合成グリッド（等重み、実頻度ではない）')
    # 政策: (reading_len, explicit, conflict, age_days, ctx_match, partner)
    # ctx_match: none/left/right/both、partner: agree/disagree/none
    def current(L, ex, cf, age, ctx, partner):
        # 現行UserHistory: 単独学習想定。文脈一致は左右文脈の一致として近似
        left = '^' if ctx in ('left', 'both') else 'それ'
        right = '$' if ctx in ('right', 'both') else 'だね'
        return current_best('あ' * L, left, right, age * 86400000,
                            cf > 0) > 0

    def unconditional(L, ex, cf, age, ctx, partner):
        return proposed_weight('あ' * L, ex, age, cf) > 0

    def conditional(L, ex, cf, age, ctx, partner):
        # 明示2回以上・競合が明示未満に加え、文脈一致/相手一致/読み5字以上
        # のどれかがあるときだけ。相手が別表記なら自分の表記を出さない。
        if ex < 2 or cf >= ex or age > 90:
            return False
        if partner == 'disagree':
            return False
        return ctx != 'none' or partner == 'agree' or L >= 5

    def conditional_len(L, ex, cf, age, ctx, partner):
        # 読み長条件だけ（短い読みは同音異義に当たりやすいので文脈必須）
        if ex < 2 or cf >= ex or age > 90:
            return False
        if partner == 'disagree':
            return False
        return L >= 4 or ctx != 'none'

    policies = [('現行UserHistory', current),
                ('無条件(明示2回・半減期30日)', unconditional),
                ('文脈条件付き(一致/相手/長読み)', conditional),
                ('読み長条件付き(4字or文脈)', conditional_len)]
    grid = list(itertools.product(
        (2, 3, 4, 5, 6, 8), (1, 2, 3, 4), (0, 1, 2, 3),
        (0, 1, 7, 30, 90), ('none', 'left', 'right', 'both'),
        ('agree', 'disagree', 'none')))
    # シナリオ: 望ましい発火の定義
    scenarios = {
        '安定した表記好み(常に出したい)': lambda g: True,
        '文脈依存の同音(文脈一致時のみ)': lambda g: g[4] != 'none',
        '相手同調希望(相手不一致では出さない)':
            lambda g: g[5] != 'disagree',
        '相手同調+文脈依存': lambda g: g[4] != 'none' and g[5] != 'disagree',
    }
    for pname, fn in policies:
        fired = [fn(*g) for g in grid]
        print(f'{pname}: 発火率 {sum(fired)}/{len(grid)} '
              f'({sum(fired)/len(grid):.1%})')
        for sname, want in scenarios.items():
            tp = sum(f and want(g) for f, g in zip(fired, grid))
            fp = sum(f and not want(g) for f, g in zip(fired, grid))
            fn_ = sum(not f and want(g) for f, g in zip(fired, grid))
            # 直し=tp、壊し=fp とみなした重み付き（シナリオ内での相対比較用）
            print(f'    {sname}: 適合{tp} 誤発火{fp} 見逃し{fn_} '
                  f'重み付き(適合-2*誤発火)={tp-2*fp:+d}')
    # 読み長別の発火率（無条件 vs 条件付き、明示2回・競合0・1日後・文脈なし・相手なし）
    print('読み長別（明示2回・競合0・1日後・文脈なし・相手表記なし）:')
    for L in (2, 3, 4, 5, 6, 8):
        print(f'  読み{L}字: 現行={current(L,2,0,1,"none","none")} '
              f'無条件={unconditional(L,2,0,1,"none","none")} '
              f'文脈条件={conditional(L,2,0,1,"none","none")} '
              f'長さ条件={conditional_len(L,2,0,1,"none","none")}')


def main():
    rows = load_mp()
    part1(rows)
    ns = NotationSets()
    part2(ns)
    part3a(ns)
    part3b()


if __name__ == '__main__':
    main()
