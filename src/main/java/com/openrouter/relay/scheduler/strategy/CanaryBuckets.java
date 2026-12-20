package com.openrouter.relay.scheduler.strategy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/**
 * 以 API Key、模型池和请求类型作为稳定灰度键，将调用方映射到 0..9999 的分桶。
 * 同一组键在实例间得到相同结果，便于多实例下保持灰度一致性。
 */
public final class CanaryBuckets {

    public static final int BUCKET_COUNT = 10_000;

    private CanaryBuckets() {
    }

    public static int bucket(SchedulingContext context) {
        String apiKeyId = normalized(context == null ? null : context.apiKeyId(), "anonymous");
        String pool = normalized(context == null ? null : context.pool(), "unknown").toLowerCase(Locale.ROOT);
        String requestType = context == null || context.requestType() == null
                ? RequestType.STANDARD.name() : context.requestType().name();
        String source = "scheduling-rule-v1|" + apiKeyId + "|" + pool + "|" + requestType;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(source.getBytes(StandardCharsets.UTF_8));
            int value = ((digest[0] & 0xff) << 8) | (digest[1] & 0xff);
            return value % BUCKET_COUNT;
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    private static String normalized(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}