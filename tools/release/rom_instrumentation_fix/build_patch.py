#!/usr/bin/env python3
"""Build an experimental Magisk overlay that fixes the DOSMONO T2 instrumentation NPE.

Background
----------
The F300 test unit runs a T2 (tl5086_dosmono) Android 7.0 open-system image. Its
vendor framework adds `com.android.server.InstrumentationWatcher$InstrumentationWorkaround`,
which reads `InstrumentationInfo.targetPackage` in `onInstrumentationFinished` and
`onInstrumentationStarted` without checking that the `InstrumentationInfo` is non-null.
When instrumentation finishes without a matching started entry, the workaround throws:

    NullPointerException: Attempt to read from field
    'java.lang.String android.content.pm.InstrumentationInfo.targetPackage'
    on a null object reference
      at com.android.server.InstrumentationWatcher$InstrumentationWorkaround.onInstrumentationFinished

and `system_server` crashes (dropbox system_server_crash; observed in Round 58 and
Round 100). The original `services.jar` is a 126-byte stub; the real dex is embedded
in `/system/framework/oat/arm/services.odex` (ELF, dex at file offset 0x18ac,
size 7,245,300 bytes).

Patch
-----
Both workaround methods start with:

    0000: iget-object v0, v3, ...->mPackageName:String
    0002: if-eqz v0, 0062          ; if (mPackageName == null) return
    0004: iget-object v0, v3, ...->mPackageName:String   ; redundant reload
    0006: iget-object v1, v4, InstrumentationInfo->targetPackage:String  ; NPE if v4 == null
    ...
    0062: return-void

The redundant reload at code offset 0x0004 is replaced in place (same size, no
relocation) with:

    0004: if-eqz v4, 0062          ; if (iInfo == null) return

v0 already holds the non-null mPackageName from offset 0x0000, so the following
`v0.equals(v1)` behaves exactly as before for non-null iInfo. Nothing else in the
dex changes; DEX signature and checksum are recomputed.

Deployment (not yet verified on hardware; device was offline when this was built)
--------------------------------------------------------------------------------
The script only builds the overlay; it does not touch the device. See
docs/rom-instrumentation-fix-plan.md for the controlled deployment/test/rollback
procedure. The overlay replaces `/system/framework/services.jar` with a dex-only
jar containing the patched dex. The original read-only `services.odex` is left in
place; ART should reject it as stale because its recorded dex checksum no longer
matches the patched dex, and fall back to the dex. If that does not boot, the
fallbacks are: disable/remove the Magisk module, generate a matching odex on-device
with dex2oat, or reflash the clean boot/system images from the flash kit.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import pathlib
import struct
import sys
import zipfile
import zlib

REPO = pathlib.Path(__file__).resolve().parents[3]
WORKSPACE = REPO.parent
DEFAULT_RESEARCH = WORKSPACE / "F300-research"
DEFAULT_IMAGE = DEFAULT_RESEARCH / "04-t2-reference-only" / "t2-images" / "img" / "system_clean.img"
DEFAULT_OUT = WORKSPACE / ".cache" / "r104-rom"
EXPECTED_IMAGE_SHA256 = "f2a6919af925c2dfedfc4053fb28ba82397a2e3cf191b644dab04867fc6ad6c8"
EXPECTED_ODEX_PATH = "/framework/oat/arm/services.odex"
EXPECTED_DEX_SIZE = 7_245_300
EXPECTED_DEX_SHA256 = "f2bfcc2eb66c4a95c6546e8e893c15a16d954592823560661b1beba4cb4d7be0"

# (method label, dex file offset of the 4-byte `iget-object v0, v3, mPackageName` at code offset 0x0004)
PATCH_SITES = (
    ("onInstrumentationFinished", 0x1389FC),
    ("onInstrumentationStarted", 0x138AD4),
)
ORIGINAL_BYTES = bytes.fromhex("5430d20d")  # iget-object v0, v3, InstrumentationWorkaround->mPackageName
PATCHED_BYTES = bytes.fromhex("38045e00")   # if-eqz v4, +0x5e  (target 0x0062 return-void)


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def carve_dex_from_odex(odex: bytes) -> bytes:
    offset = odex.find(b"dex\n037\x00")
    if offset < 0:
        raise RuntimeError("no embedded dex (dex\\n037) in services.odex")
    if offset != 0x18AC:
        raise RuntimeError(f"unexpected embedded dex offset: 0x{offset:x} (expected 0x18ac)")
    file_size, header_size, endian = struct.unpack_from("<III", odex, offset + 32)
    if header_size != 112 or endian != 0x12345678:
        raise RuntimeError("unexpected dex header")
    if file_size != EXPECTED_DEX_SIZE:
        raise RuntimeError(f"unexpected embedded dex size {file_size}")
    return odex[offset:offset + file_size]


def find_services_odex(image: pathlib.Path, research: pathlib.Path) -> bytes:
    sys.path.insert(0, str(research / "scripts"))
    from ext4_readonly import Ext4  # type: ignore

    fs = Ext4(image)
    for path, number, ino in fs.walk():
        if path == EXPECTED_ODEX_PATH:
            return fs.read_file(number, ino)
    raise RuntimeError(f"{EXPECTED_ODEX_PATH} not found in {image}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--image", type=pathlib.Path, default=DEFAULT_IMAGE, help="T2 system_clean.img (read-only)")
    parser.add_argument("--research-dir", type=pathlib.Path, default=DEFAULT_RESEARCH)
    parser.add_argument("--out-dir", type=pathlib.Path, default=DEFAULT_OUT)
    parser.add_argument("--verify-odex", action="store_true", help="also verify a fresh extraction against the saved services.odex hash")
    args = parser.parse_args()

    out = args.out_dir.resolve()
    out.mkdir(parents=True, exist_ok=True)
    image = args.image.resolve()
    if not image.is_file():
        raise SystemExit(f"system image not found: {image}")
    image_sha = hashlib.sha256()
    with image.open("rb") as f:
        for block in iter(lambda: f.read(8 * 1024 * 1024), b""):
            image_sha.update(block)
    if image_sha.hexdigest() != EXPECTED_IMAGE_SHA256:
        raise SystemExit("system image SHA-256 mismatch; refusing to patch an unexpected ROM")

    odex_path = out / "services.odex"
    if odex_path.is_file() and not args.verify_odex:
        odex = odex_path.read_bytes()
    else:
        odex = find_services_odex(image, args.research_dir.resolve())
        odex_path.write_bytes(odex)
    odex_sha = sha256(odex)
    dex = carve_dex_from_odex(odex)
    if sha256(dex) != EXPECTED_DEX_SHA256:
        raise SystemExit(f"original dex SHA-256 mismatch: {sha256(dex)}")

    patched = bytearray(dex)
    for label, offset in PATCH_SITES:
        original = bytes(patched[offset:offset + 4])
        if original != ORIGINAL_BYTES:
            raise SystemExit(f"{label} at 0x{offset:x}: expected {ORIGINAL_BYTES.hex()} got {original.hex()}")
        patched[offset:offset + 4] = PATCHED_BYTES
    # DEX signature covers bytes[32:], then checksum covers bytes[12:] (which includes the signature).
    patched[12:32] = hashlib.sha1(bytes(patched[32:])).digest()
    struct.pack_into("<I", patched, 8, zlib.adler32(bytes(patched[12:])) & 0xFFFFFFFF)
    patched_bytes = bytes(patched)
    (out / "services-patched.dex").write_bytes(patched_bytes)

    jar_path = out / "services-patched.jar"
    with zipfile.ZipFile(jar_path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        # Fixed timestamps keep the jar byte-for-byte reproducible.
        for name, payload in (
            ("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nCreated-By: F300 services instrumentation null-check patch\r\n\r\n".encode()),
            ("classes.dex", patched_bytes),
        ):
            info = zipfile.ZipInfo(name, date_time=(2026, 12, 23, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            z.writestr(info, payload, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)

    module = out / "magisk-module" / "f300_services_instrumentation_fix"
    (module / "system" / "framework").mkdir(parents=True, exist_ok=True)
    (module / "module.prop").write_text(
        "id=f300_services_instrumentation_fix\n"
        "name=F300 InstrumentationWatcher null-check fix\n"
        "version=v1-experimental\n"
        "versionCode=1\n"
        "author=F300 AI PTT\n"
        "description=Adds null checks in DOSMONO T2 InstrumentationWatcher$InstrumentationWorkaround "
        "(onInstrumentationFinished/Started) to prevent system_server NPE after instrumentation. "
        "Replaces /system/framework/services.jar with a dex-only jar containing the patched services dex; "
        "the original read-only services.odex is left in place and should be treated as stale by ART.\n",
        encoding="utf-8",
    )
    (module / "system" / "framework" / "services.jar").write_bytes(jar_path.read_bytes())
    # Drop any stale dalvik-cache entries for services so the patched dex is used/recompiled cleanly.
    (module / "post-fs-data.sh").write_text(
        "#!/system/bin/sh\n"
        "# F300 services instrumentation fix: clear stale services dex-cache entries (best effort).\n"
        "rm -f /data/dalvik-cache/arm/*services* /data/dalvik-cache/*services* 2>/dev/null\n",
        encoding="utf-8",
    )

    info = {
        "image": str(image),
        "image_sha256": EXPECTED_IMAGE_SHA256,
        "odex": EXPECTED_ODEX_PATH,
        "odex_sha256": odex_sha,
        "original_dex_sha256": EXPECTED_DEX_SHA256,
        "patched_dex_sha256": sha256(patched_bytes),
        "patched_dex_size": len(patched_bytes),
        "services_jar_sha256": sha256(jar_path.read_bytes()),
        "services_jar_size": jar_path.stat().st_size,
        "patch_sites": [{"method": label, "dex_file_offset": hex(offset), "original": ORIGINAL_BYTES.hex(), "patched": PATCHED_BYTES.hex()} for label, offset in PATCH_SITES],
        "module_dir": str(module),
        "status": "built-not-yet-deployed-or-tested",
    }
    (out / "patch-info.json").write_text(json.dumps(info, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(info, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
