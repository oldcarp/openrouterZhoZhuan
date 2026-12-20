package com.openrouter.relay.scheduler.fallback;

import com.openrouter.relay.exception.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

class SwitchFailureClassifierTest {

    @Test
    void classifiesRateLimitRegionTimeoutAndGenericFailures() {
        assertThat(SwitchFailureClassifier.reason(ApiException.rateLimited("limited")))
                .isEqualTo("rate_limit");
        assertThat(SwitchFailureClassifier.reason(
                new ApiException(HttpStatus.FORBIDDEN, "region_blocked", "模型区域限制")))
                .isEqualTo("region_blocked");
        assertThat(SwitchFailureClassifier.reason(ApiException.upstream("上游处理超时")))
                .isEqualTo("timeout");
        assertThat(SwitchFailureClassifier.reason(ApiException.upstream("connection reset")))
                .isEqualTo("upstream_failure");
        assertThat(SwitchFailureClassifier.reason(null)).isEqualTo("upstream_failure");
    }

    @Test
    void truncatesAndNormalizesErrorMessage() {
        ApiException exception = ApiException.upstream("line one\n line two " + "x".repeat(600));

        String message = SwitchFailureClassifier.errorMessage(exception);

        assertThat(message).startsWith("line one line two").hasSize(500).doesNotContain("\n");
        assertThat(SwitchFailureClassifier.errorType(exception)).isEqualTo("upstream_error");
        assertThat(SwitchFailureClassifier.upstreamStatus(exception)).isEqualTo(502);
        assertThat(SwitchFailureClassifier.upstreamStatus(new ApiException(
                HttpStatus.BAD_GATEWAY, "upstream_error", "timeout", 0L, 504))).isEqualTo(504);
    }
}