package com.openrouter.relay.auth;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.model.UserEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AuthServiceTest {

    private final UserRepository userRepository = mock(UserRepository.class);
    private final ApiKeyRepository apiKeyRepository = mock(ApiKeyRepository.class);
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
    private AuthService authService;

    @BeforeEach
    void setUp() {
        authService = new AuthService(userRepository, apiKeyRepository, passwordEncoder);
    }

    @Test
    void registerIssuesOwnableApiKey() {
        when(userRepository.existsByUsernameIgnoreCase(any())).thenReturn(false);
        when(userRepository.existsByEmailIgnoreCase(any())).thenReturn(false);
        when(userRepository.save(any(UserEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(apiKeyRepository.save(any(ApiKeyEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(userRepository.findById(eq("user-1"))).thenReturn(Optional.of(user("user-1", "alice")));
        when(apiKeyRepository.findByKeyHash(any())).thenAnswer(invocation -> {
            ApiKeyEntity key = new ApiKeyEntity();
            key.setId("key-1");
            key.setUserId("user-1");
            key.setEnabled(true);
            return Optional.of(key);
        });

        AuthResult result = authService.register("alice", "alice@example.com", "password123");

        assertThat(result.getToken()).startsWith("ork_");
        AuthenticatedKey authenticated = authService.authenticate("Bearer " + result.getToken());
        assertThat(authenticated.getKey().getUserId()).isEqualTo("user-1");
        assertThat(authenticated.getUser().getUsername()).isEqualTo("alice");
    }

    @Test
    void loginRejectsWrongPassword() {
        when(userRepository.findByUsernameIgnoreCase("bob")).thenReturn(Optional.of(user("user-2", "bob")));

        assertThat(catchingLogin("bob", "wrong-password")).isInstanceOf(ApiException.class);
    }

    private UserEntity user(String id, String username) {
        UserEntity user = new UserEntity();
        user.setId(id);
        user.setUsername(username);
        user.setEmail(username + "@example.com");
        user.setPasswordHash(passwordEncoder.encode("password123"));
        user.setEnabled(true);
        return user;
    }

    private Throwable catchingLogin(String username, String password) {
        try {
            authService.login(username, password);
            return new AssertionError("login should fail");
        } catch (Throwable throwable) {
            return throwable;
        }
    }
}