#!/usr/bin/env python3
"""Offline scorer for F300 long-utterance ASR probes (counting 1..30).

The streamed recogniser returns Chinese numerals with punctuation that may be dropped or misplaced
by the punctuation model. Greedy substring search mis-scores runs such as "二十" vs "二十一"
(matching "二十" consumes the prefix of "二十一"). This scorer uses dynamic programming: the
maximum number of expected numerals (1..30, in order) that can be matched as non-overlapping
substrings of the normalised transcript, allowing unmatched characters/tokens to be skipped.

Usage:
  python tools/eval/score_counting_asr.py <probe-report.json> [--json-out summary.json]
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

EXPECTED = [
    "一", "二", "三", "四", "五", "六", "七", "八", "九", "十",
    "十一", "十二", "十三", "十四", "十五", "十六", "十七", "十八", "十九", "二十",
    "二十一", "二十二", "二十三", "二十四", "二十五", "二十六", "二十七", "二十八", "二十九", "三十",
]
NUMERAL_CHARS = set("零一二三四五六七八九十百两")


def int_to_chinese(value: int) -> str:
    """Canonical Chinese numeral for 0..999 (sufficient to normalise Arabic digits from ASR)."""
    digits = "零一二三四五六七八九"
    if value == 0:
        return "零"
    if value < 10:
        return digits[value]
    if value < 20:
        return "十" + (digits[value - 10] if value > 10 else "")
    if value < 100:
        tens, ones = divmod(value, 10)
        return digits[tens] + "十" + (digits[ones] if ones else "")
    hundreds, rest = divmod(value, 100)
    out = digits[hundreds] + "百"
    if rest == 0:
        return out
    if rest < 10:
        return out + "零" + digits[rest]
    return out + int_to_chinese(rest)


def normalise(text: str) -> str:
    """Keep only numeral content; fold 两→二 and Arabic digit runs → Chinese numerals."""
    out: list[str] = []
    i = 0
    while i < len(text):
        ch = text[i]
        if ch in NUMERAL_CHARS:
            out.append("二" if ch == "两" else ch)
            i += 1
        elif ch.isascii() and ch.isdigit():
            j = i
            while j < len(text) and text[j].isascii() and text[j].isdigit():
                j += 1
            run = text[i:j].lstrip("0") or "0"
            if len(run) <= 3:
                out.append(int_to_chinese(int(run)))
            i = j
        else:
            i += 1
    return "".join(out)


def score(expected: list[str], text: str) -> dict:
    """Max in-order non-overlapping substring matches of expected tokens in normalised text."""
    t = normalise(text)
    n = len(t)
    m = len(expected)
    neg = -10**9
    dp = [[0] * (n + 1) for _ in range(m + 1)]
    for i in range(1, m + 1):
        tok = expected[i - 1]
        ln = len(tok)
        for j in range(1, n + 1):
            best = dp[i][j - 1]
            if dp[i - 1][j] > best:
                best = dp[i - 1][j]
            if j >= ln and t[j - ln:j] == tok:
                cand = dp[i - 1][j - ln] + 1
                if cand > best:
                    best = cand
            dp[i][j] = best
    # Backtrack to identify which expected tokens were matched.
    matched = [False] * m
    i, j = m, n
    while i > 0 and j > 0:
        tok = expected[i - 1]
        ln = len(tok)
        if dp[i][j] == dp[i - 1][j]:
            i -= 1
        elif j >= ln and t[j - ln:j] == tok and dp[i][j] == dp[i - 1][j - ln] + 1:
            matched[i - 1] = True
            i -= 1
            j -= ln
        elif dp[i][j] == dp[i][j - 1]:
            j -= 1
        else:
            j -= 1
    missing = [expected[k] for k in range(m) if not matched[k]]
    return {"matched": dp[m][n], "total": m, "missing": missing, "normalised": t}


def preview_stats(run: dict) -> dict:
    previews = run.get("previews", [])
    decodes = [int(p["decodeMs"]) for p in previews]
    completions = [int(p["completedAtMs"]) for p in previews]
    gaps = [b - a for a, b in zip(completions, completions[1:])]
    first_seen: dict[str, int | None] = {}
    # For every expected numeral, the first preview completion time whose cumulative text contains it.
    for token in EXPECTED:
        hit = None
        for p in previews:
            # Informational only: a token is "seen" once the preview's normalised text contains it.
            got = score(EXPECTED, p.get("text", ""))
            if token in got["normalised"]:
                hit = int(p["completedAtMs"])
                break
        first_seen[token] = hit
    return {
        "previewCount": len(previews),
        "decodeMsFirst": decodes[0] if decodes else None,
        "decodeMsMax": max(decodes) if decodes else None,
        "decodeMsMean": round(sum(decodes) / len(decodes), 1) if decodes else None,
        "decodeMsTotal": sum(decodes),
        "decodeMsSeries": decodes,
        "maxCompletionGapMs": max(gaps) if gaps else None,
        "completionGapsMs": gaps,
        "audioMsAtPreviews": [int(p["audioMs"]) for p in previews],
        "firstSeenCompletedAtMs": first_seen,
    }


def summarise(report: dict) -> dict:
    out = {
        "ttsMs": report.get("ttsMs"),
        "ttsSampleRate": report.get("ttsSampleRate"),
        "continuousAudioMs": report.get("continuousAudioMs"),
        "pausedAudioMs": report.get("pausedAudioMs"),
        "runs": [],
    }
    for run in report.get("runs", []):
        s = score(EXPECTED, run.get("finalText", ""))
        entry = {
            "label": run.get("label"),
            "audioMs": run.get("audioMs"),
            "wallMs": run.get("wallMs"),
            "finalMs": run.get("finalMs"),
            "finalText": run.get("finalText"),
            "score": {"matched": s["matched"], "total": s["total"], "missing": s["missing"]},
            "preview": preview_stats(run),
        }
        out["runs"].append(entry)
    if "oneShot" in report:
        o = report["oneShot"]
        s = score(EXPECTED, o.get("text", ""))
        out["oneShot"] = {"decodeMs": o.get("decodeMs"), "text": o.get("text"), "score": {"matched": s["matched"], "total": s["total"], "missing": s["missing"]}}
    return out


def print_summary(summary: dict) -> None:
    print(f"TTS: {summary.get('ttsMs')} ms @ {summary.get('ttsSampleRate')} Hz; audio continuous={summary.get('continuousAudioMs')} ms paused={summary.get('pausedAudioMs')} ms")
    for run in summary["runs"]:
        p = run["preview"]
        print(f"--- run {run['label']}: audio={run['audioMs']} ms wall={run['wallMs']} ms final={run['finalMs']} ms")
        print(f"    score {run['score']['matched']}/{run['score']['total']} missing={run['score']['missing']}")
        print(f"    previews={p['previewCount']} decodeMs first={p['decodeMsFirst']} mean={p['decodeMsMean']} max={p['decodeMsMax']} total={p['decodeMsTotal']}")
        print(f"    decodeMs series={p['decodeMsSeries']}")
        print(f"    completion gaps ms={p['completionGapsMs']} (max={p['maxCompletionGapMs']})")
        print(f"    finalText={run['finalText']}")
    if "oneShot" in summary:
        o = summary["oneShot"]
        print(f"--- oneShot: decodeMs={o['decodeMs']} score={o['score']['matched']}/{o['score']['total']} missing={o['score']['missing']}")
        print(f"    text={o['text']}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("report", help="probe JSON pulled from the device")
    parser.add_argument("--json-out", help="write the machine-readable summary here")
    args = parser.parse_args()
    report = json.loads(Path(args.report).read_text(encoding="utf-8"))
    summary = summarise(report)
    print_summary(summary)
    if args.json_out:
        Path(args.json_out).write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
