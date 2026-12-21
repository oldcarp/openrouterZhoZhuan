package com.openrouter.relay.api.interceptor;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IpRateLimitStrategyTest {

    private final IpRateLimitStrategy strategy = new IpRateLimitStrategy();

    @Test
    void rejectsRequestWhenIpWindowIsFull() {
        RelayProperties properties = new RelayProperties();
        properties.getRateLimit().setIpRpm(2);
        MockHttpServletRequest first = request("203.0.113.8");
        MockHttpServletRequest second = request("203.0.113.8");
        MockHttpServletRequest third = request("203.0.113.8");

        strategy.acquire(first, properties);
        strategy.acquire(second, properties);

        assertThatThrownBy(() -> strategy.acquire(third, properties))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("出口 IP");
    }

    @Test
    void ignoresClientSuppliedForwardedForWhenCountingIpWindow() {
        RelayProperties properties = new RelayProperties();
        properties.getRateLimit().setIpRpm(1);
        MockHttpServletRequest first = request("203.0.113.8");
        MockHttpServletRequest spoofed = request("203.0.113.8");
        spoofed.addHeader("X-Forwarded-For", "198.51.100.9");

        strategy.acquire(first, properties);

        assertThatThrownBy(() -> strategy.acquire(spoofed, properties))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("出口 IP");
    }

    @Test
    void allowsRequestsFromDifferentIps() {
        RelayProperties properties = new RelayProperties();
        properties.getRateLimit().setIpRpm(1);

        assertThatCode(() -> strategy.acquire(request("203.0.113.8"), properties)).doesNotThrowAnyException();
        assertThatCode(() -> strategy.acquire(request("198.51.100.8"), properties)).doesNotThrowAnyException();
    }

    private MockHttpServletRequest request(String ip) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(ip);
        return request;
    }
}
