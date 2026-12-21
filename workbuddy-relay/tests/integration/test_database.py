from __future__ import annotations

import sqlite3

import pytest
from sqlalchemy import inspect

from app.db import Database, MigrationConflictError


def test_fresh_database_migrates_and_records_version(tmp_path) -> None:
    database = Database("sqlite:///" + (tmp_path / "fresh.db").as_posix())
    database.migrate()
    tables = set(inspect(database.engine).get_table_names())
    assert {"schema_migrations", "users", "api_keys", "models", "sessions"}.issubset(tables)
    with database.engine.connect() as conn:
        versions = [row[0] for row in conn.exec_driver_sql("select version from schema_migrations")]
    assert versions == [
        "0001_initial",
        "0002_wp1_indexes",
        "0003_wp1_health_probe_timestamp",
        "0004_wp1_operations_metrics",
        "0005_wp3_policies_scheduling",
        "0006_wp4_governance",
        "0007_wp5_calibration",
    ]
    database.dispose()


def test_existing_java_database_is_rejected_without_explicit_etl(tmp_path) -> None:
    path = tmp_path / "legacy.db"
    con = sqlite3.connect(path)
    con.execute("create table users (id varchar(64) primary key)")
    con.commit()
    con.close()
    database = Database("sqlite:///" + path.as_posix())
    with pytest.raises(MigrationConflictError, match="旧 Java 服务数据库"):
        database.migrate()
    database.dispose()
