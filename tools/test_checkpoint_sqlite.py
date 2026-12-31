"""Exercise the real drafts schema on SQLite in memory, independently of Android and JVM fakes."""
from pathlib import Path
import re
import sqlite3
import unittest

SOURCE = Path("app/src/main/kotlin/vn/voicepebble/notebook/Store.kt")


class DraftSchemaTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        schema = re.search(r'"""(CREATE TABLE IF NOT EXISTS drafts\(.*?\))"""',
                           SOURCE.read_text(), re.S)
        self.assertIsNotNone(schema)
        self.db.execute(schema.group(1))

    def write(self, revision):
        self.db.execute("INSERT OR REPLACE INTO drafts(slot,id,revision) VALUES(1,?,?)",
                        ("fixture", revision))
        return self.db.execute("SELECT changes(),last_insert_rowid()").fetchone()

    def stored(self):
        return self.db.execute("SELECT slot,rowid,revision FROM drafts").fetchall()

    def test_single_rowid(self):
        self.assertEqual(self.write(1), (1, 1))
        self.assertEqual(self.write(2), (1, 1))
        with self.assertRaises(sqlite3.IntegrityError):
            self.db.execute("INSERT INTO drafts(slot) VALUES(2)")
        self.assertEqual(self.stored(), [(1, 1, 2)])

    def test_ignored_write(self):
        self.db.execute("CREATE TRIGGER refusal BEFORE INSERT ON drafts BEGIN SELECT RAISE(IGNORE); END")
        self.assertEqual(self.write(1)[0], 0)
        self.assertEqual(self.stored(), [])
        self.db.execute("DROP TRIGGER refusal")
        self.write(2)
        self.db.execute("CREATE TRIGGER refusal BEFORE INSERT ON drafts BEGIN SELECT RAISE(IGNORE); END")
        # A stale last_insert_rowid alone is not a successful write.
        self.assertEqual(self.write(3), (0, 1))
        self.assertEqual(self.stored(), [(1, 1, 2)])
        self.db.execute("DROP TRIGGER refusal")
        self.assertEqual(self.write(4), (1, 1))
        self.assertEqual(self.stored(), [(1, 1, 4)])

    def test_aborted_write(self):
        self.write(1)
        self.db.execute("CREATE TRIGGER refusal BEFORE INSERT ON drafts BEGIN SELECT RAISE(ABORT, 'test'); END")
        with self.assertRaises(sqlite3.IntegrityError):
            self.write(2)
        self.assertEqual(self.stored(), [(1, 1, 1)])
        self.db.execute("DROP TRIGGER refusal")
        self.assertEqual(self.write(3), (1, 1))
        self.assertEqual(self.stored(), [(1, 1, 3)])


if __name__ == "__main__":
    suite = unittest.defaultTestLoader.loadTestsFromTestCase(DraftSchemaTest)
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    if not result.wasSuccessful() or result.testsRun != 3 or result.skipped:
        raise SystemExit("SQLite draft regression failed")
    print("SQLite", sqlite3.sqlite_version, "in memory: 3 passed (schema, ignored write, abort and retry)")
