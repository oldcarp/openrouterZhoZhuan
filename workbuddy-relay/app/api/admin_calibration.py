from __future__ import annotations

from typing import Any

from fastapi import APIRouter, Body, Query
from fastapi.responses import HTMLResponse

from .. import calibration
from .dependencies import AdminDep, ServicesDep

router = APIRouter(prefix="/v1/admin/calibration")

CSP_HEADERS = {
    "Content-Security-Policy": "default-src 'none'; style-src 'unsafe-inline'; img-src data:",
    "X-Content-Type-Options": "nosniff",
}


@router.get("/report")
def calibration_report(
    identity: AdminDep,
    services: ServicesDep,
    days: int = Query(default=7),
) -> dict[str, Any]:
    return services.calibration_report.report(days)


# --------------------------------------------------------------- experiments
@router.get("/experiments")
def list_experiments(
    identity: AdminDep,
    services: ServicesDep,
    limit: int | None = Query(default=None),
) -> list[dict[str, Any]]:
    return services.calibration.list_experiments(limit)


@router.post("/experiments")
def start_experiment(
    identity: AdminDep,
    services: ServicesDep,
    body: dict[str, Any] = Body(...),
) -> dict[str, Any]:
    report = services.calibration.start(body, identity.user_id)
    services.audit.record(
        identity,
        "calibration_experiment.start",
        "CALIBRATION_EXPERIMENT",
        report["id"],
        {
            "mode": report["mode"],
            "parameter": report["parameter"],
            "baselineValue": report["baselineValue"],
            "candidateValue": report["candidateValue"],
            "canaryPercent": report["canaryPercent"],
            "durationMinutes": report["durationMinutes"],
            "minSamples": report["minSamples"],
            "stopWhenMinSamplesReached": report["stopWhenMinSamplesReached"],
            "stopOnActiveAlert": report["stopOnActiveAlert"],
            "maxFailureRateIncrease": report["guardrails"]["maxFailureRateIncrease"],
            "maxRateLimitRateIncrease": report["guardrails"]["maxRateLimitRateIncrease"],
            "maxAbsoluteFailureRate": report["guardrails"]["maxAbsoluteFailureRate"],
            "maxAbsoluteRateLimitRate": report["guardrails"]["maxAbsoluteRateLimitRate"],
            "maxLatencyIncreaseRatio": report["guardrails"]["maxLatencyIncreaseRatio"],
        },
    )
    return report


@router.get("/experiments/compare")
def compare_experiments(
    identity: AdminDep,
    services: ServicesDep,
    from_id: str = Query(alias="from"),
    to_id: str = Query(alias="to"),
) -> dict[str, Any]:
    return services.calibration.compare(from_id, to_id)


@router.get("/experiments/compare/visualize")
def visualize_comparison(
    identity: AdminDep,
    services: ServicesDep,
    from_id: str = Query(alias="from"),
    to_id: str = Query(alias="to"),
) -> HTMLResponse:
    comparison = services.calibration.compare(from_id, to_id)
    left = services.calibration.get(from_id.strip())
    right = services.calibration.get(to_id.strip())
    return HTMLResponse(
        content=calibration.render_comparison(comparison, left, right),
        headers=CSP_HEADERS,
    )


