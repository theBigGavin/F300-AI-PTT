#!/usr/bin/env python3
"""Regression tests for tools/release/sign_update_manifest.py and committed release-signed manifests.

Run locally:
  python -m unittest discover -s tools/release -p 'test_sign_update_manifest.py' -v
Hosted CI (.github/workflows/host-ci.yml) runs the same command on ubuntu-latest where openssl is
preinstalled. Signature tests are skipped only when no openssl executable can be found.

Covered:
  * legacy v1 canonical bytes stay exactly as before (no keyId -> f300-update-v1);
  * keyId manifests use f300-update-v2 + keyId + fields (+ optional mirrors);
  * CLI --key-id writes keyId and produces signatures accepted by openssl; legacy CLI call does not;
  * invalid keyIds are rejected by the CLI;
  * every committed manifest under deploy/update (example + self-test manifests, v1 and v2) verifies
    against the release public key embedded in UpdateSigning.kt.
"""
from __future__ import annotations

import base64
import json
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

HERE = pathlib.Path(__file__).resolve().parent
REPO = HERE.parents[1]
SCRIPT = HERE / "sign_update_manifest.py"
sys.path.insert(0, str(HERE))
from sign_update_manifest import canonical_payload  # noqa: E402

BASE_FIELDS = {
    "versionCode": 6,
    "versionName": " 0.2.4 ",
    "apkUrl": " downloads/app.apk ",
    "sha256": "AB" * 32,
    "size": 123456,
    "notes": "  修复界面问题  ",
}


def find_openssl():
    candidate = os.environ.get("OPENSSL") or shutil.which("openssl")
    if candidate:
        return candidate
    for fallback in (r"C:\Program Files\Git\usr\bin\openssl.exe", r"C:\Program Files\Git\usr\bin\openssl"):
        if os.path.exists(fallback):
            return fallback
    return None


def run(cmd, **kwargs):
    return subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace", **kwargs)


