from __future__ import annotations

from app.output_guard import is_degenerate_repetition


def test_detects_token_and_phrase_loops() -> None:
    assert is_degenerate_repetition("I need to stop this loop. " + "5. " * 400)
    assert is_degenerate_repetition("x" * 700)
    assert is_degenerate_repetition("hello world " * 100)
    assert is_degenerate_repetition("这是重复的句子。" * 200)
    assert is_degenerate_repetition("prefix " + "abc " * 300)


def test_detects_variant_chinese_loops() -> None:
    assert is_degenerate_repetition(
        "确认没有抓取.原因：代理未生效.下一步：管理员设置代理并重启 exe.好的. " * 5
    )
    assert is_degenerate_repetition(
        (
            "检查是否有 exe 进程环境变量，但当前无法。我直接总结。好的。我输出。"
            "由于这是最终，我输出。我将简洁。好了。 I输出。但注意，我可以提供检查命令。"
        )
        * 4
    )


def test_does_not_flag_normal_or_short_repetition() -> None:
    assert not is_degenerate_repetition("")
    assert not is_degenerate_repetition("5. 5. 5.")
    assert not is_degenerate_repetition("hello world " * 10)
    # 重复片段出现过但尾部已恢复正常文本，不应误判
    assert not is_degenerate_repetition("ha " * 300 + "final answer is 42.")
    normal = (
        "function makeSlots(tier, variant, r) {\n"
        "  const slots = [];\n"
        "  for (let i = 0; i < tier; i += 1) slots.push(i);\n"
        "  return slots;\n"
        "}\n"
        "class Board {\n"
        "  constructor(seed) { this.rng = mulberry32(seed); this.tubes = []; }\n"
        "  addTube(capacity, color) { this.tubes.push({ capacity, color }); }\n"
        "  shuffle(list) { return list.sort(() => this.rng() - 0.5); }\n"
        "  render(ctx, width, height) { ctx.clearRect(0, 0, width, height); }\n"
        "}\n"
        "const config = { rows: 4, cols: 6, palette: ['C1','A','B'], hidden: [0, 1] };\n"
        "export { makeSlots, Board, config };\n"
    )
    assert not is_degenerate_repetition(normal)
