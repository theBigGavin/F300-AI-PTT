from __future__ import annotations

import argparse
import json
from pathlib import Path
import zipfile


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Package verified F300 TTS benchmark reports and WAV files.")
    parser.add_argument("summary", type=Path)
    parser.add_argument("output", type=Path)
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    project = Path(__file__).resolve().parents[1]
    summary_path = args.summary.resolve()
    summary = json.loads(summary_path.read_text(encoding="utf-8"))
    files: dict[Path, str] = {
        summary_path: "tts-comparison-summary.json",
        (project / "verification/device-candidates/tts-benchmark-texts.json").resolve(): "tts-benchmark-texts.json",
        (project / "verification/device-candidates/speech-pipeline-current.json").resolve(): "speech-pipeline-current.json",
    }

    for engine in summary["engines"]:
        name = f"{engine['engine']}-{engine['threads']}threads"
        report = (project / engine["source"]).resolve()
        files[report] = f"reports/{name}/results.json"
        for case_id, case in engine["cases"].items():
            wav = case.get("wav")
            if wav and case.get("status") == "ok":
                files[(project / wav).resolve()] = f"reports/{name}/{case_id}.wav"

    missing = [str(path) for path in files if not path.is_file()]
    if missing:
        raise FileNotFoundError("Missing benchmark artifacts:\n" + "\n".join(missing))

    args.output.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(args.output, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
        for source, archive_name in sorted(files.items(), key=lambda item: item[1]):
            archive.write(source, archive_name)

    with zipfile.ZipFile(args.output) as archive:
        bad_file = archive.testzip()
        if bad_file is not None:
            raise RuntimeError(f"ZIP CRC verification failed: {bad_file}")
        print(f"Verified {len(archive.infolist())} files: {args.output}")


if __name__ == "__main__":
    main()