class SignUpdateManifestTest(unittest.TestCase):
    openssl = find_openssl()

    def require_openssl(self):
        if not self.openssl:
            self.skipTest("openssl executable not found (set OPENSSL or install openssl)")
        return self.openssl

    def verify_signature(self, payload: bytes, signature: bytes, public_key_pem: str) -> bool:
        openssl = self.require_openssl()
        with tempfile.TemporaryDirectory(prefix="f300-verify-") as tmp:
            tmpdir = pathlib.Path(tmp)
            pub = tmpdir / "pub.pem"
            data = tmpdir / "payload.bin"
            sig = tmpdir / "signature.bin"
            pub.write_text(public_key_pem, encoding="utf-8")
            data.write_bytes(payload)
            sig.write_bytes(signature)
            result = run([openssl, "dgst", "-sha256", "-verify", str(pub), "-signature", str(sig), str(data)])
            return result.returncode == 0 and "Verified OK" in (result.stdout + result.stderr)

    def test_legacy_v1_canonical_bytes_are_unchanged_without_keyid(self):
        expected = "\n".join([
            "f300-update-v1",
            "6",
            "0.2.4",
            "downloads/app.apk",
            "ab" * 32,
            "123456",
            "修复界面问题",
        ]).encode("utf-8")
        self.assertEqual(canonical_payload(BASE_FIELDS), expected)

    def test_v2_binds_keyid_and_shares_mirrors_tail_with_v1(self):
        fields = dict(BASE_FIELDS, mirrors=["https://mirror.example.test/a.apk", " https://mirror2.example.test/a.apk "])
        v1 = canonical_payload(fields).decode("utf-8").split("\n")
        v2 = canonical_payload(dict(fields, keyId="release-2026")).decode("utf-8").split("\n")
        self.assertEqual("f300-update-v1", v1[0])
        self.assertEqual("f300-update-v2", v2[0])
        self.assertEqual("release-2026", v2[1])
        self.assertEqual(v1[1:], v2[2:], "v2 must only prepend prefix+keyId; fields/mirrors tail unchanged")
        self.assertEqual(["mirrors", "https://mirror.example.test/a.apk", "https://mirror2.example.test/a.apk"], v1[-3:])
        # Bound keyId: changing it changes the signed bytes.
        self.assertNotEqual(canonical_payload(dict(fields, keyId="release-2026")), canonical_payload(dict(fields, keyId="release-2027")))
        # Empty keyId behaves as legacy v1.
        self.assertEqual(canonical_payload(BASE_FIELDS), canonical_payload(dict(BASE_FIELDS, keyId="   ")))

    def test_cli_signs_legacy_v1_and_keyid_v2_and_rejects_invalid_keyids(self):
        openssl = self.require_openssl()
        python = sys.executable
        with tempfile.TemporaryDirectory(prefix="f300-sign-test-") as tmp:
            tmpdir = pathlib.Path(tmp)
            key = tmpdir / "test-release.key.pem"
            pub = tmpdir / "test-release.pub.pem"
            self.assertEqual(0, run([openssl, "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048", "-out", str(key)]).returncode)
            self.assertEqual(0, run([openssl, "pkey", "-in", str(key), "-pubout", "-out", str(pub)]).returncode)
            public_pem = pub.read_text(encoding="utf-8")

            unsigned = tmpdir / "unsigned.json"
            unsigned.write_text(json.dumps(BASE_FIELDS, ensure_ascii=False, indent=2), encoding="utf-8")

            # Legacy CLI call: no keyId in output, v1 payload, verifiable.
            v1_out = tmpdir / "v1.json"
            res = run([python, str(SCRIPT), "--manifest", str(unsigned), "--key", str(key), "--out", str(v1_out), "--openssl", openssl, "--public-key", str(pub)])
            self.assertEqual(0, res.returncode, res.stderr)
            v1_doc = json.loads(v1_out.read_text(encoding="utf-8"))
            self.assertNotIn("keyId", v1_doc)
            self.assertTrue(self.verify_signature(canonical_payload(v1_doc), base64.b64decode(v1_doc["signature"]), public_pem))

            # keyId CLI call: keyId written, v2 payload, verifiable; tampering notes fails.
            v2_out = tmpdir / "v2.json"
            res = run([python, str(SCRIPT), "--manifest", str(unsigned), "--key", str(key), "--out", str(v2_out), "--openssl", openssl, "--public-key", str(pub), "--key-id", "release-2027"])
            self.assertEqual(0, res.returncode, res.stderr)
            v2_doc = json.loads(v2_out.read_text(encoding="utf-8"))
            self.assertEqual("release-2027", v2_doc.get("keyId"))
            self.assertTrue(self.verify_signature(canonical_payload(v2_doc), base64.b64decode(v2_doc["signature"]), public_pem))
            tampered = dict(v2_doc, notes="tampered")
            self.assertFalse(self.verify_signature(canonical_payload(tampered), base64.b64decode(v2_doc["signature"]), public_pem))

            # A manifest already carrying keyId is signed as v2 even without --key-id.
            prefixed = tmpdir / "prefixed.json"
            prefixed.write_text(json.dumps(dict(BASE_FIELDS, keyId="release-2026"), ensure_ascii=False), encoding="utf-8")
            prefixed_out = tmpdir / "prefixed-signed.json"
            res = run([python, str(SCRIPT), "--manifest", str(prefixed), "--key", str(key), "--out", str(prefixed_out), "--openssl", openssl, "--public-key", str(pub)])
            self.assertEqual(0, res.returncode, res.stderr)
            prefixed_doc = json.loads(prefixed_out.read_text(encoding="utf-8"))
            self.assertEqual("release-2026", prefixed_doc["keyId"])
            self.assertTrue(self.verify_signature(canonical_payload(prefixed_doc), base64.b64decode(prefixed_doc["signature"]), public_pem))

            # Invalid keyIds are rejected before signing.
            for bad in ("bad id", "key/id", "密钥", "x" * 65, ""):
                bad_out = tmpdir / "bad.json"
                res = run([python, str(SCRIPT), "--manifest", str(unsigned), "--key", str(key), "--out", str(bad_out), "--openssl", openssl, "--key-id", bad])
                self.assertNotEqual(0, res.returncode, f"invalid keyId should be rejected: {bad!r}")
            empty_in = tmpdir / "empty-keyid.json"
            empty_in.write_text(json.dumps(dict(BASE_FIELDS, keyId=""), ensure_ascii=False), encoding="utf-8")
            res = run([python, str(SCRIPT), "--manifest", str(empty_in), "--key", str(key), "--out", str(tmpdir / "empty-out.json"), "--openssl", openssl])
            self.assertNotEqual(0, res.returncode, "empty keyId in input must be rejected")

    def test_committed_manifests_verify_against_embedded_release_public_key(self):
        openssl = self.require_openssl()
        signing_kt = (REPO / "app" / "src" / "main" / "java" / "com" / "f300" / "aiptt" / "UpdateSigning.kt").read_text(encoding="utf-8")
        start = signing_kt.index('const val RELEASE_PUBLIC_KEY_PEM = """')
        body_start = start + len('const val RELEASE_PUBLIC_KEY_PEM = """')
        body_end = signing_kt.index('"""', body_start)
        release_pem = signing_kt[body_start:body_end]

        manifests = sorted((REPO / "deploy" / "update" / "test-manifests").glob("*.json"))
        manifests.append(REPO / "deploy" / "update" / "update-manifest-0.4.1.example.json")
        self.assertGreaterEqual(len(manifests), 5)
        seen_keyids = set()
        for manifest in manifests:
            doc = json.loads(manifest.read_text(encoding="utf-8"))
            payload = canonical_payload(doc)
            sig = base64.b64decode(doc["signature"])
            self.assertTrue(
                self.verify_signature(payload, sig, release_pem),
                f"{manifest.name} does not verify against the embedded release public key / canonical payload",
            )
            if "keyId" in doc:
                seen_keyids.add(doc["keyId"])
        # Self-test set covers known current id, an intentionally unknown future id, and legacy v1.
        self.assertIn("release-2026", seen_keyids)
        self.assertIn("release-2099", seen_keyids)
        self.assertTrue(any("keyId" not in json.loads(p.read_text(encoding="utf-8")) for p in manifests))


if __name__ == "__main__":
    unittest.main(verbosity=2)
