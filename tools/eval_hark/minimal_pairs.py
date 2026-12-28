#!/usr/bin/env python3
"""minimal_pairs.py SET.tsv OUT_PREFIX: 文脈最小対の集計（資産）。

主指標は対単位の両側正解率。種別・subtype別、競合誤倒れ、かな化（部分/全部）を出す。
対照対（note に B とある画面なし側）と notation（表記同調）は主指標から分けて別枠で出す。
正解判定は expected（| 区切り代替含む）への NFKC 一致。lenient は使わない
（最小対は競合との区別が本質で、かな化・表記ゆれを正解に寄せると測れない）。
"""
import sys, os, re, collections, unicodedata
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'eval_border'))
from ev2 import nfkc
from repair_cost import repair_cost, summarize as repair_summarize

KANJI = re.compile(r'[㐀-䶿一-鿿豈-﫿々]')
KANA = re.compile(r'^[ぁ-ゖァ-ヺー・]+$')
NON_CORE = re.compile(r'[^ぁ-ゖァ-ヺー・㐀-䶿一-鿿豈-﫿々]')


def load_set(path):
    rows = []
    for line in open(path, encoding='utf-8'):
        if line.startswith('#') or not line.strip():
            continue
        c = line.rstrip('\n').split('\t')
        if len(c) < 14:
            continue
        rows.append(dict(id=c[0], split=c[1], context=c[2], reading=c[3],
                         exp=c[4].split('|'), screen=c[5], pair=c[6], kind=c[7],
                         subtype=c[8], rivals=c[9].split('|') if c[9] else [],
                         cue_pos=c[10], cue_text=c[11], source=c[12], note=c[13]))
    return rows


