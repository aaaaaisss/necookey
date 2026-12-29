#!/usr/bin/env python3
"""Hark案A: コーパス自己変換で教師を大量に作る影評価（2026-12-29）。

既定挙動は変えない（オフライン影評価のみ）。報告用80対・端末ログ原文は使わない。
辞書に語を足さない。端末にLLMは載せない。

考え: 普通の日本語文を読みに戻し、古典ラティスで変換して元の文と比べれば
正解つき誤りが大量に得られる。辺offset（margin c=0.2、構造化パーセプトロン）を
「先生なし・古典コスト（adjustedScore+接続コスト）への補正」として
コーパス5万文で学習し、big4000/最小対を完全に外して評価する。
比較は big+mp で学んだ同形式offset（OOF）。

コーパス:
- ASDC（CC BY 4.0、~/workspace/tools/corpus/asdc のデータテキストのみ読む。
  コードは実行・importしない）。supplemental utterances + main dialog。
- FineWeb2 jpn_Jpan（ODC-By 1.0 + Common Crawl規約）のランダム標本に
  口語フィルタ（文末表現・かな比率・文長）をかけた文。
読み付けは UniDic の代わりに SudachiDict（/tmp/pylibs の sudachipy。
UniDicはこの環境にwheelが入らなかった）。読みが一意に決まらない代理として
OOV・読み空・読みに漢字残りの文は捨てる。big/最小対と6字以上の節が
重なる文は除外（既存の汚染除け規則）。

使い方:
  corpus_selfconv_shadow.py build   # コーパス構築 -> ~/workspace/tools/eval-out18/
  corpus_selfconv_shadow.py train   # ラティスダンプ読み込み・offset学習・big/mp評価
ラティスダンプは RootMeasureTest NK_ROOT_FAST=1 NK_ROOT_LATTICEDUMP=1 で別途生成。
"""
import collections
import glob
import json
import os
import random
import re
import sys
import unicodedata
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
TOOLS = os.path.expanduser('~/workspace/tools')
REPO = os.path.expanduser('~/workspace/projects/necookey-hark')
OUT = os.path.join(TOOLS, 'eval-out18')
KANJI = re.compile(r'[㐀-䶿一-鿿豈-﫿々]')
KANA = re.compile(r'[ぁ-んァ-ヶー]')


def kata_to_hira(s):
    out = []
    for c in s:
        o = ord(c)
        if 0x30A1 <= o <= 0x30F6:
            out.append(chr(o - 0x60))
        else:
            out.append(c)
    return ''.join(out)


# ---------------- コーパス収集 ----------------
def asdc_sentences():
    texts = set()
    for f in glob.glob(f'{TOOLS}/corpus/asdc/data/supplemental/utterances/*.jsonl'):
        for line in open(f, encoding='utf-8'):
            d = json.loads(line)
            for u in d['utterances']:
                texts.add(u['text'])
    for f in glob.glob(f'{TOOLS}/corpus/asdc/data/main/dialog/text/*.tsv'):
        for line in open(f, encoding='utf-8'):
            p = line.rstrip('\n').split('\t')
            if len(p) >= 2:
                for s in p[1].replace('▁', '').split('│'):
                    if s.strip():
                        texts.add(s.strip())
    return texts


COLLOQUIAL_END = re.compile(
    r'(だよ|だね|よね|じゃん|かな|かも|だろ|てる|てた|ちゃう|じゃう|'
    r'だし|けど|けれど|なのに|のに|って|とか|みたい|らしい|っぽい|'
    r'笑|ｗ|w|！|!|？|\?|…|〜|~)$')
SENT_SPLIT = re.compile(r'(?<=[。！？!?])')


