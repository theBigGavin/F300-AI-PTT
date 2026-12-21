#!/usr/bin/env python3
"""Repair Matcha zh-en English lexicon phonemes to the model's actual token vocabulary.

Root cause found in sherpa-onnx offline-tts-matcha-impl.h:
  * combined phones such as "lˈ", "tˈ", "ɑː", "ɪˈ" are not token_str2id entries;
  * ConvertPhonemeStringsToIds() logs "Skip unknown token" and silently drops them.
The 16.8万-word lexicon therefore loses consonants/vowels at synthesis time.
This script decomposes combined IPA phones into the base IPA symbols + stress/length marks
that tokens.txt actually contains. It is deterministic and does not change the neural model.
"""
from __future__ import annotations

import argparse
import hashlib
from collections import Counter
from pathlib import Path


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--model-dir", type=Path, required=True)
    ap.add_argument("--output", type=Path, required=True)
    args = ap.parse_args()
    tokens = set()
    for line in (args.model_dir / "tokens.txt").read_text(encoding="utf-8").splitlines():
        if line.strip():
            tokens.add(line.rsplit(" ", 1)[0].strip())
    # These replacements are copied verbatim (in order) from the upstream model's own
    # test_onnx_20251203_zh_en.py::convert_to_gruut_en_us_strict, published in
    # dengcunqin/matcha_tts_zh_en_20251010. The model consumes gruut-style tokens:
    # diphthongs are single uppercase letters A/I/Y/O/W, affricates are ligatures ʧ/ʤ,
    # stress marks and remaining IPA are individual codepoints.
    official_replacements = [
        ("ɝ", "ɜɹ"), ("ɚ", "əɹ"),
        ("eɪ", "A"), ("aɪ", "I"), ("ɔɪ", "Y"), ("oʊ", "O"), ("əʊ", "O"), ("aʊ", "W"),
        ("tʃ", "ʧ"), ("dʒ", "ʤ"),
        ("ː", ""), ("g", "ɡ"), ("ɹ", "ɹ"), ("r", "ɹ"), ("e", "ɛ"),
    ]
    # Rare phones that do not occur in the upstream gruut inventory are mapped conservatively;
    # pure combining diacritics are dropped. Everything else must be a real runtime token.
    aliases = {"ɬ": ["l"], "̩": [], "̧": [], "ɝ": ["ɜ", "ɹ"], "ɚ": ["ə", "ɹ"]}
    source = args.model_dir / "lexicon-en-us.txt"
    output_lines = []
    stats = Counter()
    for raw in source.read_text(encoding="utf-8").splitlines():
        if raw.startswith("#"):
            output_lines.append(raw)
            continue
        if "||" not in raw:
            continue
        word, pron = raw.split("||", 1)
        # eSpeak emits word phones with spaces; upstream joins them first, then applies
        # diphthong/affricate/rhotic/length replacements to the complete phoneme string.
        text = "".join(pron.split())
        for pattern, replacement in official_replacements:
            text = text.replace(pattern, replacement)
        result = []
        for cp in text:
            symbol = str(cp)
            if symbol in tokens:
                result.append(symbol)
                stats["emitted_direct"] += 1
            elif symbol in aliases:
                result.extend(aliases[symbol])
                stats["aliased_or_diacritic_removed"] += 1
            else:
                stats["unmapped:" + symbol] += 1
        output_lines.append(f"{word.strip()} || {' '.join(result)}")
        stats["rows"] += 1
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text("\n".join(output_lines) + "\n", encoding="utf-8", newline="\n")
    # Verify output coverage with the same token lookup the native runtime uses.
    covered = rows = 0
    missing = Counter()
    for raw in output_lines:
        if raw.startswith("#") or "||" not in raw:
            continue
        rows += 1
        phones = raw.split("||", 1)[1].split()
        bad = [p for p in phones if p not in tokens]
        if not bad:
            covered += 1
        else:
            missing.update(bad)
    print(f"rows={rows} covered={covered} ({covered / max(1, rows):.4%}) missing={dict(missing)}")
    print("transform_stats", dict(stats))
    print("sha256", hashlib.sha256(args.output.read_bytes()).hexdigest())
    return 0 if covered == rows and rows > 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
