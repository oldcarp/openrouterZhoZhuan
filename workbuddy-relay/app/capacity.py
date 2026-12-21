from __future__ import annotations

import math
from datetime import date, datetime, timedelta
from typing import Any

from sqlalchemy import select

from .config import Settings
from .db import API_KEY_QUOTAS, Database
from .errors import ApiError
from .traffic import (
    EMPTY_PROFILE,
    HourlyTrafficPoint,
    TrafficService,
    histogram_percentile,
)

Z_95 = 1.96
TARGET_COVERAGE = 0.95


def _isfinite(value: Any) -> bool:
    try:
        return math.isfinite(float(value))
    except (TypeError, ValueError):
        return False


def round4(value: float) -> float:
    if not _isfinite(value):
        return 0.0
    return math.floor(float(value) * 10_000.0 + 0.5) / 10_000.0


def round8(value: float) -> float:
    if not _isfinite(value):
        return 0.0
    return math.floor(float(value) * 100_000_000.0 + 0.5) / 100_000_000.0


def _rate(numerator: int, denominator: int) -> float:
    if denominator <= 0:
        return 0.0
    return round4(numerator / denominator)


def _average(total: int, denominator: int) -> float:
    if denominator <= 0:
        return 0.0
    return round4(total / denominator)


def _non_negative_ceil(value: float) -> int:
    if not _isfinite(value) or value <= 0.0:
        return 0
    return int(math.ceil(value))


def _non_negative_floor(value: float) -> int:
    if not _isfinite(value) or value <= 0.0:
        return 0
    return int(math.floor(value))


def _non_negative_round8(value: float) -> float:
    if not _isfinite(value) or value <= 0.0:
        return 0.0
    return math.floor(value * 100_000_000.0 + 0.5) / 100_000_000.0


def _iso(value: datetime | None) -> str | None:
    if value is None:
        return None
    return value.replace(tzinfo=None).isoformat(timespec="seconds")


class _Regression:
    def __init__(self, slope: float, intercept: float) -> None:
        self.slope = slope
        self.intercept = intercept

    def predict(self, index: float) -> float:
        return self.slope * index + self.intercept


def _regression(values: list[float]) -> _Regression:
    n = len(values)
    if n == 0:
        return _Regression(0.0, 0.0)
    sum_x = 0.0
    sum_y = 0.0
    sum_xy = 0.0
    sum_xx = 0.0
    for index, value in enumerate(values):
        sum_x += index
        sum_y += value
        sum_xy += index * value
        sum_xx += index * index
    denominator = n * sum_xx - sum_x * sum_x
    slope = 0.0 if denominator == 0.0 else (n * sum_xy - sum_x * sum_y) / denominator
    intercept = (sum_y - slope * sum_x) / n
    return _Regression(slope, intercept)


