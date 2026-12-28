#!/usr/bin/env python3
"""root_measure.py SET.tsv OUT_PREFIX: RootMeasureTest の出力を集計する。

判定基準（2026-12-27 ユーザー確認）:
- 正解/不正解の生の件数は普通に数字として出す（exact / 誤漢字=lenient不可 / variant）。
- 本当に壊しとして判断するものは直しに対して重み2倍で数える:
  重み付きスコア = 直し - 2×壊し（ぱっと分かりやすい指標。生件数は別に併記）。
- 表記の好みは誤りでない（lenient 判定を互換のため残し、表記ゆれは variant / 中立に寄せる）。
- かな化はある程度許容だが、全部かなへの逃げは違う:
  部分かな化（正解の漢字区間の一部がかなになったが漢字は残る）と
  全部かな化（正解に漢字があるのに出力の漢字が全部消えた）を分けて数える。
  段交代では「全部かな化への移行」を壊し寄りに別枠で数え、新基準の壊しに含める。
- 送り仮名の違いは現行 lenient では許容側（variant / 中立）に残る。自動分離は未実装で、
  許容感覚が弱いことはレポートに明記する。
- 人が決められない区間は、評価セットの expected 代替表記（| 区切り）で吸収する。
  代替が書かれていない曖昧さは自動判定では分離できない。

- 基準値: 最終 1 位（screenpair 列）の exact / 誤漢字（lenient 不可）/ variant（lenient は通るが exact でなく、
  かな化でもないもの。基準値の「区切り/ありえない 134」は別判定（overnight ev3 の odd）で、ここでは再現しない）。
- プール recall 要因分解: category 別件数と oracle@50。
- 段ごとの 1 位交代（7.1）: 各段で 1 位が替わった文数を直し/壊し/中立に分ける。
  lenient 基準の生件数と重み付きスコアに加え、新基準（全部かな化への移行を壊しに含める）も併記する。
"""
import sys, os, re, difflib, collections
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'eval_border'))
from ev2 import load_meta, lenient_eq, nfkc
from repair_cost import repair_cost, summarize as repair_summarize

KANA = re.compile(r'^[ぁ-ゖァ-ヺー・]+$')
KANJI = re.compile(r'[㐀-䶿一-鿿豈-﫿々]')
# 全部かな判定では句読点・記号・空白・数字・英字を除いた残りを見る
NON_CORE = re.compile(r'[^ぁ-ゖァ-ヺー・㐀-䶿一-鿿豈-﫿々]')
STAGES = ['lattice', 'sumirelm', 'depcue', 'topic', 'guards', 'disc', 'guards2', 'nkscore', 'screenpair']
# 第3段階: guards / guards2 の構成要素まで分けた段（ヘッダで判別。旧TSVは STAGES のまま）
STAGES3 = ['lattice', 'sumirelm', 'depcue', 'topic',
           'g_rare1kanji', 'g_katakana', 'g_singlekanji', 'g_initialparticle', 'g_lonekanji',
           'g_shortkatakana', 'g_finalparticle', 'g_elongation', 'g_contextword', 'g_number',
           'g_oddreading', 'guards', 'disc',
           'g2_guardlearn', 'g2_propernoun', 'g2_guardlearn2', 'g2_homophone', 'guards2',
           'nkscore', 'screenpair']
BREAK_WEIGHT = 2


def is_exact(s, exp):
    return s in exp or nfkc(s) in {nfkc(x) for x in exp}


def is_lenient(s, exp):
    return any(lenient_eq(s, x) for x in exp)


def has_kanji(s):
    return bool(KANJI.search(s))


def is_all_kana(s):
    """句読点等を除いた残りが全部かな（漢字なし）か。"""
    core = NON_CORE.sub('', nfkc(s))
    return bool(core) and not has_kanji(core) and bool(KANA.match(core))


def is_all_kana_escape(s, exp):
    """正解に漢字があるのに出力が全部かな（全部かなへの逃げ）。exact なかな表記は除く。"""
    if is_exact(s, exp):
        return False
    if not any(has_kanji(x) for x in exp):
        return False
    return is_all_kana(s)


