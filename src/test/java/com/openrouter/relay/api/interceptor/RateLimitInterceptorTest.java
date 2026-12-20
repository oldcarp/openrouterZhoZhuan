package com.openrouter.relay.api.interceptor;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.metrics.RelayMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.DispatcherType;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitInterceptorTest {

    @Test
    void skipsRateLimitOnAsyncDispatch() {
        RelayProperties properties = new RelayProperties();
        properties.getRateLimit().setIpRpm(1);
        RateLimitInterceptor interceptor = new RateLimitInterceptor(properties,
                new RelayMetrics(new SimpleMeterRegistry()));

        for (int i = 0; i < 3; i++) {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.setDispatcherType(DispatcherType.ASYNC);
            request.setRemoteAddr("10.0.0.1");
            boolean allowed = interceptor.preHandle(request, new MockHttpServletResponse(), new Object());
            assertThat(allowed).isTrue();
        }
    }
}