class CapacityService:
    """容量日报 / 预测 / 小时模型（对应旧 CapacityAdvisorService / Forecast / Hourly）。"""

    def __init__(
        self,
        database: Database,
        settings: Settings,
        traffic: TrafficService,
        rules: Any,
    ) -> None:
        self.database = database
        self.settings = settings
        self.traffic = traffic
        self.rules = rules

    def _now_local(self) -> datetime:
        return self.traffic.now_local()

    # ----------------------------------------------------------------- advisor
    def report(self, requested_days: int | None = None) -> dict[str, Any]:
        days = 7 if requested_days is None else int(requested_days)
        if days < 1 or days > 90:
            raise ApiError.bad_request("days 必须在 1 到 90 之间")
        profiles = self.traffic.profiles(days)
        today = self.traffic.today_local()
        from_day = (today - timedelta(days=days - 1)).isoformat()
        with self.database.engine.connect() as conn:
            quota_rows = (
                conn.execute(select(API_KEY_QUOTAS).where(API_KEY_QUOTAS.c.date >= from_day))
                .mappings()
                .all()
            )
        quota_by_model: dict[str, list[int]] = {}
        total_tokens = 0
        total_quota_requests = 0
        model_ids = set(profiles.keys())
        for row in quota_rows:
            model_id = str(row["model_id"])
            model_ids.add(model_id)
            values = quota_by_model.setdefault(model_id, [0, 0])
            used = max(0, int(row["used_tokens"] or 0))
            requests = max(0, int(row["request_window_used"] or 0))
            values[0] += used
            values[1] += requests
            total_tokens += used
            total_quota_requests += requests

        overall = EMPTY_PROFILE
        models: list[dict[str, Any]] = []
        for model_id in sorted(model_ids):
            profile = profiles.get(model_id, EMPTY_PROFILE)
            overall = overall.plus(profile)
            quota = quota_by_model.get(model_id, [0, 0])
            models.append(
                {
                    "modelId": model_id,
                    "attempts": profile.attempts,
                    "successes": profile.successes,
                    "failures": profile.failures,
                    "rateLimited": profile.rate_limited,
                    "regionBlocked": profile.region_blocked,
                    "timeouts": profile.timeouts,
                    "failureRate": round4(profile.failure_rate),
                    "rateLimitedRate": round4(profile.rate_limited_rate),
                    "averageLatencyMillis": round4(profile.average_latency_millis),
                    "maxLatencyMillis": profile.max_latency_millis,
                    "trafficScore": round4(self.traffic.score(profile)),
                    "usedTokens": quota[0],
                    "quotaRequests": quota[1],
                    "averageTokensPerRequest": 0.0
                    if quota[1] == 0
                    else round4(quota[0] / quota[1]),
                }
            )
        models.sort(key=lambda item: (-item["attempts"], -item["usedTokens"], item["modelId"]))

        min_samples = max(1, int(self.settings.relay_traffic_min_samples))
        latency_target = max(1, int(self.settings.relay_traffic_latency_target_millis))
        current_concurrency = max(1, int(self.settings.relay_upstream_max_concurrency))
        max_concurrency = max(
            current_concurrency,
            int(self.settings.relay_capacity_max_recommended_concurrency),
        )
        recommended_concurrency = current_concurrency
        if overall.attempts < min_samples:
            concurrency_reason = "insufficient_traffic_samples"
        elif overall.rate_limited_rate >= 0.05 or overall.failure_rate >= 0.20:
            recommended_concurrency = max(1, current_concurrency - 1)
            concurrency_reason = "upstream_pressure"
        elif (
            overall.rate_limited_rate <= 0.01
            and overall.failure_rate <= 0.05
            and overall.average_latency_millis <= latency_target * 0.8
            and current_concurrency < max_concurrency
        ):
            recommended_concurrency = current_concurrency + 1
            concurrency_reason = "capacity_headroom"
        else:
            concurrency_reason = "stable"

        current_recent_messages = max(1, int(self.settings.relay_context_recent_messages))
        max_messages = max(current_recent_messages, int(self.settings.relay_session_max_messages))
        target_tokens = max(1, int(self.settings.relay_capacity_target_tokens_per_request))
        recommended_recent_messages = current_recent_messages
        average_tokens_per_request = (
            0.0 if total_quota_requests == 0 else total_tokens / total_quota_requests
        )
        if total_quota_requests < min_samples:
            context_reason = "insufficient_token_samples"
        elif average_tokens_per_request > target_tokens * 1.2 and current_recent_messages > 2:
            recommended_recent_messages = max(2, current_recent_messages - 2)
            context_reason = "reduce_context_cost"
        elif (
            average_tokens_per_request < target_tokens * 0.5
            and current_recent_messages < max_messages
        ):
            recommended_recent_messages = min(max_messages, current_recent_messages + 2)
            context_reason = "increase_context_capacity"
        else:
            context_reason = "stable"

        self.rules._invalidate()
        current_weight = float(self.rules.get_rule("traffic_performance")["baseWeight"])
        recommended_weight = current_weight
        if overall.attempts < min_samples:
            traffic_reason = "insufficient_traffic_samples"
        elif overall.rate_limited_rate >= 0.05 or overall.failure_rate >= 0.20:
            recommended_weight = min(5.0, max(1.5, current_weight + 0.5))
            traffic_reason = "increase_traffic_weight"
        elif overall.rate_limited_rate <= 0.01 and overall.failure_rate <= 0.05:
            recommended_weight = min(current_weight, 1.0)
            traffic_reason = "stable" if recommended_weight == current_weight else "healthy_traffic"
        else:
            traffic_reason = "stable"

        avg_latency_seconds = overall.average_latency_millis / 1000.0
        current_rps = (
            current_concurrency / avg_latency_seconds if avg_latency_seconds > 0.0 else 0.0
        )
        recommended_rps = (
            recommended_concurrency / avg_latency_seconds if avg_latency_seconds > 0.0 else 0.0
        )
        return {
            "generatedAt": _iso(self._now_local()),
            "windowDays": days,
            "totalAttempts": overall.attempts,
            "successes": overall.successes,
            "failures": overall.failures,
            "rateLimited": overall.rate_limited,
            "regionBlocked": overall.region_blocked,
            "timeouts": overall.timeouts,
            "successRate": round4(overall.success_rate),
            "failureRate": round4(overall.failure_rate),
            "rateLimitedRate": round4(overall.rate_limited_rate),
            "averageLatencyMillis": round4(overall.average_latency_millis),
            "totalTokens": total_tokens,
            "totalQuotaRequests": total_quota_requests,
            "averageTokensPerRequest": round4(average_tokens_per_request),
            "currentConcurrency": current_concurrency,
            "recommendedConcurrency": recommended_concurrency,
            "concurrencyRecommendationReason": concurrency_reason,
            "currentTheoreticalRps": round4(current_rps),
            "currentTheoreticalRpm": round4(current_rps * 60.0),
            "recommendedTheoreticalRpm": round4(recommended_rps * 60.0),
            "currentRecentMessages": current_recent_messages,
            "recommendedRecentMessages": recommended_recent_messages,
            "contextRecommendationReason": context_reason,
            "currentTrafficRuleWeight": round4(current_weight),
            "recommendedTrafficRuleWeight": round4(recommended_weight),
            "trafficRuleRecommendationReason": traffic_reason,
            "models": models,
        }

    # ---------------------------------------------------------------- forecast
    def forecast(
        self, requested_days: int | None = None, requested_horizon_days: int | None = None
    ) -> dict[str, Any]:
        history_days = 14 if requested_days is None else int(requested_days)
        if history_days < 1 or history_days > 90:
            raise ApiError.bad_request("days 必须在 1 到 90 之间")
        default_horizon = max(1, int(self.settings.relay_capacity_forecast_default_horizon_days))
        max_horizon = max(
            default_horizon, int(self.settings.relay_capacity_forecast_max_horizon_days)
        )
        horizon_days = (
            default_horizon if requested_horizon_days is None else int(requested_horizon_days)
        )
        if horizon_days < 1 or horizon_days > max_horizon:
            raise ApiError.bad_request(f"horizonDays 必须在 1 到 {max_horizon} 之间")
        today = self.traffic.today_local()
        start = today - timedelta(days=history_days - 1)

        attempts_by_date: dict[date, int] = {}
        for point in self.traffic.daily_traffic(history_days):
            attempts_by_date[point.day] = attempts_by_date.get(point.day, 0) + point.attempts
        tokens_by_date: dict[date, int] = {}
        with self.database.engine.connect() as conn:
            rows = (
                conn.execute(
                    select(API_KEY_QUOTAS).where(API_KEY_QUOTAS.c.date >= start.isoformat())
                )
                .mappings()
                .all()
            )
        for row in rows:
            try:
                day = date.fromisoformat(str(row["date"])[:10])
            except ValueError:
                continue
            tokens_by_date[day] = tokens_by_date.get(day, 0) + max(0, int(row["used_tokens"] or 0))

        attempt_series: list[float] = []
        token_series: list[float] = []
        history_attempts = 0
        history_tokens = 0
        for index in range(history_days):
            current = start + timedelta(days=index)
            attempts = attempts_by_date.get(current, 0)
            tokens = tokens_by_date.get(current, 0)
            attempt_series.append(float(attempts))
            token_series.append(float(tokens))
            history_attempts += attempts
            history_tokens += tokens
        average_attempts = history_attempts / history_days
        average_tokens = history_tokens / history_days
        attempt_regression = _regression(attempt_series)
        token_regression = _regression(token_series)

        forecast_days: list[dict[str, Any]] = []
        projected_attempts = 0
        projected_tokens = 0
        for offset in range(1, horizon_days + 1):
            index = history_days - 1.0 + offset
            attempts = _non_negative_ceil(
                attempt_regression.predict(index) * 0.5 + average_attempts * 0.5
            )
            tokens = _non_negative_ceil(
                token_regression.predict(index) * 0.5 + average_tokens * 0.5
            )
            projected_attempts += attempts
            projected_tokens += tokens
            forecast_days.append(
                {
                    "dayOffset": offset,
                    "date": (today + timedelta(days=offset)).isoformat(),
                    "projectedAttempts": attempts,
                    "projectedTokens": tokens,
                }
            )
        projected_daily_attempts = projected_attempts / horizon_days
        projected_growth_rate = (
            0.0
            if average_attempts <= 0.0
            else (projected_daily_attempts - average_attempts) / average_attempts
        )

        capacity = self.report(history_days)
        volume_ratio = (
            1.0 if average_attempts <= 0.0 else projected_daily_attempts / average_attempts
        )
        bounded_ratio = max(0.5, min(2.0, volume_ratio))
        projected_concurrency = max(
            1, int(math.ceil(capacity["recommendedConcurrency"] * bounded_ratio))
        )
        configured_advice_limit = max(
            int(capacity["currentConcurrency"]),
            int(self.settings.relay_capacity_max_recommended_concurrency),
        )
        if projected_concurrency > configured_advice_limit:
            risk = "exceeds_configured_advice_limit"
        elif projected_concurrency > capacity["currentConcurrency"]:
            risk = "scale_up_recommended"
        else:
            risk = "sufficient"

        breakdowns = []
        for summary in self.traffic.breakdown_summaries(history_days):
            breakdowns.append(
                {
                    "pool": summary["pool"],
                    "requestType": summary["requestType"],
                    "attempts": summary["attempts"],
                    "successRate": round4(summary["successRate"]),
                    "rateLimitedRate": round4(summary["rateLimitedRate"]),
                    "averageLatencyMillis": round4(summary["averageLatencyMillis"]),
                    "share": 0.0
                    if history_attempts == 0
                    else round4(summary["attempts"] / history_attempts),
                }
            )

        min_samples = max(1, int(self.settings.relay_traffic_min_samples))
        if history_attempts < min_samples or history_days < 3:
            confidence = "low"
        elif history_attempts >= min_samples * 5:
            confidence = "high"
        else:
            confidence = "medium"
        notes = ["based_on_daily_aggregates_no_intraday_peak_prediction"]
        if not breakdowns:
            notes.append("dimension_breakdown_unavailable")
        if history_days < 3:
            notes.append("short_history_low_confidence")
        return {
            "generatedAt": _iso(self._now_local()),
            "historyDays": history_days,
            "horizonDays": horizon_days,
            "confidence": confidence,
            "historyAttempts": history_attempts,
            "historyTokens": history_tokens,
            "averageDailyAttempts": round4(average_attempts),
            "averageDailyTokens": round4(average_tokens),
            "dailyAttemptSlope": round4(attempt_regression.slope),
            "dailyTokenSlope": round4(token_regression.slope),
            "projectedAttempts": projected_attempts,
            "projectedTokens": projected_tokens,
            "projectedGrowthRate": round4(projected_growth_rate),
            "currentConcurrency": capacity["currentConcurrency"],
            "recommendedConcurrency": capacity["recommendedConcurrency"],
            "projectedConcurrency": projected_concurrency,
            "concurrencyRisk": risk,
            "dailyForecast": forecast_days,
            "breakdowns": breakdowns,
            "notes": notes,
        }

    # ------------------------------------------------------------------ hourly
    def hourly_report(
        self, requested_days: int | None = None, requested_horizon_hours: int | None = None
    ) -> dict[str, Any]:
        max_days = max(1, int(self.settings.relay_capacity_hourly_history_max_days))
        days = (
            int(self.settings.relay_capacity_hourly_history_default_days)
            if requested_days is None
            else int(requested_days)
        )
        if days < 1 or days > max_days:
            raise ApiError.bad_request(f"days 必须在 1 到 {max_days} 之间")
        default_horizon = max(
            1, int(self.settings.relay_capacity_hourly_forecast_default_horizon_hours)
        )
        max_horizon = max(
            default_horizon,
            int(self.settings.relay_capacity_hourly_forecast_max_horizon_hours),
        )
        horizon_hours = (
            default_horizon if requested_horizon_hours is None else int(requested_horizon_hours)
        )
        if horizon_hours < 1 or horizon_hours > max_horizon:
            raise ApiError.bad_request(f"horizonHours 必须在 1 到 {max_horizon} 之间")

        now = self._now_local()
        current_hour = now.replace(minute=0, second=0, microsecond=0)
        today = now.date()
        start = datetime.combine(today - timedelta(days=days - 1), datetime.min.time())
        hourly_points = self.traffic.hourly_traffic(days)
        by_hour: dict[datetime, HourlyTrafficPoint] = {}
        for point in hourly_points:
            hour = point.hour_start.replace(minute=0, second=0, microsecond=0)
            by_hour[hour] = point

        accumulators = [_HourAccumulator(hour) for hour in range(24)]
        series: list[dict[str, Any]] = []
        total_attempts = total_successes = total_failures = 0
        total_rate_limited = total_region_blocked = total_timeouts = 0
        total_latency = max_latency = 0
        total_prompt = total_completion = total_tokens = usage_samples = 0
        total_cost = 0.0
        total_histogram = [0] * 10
        observed_hours = 0
        peak_hour_start: datetime | None = None
        peak_hourly_attempts = 0
        completed_before = current_hour - timedelta(hours=1)

        hour = start
        while hour <= current_hour:
            point = by_hour.get(hour)
            attempts = 0 if point is None else point.attempts
            successes = 0 if point is None else point.successes
            failures = 0 if point is None else point.failures
            rate_limited = 0 if point is None else point.rate_limited
            region_blocked = 0 if point is None else point.region_blocked
            timeouts = 0 if point is None else point.timeouts
            latency = 0 if point is None else point.total_latency_millis
            hour_max_latency = 0 if point is None else point.max_latency_millis
            prompt_tokens = 0 if point is None else point.prompt_tokens
            completion_tokens = 0 if point is None else point.completion_tokens
            tokens = 0 if point is None else point.total_tokens
            hour_usage_samples = 0 if point is None else point.usage_samples
            cost_usd = 0.0 if point is None else point.total_cost_usd
            histogram = list(point.histogram) if point is not None else [0] * 10
            series.append(
                {
                    "hourStart": _iso(hour),
                    "attempts": attempts,
                    "successRate": _rate(successes, attempts),
                    "rateLimitRate": _rate(rate_limited, attempts),
                    "averageLatencyMillis": _average(latency, attempts),
                    "promptTokens": prompt_tokens,
                    "completionTokens": completion_tokens,
                    "totalTokens": tokens,
                    "usageSamples": hour_usage_samples,
                    "costUsd": round8(cost_usd),
                    "latencyP50Millis": histogram_percentile(histogram, 50.0, hour_max_latency),
                    "latencyP90Millis": histogram_percentile(histogram, 90.0, hour_max_latency),
                    "latencyP95Millis": histogram_percentile(histogram, 95.0, hour_max_latency),
                    "latencyP99Millis": histogram_percentile(histogram, 99.0, hour_max_latency),
                }
            )
            if attempts > 0:
                observed_hours += 1
            if attempts > peak_hourly_attempts:
                peak_hourly_attempts = attempts
                peak_hour_start = hour
            total_attempts += attempts
            total_successes += successes
            total_failures += failures
            total_rate_limited += rate_limited
            total_region_blocked += region_blocked
            total_timeouts += timeouts
            total_latency += latency
            max_latency = max(max_latency, hour_max_latency)
            total_prompt += prompt_tokens
            total_completion += completion_tokens
            total_tokens += tokens
            usage_samples += hour_usage_samples
            total_cost += cost_usd
            for bucket_index in range(10):
                total_histogram[bucket_index] += histogram[bucket_index]
            if hour <= completed_before:
                accumulators[hour.hour].add(point)
            hour += timedelta(hours=1)

        profiles: list[dict[str, Any]] = []
        peak_hour_of_day: int | None = None
        peak_average = 0.0
        for accumulator in accumulators:
            profile = accumulator.to_profile(histogram_percentile)
            profiles.append(profile)
            if profile["totalAttempts"] > 0 and profile["averageAttempts"] > peak_average:
                peak_average = profile["averageAttempts"]
                peak_hour_of_day = profile["hourOfDay"]

        min_calibration_samples = max(
            2, int(self.settings.relay_capacity_hourly_forecast_calibration_min_samples)
        )
        max_z = max(Z_95, float(self.settings.relay_capacity_hourly_forecast_max_z))
        attempts_calibration = self._calibrate(
            "attempts",
            [acc.attempt_values for acc in accumulators],
            True,
            min_calibration_samples,
            max_z,
        )
        tokens_calibration = self._calibrate(
            "tokens",
            [acc.token_values for acc in accumulators],
            True,
            min_calibration_samples,
            max_z,
        )
        cost_calibration = self._calibrate(
            "cost",
            [acc.cost_values for acc in accumulators],
            False,
            min_calibration_samples,
            max_z,
        )
        calibrations = [
            attempts_calibration["report"],
            tokens_calibration["report"],
            cost_calibration["report"],
        ]

        hourly_forecast: list[dict[str, Any]] = []
        next_hour = current_hour + timedelta(hours=1)
        min_samples = max(1, int(self.settings.relay_traffic_min_samples))
        for offset in range(1, horizon_hours + 1):
            hour_start = next_hour + timedelta(hours=offset - 1)
            profile = profiles[hour_start.hour]
            samples = int(profile["sampleCount"])
            mean = float(profile["averageAttempts"])
            variance = max(float(profile["standardDeviation"]) ** 2, mean)
            margin = _interval_margin(attempts_calibration["z"], variance, samples)
            projected = _non_negative_ceil(mean)
            lower = _non_negative_floor(mean - margin)
            upper = _non_negative_ceil(max(mean + margin, projected))

            token_mean = float(profile["averageTokens"])
            token_variance = max(float(profile["standardDeviationTokens"]) ** 2, token_mean)
            token_margin = _interval_margin(tokens_calibration["z"], token_variance, samples)
            projected_tokens = _non_negative_ceil(token_mean)
            lower_tokens = _non_negative_floor(token_mean - token_margin)
            upper_tokens = _non_negative_ceil(max(token_mean + token_margin, projected_tokens))

            cost_mean = float(profile["averageCostUsd"])
            cost_variance = float(profile["standardDeviationCostUsd"]) ** 2
            cost_margin = _interval_margin(cost_calibration["z"], cost_variance, samples)
            projected_cost = _non_negative_round8(cost_mean)
            lower_cost = _non_negative_round8(cost_mean - cost_margin)
            upper_cost = _non_negative_round8(max(cost_mean + cost_margin, projected_cost))
            hourly_forecast.append(
                {
                    "hourOffset": offset,
                    "hourStart": _iso(hour_start),
                    "hourOfDay": hour_start.hour,
                    "sampleCount": samples,
                    "projectedAttempts": projected,
                    "lowerAttempts": lower,
                    "upperAttempts": upper,
                    "standardDeviation": round4(float(profile["standardDeviation"])),
                    "confidence": _point_confidence(
                        samples, int(profile["totalAttempts"]), min_samples
                    ),
                    "projectedTokens": projected_tokens,
                    "lowerTokens": lower_tokens,
                    "upperTokens": upper_tokens,
                    "projectedCostUsd": projected_cost,
                    "lowerCostUsd": lower_cost,
                    "upperCostUsd": upper_cost,
                    "intervalMultiplier": attempts_calibration["multiplier"],
                    "intervalMethod": attempts_calibration["method"],
                }
            )

        confidence = _report_confidence(total_attempts, observed_hours, days, min_samples)
        notes = [
            "based_on_hourly_aggregates_with_time_of_day_profile",
            "confidence_interval_is_approximate_normal_95_percent_prediction",
            "interval_calibrated_from_leave_one_out_historical_residuals",
            "variance_floored_at_poisson_mean_for_sparse_counts",
            "current_partial_hour_excluded_from_time_of_day_profile",
            "token_and_cost_forecast_from_hourly_usage",
            "cost_is_estimated_from_model_pricing_at_recording_time",
            "latency_percentiles_approximated_from_fixed_histogram_buckets",
        ]
        if attempts_calibration["calibrated"]:
            notes.append("forecast_interval_empirical_calibration_applied")
        else:
            notes.append("insufficient_residual_samples_for_interval_calibration")
        if usage_samples < total_attempts:
            notes.append("token_usage_samples_missing_or_partial")
        if observed_hours < 24:
            notes.append("short_hourly_history_low_confidence")
        if days < 2:
            notes.append("single_day_history_cannot_build_multi_day_time_of_day_profile")
        if not hourly_points:
            notes.append("hourly_data_unavailable")

        return {
            "generatedAt": _iso(now),
            "historyDays": days,
            "horizonHours": horizon_hours,
            "confidence": confidence,
            "totalAttempts": total_attempts,
            "totalSuccesses": total_successes,
            "totalFailures": total_failures,
            "totalRateLimited": total_rate_limited,
            "totalRegionBlocked": total_region_blocked,
            "totalTimeouts": total_timeouts,
            "successRate": _rate(total_successes, total_attempts),
            "failureRate": _rate(total_failures, total_attempts),
            "rateLimitRate": _rate(total_rate_limited, total_attempts),
            "averageLatencyMillis": _average(total_latency, total_attempts),
            "observedHours": observed_hours,
            "peakHourStart": _iso(peak_hour_start) if peak_hourly_attempts > 0 else None,
            "peakHourlyAttempts": peak_hourly_attempts,
            "peakHourOfDay": peak_hour_of_day,
            "hourlySeries": series,
            "timeOfDayProfile": profiles,
            "hourlyForecast": hourly_forecast,
            "notes": notes,
            "totalPromptTokens": total_prompt,
            "totalCompletionTokens": total_completion,
            "totalTokens": total_tokens,
            "usageSamples": usage_samples,
            "totalCostUsd": round8(total_cost),
            "averageCostPerRequestUsd": 0.0
            if total_attempts <= 0
            else round8(total_cost / total_attempts),
            "tokenCoverageRate": _rate(usage_samples, total_attempts),
            "latencyP50Millis": histogram_percentile(total_histogram, 50.0, max_latency),
            "latencyP90Millis": histogram_percentile(total_histogram, 90.0, max_latency),
            "latencyP95Millis": histogram_percentile(total_histogram, 95.0, max_latency),
            "latencyP99Millis": histogram_percentile(total_histogram, 99.0, max_latency),
            "intervalCalibrations": calibrations,
        }

    def _calibrate(
        self,
        metric: str,
        groups: list[list[float]],
        poisson_floor: bool,
        min_residual_samples: int,
        max_z: float,
    ) -> dict[str, Any]:
        residuals: list[float] = []
        historical_hours = 0
        for values in groups:
            n = len(values)
            if n == 0:
                continue
            total = 0.0
            sum_squares = 0.0
            for value in values:
                total += value
                sum_squares += value * value
            if total <= 0.0:
                continue
            historical_hours += n
            if n < 2:
                continue
            mean = total / n
            group_variance = 0.0 if n <= 1 else max(0.0, (sum_squares - n * mean * mean) / (n - 1))
            for value in values:
                loo_mean = (total - value) / (n - 1)
                if n >= 3:
                    without = sum_squares - value * value
                    loo_variance = max(0.0, (without - (n - 1) * loo_mean * loo_mean) / (n - 2))
                else:
                    loo_variance = group_variance
                if poisson_floor:
                    loo_variance = max(loo_variance, max(0.0, loo_mean))
                scale = math.sqrt(loo_variance * (1.0 + 1.0 / (n - 1)))
                if scale <= 1.0e-12:
                    residual = 0.0 if abs(value - loo_mean) <= 1.0e-12 else max_z
                else:
                    residual = abs(value - loo_mean) / scale
                residuals.append(residual)
        if len(residuals) < min_residual_samples:
            return {
                "z": Z_95,
                "multiplier": 1.0,
                "method": "normal_95_default_insufficient_residuals",
                "calibrated": False,
                "report": {
                    "metric": metric,
                    "method": "normal_95_default_insufficient_residuals",
                    "targetCoverage": TARGET_COVERAGE,
                    "defaultZ": Z_95,
                    "calibratedZ": round4(Z_95),
                    "intervalMultiplier": 1.0,
                    "historicalHours": historical_hours,
                    "residualSamples": len(residuals),
                    "calibrated": False,
                    "widened": False,
                    "note": "insufficient_loo_residual_samples_using_default_normal_interval",
                },
            }
        residuals.sort()
        index = max(0, min(len(residuals) - 1, math.ceil(TARGET_COVERAGE * len(residuals)) - 1))
        empirical_z = residuals[index]
        calibrated_z = min(max_z, max(Z_95, empirical_z))
        widened = calibrated_z > Z_95 + 1.0e-9
        note = (
            "empirical_dispersion_widened_interval"
            if widened
            else "empirical_residuals_in_standard_normal_range"
        )
        return {
            "z": calibrated_z,
            "multiplier": calibrated_z / Z_95,
            "method": "empirical_loo_residual_q95",
            "calibrated": True,
            "report": {
                "metric": metric,
                "method": "empirical_loo_residual_q95",
                "targetCoverage": TARGET_COVERAGE,
                "defaultZ": Z_95,
                "calibratedZ": round4(calibrated_z),
                "intervalMultiplier": round4(calibrated_z / Z_95),
                "historicalHours": historical_hours,
                "residualSamples": len(residuals),
                "calibrated": True,
                "widened": widened,
                "note": note,
            },
        }


