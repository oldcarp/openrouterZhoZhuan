package com.openrouter.relay.adapter;

import com.openrouter.relay.calibration.CalibrationExperimentRecorder;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.Usage;
import com.openrouter.relay.scheduler.stream.StreamModelSwitchOrchestrator;
import com.openrouter.relay.traffic.ModelTrafficRecorder;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TrafficRecordingProviderAdapterTest {

    private final ProviderAdapter delegate = mock(ProviderAdapter.class);
    private final ModelTrafficRecorder recorder = mock(ModelTrafficRecorder.class);
    private final CalibrationExperimentRecorder experimentRecorder = mock(CalibrationExperimentRecorder.class);
    private final TrafficRecordingProviderAdapter adapter = new TrafficRecordingProviderAdapter(delegate, recorder);
    private final ModelInfo model = ModelInfo.builder().id("model-a").modality("text").build();
    private final ChatRequest request = ChatRequest.builder().build();

    @Test
    void recordsSuccessfulChatAttempt() {
        ChatResponse response = ChatResponse.builder().build();
        when(delegate.chat(model, request)).thenReturn(response);

        adapter.chat(model, request);

        verify(recorder).recordAttempt(eq("model-a"), eq(true), anyLong(), isNull(), isNull(),
                eq("text"), eq("STANDARD"));
    }

    @Test
    void recordsSuccessfulNonStreamingUsageAndEstimatedCost() {
        ModelInfo priced = ModelInfo.builder().id("model-a").modality("text")
                .inputCost(0.001D).outputCost(0.002D).build();
        ChatResponse response = ChatResponse.builder()
                .usage(Usage.builder().promptTokens(100).completionTokens(50).totalTokens(150).build())
                .build();
        when(delegate.chat(priced, request)).thenReturn(response);

        adapter.chat(priced, request);

        verify(recorder).recordAttemptWithUsage(eq("model-a"), eq(true), anyLong(), isNull(), isNull(),
                eq("text"), eq("STANDARD"), eq(100L), eq(50L), eq(150L),
                org.mockito.ArgumentMatchers.doubleThat(value -> Math.abs(value - 0.2D) < 1.0E-9D));
    }

    @Test
    void recordsFailedChatAttemptWithRateLimitStatus() {
        ApiException rateLimited = new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate_limited",
                "limited", 0L, 429);
        when(delegate.chat(model, request)).thenThrow(rateLimited);

        assertThatThrownBy(() -> adapter.chat(model, request)).isSameAs(rateLimited);

        verify(recorder).recordAttempt(eq("model-a"), eq(false), anyLong(), eq("rate_limited"), eq(429),
                eq("text"), eq("STANDARD"));
    }

    @Test
    void recordsStreamFailureBeforeFirstData() throws Exception {
        when(delegate.stream(eq(model), eq(request), isNull())).thenThrow(new IOException("offline"));

        assertThatThrownBy(() -> adapter.stream(model, request, null)).isInstanceOf(IOException.class);

        verify(recorder).recordAttempt(eq("model-a"), eq(false), anyLong(), eq("io_error"), isNull(),
                eq("text"), eq("STANDARD"));
    }

    @Test
    void recordsAssignedCalibrationExperimentVariant() {
        ChatRequest assigned = ChatRequest.builder()
                .calibrationExperimentId("exp-1")
                .calibrationExperimentVariant("TREATMENT")
                .build();
        ChatResponse response = ChatResponse.builder().build();
        when(delegate.chat(model, assigned)).thenReturn(response);

        new TrafficRecordingProviderAdapter(delegate, recorder, experimentRecorder).chat(model, assigned);

        verify(experimentRecorder).recordAttempt(eq("exp-1"), eq("TREATMENT"), eq(true),
                anyLong(), isNull(), isNull());
        verify(recorder).recordAttempt(eq("model-a"), eq(true), anyLong(), isNull(), isNull(),
                eq("text"), eq("STANDARD"));
    }

    @Test
    void recorderFailureDoesNotMaskSuccessfulResponse() {
        ChatResponse response = ChatResponse.builder().build();
        when(delegate.chat(model, request)).thenReturn(response);
        doThrow(new IllegalStateException("stats unavailable"))
                .when(recorder).recordAttempt(anyString(), anyBoolean(), anyLong(), any(), any(),
                        anyString(), anyString());

        org.assertj.core.api.Assertions.assertThat(adapter.chat(model, request)).isSameAs(response);
        assertThatCode(() -> adapter.chat(model, request)).doesNotThrowAnyException();
    }
}
