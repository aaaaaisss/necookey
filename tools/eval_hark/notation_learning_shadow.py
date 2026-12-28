#!/usr/bin/env python3
"""表記好み学習の影評価（2026-12-28）。

UserHistory.weight の現行条件を型だけ再現し、表記好み型
（読み4字の表記ゆれを繰り返し直す）が文脈違いで効くかを見る。
個人情報ログ原文は使わない。既定挙動は変えない。

現行条件（UserHistory.kt）:
- 左右文脈一致 W=3、片側一致 W=2（片側はひらがな以外・BOS/EOS除く）
- 文脈なし W=1 は「読み5字以上」または「読み3字以上かつ30分以内」、
  かつ競合（同じ読みで別表記を確定した記録）が無いときだけ
- 学習辞書の時間つき行は UserHistory 有効時ラティスに入らない
  （LearnRepository.untimedLatticeBucket / UserHistoryStage）
"""

UNIGRAM_MIN = 5
RECENT_MIN = 3
RECENT_MS = 30 * 60 * 1000


def is_hiragana(s):
    return all("\u3040" <= c <= "\u309f" or c == "ー" for c in s)


def current_weight(reading, left, right, learned_left, learned_right,
                   age_ms, conflict):
    """learned_* が None の側は文脈なし項目。"""
    if learned_left is not None and learned_right is not None:
        return 3.0 if (learned_left == left and learned_right == right) else 0.0
    if learned_left is not None:
        ok = learned_left == left and learned_left != "^" and not is_hiragana(learned_left)
        return 2.0 if ok else 0.0
    if learned_right is not None:
        ok = learned_right == right and learned_right != "$" and not is_hiragana(learned_right)
        return 2.0 if ok else 0.0
    if conflict:
        return 0.0
    if len(reading) >= UNIGRAM_MIN:
        return 1.0
    if len(reading) >= RECENT_MIN and 0 <= age_ms <= RECENT_MS:
        return 1.0
    return 0.0


def current_best(reading, left, right, age_ms, conflict):
    """学習時に書かれる4項目（左右/左/右/なし）の最大重み。
    学習時の文脈は単独確定（^/$）を想定。"""
    items = [("^", "$"), ("^", None), (None, "$"), (None, None)]
    return max(current_weight(reading, left, right, ll, rr, age_ms, conflict)
               for ll, rr in items)


def proposed_weight(reading, explicit_count, age_days, conflict_count):
    """修正案: 明示修正2回以上で文脈なし表記好みとして扱う。
    半減期30日、競合は回数比で見る（1回の既定確定で永久に止めない）。"""
    if explicit_count < 2:
        return 0.0
    if conflict_count >= explicit_count:
        return 0.0
    return 1.0 * 0.5 ** (age_days / 30.0)


def main():
    reading = "わらわら"  # 型: 読み4字の表記好み
    cases = [
        ("単独で再入力（文脈^/$一致）", "^", "$", 60_000, False),
        ("文中で再入力・30分以内", "それ", "だね", 60_000, False),
        ("文中で再入力・1日後", "それ", "だね", 86_400_000, False),
        ("文中で再入力・1日後・競合あり", "それ", "だね", 86_400_000, True),
        ("文頭で再入力・1日後", "^", "だね", 86_400_000, False),
    ]
    print("現行 UserHistory（読み4字、単独で学習）")
    for name, left, right, age, conflict in cases:
        w = current_best(reading, left, right, age, conflict)
        print(f"  {name}: weight={w} {'効く' if w > 0 else '効かない'}")
    print("修正案（明示修正2回、半減期30日）")
    for name, days, conflict_n in [("1日後", 1, 0), ("30日後", 30, 0),
                                   ("1日後・競合1回", 1, 1), ("1日後・競合2回", 1, 2)]:
        w = proposed_weight(reading, 2, days, conflict_n)
        print(f"  {name}: weight={w:.2f} {'効く' if w > 0 else '効かない'}")


if __name__ == "__main__":
    main()
