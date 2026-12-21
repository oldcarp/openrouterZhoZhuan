from __future__ import annotations

from typing import Any

from fastapi import APIRouter, Query

from .dependencies import AdminDep, ServicesDep

router = APIRouter(prefix="/v1/admin/capacity")


@router.get("/report")
def capacity_report(
    identity: AdminDep,
    services: ServicesDep,
    days: int = Query(default=7),
) -> dict[str, Any]:
    return services.capacity.report(days)


@router.get("/forecast")
def capacity_forecast(
    identity: AdminDep,
    services: ServicesDep,
    days: int = Query(default=14),
    horizonDays: int | None = Query(default=None),
) -> dict[str, Any]:
    return services.capacity.forecast(days, horizonDays)


@router.get("/hourly")
def capacity_hourly(
    identity: AdminDep,
    services: ServicesDep,
    days: int = Query(default=7),
    horizonHours: int | None = Query(default=None),
) -> dict[str, Any]:
    return services.capacity.hourly_report(days, horizonHours)
