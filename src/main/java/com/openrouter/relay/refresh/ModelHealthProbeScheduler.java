package com.openrouter.relay.refresh;

import com.openrouter.relay.adapter.ProviderAdapter;
import com.openrouter.relay.coordination.DistributedJobGuard;
import com.openrouter.relay.coordination.LeaseLockManager;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 健康探测遵循两项约束：
 * 1. 上游免费模型按出口 IP 限制，探测必须限制并发，避免自身耗尽 RPM。
 * 2. 在途请求尚未结束前不能覆盖健康分，避免把正在处理请求的模型误判为不可用。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ModelHealthProbeScheduler {

    private static final int PROBE_CONCURRENCY = 1;
    private static final long COOLDOWN_MILLIS = 900_000L;

    private final ModelRegistry modelRegistry;
    private final ProviderAdapter providerAdapter;
    private final DistributedJobGuard jobGuard;
    private final AtomicBoolean probing = new AtomicBoolean();

    @Scheduled(fixedDelayString = "${relay.health.probe-interval-millis:300000}",
            initialDelayString = "${relay.health.probe-initial-delay-millis:60000}")
    public void probe() {
        Optional<LeaseLockManager.Lease> jobLease = jobGuard.tryAcquire("model-health-probe");
        if (jobLease.isEmpty()) {
            log.debug("其他实例正在执行健康探测，本实例跳过");
            return;
        }
        try (LeaseLockManager.Lease ignored = jobLease.get()) {
            if (!probing.compareAndSet(false, true)) {
                return;
            }
            ExecutorService executor = Executors.newFixedThreadPool(PROBE_CONCURRENCY, runnable -> {
                Thread thread = new Thread(runnable, "model-health-probe");
                thread.setDaemon(true);
                return thread;
            });
            try {
                List<ModelInfo> models = modelRegistry.listEnabled();
                long now = Instant.now().toEpochMilli();
                models.stream()
                        .filter(model -> !inCooldown(model, now))
                        .forEach(model -> executor.submit(() -> probeModel(model)));
            } finally {
                executor.shutdown();
                try {
                    if (!executor.awaitTermination(60, TimeUnit.SECONDS)) {
                        executor.shutdownNow();
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    executor.shutdownNow();
                }
                probing.set(false);
            }
        }
    }

    private void probeModel(ModelInfo model) {
        boolean healthy = providerAdapter.probe(model);
        long now = Instant.now().toEpochMilli();
        if (!inCooldown(model, now)) {
            modelRegistry.updateHealth(model.getId(), healthy ? 100.0D : 0.0D);
            if (!healthy) {
                log.warn("模型健康探测失败: {}", model.getId());
            }
        }
    }

    private boolean inCooldown(ModelInfo model, long now) {
        return model.getUpdatedAt() != null
                && now - model.getUpdatedAt().toInstant(java.time.ZoneOffset.UTC).toEpochMilli() < COOLDOWN_MILLIS;
    }
}