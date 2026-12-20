package com.openrouter.relay.auth.filter;

import com.openrouter.relay.auth.AuthService;
import jakarta.servlet.DispatcherType;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class ApiKeyInterceptorTest {

    @Test
    void skipsAuthenticationOnAsyncDispatch() {
        AuthService authService = mock(AuthService.class);
        ApiKeyInterceptor interceptor = new ApiKeyInterceptor(authService);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setDispatcherType(DispatcherType.ASYNC);

        boolean allowed = interceptor.preHandle(request, new MockHttpServletResponse(), new Object());

        assertThat(allowed).isTrue();
        verifyNoInteractions(authService);
    }
}