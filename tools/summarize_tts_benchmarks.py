#!/usr/bin/env python3
"""Select the latest report per engine/thread and emit a compact comparison JSON."""

import json
import sys
from pathlib import Path


def main() -> None:
    root = Path(sys.argv[1])
    destination = Path(sys.argv[2])
    selected = {}
    for source in root.rglob("results.json"):
        report = json.loads(source.read_text(encoding="utf-8"))
        if "engine" not in report and source.parent.name.startswith("melo-"):
            report["engine"] = "melo"
            report["status"] = "complete"
            for index, case in enumerate(report.get("results", [])):
                case["id"] = ("ai", "en", "mixed", "zh")[index]
                case["status"] = "ok"
        if report.get("status") != "complete":
            continue
        key = (report["engine"], report["threads"])
        if key not in selected or source.stat().st_mtime > selected[key][0].stat().st_mtime:
            selected[key] = (source, report)

    engines = []
    for (engine, threads), (source, report) in sorted(selected.items()):
        cases = {}
        for case in report.get("results", []):
            if case.get("status") != "ok":
                cases[case["id"]] = {"status": case.get("status"), "error": case.get("error")}
                continue
            cases[case["id"]] = {
                "status": "ok",
                "elapsedMs": case["elapsedMs"],
                "durationSec": case["durationSec"],
                "rtf": case["rtf"],
                "firstChunkMs": case.get("firstChunkMs"),
                "chunkCount": case.get("chunkCount"),
                "sampleRate": case["sampleRate"],
                "peak": case["peak"],
                "rms": case["rms"],
                "samplesAtOrAbove99_9Percent": case.get("samplesAtOrAbove99_9Percent"),
                "maxAdjacentJump": case["maxAdjacentJump"],
                "leadingSilenceMs": case.get("leadingSilenceMs"),
                "trailingSilenceMs": case.get("trailingSilenceMs"),
                "wav": str(source.parent / Path(case.get("audio", f'{case["id"]}.wav')).name),
            }
        playback = report.get("playback")
        if playback is None:
            playback = next(
                (case["playback"] for case in report.get("results", []) if "playback" in case),
                None,
            )
        engines.append({
            "engine": engine,
            "threads": threads,
            "initMs": report.get("initMs"),
            "loadedPssKb": report.get("loadedPssKb"),
            "externalPhonemizer": report.get("externalPhonemizer"),
            "cases": cases,
            "playback": playback,
            "source": str(source),
        })
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(json.dumps({"engines": engines}, ensure_ascii=False, indent=2), encoding="utf-8")
    for engine in engines:
        rtf = {key: round(value["rtf"], 3) for key, value in engine["cases"].items() if value["status"] == "ok"}
        playback = engine.get("playback") or {}
        print(
            f'{engine["engine"]}/{engine["threads"]}: init={engine["initMs"]}ms '
            f'PSS={engine["loadedPssKb"]}KB RTF={rtf} underruns={playback.get("underrunCount", "n/a")}'
        )
    print(destination)


if __name__ == "__main__":
    main()
