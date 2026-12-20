package com.openrouter.relay.auth.filter;

import com.openrouter.relay.auth.AuthService;
import com.openrouter.relay.auth.AuthenticatedKey;
import com.openrouter.relay.exception.ApiException;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
@RequiredArgsConstructor
public class ApiKeyInterceptor implements HandlerInterceptor {

    private final AuthService authService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (request.getDispatcherType() != DispatcherType.REQUEST) {
            return true;
        }
        String authorization = request.getHeader("Authorization");
        AuthenticatedKey authenticated = authService.authenticate(authorization);
        request.setAttribute("relay.apiKey", authenticated.getKey());
        request.setAttribute("relay.user", authenticated.getUser());
        return true;
    }
}
