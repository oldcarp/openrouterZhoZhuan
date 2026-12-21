package com.openrouter.relay.traffic;

public record HourlyLatencyHistogram(
        long le100,
        long le250,
        long le500,
        long le1000,
        long le2000,
        long le5000,
        long le10000,
        long le30000,
        long le60000,
        long gt60000
) {
    public static final HourlyLatencyHistogram EMPTY =
            new HourlyLatencyHistogram(0, 0, 0, 0, 0, 0, 0, 0, 0, 0);

    public static HourlyLatencyHistogram fromLatency(long latencyMillis) {
        long safe = Math.max(0L, latencyMillis);
        if (safe <= 100L) {
            return new HourlyLatencyHistogram(1, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        if (safe <= 250L) {
            return new HourlyLatencyHistogram(0, 1, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        if (safe <= 500L) {
            return new HourlyLatencyHistogram(0, 0, 1, 0, 0, 0, 0, 0, 0, 0);
        }
        if (safe <= 1_000L) {
            return new HourlyLatencyHistogram(0, 0, 0, 1, 0, 0, 0, 0, 0, 0);
        }
        if (safe <= 2_000L) {
            return new HourlyLatencyHistogram(0, 0, 0, 0, 1, 0, 0, 0, 0, 0);
        }
        if (safe <= 5_000L) {
            return new HourlyLatencyHistogram(0, 0, 0, 0, 0, 1, 0, 0, 0, 0);
        }
        if (safe <= 10_000L) {
            return new HourlyLatencyHistogram(0, 0, 0, 0, 0, 0, 1, 0, 0, 0);
        }
        if (safe <= 30_000L) {
            return new HourlyLatencyHistogram(0, 0, 0, 0, 0, 0, 0, 1, 0, 0);
        }
        if (safe <= 60_000L) {
            return new HourlyLatencyHistogram(0, 0, 0, 0, 0, 0, 0, 0, 1, 0);
        }
        return new HourlyLatencyHistogram(0, 0, 0, 0, 0, 0, 0, 0, 0, 1);
    }

    public long sampleCount() {
        return le100 + le250 + le500 + le1000 + le2000 + le5000
                + le10000 + le30000 + le60000 + gt60000;
    }

    public HourlyLatencyHistogram plus(HourlyLatencyHistogram other) {
        if (other == null) {
            return this;
        }
        return new HourlyLatencyHistogram(
                le100 + other.le100,
                le250 + other.le250,
                le500 + other.le500,
                le1000 + other.le1000,
                le2000 + other.le2000,
                le5000 + other.le5000,
                le10000 + other.le10000,
                le30000 + other.le30000,
                le60000 + other.le60000,
                gt60000 + other.gt60000);
    }

    /**
     * 以固定桶上界近似分位值；最后一桶使用实际观测到的最大延迟作为上界。
     */
    public long percentile(double percentile, long fallbackMaxLatencyMillis) {
        long total = sampleCount();
        if (total <= 0L) {
            return 0L;
        }
        double clamped = Math.max(0.01D, Math.min(100.0D, percentile));
        long rank = Math.max(1L, (long) Math.ceil(clamped / 100.0D * total));
        long[] buckets = {le100, le250, le500, le1000, le2000, le5000,
                le10000, le30000, le60000, gt60000};
        long[] upperBounds = {100L, 250L, 500L, 1_000L, 2_000L, 5_000L,
                10_000L, 30_000L, 60_000L, Math.max(60_001L, fallbackMaxLatencyMillis)};
        long cumulative = 0L;
        for (int index = 0; index < buckets.length; index++) {
            cumulative += buckets[index];
            if (cumulative >= rank) {
                return upperBounds[index];
            }
        }
        return Math.max(60_000L, fallbackMaxLatencyMillis);
    }
}