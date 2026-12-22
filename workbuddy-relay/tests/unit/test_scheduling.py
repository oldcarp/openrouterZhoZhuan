from __future__ import annotations

from app.scheduling import REQUEST_TOOL_CALL, SchedulingContext, rule_score


def test_context_fit_does_not_penalize_sufficiently_large_context() -> None:
    context = SchedulingContext(
        pool="text",
        api_key_id="preview",
        token_estimate=120_000,
        required_priority=99,
        request_weight=1.0,
        required_context_tokens=120_000,
        request_type=REQUEST_TOOL_CALL,
    )
    small_but_fits = {"context_length": 262_144}
    large = {"context_length": 1_000_000}
    assert rule_score("context_fit", small_but_fits, context, 0) == 0.0
    assert rule_score("context_fit", large, context, 0) == 0.0
    too_small = {"context_length": 100_000}
    assert rule_score("context_fit", too_small, context, 0) > 0.5
    unknown = {"context_length": None}
    assert rule_score("context_fit", unknown, context, 0) == 1.0
