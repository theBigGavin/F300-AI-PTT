#!/usr/bin/env python3
"""Generate Piper phoneme fixtures from the exact shared on-device test texts."""

import argparse
import json
from pathlib import Path

from piper_phonemize import phonemize_espeak


def codepoints(text: str, language: str) -> list[list[int]]:
    sentences = phonemize_espeak(text, language)
    return [[ord(character) for character in "".join(sentence)] for sentence in sentences]


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("fixtures", type=Path)
    parser.add_argument("output_dir", type=Path)
    args = parser.parse_args()

    cases = json.loads(args.fixtures.read_text(encoding="utf-8"))
    args.output_dir.mkdir(parents=True, exist_ok=True)
    for engine in ("piper_en", "piper_zh"):
        default_language = "en-us" if engine == "piper_en" else "cmn"
        output = {
            "warmup": codepoints("Warm up." if engine == "piper_en" else "预热", default_language)
        }
        for case in cases:
            # A Chinese Piper voice exposes cmn as its model language. English-only
            # fixtures additionally exercise its inherited English token inventory.
            language = "en-us" if not case["hasChinese"] else default_language
            output[case["id"]] = codepoints(case["text"], language)
        destination = args.output_dir / f"{engine}.json"
        destination.write_text(json.dumps(output, ensure_ascii=False), encoding="utf-8")
        print(destination)


if __name__ == "__main__":
    main()
