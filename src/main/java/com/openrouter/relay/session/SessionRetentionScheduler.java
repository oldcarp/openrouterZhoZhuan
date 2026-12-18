package com.openrouter.relay.session;

import com.openrouter.relay.model.SessionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Slf4j
@Component
@RequiredArgsConstructor
public class SessionRetentionScheduler {

    private final SessionRepository sessionRepository;

    @Scheduled(fixedDelayString = "${relay.session.cleanup-interval-millis:3600000}",
            initialDelayString = "${relay.session.cleanup-initial-delay-millis:60000}")
    @Transactional
    public void archiveExpiredSessions() {
        LocalDateTime now = LocalDateTime.now();
        int removed = sessionRepository.deleteByExpiresAtBefore(now);
        if (removed > 0) {
            log.info("已清理过期会话 {} 个", removed);
        }
    }
}