def load_final(prefix):
    final, stages = {}, {}
    for line in open(prefix + '.pool.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) >= 7 and f[0] != 'id':
            final[f[0]] = dict(cat=f[1], pool_rank=int(f[3]), lattice=f[5], final=f[6])
    for line in open(prefix + '.stages.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id':
            names = f[2:]
            continue
        if len(f) >= 2 + len(names):
            stages[f[0]] = dict(zip(names, f[2:2 + len(names)]))
    return final, stages


def is_correct(out, exp):
    return nfkc(out) in {nfkc(x) for x in exp}


def kana_kind(out, exp):
    if is_correct(out, exp):
        return None
    core = NON_CORE.sub('', nfkc(out))
    if core and not KANJI.search(core) and KANA.match(core):
        return 'all' if any(KANJI.search(x) for x in exp) else None
    # 部分かな化: lenient が通る範囲で、正解の漢字区間がかなに置き換わっているもの
    # （root_measure.is_partial_kana と同じ定義。競合誤倒れはかな化に数えない）。
    from ev2 import lenient_eq
    import difflib
    if not KANJI.search(out):
        return None
    for gold in exp:
        if not lenient_eq(out, gold):
            continue
        c = re.sub(r'\s', '', nfkc(out))
        g = re.sub(r'\s', '', nfkc(gold))
        for op, i1, i2, j1, j2 in difflib.SequenceMatcher(None, c, g, autojunk=False).get_opcodes():
            if op == 'equal':
                continue
            a, b = c[i1:i2], g[j1:j2]
            if a and KANA.match(a) and KANJI.search(b):
                return 'partial'
    return None


def main():
    rows = load_set(sys.argv[1])
    # --split tune で調整用だけを集計する（報告用候補は合否確認以外に使わない）
    if '--split' in sys.argv:
        want = sys.argv[sys.argv.index('--split') + 1]
        rows = [r for r in rows if r['split'] == want]
    final, stages = load_final(sys.argv[2])
    for r in rows:
        f = final.get(r['id'], {})
        r['out'] = f.get('final', '')
        r['cat'] = f.get('cat', '?')
        r['pool_rank'] = f.get('pool_rank', -1)
        r['ok'] = is_correct(r['out'], r['exp'])
        r['rival'] = any(nfkc(r['out']) == nfkc(x) for x in r['rivals'])
        r['kana'] = kana_kind(r['out'], r['exp'])
        st = stages.get(r['id'], {})
        r['lattice_ok'] = is_correct(st.get('lattice', ''), r['exp'])
        r['sumirelm_ok'] = is_correct(st.get('sumirelm', ''), r['exp'])
        # 主指標の対象外: notation と対照対の B 側
        r['excluded'] = r['subtype'] == 'notation' or '対照対' in r['note']

    pairs = collections.defaultdict(list)
    for r in rows:
        pairs[r['pair']].append(r)

    def summarize(label, sel_rows, sel_pairs):
        n = len(sel_rows)
        ok = sum(r['ok'] for r in sel_rows)
        both = sum(1 for p in sel_pairs if all(r['ok'] for r in pairs[p]))
        rival = sum(r['rival'] for r in sel_rows)
        kana_all = sum(r['kana'] == 'all' for r in sel_rows)
        kana_part = sum(r['kana'] == 'partial' for r in sel_rows)
        lat = sum(r['lattice_ok'] for r in sel_rows)
        lm = sum(r['sumirelm_ok'] for r in sel_rows)
        print(f'{label:28s} 件 {ok}/{n} ({ok/n:.0%})  対両側 {both}/{len(sel_pairs)} '
              f'({both/max(len(sel_pairs),1):.0%})  競合誤倒れ {rival}  かな化 全{kana_all}/部{kana_part}  '
              f'[参考 lattice {lat}/{n} h57直後 {lm}/{n}]')

    main_rows = [r for r in rows if not r['excluded']]
    main_pairs = sorted({r['pair'] for r in main_rows
                         if all(not x['excluded'] for x in pairs[r['pair']])})
    # 対照対を含む対は主指標の対から外す（片側 B のため両側正解が定義できない）
    main_rows_paired = [r for r in main_rows if r['pair'] in main_pairs]
    print(f'最小対 {len(pairs)}対 {len(rows)}件（主指標対象 {len(main_pairs)}対 {len(main_rows_paired)}件、'
          f'別枠 {len(rows)-len(main_rows_paired)}件）')
    summarize('全体（主指標）', main_rows_paired, main_pairs)
    rc = repair_summarize(repair_cost(r['out'], r['exp'], r['pool_rank'])
                          for r in main_rows_paired if not r['ok'])
    print(f'修正コスト（不正解{sum(1 for r in main_rows_paired if not r["ok"])}件）: '
          f'安い={rc.get("cheap", 0)} 中={rc.get("medium", 0)} 高い={rc.get("high", 0)}')
    for kind in ('screen', 'left', 'intra'):
        sel = [r for r in main_rows_paired if r['kind'] == kind]
        selp = [p for p in main_pairs if pairs[p][0]['kind'] == kind]
        if sel:
            summarize(f'  kind={kind}', sel, selp)
    for sub in sorted({r['subtype'] for r in main_rows_paired}):
        sel = [r for r in main_rows_paired if r['subtype'] == sub]
        selp = [p for p in main_pairs if pairs[p][0]['subtype'] == sub]
        summarize(f'  subtype={sub}', sel, selp)
    excl = [r for r in rows if r['excluded'] or r['pair'] not in main_pairs]
    if excl:
        print('別枠（notation / 対照対）:')
        for r in excl:
            print(f"  {r['id']} [{r['subtype']}] 読み={r['reading']} 正解={'|'.join(r['exp'])} "
                  f"出力={r['out']} {'正解' if r['ok'] else '不正解'}")
    print('不正解（主指標対象）:')
    for r in main_rows_paired:
        if not r['ok']:
            print(f"  {r['id']} [{r['kind']}/{r['subtype']}] ctx={r['context'] or '-'} screen={r['screen'] or '-'} "
                  f"読み={r['reading']} 正解={'|'.join(r['exp'])} 出力={r['out']} "
                  f"競合={'|'.join(r['rivals'])} {'競合誤倒れ' if r['rival'] else ''} "
                  f"pool={r['cat']} rank={r['pool_rank']}")


if __name__ == '__main__':
    main()
