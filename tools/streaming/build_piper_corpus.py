#!/usr/bin/env python3
"""Build reproducible Piper phoneme-ID fixtures for streaming experiments.

Run with the phonemizer virtual environment (it provides piper_phonemize):

    .cache/phonemizer-venv/Scripts/python.exe tools/streaming/build_piper_corpus.py

Calibration and evaluation texts are intentionally disjoint.  The evaluation
set contains the previously observed weather/brand regressions plus held-out
digits, dates, questions, short/long utterances and phonetically difficult text.
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path

from piper_phonemize import phonemize_espeak


CALIBRATION = {
    "cal01": "A bright blue jay perched on the wooden fence beside the garden.",
    "cal02": "Please remember to bring your umbrella and a warm jacket.",
    "cal03": "The museum opens at nine o'clock every weekday morning.",
    "cal04": "Fresh strawberries and cream were served on the sunny terrace.",
    "cal05": "He quietly measured the distance between the two old oak trees.",
    "cal06": "Our neighbor's dog barked loudly whenever the mail carrier arrived.",
    "cal07": "Scientists discovered a remarkable new species of butterfly in the rainforest.",
    "cal08": "The orchestra rehearsed the symphony for nearly three hours.",
    "cal09": "Could you explain how this complicated machine actually works?",
    "cal10": "Three hundred and forty-two passengers boarded the evening flight.",
    "cal11": "The ancient castle stood proudly on the rocky hill above the village.",
    "cal12": "She wrapped the fragile glass ornament carefully in tissue paper.",
    "cal13": "Regular exercise and a balanced diet contribute to good health.",
    "cal14": "The train to Edinburgh departs from platform twelve at half past four.",
    "cal15": "Why did the curious child ask so many difficult questions?",
    "cal16": "Autumn leaves rustled gently as the wind swept through the valley.",
    "cal17": "The chef chopped onions, garlic, carrots, and celery for the soup.",
    "cal18": "Engineers tested the bridge with heavy trucks and strong winds.",
    "cal19": "We watched the golden sunset reflect beautifully across the calm lake.",
    "cal20": "This extraordinarily sophisticated technology requires careful calibration.",
    "cal21": "Neither the manager nor the employees expected such rapid growth.",
    "cal22": "The library preserves thousands of rare books and historical maps.",
    "cal23": "My cousin photographs thunderstorms from the roof of her apartment building.",
    "cal24": "Please speak clearly and slowly so that everyone can understand you.",
    "cal25": "The little squirrel buried acorns underneath the frosty ground.",
    "cal26": "Innovation thrives when creative people collaborate openly.",
    "cal27": "A sudden shower soaked the spectators before the game was cancelled.",
    "cal28": "The jeweler examined the sparkling diamond through a magnifying glass.",
    "cal29": "Joining the choir improved her confidence and breathing technique.",
    "cal30": "Yesterday we explored a fascinating underground cavern.",
    "cal31": "The spacecraft successfully entered orbit around the distant planet.",
    "cal32": "Grandmother baked delicious cinnamon rolls for the neighborhood picnic.",
    "cal33": "The diplomat delivered a thoughtful speech about international cooperation.",
    "cal34": "Strong winds knocked down several branches along the narrow road.",
    "cal35": "What time does the pharmacy close on Saturday evening?",
    "cal36": "Warm sunlight filtered through the curtains and filled the room.",
    "cal37": "Good morning.",
    "cal38": "Thank you very much.",
    "cal39": "See you tomorrow.",
    "cal40": (
        "Although the winter was unusually cold and the roads were often covered "
        "with ice, the dedicated volunteers continued delivering hot meals to "
        "elderly residents throughout the remote mountain communities."
    ),
    "cal41": "The five boxing wizards jump quickly.",
    "cal42": "Pack my box with five dozen liquor jugs.",
    "cal43": "How vexingly quick daft zebras jump!",
    "cal44": "The job requires extra pluck and zeal from every young wage earner.",
    "cal45": "We are three hundred and eighty-four miles from the nearest town.",
}


EVALUATION = {
    "en_weather": "The weather is nice today.",
    "en_hello": "Hello, welcome to SHENGTAN, this is an offline English test.",
    "en_digits": "Please call 2435 3190 between 8:30 and 5:45.",
    "en_date": "The meeting is on December 20, 2026 at 10:15 in the morning.",
    "en_question": "Is the train leaving now?",
    "en_medicine": "Could you please remind me to take my medicine after dinner?",
    "en_pharmacy": "The pharmacy closes at nine o'clock on Sunday.",
    "en_science": "Photosynthesis converts light energy into chemical energy.",
    "en_seashells": "She sells seashells by the seashore.",
    "en_hospital": "Do you know where the nearest hospital is?",
    "en_forecast": "The temperature will drop below freezing tonight, so please stay indoors.",
    "en_storm": (
        "Although the storm had passed, the sailors remained cautious because "
        "the harbor lights were still flickering in the fog."
    ),
    "en_fox": "The quick brown fox jumps over the lazy dog.",
}


def encode_ids(text: str, phoneme_id_map: dict[str, list[int]], voice: str) -> tuple[list[int], list[str]]:
    ids = list(phoneme_id_map["^"]) + list(phoneme_id_map["_"])
    sentences = phonemize_espeak(text, voice)
    for sentence in sentences:
        for character in "".join(sentence):
            if character not in phoneme_id_map:
                raise ValueError(f"phoneme {character!r} has no ID in voice config")
            ids.extend(phoneme_id_map[character])
            ids.extend(phoneme_id_map["_"])
    ids.extend(phoneme_id_map["$"])
    return ids, ["".join(sentence) for sentence in sentences]


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--config", type=Path, default=Path("model-downloads/vits-piper-en_US-lessac-low/en_US-lessac-low.onnx.json"))
    parser.add_argument("--out-dir", type=Path, default=Path(".cache/piper-streaming/corpus"))
    parser.add_argument("--voice", default="en-us")
    args = parser.parse_args()
    config = json.loads(args.config.read_text(encoding="utf-8"))
    phoneme_id_map = config["phoneme_id_map"]
    args.out_dir.mkdir(parents=True, exist_ok=True)
    for split_name, texts in (("calibration", CALIBRATION), ("evaluation", EVALUATION)):
        rows = []
        for name, text in texts.items():
            ids, phonemes = encode_ids(text, phoneme_id_map, args.voice)
            rows.append({"id": name, "text": text, "phonemeSentences": phonemes, "ids": ids, "phonemeCount": (len(ids) - 3) // 2})
        destination = args.out_dir / f"{split_name}.json"
        destination.write_text(json.dumps({"schema": "shengtan.piper-streaming-corpus/1", "voice": "en_US-lessac-low", "split": split_name, "rows": rows}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        lengths = [row["phonemeCount"] for row in rows]
        print(f"{split_name}: {len(rows)} sentences, phonemes min/median/max = {min(lengths)}/{sorted(lengths)[len(lengths)//2]}/{max(lengths)} -> {destination}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