def fineweb_sentences(n_docs=30000, seed=7):
    rng = random.Random(seed)
    out = []
    offsets = [rng.randrange(0, 200_000_000) for _ in range(n_docs // 100)]
    for k, off in enumerate(offsets):
        url = ('https://datasets-server.huggingface.co/rows?dataset='
               'HuggingFaceFW%2Ffineweb-2&config=jpn_Jpan&split=train'
               f'&offset={off}&length=100')
        try:
            with urllib.request.urlopen(url, timeout=30) as r:
                data = json.load(r)
        except Exception as e:
            print(f'  fineweb fetch失敗 offset={off}: {e}', flush=True)
            continue
        for row in data.get('rows', []):
            text = row['row']['text']
            for para in text.split('\n'):
                for sent in SENT_SPLIT.split(para):
                    s = sent.strip()
                    if not (8 <= len(s) <= 40):
                        continue
                    if not COLLOQUIAL_END.search(s.rstrip('。')):
                        continue
                    kana = len(KANA.findall(s))
                    if kana / len(s) < 0.45:
                        continue
                    if not KANJI.search(s):
                        continue
                    out.append(s)
        if (k + 1) % 50 == 0:
            print(f'  fineweb {(k + 1) * 100} docs -> 口語文{len(out)}',
                  flush=True)
    return out


def clean_sentence(s):
    s = unicodedata.normalize('NFKC', s).strip()
    s = s.strip('「」『』"\'')
    if not (6 <= len(s) <= 40):
        return None
    if re.search(r'https?://|www\.|@|#|【|】|\(|\)|（|）|X{2,}|○|●|■|□', s):
        return None
    if len(re.findall(r'[0-9]', s)) > 2:
        return None
    if not KANJI.search(s):
        return None  # 全部かな gold は全部かな化を教えるので除外
    if re.search(r'[A-Za-z]{4,}', s):
        return None
    return s


def big_mp_grams():
    grams = set()
    texts = []
    for line in open(f'{REPO}/tools/eval_hark/sets/big.tsv', encoding='utf-8'):
        c = line.rstrip('\n').split('\t')
        texts += [c[3]] + c[4].split('|')
    import csv
    mp = f'{TOOLS}/eval-out6/minimal_pairs_tune.tsv'
    if os.path.exists(mp):
        for r in csv.DictReader(open(mp, encoding='utf-8'), delimiter='\t'):
            texts += [r['reading']] + r['expected'].split('|')
    for t in texts:
        t = unicodedata.normalize('NFKC', t)
        for i in range(len(t) - 5):
            grams.add(t[i:i + 6])
    return grams


def build():
    sys.path.insert(0, '/tmp/pylibs')
    from sudachipy import Dictionary, SplitMode
    tok = Dictionary().tokenizer()
    os.makedirs(OUT, exist_ok=True)
    grams = big_mp_grams()
    print(f'汚染除け6gram {len(grams)}')

    cand = []  # (source, surface)
    asdc = asdc_sentences()
    print(f'ASDC 一意{len(asdc)}')
    cand += [('asdc', s) for s in asdc]
    fw = fineweb_sentences()
    print(f'FineWeb2 口語候補{len(fw)}')
    cand += [('fw2', s) for s in fw]

    rng = random.Random(42)
    rng.shuffle(cand)
    seen = set()
    rows = []
    stats = collections.Counter()
    for src, raw in cand:
        s = clean_sentence(raw)
        if s is None:
            stats['clean_drop'] += 1
            continue
        if s in seen:
            stats['dup'] += 1
            continue
        seen.add(s)
        if any(s[i:i + 6] in grams for i in range(len(s) - 5)):
            stats['big_overlap'] += 1
            continue
        # 読み付け（Sudachi Aモード）。OOV・読み不全は捨てる
        try:
            ms = tok.tokenize(s, SplitMode.A)
        except Exception:
            stats['tok_err'] += 1
            continue
        reading = ''
        ok = True
        for m in ms:
            if m.is_oov():
                ok = False
                break
            rd = m.reading_form()
            if not rd or KANJI.search(rd):
                # 記号・英数字は表記そのままを読みとする（1-2字まで）
                if re.fullmatch(r'[0-9A-Za-z?!、。・ー〜~…]+', m.surface()):
                    rd = m.surface()
                else:
                    ok = False
                    break
            reading += kata_to_hira(rd)
        if not ok:
            stats['reading_drop'] += 1
            continue
        reading = reading.replace('。', '').replace('、', '')
        gold = s.replace('。', '').replace('、', '')
        if not (6 <= len(reading) <= 36) or len(gold) > 40:
            stats['len_drop'] += 1
            continue
        if any(reading[i:i + 6] in grams for i in range(len(reading) - 5)):
            stats['big_overlap_reading'] += 1
            continue
        rows.append((src, reading, gold))
        stats[f'keep_{src}'] += 1
        if len(rows) >= 54000:
            break
    print(stats)
    print(f'保持 {len(rows)}')
    rng.shuffle(rows)
    held = rows[:2000]
    train = rows[2000:52000]
    for name, part in (('corpus_train', train), ('corpus_held', held),
                       ('corpus_train10k', train[:10000])):
        with open(f'{OUT}/{name}.tsv', 'w', encoding='utf-8') as fh:
            for i, (src, reading, gold) in enumerate(part):
                fh.write(f'{name[:4]}{i:05d}\t{src}\t\t{reading}\t{gold}\n')
        print(name, len(part),
              collections.Counter(src for src, _, _ in part))


def load_pred(path):
    out = {}
    for line in open(os.path.expanduser(path), encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) >= 2:
            out[f[0]] = f[1]
    return out


def evaluate():
    """eval big label=pred.tsv [label=pred.tsv ...] / eval mp ..."""
    from chip_cost_shadow import load_items
    from three_class_shadow import Classifier, summarize
    from lattice_teacher_shadow import is_exact, is_lenient
    from minimal_pairs import kana_kind
    sys.path.insert(0, os.path.join(REPO, 'tools', 'eval_border'))
    from ev2 import nfkc
    name = sys.argv[2]
    items = load_items(name)
    base = {i: it['pool']['final'] for i, it in items.items()}
    clf = Classifier(name, items)
    for spec in [('古典最終(base)', None)] + [
            tuple(s.split('=', 1)) for s in sys.argv[3:]]:
        label, path = spec
        outs = base if path is None else load_pred(path)
        # 欠落は base で代替（件数を明記）
        missing = [i for i in items if i not in outs]
        outs = {i: outs.get(i, base[i]) for i in items}
        exact = sum(is_exact(outs[i], it['row']['exp'])
                    for i, it in items.items())
        fix = brk = 0
        for i, it in items.items():
            if nfkc(outs[i]) == nfkc(base[i]):
                continue
            bok = is_lenient(base[i], it['row']['exp'])
            ook = is_lenient(outs[i], it['row']['exp'])
            fix += ook and not bok
            brk += bok and not ook
        allkana = sum(kana_kind(outs[i], it['row']['exp']) == 'all'
                      for i, it in items.items())
        print(f'== [{label}] {name} exact{exact} 直し{fix}/壊し{brk} '
              f'重み付き{fix - 2 * brk} 全部かな{allkana} '
              f'欠落代替{len(missing)}')
        rows = clf.rows(outs)
        summarize(f'{label} {name}', rows)
        berr = [r for r in rows if r['main'] in ('安い', '高い')
                and r['measure'] and not r['measure']['absent']
                and r['measure']['boundary_ops'] >= 1]
        print(f'  区切り操作あり誤り {len(berr)}')


if __name__ == '__main__':
    if len(sys.argv) > 1 and sys.argv[1] == 'build':
        build()
    elif len(sys.argv) > 1 and sys.argv[1] == 'eval':
        evaluate()
    else:
        print(__doc__)
