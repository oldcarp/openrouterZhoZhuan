package com.openrouter.relay.auth;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.model.UserEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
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
    void configuredAdminUsernameReceivesAdminRoleAndDefaultTenant() {
        AtomicReference<UserEntity> savedUser = new AtomicReference<>();
        when(userRepository.existsByUsernameIgnoreCase(any())).thenReturn(false);
        when(userRepository.existsByEmailIgnoreCase(any())).thenReturn(false);
        when(userRepository.save(any(UserEntity.class))).thenAnswer(invocation -> {
            UserEntity user = invocation.getArgument(0);
            savedUser.set(user);
            return user;
        });
        when(userRepository.findById(any())).thenAnswer(invocation -> Optional.ofNullable(savedUser.get()));
        when(apiKeyRepository.save(any(ApiKeyEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        AuthService adminService = new AuthService(userRepository, apiKeyRepository, passwordEncoder, "root");

        adminService.register("root", "root@example.com", "password123");

        assertThat(savedUser.get().getRole()).isEqualTo("ADMIN");
        assertThat(savedUser.get().getTenantId()).isEqualTo("default");
    }
    @Test
    void createsOrReusesConfiguredLocalCompatibilityKey() {
        when(apiKeyRepository.findByKeyHash(any())).thenReturn(Optional.empty());
        when(userRepository.findByUsernameIgnoreCase("local-compat")).thenReturn(Optional.empty());
        when(userRepository.save(any(UserEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(apiKeyRepository.save(any(ApiKeyEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ApiKeyEntity created = authService.ensureStaticKey("local-compat", "ork_static_token", "local");

        assertThat(created.getKeyHash()).hasSize(64);
        assertThat(created.getPrefix()).isEqualTo("ork_static_token");
        assertThat(created.isEnabled()).isTrue();
        assertThat(created.getUserId()).isNotBlank();
        verify(userRepository).save(any(UserEntity.class));

        ApiKeyEntity existing = new ApiKeyEntity();
        existing.setId("existing-key");
        existing.setUserId("existing-user");
        existing.setEnabled(false);
        when(apiKeyRepository.findByKeyHash(any())).thenReturn(Optional.of(existing));
        ApiKeyEntity reused = authService.ensureStaticKey("local-compat", "ork_static_token", "local");
        assertThat(reused).isSameAs(existing);
        assertThat(reused.isEnabled()).isTrue();
    }

    @Test
    void rejectsExpiredApiKeyDuringAuthentication() {
        ApiKeyEntity expired = new ApiKeyEntity();
        expired.setId("key-expired");
        expired.setUserId("user-1");
        expired.setEnabled(true);
        expired.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        when(apiKeyRepository.findByKeyHash(any())).thenReturn(Optional.of(expired));

        assertThatThrownBy(() -> authService.authenticate("Bearer expired-token"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("过期")
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(401));
    }

    @Test
    void issuesKeyWithExpiryAndRateLimitConfiguration() {
        when(userRepository.findById("user-1")).thenReturn(Optional.of(user("user-1", "alice")));
        when(apiKeyRepository.save(any(ApiKeyEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        LocalDateTime expiry = LocalDateTime.now().plusDays(2).withNano(0);

        AuthResult result = authService.issueKey("user-1", "ops", expiry, 12);

        ArgumentCaptor<ApiKeyEntity> captor = ArgumentCaptor.forClass(ApiKeyEntity.class);
        verify(apiKeyRepository).save(captor.capture());
        assertThat(result.getToken()).startsWith("ork_");
        assertThat(captor.getValue().getExpiresAt()).isEqualTo(expiry);
        assertThat(captor.getValue().getRateLimitRpm()).isEqualTo(12);
    }

    @Test
    void rejectsPastExpiryWhenIssuingKey() {
        assertThatThrownBy(() -> authService.issueKey("user-1", "past",
                LocalDateTime.now().minusMinutes(1), 0))
                .isInstanceOf(ApiException.class);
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