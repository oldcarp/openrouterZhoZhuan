package com.openrouter.relay.model;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TierAssignerTest {

    private static ModelInfo model(String id, String priority, List<String > inputModalities) {
        return ModelInfo.builder()
                .id(id)
                .priority(priority)
                .inputModalities(inputModalities)
                .build();
    }

    private static ModelInfo plainTextModel(String priority) {
        return model("plain", priority, List.of("text"));
    }

    private static ModelInfo visionModel(String priority) {
        return model("vision", priority, List.of("text", "image"));
    }

    @Test
    void assignsVisionModelToLowWithoutComparingBenchmark() {
        ModelTier tier = TierAssigner.assign(visionModel("10"), List.of(plainTextModel("1")));

        assertThat(tier).isEqualTo(ModelTier.LOW);
    }

    @Test
    void assignsVisionModelToLowEvenWhenBenchmarkPriorityIsHighest() {
        ModelTier tier = TierAssigner.assign(visionModel("1"), List.of(plainTextModel("99")));

        assertThat(tier).isEqualTo(ModelTier.LOW);
    }

    @Test
    void treatsMissingInputModalitiesAsPlainText() {
        ModelTier tier = TierAssigner.assign(plainTextModel("5"), List.of(plainTextModel("10")));

        assertThat(tier).isEqualTo(ModelTier.HIGH);
    }

    @Test
    void treatsNonTextOnlyInputModalitiesAsPlainText() {
        ModelTier tier = TierAssigner.assign(model("plain", "5", List.of("image")), List.of(plainTextModel("10")));

        assertThat(tier).isEqualTo(ModelTier.HIGH);
    }

    @Test
    void assignsPlainTextModelWithHigherPriorityThanHighestPriorityBenchmarkAsHigh() {
        ModelTier tier = TierAssigner.assign(
                plainTextModel("5"),
                List.of(plainTextModel("10"), plainTextModel("20")));

        assertThat(tier).isEqualTo(ModelTier.HIGH);
    }

    @Test
    void assignsPlainTextModelWeakerThanHighestPriorityBenchmarkAsLow() {
        ModelTier tier = TierAssigner.assign(
                plainTextModel("20"),
                List.of(plainTextModel("10"), plainTextModel("20")));

        assertThat(tier).isEqualTo(ModelTier.LOW);
    }

    @Test
    void comparesAgainstHighestPriorityReferenceBenchmarkNotLowest() {
        ModelTier tier = TierAssigner.assign(
                plainTextModel("15"),
                List.of(plainTextModel("10"), plainTextModel("20")));

        assertThat(tier).isEqualTo(ModelTier.LOW);
    }

    @Test
    void defaultsToHighTierWhenBenchmarksEmptyAndPriorityAtMostOne() {
        ModelTier tier = TierAssigner.assign(plainTextModel("1"), List.of());

        assertThat(tier).isEqualTo(ModelTier.HIGH);
    }

    @Test
    void defaultsToLowTierWhenBenchmarksEmptyAndPriorityAboveOne() {
        ModelTier tier = TierAssigner.assign(plainTextModel("2"), List.of());

        assertThat(tier).isEqualTo(ModelTier.LOW);
    }
}