from __future__ import annotations

import argparse
import json
import re
import sys
import time
from datetime import datetime
from pathlib import Path
from typing import Any
from urllib.parse import parse_qs, urlsplit

import httpx

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_MONITOR_DIR = Path(r"D:/WeiXiaoChengXv/relay-infra/monitor")
DEFAULT_REPORT_DIR = Path(r"D:/WeiXiaoChengXv/relay-infra/daily-models")
TIER_ORDER = {"S": 0, "A": 1, "B": 2, "C": 3, "D": 4}
TIER_RULES = (("S", 0.95), ("A", 0.85), ("B", 0.70), ("C", 0.55))
PARAM_SIZE_RE = re.compile(r"(\d+(?:\.\d+)?)\s*b(?:\b|[-_])", re.IGNORECASE)


def _read_env(path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    if not path.exists():
        return values
    for line in path.read_text(encoding="utf-8").splitlines():
        match = re.match(r"^\s*([A-Z0-9_]+)=(.*)$", line)
        if match:
            values[match.group(1)] = match.group(2).strip().strip('"').strip("'")
    return values


def _parse_model(node: dict[str, Any]) -> dict[str, Any]:
    model_id = str(node.get("id") or "")
    architecture = node.get("architecture") or {}
    modalities = [str(item) for item in (architecture.get("input_modalities") or []) if item]
    parameters = [str(item) for item in (node.get("supported_parameters") or []) if item]
    modality = (
        "vision" if "text" in modalities and any(item != "text" for item in modalities) else "text"
    )
    return {
        "id": model_id,
        "name": str(node.get("name") or model_id),
        "contextLength": int(node.get("context_length") or 0),
        "inputModalities": modalities,
        "supportedParameters": parameters,
        "tools": "tools" in parameters or "tool_choice" in parameters,
        "reasoning": "reasoning" in parameters or "reasoning_effort" in parameters,
        "modality": modality,
        "description": "OpenRouter 模型猎手每日筛选",
    }


def _param_size_b(model_id: str) -> float | None:
    match = PARAM_SIZE_RE.search(model_id)
    if not match:
        return None
    try:
        return float(match.group(1))
    except ValueError:
        return None


def _tier_for(score: float) -> str:
    for tier, threshold in TIER_RULES:
        if score >= threshold:
            return tier
    return "D"


def probe_models(
    client: httpx.Client,
    base_url: str,
    api_key: str,
    models: list[dict[str, Any]],
    attempts: int,
    interval: float,
    timeout: float,
) -> tuple[list[dict[str, Any]], float]:
    required = attempts // 2 + 1
    results: list[dict[str, Any]] = []
    last_request = 0.0
    for model in models:
        model_id = model["id"]
        successes = 0
        failures = 0
        latencies: list[float] = []
        statuses: list[int | None] = []
        last_error = ""
        for _ in range(attempts):
            if last_request:
                wait = interval - (time.monotonic() - last_request)
                if wait > 0:
                    time.sleep(wait)
            started = time.monotonic()
            last_request = started
            status: int | None = None
            try:
                response = client.post(
                    base_url.rstrip("/") + "/chat/completions",
                    headers={"Authorization": f"Bearer {api_key}"},
                    json={
                        "model": model_id,
                        "messages": [{"role": "user", "content": "ping"}],
                        "max_tokens": 8,
                        "temperature": 0,
                    },
                )
                status = response.status_code
                body = None
                try:
                    body = response.json()
                except ValueError:
                    body = None
                ok = (
                    response.status_code == 200
                    and isinstance(body, dict)
                    and not body.get("error")
                    and bool(body.get("choices"))
                )
                if ok:
                    successes += 1
                    latencies.append((time.monotonic() - started) * 1000.0)
                else:
                    failures += 1
                    text = response.text[:160].replace("\n", " ")
                    last_error = f"HTTP {response.status_code}: {text}"
            except httpx.HTTPError as exc:
                failures += 1
                last_error = f"{type(exc).__name__}: {str(exc)[:140]}"
            statuses.append(status)
            if failures > attempts - required:
                break
        avg_latency = sum(latencies) / len(latencies) if latencies else timeout * 1000.0
        stability = successes / attempts if attempts else 0.0
        speed = max(0.0, min(1.0, 1.0 - avg_latency / 20_000.0))
        capability = (
            0.5
            + (0.15 if model["tools"] else 0.0)
            + (0.15 if model["reasoning"] else 0.0)
            + (0.1 if model["contextLength"] >= 200_000 else 0.0)
            + (0.1 if model["modality"] == "vision" else 0.0)
        )
        score = 0.55 * stability + 0.30 * speed + 0.15 * min(1.0, capability)
        # 兼容性先验：线上实测 flint/glm 对 Codex 的 Windows 外壳工具调用更稳，
        # nemotron 文本模型曾输出 cmd/bash 语法导致空转；同梯队内优先兼容性更好的模型。
        lowered_id = model_id.lower()
        if "recursive" in lowered_id or "glm" in lowered_id:
            score += 0.06
        elif "nemotron" in lowered_id:
            score -= 0.04
        score = max(0.0, min(1.0, score))
        size_b = _param_size_b(model_id)
        skip_reason = None
        if successes < required:
            skip_reason = "probe_failed"
        elif not model["tools"]:
            skip_reason = "no_tools"
        elif size_b is not None and size_b < 7.0:
            skip_reason = f"small_model_{size_b:g}b"
        results.append(
            {
                **model,
                "attempts": attempts,
                "successes": successes,
                "requiredSuccesses": required,
                "available": successes >= required,
                "avgLatencyMs": round(avg_latency, 1),
                "statuses": statuses,
                "stability": round(stability, 3),
                "speedScore": round(speed, 3),
                "score": round(score, 3),
                "tier": _tier_for(score) if skip_reason is None else None,
                "skipReason": skip_reason,
                "lastError": last_error[:200],
            }
        )
    return results, last_request


def _load_monitor(monitor_dir: Path) -> tuple[str, str]:
    share = (monitor_dir / "share.txt").read_text(encoding="utf-8").strip()
    creds = json.loads((monitor_dir / "admin_creds.json").read_text(encoding="utf-8"))
    return share, str(creds["apiKey"]).strip()


def _write_report(report_dir: Path, report: dict[str, Any]) -> None:
    try:
        report_dir.mkdir(parents=True, exist_ok=True)
        stamp = datetime.now().strftime("%Y-%m-%d")
        text = json.dumps(report, ensure_ascii=False, indent=2)
        (report_dir / f"{stamp}.json").write_text(text, encoding="utf-8")
        (report_dir / "latest.json").write_text(text, encoding="utf-8")
    except OSError:
        pass


def main() -> int:
    parser = argparse.ArgumentParser(
        description="OpenRouter 免费模型每日筛选并按梯队运行中注入中转应用（不重启应用）"
    )
    parser.add_argument("--apply", action="store_true", help="调用管理员接口导入（默认仅演练）")
    parser.add_argument("--attempts", type=int, default=3)
    parser.add_argument("--interval", type=float, default=5.0, help="探测请求间隔秒")
    parser.add_argument("--timeout", type=float, default=20.0, help="单次探测超时秒")
    parser.add_argument("--limit", type=int, default=0, help="仅探测前 N 个免费模型（调试用）")
    parser.add_argument("--monitor-dir", default=str(DEFAULT_MONITOR_DIR))
    parser.add_argument("--share-link", default="")
    parser.add_argument("--admin-key", default="")
    parser.add_argument("--api-key", default="", help="OpenRouter API Key（默认读 .env）")
    parser.add_argument("--base-url", default="", help="OpenRouter API 基地址")
    parser.add_argument("--report-dir", default=str(DEFAULT_REPORT_DIR))
    args = parser.parse_args()

    env = _read_env(ROOT / ".env")
    openrouter_key = (
        args.api_key or env.get("OPENROUTER_API_KEY") or ""
    ).strip()
    openrouter_base = (
        args.base_url or env.get("OPENROUTER_BASE_URL") or "https://openrouter.ai/api/v1"
    ).strip()
    if not openrouter_key:
        print(
            json.dumps(
                {"status": "failed", "error": "missing_openrouter_key"}, ensure_ascii=False
            )
        )
        return 1

    started_at = datetime.now()
    try:
        with httpx.Client(
            timeout=httpx.Timeout(args.timeout, connect=10.0), trust_env=False
        ) as client:
            catalog_response = client.get(
                openrouter_base.rstrip("/") + "/models",
                headers={"Authorization": f"Bearer {openrouter_key}"},
            )
            catalog_response.raise_for_status()
            raw_models = catalog_response.json().get("data") or []
            free_models = [
                _parse_model(item)
                for item in raw_models
                if ":free" in str(item.get("id") or "")
            ]
            if args.limit > 0:
                free_models = free_models[: args.limit]
            if not free_models:
                print(
                    json.dumps(
                        {"status": "failed", "error": "no_free_models_from_openrouter"},
                        ensure_ascii=False,
                    )
                )
                return 1
            results, _ = probe_models(
                client,
                openrouter_base,
                openrouter_key,
                free_models,
                max(1, args.attempts),
                max(0.0, args.interval),
                max(1.0, args.timeout),
            )

        suitable = [item for item in results if item["tier"] is not None]
        suitable.sort(
            key=lambda item: (
                TIER_ORDER.get(str(item["tier"]), 9),
                -float(item["score"]),
                float(item["avgLatencyMs"]),
                str(item["id"]),
            )
        )
        proposal = [
            {
                "id": item["id"],
                "tier": item["tier"],
                "name": item["name"],
                "contextLength": item["contextLength"],
                "inputModalities": item["inputModalities"],
                "supportedParameters": item["supportedParameters"],
                "tools": item["tools"],
                "reasoning": item["reasoning"],
                "modality": item["modality"],
                "description": item["description"],
                "enabled": True,
            }
            for item in suitable
        ]

        injection: dict[str, Any] = {"applied": False}
        if args.apply:
            share_link = args.share_link.strip()
            admin_key = args.admin_key.strip()
            if not share_link or not admin_key:
                monitor_share, monitor_admin = _load_monitor(Path(args.monitor_dir))
                share_link = share_link or monitor_share
                admin_key = admin_key or monitor_admin
            parts = urlsplit(share_link)
            sharecode = parse_qs(parts.query).get("sharecode", [""])[0]
            if not parts.scheme or not parts.netloc or not sharecode:
                print(
                    json.dumps(
                        {"status": "failed", "error": "invalid_share_link"}, ensure_ascii=False
                    )
                )
                return 1
            base = f"{parts.scheme}://{parts.netloc}"
            if not proposal:
                injection = {"applied": False, "error": "no_available_models"}
            else:
                with httpx.Client(timeout=60.0, trust_env=False) as client:
                    response = client.post(
                        base + "/v1/admin/models/import",
                        params={"sharecode": sharecode},
                        headers={"x-relay-api-key": admin_key},
                        json={
                            "source": "openrouter-model-scout",
                            "replace": True,
                            "models": proposal,
                        },
                    )
                if response.status_code == 200:
                    payload = response.json()
                    injection = {
                        "applied": True,
                        "model_count": payload.get("model_count"),
                        "models": [m.get("id") for m in payload.get("models", [])],
                    }
                else:
                    injection = {
                        "applied": False,
                        "http_status": response.status_code,
                        "error": response.text[:300].replace("\n", " "),
                    }

        report = {
            "startedAt": started_at.isoformat(timespec="seconds"),
            "finishedAt": datetime.now().isoformat(timespec="seconds"),
            "source": "openrouter-model-scout",
            "attempts": args.attempts,
            "intervalSeconds": args.interval,
            "totalFreeModels": len(free_models),
            "availableModels": sum(1 for item in results if item["available"]),
            "injectedModels": len(proposal),
            "tierCounts": {
                tier: sum(1 for item in proposal if item["tier"] == tier) for tier in TIER_ORDER
            },
            "proposal": proposal,
            "details": results,
            "injection": injection,
        }
        _write_report(Path(args.report_dir), report)
        summary = {
            "status": "ok" if (not args.apply or injection.get("applied")) else "failed",
            "totalFreeModels": report["totalFreeModels"],
            "availableModels": report["availableModels"],
            "injectedModels": report["injectedModels"],
            "tierCounts": report["tierCounts"],
            "models": [
                {
                    "id": item["id"],
                    "tier": item["tier"],
                    "score": item["score"],
                    "successes": f"{item['successes']}/{item['attempts']}",
                    "avgLatencyMs": item["avgLatencyMs"],
                }
                for item in suitable
            ],
            "skipped": [
                {"id": item["id"], "reason": item["skipReason"], "error": item["lastError"]}
                for item in results
                if item["skipReason"]
            ],
            "injection": injection,
        }
        print(json.dumps(summary, ensure_ascii=False))
        if args.apply and not injection.get("applied"):
            return 1
        return 0
    except Exception as exc:  # noqa: BLE001
        print(
            json.dumps(
                {"status": "failed", "error": f"{type(exc).__name__}: {str(exc)[:220]}"},
                ensure_ascii=False,
            )
        )
        return 1


if __name__ == "__main__":
    sys.exit(main())
