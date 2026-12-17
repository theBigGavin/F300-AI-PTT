"""Package the verified debug APK and a source archive without local secrets or caches."""
from __future__ import annotations

import hashlib
import shutil
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DIST = ROOT / "dist"
GRADLE_DISTRIBUTION_SHA256 = "d725d707bfabd4dfdc958c624003b3c80accc03f7037b5122c4b1d0ef15cecab"
EXCLUDED_DIRS = {
    ".toolchain", ".dependency-cache", ".gradle", ".gradle-home",
    ".android-build", ".git", "build", "dist", ".cache", ".vscode",
    "verification", "model-downloads", "store-work", "test-evidence",
    "device-backup", ".reference",
}
EXCLUDED_FILES = {"local.properties", "config.json"}


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def main() -> None:
    if len(sys.argv) != 2:
        raise SystemExit("Usage: python tools/package_release.py <verified-debug.apk>")
    apk = Path(sys.argv[1]).resolve()
    if not apk.is_file():
        raise SystemExit(f"APK not found: {apk}")
    wrapper_properties = (ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text()
    if f"distributionSha256Sum={GRADLE_DISTRIBUTION_SHA256}" not in wrapper_properties:
        raise SystemExit("Gradle distribution checksum mismatch; refusing to package")

    DIST.mkdir(exist_ok=True)
    apk_output = DIST / "F300-ShengTan-debug.apk"
    shutil.copy2(apk, apk_output)
    if sha256(apk_output) != sha256(apk):
        raise SystemExit("APK copy checksum mismatch")

    source_output = DIST / "F300-ShengTan-source.zip"
    files = []
    for path in sorted(ROOT.rglob("*")):
        relative = path.relative_to(ROOT)
        if not path.is_file() or any(part in EXCLUDED_DIRS for part in relative.parts):
            continue
        if path.name in EXCLUDED_FILES:
            continue
        files.append(path)
    with zipfile.ZipFile(source_output, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
        for path in files:
            archive.write(path, Path(ROOT.name) / path.relative_to(ROOT))
    with zipfile.ZipFile(source_output) as archive:
        bad_file = archive.testzip()
        if bad_file:
            raise SystemExit(f"Corrupt ZIP entry: {bad_file}")
        names = archive.namelist()
        if any(name.endswith(("local.properties", "/config.json")) for name in names):
            raise SystemExit("Local configuration or secret leaked into source archive")
        if not any(name.endswith("/models/asr/model.int8.onnx") for name in names):
            raise SystemExit("ASR model missing from source archive")
        if not any(name.endswith("/models/tts-matcha/model-steps-3.onnx") for name in names):
            raise SystemExit("Matcha TTS acoustic model missing from source archive")
        if not any(name.endswith("/models/tts-matcha/vocos-16khz-univ.onnx") for name in names):
            raise SystemExit("Matcha TTS vocoder missing from source archive")

    for path in (apk_output, source_output):
        print(f"ARTIFACT {path} bytes={path.stat().st_size} sha256={sha256(path)}")
    print(f"SOURCE_FILES {len(files)}")


if __name__ == "__main__":
    main()
