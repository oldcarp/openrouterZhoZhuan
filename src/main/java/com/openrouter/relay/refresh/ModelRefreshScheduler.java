package com.openrouter.relay.refresh;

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
        log.info("开始执行每日模型刷新");
        refresher.refresh();
    }
}
