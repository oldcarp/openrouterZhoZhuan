package com.openrouter.relay.api.interceptor;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.metrics.RelayMetrics;
import com.openrouter.relay.model.ApiKeyEntity;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.DispatcherType;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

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

    @Test
    void appliesPerApiKeyLimitAfterIpLimit() {
        RelayProperties properties = new RelayProperties();
        RelayMetrics metrics = new RelayMetrics(new SimpleMeterRegistry());
        RateLimitStrategy ipStrategy = mock(RateLimitStrategy.class);
        ApiKeyRateLimitStrategy keyStrategy = mock(ApiKeyRateLimitStrategy.class);
        RateLimitInterceptor interceptor = new RateLimitInterceptor(properties, metrics, ipStrategy, keyStrategy);
        ApiKeyEntity apiKey = new ApiKeyEntity();
        apiKey.setId("key-1");
        apiKey.setRateLimitRpm(3);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("relay.apiKey", apiKey);
        request.setRemoteAddr("10.0.0.1");

        boolean allowed = interceptor.preHandle(request, new MockHttpServletResponse(), new Object());

        assertThat(allowed).isTrue();
        verify(ipStrategy).acquire(request, properties);
        verify(keyStrategy).acquireApiKey(apiKey, properties);
    }
}