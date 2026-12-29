#!/usr/bin/env python3
"""Release artifact gate for F300 ShengTan.

Checks the contents of dist/F300-ShengTan-<version>/ before handing artifacts to anyone:
  1. SHA256SUMS.txt matches every APK actually present in the dist directory.
  2. Every main APK is com.f300.aiptt versionCode 38 / versionName 0.4.1.
  3. Signatures: kiosk / standalone / release and the release-signed test APK use the
     production release certificate; debug + debug test APK use Android Debug.
  4. Manifest layering: production APKs are not debuggable and contain no TePreviewActivity;
     debug APK is debuggable and exposes TePreviewActivity.
  5. Asset layering: production APKs contain none of the debug-only candidate / streaming
     benchmark assets; debug contains all of them; the three production APKs share the same
     asset set.
  6. Reproducibility hygiene: main APKs contain no META-INF/version-control-info.textproto
     (embedded git revision) and no AGP dependency-info signing block (SDKP / 0x504b4453).

Usage (from the repository root):
    python tools/release/verify_release_artifacts.py
    python tools/release/verify_release_artifacts.py --json-out <report.json>
Exit code 0 only when every check passes.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
RELEASE_CERT_SHA256 = "238906f6273af1e90763fdc1e87a3be6811b5289d4e6c08b1f8b136319c252ed"
DEBUG_CERT_SHA256 = "0a33c97807f26e428664fae49fcbbf4dced3c44a5970a8f0b236e6a6f6fcb2db"
DEBUG_ONLY_ASSETS = {
    "assets/models/tts-matcha/lexicon-en-us.matcha.txt",
    "assets/models/tts-matcha/model-steps-3.onnx",
    "assets/models/tts-matcha/vocos-16khz-univ.onnx",
    "assets/models/tts-piper-streaming-a12/decoder.onnx",
    "assets/models/tts-piper-streaming-a12/encoder.onnx",
}
_GRADLE = (ROOT / "app" / "build.gradle").read_text(encoding="utf-8")
EXPECTED_CODE = re.search(r"versionCode\s+(\d+)", _GRADLE).group(1)
EXPECTED_NAME = re.search(r"versionName\s+'([^']+)'", _GRADLE).group(1)
FILES = {
    key: f"F300-ShengTan-{EXPECTED_NAME}-{suffix}.apk"
    for key, suffix in {
        "kiosk": "kiosk", "standalone": "standalone", "release": "release",
        "debug": "debug", "debugTest": "debug-androidTest", "releaseTest": "release-androidTest",
    }.items()
}
PRODUCTION = ("kiosk", "standalone", "release")


class Gate:
    def __init__(self) -> None:
        self.checks: list[dict] = []

    def check(self, name: str, ok: bool, detail: str = "") -> bool:
        self.checks.append({"name": name, "ok": bool(ok), "detail": detail})
        print(f"{'PASS' if ok else 'FAIL'}  {name}" + (f"  — {detail}" if detail and not ok else ""))
        return bool(ok)

    @property
    def ok(self) -> bool:
        return all(c["ok"] for c in self.checks)


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def run(cmd: list[str]) -> subprocess.CompletedProcess:
    return subprocess.run(cmd, cwd=str(ROOT), capture_output=True, text=True, encoding="utf-8", errors="replace")


def find_java(explicit: str | None) -> str:
    candidates = []
    if explicit:
        candidates.append(Path(explicit))
    candidates.append(ROOT / ".toolchain" / "jdk17" / "bin" / "java.exe")
    if os.environ.get("JAVA_HOME"):
        candidates.append(Path(os.environ["JAVA_HOME"]) / "bin" / "java.exe")
        candidates.append(Path(os.environ["JAVA_HOME"]) / "bin" / "java")
    for c in candidates:
        if c.is_file():
            return str(c)
    return "java"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--dist", default=str(ROOT / "dist" / f"F300-ShengTan-{EXPECTED_NAME}"))
    ap.add_argument("--sdk", default=str(ROOT / ".toolchain" / "android-sdk"))
    ap.add_argument("--java", default=None)
    ap.add_argument("--json-out", default=None)
    args = ap.parse_args()

    dist = Path(args.dist)
    sdk = Path(args.sdk)
    build_tools = sdk / "build-tools" / "35.0.0"
    aapt = build_tools / "aapt.exe"
    apksigner_jar = build_tools / "lib" / "apksigner.jar"
    java = find_java(args.java)
    gate = Gate()

    gate.check("dist directory exists", dist.is_dir(), str(dist))
    gate.check("aapt.exe available", aapt.is_file(), str(aapt))
    gate.check("apksigner.jar available", apksigner_jar.is_file(), str(apksigner_jar))
    if not gate.ok:
        return finish(gate, args.json_out)

    missing = [name for name in FILES.values() if not (dist / name).is_file()]
    gate.check("all six APKs present in dist", not missing, f"missing={missing}")

    # 1) SHA256SUMS.txt covers exactly the APK files and every hash matches.
    sums_path = dist / "SHA256SUMS.txt"
    listed: dict[str, str] = {}
    problems: list[str] = []
    if sums_path.is_file():
        for line in sums_path.read_text(encoding="utf-8").splitlines():
            m = re.match(r"^([0-9a-fA-F]{64})\s+\*?(.+\.apk)\s*$", line.strip())
            if m:
                listed[m.group(2)] = m.group(1).lower()
            elif line.strip():
                problems.append(f"unparseable line: {line[:80]}")
    else:
        problems.append("SHA256SUMS.txt missing")
    actual_apks = {p.name for p in dist.glob("*.apk")}
    gate.check("SHA256SUMS lists exactly the dist APKs", set(listed) == actual_apks and not problems, f"listed={sorted(listed)} actual={sorted(actual_apks)} problems={problems}")
    for name in sorted(actual_apks & set(listed)):
        digest = sha256(dist / name)
        gate.check(f"sha256 matches {name}", digest == listed[name], f"expected={listed[name]} actual={digest}")

    # 2-4) Per APK metadata, signature and manifest.
    for key in ("kiosk", "standalone", "release", "debug"):
        apk = dist / FILES[key]
        badging = run([str(aapt), "dump", "badging", str(apk)])
        m = re.search(r"package: name='([^']+)' versionCode='([^']*)' versionName='([^']*)'", badging.stdout)
        gate.check(f"{key}: package/version", bool(m) and m.group(1) == "com.f300.aiptt" and m.group(2) == EXPECTED_CODE and m.group(3) == EXPECTED_NAME, m.group(0) if m else badging.stderr[:120])

        signer = run([java, "-jar", str(apksigner_jar), "verify", "--print-certs", str(apk)])
        cert = re.search(r"certificate SHA-256 digest: ([0-9a-fA-F]{64})", signer.stdout)
        dn = re.search(r"certificate DN: (.+)", signer.stdout)
        cert_sha = cert.group(1).lower() if cert else ""
        if key in PRODUCTION:
            gate.check(f"{key}: cryptographically valid release signature", signer.returncode == 0 and cert_sha == RELEASE_CERT_SHA256 and "F300 ShengTan Release" in (dn.group(1) if dn else ""), f"rc={signer.returncode} cert={cert_sha} dn={dn.group(1) if dn else ''}")
        else:
            gate.check(f"{key}: Android Debug signed", signer.returncode == 0 and cert_sha == DEBUG_CERT_SHA256 and "Android Debug" in (dn.group(1) if dn else ""), f"rc={signer.returncode} cert={cert_sha} dn={dn.group(1) if dn else ''}")

        manifest = run([str(aapt), "dump", "xmltree", str(apk), "AndroidManifest.xml"]).stdout
        is_debuggable = bool(re.search(r"android:debuggable\([^)]*\)=\(type 0x12\)0xffffffff", manifest)) or bool(re.search(r"android:debuggable.*0xffffffff", manifest))
        has_preview = "TePreviewActivity" in manifest
        if key in PRODUCTION:
            gate.check(f"{key}: not debuggable", not is_debuggable, "android:debuggable=true present")
            gate.check(f"{key}: no TePreviewActivity in manifest", not has_preview, "TePreviewActivity present")
        else:
            gate.check("debug: debuggable=true", is_debuggable, "android:debuggable flag missing")
            gate.check("debug: TePreviewActivity present", has_preview, "TePreviewActivity missing")

    # 5) Asset layering.
    assets: dict[str, set[str]] = {}
    for key in ("kiosk", "standalone", "release", "debug"):
        with zipfile.ZipFile(dist / FILES[key]) as z:
            assets[key] = {n for n in z.namelist() if n.startswith("assets/")}
    for key in PRODUCTION:
        leaked = sorted(assets[key] & DEBUG_ONLY_ASSETS)
        gate.check(f"{key}: no debug-only candidate/benchmark assets", not leaked, f"leaked={leaked}")
    missing_debug_assets = sorted(DEBUG_ONLY_ASSETS - assets["debug"])
    gate.check("debug: candidate + streaming benchmark assets present", not missing_debug_assets, f"missing={missing_debug_assets}")
    gate.check("production APKs share the same asset set", assets["kiosk"] == assets["standalone"] == assets["release"], f"kiosk={len(assets['kiosk'])} standalone={len(assets['standalone'])} release={len(assets['release'])}")
    gate.check("production assets are a subset of debug assets", assets["kiosk"] <= assets["debug"])

    # 6) Reproducibility hygiene: no embedded git revision and no per-build dependency-info block.
    for key in ("kiosk", "standalone", "release", "debug"):
        apk = dist / FILES[key]
        with zipfile.ZipFile(apk) as z:
            has_vcs_info = any(n == "META-INF/version-control-info.textproto" for n in z.namelist())
        raw = apk.read_bytes()
        has_dependency_block = b"SDKP" in raw
        gate.check(f"{key}: no embedded git revision metadata", not has_vcs_info, "META-INF/version-control-info.textproto present")
        gate.check(f"{key}: no AGP dependency-info signing block", not has_dependency_block, "SDKP block present in APK signing block")

    # Test APK signatures.
    for key, expected_cert, label in (("debugTest", DEBUG_CERT_SHA256, "Android Debug"), ("releaseTest", RELEASE_CERT_SHA256, "F300 ShengTan Release")):
        apk = dist / FILES[key]
        signer = run([java, "-jar", str(apksigner_jar), "verify", "--print-certs", str(apk)])
        cert = re.search(r"certificate SHA-256 digest: ([0-9a-fA-F]{64})", signer.stdout)
        cert_sha = cert.group(1).lower() if cert else ""
        gate.check(f"{key}: signed by {label}", signer.returncode == 0 and cert_sha == expected_cert, f"rc={signer.returncode} cert={cert_sha}")

    return finish(gate, args.json_out)


def finish(gate: Gate, json_out: str | None) -> int:
    report = {
        "schema": "f300-release-gate/1",
        "ok": gate.ok,
        "passed": sum(1 for c in gate.checks if c["ok"]),
        "total": len(gate.checks),
        "releaseCertSha256": RELEASE_CERT_SHA256,
        "checks": gate.checks,
    }
    print(f"\nRELEASE GATE: {'PASS' if gate.ok else 'FAIL'} ({report['passed']}/{report['total']} checks)")
    if json_out:
        out = Path(json_out)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(f"report: {out}")
    return 0 if gate.ok else 1


if __name__ == "__main__":
    sys.exit(main())