@router.get("/experiments/{experiment_id}")
def get_experiment(experiment_id: str, identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    return services.calibration.get(experiment_id)


@router.post("/experiments/{experiment_id}/evaluate")
def evaluate_experiment(
    experiment_id: str, identity: AdminDep, services: ServicesDep
) -> dict[str, Any]:
    evaluation = services.calibration.evaluate(experiment_id)
    report = evaluation["report"]
    if evaluation.get("changed"):
        services.audit.record(
            identity,
            "calibration_experiment.evaluate_transition",
            "CALIBRATION_EXPERIMENT",
            report["id"],
            {
                "transitionAction": evaluation.get("transitionAction"),
                "status": report["status"],
                "outcome": report["outcome"],
                "decisionReason": report["decisionReason"],
            },
        )
    return report


@router.post("/experiments/{experiment_id}/stop")
def stop_experiment(
    experiment_id: str,
    identity: AdminDep,
    services: ServicesDep,
    body: dict[str, Any] | None = Body(default=None),
) -> dict[str, Any]:
    reason = None
    if isinstance(body, dict):
        raw_reason = body.get("reason")
        reason = raw_reason if isinstance(raw_reason, str) else None
    report = services.calibration.stop(experiment_id, reason)
    services.audit.record(
        identity,
        "calibration_experiment.stop",
        "CALIBRATION_EXPERIMENT",
        report["id"],
        {
            "status": report["status"],
            "outcome": report["outcome"],
            "decisionReason": report["decisionReason"],
        },
    )
    return report


@router.post("/experiments/{experiment_id}/promote")
def promote_experiment(
    experiment_id: str, identity: AdminDep, services: ServicesDep
) -> dict[str, Any]:
    report = services.calibration.promote(experiment_id)
    services.audit.record(
        identity,
        "calibration_experiment.promote",
        "CALIBRATION_EXPERIMENT",
        report["id"],
        {
            "targetRule": report["targetRule"],
            "candidateValue": report["candidateValue"],
            "outcome": report["outcome"],
        },
    )
    return report


@router.get("/experiments/{experiment_id}/visualize")
def visualize_experiment(
    experiment_id: str, identity: AdminDep, services: ServicesDep
) -> HTMLResponse:
    report = services.calibration.get(experiment_id)
    return HTMLResponse(content=calibration.render_experiment(report), headers=CSP_HEADERS)


# -------------------------------------------------------------------- plans
def _plan_audit_details(report: dict[str, Any]) -> dict[str, Any]:
    return {
        "mode": report["mode"],
        "parameter": report["parameter"],
        "candidateValue": report["candidateValue"],
        "canaryPercent": report["canaryPercent"],
        "durationMinutes": report["durationMinutes"],
        "minSamples": report["minSamples"],
        "stopWhenMinSamplesReached": report["stopWhenMinSamplesReached"],
        "stopOnActiveAlert": report["stopOnActiveAlert"],
        "maxFailureRateIncrease": report["maxFailureRateIncrease"],
        "maxRateLimitRateIncrease": report["maxRateLimitRateIncrease"],
        "maxAbsoluteFailureRate": report["maxAbsoluteFailureRate"],
        "maxAbsoluteRateLimitRate": report["maxAbsoluteRateLimitRate"],
        "maxLatencyIncreaseRatio": report["maxLatencyIncreaseRatio"],
        "scheduledAt": report["scheduledAt"],
        "status": report["status"],
        "experimentId": report["experimentId"],
        "lastError": report["lastError"],
    }


@router.get("/plans")
def list_plans(
    identity: AdminDep,
    services: ServicesDep,
    limit: int | None = Query(default=None),
) -> list[dict[str, Any]]:
    return services.calibration.list_plans(limit)


@router.post("/plans")
def create_plan(
    identity: AdminDep,
    services: ServicesDep,
    body: dict[str, Any] = Body(...),
) -> dict[str, Any]:
    report = services.calibration.create_plan(body, identity.user_id)
    services.audit.record(
        identity,
        "calibration_plan.create",
        "CALIBRATION_PLAN",
        report["id"],
        _plan_audit_details(report),
    )
    return report


@router.get("/plans/{plan_id}")
def get_plan(plan_id: str, identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    return services.calibration.get_plan(plan_id)


@router.put("/plans/{plan_id}")
def update_plan(
    plan_id: str,
    identity: AdminDep,
    services: ServicesDep,
    body: dict[str, Any] = Body(...),
) -> dict[str, Any]:
    report = services.calibration.update_plan(plan_id, body)
    services.audit.record(
        identity,
        "calibration_plan.update",
        "CALIBRATION_PLAN",
        report["id"],
        _plan_audit_details(report),
    )
    return report


@router.post("/plans/{plan_id}/cancel")
def cancel_plan(plan_id: str, identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    report = services.calibration.cancel_plan(plan_id)
    services.audit.record(
        identity,
        "calibration_plan.cancel",
        "CALIBRATION_PLAN",
        report["id"],
        _plan_audit_details(report),
    )
    return report


@router.post("/plans/{plan_id}/run")
def run_plan(plan_id: str, identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    report = services.calibration.run_plan_now(plan_id)
    services.audit.record(
        identity,
        "calibration_plan.run",
        "CALIBRATION_PLAN",
        report["id"],
        _plan_audit_details(report),
    )
    return report


@router.delete("/plans/{plan_id}")
def delete_plan(plan_id: str, identity: AdminDep, services: ServicesDep) -> dict[str, Any]:
    services.calibration.delete_plan(plan_id)
    services.audit.record(
        identity,
        "calibration_plan.delete",
        "CALIBRATION_PLAN",
        plan_id,
        {"deleted": True},
    )
    return {"deleted": True, "id": plan_id}
