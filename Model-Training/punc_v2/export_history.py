"""Export the SayIn desktop history (texts sent from the phone) to JSONL.

Reads a snapshot copy of ``%APPDATA%/seeyuer/SayIn/config/receiver/receiver.sqlite3`` (the live ledger
is never opened) and decrypts each ``message_history.body`` with the current user's DPAPI. Text and auto_text
operations are exported (auto_text is always dictation); image rows and deleted rows are skipped.
"""
from __future__ import annotations

import argparse
import ctypes
import ctypes.wintypes as wt
import json
import os
import shutil
import sqlite3
import sys
import tempfile
from pathlib import Path


class _Blob(ctypes.Structure):
    _fields_ = [("cbData", wt.DWORD), ("pbData", ctypes.POINTER(ctypes.c_char))]


def dpapi_decrypt(data: bytes) -> bytes:
    src = _Blob(len(data), ctypes.cast(ctypes.create_string_buffer(data, len(data)), ctypes.POINTER(ctypes.c_char)))
    out = _Blob()
    if not ctypes.windll.crypt32.CryptUnprotectData(ctypes.byref(src), None, None, None, None, 0x1, ctypes.byref(out)):
        raise ctypes.WinError()
    try:
        return ctypes.string_at(out.pbData, out.cbData)
    finally:
        ctypes.windll.kernel32.LocalFree(out.pbData)


def export(db: Path, out: Path) -> dict[str, int]:
    counts = {"rows": 0, "text": 0, "image_or_other": 0, "deleted": 0}
    with tempfile.TemporaryDirectory() as tmp:
        for suffix in ("", "-wal", "-shm"):
            if Path(f"{db}{suffix}").exists():
                shutil.copy2(f"{db}{suffix}", Path(tmp) / f"snapshot.sqlite3{suffix}")
        con = sqlite3.connect(Path(tmp) / "snapshot.sqlite3")
        try:
            rows = con.execute(
                "SELECT h.accept_order, h.body, h.received_at, h.executed_at, h.deleted_at, h.source_name, r.state "
                "FROM message_history h LEFT JOIN receipts r ON r.accept_order = h.accept_order "
                "ORDER BY h.accept_order").fetchall()
        finally:
            con.close()
    records = []
    for order, body, received, executed, deleted, source, state in rows:
        counts["rows"] += 1
        if deleted is not None:
            counts["deleted"] += 1
            continue
        op = json.loads(dpapi_decrypt(body))
        if op.get("kind") not in ("text", "auto_text") or not isinstance(op.get("text"), str):
            counts["image_or_other"] += 1
            continue
        counts["text"] += 1
        records.append({"id": f"desktop-{order}", "received_at": received, "executed_at": executed,
                        "source": source, "state": state, "kind": op["kind"],
                        "src": op.get("src", "asr"), "text": op["text"]})
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in records), encoding="utf-8")
    return counts


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--db", type=Path,
                   default=Path(os.environ["APPDATA"]) / "seeyuer/SayIn/config/receiver/receiver.sqlite3")
    p.add_argument("--out", type=Path, required=True)
    args = p.parse_args(argv)
    print(json.dumps(export(args.db, args.out)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
