from __future__ import annotations

from sqlalchemy.engine import Connection

from .db import METADATA


def migration_0001_initial(conn: Connection) -> None:
    METADATA.create_all(bind=conn, checkfirst=True)


MIGRATIONS = [
    ("0001_initial", migration_0001_initial),
]
