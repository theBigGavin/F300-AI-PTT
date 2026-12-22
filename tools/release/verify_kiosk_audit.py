#!/usr/bin/env python3
"""Offline verifier for the ShengTan Kiosk audit hash chain.

Each chained audit line ends with `|seq=<n>|chain=<sha256>` where
  chain[n] = sha256_hex(previous_chain + "|" + payload_without_seq_chain + "|seq=" + n)
and seq starts at 1 with previous_chain = "GENESIS".
`kiosk_audit.chain` stores:
  seq=<newest chained seq>
  oldestSeq=<seq of earliest chained record still present in the log>
  oldestPrev=<chain hash immediately before oldestSeq, or GENESIS when oldestSeq==1>
  head=<newest chain hash>
The oldest/prev anchor lets verification cover even the earliest retained record
after the 64 KiB rotation has dropped older lines.

Collect the pair from the device (both app-private, mode 0600), e.g.:
  adb shell "su -c 'cat /data/data/com.f300.aiptt/files/kiosk_audit.log'" > kiosk_audit.log
  adb shell "su -c 'cat /data/data/com.f300.aiptt/files/kiosk_audit.chain'" > kiosk_audit.chain
  python tools/release/verify_kiosk_audit.py --log kiosk_audit.log --chain kiosk_audit.chain

Mirrors `KioskAuditLog.verify` in the Android app. This is an unkeyed hash
chain: it detects edits, insertions, deletions and truncation of chained
records when the log/head pair is collected, but it is not a signature/HMAC
and cannot stop an attacker with root/app-private write access from
recomputing the whole chain and head file. Legacy prefix lines (no chain
fields, written before this feature) are reported as unverified legacy history.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import pathlib
import re
import sys

CHAIN_FILE_NAME = "kiosk_audit.chain"
GENESIS = "GENESIS"
CHAIN_RE = re.compile(r"\|seq=(\d+)\|chain=([0-9a-f]{64})$")
HEX64_RE = re.compile(r"[0-9a-f]{64}")


def sha256_hex(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def read_head(chain_path: pathlib.Path):
    """Return (seq, oldestSeq, oldestPrev, head) or None when missing/invalid."""
    if not chain_path.is_file():
        return None
    try:
        values = {}
        # utf-8-sig tolerates a BOM added by Windows clipboard/pull tooling.
        for line in chain_path.read_text(encoding="utf-8-sig").splitlines():
            if "=" in line:
                key, value = line.split("=", 1)
                values[key] = value
        seq = int(values["seq"])
        oldest_seq = int(values["oldestSeq"])
        oldest_prev_raw = values["oldestPrev"]
        head = values["head"].lower()
    except Exception:
        return None
    if seq < 1 or oldest_seq < 1 or oldest_seq > seq:
        return None
    if oldest_prev_raw != GENESIS and not HEX64_RE.fullmatch(oldest_prev_raw.lower()):
        return None
    oldest_prev = GENESIS if oldest_prev_raw == GENESIS else oldest_prev_raw.lower()
    if not HEX64_RE.fullmatch(head):
        return None
    return seq, oldest_seq, oldest_prev, head


def parse_chain_entries(lines):
    entries = []
    first_chained = -1
    for index, line in enumerate(lines):
        match = CHAIN_RE.search(line)
        if match:
            seq = int(match.group(1))
            if seq <= 0:
                return None, f"第 {index + 1} 行 seq 无效"
            if first_chained < 0:
                first_chained = index
            entries.append((index, line[: match.start()], seq, match.group(2)))
        elif first_chained >= 0:
            return None, f"第 {index + 1} 行在链开始后缺少有效的 seq/chain 字段"
    return entries, None


def verify(log_path: pathlib.Path, chain_path: pathlib.Path):
    """Return (ok, reason, total_lines, chained_lines, seq, head)."""
    try:
        lines = [line for line in log_path.read_text(encoding="utf-8-sig").splitlines() if line]
    except FileNotFoundError:
        return False, f"找不到审计日志：{log_path}", 0, 0, None, None
    head = read_head(chain_path)
    entries, error = parse_chain_entries(lines)
    if error:
        return False, error, len(lines), len(entries or []), head[0] if head else None, head[3] if head else None
    chained = entries or []
    if not chained:
        if head is None:
            return True, "仅旧格式记录（尚无链式记录）", len(lines), 0, None, None
        return False, "chain 文件存在但日志中没有链式记录", len(lines), 0, head[0], head[3]
    if head is None:
        return False, "缺少 kiosk_audit.chain 链头文件", len(lines), len(chained), None, None
    seq, oldest_seq, oldest_prev, head_hash = head
    expected_count = seq - oldest_seq + 1
    if expected_count != len(chained):
        return False, f"链式记录数 {len(chained)} 与链头范围 oldestSeq={oldest_seq}..seq={seq} 不一致（可能删除或插入了记录）", len(lines), len(chained), seq, head_hash
    if chained[0][2] != oldest_seq:
        return False, f"首条链式记录序号 {chained[0][2]} 与链头 oldestSeq={oldest_seq} 不一致", len(lines), len(chained), seq, head_hash
    for i in range(1, len(chained)):
        if chained[i][2] != chained[i - 1][2] + 1:
            return False, f"第 {chained[i][0] + 1} 行序号 {chained[i][2]} 不连续（前一条为 {chained[i - 1][2]}）", len(lines), len(chained), seq, head_hash
    first_expected = sha256_hex(f"{oldest_prev}|{chained[0][1]}|seq={chained[0][2]}")
    if first_expected != chained[0][3]:
        return False, f"第 {chained[0][0] + 1} 行（seq={chained[0][2]}）链式哈希不匹配（可能被篡改，或链头锚点被替换）", len(lines), len(chained), seq, head_hash
    for i in range(1, len(chained)):
        expected = sha256_hex(f"{chained[i - 1][3]}|{chained[i][1]}|seq={chained[i][2]}")
        if expected != chained[i][3]:
            return False, f"第 {chained[i][0] + 1} 行（seq={chained[i][2]}）链式哈希不匹配（记录被修改、插入或删除）", len(lines), len(chained), seq, head_hash
    if chained[-1][2] != seq or chained[-1][3] != head_hash:
        return False, "日志末尾 seq/哈希与链头文件不一致（尾部被截断、追加或链头被替换）", len(lines), len(chained), seq, head_hash
    if oldest_seq > 1:
        note = f"链完整（已轮转：共 {seq} 条链式记录，日志保留 seq {oldest_seq}..{seq}；最早保留记录已用链头保存的前驱锚点验证）"
    else:
        note = f"链完整：{seq} 条链式记录"
    return True, note, len(lines), len(chained), seq, head_hash


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description="Verify the ShengTan Kiosk audit hash chain offline.")
    parser.add_argument("--log", required=True, help="path to kiosk_audit.log pulled from the device")
    parser.add_argument("--chain", help="path to kiosk_audit.chain (default: beside --log)")
    parser.add_argument("--json", action="store_true", help="print machine-readable JSON")
    args = parser.parse_args(argv)
    log_path = pathlib.Path(args.log)
    chain_path = pathlib.Path(args.chain) if args.chain else log_path.with_name(CHAIN_FILE_NAME)
    ok, reason, total, chained, seq, head = verify(log_path, chain_path)
    if args.json:
        print(json.dumps({
            "ok": ok,
            "reason": reason,
            "totalLines": total,
            "chainedLines": chained,
            "seq": seq,
            "head": head,
            "log": str(log_path),
            "chain": str(chain_path),
        }, ensure_ascii=False, indent=2))
    else:
        print(("PASS: " if ok else "FAIL: ") + reason)
        print(f"  log={log_path} lines={total} chained={chained} headSeq={seq}")
        print(f"  chain={chain_path} head={head}")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
