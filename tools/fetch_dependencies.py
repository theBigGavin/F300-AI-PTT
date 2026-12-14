"""Fetch pinned sherpa-onnx bindings, ARMv7 libraries and small offline models."""
from pathlib import Path
import shutil
import tarfile
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / ".dependency-cache"
VERSION = "2.0.4"
UA = {"User-Agent": "F300-AI-PTT-dependency-fetch"}


def download(url: str, target: Path) -> Path:
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.exists() and target.stat().st_size > 1000:
        print(f"Using cached {target.name}: {target.stat().st_size // 1_000_000} MB", flush=True)
        return target
    part = target.with_suffix(target.suffix + ".part")
    print(f"Downloading {url}", flush=True)
    with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=180) as response, part.open("wb") as output:
        shutil.copyfileobj(response, output, 1024 * 1024)
    part.replace(target)
    print(f"Saved {target.name}: {target.stat().st_size // 1_000_000} MB", flush=True)
    return target


def fetch_kotlin_api() -> None:
    archive = download(
        f"https://codeload.github.com/k2-fsa/sherpa-onnx/tar.gz/refs/tags/v{VERSION}",
        CACHE / f"sherpa-onnx-v{VERSION}-source.tar.gz",
    )
    destination = ROOT / "app" / "src" / "main" / "java" / "com" / "k2fsa" / "sherpa" / "onnx"
    destination.mkdir(parents=True, exist_ok=True)
    with tarfile.open(archive, "r:gz") as tar:
        for member in tar.getmembers():
            path = Path(member.name)
            if member.isfile() and "sherpa-onnx/kotlin-api" in member.name and path.suffix == ".kt":
                source = tar.extractfile(member)
                if source is not None:
                    (destination / path.name).write_bytes(source.read())
            elif member.isfile() and path.name == "LICENSE" and len(path.parts) == 2:
                source = tar.extractfile(member)
                if source is not None:
                    (ROOT / "THIRD_PARTY_SHERPA_ONNX_LICENSE.txt").write_bytes(source.read())
    count = len(list(destination.glob("*.kt")))
    if count < 10:
        raise RuntimeError("Official source archive did not contain the expected Kotlin bindings")
    print(f"Fetched {count} Kotlin binding files", flush=True)


def fetch_native() -> None:
    archive = download(
        f"https://github.com/k2-fsa/sherpa-onnx/releases/download/v{VERSION}/sherpa-onnx-v{VERSION}-android.tar.bz2",
        CACHE / f"sherpa-onnx-v{VERSION}-android.tar.bz2",
    )
    destination = ROOT / "app" / "src" / "main" / "jniLibs" / "armeabi-v7a"
    destination.mkdir(parents=True, exist_ok=True)
    with tarfile.open(archive, "r:bz2") as tar:
        members = [m for m in tar.getmembers() if m.isfile() and "/jniLibs/armeabi-v7a/" in "/" + m.name and m.name.endswith(".so")]
        if not members:
            raise RuntimeError("No armeabi-v7a shared libraries found in official Android archive")
        for member in members:
            source = tar.extractfile(member)
            if source is None:
                continue
            with (destination / Path(member.name).name).open("wb") as output:
                shutil.copyfileobj(source, output)
            print(f"Extracted {Path(member.name).name}", flush=True)


def extract_model_files(url: str, archive_name: str, destination_name: str, wanted: set[str]) -> None:
    archive = download(url, CACHE / archive_name)
    destination = ROOT / "app" / "src" / "main" / "assets" / "models" / destination_name
    destination.mkdir(parents=True, exist_ok=True)
    found = set()
    with tarfile.open(archive, "r:bz2") as tar:
        for member in tar.getmembers():
            name = Path(member.name).name
            if not member.isfile() or name not in wanted or "/" in Path(member.name).parent.as_posix().strip("./"):
                continue
            source = tar.extractfile(member)
            if source is None:
                continue
            with (destination / name).open("wb") as output:
                shutil.copyfileobj(source, output)
            found.add(name)
            print(f"{destination_name}/{name}", flush=True)
    missing = wanted - found
    # Documentation and license names vary; required runtime files must exist.
    required = wanted - {"README.md", "LICENSE", "LICENSE.txt", "MODEL_CARD"}
    if not required.issubset(found):
        raise RuntimeError(f"Model archive missing files: {sorted(required - found)}")


def main() -> None:
    fetch_kotlin_api()
    fetch_native()
    extract_model_files(
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2",
        "sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2",
        "asr",
        {"model.int8.onnx", "tokens.txt", "README.md", "LICENSE", "LICENSE.txt", "MODEL_CARD"},
    )
    extract_model_files(
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-icefall-zh-aishell3.tar.bz2",
        "vits-icefall-zh-aishell3.tar.bz2",
        "tts",
        {"model.onnx", "lexicon.txt", "tokens.txt", "phone.fst", "date.fst", "number.fst", "README.md", "LICENSE", "LICENSE.txt", "MODEL_CARD"},
    )
    print("DEPENDENCIES_READY", flush=True)


if __name__ == "__main__":
    main()
