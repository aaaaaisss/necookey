#!/usr/bin/env python3
"""表記分離の意味束ね実データ接続・影評価（2026-12-27）。

古典最終の区間（scores.tsv の tokens/readings）に対し、画面（相手表記とみなす）
にある表記が「同じ読み区間の表記ゆれ」なら、その区間だけ相手表記へ寄せる。

意味束ね規則（NotationLayer.sameMeaningNotation と同一定義）:
  同じ読み区間で、(a) 一方がかな/カタカナのみ（読みそのもの）、または
  (b) 漢字の幹が同じで送り仮名だけ違う、場合だけ同じ意味の表記ゆれとみなす。
  橋/箸 のような漢字同士の同音異義は束ねない（意味側の仕事）。
かな表記は区間候補記録に無いことがあるため、読み区間から合成する
（学校いった の いった）。漢字表記側は区間記録にあるものだけ使う。

評価: 最小対調整用 notation 12件（同調できるか）＋主指標252件と
extra hira/screen/names（意味側を壊さないか）。報告用候補80対は使わない。
既定挙動は変えない（影評価のみ）。
"""
import sys, os, re, collections
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from s9_verify import load_pool, TOOLS
from ev2 import lenient_eq, nfkc

KANJI = re.compile(r'[㐀-䶿一-鿿豈-﫿々]')
KANA_ONLY = re.compile(r'^[ぁ-ゖァ-ヺー]+$')


def to_hira(s):
    return ''.join(chr(ord(c) - 0x60) if 'ァ' <= c <= 'ヶ' else c for c in s)


def kanji_stem(s):
    """先頭の漢字並び（送り仮名の幹）。"""
    m = re.match(r'[㐀-䶿一-鿿豈-﫿々]+', s)
    return m.group(0) if m else ''


def same_meaning_notation(reading, a, b):
    """同じ読み区間の表記 a/b が意味を変えない表記ゆれか。"""
    if a == b:
        return True
    # (a) 一方がかなのみで読みと一致（ねてた/寝てた、いった/行った）
    for x, y in ((a, b), (b, a)):
        if KANA_ONLY.match(x) and to_hira(x) == to_hira(reading):
            return True
    # (b) 漢字の幹が同じで送り仮名の有無だけ違う（行なう/行う）。
    # 光る/光 のような活用語尾の脱落や 食べた/食べて の活用違いは束ねない。
    sa, sb = kanji_stem(a), kanji_stem(b)
    if sa and sa == sb:
        ra, rb = a[len(sa):], b[len(sb):]
        if ra and rb and (ra.endswith(rb) or rb.endswith(ra)) \
                and abs(len(ra) - len(rb)) == 1:
            return True
    return False


PARTICLE_AFTER = set('よよねなか、。！？!?・ ')
BOUNDARY_AFTER = ('から', 'けど', 'のに', 'って', 'と思う', 'とおもう', 'じゃん', 'よね',
                  'かも', 'かな', 'です', 'でしょ', 'だよ', 'だね', 'ても', 'たら', 'たり',
                  'ので', 'なら', 'し、', 'し。')


def kana_occurrence(screen, kana):
    """かな表記が画面で語として現れているか（後ろが助詞・句読点・末尾、または接続の始まり）。
    学校いったから の いった は拾い、いったい の いった は拾わない。NotationLayer と同一定義。"""
    start = 0
    while True:
        j = screen.find(kana, start)
        if j < 0:
            return False
        pos = j + len(kana)
        after = screen[pos] if pos < len(screen) else ''
        if not after or after in PARTICLE_AFTER:
            return True
        if screen.startswith(BOUNDARY_AFTER, pos):
            return True
        start = j + 1


def kanji_occurrence(screen, surface):
    """漢字表記が画面で独立した語として現れているか（前後が漢字でない）。"""
    start = 0
    while True:
        j = screen.find(surface, start)
        if j < 0:
            return False
        before = screen[j - 1] if j > 0 else ''
        after = screen[j + len(surface)] if j + len(surface) < len(screen) else ''
        if not (before and KANJI.match(before)) and not (after and KANJI.match(after)):
            return True
        start = j + 1


