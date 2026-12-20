# Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
"""One-shot offline worker. No network, credentials, subprocesses or model."""
import argparse
import difflib
import hashlib
import json
from pathlib import Path
import sqlite3
import time
import uuid


def unique_fields(pairs):
    fields = dict(pairs)
    if len(fields) != len(pairs):
        raise ValueError("duplicate field")
    return fields


def material(value):
    return (isinstance(value, str) and len(value.encode("utf-16-le")) <= 8000 and
            not any((ord(c) < 32 or 127 <= ord(c) <= 159) and c not in "\t\r\n" for c in value))


def process(raw, db, now):
    if len(raw) > 65536:
        raise ValueError("oversize")
    data = json.loads(raw.decode("utf-8"), object_pairs_hook=unique_fields)
    if (not isinstance(data, dict) or
            set(data) != {"protocol", "id", "operation", "left", "right", "expires"} or
            type(data["protocol"]) is not int or data["protocol"] != 1):
        raise ValueError("protocol")
    key = data["id"]
    if not isinstance(key, str) or len(key) != 36 or str(uuid.UUID(key)) != key:
        raise ValueError("invalid id")
    if type(data["expires"]) is not int or not 0 < data["expires"] - now <= 86400000:
        raise ValueError("expired or invalid clock")
    left, right = data["left"], data["right"]
    if not all(material(x) for x in (left, right)) or not left.strip():
        raise ValueError("invalid material")
    digest = hashlib.sha256(raw).hexdigest()
    db.execute("CREATE TABLE IF NOT EXISTS processed (id TEXT PRIMARY KEY, digest TEXT, expires INTEGER)")
    with db:
        db.execute("DELETE FROM processed WHERE expires <= ?", (now,))
        db.execute("INSERT OR IGNORE INTO processed VALUES (?,?,?)", (key, digest, data["expires"]))
        if db.execute("SELECT digest FROM processed WHERE id=?", (key,)).fetchone()[0] != digest:
            raise ValueError("id reused")
        if data["operation"] == "diff" and right.strip():
            lines = difflib.unified_diff(left.splitlines(), right.splitlines(), "A", "B", lineterm="")
            output = "\n".join(lines) or "两份文本逐行一致（忽略换行格式）"
        elif data["operation"] == "outline" and not right:
            lines = [x.strip() for x in left.splitlines() if x.strip()]
            headings = [x for x in lines if x.startswith("#")]
            output = "\n".join(headings or [x[:80] for x in lines])
        else:
            raise ValueError("operation")
        result = dict(protocol=1, id=key, digest=digest, output=output)
        encoded = json.dumps(result, ensure_ascii=False).encode()
        if len(encoded) > 32768 or len(output.encode("utf-16-le")) > 24000:
            raise ValueError("split material into smaller parts")
        return encoded


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("request", type=Path)
    parser.add_argument("receipt", type=Path)
    parser.add_argument("--db", type=Path, default=Path.home() / ".nim-offline.sqlite3")
    args = parser.parse_args()
    try:
        with args.request.open("rb") as source:
            payload = source.read(65537)
        connection = sqlite3.connect(args.db)
        try:
            receipt = process(payload, connection, int(time.time() * 1000))
        finally:
            connection.close()
        with args.receipt.open("xb") as destination:
            destination.write(receipt)
    except FileExistsError:
        parser.exit(1, "Receipt already exists. Choose a new local filename.\n")
    except FileNotFoundError:
        parser.exit(1, "Check the request file and local destination directory.\n")
    except sqlite3.Error:
        parser.exit(1, "Cannot update the local task database. Check storage and permissions.\n")
    except (ValueError, TypeError, AttributeError, OverflowError, RecursionError) as error:
        # Only static categories are safe to display. Never echo the payload or a decoder message.
        hint = {
            "expired or invalid clock": "Check both clocks, then export a fresh request.",
            "id reused": "Task ID already used for different content. Export a fresh request.",
            "split material into smaller parts": "Result too long. Split the source on the phone.",
            "oversize": "Request too large. Use a smaller request exported by Nim.",
        }.get(str(error), "Invalid request. Use the original version 1 JSON file exported by Nim.")
        parser.exit(1, hint + "\n")
    except OSError:
        parser.exit(1, "Cannot read or write local files. Check storage and permissions.\n")
