package com.openrouter.relay.calibration;

import com.openrouter.relay.scheduler.strategy.RequestType;

import java.util.Optional;

/**
 * 在自动路由请求进入上游前确定所属实验组，供调度灰度与指标记账保持一致。
 */
@FunctionalInterface
public interface CalibrationExperimentAssigner {

    CalibrationExperimentAssigner NOOP = (apiKeyId, pool, requestType) -> Optional.empty();

    Optional<Assignment> assign(String apiKeyId, String pool, RequestType requestType);

    record Assignment(String experimentId, String variant) {
    }
}