def load_classical_segments(scores_path, pool):
    """古典最終表記の区間列（表記, 読み, 開始, 終了）。scores に無ければ None。"""
    by_id = collections.defaultdict(list)
    for line in open(scores_path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 6:
            continue
        by_id[f[0]].append((f[2], f[4].split('/'), f[5].split('/')))
    out = {}
    for i, p in pool.items():
        final = p['final']
        hit = next((x for x in by_id.get(i, []) if nfkc(x[0]) == nfkc(final)), None)
        if hit is None:
            out[i] = None
            continue
        segs, pos = [], 0
        for tok, rd in zip(hit[1], hit[2]):
            segs.append((tok, rd, pos, pos + len(rd)))
            pos += len(rd)
        out[i] = segs
    return out


def load_records(path):
    d = collections.defaultdict(list)
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 6:
            continue
        d[f[0]].append((int(f[1]), int(f[2]), f[3], f[4]))
    return d


def apply_notation(reading, classical, segs, records, screen):
    """相手表記（screen）への同調を区間単位で適用。戻り値 (表記, 変更区間数)。"""
    if not screen or segs is None:
        return classical, 0
    # 置換候補: (開始, 終了, 新表記)。長い区間を優先し重なりは避ける。
    cands = []
    # (1) かな表記への同調: 読み区間そのものが画面にある（いった型）。
    # 2字かなは同音の別語（あめ=雨/飴、はし=端/橋）に当たりやすいので3字以上、
    # 画面での出現が語の途中（はしって の はし）でないことも見る。
    for s in range(len(reading)):
        for e in range(s + 3, len(reading) + 1):
            kana = reading[s:e]
            if kana_occurrence(screen, kana):
                cands.append((s, e, kana))
    # (2) 漢字表記への同調: 区間記録の表記が画面にある（寝てた型）。
    # 画面でより長い語の一部（山崎の山、作るの作）は証拠にしない。
    # 古典がかなの場合は、その読み区間の漢字表記が実質1系統だけのとき限る
    # （とる→撮る/取る のような同音異義の選択は意味側の仕事で束ねない）。
    kanji_families = collections.defaultdict(set)
    for s, e, rd, surface in records:
        stem = kanji_stem(surface)
        if stem:
            kanji_families[(s, e)].add(stem)
    for s, e, rd, surface in records:
        if e - s >= 2 and not KANA_ONLY.match(surface) \
                and kanji_occurrence(screen, surface):
            cands.append((s, e, surface))
    # 古典区間の境界に合う候補だけ（区間列の連結範囲と一致）
    bounds = {s for _, _, s, _ in segs} | {e for _, _, _, e in segs}
    cands = [c for c in cands if c[0] in bounds and c[1] in bounds]
    cands.sort(key=lambda c: (-(c[1] - c[0]), c[0]))
    chosen, used = [], [False] * len(reading)
    for s, e, surface in cands:
        if any(used[s:e]):
            continue
        # その範囲の古典表記と意味束ねできるか
        classical_span = ''.join(t for t, _, ss, ee in segs if ss >= s and ee <= e)
        if not classical_span or classical_span == surface:
            continue
        if not same_meaning_notation(reading[s:e], classical_span, surface):
            continue
        if KANA_ONLY.match(classical_span) and not KANA_ONLY.match(surface) \
                and len(kanji_families.get((s, e), ())) > 1:
            continue  # 同音異義の選択になるので表記レイヤーでは触らない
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


def evaluate(name, rows, pool, segs_map, records_map):
    exact0 = exact1 = changed = fix = brk = 0
    cases = []
    for i, r in rows.items():
        classical = pool[i]['final']
        out, n = apply_notation(r['reading'], classical, segs_map.get(i),
                                records_map.get(i, []), r.get('screen') or '')
        ok0 = nfkc(classical) in {nfkc(x) for x in r['exp']}
        ok1 = nfkc(out) in {nfkc(x) for x in r['exp']}
        exact0 += ok0
        exact1 += ok1
        if n:
            changed += 1
            lok0 = any(lenient_eq(classical, x) for x in r['exp'])
            lok1 = any(lenient_eq(out, x) for x in r['exp'])
            if lok1 and not lok0:
                fix += 1
            elif lok0 and not lok1:
                brk += 1
            cases.append((i, r['reading'], '|'.join(r['exp']), classical, out))
    print(f'{name}: n={len(rows)} exact {exact0}->{exact1} 変更{changed} '
          f'lenient直し/壊し={fix}/{brk} 重み付き={fix-2*brk:+d}')
    for c in cases:
        print(f'  {c[0]} {c[1]} 正解={c[2]} 古典={c[3]} -> {c[4]}')
    return exact0, exact1, fix, brk


def main():
    # 最小対調整用（notation 12件＋主指標252件、報告用候補は含まない）
    mp_rows = {}
    for line in open(f'{TOOLS}/eval-out6/minimal_pairs_tune.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id':
            continue
        mp_rows[f[0]] = dict(reading=f[3], exp=f[4].split('|'),
                             screen=f[5] if len(f) > 5 else '',
                             subtype=f[8] if len(f) > 8 else '')
    mp_pool = load_pool(f'{TOOLS}/eval-out6/mp_tune_base.pool.tsv')
    mp_segs = load_classical_segments(f'{TOOLS}/eval-out6/mp_tune_base.scores.tsv', mp_pool)
    mp_recs = load_records(f'{TOOLS}/eval-out6/mp_tune_base.segments.tsv')
    evaluate('mp notation', {i: r for i, r in mp_rows.items() if r['subtype'] == 'notation'},
             mp_pool, mp_segs, mp_recs)
    evaluate('mp 主指標（意味を壊さないか）',
             {i: r for i, r in mp_rows.items() if r['subtype'] != 'notation'},
             mp_pool, mp_segs, mp_recs)

    # extra（hira=表記同調、screen/names=意味側の損傷確認）
    ex_rows, meta = {}, {}
    for line in open(f'{TOOLS}/eval-out11/extra.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        ex_rows[f[0]] = dict(reading=f[3], exp=f[4].split('|'),
                             screen=f[5] if len(f) > 5 else '')
    for line in open(f'{TOOLS}/eval-out11/extra_meta.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        meta[f[0]] = (f[1], f[2])
    ex_pool = load_pool(f'{TOOLS}/eval-out11/extra_base.pool.tsv')
    ex_segs = load_classical_segments(f'{TOOLS}/eval-out11/extra_base.scores.tsv', ex_pool)
    ex_recs = load_records(f'{TOOLS}/eval-out11/extra_base.segments.tsv')
    for ds in ('hira', 'screen', 'names'):
        evaluate(f'extra-{ds}',
                 {i: r for i, r in ex_rows.items() if meta[i][0] == ds},
                 ex_pool, ex_segs, ex_recs)


if __name__ == '__main__':
    main()
