package com.openrouter.relay.adapter;

import com.openrouter.relay.calibration.CalibrationExperimentRecorder;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.ChatResponse;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.Usage;
import com.openrouter.relay.scheduler.stream.StreamModelSwitchOrchestrator;
import com.openrouter.relay.traffic.ModelTrafficRecorder;
import com.openrouter.relay.traffic.ModelUsageCostCalculator;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 透明记录聊天上游尝试；探针、模型目录等运维调用不计入真实用户流量。
 */
public class TrafficRecordingProviderAdapter implements ProviderAdapter {

    private final ProviderAdapter delegate;
    private final ModelTrafficRecorder trafficRecorder;
    private final CalibrationExperimentRecorder experimentRecorder;

    public TrafficRecordingProviderAdapter(ProviderAdapter delegate, ModelTrafficRecorder trafficRecorder) {
        this(delegate, trafficRecorder, CalibrationExperimentRecorder.NOOP);
    }

    public TrafficRecordingProviderAdapter(ProviderAdapter delegate, ModelTrafficRecorder trafficRecorder,
                                           CalibrationExperimentRecorder experimentRecorder) {
        this.delegate = delegate;
        this.trafficRecorder = trafficRecorder == null ? ModelTrafficRecorder.NOOP : trafficRecorder;
        this.experimentRecorder = experimentRecorder == null
                ? CalibrationExperimentRecorder.NOOP : experimentRecorder;
    }

    @Override
    public ChatResponse chat(ModelInfo model, ChatRequest request) {
        long started = System.nanoTime();
        try {
            ChatResponse response = delegate.chat(model, request);
            record(model, request, true, started, null, response);
            return response;
        } catch (RuntimeException exception) {
            record(model, request, false, started, exception);
            throw exception;
        }
    }

    @Override
    public SseEmitter stream(ModelInfo model, ChatRequest request,
                             StreamModelSwitchOrchestrator.UpstreamEventListener listener) throws IOException {
        long started = System.nanoTime();
        try {
            SseEmitter emitter = delegate.stream(model, request, listener);
            record(model, request, true, started, null);
            return emitter;
        } catch (IOException exception) {
            record(model, request, false, started, exception);
            throw exception;
        } catch (RuntimeException exception) {
            record(model, request, false, started, exception);
            throw exception;
        }
    }

    @Override
    public List<ModelInfo> listModels() {
        return delegate.listModels();
    }

    @Override
    public boolean probe(ModelInfo model) {
        return delegate.probe(model);
    }

    private void record(ModelInfo model, ChatRequest request, boolean success, long startedNanos, Throwable error) {
        record(model, request, success, startedNanos, error, null);
    }

    private void record(ModelInfo model, ChatRequest request, boolean success, long startedNanos,
                        Throwable error, ChatResponse response) {
        if (model == null || model.getId() == null) {
            return;
        }
        long latencyMillis = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos));
        String errorCode = null;
        Integer upstreamStatus = null;
        if (error instanceof ApiException apiException) {
            errorCode = apiException.getCode();
            upstreamStatus = apiException.getUpstreamStatus();
            if (upstreamStatus == null) {
                int status = apiException.getStatus().value();
                if (status == 403 || status == 408 || status == 429 || status == 504) {
                    upstreamStatus = status;
                }
            }
        } else if (error != null) {
            errorCode = error instanceof IOException ? "io_error" : error.getClass().getSimpleName();
        }
        try {
            String pool = pool(model);
            String requestType = requestType(request);
            Usage usage = response == null ? null : response.getUsage();
            long promptTokens = usage == null ? 0L : ModelUsageCostCalculator.normalizedTokens(usage.getPromptTokens());
            long completionTokens = usage == null ? 0L : ModelUsageCostCalculator.normalizedTokens(usage.getCompletionTokens());
            long totalTokens = usage == null ? 0L : ModelUsageCostCalculator.totalTokens(
                    promptTokens, completionTokens, ModelUsageCostCalculator.normalizedTokens(usage.getTotalTokens()));
            if (success && ModelUsageCostCalculator.hasUsage(promptTokens, completionTokens, totalTokens)) {
                double costUsd = ModelUsageCostCalculator.estimatedCostUsd(
                        model, promptTokens, completionTokens);
                trafficRecorder.recordAttemptWithUsage(model.getId(), true, latencyMillis,
                        errorCode, upstreamStatus, pool, requestType,
                        promptTokens, completionTokens, totalTokens, costUsd);
            } else {
                trafficRecorder.recordAttempt(model.getId(), success, latencyMillis, errorCode, upstreamStatus,
                        pool, requestType);
            }
        } catch (RuntimeException ignored) {
            // 流量统计是旁路能力，不能影响业务请求或掩盖原始异常。
        }
        recordExperimentAttempt(request, success, latencyMillis, errorCode, upstreamStatus);
    }

    private void recordExperimentAttempt(ChatRequest request, boolean success, long latencyMillis,
                                         String errorCode, Integer upstreamStatus) {
        if (request == null || request.getCalibrationExperimentId() == null
                || request.getCalibrationExperimentId().isBlank()
                || request.getCalibrationExperimentVariant() == null
                || request.getCalibrationExperimentVariant().isBlank()) {
            return;
        }
        try {
            experimentRecorder.recordAttempt(request.getCalibrationExperimentId(),
                    request.getCalibrationExperimentVariant(), success, latencyMillis, errorCode, upstreamStatus);
        } catch (RuntimeException ignored) {
            // 实验指标是旁路能力，不能影响业务请求。
        }
    }

    private String pool(ModelInfo model) {
        String pool = model.getModality();
        return pool == null || pool.isBlank() ? "unknown" : pool.toLowerCase(java.util.Locale.ROOT);
    }

    private String requestType(ChatRequest request) {
        if (request != null && request.getTools() != null && !request.getTools().isEmpty()) {
            return com.openrouter.relay.scheduler.strategy.RequestType.TOOL_CALL.name();
        }
        if (request != null && Boolean.TRUE.equals(request.getStream())) {
            return com.openrouter.relay.scheduler.strategy.RequestType.STREAMING.name();
        }
        return com.openrouter.relay.scheduler.strategy.RequestType.STANDARD.name();
    }
}