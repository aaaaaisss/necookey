#!/usr/bin/env python3
"""修正コスト段階の機械的定義（最終案 §2、2026-12-27）。

誤った1位について、正解への到達コストを段階で数える。
- cheap（安い）: 正解が候補2〜5位、差分1chunk
- medium（中）: 正解が候補6位以下、または差分2chunk
- high（高い）: 正解が候補に無い（プール外）、または差分3chunk以上
- absurd（ろくでもない）: high に加え意味が通らないもの。機械判定では決められないため
  ここでは数えず、2次チェックAの目視確認で別に数える（high はその上限）。

候補順位はプール内順位（poolRank+1）を代理に使う。最終表示順位そのものではないため、
レポートでは代理であることを明記する。固有名詞幻覚も機械判定では分離できないため、
high には含めず目視確認の対象とする。
"""
import difflib
import re
import unicodedata


def _norm(s):
    return re.sub(r'\s', '', unicodedata.normalize('NFKC', s or ''))


def diff_chunks(out, exp):
    """出力と正解（代替表記のうち最も近いもの）の差分chunk数。"""
    o = _norm(out)
    best = None
    for gold in exp:
        g = _norm(gold)
        if o == g:
            return 0
        chunks = sum(1 for op, *_ in difflib.SequenceMatcher(None, o, g, autojunk=False).get_opcodes()
                     if op != 'equal')
        best = chunks if best is None else min(best, chunks)
    return best if best is not None else 99


def repair_cost(out, exp, pool_rank):
    """pool_rank は0始まり（-1 = プール外）。正解なら None。"""
    if _norm(out) in {_norm(x) for x in exp}:
        return None
    chunks = diff_chunks(out, exp)
    if pool_rank is None or pool_rank < 0 or chunks >= 3:
        return 'high'
    rank = pool_rank + 1
    if 2 <= rank <= 5 and chunks == 1:
        return 'cheap'
    return 'medium'


def summarize(costs):
    from collections import Counter
    c = Counter(x for x in costs if x)
    return c
