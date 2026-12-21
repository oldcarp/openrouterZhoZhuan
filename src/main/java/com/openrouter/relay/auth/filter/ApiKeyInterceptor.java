package com.openrouter.relay.auth.filter;

import com.openrouter.relay.auth.AuthService;
import com.openrouter.relay.auth.AuthenticatedKey;
import com.openrouter.relay.config.RelayProperties;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.net.InetAddress;

@Component
public class ApiKeyInterceptor implements HandlerInterceptor {

    private final AuthService authService;
    private final RelayProperties properties;

    public ApiKeyInterceptor(AuthService authService) {
        this(authService, new RelayProperties());
    }

    @Autowired
    public ApiKeyInterceptor(AuthService authService, RelayProperties properties) {
        this.authService = authService;
        this.properties = properties == null ? new RelayProperties() : properties;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (request.getDispatcherType() != DispatcherType.REQUEST) {
            return true;
        }
        String authorization = credential(request);
        AuthenticatedKey authenticated = authService.authenticate(authorization);
        request.setAttribute("relay.apiKey", authenticated.getKey());
        request.setAttribute("relay.user", authenticated.getUser());
        return true;
    }

    /**
     * 兼容 OpenAI/Anthropic/Gemini/Azure/Ollama 常见鉴权头；Ollama 本机回环且未携带
     * Key 时使用本地向导生成的兼容令牌，远端访问仍必须显式提供 Key。
     */
    private String credential(HttpServletRequest request) {
        String authorization = trimToNull(request.getHeader("Authorization"));
        if (authorization != null) {
            return authorization;
        }
        for (String header : new String[]{"x-api-key", "api-key", "x-goog-api-key", "x-relay-api-key"}) {
            String value = trimToNull(request.getHeader(header));
            if (value != null) {
                return "Bearer " + value;
            }
        }
        String queryKey = trimToNull(request.getParameter("key"));
        if (queryKey != null) {
            return "Bearer " + queryKey;
        }
        RelayProperties.Compat compat = properties.getCompat();
        String path = request.getRequestURI() == null ? "" : request.getRequestURI();
        if (compat.isAnonymousLoopback()
                && path.startsWith("/api/")
                && trimToNull(compat.getLocalToken()) != null
                && isLoopbackClient(request)) {
            return "Bearer " + compat.getLocalToken().trim();
        }
        return null;
    }

    private boolean isLoopbackClient(HttpServletRequest request) {
        if (!isLoopbackAddress(request.getRemoteAddr())) {
            return false;
        }
        String forwardedFor = trimToNull(request.getHeader("X-Forwarded-For"));
        if (forwardedFor != null) {
            String first = forwardedFor.split(",")[0].trim();
            if (!isLoopbackAddress(first)) {
                return false;
            }
        }
        String forwarded = trimToNull(request.getHeader("Forwarded"));
        if (forwarded != null) {
            for (String part : forwarded.split(";")) {
                String trimmed = part.trim();
                if (trimmed.toLowerCase().startsWith("for=")) {
                    String value = trimmed.substring(4).replace("\"", "");
                    int colon = value.lastIndexOf(':');
                    if (colon > 0 && value.indexOf('.') > 0) {
                        value = value.substring(0, colon);
                    }
                    if (!isLoopbackAddress(value)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private boolean isLoopbackAddress(String address) {
        if (address == null || address.isBlank()) {
            return false;
        }
        String value = address.trim().replace("[", "").replace("]", "");
        if ("localhost".equalsIgnoreCase(value)) {
            return true;
        }
        try {
            return InetAddress.getByName(value).isLoopbackAddress();
        } catch (Exception exception) {
            return false;
        }
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}