from __future__ import annotations

import asyncio
import contextlib
import logging
from contextlib import asynccontextmanager
from datetime import datetime, time, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from fastapi import FastAPI

from .alerts import AlertEvaluator
from .api import (
    admin,
    admin_access,
    admin_audit,
    admin_backup,
    admin_calibration,
    admin_capacity,
    admin_governance,
    admin_operations,
    admin_policies,
    admin_scheduling,
    admin_sessions,
    auth,
    chat,
    health,
    home,
    models,
    sessions,
    switches,
)
from .api import compat as compat_api
from .audit import ManagementAuditService
from .auth import AuthService
from .calibration import CalibrationService, ThresholdCalibrationService
from .capacity import CapacityService
from .config import Settings
from .coordination import LeaseLockManager, UpstreamRequestGate
from .db import Database
from .errors import install_exception_handlers
from .governance import GovernanceService, SnapshotArchiveService
from .governance_scheduler import GovernanceScheduler
from .logging_config import configure_logging
from .maintenance import MaintenanceService
from .metrics import RelayMetrics
from .models.service import ModelService
from .operations import OperationsService
from .policy import PolicyService
from .provider.openrouter import OpenRouterClient
from .quota import QuotaService
from .rate_limit import RateLimiter
from .relay import RelayService
from .scheduling import SchedulingRuleService
from .services import Services
from .sessions import SessionService
from .traffic import TrafficService

logger = logging.getLogger(__name__)


