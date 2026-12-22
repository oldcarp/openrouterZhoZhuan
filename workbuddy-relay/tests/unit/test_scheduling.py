from __future__ import annotations

from app.models.service import model_priority_tier, parse_openrouter_model
from app.scheduling import REQUEST_TOOL_CALL, SchedulingContext, rule_score


def test_model_priority_tiers_prefer_shell_compatible_models() -> None:
    assert model_priority_tier("recursive/flint-v1.1:free") == "0"
    assert model_priority_tier("~recursive/flint-latest:free") == "0"
    assert model_priority_tier("z-ai/glm-5.3:free") == "0"
    assert model_priority_tier("nvidia/nemotron-3.5-lightning:free") == "20"
    assert model_priority_tier("nvidia/nemotron-3-ultra-550b-a55b:free") == "20"
    assert model_priority_tier("liquid/lfm-3-1.7b:free") == "99"
    parsed = parse_openrouter_model(
        {
            "id": "recursive/flint-v1.1:free",
            "name": "Flint",
            "context_length": 262_144,
            "architecture": {"input_modalities": ["text"]},
            "supported_parameters": ["tools", "reasoning", "max_tokens"],
            "pricing": {"prompt": "0", "completion": "0"},
        }
    )
    assert parsed["priority"] == "0"
    assert parsed["tools"] is True and parsed["reasoning"] is True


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
