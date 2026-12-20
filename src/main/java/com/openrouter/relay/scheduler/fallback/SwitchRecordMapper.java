package com.openrouter.relay.scheduler.fallback;

final class SwitchRecordMapper {

    private static final int REASON_LENGTH = 64;
    private static final int STATUS_LENGTH = 32;
    private static final int ERROR_TYPE_LENGTH = 64;
    private static final int ERROR_MESSAGE_LENGTH = 512;

    private SwitchRecordMapper() {
    }

    static SwitchRecord toRecord(SwitchRecordEntity entity) {
        return new SwitchRecord(
                entity.getId(),
                entity.getSwitchTime(),
                entity.getSessionId(),
                entity.getFromModel(),
                entity.getToModel(),
                entity.getReason(),
                valueOrDefault(entity.getStatus(), "success"),
                entity.getUserId(),
                entity.getApiKeyId(),
                entity.getUpstreamStatus(),
                entity.getErrorType(),
                entity.getErrorMessage(),
                entity.getBackoffMillis() == null ? 0L : entity.getBackoffMillis(),
                entity.getRetryCount() == null ? 0 : saturatingInt(entity.getRetryCount())
        );
    }

    static SwitchRecordEntity toEntity(SwitchRecord record) {
        SwitchRecordEntity entity = new SwitchRecordEntity();
        entity.setId(record.id());
        entity.setSwitchTime(record.time());
        entity.setSessionId(record.sessionId());
        entity.setFromModel(record.fromModel());
        entity.setToModel(record.toModel());
        entity.setReason(truncate(record.reason(), REASON_LENGTH));
        entity.setStatus(truncate(valueOrDefault(record.status(), "success"), STATUS_LENGTH));
        entity.setUserId(truncate(record.userId(), 64));
        entity.setApiKeyId(truncate(record.apiKeyId(), 64));
        entity.setUpstreamStatus(record.upstreamStatus());
        entity.setErrorType(truncate(record.errorType(), ERROR_TYPE_LENGTH));
        entity.setErrorMessage(truncate(record.errorMessage(), ERROR_MESSAGE_LENGTH));
        entity.setBackoffMillis(nonNegative(record.backoffMillis()));
        entity.setRetryCount((long) nonNegative(record.retryCount()));
        return entity;
    }

    private static String valueOrDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static long nonNegative(Long value) {
        return value == null ? 0L : Math.max(0L, value);
    }

    private static int nonNegative(Integer value) {
        return value == null ? 0 : Math.max(0, value);
    }

    private static int saturatingInt(long value) {
        return value > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) value;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }
}