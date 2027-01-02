"""Check that V6 recovery only changes the verified marker on a copy."""

from contextlib import closing
from pathlib import Path
import runpy
import sqlite3
import tempfile
import unittest

tool = runpy.run_path(str(Path(__file__).resolve().parents[3] / 'scripts/recover-v6.py'))


class RecoveryTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.source = Path(directory.name) / 'source.db'
        self.output = self.source.with_name('copy.db')
        with closing(sqlite3.connect(self.source)) as db:
            db.executescript("""
                CREATE TABLE task(claim_id TEXT);
                INSERT INTO task VALUES ('active');
                CREATE TABLE flyway_schema_history(
                    installed_rank INTEGER PRIMARY KEY, version TEXT, type TEXT,
                    checksum INTEGER, success INTEGER, script TEXT);
            """)
            for version, checksum in enumerate(tool['CHECKSUMS'], 1):
                db.execute("INSERT INTO flyway_schema_history VALUES(NULL, ?, 'SQL', ?, 1, ?)",
                           (version, checksum, 'V6__add_task_claim_id.sql'))
            db.execute("INSERT INTO flyway_schema_history VALUES(7,'6','DELETE',-1694131794,1,"
                       "'V6__add_task_claim_id.sql')")
            db.commit()

    def test_preserves_claim_and_source(self):
        before = self.source.read_bytes()
        tool['recover'](self.source, self.output)
        self.assertEqual(before, self.source.read_bytes())
        with closing(sqlite3.connect(self.output)) as db:
            self.assertEqual([('active',)], db.execute('SELECT * FROM task').fetchall())
            self.assertEqual(6, db.execute('SELECT count(*) FROM flyway_schema_history').fetchone()[0])
        with self.assertRaises(FileExistsError):
            tool['recover'](self.source, self.output)

    def test_refuses_missing_success_record(self):
        with closing(sqlite3.connect(self.source)) as db:
            db.execute('DELETE FROM flyway_schema_history WHERE installed_rank = 6')
            db.commit()
        with self.assertRaises(ValueError):
            tool['recover'](self.source, self.output)
        self.assertFalse(self.output.exists())

    def test_recovers_wal_source_without_leaving_temp_files(self):
        with closing(sqlite3.connect(self.source)) as db:
            db.execute('PRAGMA journal_mode=WAL')
            db.execute("INSERT INTO task VALUES ('wal-active')")
            db.commit()
        tool['recover'](self.source, self.output)
        with closing(sqlite3.connect(self.output)) as db:
            self.assertEqual([('active',), ('wal-active',)], db.execute('SELECT * FROM task').fetchall())
            self.assertEqual(6, db.execute('SELECT count(*) FROM flyway_schema_history').fetchone()[0])
        leftovers = list(self.output.parent.glob(f'.{self.output.name}.*.tmp*'))
        self.assertEqual([], leftovers)

    def test_cleans_up_temp_output_if_copy_fails(self):
        bad_output = self.output
        recover_globals = tool['recover'].__globals__
        original_check = recover_globals['check']

        def fail_after_temp(db):
            original_check(db)
            return 99999  # Forces removed.rowcount != 1 after backup into temp file.

        recover_globals['check'] = fail_after_temp
        try:
            with self.assertRaises(ValueError):
                tool['recover'](self.source, bad_output)
        finally:
            recover_globals['check'] = original_check
        self.assertFalse(bad_output.exists())
        leftovers = list(bad_output.parent.glob(f'.{bad_output.name}.*.tmp*'))
        self.assertEqual([], leftovers)
