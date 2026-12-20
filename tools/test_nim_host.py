# Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
import json
import hashlib
import sqlite3
import unittest
from nim_host import process


class OfflineTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.request = '{"operation":"diff","left":"旧","right":"新","expires":5000,"id":"020adff0-dd27-4a03-b1c4-64e838e0407f","protocol":1}'.encode()

    def test_android_wire(self):
        receipt = process(self.request, self.db, 3000)
        self.assertEqual(receipt, process(self.request, self.db, 4000))
        self.assertEqual(json.loads(receipt)["digest"], "9c105253bf37bfddc3b8fc2152fbe1fb966de18362fcee52d6fbdd0c0de8e21f")
        self.assertIn("+新", json.loads(receipt)["output"])
        self.assertRaises(ValueError, process, self.request + b" ", self.db, 3000)
        self.assertRaises(ValueError, process, self.request, self.db, 5000)

    def test_reject_unknown(self):
        self.assertRaises(ValueError, process, self.request.replace(b"diff", b"run"), self.db, 3000)
        self.assertRaises(ValueError, process, b"0"*65537, self.db, 3000)

    def test_outline(self):
        task = dict(json.loads(self.request), left="# Heading\nbody", right="", operation="outline")
        result = process(json.dumps(task).encode(), self.db, 3000)
        self.assertEqual(json.loads(result)["output"], "# Heading")

    def test_exact_request_bytes_with_mixed_endings_and_emoji(self):
        task = dict(json.loads(self.request), left="雨🌧\r\n风\r晴", right="雨🌧\n风\n晴")
        raw = json.dumps(task, ensure_ascii=False, separators=(",", ":")).encode()
        receipt = json.loads(process(raw, self.db, 3000))
        self.assertEqual(hashlib.sha256(raw).hexdigest(), receipt["digest"])
        self.assertIn("逐行一致", receipt["output"])
        self.assertEqual(self.db.execute("SELECT * FROM processed").fetchall(),
                         [(task["id"], receipt["digest"], task["expires"])])

    def test_reject_ambiguous_fields_and_types(self):
        for fields in ({"protocol": True}, {"protocol": 1.0}, {"protocol": "1"},
                       {"expires": 4000.0}, {"expires": True}, {"id": "x"},
                       {"id": 4}, {"left": 23}, {"extra": "text"},
                       {"right": ""}, {"operation": "outline"}):
            with self.subTest(fields=fields):
                raw = json.dumps(dict(json.loads(self.request), **fields)).encode()
                self.assertRaises(ValueError, process, raw, self.db, 3000)
        self.assertRaises(ValueError, process, b'{"protocol":1,' + self.request[1:], self.db, 3000)

    def test_bounded_text_and_time(self):
        task = dict(json.loads(self.request), operation="outline", right="", expires=86403000)
        for left in ("a"*4001, "🌱"*2001, "bad\0", "bad\x7f", "bad\x85", "\ud800", " \t\n"):
            self.assertRaises(ValueError, process, json.dumps(dict(task, left=left)).encode(), self.db, 3000)
        task["left"] = "🌱"*2000
        raw = json.dumps(task).encode()
        self.assertRaises(ValueError, process, raw, self.db, 2999)
        self.assertEqual("🌱"*80, json.loads(process(raw, self.db, 3000))["output"])

    def test_oversized_receipt_does_not_consume_an_id(self):
        task = dict(json.loads(self.request), left="A\n"*2000, right="B\n"*2000)
        self.assertRaises(ValueError, process, json.dumps(task).encode(), self.db, 3000)
        self.assertIn("+新", json.loads(process(self.request, self.db, 3000))["output"])
