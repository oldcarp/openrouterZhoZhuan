from __future__ import annotations

from dataclasses import dataclass
from typing import Any

from .alerts import AlertEvaluator
from .audit import ManagementAuditService
from .auth import AuthService
from .config import Settings
from .coordination import LeaseLockManager, UpstreamRequestGate
from .db import Database
from .maintenance import MaintenanceService
from .metrics import RelayMetrics
from .models.service import ModelService
from .operations import OperationsService
from .provider.openrouter import OpenRouterClient
from .quota import QuotaService
from .rate_limit import RateLimiter
from .relay import RelayService
from .sessions import SessionService


@dataclass
class Services:
    settings: Settings
    database: Database
    auth: AuthService
    models: ModelService
    provider: OpenRouterClient | Any
    quota: QuotaService
    rate_limiter: RateLimiter
    sessions: SessionService
    metrics: RelayMetrics
    relay: RelayService
    locks: LeaseLockManager
    upstream_gate: UpstreamRequestGate
    audit: ManagementAuditService
    maintenance: MaintenanceService
    alerts: AlertEvaluator
    operations: OperationsService
