package com.openrouter.relay.model;

/**
 * 免费模型档位。以 DeepSeek 为性能基准进行相对分档。
 */
public enum ModelTier {
    /** 主流高性能档（文本能力对标 DeepSeek 基准） */
    HIGH,
    /** 低档（视觉翻译/备选调度档） */
    LOW
}