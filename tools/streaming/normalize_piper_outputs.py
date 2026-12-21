#!/usr/bin/env python3
"""Apply the production Android PcmPlayback gain/limiter to raw probe WAVs.

This mirrors PcmPlayback.matchSpeechLevel() and PcmPlayback.prepare() so host
ASR and loudness checks judge the signal a user would actually hear.  Raw probe
WAVs are never modified.
"""

from __future__ import annotations

import argparse
import math
from pathlib import Path

import numpy as np
import soundfile as sf


KNEE = 0.70
CEILING = 0.85
RANGE = CEILING - KNEE


def match_speech_level(samples: np.ndarray, target_rms: float = 0.135, max_gain: float = 2.0) -> tuple[np.ndarray, float]:
    if samples.size == 0:
        return samples.copy(), 1.0
    finite = np.isfinite(samples)
    if not finite.any():
        return samples.copy(), 1.0
    rms = math.sqrt(float(np.sum(samples[finite].astype(np.float64) ** 2)) / int(finite.sum()))
    if rms < 0.005:
        return samples.copy(), 1.0
    wanted = target_rms / rms
    if wanted <= 1.01:
        return samples.copy(), 1.0
    gain = min(max_gain, wanted)
    output = samples.copy()
    output[finite] *= gain
    return output, gain


def prepare_pcm(samples: np.ndarray, sample_rate: int = 16000) -> np.ndarray:
    if samples.size == 0:
        return np.zeros(0, dtype=np.float32)
    fade = min(samples.size // 2, sample_rate * 6 // 1000)
    edge = np.ones(samples.size, dtype=np.float32)
    if fade > 0:
        ramp = np.arange(fade, dtype=np.float32) / fade
        edge[:fade] = ramp
        edge[-fade:] = ramp[::-1]
    values = np.where(np.isfinite(samples), samples, 0.0).astype(np.float32)
    magnitude = np.abs(values)
    compressed = KNEE + RANGE * (1.0 - np.exp(-(magnitude - KNEE) / RANGE))
    limited = np.where(magnitude <= KNEE, values, np.copysign(compressed, values))
    output = np.clip(limited * edge, -CEILING, CEILING) * 32767.0
    return np.rint(output).astype(np.int16)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("inputs", nargs="+", type=Path)
    parser.add_argument("--out-dir", type=Path, required=True)
    args = parser.parse_args()
    args.out_dir.mkdir(parents=True, exist_ok=True)
    for path in args.inputs:
        raw, sr = sf.read(str(path), dtype="float32", always_2d=False)
        if raw.ndim > 1:
            raw = raw.mean(axis=1)
        leveled, gain = match_speech_level(raw)
        pcm = prepare_pcm(leveled, sr)
        destination = args.out_dir / path.name
        sf.write(str(destination), pcm, sr, subtype="PCM_16")
        rms_in = float(np.sqrt(np.mean(raw.astype(np.float64) ** 2))) if raw.size else 0.0
        rms_out = float(np.sqrt(np.mean((pcm.astype(np.float64) / 32768.0) ** 2))) if pcm.size else 0.0
        print(f"{path.name}: gain={gain:.4f} rawRms={rms_in:.5f} preparedRms={rms_out:.5f} peakPcm={int(np.abs(pcm).max()) if pcm.size else 0}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
