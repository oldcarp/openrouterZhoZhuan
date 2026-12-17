package com.openrouter.relay.quota.ledger;

import java.time.LocalDate;

public record QuotaState(
        String apiKeyId,
        String modelId,
        LocalDate date,
        int usedToday,
        int limitToday,
        int requestWindowUsed,
        int requestWindowLimit
) {
    public boolean quotaExhausted() {
        return limitToday > 0 && usedToday >= limitToday;
    }

    public boolean requestLimitReached() {
        return requestWindowLimit > 0 && requestWindowUsed >= requestWindowLimit;
    }
}
