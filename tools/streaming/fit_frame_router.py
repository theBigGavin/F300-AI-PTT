"""Fit and validate the lightweight pre-encoder frame-count predictor.

The predictor is a ridge-regularized additive phoneme-duration model. It is intentionally
tiny (one weight per Piper token ID) so the production controller can decide whether to
skip the encoder before loading/running any candidate ORT work.

Run:
    .cache/onnx-venv/Scripts/python.exe tools/streaming/fit_frame_router.py
"""

from __future__ import annotations

import json
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "verification/tts-eval-2026-12-21/p3-router"
VOCAB = 154
ALPHA = 10.0
VALIDATED_MAX_FRAMES = 688
PRE_ENCODER_GUARD_FRAMES = 740.0


def features(ids: list[int]) -> np.ndarray:
    row = np.zeros(VOCAB + 1)
    row[-1] = 1.0
    for token_id in ids:
        if 0 <= token_id < VOCAB:
            row[token_id] += 1.0
    return row


def fit(x: np.ndarray, y: np.ndarray, alpha: float = ALPHA) -> np.ndarray:
    regularization = np.eye(x.shape[1]) * alpha
    regularization[-1, -1] = 0.0
    return np.linalg.solve(x.T @ x + regularization, x.T @ y)


def metrics(predicted: np.ndarray, actual: np.ndarray) -> dict:
    error = predicted - actual
    return {
        "maeFrames": float(np.abs(error).mean()),
        "rmseFrames": float(np.sqrt((error ** 2).mean())),
        "r2": float(1.0 - (error ** 2).sum() / ((actual - actual.mean()) ** 2).sum()),
        "p95AbsErrorFrames": float(np.percentile(np.abs(error), 95)),
        "maxAbsErrorFrames": float(np.abs(error).max()),
    }


def classification(predicted: np.ndarray, min_actual: np.ndarray, max_actual: np.ndarray, threshold: float) -> dict:
    predicted_fallback = predicted > threshold
    always_over = min_actual > VALIDATED_MAX_FRAMES
    any_over = max_actual > VALIDATED_MAX_FRAMES
    return {
        "predictedDirectFallbacks": int(predicted_fallback.sum()),
        "alwaysOver688": int(always_over.sum()),
        "truePositiveAlwaysOver": int((predicted_fallback & always_over).sum()),
        "falseNegativeAlwaysOver": int((~predicted_fallback & always_over).sum()),
        "recallAlwaysOver": float((predicted_fallback & always_over).sum() / max(1, always_over.sum())),
        "definiteFalsePositive": int((predicted_fallback & ~any_over).sum()),
        "straddlingBoundaryFalsePositive": int((predicted_fallback & ~always_over & any_over).sum()),
    }


def main() -> None:
    calibration = json.loads((OUT / "frame-calibration.json").read_text(encoding="utf-8"))
    rows = calibration["rows"]
    x = np.asarray([features(row["ids"]) for row in rows])
    y = np.asarray([row["meanFrames"] for row in rows])
    min_f = np.asarray([row["minFrames"] for row in rows])
    max_f = np.asarray([row["maxFrames"] for row in rows])

    predicted = np.zeros(len(y))
    for fold in range(5):
        test = np.arange(len(y)) % 5 == fold
        weights = fit(x[~test], y[~test])
        predicted[test] = x[test] @ weights

    natural = np.asarray([not row["source"].startswith("synthetic") for row in rows])
    source_transfer = {}
    for name, train, test in (("naturalToSynthetic", natural, ~natural), ("syntheticToNatural", ~natural, natural)):
        weights = fit(x[train], y[train])
        source_transfer[name] = metrics(x[test] @ weights, y[test])

    weights = fit(x, y)
    token_names: dict[int, str] = {}
    tokens_path = ROOT / "app/src/main/assets/models/tts-piper-en/tokens.txt"
    for line in tokens_path.read_text(encoding="utf-8").splitlines():
        if line:
            token, index = line.rsplit(" ", 1)
            token_names[int(index)] = token
    model = {
        "schema": "f300.piper-frame-router-model/1",
        "description": "ridge additive token-duration estimate, frames at speed=1.0",
        "vocabularySize": VOCAB,
        "ridgeAlpha": ALPHA,
        "validatedMaxFrames": VALIDATED_MAX_FRAMES,
        "preEncoderGuardFrames": PRE_ENCODER_GUARD_FRAMES,
        "interceptFrames": float(weights[-1]),
        "tokenWeightsFrames": [float(value) for value in weights[:VOCAB]],
        "tokenNames": [token_names[index] for index in range(VOCAB)],
        "calibrationRows": len(rows),
        "calibrationRuns": len(rows) * calibration["samplesPerUtterance"],
        "trainMetrics": metrics(x @ weights, y),
        "fiveFoldCrossValidation": {
            "metrics": metrics(predicted, y),
            "classification": classification(predicted, min_f, max_f, PRE_ENCODER_GUARD_FRAMES),
        },
        "sourceTransfer": source_transfer,
    }
    (OUT / "frame-router-model.json").write_text(json.dumps(model, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({key: value for key, value in model.items() if key not in ("tokenNames", "tokenWeightsFrames")}, indent=2))
    print("tokenWeightsFrames=" + ",".join(f"{value:.6f}" for value in weights[:VOCAB]))


if __name__ == "__main__":
    main()
