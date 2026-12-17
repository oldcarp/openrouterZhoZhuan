package com.openrouter.relay.model;

import java.util.Comparator;
import java.util.List;

/**
 * 以 DeepSeek 为性能基准，对每日收集到的免费模型进行档位划分。
 *
 * <p>分档规则：
 * <ul>
 *   <li>视觉模型（input_modalities 含 text 且至少含一个非文本模态）归入 LOW 视觉翻译档，不参与性能比较。</li>
 *   <li>纯文本模型与 DeepSeek 基准集合中优先级最高的基准比较：priority 数值越小性能越强，
 *       模型 priority 数值小于等于基准即归 HIGH，否则归 LOW。</li>
 *   <li>基准集合为空时，纯文本模型按 priority 数值小于等于 1 归 HIGH，其余归 LOW。</li>
 * </ul>
 * 视觉能力判定仅依赖 architecture.input_modalities，不硬编码模型 id 或名称。
 */
public final class TierAssigner {

    /** DeepSeek 基准缺失时，作为高性能分档依据的默认 priority 阈值。 */
    public static final int DEFAULT_HIGH_PRIORITY_THRESHOLD = 1;

    private TierAssigner() {
    }

    public static ModelTier assign(ModelInfo model, List<ModelInfo> referenceBenchmarks) {
        if (isVision(model)) {
            return ModelTier.LOW;
        }
        ModelInfo benchmark = pickBenchmark(referenceBenchmarks);
        if (benchmark == null) {
            return parsePriority(model) <= DEFAULT_HIGH_PRIORITY_THRESHOLD
                    ? ModelTier.HIGH
                    : ModelTier.LOW;
        }
        return parsePriority(model) <= parsePriority(benchmark)
                ? ModelTier.HIGH
                : ModelTier.LOW;
    }

    /** 视觉能力判定：input_modalities 含 text 且至少含一个非文本模态。 */
    public static boolean isVision(ModelInfo model) {
        List<String> modalities = model.getInputModalities();
        if (modalities == null || !modalities.contains("text")) {
            return false;
        }
        return modalities.stream().anyMatch(item -> !item.equals("text"));
    }

    private static ModelInfo pickBenchmark(List<ModelInfo> benchmarks) {
        if (benchmarks == null || benchmarks.isEmpty()) {
            return null;
        }
        return benchmarks.stream()
                .filter(model -> model != null)
                .min(Comparator.comparingInt(TierAssigner::parsePriority))
                .orElse(null);
    }

    private static int parsePriority(ModelInfo model) {
        try {
            return Integer.parseInt(model.getPriority() == null ? "99" : model.getPriority());
        } catch (NumberFormatException exception) {
            return 99;
        }
    }
}