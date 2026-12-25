from __future__ import annotations

from app.output_guard import is_degenerate_repetition


def test_detects_token_and_phrase_loops() -> None:
    assert is_degenerate_repetition("I need to stop this loop. " + "5. " * 400)
    assert is_degenerate_repetition("x" * 700)
    assert is_degenerate_repetition("hello world " * 100)
    assert is_degenerate_repetition("这是重复的句子。" * 200)
    assert is_degenerate_repetition("prefix " + "abc " * 300)


def test_does_not_flag_normal_or_short_repetition() -> None:
    assert not is_degenerate_repetition("")
    assert not is_degenerate_repetition("5. 5. 5.")
    assert not is_degenerate_repetition("hello world " * 10)
    # 重复片段出现过但尾部已恢复正常文本，不应误判
    assert not is_degenerate_repetition("ha " * 300 + "final answer is 42.")
    normal = (
        "function makeSlots(tier, variant, r) {\n"
        "  const slots = [];\n"
        "  for (let i = 0; i < tier; i += 1) { slots.push(i); }\n"
        "  return slots;\n"
        "}\n" * 6
    )
    assert not is_degenerate_repetition(normal)