def is_partial_kana(s, exp):
    """部分かな化: lenient は通るが exact でなく、正解の漢字を含む差分区間がかなに置き換わり、
    かつ出力に漢字が残っている（全部かな化ではない）もの。"""
    if is_exact(s, exp) or is_all_kana_escape(s, exp):
        return False
    if not has_kanji(s):
        return False
    for gold in exp:
        if not lenient_eq(s, gold):
            continue
        c = re.sub(r'\s', '', nfkc(s))
        g = re.sub(r'\s', '', nfkc(gold))
        for op, i1, i2, j1, j2 in difflib.SequenceMatcher(None, c, g, autojunk=False).get_opcodes():
            if op == 'equal':
                continue
            a, b = c[i1:i2], g[j1:j2]
            if a and KANA.match(a) and has_kanji(b):
                return True
    return False


def state(s, exp):
    """新基準の状態: ok（lenient可・全部かなでない）/ allkana（全部かなへの逃げ）/ ng（lenient不可）。"""
    if is_all_kana_escape(s, exp):
        return 'allkana'
    return 'ok' if is_lenient(s, exp) else 'ng'


def main():
    meta = load_meta(sys.argv[1])
    prefix = sys.argv[2]
    pool = {}
    for line in open(prefix + '.pool.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) >= 7 and f[0] != 'id':
            pool[f[0]] = dict(cat=f[1], gold=f[2], pool_rank=int(f[3]), deep_rank=int(f[4]),
                               lattice=f[5], final=f[6],
                               gold_cost=int(f[7]) if len(f) > 7 and f[7] else None,
                               deep_worst=int(f[9]) if len(f) > 9 and f[9] else None,
                               deep_count=int(f[10]) if len(f) > 10 and f[10] else 0,
                               gold_segs=int(f[11]) if len(f) > 11 and f[11] else -1,
                               diff_spans=int(f[12]) if len(f) > 12 and f[12] else -1)
    stages = {}
    stage_names = STAGES
    for line in open(prefix + '.stages.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id':
            stage_names = f[2:]
            continue
        if len(f) >= 2 + len(stage_names):
            stages[f[0]] = dict(zip(stage_names, f[2:2 + len(stage_names)]))
    ids = [i for i in meta if i in pool]
    n = len(ids)
    exact = sum(is_exact(pool[i]['final'], meta[i]['exp']) for i in ids)
    wrong = sum(not is_lenient(pool[i]['final'], meta[i]['exp']) for i in ids)
    # 旧定義のかな化（互換）: 1位が全部かな（句読点含め）で exact でない文
    kana_old = sum(bool(KANA.match(pool[i]['final']))
                   and not is_exact(pool[i]['final'], meta[i]['exp']) for i in ids)
    kana_all = sum(is_all_kana_escape(pool[i]['final'], meta[i]['exp']) for i in ids)
    kana_part = sum(is_partial_kana(pool[i]['final'], meta[i]['exp']) for i in ids)
    odd = sum(is_lenient(pool[i]['final'], meta[i]['exp'])
              and not is_exact(pool[i]['final'], meta[i]['exp'])
              and not KANA.match(pool[i]['final']) for i in ids)
    print(f'n={n} exact={exact} 誤漢字={wrong} variant(lenient可・exact不可・かな化除く)={odd} '
          f'かな化(旧定義)={kana_old} ({kana_old/n:.3%})')
    print(f'かな化分離: 部分かな化={kana_part} ({kana_part/n:.3%}) '
          f'全部かな化={kana_all} ({kana_all/n:.3%})')
    # 修正コスト（最終案 §2）: 定義した誤り（lenient不可＋全部かな化）について段階を数える。
    # 候補順位はプール内順位の代理。ろくでもない・固有名詞幻覚は目視確認のため high が上限。
    err_ids = [i for i in ids if state(pool[i]['final'], meta[i]['exp']) != 'ok']
    rc = repair_summarize(repair_cost(pool[i]['final'], meta[i]['exp'], pool[i]['pool_rank'])
                          for i in err_ids)
    print(f'修正コスト（定義した誤り{len(err_ids)}件）: 安い={rc.get("cheap", 0)} '
          f'中={rc.get("medium", 0)} 高い={rc.get("high", 0)} '
          f'（高い＋ろくでもないの上限。ろくでもないは2次チェック目視）')
    cats = collections.Counter(pool[i]['cat'] for i in ids)
    order = ['pool', 'type_excluded', 'absent', 'beam', 'rank50', 'enum_cut', 'nograph']
    print('プールrecall要因分解 (oracle@50 = pool/n):')
    for cat in order:
        if cats.get(cat):
            print(f'  {cat:14s} {cats[cat]:5d} ({cats[cat]/n:.2%})')
    print(f'  oracle@50 = {cats.get("pool", 0)/n:.2%}')
    # enum_cut 内訳分離（第3段階）: 列挙済み200本の最悪コストとの比較
    ec = [i for i in ids if pool[i]['cat'] == 'enum_cut' and pool[i]['gold_cost'] is not None
          and pool[i]['deep_worst'] is not None]
    if ec:
        cut = [i for i in ec if pool[i]['gold_cost'] <= pool[i]['deep_worst']]
        over = [i for i in ec if pool[i]['gold_cost'] > pool[i]['deep_worst']]
        def comb(lst):
            return sum(1 for i in lst if pool[i]['diff_spans'] >= 2)
        def err(lst):
            return sum(1 for i in lst if not is_lenient(pool[i]['final'], meta[i]['exp']))
        print(f'enum_cut内訳 (n={len(ec)}): 列挙打ち切り(goldCost<=深掘り最悪)={len(cut)} '
              f'うち組合せ(diffSpans>=2)={comb(cut)} 誤り={err(cut)} | '
              f'順位200超={len(over)} うち組合せ={comb(over)} 誤り={err(over)}')
        gaps = sorted(pool[i]['gold_cost'] - pool[i]['deep_worst'] for i in over)
        if gaps:
            print(f'  順位200超の goldCost-最悪: 中央値={gaps[len(gaps)//2]} '
                  f'最小={gaps[0]} 1000以内={sum(1 for g in gaps if g <= 1000)} '
                  f'3000以内={sum(1 for g in gaps if g <= 3000)}')
    # 段ごとの 1 位交代
    print(f'段ごとの1位交代 (直し/壊し/中立は生件数、重み付き = 直し - {BREAK_WEIGHT}×壊し):')
    print('  lenient基準と、新基準（全部かな化への移行を壊しに含める）を併記。'
          '全部かな化移行・かな回復は別枠。')
    prev = None
    for st in stage_names:
        if prev is None:
            prev = st
            continue
        changed = fix = brk = neu = 0
        fix2 = brk2 = neu2 = 0
        to_allkana = from_allkana = ng_to_allkana = 0
        for i in ids:
            s = stages.get(i)
            if not s:
                continue
            a, b = s[prev], s[st]
            if not a or not b or a == b:
                continue
            changed += 1
            exp = meta[i]['exp']
            la, lb = is_lenient(a, exp), is_lenient(b, exp)
            if lb and not la:
                fix += 1
            elif la and not lb:
                brk += 1
            else:
                neu += 1
            sa, sb = state(a, exp), state(b, exp)
            if sa != 'allkana' and sb == 'allkana':
                to_allkana += 1
                if sa == 'ng':
                    ng_to_allkana += 1
            if sa == 'allkana' and sb == 'ok':
                from_allkana += 1
            if sa == 'ng' and sb == 'ok':
                fix2 += 1
            elif sa == 'ok' and sb in ('ng', 'allkana'):
                brk2 += 1
            else:
                neu2 += 1
        score = fix - BREAK_WEIGHT * brk
        score2 = fix2 - BREAK_WEIGHT * brk2
        print(f'  {prev:10s} -> {st:10s} 交代={changed:5d} '
              f'直し={fix:4d} 壊し={brk:4d} 中立={neu:4d} 重み付き={score:+5d} | '
              f'新基準 直し={fix2:4d} 壊し={brk2:4d} 中立={neu2:4d} 重み付き={score2:+5d} | '
              f'全部かな化移行={to_allkana} (うち誤りから={ng_to_allkana}) かな回復={from_allkana}')
        prev = st


if __name__ == '__main__':
    main()
