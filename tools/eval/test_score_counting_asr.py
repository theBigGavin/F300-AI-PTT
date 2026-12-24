#!/usr/bin/env python3
"""Unit tests for score_counting_asr.py (run: python -m unittest discover -s tools/eval -p 'test_*.py')."""
from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import score_counting_asr as scorer  # noqa: E402

ALL = scorer.EXPECTED


class CountingScorerTests(unittest.TestCase):
    def test_clean_counts_all_thirty(self) -> None:
        text = "、".join(ALL) + "。"
        r = scorer.score(ALL, text)
        self.assertEqual(30, r["matched"])
        self.assertEqual([], r["missing"])

    def test_greedy_prefix_trap_is_avoided(self) -> None:
        # 1..19 then 21..30, without a standalone 二十. A greedy "二十" match would eat the prefix
        # of 二十一 and then fail to match 二十一, undercounting by two. DP must only lose 二十.
        text = "、".join(ALL[:19] + ALL[20:])
        r = scorer.score(ALL, text)
        self.assertEqual(29, r["matched"])
        # Either 二十 or 二十一 can be the one skipped; both are a true 29/30 (not the greedy 28/30).
        self.assertIn(r["missing"], (["二十"], ["二十一"]))

    def test_punctuation_spaces_and_arabic_digits_are_normalised(self) -> None:
        r = scorer.score(ALL, "一、二，三。四 五 6 7 8 9 10")
        self.assertEqual(10, r["matched"])
        r2 = scorer.score(ALL, "11 12 13")
        self.assertEqual(3, r2["matched"])
        self.assertEqual("十一十二十三", scorer.normalise("11 12 13"))

    def test_extra_noise_tokens_do_not_block_matching(self) -> None:
        # The R124 paired probe's weak TTS clips produced this actual one-shot output (28/30).
        actual = "一二三四五六七八九十一一十二十三十四十五十六十七十四八十九二十二十一二十二二十三、二十四二十五、二十六二十七、二十八二十九三十。"
        r = scorer.score(ALL, actual)
        self.assertEqual(28, r["matched"])
        self.assertEqual(["十一", "十八"], r["missing"])

    def test_missing_and_swapped_numbers_are_reported(self) -> None:
        r = scorer.score(ALL[:10], "一二四六七八九十")
        self.assertEqual(8, r["matched"])
        self.assertEqual(["三", "五"], r["missing"])
        # 两 is folded to 二.
        self.assertEqual(2, scorer.score(ALL, "一两")["matched"])

    def test_normalise_keeps_only_numerals(self) -> None:
        self.assertEqual("一二三十", scorer.normalise("一，二。三 十 abc"))
        self.assertEqual("二十八", scorer.normalise("28"))
        self.assertEqual("一百零五", scorer.normalise("105"))


if __name__ == "__main__":
    unittest.main()
