from __future__ import annotations

import re
from collections import Counter

TAIL_CHARS = 4096
MAX_PERIOD = 256
_SENTENCE_SPLIT = re.compile(r"[。.!?！？\n]+")


def _required_chars(period: int) -> int:
    if period <= 4:
        return 600
    if period <= 16:
        return 900
    if period <= 64:
        return 1500
    return 2400


def _has_exact_period(tail: str) -> bool:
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


def _has_sentence_loop(tail: str) -> bool:
    """检测变体复读：同一句/短语在尾部反复出现（如“好的。我输出…我结束。”）。"""
    sample = tail[-3000:]
    if len(sample) < 120:
        return False
    parts = [
        re.sub(r"\s+", " ", item).strip().lower()
        for item in _SENTENCE_SPLIT.split(sample)
    ]
    parts = [item for item in parts if len(item) >= 2]
    if len(parts) < 4:
        return False
    counts = Counter(parts)
    total_chars = sum(len(item) for item in parts) or 1
    repeated_chars = sum(len(item) * count for item, count in counts.items() if count >= 3)
    repeated_sentences = sum(1 for count in counts.values() if count >= 3)
    max_frequency = max(counts.values())
    ratio = repeated_chars / total_chars
    if max_frequency >= 6:
        return True
    if max_frequency >= 4 and ratio >= 0.15:
        return True
    return len(sample) >= 300 and repeated_sentences >= 2 and ratio >= 0.10


def is_degenerate_repetition(text: str) -> bool:
    """判断文本尾部是否出现明显的退化重复（严格周期或变体复读）。"""
    if not text:
        return False
    tail = text[-TAIL_CHARS:]
    if _has_sentence_loop(tail):
        return True
    return _has_exact_period(tail)
