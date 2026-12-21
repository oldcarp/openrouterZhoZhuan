package com.openrouter.relay.auth.filter;

import com.openrouter.relay.auth.AuthService;
import com.openrouter.relay.auth.AuthenticatedKey;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.DispatcherType;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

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

    @Test
    void normalizesAnthropicGeminiAzureAndQueryCredentials() {
        AuthService authService = authService();
        ApiKeyInterceptor interceptor = new ApiKeyInterceptor(authService, new RelayProperties());

        assertCredential(interceptor, authService, request -> request.addHeader("x-api-key", "anth-key"),
                "Bearer anth-key");
        assertCredential(interceptor, authService, request -> request.addHeader("x-goog-api-key", "gem-key"),
                "Bearer gem-key");
        assertCredential(interceptor, authService, request -> request.addHeader("api-key", "azure-key"),
                "Bearer azure-key");
        assertCredential(interceptor, authService, request -> request.setParameter("key", "query-key"),
                "Bearer query-key");
    }

    @Test
    void usesLocalTokenForAnonymousLoopbackOllamaOnly() {
        AuthService authService = authService();
        RelayProperties properties = new RelayProperties();
        properties.getCompat().setLocalToken("ork_local");
        properties.getCompat().setAnonymousLoopback(true);
        ApiKeyInterceptor interceptor = new ApiKeyInterceptor(authService, properties);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/chat");
        request.setRemoteAddr("127.0.0.1");

        boolean allowed = interceptor.preHandle(request, new MockHttpServletResponse(), new Object());

        assertThat(allowed).isTrue();
        verify(authService).authenticate("Bearer ork_local");
        assertThat(request.getAttribute("relay.user")).isInstanceOf(UserEntity.class);
        assertThat(request.getAttribute("relay.apiKey")).isInstanceOf(ApiKeyEntity.class);
    }

    @Test
    void doesNotAllowAnonymousOllamaWhenForwardedClientIsExternal() {
        AuthService authService = authService();
        when(authService.authenticate(org.mockito.ArgumentMatchers.isNull()))
                .thenThrow(ApiException.unauthorized("missing key"));
        RelayProperties properties = new RelayProperties();
        properties.getCompat().setLocalToken("ork_local");
        properties.getCompat().setAnonymousLoopback(true);
        ApiKeyInterceptor interceptor = new ApiKeyInterceptor(authService, properties);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/chat");
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Forwarded-For", "203.0.113.9");

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        interceptor.preHandle(request, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(ApiException.class);
    }

    private AuthService authService() {
        AuthService authService = mock(AuthService.class);
        UserEntity user = new UserEntity();
        user.setId("u-local");
        user.setUsername("local-compat");
        user.setRole("USER");
        ApiKeyEntity key = new ApiKeyEntity();
        key.setId("k-local");
        key.setUserId("u-local");
        AuthenticatedKey authenticated = AuthenticatedKey.builder().user(user).key(key).build();
        when(authService.authenticate(anyString())).thenReturn(authenticated);
        return authService;
    }

    private void assertCredential(ApiKeyInterceptor interceptor, AuthService authService,
                                  java.util.function.Consumer<MockHttpServletRequest> customizer,
                                  String expected) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/messages");
        customizer.accept(request);
        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new Object())).isTrue();
        verify(authService).authenticate(expected);
    }
}
