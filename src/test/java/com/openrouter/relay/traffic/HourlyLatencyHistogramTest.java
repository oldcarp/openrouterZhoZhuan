package com.openrouter.relay.traffic;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HourlyLatencyHistogramTest {

    @Test
    void mapsLatencyIntoFixedHistogramBucketsAndMergesCounts() {
        HourlyLatencyHistogram histogram = HourlyLatencyHistogram.fromLatency(100L)
                .plus(HourlyLatencyHistogram.fromLatency(101L))
                .plus(HourlyLatencyHistogram.fromLatency(60_001L));

        assertThat(histogram.sampleCount()).isEqualTo(3L);
        assertThat(histogram.le100()).isEqualTo(1L);
        assertThat(histogram.le250()).isEqualTo(1L);
        assertThat(histogram.gt60000()).isEqualTo(1L);
    }

    @Test
    void approximatesConfiguredPercentilesFromCumulativeBuckets() {
        HourlyLatencyHistogram histogram = new HourlyLatencyHistogram(
                6, 0, 2, 0, 1, 0, 0, 0, 0, 1);

        assertThat(histogram.percentile(50.0D, 5_000L)).isEqualTo(100L);
        assertThat(histogram.percentile(90.0D, 5_000L)).isEqualTo(2_000L);
        assertThat(histogram.percentile(99.0D, 90_000L)).isEqualTo(90_000L);
        assertThat(HourlyLatencyHistogram.EMPTY.percentile(95.0D, 1_000L)).isZero();
    }
}
