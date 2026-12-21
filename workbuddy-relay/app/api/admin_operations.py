from __future__ import annotations

from typing import Any

from fastapi import APIRouter, Body, Query

from .dependencies import AdminDep, ServicesDep

router = APIRouter()


@router.get("/v1/admin/alerts")
def list_alerts(identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    return services.alerts.snapshot_payload()


@router.post("/v1/admin/operations/events")
def record_operational_event(
    identity: AdminDep,
    services: ServicesDep,
    body: Any = Body(...),
) -> dict[str, Any]:
    return services.operations.record_event(body)


@router.get("/v1/admin/operations/events/summary")
def operational_event_summary(
    identity: AdminDep,
    services: ServicesDep,
    days: int = Query(default=7),
) -> dict[str, Any]:
    return services.operations.event_summary(days)


@router.get("/v1/admin/operations/metrics")
def operational_metrics_summary(
    identity: AdminDep,
    services: ServicesDep,
    days: int = Query(default=7),
) -> dict[str, Any]:
    return services.operations.metrics_summary(days)
