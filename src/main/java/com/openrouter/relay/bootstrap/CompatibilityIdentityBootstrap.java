package com.openrouter.relay.bootstrap;

import com.openrouter.relay.auth.AuthService;
import com.openrouter.relay.config.RelayProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class CompatibilityIdentityBootstrap implements ApplicationRunner {

    private final AuthService authService;
    private final RelayProperties properties;

    @Override
    public void run(ApplicationArguments args) {
        RelayProperties.Compat compat = properties.getCompat();
        if (compat.getLocalToken() == null || compat.getLocalToken().isBlank()) {
            return;
        }
        try {
            authService.ensureStaticKey(compat.getLocalUsername(), compat.getLocalToken(),
                    "本机客户端兼容令牌");
            log.info("本地兼容客户端令牌已就绪，用户={}", compat.getLocalUsername());
        } catch (RuntimeException exception) {
            log.warn("初始化本地兼容客户端令牌失败: {}", exception.getMessage());
        }
    }
}