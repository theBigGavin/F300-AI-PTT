#!/usr/bin/env python3
"""Build and statically validate the private F300 ShengTan recovery kit."""

from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[1]
WORKSPACE = ROOT.parent
RESEARCH = WORKSPACE / "F300-research"
DIST = ROOT / "dist"
KIT_NAME = "F300-ShengTan-flash-kit"
KIT = DIST / KIT_NAME
ARCHIVE = DIST / "F300-ShengTan-flash-kit-20261217.zip"
EXPECTED_SYSTEM_SIZE = 1_675_624_448
EXPECTED_BOOT_SIZE = 36_700_160
APP_APK = ROOT / "app/build/outputs/apk/standalone/app-standalone.apk"
TEMPLATE = ROOT / "flash-kit"
PACKAGE_TITLE = "声谈 F300 开发恢复包"
PACKAGE_VERSION = "2026.12.17-dev"


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(8 * 1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def copy(source: Path, relative: str) -> None:
    if not source.is_file():
        raise RuntimeError(f"Missing source: {source}")
    destination = KIT / relative
    destination.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(source, destination)


def run(*arguments: str) -> str:
    result = subprocess.run(arguments, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if result.returncode != 0:
        raise RuntimeError(f"Command failed ({result.returncode}): {arguments}\n{result.stdout}\n{result.stderr}")
    return result.stdout + result.stderr


def validate_apk(aapt: Path, relative: str, package: str) -> None:
    output = run(str(aapt), "dump", "badging", str(KIT / relative))
    match = re.search(r"^package: name='([^']+)'", output, re.MULTILINE)
    if not match or match.group(1) != package:
        raise RuntimeError(f"Unexpected package for {relative}: {match.group(1) if match else 'unknown'}")


def validate_sources(kiosk: bool) -> None:
    boot = KIT / "images/boot.img"
    with boot.open("rb") as stream:
        if stream.read(8) != b"ANDROID!":
            raise RuntimeError("boot.img has no Android boot header")
    if boot.stat().st_size != EXPECTED_BOOT_SIZE:
        raise RuntimeError("Unexpected boot.img size")

    system = KIT / "images/system.img"
    if system.stat().st_size != EXPECTED_SYSTEM_SIZE:
        raise RuntimeError("Unexpected system.img size")
    with system.open("rb") as stream:
        stream.seek(1080)
        if stream.read(2) != b"\x53\xef":
            raise RuntimeError("system.img has no ext4 superblock magic")

    before = (RESEARCH / "07-android-validation/build-before-notif-fix.prop").read_text(encoding="utf-8").splitlines()
    current = (KIT / "config/build.prop").read_text(encoding="utf-8").splitlines()
    differences = [
        (old, new)
        for old, new in zip(before, current)
        if old != new
    ]
    expected = [(
        "ro.hyst.statubar.notexpend=true",
        "ro.hyst.statubar.notexpend=false",
    )]
    if kiosk:
        expected.append(("qemu.hw.mainkeys=0", "qemu.hw.mainkeys=1"))
    if len(before) != len(current) or differences != expected:
        raise RuntimeError(f"build.prop contains unexpected changes: {differences}")
    if kiosk:
        development = (KIT / "config/build-development.prop").read_text(encoding="utf-8").splitlines()
        restore_differences = [(old, new) for old, new in zip(current, development) if old != new]
        if len(current) != len(development) or restore_differences != [("qemu.hw.mainkeys=1", "qemu.hw.mainkeys=0")]:
            raise RuntimeError(f"Development build.prop has unexpected changes: {restore_differences}")

    fastboot_version = run(str(KIT / "tools/fastboot.exe"), "--version")
    if "28.0.2" not in fastboot_version.splitlines()[0]:
        raise RuntimeError(f"Unexpected Fastboot version: {fastboot_version}")
    adb_version = run(str(KIT / "tools/adb.exe"), "--version")
    if "Android Debug Bridge version 1.0.41" not in adb_version or "37.0.3" not in adb_version:
        raise RuntimeError(f"Unexpected ADB version: {adb_version}")

    aapt = ROOT / ".toolchain/android-sdk/build-tools/35.0.0/aapt.exe"
    validate_apk(aapt, "payload/ShengTan.apk", "com.f300.aiptt")
    validate_apk(aapt, "payload/Magisk-v28.1.apk", "com.topjohnwu.magisk")


def write_manifest() -> dict:
    files = []
    for path in sorted(KIT.rglob("*")):
        if not path.is_file() or path.name == "manifest.json":
            continue
        files.append({
            "path": path.relative_to(KIT).as_posix(),
            "size": path.stat().st_size,
            "sha256": sha256(path),
        })
    manifest = {
        "schemaVersion": 1,
        "name": PACKAGE_TITLE,
        "version": PACKAGE_VERSION,
        "files": files,
    }
    (KIT / "manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    return manifest


def build_archive() -> None:
    if ARCHIVE.exists():
        ARCHIVE.unlink()
    with zipfile.ZipFile(ARCHIVE, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6, allowZip64=True) as archive:
        for path in sorted(KIT.rglob("*")):
            if path.is_file():
                archive.write(path, (Path(KIT_NAME) / path.relative_to(KIT)).as_posix())
    with zipfile.ZipFile(ARCHIVE, "r") as archive:
        damaged = archive.testzip()
        if damaged is not None:
            raise RuntimeError(f"ZIP CRC validation failed: {damaged}")


def main() -> None:
    global KIT_NAME, KIT, ARCHIVE, APP_APK, TEMPLATE, PACKAGE_TITLE, PACKAGE_VERSION
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kiosk", action="store_true", help="Build the dedicated single-app kiosk package")
    arguments = parser.parse_args()
    if arguments.kiosk:
        KIT_NAME = "F300-ShengTan-kiosk-kit"
        KIT = DIST / KIT_NAME
        ARCHIVE = DIST / "F300-ShengTan-kiosk-kit-20261217.zip"
        APP_APK = ROOT / "app/build/outputs/apk/kiosk/app-kiosk.apk"
        TEMPLATE = ROOT / "flash-kit-kiosk"
        PACKAGE_TITLE = "声谈 F300 专用 Kiosk 包"
        PACKAGE_VERSION = "2026.12.17-kiosk"

    DIST.mkdir(parents=True, exist_ok=True)
    if KIT.exists():
        shutil.rmtree(KIT)
    KIT.mkdir(parents=True)

    template_files = ["flash.ps1", "一键刷入声谈.cmd", "校验刷机包.cmd", "安装驱动-右键管理员运行.cmd", "使用说明.txt"]
    if arguments.kiosk:
        template_files += ["restore-development.ps1", "恢复开发模式.cmd"]
    for name in template_files:
        copy(TEMPLATE / name, name)
    copy(TEMPLATE / "configure-device.sh", "config/configure-device.sh")
    if arguments.kiosk:
        copy(TEMPLATE / "provision-device-owner.sh", "config/provision-device-owner.sh")
        copy(TEMPLATE / "kiosk-service.sh", "config/kiosk-service.sh")
        copy(TEMPLATE / "led-service.sh", "config/led-service.sh")

    copy(RESEARCH / "05-f300-backups/current-20261216/boot.img", "images/boot.img")
    copy(RESEARCH / "04-t2-reference-only/t2-images/img/system_clean.img", "images/system.img")
    copy(RESEARCH / "05-f300-backups/current-20261216/build.prop", "config/build.prop")
    if arguments.kiosk:
        build_prop = KIT / "config/build.prop"
        development_prop = build_prop.read_text(encoding="utf-8")
        if development_prop.count("qemu.hw.mainkeys=0") != 1:
            raise RuntimeError("build.prop must contain exactly one qemu.hw.mainkeys=0 entry")
        (KIT / "config/build-development.prop").write_text(development_prop, encoding="utf-8")
        build_prop.write_text(development_prop.replace("qemu.hw.mainkeys=0", "qemu.hw.mainkeys=1"), encoding="utf-8")
    copy(APP_APK, "payload/ShengTan.apk")
    copy(RESEARCH / "04-t2-reference-only/t2-package-extracted/Magisk-v28.1.apk", "payload/Magisk-v28.1.apk")

    fastboot_tools = RESEARCH / "tools/platform-tools-r28/platform-tools"
    current_tools = ROOT / ".toolchain/android-sdk/platform-tools"
    for name in ("adb.exe", "AdbWinApi.dll", "AdbWinUsbApi.dll", "NOTICE.txt"):
        copy(current_tools / name, f"tools/{name}")
    copy(fastboot_tools / "fastboot.exe", "tools/fastboot.exe")
    copy(fastboot_tools / "libwinpthread-1.dll", "tools/libwinpthread-1.dll")
    versions = (
        "ADB (verified for application installation)\n"
        + run(str(current_tools / "adb.exe"), "--version")
        + "\nFastboot (verified for F300 partition writes)\n"
        + run(str(fastboot_tools / "fastboot.exe"), "--version")
    )
    (KIT / "tools/VERSIONS.txt").write_text(versions, encoding="utf-8")

    drivers = RESEARCH / "tools/sprd-drivers-win10/Drivers"
    for name in ("sprdadb.inf", "sprdadb.cat"):
        copy(drivers / name, f"drivers/{name}")
    for architecture in ("i386", "amd64"):
        for name in ("winusbcoinstaller2.dll", "WdfCoInstaller01009.dll"):
            copy(drivers / architecture / name, f"drivers/{architecture}/{name}")

    validate_sources(arguments.kiosk)
    if arguments.kiosk:
        aapt = ROOT / ".toolchain/android-sdk/build-tools/35.0.0/aapt.exe"
        manifest_xml = run(str(aapt), "dump", "xmltree", str(KIT / "payload/ShengTan.apk"), "AndroidManifest.xml")
        required_manifest_entries = (
            "android.intent.action.MAIN",
            "android.intent.category.HOME",
            "android.intent.action.BOOT_COMPLETED",
            "android:directBootAware",
            "VoiceResidentService",
            "KioskDeviceAdminReceiver",
        )
        if any(entry not in manifest_xml for entry in required_manifest_entries):
            raise RuntimeError("Kiosk APK is missing Home, Direct Boot, boot recovery, resident service, or device admin")
    manifest = write_manifest()
    build_archive()
    result = {
        "status": "STATIC_VALIDATION_OK",
        "archive": str(ARCHIVE),
        "archiveSize": ARCHIVE.stat().st_size,
        "archiveSha256": sha256(ARCHIVE),
        "files": len(manifest["files"]),
        "kioskMode": arguments.kiosk,
        "deviceFlashed": False,
    }
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
