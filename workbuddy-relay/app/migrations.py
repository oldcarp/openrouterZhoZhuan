from __future__ import annotations

from sqlalchemy import inspect, text
from sqlalchemy.engine import Connection

from .db import (
    ARCHIVED_SESSIONS,
    CALIBRATION_EXPERIMENT_METRICS_DAILY,
    CALIBRATION_EXPERIMENT_PLANS,
    CALIBRATION_EXPERIMENTS,
    GOVERNANCE_ARCHIVE_OBJECTS,
    GOVERNANCE_REPORT_SNAPSHOTS,
    MANAGEMENT_AUDIT,
    METADATA,
    MODEL_TRAFFIC_BREAKDOWN_DAILY,
    MODEL_TRAFFIC_DAILY,
    MODEL_TRAFFIC_HOURLY,
    OPERATIONAL_EVENTS,
    OPERATIONAL_METRICS_DAILY,
    RELAY_LOCKS,
    RELAY_POLICIES,
    RELAY_SCHEDULING_RULES,
)


def migration_0001_initial(conn: Connection) -> None:
    METADATA.create_all(bind=conn, checkfirst=True)


def migration_0002_wp1_indexes(conn: Connection) -> None:
    for table in (ARCHIVED_SESSIONS, MANAGEMENT_AUDIT, RELAY_LOCKS):
        for index in table.indexes:
            index.create(bind=conn, checkfirst=True)


def migration_0003_wp1_health_probe_timestamp(conn: Connection) -> None:
    columns = {column["name"] for column in inspect(conn).get_columns("models")}
    if "last_probed_at" not in columns:
        conn.execute(text("ALTER TABLE models ADD COLUMN last_probed_at BIGINT"))


def migration_0004_wp1_operations_metrics(conn: Connection) -> None:
    for table in (OPERATIONAL_EVENTS, OPERATIONAL_METRICS_DAILY):
        table.create(bind=conn, checkfirst=True)
        for index in table.indexes:
            index.create(bind=conn, checkfirst=True)


def migration_0005_wp3_policies_scheduling(conn: Connection) -> None:
    for table in (RELAY_POLICIES, RELAY_SCHEDULING_RULES):
        table.create(bind=conn, checkfirst=True)
        for index in table.indexes:
            index.create(bind=conn, checkfirst=True)


def migration_0006_wp4_governance(conn: Connection) -> None:
    tables = (
        MODEL_TRAFFIC_DAILY,
        MODEL_TRAFFIC_BREAKDOWN_DAILY,
        MODEL_TRAFFIC_HOURLY,
        GOVERNANCE_REPORT_SNAPSHOTS,
        GOVERNANCE_ARCHIVE_OBJECTS,
    )
    for table in tables:
        table.create(bind=conn, checkfirst=True)
        for index in table.indexes:
            index.create(bind=conn, checkfirst=True)


def migration_0007_wp5_calibration(conn: Connection) -> None:
    tables = (
        CALIBRATION_EXPERIMENTS,
        CALIBRATION_EXPERIMENT_METRICS_DAILY,
        CALIBRATION_EXPERIMENT_PLANS,
    )
    for table in tables:
        table.create(bind=conn, checkfirst=True)
        for index in table.indexes:
            index.create(bind=conn, checkfirst=True)


MIGRATIONS = [
    ("0001_initial", migration_0001_initial),
    ("0002_wp1_indexes", migration_0002_wp1_indexes),
    ("0003_wp1_health_probe_timestamp", migration_0003_wp1_health_probe_timestamp),
    ("0004_wp1_operations_metrics", migration_0004_wp1_operations_metrics),
    ("0005_wp3_policies_scheduling", migration_0005_wp3_policies_scheduling),
    ("0006_wp4_governance", migration_0006_wp4_governance),
    ("0007_wp5_calibration", migration_0007_wp5_calibration),
]
