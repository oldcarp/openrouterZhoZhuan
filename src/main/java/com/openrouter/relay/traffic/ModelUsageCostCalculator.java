package com.openrouter.relay.traffic;

import com.openrouter.relay.model.ModelInfo;

public final class ModelUsageCostCalculator {

    private ModelUsageCostCalculator() {
    }

    public static long normalizedTokens(Integer value) {
        return value == null ? 0L : Math.max(0L, value);
    }

    public static long totalTokens(long promptTokens, long completionTokens, long totalTokens) {
        if (totalTokens > 0L) {
            return totalTokens;
        }
        return Math.max(0L, promptTokens) + Math.max(0L, completionTokens);
    }

    public static boolean hasUsage(long promptTokens, long completionTokens, long totalTokens) {
        return promptTokens > 0L || completionTokens > 0L || totalTokens > 0L;
    }

    public static double estimatedCostUsd(ModelInfo model,
                                          long promptTokens,
                                          long completionTokens) {
        if (model == null) {
            return 0.0D;
        }
        return estimatedCostUsd(model.getInputCost(), model.getOutputCost(),
                promptTokens, completionTokens);
    }

    public static double estimatedCostUsd(Double inputCostPerToken,
                                          Double outputCostPerToken,
                                          long promptTokens,
                                          long completionTokens) {
        double input = safeCost(inputCostPerToken);
        double output = safeCost(outputCostPerToken);
        double cost = Math.max(0L, promptTokens) * input
                + Math.max(0L, completionTokens) * output;
        return Double.isFinite(cost) ? Math.max(0.0D, cost) : 0.0D;
    }

    private static double safeCost(Double value) {
        if (value == null || !Double.isFinite(value) || value < 0.0D) {
            return 0.0D;
        }
        return value;
    }
}