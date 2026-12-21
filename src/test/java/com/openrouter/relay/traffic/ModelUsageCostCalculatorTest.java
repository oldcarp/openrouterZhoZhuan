package com.openrouter.relay.traffic;

import com.openrouter.relay.model.ModelInfo;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ModelUsageCostCalculatorTest {

    @Test
    void normalizesTokensAndEstimatesCostFromModelPricing() {
        ModelInfo model = ModelInfo.builder().inputCost(0.001D).outputCost(0.002D).build();

        assertThat(ModelUsageCostCalculator.normalizedTokens(null)).isZero();
        assertThat(ModelUsageCostCalculator.normalizedTokens(-5)).isZero();
        assertThat(ModelUsageCostCalculator.totalTokens(100L, 50L, 0L)).isEqualTo(150L);
        assertThat(ModelUsageCostCalculator.totalTokens(100L, 50L, 151L)).isEqualTo(151L);
        assertThat(ModelUsageCostCalculator.hasUsage(0L, 0L, 0L)).isFalse();
        assertThat(ModelUsageCostCalculator.estimatedCostUsd(model, 100L, 50L))
                .isEqualTo(0.2D);
    }

    @Test
    void treatsMissingOrInvalidPricingAsZero() {
        ModelInfo model = ModelInfo.builder().inputCost(-1.0D).outputCost(Double.NaN).build();

        assertThat(ModelUsageCostCalculator.estimatedCostUsd(model, 100L, 50L)).isZero();
        assertThat(ModelUsageCostCalculator.estimatedCostUsd((ModelInfo) null, 10L, 10L)).isZero();
    }
}
