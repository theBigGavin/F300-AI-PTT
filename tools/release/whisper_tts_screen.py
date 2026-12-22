#!/usr/bin/env python3
"""Objective TTS intelligibility screening with a local faster-whisper model.

This is the reproducible host-side script used in Round 100/102. It decodes the
captured 16 kHz mono WAVs with soundfile (avoiding faster-whisper's av path,
which is incompatible with av 19's removed `metadata_errors` argument) and
transcribes them with a locally cached faster-whisper model. No network/cloud
ASR is used; the only possible network access is the one-time model download
when `--model` is not already in `--download-root`.

Examples (from the repo root, using the project venv):
  .cache\\onnx-venv\\Scripts\\python.exe tools\\release\\whisper_tts_screen.py `
      --model base.en --out ..\\.cache\\whisper-screen.json
  .cache\\onnx-venv\\Scripts\\python.exe tools\\release\\whisper_tts_screen.py `
      --model small.en --out ..\\.cache\\whisper-screen-small.json

Interpretation notes:
- WAVs in `--wav-dir` (Round 100 `tts-probes`) were synthesized by the raw
  Matcha engine (`VoiceEngine.ensureTts()`), NOT by the production English
  Piper routing. Treat their English results as Matcha English/OOV screening.
- `--quality-wav` is the production-routed TtsClient output (Piper for the
  English sentence) saved by TtsQualityInstrumentedTest.
- Whisper base.en/tiny are small models; isolated short words are hard. Use a
  larger model and/or human listening before drawing product conclusions.
- Never run app instrumentation on the DOSMONO T2 to regenerate WAVs; see
  docs/incident-2026-12-23-instrumentation-crash.md.
"""
from __future__ import annotations

import argparse
import json
import pathlib
import sys
import time

import numpy as np
import soundfile as sf
from faster_whisper import WhisperModel

REPO = pathlib.Path(__file__).resolve().parents[2]
DEFAULT_WAV_DIR = REPO.parent / ".cache" / "r100-tts-wavs"
DEFAULT_QUALITY_WAV = REPO.parent / ".cache" / "r100-tts-quality" / "quality-en_hello.wav"
DEFAULT_DOWNLOAD_ROOT = REPO / ".cache" / "whisper"

PROBES = {
    "01-ai.wav": "AI",
    "02-hello.wav": "hello",
    "03-english-sentence.wav": "Hello F300, this is an offline English test.",
    "05-agent-wifi.wav": "Agent WiFi",
    "06-ai-content.wav": "not AI content",
}
PRODUCTION_EN = ("quality-en_hello.wav", "Hello, welcome to ShengTan. This is an offline English test.")


def load_16k(path: pathlib.Path) -> np.ndarray:
    data, sr = sf.read(str(path), dtype="float32", always_2d=False)
    if data.ndim > 1:
        data = data.mean(axis=1)
    if sr != 16000:
        raise SystemExit(f"{path}: expected 16 kHz mono, got {sr} Hz")
    return data


def transcribe(model: WhisperModel, path: pathlib.Path, language: str | None) -> dict:
    data = load_16k(path)
    started = time.time()
    segments, info = model.transcribe(
        data,
        language=language,
        beam_size=5,
        vad_filter=False,
        condition_on_previous_text=False,
    )
    segments = list(segments)
    return {
        "file": path.name,
        "model": getattr(model, "model_size_or_path", "unknown"),
        "language": info.language,
        "language_probability": round(info.language_probability, 3),
        "duration_sec": round(len(data) / 16000, 2),
        "text": "".join(segment.text for segment in segments).strip(),
        "segments": [
            {"start": round(segment.start, 2), "end": round(segment.end, 2), "text": segment.text.strip()}
            for segment in segments
        ],
        "elapsed_sec": round(time.time() - started, 1),
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--model", default="base.en", help="faster-whisper model size or local directory (default: base.en)")
    parser.add_argument("--language", default="en", help="Whisper language code, or 'auto' to let Whisper detect (default: en)")
    parser.add_argument("--download-root", default=str(DEFAULT_DOWNLOAD_ROOT), help="local model cache directory")
    parser.add_argument("--wav-dir", default=str(DEFAULT_WAV_DIR), help="directory with the natural-text probe WAVs (01/02/03/05/06)")
    parser.add_argument("--quality-wav", default=str(DEFAULT_QUALITY_WAV), help="production-routed English WAV; pass '' to skip")
    parser.add_argument("--out", default="", help="write JSON results to this path (default: print only)")
    args = parser.parse_args()

    wav_dir = pathlib.Path(args.wav_dir)
    quality_wav = pathlib.Path(args.quality_wav) if args.quality_wav else None
    language = None if args.language.lower() == "auto" else args.language
    download_root = pathlib.Path(args.download_root).resolve()

    model = WhisperModel(
        args.model,
        device="cpu",
        compute_type="int8",
        cpu_threads=4,
        download_root=str(download_root),
    )
    results = {
        "model": args.model,
        "language": args.language,
        "download_root": str(download_root),
        "note": "probe WAVs are raw Matcha (not production Piper routing); quality-en_hello.wav is production-routed",
        "cases": {},
    }

    for name, expected in PROBES.items():
        path = wav_dir / name
        if not path.is_file():
            print(f"SKIP missing {path}", file=sys.stderr)
            continue
        item = transcribe(model, path, language)
        item["expected"] = expected
        item["source"] = "raw Matcha probe (PronunciationProbeInstrumentedTest)"
        results["cases"][name] = item
        print(f"{name}: {item['text']!r} (expected {expected!r}, {item['elapsed_sec']}s)", flush=True)

    if quality_wav is not None and quality_wav.is_file():
        item = transcribe(model, quality_wav, language)
        item["expected"] = PRODUCTION_EN[1]
        item["source"] = "production TtsClient routing (TtsQualityInstrumentedTest)"
        results["cases"][quality_wav.name] = item
        print(f"{quality_wav.name}: {item['text']!r} (expected {PRODUCTION_EN[1]!r}, {item['elapsed_sec']}s)", flush=True)

    if args.out:
        out = pathlib.Path(args.out)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(results, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(f"wrote {out}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
