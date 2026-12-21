from __future__ import annotations

import argparse
import shutil
import sqlite3
import sys
from datetime import datetime
from pathlib import Path


def restore_database(backup: Path, target: Path, confirmed: bool) -> tuple[Path, Path | None]:
    if not backup.is_file():
        raise FileNotFoundError(f"backup file not found: {backup}")
    check = sqlite3.connect(backup)
    try:
        integrity = check.execute("PRAGMA integrity_check").fetchone()[0]
    finally:
        check.close()
    if integrity != "ok":
        raise RuntimeError(f"backup integrity check failed: {integrity}")
    if not confirmed:
        raise PermissionError(
            "restore requires --yes confirmation; stop the service before restoring"
        )
    target.parent.mkdir(parents=True, exist_ok=True)
    safety_copy: Path | None = None
    if target.exists():
        stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
        safety_copy = target.with_name(f"{target.name}.pre-restore-{stamp}.bak")
        shutil.copy2(target, safety_copy)
    shutil.copy2(backup, target)
    for suffix in ("-wal", "-shm"):
        sidecar = Path(str(target) + suffix)
        sidecar.unlink(missing_ok=True)
    restored = sqlite3.connect(target)
    try:
        restored_integrity = restored.execute("PRAGMA integrity_check").fetchone()[0]
    finally:
        restored.close()
    if restored_integrity != "ok":
        raise RuntimeError(f"restored database integrity check failed: {restored_integrity}")
    return target, safety_copy


def main() -> int:
    parser = argparse.ArgumentParser(description="Restore WorkBuddy Relay SQLite backup")
    parser.add_argument("--backup", required=True, help="backup database file")
    parser.add_argument("--target", default="data/relay.db", help="target live relay.db")
    parser.add_argument(
        "--yes", action="store_true", help="confirm overwrite (service must be stopped)"
    )
    args = parser.parse_args()
    try:
        target, safety = restore_database(Path(args.backup), Path(args.target), args.yes)
    except Exception as exc:
        print(f"restore failed: {exc}", file=sys.stderr)
        return 1
    message = f"restore ok: {target}"
    if safety is not None:
        message += f" (previous file saved to {safety})"
    print(message)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
