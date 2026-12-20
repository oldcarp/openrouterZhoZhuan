package com.openrouter.relay.scheduler.fallback;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SwitchRecorderTest {

    @Test
    void persistsSwitchAndReturnsLatestRecord() {
        SwitchRecordRepository repository = mock(SwitchRecordRepository.class);
        when(repository.save(any(SwitchRecordEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(repository.findAllByOrderBySwitchTimeDesc(any())).thenReturn(new PageImpl<>(List.of()));
        SwitchRecorder recorder = new SwitchRecorder(repository);

        recorder.record("session-1", "model-a", "model-b", "upstream_failure");

        List<SwitchRecord> records = recorder.records();
        assertThat(records).hasSize(1);
        assertThat(records.get(0).sessionId()).isEqualTo("session-1");
        assertThat(records.get(0).fromModel()).isEqualTo("model-a");
        assertThat(records.get(0).toModel()).isEqualTo("model-b");
        assertThat(records.get(0).reason()).isEqualTo("upstream_failure");
        assertThat(records.get(0).status()).isEqualTo("success");
        assertThat(records.get(0).time()).isBetween(LocalDateTime.now().minusSeconds(5), LocalDateTime.now().plusSeconds(5));
    }

    @Test
    void persistsDetailedCallerErrorAndBackoffMetadata() {
        SwitchRecordRepository repository = mock(SwitchRecordRepository.class);
        when(repository.save(any(SwitchRecordEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(repository.findAllByOrderBySwitchTimeDesc(any())).thenReturn(new PageImpl<>(List.of()));
        SwitchRecorder recorder = new SwitchRecorder(repository);
        LocalDateTime time = LocalDateTime.now().minusSeconds(1);

        recorder.record(new SwitchRecord(null, time, "session-2", "model-a", "model-b",
                "rate_limit", "success", "user-1", "key-1", 429, "rate_limited",
                "upstream rate limited", 1500L, 2));

        SwitchRecord record = recorder.records().get(0);
        assertThat(record.sessionId()).isEqualTo("session-2");
        assertThat(record.reason()).isEqualTo("rate_limit");
        assertThat(record.userId()).isEqualTo("user-1");
        assertThat(record.apiKeyId()).isEqualTo("key-1");
        assertThat(record.upstreamStatus()).isEqualTo(429);
        assertThat(record.errorType()).isEqualTo("rate_limited");
        assertThat(record.errorMessage()).isEqualTo("upstream rate limited");
        assertThat(record.backoffMillis()).isEqualTo(1500L);
        assertThat(record.retryCount()).isEqualTo(2);

        ArgumentCaptor<SwitchRecordEntity> captor = ArgumentCaptor.forClass(SwitchRecordEntity.class);
        verify(repository).save(captor.capture());
        SwitchRecordEntity entity = captor.getValue();
        assertThat(entity.getUserId()).isEqualTo("user-1");
        assertThat(entity.getApiKeyId()).isEqualTo("key-1");
        assertThat(entity.getUpstreamStatus()).isEqualTo(429);
        assertThat(entity.getErrorType()).isEqualTo("rate_limited");
        assertThat(entity.getErrorMessage()).isEqualTo("upstream rate limited");
        assertThat(entity.getBackoffMillis()).isEqualTo(1500L);
        assertThat(entity.getRetryCount()).isEqualTo(2L);
    }

    @Test
    void recordsWithoutRepositoryForLightweightTests() {
        SwitchRecorder recorder = new SwitchRecorder(null);

        recorder.record("session-3", "model-a", "model-b", "timeout");

        assertThat(recorder.records()).singleElement()
                .satisfies(record -> assertThat(record.reason()).isEqualTo("timeout"));
    }
}