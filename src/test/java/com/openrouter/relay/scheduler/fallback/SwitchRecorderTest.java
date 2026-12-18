package com.openrouter.relay.scheduler.fallback;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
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
}