"""Calibrate the pre-encoder frame-count guard against the real FP32 Piper encoder.

The production candidate encoder is an ARMv7 quantized derivative of this FP32 encoder.
P2 device captures show the same utterance-level F ranges; this host sweep is used only to
choose a conservative token-count threshold. Native F<=688 validation remains authoritative.

Run with the repository's ONNX Python environment:
    .cache/onnx-venv/Scripts/python.exe tools/streaming/calibrate_frame_router.py --samples 8
"""

from __future__ import annotations

import argparse
import json
import statistics
from pathlib import Path

import numpy as np
import onnxruntime as ort

from compact_frontend import CompactPiperFrontend, split_english


ROOT = Path(__file__).resolve().parents[2]
ENCODER = ROOT / ".cache/piper-streaming/fp32/en_US-lessac-low.encoder.onnx"
FRONTEND = ROOT / "app/src/main/assets/models/tts-piper-en"


def _natural_texts() -> list[tuple[str, str]]:
    items: list[tuple[str, str]] = []
    capture = ROOT / "verification/tts-eval-2026-12-21/p2-integration/capture-streaming-r3/result.json"
    seen: set[str] = set()
    for entry in json.loads(capture.read_text(encoding="utf-8"))["entries"]:
        text = entry["text"]
        if text not in seen:
            seen.add(text)
            items.append(("p2_eval", text))
    calibration = ROOT / ".cache/piper-streaming/corpus/calibration.json"
    for row in json.loads(calibration.read_text(encoding="utf-8"))["rows"]:
        items.append(("p1_calibration", row["text"]))
    authored = ROOT / ".cache/eval-corpus/authored"
    for name in (
        "en_daily.txt",
        "en_work.txt",
        "en_article_wiki_photosynthesis.txt",
        "en_news_un_1169032.txt",
    ):
        path = authored / name
        if not path.is_file():
            continue
        # The authored corpus is plain UTF-8 English prose; the production router applies the
        # same 80-character utterance split before the frontend sees it.
        text = path.read_text(encoding="utf-8")
        for utterance in split_english(text, 80):
            if any(character.isascii() and character.isalpha() for character in utterance):
                items.append((f"authored:{name}", utterance))
    return items


def _synthetic_number_texts() -> list[tuple[str, str]]:
    items: list[tuple[str, str]] = []
    # Number-heavy replies exercise the compact frontend's large token expansion near the
    # 688-frame boundary without relying on any single evaluation sentence.
    digit_groups = (
        "12 34", "123 456", "2435 3190", "2435 3190 88", "2435 3190 8867",
        "100 200 300", "10 20 30 40", "101 202 303", "888 999 111 222",
        "2435 3190 8867 44", "20 30 40 50 60", "1234 5678 9012",
        "1234 5678 9012 3456", "88 99 11 22 33 44", "500 600 700 800 900",
        "2435 3190 8867 4455 66", "1000 2000 3000", "750 850 950 1050 1150",
        "12345 67890", "12 345 6789 1011", "2026 12 21", "8 30 5 45 10 15",
        "100 200 300 400 500 600", "111 222 333 444 555 666",
    )
    for groups in digit_groups:
        items.append(("synthetic:phone", f"Please call {groups}."))
        items.append(("synthetic:reference", f"The reference number is {groups}."))
        items.append(("synthetic:mixed", f"At 8:30 on December 20, 2026, dial {groups}."))
    values = (
        "12345", "243531", "2435319", "24353190", "987654321", "1002003004",
        "11111111", "888888888", "1234567890", "20261221", "243531908867",
        "500600700800", "950115013001", "123456789012",
    )
    for value in values:
        items.append(("synthetic:number", f"Please call {value}."))
        items.append(("synthetic:account", f"Your account number is {value}."))
    return items


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--samples", type=int, default=8)
    parser.add_argument("--out", type=Path, default=ROOT / "verification/tts-eval-2026-12-21/p3-router/frame-calibration.json")
    parser.add_argument("--limit", type=int, default=0, help="0 means all utterances")
    args = parser.parse_args()

    frontend = CompactPiperFrontend(FRONTEND)
    rows: list[dict] = []
    seen_ids: set[tuple[int, ...]] = set()
    sources = _natural_texts() + _synthetic_number_texts()
    for index, (source, text) in enumerate(sources):
        for utterance in split_english(text, 80):
            tokens, ids = frontend.encode(utterance)
            if not tokens or len(ids) > 2048:
                continue
            key = tuple(ids)
            if key in seen_ids:
                continue
            seen_ids.add(key)
            rows.append({
                "id": f"u{len(rows):04d}",
                "source": source,
                "text": utterance,
                "tokens": len(tokens),
                "phonemeIds": len(ids),
                "ids": ids,
            })
            if args.limit and len(rows) >= args.limit:
                break
        if args.limit and len(rows) >= args.limit:
            break

    options = ort.SessionOptions()
    options.intra_op_num_threads = 4
    options.inter_op_num_threads = 1
    session = ort.InferenceSession(str(ENCODER), sess_options=options, providers=["CPUExecutionProvider"])
    for index, row in enumerate(rows):
        ids = np.asarray([row["ids"]], dtype=np.int64)
        frames: list[int] = []
        for _ in range(args.samples):
            latent = session.run(
                None,
                {
                    "input": ids,
                    "input_lengths": np.asarray([ids.shape[1]], dtype=np.int64),
                    "scales": np.asarray([0.667, 1.0, 0.8], dtype=np.float32),
                },
            )[0]
            frames.append(int(latent.shape[2]))
        row["frames"] = frames
        row["minFrames"] = min(frames)
        row["maxFrames"] = max(frames)
        row["meanFrames"] = statistics.fmean(frames)
        if index % 25 == 0 or index + 1 == len(rows):
            print(
                f"{index + 1}/{len(rows)} n={row['tokens']} F={row['minFrames']}..{row['maxFrames']} "
                f"{row['text'][:64]}",
                flush=True,
            )

    args.out.parent.mkdir(parents=True, exist_ok=True)
    payload = {
        "schema": "f300.piper-frame-router-calibration/1",
        "encoder": str(ENCODER.relative_to(ROOT)).replace("\\", "/"),
        "encoderSha256": __import__("hashlib").sha256(ENCODER.read_bytes()).hexdigest().upper(),
        "samplesPerUtterance": args.samples,
        "utterances": len(rows),
        "rows": rows,
    }
    args.out.write_text(json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"wrote {args.out} rows={len(rows)} samples={args.samples}")


if __name__ == "__main__":
    main()
