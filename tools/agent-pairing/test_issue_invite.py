#!/usr/bin/env python3
"""Unit tests for issue_invite.py optional FRP TLS pinning (run: python -m unittest discover -s tools/agent-pairing)."""
from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path
from urllib.parse import unquote_plus

sys.path.insert(0, str(Path(__file__).resolve().parent))
import issue_invite  # noqa: E402

CA_PEM = (
    "-----BEGIN CERTIFICATE-----\n"
    "MIIBszCCAVugAwIBAgIUQ2hlY2tDZXJ0aWZpY2F0ZTAeFw0yNjEyMjMwMDAwMDBa\n"
    "-----END CERTIFICATE-----"
)


def base_config() -> dict:
    return {
        "agentId": "HOME-02",
        "name": "家中工作站",
        "serverName": "agent-home-02",
        "secretKey": "0123456789abcdef-secret",
        "bindPort": 18102,
        "fingerprint": "7F3A 91C2 4D8E C9E1",
        "frpsAddr": "frps.example",
        "frpsPort": 7000,
        "frpsToken": "frps-login-token-0123456789",
        "apiToken": "agent-api-token-0123456789abcdef",
        "ttlSeconds": 900,
    }


class FrpTlsPinTests(unittest.TestCase):
    def test_legacy_config_without_pin_stays_unchanged(self) -> None:
        cfg = base_config()
        uri, _ = issue_invite.build_invite(cfg, 1_900_000_000)
        self.assertNotIn("frpTls", uri)
        agent = issue_invite.build_agent_frpc(cfg, 1_900_000_000)
        self.assertNotIn("trustedCaFile", agent)
        self.assertNotIn("transport.tls.serverName", agent)
        self.assertIn("transport.tls.enable = true", agent)

    def test_pinned_config_carries_ca_and_server_name_in_invite_and_agent_frpc(self) -> None:
        cfg = base_config()
        cfg["frpTlsCa"] = CA_PEM.replace("\n", "\r\n")
        cfg["frpTlsServerName"] = " frps.example.test "
        uri, _ = issue_invite.build_invite(cfg, 1_900_000_000)
        self.assertIn("frpTlsCa=", uri)
        self.assertIn("frpTlsServerName=frps.example.test", uri)
        fields = {}
        for part in uri.split("?", 1)[1].split("&"):
            key, value = part.split("=", 1)
            fields[key] = unquote_plus(value)
        self.assertEqual(CA_PEM, fields["frpTlsCa"])
        self.assertEqual("frps.example.test", fields["frpTlsServerName"])
        # Fields not configured must not appear, and the legacy fields stay intact.
        legacy = base_config()
        legacy_uri, _ = issue_invite.build_invite(legacy, 1_900_000_000)
        self.assertTrue(uri.startswith(legacy_uri + "&frpTlsCa="))
        agent = issue_invite.build_agent_frpc(cfg, 1_900_000_000, "/home/agent/.frp/frps-ca.pem")
        self.assertIn('transport.tls.enable = true', agent)
        self.assertIn('transport.tls.trustedCaFile = "/home/agent/.frp/frps-ca.pem"', agent)
        self.assertIn('transport.tls.serverName = "frps.example.test"', agent)
        self.assertLess(agent.index("transport.tls.trustedCaFile"), agent.index("loginFailExit = false"))

    def test_invalid_pin_combinations_are_rejected(self) -> None:
        cases = [
            {"frpTlsCa": CA_PEM},  # serverName missing
            {"frpTlsServerName": "frps.example.test"},  # CA missing
            {"frpTlsCa": "not a certificate", "frpTlsServerName": "frps.example.test"},
            {"frpTlsCa": "prefix\n" + CA_PEM + "\nsuffix", "frpTlsServerName": "frps.example.test"},
            {"frpTlsCa": CA_PEM, "frpTlsServerName": "https://frps.example.test"},
            {"frpTlsCa": CA_PEM, "frpTlsServerName": "frps example.test"},
            {"frpTlsCa": CA_PEM, "frpTlsServerName": "a..b"},
            {"frpTlsCa": 123, "frpTlsServerName": "frps.example.test"},
        ]
        for extra in cases:
            with self.subTest(extra=extra):
                cfg = base_config()
                cfg.update(extra)
                with self.assertRaises(SystemExit):
                    issue_invite.build_invite(cfg, 1_900_000_000)
        cfg = base_config()
        cfg["frpTlsCa"] = CA_PEM
        cfg["frpTlsServerName"] = "frps.example.test"
        with self.assertRaises(SystemExit):
            issue_invite.build_agent_frpc(cfg, 1_900_000_000)  # no CA file path for Agent side

    def test_cli_writes_private_ca_file_and_pinned_agent_config(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cfg = base_config()
            cfg["frpTlsCa"] = CA_PEM
            cfg["frpTlsServerName"] = "frps.example.test"
            cfg_path = root / "invite.json"
            cfg_path.write_text(json.dumps(cfg), encoding="utf-8")
            agent_out = root / "agent" / "frpc-agent.toml"
            uri_out = root / "invite.uri"
            summary_out = root / "summary.json"
            argv = [
                "issue_invite.py", "--config", str(cfg_path), "--uri-file", str(uri_out),
                "--agent-frpc-out", str(agent_out), "--summary-out", str(summary_out), "--now", "1900000000",
            ]
            old = sys.argv
            try:
                sys.argv = argv
                self.assertEqual(0, issue_invite.main())
            finally:
                sys.argv = old
            ca_file = root / "agent" / "frps-ca.pem"
            self.assertTrue(ca_file.is_file())
            self.assertEqual(CA_PEM + "\n", ca_file.read_text(encoding="utf-8"))
            agent = agent_out.read_text(encoding="utf-8")
            self.assertIn('transport.tls.trustedCaFile = "' + issue_invite.toml_escape(str(ca_file.resolve())) + '"', agent)
            self.assertIn('transport.tls.serverName = "frps.example.test"', agent)
            summary = json.loads(summary_out.read_text(encoding="utf-8"))
            self.assertTrue(summary["frpTlsPinned"])
            self.assertEqual("frps.example.test", summary["frpTlsServerName"])
            self.assertNotIn("BEGIN CERTIFICATE", json.dumps(summary))
            self.assertIn("frpTlsCa=", uri_out.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
