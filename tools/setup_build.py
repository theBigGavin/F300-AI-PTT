"""Install a project-local Windows Android build toolchain. No global changes."""
from pathlib import Path
import os
import shutil
import subprocess
import sys
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / ".toolchain"
DOWNLOADS = TOOLS / "downloads"
JDK_ZIP = DOWNLOADS / "jdk17.zip"
SDK_ZIP = DOWNLOADS / "android-commandline-tools.zip"
JDK_DIR = TOOLS / "jdk17"
SDK_DIR = TOOLS / "android-sdk"


def download(url: str, target: Path) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.exists() and target.stat().st_size > 1_000_000:
        print(f"Using {target.name} ({target.stat().st_size // 1_000_000} MB)", flush=True)
        return
    temporary = target.with_suffix(target.suffix + ".part")
    print(f"Downloading {url}", flush=True)
    request = urllib.request.Request(url, headers={"User-Agent": "F300-AI-PTT-build-setup"})
    with urllib.request.urlopen(request, timeout=120) as response, temporary.open("wb") as output:
        shutil.copyfileobj(response, output, 1024 * 1024)
    temporary.replace(target)
    print(f"Saved {target.name} ({target.stat().st_size // 1_000_000} MB)", flush=True)


def extract_single_directory(archive: Path, destination: Path) -> None:
    if destination.exists() and any(destination.iterdir()):
        print(f"Using existing {destination}", flush=True)
        return
    staging = destination.with_name(destination.name + "-extracting")
    if staging.exists():
        shutil.rmtree(staging)
    staging.mkdir(parents=True)
    with zipfile.ZipFile(archive) as zipped:
        zipped.extractall(staging)
    children = list(staging.iterdir())
    source = children[0] if len(children) == 1 and children[0].is_dir() else staging
    destination.parent.mkdir(parents=True, exist_ok=True)
    shutil.move(str(source), str(destination))
    if staging.exists():
        shutil.rmtree(staging)


def main() -> None:
    TOOLS.mkdir(exist_ok=True)
    download(
        "https://api.adoptium.net/v3/binary/latest/17/ga/windows/x64/jdk/hotspot/normal/eclipse",
        JDK_ZIP,
    )
    extract_single_directory(JDK_ZIP, JDK_DIR)
    java = JDK_DIR / "bin" / "java.exe"
    if not java.is_file():
        raise RuntimeError("Project-local JDK did not contain bin/java.exe")

    download(
        "https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip",
        SDK_ZIP,
    )
    cmdline = SDK_DIR / "cmdline-tools" / "latest"
    sdkmanager = cmdline / "bin" / "sdkmanager.bat"
    if not sdkmanager.is_file():
        staging = TOOLS / "cmdline-extracting"
        if staging.exists():
            shutil.rmtree(staging)
        staging.mkdir(parents=True)
        with zipfile.ZipFile(SDK_ZIP) as zipped:
            zipped.extractall(staging)
        cmdline.parent.mkdir(parents=True, exist_ok=True)
        shutil.move(str(staging / "cmdline-tools"), str(cmdline))
        shutil.rmtree(staging)
    if not sdkmanager.is_file():
        raise RuntimeError("Android sdkmanager was not extracted correctly")

    env = os.environ.copy()
    env["JAVA_HOME"] = str(JDK_DIR)
    env["ANDROID_HOME"] = str(SDK_DIR)
    env["ANDROID_SDK_ROOT"] = str(SDK_DIR)
    env["PATH"] = str(JDK_DIR / "bin") + os.pathsep + env.get("PATH", "")
    packages = ["platform-tools", "platforms;android-35", "build-tools;35.0.0"]
    print("Installing project-local Android SDK packages", flush=True)
    command = ["cmd.exe", "/d", "/c", str(sdkmanager), "--licenses"]
    subprocess.run(command, cwd=ROOT, env=env, input="y\r\n" * 30, text=True, check=True)
    subprocess.run(["cmd.exe", "/d", "/c", str(sdkmanager), *packages], cwd=ROOT, env=env, check=True)

    (ROOT / "gradlew").write_text(urllib.request.urlopen(
        "https://raw.githubusercontent.com/gradle/gradle/v8.9.0/gradlew", timeout=60
    ).read().decode("utf-8"), encoding="utf-8", newline="\n")
    (ROOT / "gradlew.bat").write_bytes(urllib.request.urlopen(
        "https://raw.githubusercontent.com/gradle/gradle/v8.9.0/gradlew.bat", timeout=60
    ).read())
    (ROOT / "gradle" / "wrapper" / "gradle-wrapper.jar").write_bytes(urllib.request.urlopen(
        "https://raw.githubusercontent.com/gradle/gradle/v8.9.0/gradle/wrapper/gradle-wrapper.jar", timeout=60
    ).read())
    (ROOT / "local.properties").write_text(
        "sdk.dir=" + str(SDK_DIR).replace("\\", "\\\\") + "\n", encoding="utf-8"
    )
    print("TOOLCHAIN_READY", flush=True)
    print(f"JAVA_HOME={JDK_DIR}", flush=True)
    print(f"ANDROID_HOME={SDK_DIR}", flush=True)


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        print(f"TOOLCHAIN_FAIL {error}", file=sys.stderr, flush=True)
        raise
