"""Inspect V6 history or remove a verified Flyway deletion marker on a new copy."""

import argparse
from contextlib import closing
import os
from pathlib import Path
import sqlite3

# Match the published migrations exactly. Never infer a successful migration.
CHECKSUMS = (60963517, -1196064010, -1746629349, -764867450, 1185800358, -1694131794)


def check(db):
    history = db.execute(
        'SELECT installed_rank, version, type, checksum, success, script '
        'FROM flyway_schema_history ORDER BY installed_rank'
    ).fetchall()
    column = db.execute(
        'SELECT type, "notnull", dflt_value, pk, hidden FROM pragma_table_xinfo(?) '
        'WHERE name = ?', ('task', 'claim_id')
    ).fetchall()
    print('History (rank, version, type, checksum, success, script)')
    for row in history:
        print(row)
    print('task.claim_id', column)
    expected = [(str(i), 'SQL', checksum, 1) for i, checksum in enumerate(CHECKSUMS, 1)]
    expected.append(('6', 'DELETE', CHECKSUMS[-1], 1))
    if ([row[1:5] for row in history] != expected
            or history[-1][5] != history[-2][5]
            or Path(history[-1][5]).name != 'V6__add_task_claim_id.sql'
            or column != [('TEXT', 0, None, 0, 0)]):
        raise ValueError('History or column differs from the verified V6 deletion case.')
    if db.execute('PRAGMA integrity_check').fetchall() != [('ok',)]:
        raise ValueError('SQLite integrity check failed.')
    if db.execute('PRAGMA foreign_key_check').fetchone():
        raise ValueError('SQLite foreign key check failed.')
    return history[-1][0]


def _unlink_sqlite_files(path):
    for suffix in ('', '-wal', '-shm', '-journal'):
        target = Path(str(path) + suffix)
        try:
            target.unlink()
        except FileNotFoundError:
            pass


def recover(source, output):
    with closing(sqlite3.connect(source.resolve().as_uri() + '?mode=ro', uri=True)) as db:
        db.execute('BEGIN')
        rank = check(db)
        if output is None:
            print('Verified V6 deletion marker. Use --output to create a recovered copy.')
            return
        if os.path.lexists(output):
            raise FileExistsError(f'Output path already exists: {output}')
        for suffix in ('-wal', '-shm', '-journal'):
            if os.path.lexists(str(output) + suffix):
                raise ValueError('SQLite companion file exists for the output path.')
        temp_output = output.with_name(f'.{output.name}.{os.getpid()}.tmp')
        os.close(os.open(temp_output, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600))
        try:
            with closing(sqlite3.connect(temp_output)) as copy:
                db.backup(copy)
                with copy:
                    removed = copy.execute(
                        "DELETE FROM flyway_schema_history WHERE installed_rank = ? "
                        "AND version = '6' AND type = 'DELETE'", (rank,)
                    )
                    if removed.rowcount != 1:
                        raise ValueError('Expected exactly one V6 deletion marker.')
                integrity = copy.execute('PRAGMA integrity_check').fetchall()
                if integrity != [('ok',)]:
                    raise ValueError(f'Recovered copy failed integrity check: {integrity}')
            os.link(temp_output, output)
        finally:
            _unlink_sqlite_files(temp_output)
    print('Recovered copy created at', output)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path)
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    try:
        recover(args.source, args.output)
    except (OSError, sqlite3.Error, ValueError) as error:
        parser.exit(1, f'Recovery stopped. Do not use any partial output. {error}\n')
