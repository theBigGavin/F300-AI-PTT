#!/usr/bin/env python3
"""Sign a ShengTan update manifest with the offline release private key.

Canonical payload (UTF-8, fields separated by LF, no trailing newline).
Legacy manifests (no keyId; the long-standing format):
  f300-update-v1
  <versionCode>
  <versionName.strip()>
  <apkUrl.strip()>
  <sha256.strip().lower()>
  <size>
  <notes.strip()[:300]>
  [optional, only when mirrors is a non-empty array:]
  mirrors
  <mirror[0].strip()>
  ...
  <mirror[n].strip()>

Key-rotation-ready manifests (pass `--key-id <id>`, written into the JSON as `"keyId"`):
  f300-update-v2
  <keyId>
  <versionCode>
  <versionName.strip()>
  <apkUrl.strip()>
  <sha256.strip().lower()>
  <size>
  <notes.strip()[:300]>
  [optional mirrors block exactly as above]

This matches UpdateSigning.canonicalPayload / canonicalPayloadV2 in the Android app. The resulting
manifest carries `signature` = base64(RSA PKCS#1 v1.5 SHA-256 of the canonical payload). Keep the
private key offline; the committed example uses a placeholder host and is for format verification
only. A keyId manifest is only accepted by app builds whose embedded keyring contains that id.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import pathlib
import re
import subprocess
import tempfile

PREFIX = "f300-update-v1"
PREFIX_V2 = "f300-update-v2"
KEY_ID_PATTERN = re.compile(r"^[A-Za-z0-9._-]{1,64}$")


def canonical_payload(fields: dict) -> bytes:
    notes = str(fields.get("notes", "")).strip()[:300]
    key_id = str(fields.get("keyId", "")).strip()
    lines = [PREFIX_V2, key_id] if key_id else [PREFIX]
    lines += [
        str(int(fields["versionCode"])),
        str(fields["versionName"]).strip(),
        str(fields["apkUrl"]).strip(),
        str(fields["sha256"]).strip().lower(),
        str(int(fields["size"])),
        notes,
    ]
    mirrors = fields.get("mirrors") or []
    if mirrors:
        lines.append("mirrors")
        lines.extend(str(mirror).strip() for mirror in mirrors)
    return "\n".join(lines).encode("utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--manifest", required=True, help="unsigned manifest JSON (signature field ignored)")
    parser.add_argument("--key", required=True, help="RSA private key PEM exported offline from the release keystore")
    parser.add_argument("--out", required=True, help="signed manifest JSON output")
    parser.add_argument("--openssl", default="openssl", help="openssl executable (default: openssl on PATH)")
    parser.add_argument("--public-key", help="optional public key PEM to self-verify the signature")
    parser.add_argument("--key-id", help="optional rotation key id (1-64 chars [A-Za-z0-9._-]); writes keyId and signs the v2 canonical payload")
    args = parser.parse_args()

    source = json.loads(pathlib.Path(args.manifest).read_text(encoding="utf-8-sig"))
    if not isinstance(source, dict):
        raise SystemExit("manifest must be a JSON object")
    source.pop("signature", None)
    existing_key_id = str(source.get("keyId", "")).strip()
    if args.key_id is not None:
        key_id = args.key_id.strip()
        if not KEY_ID_PATTERN.match(key_id):
            raise SystemExit("keyId must match ^[A-Za-z0-9._-]{1,64}$")
        source["keyId"] = key_id
    elif existing_key_id:
        if not KEY_ID_PATTERN.match(existing_key_id):
            raise SystemExit("keyId must match ^[A-Za-z0-9._-]{1,64}$")
        source["keyId"] = existing_key_id
    elif "keyId" in source:
        raise SystemExit("keyId must not be empty when present")
    for key in ("versionCode", "versionName", "apkUrl", "sha256", "size"):
        if key not in source:
            raise SystemExit(f"missing manifest field: {key}")
    mirrors = source.get("mirrors")
    if mirrors is not None:
        if not isinstance(mirrors, list):
            raise SystemExit("mirrors must be a JSON array of URLs")
        if len(mirrors) > 8:
            raise SystemExit("mirrors may contain at most 8 URLs")
        cleaned = []
        for mirror in mirrors:
            if not isinstance(mirror, str) or not mirror.strip():
                raise SystemExit("mirrors entries must be non-empty strings")
            cleaned.append(mirror.strip())
        if cleaned:
            source["mirrors"] = cleaned
        else:
            source.pop("mirrors", None)
    payload = canonical_payload(source)
    with tempfile.TemporaryDirectory(prefix="f300-sign-") as tmp:
        tmpdir = pathlib.Path(tmp)
        payload_path = tmpdir / "payload.bin"
        sig_path = tmpdir / "signature.bin"
        payload_path.write_bytes(payload)
        result = subprocess.run(
            [args.openssl, "dgst", "-sha256", "-sign", args.key, "-out", str(sig_path), str(payload_path)],
            capture_output=True, text=True,
        )
        if result.returncode != 0:
            raise SystemExit("openssl signing failed: " + (result.stderr.strip() or result.stdout.strip()))
        signature = sig_path.read_bytes()
        if args.public_key:
            verified = subprocess.run(
                [args.openssl, "dgst", "-sha256", "-verify", args.public_key, "-signature", str(sig_path), str(payload_path)],
                capture_output=True, text=True,
            )
            if verified.returncode != 0:
                raise SystemExit("public key self-verification failed: " + verified.stderr.strip())
    source["signature"] = base64.b64encode(signature).decode("ascii")
    out = pathlib.Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(source, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"signed manifest -> {out}")
    print(f"canonical_payload_sha256={hashlib.sha256(payload).hexdigest()}")
    print(f"signature_base64_len={len(source['signature'])}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
