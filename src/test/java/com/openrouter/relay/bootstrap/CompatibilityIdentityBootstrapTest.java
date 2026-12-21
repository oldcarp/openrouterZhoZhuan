package com.openrouter.relay.bootstrap;

import com.openrouter.relay.auth.AuthService;
import com.openrouter.relay.config.RelayProperties;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class CompatibilityIdentityBootstrapTest {

    private final AuthService authService = mock(AuthService.class);
    private final RelayProperties properties = new RelayProperties();

    @Test
    void bootstrapsStaticLocalTokenWhenConfigured() {
        properties.getCompat().setLocalToken("ork_local");
        CompatibilityIdentityBootstrap bootstrap =
                new CompatibilityIdentityBootstrap(authService, properties);

        bootstrap.run(null);

        verify(authService).ensureStaticKey("local-compat", "ork_local", "本机客户端兼容令牌");
    }

    @Test
    void skipsWhenLocalTokenBlank() {
        new CompatibilityIdentityBootstrap(authService, properties).run(null);
        verifyNoInteractions(authService);
    }
}
