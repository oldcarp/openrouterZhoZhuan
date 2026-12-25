from __future__ import annotations

TAIL_CHARS = 4096
MAX_PERIOD = 256


def _required_chars(period: int) -> int:
    if period <= 4:
        return 600
    if period <= 16:
        return 900
    if period <= 64:
        return 1500
    return 2400


def is_degenerate_repetition(text: str) -> bool:
    """判断文本尾部是否出现明显的退化重复（如模型循环输出同一 token/短语）。"""
    if not text:
        return False
    tail = text[-TAIL_CHARS:]
    size = len(tail)
    if size < 600:
        return False
    for period in range(1, MAX_PERIOD + 1):
        required = _required_chars(period)
        if required < period * 4 or size < required:
            continue
        segment = tail[-required:]
        if segment[period:] == segment[:-period]:
            return True
    return False
