from __future__ import annotations

import argparse
import sqlite3
import sys
from datetime import datetime
from pathlib import Path


def backup_database(source: Path, output_dir: Path, keep: int) -> Path:
    if not source.is_file():
        raise FileNotFoundError(f"source database not found: {source}")
    output_dir.mkdir(parents=True, exist_ok=True)
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    target = output_dir / f"relay-sqlite-{stamp}.db"
    suffix = 1
    while target.exists():
        target = output_dir / f"relay-sqlite-{stamp}-{suffix}.db"
        suffix += 1
    source_conn = sqlite3.connect(source, timeout=5)
    target_conn = sqlite3.connect(target)
    try:
        source_conn.backup(target_conn)
        integrity = target_conn.execute("PRAGMA integrity_check").fetchone()[0]
        if integrity != "ok":
            raise RuntimeError(f"backup integrity check failed: {integrity}")
    except Exception:
        target.unlink(missing_ok=True)
        raise
    finally:
        target_conn.close()
        source_conn.close()
    backups = sorted(output_dir.glob("relay-sqlite-*.db"), key=lambda item: item.stat().st_mtime)
    for outdated in backups[: max(0, len(backups) - max(1, keep))]:
        outdated.unlink(missing_ok=True)
    return target


def main() -> int:
    parser = argparse.ArgumentParser(description="Online SQLite backup for WorkBuddy Relay")
    parser.add_argument("--source", default="data/relay.db", help="path to live relay.db")
    parser.add_argument("--output-dir", default="backups", help="directory for backup files")
    parser.add_argument("--keep", type=int, default=7, help="number of latest backups to keep")
    args = parser.parse_args()
    try:
        target = backup_database(Path(args.source), Path(args.output_dir), args.keep)
    except Exception as exc:
        print(f"backup failed: {exc}", file=sys.stderr)
        return 1
    print(f"backup ok: {target}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
