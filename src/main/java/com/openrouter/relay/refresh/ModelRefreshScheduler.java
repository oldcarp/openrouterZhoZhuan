package com.openrouter.relay.refresh;

import com.openrouter.relay.exception.ApiException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class ModelRefreshScheduler {

    private final ModelSnapshotRefresher refresher;

    @Scheduled(cron = "${relay.refresh.cron:0 0 4 * * ?}")
    public void refreshDaily() {
        try {
            log.info("开始执行每日模型刷新");
            refresher.refresh();
        } catch (ApiException exception) {
            if (exception.getStatus().value() == 409) {
                log.info("其他实例正在刷新模型，本实例跳过");
                return;
            }
            throw exception;
        }
    }
}