def create_app(
    settings: Settings | None = None,
    provider: OpenRouterClient | Any | None = None,
) -> FastAPI:
    settings = settings or Settings()
    settings.validate_production()
    configure_logging(settings.log_level)

    settings.data_dir.mkdir(parents=True, exist_ok=True)
    database = Database(settings.sqlalchemy_url(), settings.relay_sqlite_synchronous)
    database.migrate()

    auth_service = AuthService(database, settings)
    auth_service.ensure_static_key()
    model_service = ModelService(database, settings)
    provider_client = provider or OpenRouterClient(settings)
    policy_service = PolicyService(database, settings)
    rule_service = SchedulingRuleService(database, settings)
    quota_service = QuotaService(database, settings, policies=policy_service)
    metrics = RelayMetrics()
    alert_evaluator = AlertEvaluator(metrics, settings)
    operations_service = OperationsService(database, settings)
    locks = LeaseLockManager(database)
    upstream_gate = UpstreamRequestGate(
        locks=locks,
        metrics=metrics,
        max_concurrency=settings.relay_upstream_max_concurrency,
        slot_lease_ms=settings.relay_upstream_slot_lease_ms,
        wait_ms=settings.relay_upstream_queue_wait_ms,
        operations=operations_service,
    )
    audit_service = ManagementAuditService(database)
    rate_limiter = RateLimiter(database, settings, metrics, operations=operations_service)
    traffic_service = TrafficService(database, settings)
    capacity_service = CapacityService(database, settings, traffic_service, rule_service)
    calibration_service = CalibrationService(
        database,
        settings,
        rule_service,
        alerts=alert_evaluator,
        locks=locks,
        audit=audit_service,
    )
    calibration_report_service = ThresholdCalibrationService(
        settings,
        capacity_service,
        operations_service,
        alert_evaluator,
        None,  # wired after governance is constructed
    )
    governance_service = GovernanceService(
        database, settings, locks=locks, capacity=capacity_service
    )
    calibration_report_service.governance = governance_service
    snapshot_service = SnapshotArchiveService(database, settings, governance_service)
    governance_scheduler = GovernanceScheduler(
        settings=settings,
        governance=governance_service,
        snapshots=snapshot_service,
        locks=locks,
        audit=audit_service,
        operations=operations_service,
    )
    session_service = SessionService(database, settings)
    maintenance_service = MaintenanceService(
        settings=settings,
        models=model_service,
        sessions=session_service,
        locks=locks,
        metrics=metrics,
    )
    relay_service = RelayService(
        database=database,
        settings=settings,
        models=model_service,
        quota=quota_service,
        sessions=session_service,
        metrics=metrics,
        provider=provider_client,
        upstream_gate=upstream_gate,
        operations=operations_service,
        policies=policy_service,
        rules=rule_service,
        traffic=traffic_service,
        calibration=calibration_service,
    )
    services = Services(
        settings=settings,
        database=database,
        auth=auth_service,
        models=model_service,
        provider=provider_client,
        quota=quota_service,
        rate_limiter=rate_limiter,
        sessions=session_service,
        metrics=metrics,
        relay=relay_service,
        locks=locks,
        upstream_gate=upstream_gate,
        audit=audit_service,
        maintenance=maintenance_service,
        alerts=alert_evaluator,
        operations=operations_service,
        policies=policy_service,
        rules=rule_service,
        governance=governance_service,
        snapshots=snapshot_service,
        governance_scheduler=governance_scheduler,
        traffic=traffic_service,
        capacity=capacity_service,
        calibration=calibration_service,
        calibration_report=calibration_report_service,
    )

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        background_tasks: list[asyncio.Task] = []
        if settings.relay_background_tasks_enabled:
            if (
                settings.relay_daily_model_check_enabled
                and settings.openrouter_api_key.strip()
            ):
                background_tasks.append(asyncio.create_task(_daily_model_check_loop(services)))
            if settings.relay_session_cleanup_enabled:
                background_tasks.append(asyncio.create_task(_session_maintenance_loop(services)))
            if settings.relay_alert_enabled:
                background_tasks.append(asyncio.create_task(_alert_loop(services)))
            background_tasks.append(asyncio.create_task(_operations_flush_loop(services)))
            if settings.relay_calibration_experiment_enabled:
                background_tasks.append(asyncio.create_task(_calibration_loop(services)))
            if settings.relay_governance_enabled:
                background_tasks.append(asyncio.create_task(_governance_cleanup_loop(services)))
            if settings.relay_governance_snapshot_enabled:
                background_tasks.append(asyncio.create_task(_governance_snapshot_loop(services)))
            if settings.relay_governance_verification_enabled:
                background_tasks.append(
                    asyncio.create_task(_governance_verification_loop(services))
                )
        try:
            yield
        finally:
            for task in background_tasks:
                task.cancel()
            for task in background_tasks:
                with contextlib.suppress(asyncio.CancelledError):
                    await task
            with contextlib.suppress(Exception):
                services.operations.flush()
            if hasattr(provider_client, "aclose"):
                await provider_client.aclose()
            database.dispose()

    app = FastAPI(
        title="WorkBuddy OpenRouter Relay",
        version=settings.version,
        lifespan=lifespan,
    )
    app.state.services = services
    install_exception_handlers(app)
    app.include_router(health.router)
    app.include_router(home.router)
    app.include_router(auth.router)
    app.include_router(models.router)
    app.include_router(chat.router)
    app.include_router(sessions.router)
    app.include_router(switches.router)
    app.include_router(admin.router)
    app.include_router(admin_audit.router)
    app.include_router(admin_sessions.router)
    app.include_router(admin_operations.router)
    app.include_router(admin_backup.router)
    app.include_router(admin_policies.router)
    app.include_router(admin_scheduling.router)
    app.include_router(admin_governance.router)
    app.include_router(admin_capacity.router)
    app.include_router(admin_calibration.router)
    app.include_router(admin_access.keys_router)
    app.include_router(admin_access.quotas_router)
    app.include_router(admin_access.users_router)
    app.include_router(compat_api.router)
    return app


def _seconds_until_next_midnight(timezone_name: str) -> float:
    tz = ZoneInfo(timezone_name)
    now = datetime.now(tz)
    next_midnight = datetime.combine(now.date() + timedelta(days=1), time.min, tzinfo=tz)
    return max(1.0, (next_midnight - now).total_seconds())


def _model_pool_empty(services: Services) -> bool:
    """启用模型仍存在，但没有任何当日可用模型。"""
    enabled = services.models.list_enabled(include_unavailable=True)
    return bool(enabled) and not any(model["china_available"] for model in enabled)


