package com.openrouter.relay.scheduler.strategy;

import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.quota.ledger.PerApiKeyQuotaLedger;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class QuotaHealthSchedulerStrategyScoringTest {

    private final PerApiKeyQuotaLedger quotaLedger = new PerApiKeyQuotaLedger();
    private final QuotaHealthSchedulerStrategy strategy = new QuotaHealthSchedulerStrategy();

    @Test
    void prefersKnownZeroCostModelWhenOtherSignalsAreEqual() {
        ModelInfo free = model("free", 2_000L, 0.0D, 0.0D, true);
        ModelInfo expensive = model("expensive", 2_000L, 0.000005D, 0.000005D, true);

        ModelInfo chosen = strategy.choose(List.of(expensive, free), quotaLedger, "key-1",
                context(RequestType.STANDARD, 1_000));

        assertThat(chosen.getId()).isEqualTo("free");
    }

    @Test
    void prefersCloserSufficientContextOverOversizedModel() {
        ModelInfo close = model("close", 1_200L, 0.0D, 0.0D, true);
        ModelInfo oversized = model("oversized", 100_000L, 0.0D, 0.0D, true);

        ModelInfo chosen = strategy.choose(List.of(oversized, close), quotaLedger, "key-1",
                context(RequestType.STANDARD, 1_000));

        assertThat(chosen.getId()).isEqualTo("close");
    }

    @Test
    void prefersToolCapableModelForToolRequest() {
        ModelInfo noTools = model("no-tools", 2_000L, 0.0D, 0.0D, false);
        ModelInfo tools = model("tools", 2_000L, 0.0D, 0.0D, true);

        ModelInfo chosen = strategy.choose(List.of(noTools, tools), quotaLedger, "key-1",
                context(RequestType.TOOL_CALL, 1_000));

        assertThat(chosen.getId()).isEqualTo("tools");
    }

    @Test
    void supportsReplacingScoringRules() {
        ModelScoringRule preferSecond = new ModelScoringRule() {
            @Override
            public String name() {
                return "custom";
            }

            @Override
            public double weight() {
                return 100.0D;
            }

            @Override
            public double score(ModelInfo model, SchedulingContext context, int usedToday) {
                return "second".equals(model.getId()) ? 0.0D : 1.0D;
            }
        };
        QuotaHealthSchedulerStrategy custom = new QuotaHealthSchedulerStrategy(List.of(preferSecond));
        ModelInfo first = model("first", 2_000L, 0.0D, 0.0D, true);
        ModelInfo second = model("second", 2_000L, 0.0D, 0.0D, true);

        ModelInfo chosen = custom.choose(List.of(first, second), quotaLedger, "key-1",
                context(RequestType.STANDARD, 1_000));

        assertThat(chosen.getId()).isEqualTo("second");
        assertThat(custom.scoringRules()).containsExactly(preferSecond);
    }

    private SchedulingContext context(RequestType type, int requiredContext) {
        return new SchedulingContext("text", "key-1", 100, 0, 1.0D, requiredContext, type);
    }

    private ModelInfo model(String id, long context, double inputCost, double outputCost, boolean tools) {
        return ModelInfo.builder()
                .id(id)
                .healthScore(100.0D)
                .priority("0")
                .contextLength(context)
                .inputCost(inputCost)
                .outputCost(outputCost)
                .tools(tools)
                .build();
    }
}