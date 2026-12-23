#!/usr/bin/env python3
"""Issue a ShengTan F300 Agent invite (f300://pair?...), optional QR PNG and Agent-side frpc proxy config.

Secrets are read from a JSON config file (never command-line arguments) and are written only to
the explicitly requested output files. The generator never prints token/secret values.

Example:
  python tools/agent-pairing/issue_invite.py \
      --config .cache/dsh-agent-invite.local.json \
      --png dist/agent-invites/dsh-01.png \
      --uri-file dist/agent-invites/dsh-01.uri \
      --agent-frpc-out .cache/frp/frpc-agent-dsh.toml \
      --summary-out dist/agent-invites/dsh-01.summary.json
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import sys
import time
from pathlib import Path
from urllib.parse import quote_plus

PREFIX = "f300://pair?"
REQUIRED = (
    "agentId", "name", "serverName", "secretKey", "bindPort", "fingerprint",
    "frpsAddr", "frpsPort", "frpsToken", "apiToken",
)
PEM_BLOCK = re.compile(r"-----BEGIN CERTIFICATE-----\s+[A-Za-z0-9+/=\s]+?-----END CERTIFICATE-----")
SERVER_NAME_RE = re.compile(r"[A-Za-z0-9](?:[A-Za-z0-9.-]{0,251}[A-Za-z0-9])?")
MAX_CA_PEM_CHARS = 16384


def fail(message: str) -> "NoReturn":  # type: ignore[name-defined]
    raise SystemExit(f"issue_invite: {message}")


def text(cfg: dict, key: str) -> str:
    value = cfg.get(key, "")
    if not isinstance(value, str):
        fail(f"{key} must be a string")
    return value


def integer(cfg: dict, key: str) -> int:
    value = cfg.get(key)
    if isinstance(value, bool) or not isinstance(value, int):
        fail(f"{key} must be an integer")
    return value


def frp_tls_pin(cfg: dict) -> tuple[str, str]:
    """Optional FRP TLS pinning (CA bundle PEM + DNS serverName). Both empty = legacy unpinned TLS.

    When configured, the invite carries the CA and the expected frps certificate name so F300's
    frpc verifies the server certificate instead of accepting any self-signed certificate. The
    Agent-side frpc config then also pins the same CA/serverName (the CA is written next to it).
    """
    raw_ca = cfg.get("frpTlsCa", "")
    raw_name = cfg.get("frpTlsServerName", "")
    if raw_ca is None:
        raw_ca = ""
    if raw_name is None:
        raw_name = ""
    if not isinstance(raw_ca, str) or not isinstance(raw_name, str):
        fail("frpTlsCa and frpTlsServerName must be strings")
    ca = raw_ca.replace("\r\n", "\n").replace("\r", "\n").strip()
    name = raw_name.strip()
    if not ca and not name:
        return "", ""
    if not ca:
        fail("frpTlsServerName requires frpTlsCa (CA pinning)")
    if len(ca) > MAX_CA_PEM_CHARS:
        fail(f"frpTlsCa is too large (max {MAX_CA_PEM_CHARS} characters)")
    if not re.fullmatch(r"[A-Za-z0-9+/=\s\-]+", ca):
        fail("frpTlsCa contains unsupported characters")
    blocks = PEM_BLOCK.findall(ca)
    if not blocks or PEM_BLOCK.sub("", ca).strip():
        fail("frpTlsCa must contain only PEM CERTIFICATE blocks")
    if len(name) > 253 or ".." in name or not SERVER_NAME_RE.fullmatch(name):
        fail("frpTlsServerName must be a DNS hostname (letters/digits/dot/hyphen, no scheme or port)")
    return ca, name


def validate(cfg: dict) -> None:
    missing = [key for key in REQUIRED if key not in cfg or cfg[key] in ("", None)]
    if missing:
        fail("missing required config fields: " + ", ".join(missing))
    if not re.fullmatch(r"[A-Za-z0-9._-]{1,64}", text(cfg, "agentId")):
        fail("agentId must match [A-Za-z0-9._-]{1,64}")
    if not re.fullmatch(r"[A-Za-z0-9._-]{1,128}", text(cfg, "serverName")):
        fail("serverName must match [A-Za-z0-9._-]{1,128}")
    if len(text(cfg, "secretKey")) < 16:
        fail("secretKey must be at least 16 characters")
    if len(text(cfg, "frpsToken")) < 8:
        fail("frpsToken must be at least 8 characters")
    if len(text(cfg, "apiToken")) < 24:
        fail("apiToken must be at least 24 characters (bridge requires >=24 when auth is enabled)")
    port = integer(cfg, "bindPort")
    if not 1024 <= port <= 65535:
        fail("bindPort must be in 1024..65535")
    frps_port = integer(cfg, "frpsPort")
    if not 1 <= frps_port <= 65535:
        fail("frpsPort must be in 1..65535")
    if not re.fullmatch(r"[A-Za-z0-9.:-]{3,255}", text(cfg, "frpsAddr")):
        fail("frpsAddr contains unsupported characters")
    if not re.fullmatch(r"[0-9A-Fa-f :\-]{16,128}", text(cfg, "fingerprint")):
        fail("fingerprint must be 16..128 hex/space/colon/hyphen characters")
    path = text(cfg, "apiBasePath") or "/v1"
    if not path.startswith("/"):
        fail("apiBasePath must start with /")


def build_invite(cfg: dict, now: int) -> tuple[str, int]:
    validate(cfg)
    expires_at = cfg.get("expiresAt")
    if expires_at is None:
        ttl = cfg.get("ttlSeconds", 900)
        if isinstance(ttl, bool) or not isinstance(ttl, int) or not 60 <= ttl <= 7 * 24 * 3600:
            fail("ttlSeconds must be an integer between 60 and 604800")
        expires_at = now + ttl
    if isinstance(expires_at, bool) or not isinstance(expires_at, int) or expires_at <= now:
        fail("expiresAt must be an integer unix timestamp in the future")
    fields = [
        ("v", "1"),
        ("agentId", text(cfg, "agentId")),
        ("name", text(cfg, "name")),
        ("serverName", text(cfg, "serverName")),
        ("secretKey", text(cfg, "secretKey")),
        ("bindPort", str(integer(cfg, "bindPort"))),
        ("fingerprint", text(cfg, "fingerprint")),
        ("expiresAt", str(expires_at)),
        ("apiBasePath", text(cfg, "apiBasePath") or "/v1"),
        ("frpsAddr", text(cfg, "frpsAddr")),
        ("frpsPort", str(integer(cfg, "frpsPort"))),
        ("frpsToken", text(cfg, "frpsToken")),
        ("apiToken", text(cfg, "apiToken")),
    ]
    ca, tls_name = frp_tls_pin(cfg)
    if ca:
        fields.append(("frpTlsCa", ca))
        fields.append(("frpTlsServerName", tls_name))
    # quote_plus matches java.net.URLEncoder/URLDecoder used by AgentInviteCodec.
    return PREFIX + "&".join(f"{key}={quote_plus(value, safe='')}" for key, value in fields), expires_at


def toml_escape(value: str) -> str:
    return value.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n").replace("\r", "")


def build_agent_frpc(cfg: dict, now: int, ca_file_path: str = "") -> str:
    local_port = cfg.get("agentLocalPort", 11435)
    if isinstance(local_port, bool) or not isinstance(local_port, int) or not 1 <= local_port <= 65535:
        fail("agentLocalPort must be an integer in 1..65535")
    server_name = text(cfg, "serverName")
    ca, tls_name = frp_tls_pin(cfg)
    lines = [
        "# Generated by tools/agent-pairing/issue_invite.py — contains secrets; keep private.",
        f"# Issued at {time.strftime('%Y-%m-%d %H:%M:%S', time.localtime(now))}",
        f'serverAddr = "{toml_escape(text(cfg, "frpsAddr"))}"',
        f'serverPort = {integer(cfg, "frpsPort")}',
        'auth.method = "token"',
        f'auth.token = "{toml_escape(text(cfg, "frpsToken"))}"',
        "transport.tls.enable = true",
    ]
    if ca:
        if not ca_file_path:
            fail("frpTlsCa requires a CA file path for the Agent-side frpc config")
        lines.append(f'transport.tls.trustedCaFile = "{toml_escape(ca_file_path)}"')
        lines.append(f'transport.tls.serverName = "{toml_escape(tls_name)}"')
    lines += [
        "loginFailExit = false",
        'log.to = "console"',
        'log.level = "info"',
        "",
        "[[proxies]]",
        f'name = "{toml_escape(server_name)}"',
        'type = "stcp"',
        f'secretKey = "{toml_escape(text(cfg, "secretKey"))}"',
        'localIP = "127.0.0.1"',
        f"localPort = {local_port}",
        "",
    ]
    return "\n".join(lines)


def write_private(path: Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)
    try:
        os.chmod(path, 0o600)
    except OSError:
        pass


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--config", required=True, help="JSON invite config (contains secrets; keep private)")
    parser.add_argument("--png", help="write QR PNG here")
    parser.add_argument("--svg", help="write QR SVG here")
    parser.add_argument("--uri-file", help="write the f300://pair URI here")
    parser.add_argument("--agent-frpc-out", help="write Agent-side frpc proxy TOML here (contains secrets)")
    parser.add_argument("--summary-out", help="write a secret-free JSON summary here")
    parser.add_argument("--qrlib", help="optional directory containing the Python qrcode/Pillow packages")
    parser.add_argument("--now", type=int, help="override current unix time (for deterministic tests)")
    args = parser.parse_args()

    now = int(time.time()) if args.now is None else args.now
    cfg_path = Path(args.config)
    try:
        cfg = json.loads(cfg_path.read_text(encoding="utf-8-sig"))
    except Exception as error:  # noqa: BLE001
        fail(f"cannot read config JSON: {error}")
    if not isinstance(cfg, dict):
        fail("config JSON must be an object")

    uri, expires_at = build_invite(cfg, now)

    if args.uri_file:
        write_private(Path(args.uri_file), uri.encode("utf-8"))
    if args.agent_frpc_out:
        ca, _ = frp_tls_pin(cfg)
        ca_path = ""
        if ca:
            ca_file = Path(args.agent_frpc_out).with_name("frps-ca.pem")
            write_private(ca_file, (ca + "\n").encode("utf-8"))
            ca_path = str(ca_file.resolve())
        write_private(Path(args.agent_frpc_out), build_agent_frpc(cfg, now, ca_path).encode("utf-8"))
    if args.png or args.svg:
        if args.qrlib:
            sys.path.insert(0, str(Path(args.qrlib).resolve()))
        try:
            import qrcode  # type: ignore
        except Exception as error:  # noqa: BLE001
            fail(f"qrcode library not available ({error}); install qrcode[pil] or pass --qrlib")
        qr = qrcode.QRCode(
            version=None,
            error_correction=qrcode.constants.ERROR_CORRECT_M,
            box_size=12,
            border=4,
        )
        qr.add_data(uri)
        qr.make(fit=True)
        if args.png:
            image = qr.make_image(fill_color="black", back_color="white")
            out = Path(args.png)
            out.parent.mkdir(parents=True, exist_ok=True)
            image.save(out)
        if args.svg:
            import qrcode.image.svg  # type: ignore
            svg_qr = qrcode.QRCode(
                version=qr.version,
                error_correction=qrcode.constants.ERROR_CORRECT_M,
                box_size=12,
                border=4,
                image_factory=qrcode.image.svg.SvgPathImage,
            )
            svg_qr.add_data(uri)
            svg_qr.make(fit=True)
            out = Path(args.svg)
            out.parent.mkdir(parents=True, exist_ok=True)
            svg_qr.make_image().save(out)

    summary = {
        "agentId": cfg["agentId"],
        "name": cfg["name"],
        "serverName": cfg["serverName"],
        "bindPort": cfg["bindPort"],
        "apiBaseUrl": f"http://127.0.0.1:{cfg['bindPort']}{(cfg.get('apiBasePath') or '/v1').rstrip('/')}",
        "frpsAddr": cfg["frpsAddr"],
        "frpsPort": cfg["frpsPort"],
        "frpTlsPinned": bool(frp_tls_pin(cfg)[0]),
        "frpTlsServerName": frp_tls_pin(cfg)[1],
        "fingerprint": cfg["fingerprint"],
        "expiresAt": expires_at,
        "expiresAtLocal": time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(expires_at)),
        "uriLength": len(uri),
        "uriSha256": hashlib.sha256(uri.encode("utf-8")).hexdigest(),
        "secrets": "not included in summary; see requested private output files",
    }
    if args.summary_out:
        out = Path(args.summary_out)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    print(f"agent={summary['agentId']} name={summary['name']} serverName={summary['serverName']} bindPort={summary['bindPort']}")
    print(f"expiresAt={expires_at} ({summary['expiresAtLocal']}) uriLength={len(uri)} uriSha256={summary['uriSha256'][:16]}…")
    print(f"fingerprint={summary['fingerprint']}")
    for label, value in (("uri", args.uri_file), ("png", args.png), ("svg", args.svg), ("agent-frpc", args.agent_frpc_out), ("summary", args.summary_out)):
        if value:
            print(f"wrote {label}: {value}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