def _interval_margin(z: float, variance: float, samples: int) -> float:
    if samples <= 0 or variance <= 0.0:
        return 0.0
    return z * math.sqrt(variance * (1.0 + 1.0 / samples))


def _report_confidence(
    total_attempts: int, observed_hours: int, days: int, min_samples: int
) -> str:
    high_required = min(72, max(12, days * 12))
    if total_attempts < min_samples or observed_hours < 12:
        return "low"
    if total_attempts >= min_samples * 10 and observed_hours >= high_required:
        return "high"
    return "medium"


def _point_confidence(samples: int, total_attempts: int, min_samples: int) -> str:
    if samples < 2:
        return "low"
    if samples < 5 or total_attempts < min_samples:
        return "medium"
    return "high"


class _HourAccumulator:
    def __init__(self, hour_of_day: int) -> None:
        self.hour_of_day = hour_of_day
        self.samples = 0
        self.attempts = 0
        self.successes = 0
        self.failures = 0
        self.rate_limited = 0
        self.total_latency = 0
        self.max_latency = 0
        self.total_prompt = 0
        self.total_completion = 0
        self.total_tokens = 0
        self.usage_samples = 0
        self.sum_attempts = 0.0
        self.sum_squares_attempts = 0.0
        self.sum_tokens = 0.0
        self.sum_squares_tokens = 0.0
        self.sum_cost = 0.0
        self.sum_squares_cost = 0.0
        self.histogram = [0] * 10
        self.attempt_values: list[float] = []
        self.token_values: list[float] = []
        self.cost_values: list[float] = []

    def add(self, point: HourlyTrafficPoint | None) -> None:
        hour_attempts = 0 if point is None else point.attempts
        hour_successes = 0 if point is None else point.successes
        hour_failures = 0 if point is None else point.failures
        hour_rate_limited = 0 if point is None else point.rate_limited
        hour_latency = 0 if point is None else point.total_latency_millis
        hour_max_latency = 0 if point is None else point.max_latency_millis
        hour_prompt = 0 if point is None else point.prompt_tokens
        hour_completion = 0 if point is None else point.completion_tokens
        hour_tokens = 0 if point is None else point.total_tokens
        hour_usage_samples = 0 if point is None else point.usage_samples
        hour_cost = 0.0 if point is None else point.total_cost_usd
        hour_histogram = [0] * 10 if point is None else list(point.histogram)

        self.samples += 1
        self.attempts += hour_attempts
        self.successes += hour_successes
        self.failures += hour_failures
        self.rate_limited += hour_rate_limited
        self.total_latency += hour_latency
        self.max_latency = max(self.max_latency, hour_max_latency)
        self.total_prompt += hour_prompt
        self.total_completion += hour_completion
        self.total_tokens += hour_tokens
        self.usage_samples += hour_usage_samples
        self.sum_attempts += hour_attempts
        self.sum_squares_attempts += float(hour_attempts) * hour_attempts
        self.sum_tokens += hour_tokens
        self.sum_squares_tokens += float(hour_tokens) * hour_tokens
        self.sum_cost += hour_cost
        self.sum_squares_cost += hour_cost * hour_cost
        self.histogram = [a + b for a, b in zip(self.histogram, hour_histogram, strict=False)]
        self.attempt_values.append(float(hour_attempts))
        self.token_values.append(float(hour_tokens))
        self.cost_values.append(hour_cost)

    def to_profile(self, percentile_func: Any) -> dict[str, Any]:
        samples = self.samples
        average = 0.0 if samples == 0 else self.sum_attempts / samples
        variance = (
            0.0
            if samples <= 1
            else max(0.0, (self.sum_squares_attempts - samples * average * average) / (samples - 1))
        )
        average_tokens = 0.0 if samples == 0 else self.sum_tokens / samples
        token_variance = (
            0.0
            if samples <= 1
            else max(
                0.0,
                (self.sum_squares_tokens - samples * average_tokens * average_tokens)
                / (samples - 1),
            )
        )
        average_cost = 0.0 if samples == 0 else self.sum_cost / samples
        cost_variance = (
            0.0
            if samples <= 1
            else max(
                0.0, (self.sum_squares_cost - samples * average_cost * average_cost) / (samples - 1)
            )
        )
        return {
            "hourOfDay": self.hour_of_day,
            "sampleCount": samples,
            "totalAttempts": self.attempts,
            "averageAttempts": round4(average),
            "standardDeviation": round4(math.sqrt(variance)),
            "successRate": 0.0 if self.attempts == 0 else round4(self.successes / self.attempts),
            "rateLimitRate": 0.0
            if self.attempts == 0
            else round4(self.rate_limited / self.attempts),
            "averageLatencyMillis": 0.0
            if self.attempts == 0
            else round4(self.total_latency / self.attempts),
            "totalPromptTokens": self.total_prompt,
            "totalCompletionTokens": self.total_completion,
            "totalTokens": self.total_tokens,
            "usageSamples": self.usage_samples,
            "averageTokens": round4(average_tokens),
            "standardDeviationTokens": round4(math.sqrt(token_variance)),
            "totalCostUsd": round8(self.sum_cost),
            "averageCostUsd": round8(average_cost),
            "standardDeviationCostUsd": round8(math.sqrt(cost_variance)),
            "tokenCoverageRate": 0.0
            if self.attempts == 0
            else round4(self.usage_samples / self.attempts),
            "latencyP50Millis": percentile_func(self.histogram, 50.0, self.max_latency),
            "latencyP90Millis": percentile_func(self.histogram, 90.0, self.max_latency),
            "latencyP95Millis": percentile_func(self.histogram, 95.0, self.max_latency),
            "latencyP99Millis": percentile_func(self.histogram, 99.0, self.max_latency),
        }
