"""Host replica of the production PiperEnglishFrontend for offline router calibration.

This intentionally mirrors ``PiperEnglishFrontend`` in ``LanguageSegments.kt``: compact
lexicon lookup, character-level IPA tokens, number expansion and BOS/PAD/EOS phoneme IDs.
It is analysis tooling only; the on-device policy consumes the real Kotlin frontend output.
"""

from __future__ import annotations

from pathlib import Path


class CompactPiperFrontend:
    def __init__(self, model_dir: str | Path):
        root = Path(model_dir)
        self.vocabulary: dict[str, int] = {}
        for line in (root / "tokens.txt").read_text(encoding="utf-8").splitlines():
            if line:
                token, index = line.rsplit(" ", 1)
                self.vocabulary[token] = int(index)
        self.lexicon: dict[str, str] = {}
        for line in (root / "english_lexicon.tsv").read_text(encoding="utf-8").splitlines():
            separator = line.find("\t")
            if 0 < separator < len(line) - 1:
                self.lexicon[line[:separator]] = line[separator + 1 :]

    def tokenize(self, text: str) -> list[str]:
        result: list[str] = []
        word = ""

        def flush_word() -> None:
            nonlocal word
            if not word:
                return
            if result and result[-1] != " ":
                result.append(" ")
            self._append_word(word.lower(), result, 0)
            word = ""

        for character in text.strip():
            if character.isalnum() or character in "'-":
                word += character
            else:
                flush_word()
                if character in self.vocabulary:
                    result.append(character)
        flush_word()
        while result and result[-1] == " ":
            result.pop()
        return result

    def phoneme_ids(self, tokens: list[str]) -> list[int]:
        ids = [self.vocabulary["^"], self.vocabulary["_"]]
        for token in tokens:
            ids.extend((self.vocabulary[token], self.vocabulary["_"]))
        ids.append(self.vocabulary["$"])
        return ids

    def encode(self, text: str) -> tuple[list[str], list[int]]:
        tokens = self.tokenize(text)
        return tokens, self.phoneme_ids(tokens)

    def _append_word(self, word: str, out: list[str], depth: int) -> None:
        if not word or depth > 4:
            return
        phones = self.lexicon.get(word)
        if phones is not None:
            out.extend(list(phones))
            return
        if "-" in word:
            for index, part in enumerate(part for part in word.split("-") if part):
                if index > 0:
                    out.append(" ")
                self._append_word(part, out, depth + 1)
            return
        letters = "".join(character for character in word if "a" <= character <= "z")
        digits = "".join(character for character in word if "0" <= character <= "9")
        if digits:
            for letter in letters:
                self._append_word(letter, out, depth + 1)
            try:
                value = int(digits)
            except ValueError:
                for digit in digits:
                    self._append_word(digit, out, depth + 1)
            else:
                self._append_word(_number_to_words(value).lower(), out, depth + 1)
        else:
            for letter in letters:
                self._append_word(letter, out, depth + 1)


_ONES = (
    "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen "
    "fifteen sixteen seventeen eighteen nineteen"
).split()
_TENS = ["", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"]


def _under_1000(value: int) -> str:
    if value < 20:
        return _ONES[value]
    if value < 100:
        return _TENS[value // 10] + ((" " + _ONES[value % 10]) if value % 10 else "")
    return _ONES[value // 100] + " hundred" + ((" " + _under_1000(value % 100)) if value % 100 else "")


def _number_to_words(value: int) -> str:
    if value == 0:
        return "zero"
    parts: list[str] = []
    remaining = value
    for scale, name in ((1_000_000_000, "billion"), (1_000_000, "million"), (1_000, "thousand")):
        if remaining >= scale:
            parts.append(_under_1000(remaining // scale) + " " + name)
            remaining %= scale
    if remaining > 0:
        parts.append(_under_1000(remaining))
    return " ".join(parts)


def split_english(text: str, max_chars: int = 80) -> list[str]:
    """Mirror LanguageSegments.splitEnglish for the default production utterance window."""
    sentences: list[str] = []
    current = ""
    for index, character in enumerate(text):
        current += character
        if character in ".!?;":
            following = text[index + 1] if index + 1 < len(text) else None
            if following is None or following.isspace() or following in "\"'":
                value = current.strip()
                if value:
                    sentences.append(value)
                current = ""
    value = current.strip()
    if value:
        sentences.append(value)
    bounded: list[str] = []
    for sentence in sentences:
        remaining = sentence
        while len(remaining) > max_chars:
            cut = remaining.rfind(" ", 0, max_chars + 1)
            if cut < max_chars // 2:
                cut = remaining.rfind(",", 0, max_chars + 1)
            if cut < max_chars // 2:
                cut = max_chars
            piece = remaining[:cut].strip()
            if piece:
                bounded.append(piece)
            remaining = remaining[cut:].strip()
        if remaining:
            bounded.append(remaining)
    return bounded
