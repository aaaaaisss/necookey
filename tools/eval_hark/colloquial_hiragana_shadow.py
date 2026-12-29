#!/usr/bin/env python3
"""口語カタカナ語幹（マジ・ウザい等）をひらがな寄りにする影評価。

ユーザー要望（2026-12-29）: マジ？・ウザ・うざい のような、和語の口語が
カタカナに直りがちなものはひらがなの方がいい。犠牲があまり無ければ。

方式（SumireLmGate.colloquialHiraganaGuard と同一定義）:
  対象語幹で始まり、残りがひらがな送り仮名（または語幹そのまま）で、
  読みと畳んだ表記が一致するトークンを含む候補の h57 点から罰を引く。
  ワイ・スレ・ネタ等のネット名詞、デート等外来語、ブラウザ/アルマジロの
  ような語中一致は対象外（トークン境界＋読み一致で除く）。
  学習・ユーザー辞書候補と、画面文脈にある語（相手表記）は実機側で除く。
  ここではキャッシュにその情報が無いため、罰だけを測る（上限側の変更数）。

比べる数字: h57 1位に対する変更・直し/壊し（lenient、壊し2倍）・
exact差・高い（旧定義）・全部かな。exact差はコーパスの表記好みとの差で、
かな表記ゆれは lenient では直し/壊しにならない点に注意。
報告用80対は使わない。原文は出さず集計のみ。

使い方: colloquial_hiragana_shadow.py
"""
import collections
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lattice_teacher_shadow import SETS, is_exact, is_high, is_lenient, load_pool, load_rows

# 語幹そのままでも対象（マジ・ウザ！・ヤバ・キモ・ガチ）
BARE_STEMS = ('マジ', 'ガチ', 'ウザ', 'ヤバ', 'キモ')
# ひらがな送り仮名が付いたときだけ対象（ダサい・エモい・ムカつく等）
SUFFIX_STEMS = ('ダサ', 'エモ', 'エグ', 'ダル', 'ムカ', 'イラ')
PENALTIES = (1.5, 3.0, 6.0)


def fold(s):
    return ''.join(chr(ord(c) - 0x60) if 'ァ' <= c <= 'ヶ' else c for c in s)


def is_target_token(token, reading):
    if fold(token) != reading:
        return False
    for stem in BARE_STEMS:
        if token.startswith(stem) and all('ぁ' <= c <= 'ゖ' for c in token[len(stem):]):
            return True
    for stem in SUFFIX_STEMS:
        if (token.startswith(stem) and len(token) > len(stem)
                and all('ぁ' <= c <= 'ゖ' for c in token[len(stem):])):
            return True
    return False


def load_candidates(name):
    cand = {}
    path = SETS[name]['pool'].replace('.pool.tsv', '.scores.tsv')
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 6:
            continue
        toks = f[4].split('/')
        reads = f[5].split('/')
        hit = tuple(t for t, rd in zip(toks, reads) if is_target_token(t, rd))
        cand.setdefault(f[0], []).append((float(f[3]), f[2], hit))
    return cand


def all_kana(s):
    core = [c for c in s if 'ぁ' <= c <= 'ゖ' or 'ァ' <= c <= 'ヺ' or c == 'ー'
            or '一' <= c <= '鿿' or c == '々']
    return bool(core) and all(c < '一' for c in core)


def main():
    for name in ('big', 'mp'):
        rows = load_rows(name)
        pool = load_pool(SETS[name]['pool'])
        cand = load_candidates(name)
        for pen in PENALTIES:
            changed = fix = brk = exact_d = high_d = kana_d = 0
            toks = collections.Counter()
            for i, r in rows.items():
                cs = cand.get(i, [])
                if not cs:
                    continue
                if not any(x[2] for x in cs):
                    continue
                base = max(cs)[1]
                new = max(cs, key=lambda x: x[0] - (pen if x[2] else 0.0))[1]
                if new == base:
                    continue
                changed += 1
                toks.update(next(x[2] for x in cs if x[1] == base))
                exact_d += is_exact(new, r['exp']) - is_exact(base, r['exp'])
                high_d += (is_high(new, r['exp'], pool[i]['rank'])
                           - is_high(base, r['exp'], pool[i]['rank']))
                kana_d += all_kana(new) - all_kana(base)
                if is_lenient(new, r['exp']) and not is_lenient(base, r['exp']):
                    fix += 1
                if is_lenient(base, r['exp']) and not is_lenient(new, r['exp']):
                    brk += 1
            print(f'{name} penalty={pen}: 変更{changed} 直し{fix}/壊し{brk} '
                  f'重み付き{fix - 2 * brk} exact差{exact_d:+d} '
                  f'高い差{high_d:+d} 全部かな差{kana_d:+d} '
                  f'対象トークン{dict(toks.most_common())}')


if __name__ == '__main__':
    main()