async def _daily_model_check_loop(services: Services) -> None:
    """启动先跑一次；此后每天本地 00:00 完整判定；池内无可用模型时按重试间隔单次探测恢复。"""
    settings = services.settings
    tz = ZoneInfo(settings.business_timezone)
    retry_interval = max(60, int(settings.relay_daily_model_check_retry_seconds))
    loop = asyncio.get_running_loop()
    next_daily = datetime.now(tz)
    retry_mode = False
    next_retry = 0.0

    async def run_check(retry: bool) -> None:
        nonlocal next_daily, retry_mode, next_retry
        try:
            result = await services.maintenance.daily_model_check(
                services.provider, retry=retry
            )
        except Exception:
            logger.exception("daily model check failed")
            result = {"retryNeeded": True}
        if not retry:
            now = datetime.now(tz)
            next_daily = datetime.combine(now.date() + timedelta(days=1), time.min, tzinfo=tz)
        retry_mode = bool(result.get("retryNeeded")) or _model_pool_empty(services)
        if retry_mode:
            next_retry = loop.time() + retry_interval

    await run_check(False)
    while True:
        now_wall = datetime.now(tz)
        if now_wall >= next_daily:
            await run_check(False)
            continue
        if retry_mode and loop.time() >= next_retry:
            await run_check(True)
            continue
        if not retry_mode and _model_pool_empty(services):
            await run_check(True)
            continue
        remaining = max(0.05, (next_daily - now_wall).total_seconds())
        if retry_mode:
            remaining = min(remaining, max(0.05, next_retry - loop.time()))
        await asyncio.sleep(min(60.0, remaining))


async def _session_maintenance_loop(services: Services) -> None:
    await asyncio.sleep(services.settings.relay_session_cleanup_initial_delay_seconds)
    while True:
        try:
            services.maintenance.maintain_sessions()
        except Exception:
            logger.exception("scheduled session maintenance failed")
        await asyncio.sleep(services.settings.relay_session_cleanup_interval_seconds)


async def _alert_loop(services: Services) -> None:
    await asyncio.sleep(services.settings.relay_alert_initial_delay_seconds)
    while True:
        try:
            services.alerts.evaluate_now()
        except Exception:
            logger.exception("scheduled alert evaluation failed")
        await asyncio.sleep(services.settings.relay_alert_evaluation_interval_seconds)


async def _operations_flush_loop(services: Services) -> None:
    while True:
        await asyncio.sleep(services.settings.relay_operational_metrics_flush_interval_seconds)
        try:
            services.operations.flush()
        except Exception:
            logger.exception("scheduled operational metrics flush failed")


async def _calibration_loop(services: Services) -> None:
    await asyncio.sleep(services.settings.relay_calibration_experiment_initial_delay_seconds)
    while True:
        try:
            services.calibration.run_scheduled()
        except Exception:
            logger.exception("scheduled calibration evaluation failed")
        await asyncio.sleep(
            services.settings.relay_calibration_experiment_evaluation_interval_seconds
        )


async def _governance_cleanup_loop(services: Services) -> None:
    await asyncio.sleep(services.settings.relay_governance_initial_delay_seconds)
    while True:
        try:
            services.governance_scheduler.run_scheduled_cleanup()
        except Exception:
            logger.exception("scheduled governance cleanup failed")
        await asyncio.sleep(services.settings.relay_governance_cleanup_interval_seconds)


async def _governance_snapshot_loop(services: Services) -> None:
    await asyncio.sleep(services.settings.relay_governance_snapshot_initial_delay_seconds)
    while True:
        try:
            services.governance_scheduler.run_scheduled_snapshot()
        except Exception:
            logger.exception("scheduled governance snapshot failed")
        await asyncio.sleep(services.settings.relay_governance_snapshot_interval_seconds)


async def _governance_verification_loop(services: Services) -> None:
    await asyncio.sleep(services.settings.relay_governance_verification_initial_delay_seconds)
    while True:
        try:
            services.governance_scheduler.run_scheduled_archive_verification()
        except Exception:
            logger.exception("scheduled governance archive verification failed")
        await asyncio.sleep(services.settings.relay_governance_verification_interval_seconds)
