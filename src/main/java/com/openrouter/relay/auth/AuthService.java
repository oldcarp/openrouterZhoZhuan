package com.openrouter.relay.auth;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.model.UserEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Optional;

@Service
public class AuthService {

    private static final String KEY_PREFIX = "ork_";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository userRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final PasswordEncoder passwordEncoder;
    private final String adminUsername;

    public AuthService(UserRepository userRepository,
                       ApiKeyRepository apiKeyRepository,
                       PasswordEncoder passwordEncoder) {
        this(userRepository, apiKeyRepository, passwordEncoder, "");
    }

    public AuthService(UserRepository userRepository,
                       ApiKeyRepository apiKeyRepository,
                       PasswordEncoder passwordEncoder,
                       String adminUsername) {
        this.userRepository = userRepository;
        this.apiKeyRepository = apiKeyRepository;
        this.passwordEncoder = passwordEncoder;
        this.adminUsername = adminUsername == null ? "" : adminUsername.trim();
    }

    @Transactional
    public AuthResult register(String username, String email, String rawPassword) {
        if (userRepository.existsByUsernameIgnoreCase(username) || userRepository.existsByEmailIgnoreCase(email)) {
            throw ApiException.conflict("用户名或邮箱已存在");
        }
        UserEntity user = new UserEntity();
        user.setId(randomId());
        user.setUsername(username);
        user.setEmail(email);
        user.setPasswordHash(passwordEncoder.encode(rawPassword));
        user.setRole(isBootstrapAdmin(username) ? "ADMIN" : "USER");
        user.setTenantId("default");
        user.setCreatedAt(LocalDateTime.now());
        userRepository.save(user);
        return issueKey(user, "默认密钥");
    }

    @Transactional
    public AuthResult login(String username, String rawPassword) {
        UserEntity user = userRepository.findByUsernameIgnoreCase(username)
                .orElseThrow(() -> ApiException.unauthorized("用户名或密码错误"));
        if (!passwordEncoder.matches(rawPassword, user.getPasswordHash())) {
            throw ApiException.unauthorized("用户名或密码错误");
        }
        user.setLastLoginAt(LocalDateTime.now());
        userRepository.save(user);
        return AuthResult.builder().userId(user.getId()).username(user.getUsername()).token(null).build();
    }

    @Transactional
    public AuthResult issueKey(String userId, String name) {
        return issueKey(userId, name, null, 0);
    }

    @Transactional
    public AuthResult issueKey(String userId, String name, LocalDateTime expiresAt, Integer rateLimitRpm) {
        if (expiresAt != null && !expiresAt.isAfter(LocalDateTime.now())) {
            throw ApiException.badRequest("API Key 过期时间必须晚于当前时间");
        }
        int normalizedRateLimit = rateLimitRpm == null ? 0 : rateLimitRpm;
        if (normalizedRateLimit < 0 || normalizedRateLimit > 100_000) {
            throw ApiException.badRequest("API Key 请求频率限制必须在 0 到 100000 之间");
        }
        UserEntity user = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.notFound("用户不存在"));
        return issueKey(user, name, expiresAt, normalizedRateLimit);
    }

    /**
     * 为首次运行向导生成的本地兼容令牌建立稳定用户与 API Key，重启后按同一令牌复用。
     */
    @Transactional
    public ApiKeyEntity ensureStaticKey(String username, String rawToken, String name) {
        if (rawToken == null || rawToken.isBlank()) {
            throw ApiException.badRequest("本地兼容令牌不能为空");
        }
        String plainKey = rawToken.trim();
        if (plainKey.startsWith("Bearer ")) {
            plainKey = plainKey.substring(7).trim();
        }
        String keyHash = hash(plainKey);
        Optional<ApiKeyEntity> existingKey = apiKeyRepository.findByKeyHash(keyHash);
        if (existingKey.isPresent()) {
            ApiKeyEntity key = existingKey.get();
            if (!key.isEnabled()) {
                key.setEnabled(true);
                apiKeyRepository.save(key);
            }
            return key;
        }
        String normalizedUsername = username == null || username.isBlank()
                ? "local-compat" : username.trim();
        UserEntity user = userRepository.findByUsernameIgnoreCase(normalizedUsername)
                .orElseGet(() -> {
                    UserEntity created = new UserEntity();
                    created.setId(randomId());
                    created.setUsername(normalizedUsername);
                    created.setEmail(normalizedUsername + "@local.invalid");
                    created.setPasswordHash(passwordEncoder.encode(randomToken(32)));
                    created.setRole("USER");
                    created.setTenantId("default");
                    created.setCreatedAt(LocalDateTime.now());
                    return userRepository.save(created);
                });
        ApiKeyEntity apiKey = new ApiKeyEntity();
        apiKey.setId(randomId());
        apiKey.setKeyHash(keyHash);
        apiKey.setPrefix(plainKey.substring(0, Math.min(16, plainKey.length())));
        apiKey.setUserId(user.getId());
        apiKey.setName(name == null || name.isBlank() ? "本地客户端兼容令牌" : name.trim());
        apiKey.setEnabled(true);
        apiKey.setMonthlyQuota(0);
        apiKey.setUsedQuota(0);
        apiKey.setRateLimitRpm(0);
        apiKey.setCreatedAt(LocalDateTime.now());
        return apiKeyRepository.save(apiKey);
    }

    public AuthenticatedKey authenticate(String bearerKey) {
        if (bearerKey == null || bearerKey.isBlank()) {
            throw ApiException.unauthorized("缺少 API Key");
        }
        String plainKey = bearerKey.startsWith("Bearer ") ? bearerKey.substring(7).trim() : bearerKey.trim();
        ApiKeyEntity key = apiKeyRepository.findByKeyHash(hash(plainKey))
                .orElseThrow(() -> ApiException.unauthorized("API Key 无效"));
        if (!key.isEnabled()) {
            throw ApiException.unauthorized("API Key 已停用");
        }
        if (key.getExpiresAt() != null && !key.getExpiresAt().isAfter(LocalDateTime.now())) {
            throw ApiException.unauthorized("API Key 已过期");
        }
        key.setLastUsedAt(LocalDateTime.now());
        apiKeyRepository.save(key);
        UserEntity user = userRepository.findById(key.getUserId())
                .orElseThrow(() -> ApiException.unauthorized("API Key 所属用户不存在"));
        return AuthenticatedKey.builder().key(key).user(user).build();
    }

    public Optional<UserEntity> findUser(String id) {
        return userRepository.findById(id);
    }

    public Optional<ApiKeyEntity> findKey(String id) {
        return apiKeyRepository.findById(id);
    }

    private AuthResult issueKey(UserEntity user, String name) {
        return issueKey(user, name, null, 0);
    }

    private AuthResult issueKey(UserEntity user, String name, LocalDateTime expiresAt, int rateLimitRpm) {
        String plainKey = KEY_PREFIX + randomToken(32);
        ApiKeyEntity apiKey = new ApiKeyEntity();
        apiKey.setId(randomId());
        apiKey.setKeyHash(hash(plainKey));
        apiKey.setPrefix(plainKey.substring(0, Math.min(16, plainKey.length())));
        apiKey.setUserId(user.getId());
        apiKey.setName(name);
        apiKey.setCreatedAt(LocalDateTime.now());
        apiKey.setExpiresAt(expiresAt);
        apiKey.setRateLimitRpm(rateLimitRpm);
        apiKeyRepository.save(apiKey);
        return AuthResult.builder()
                .userId(user.getId())
                .username(user.getUsername())
                .apiKeyId(apiKey.getId())
                .token(plainKey)
                .build();
    }

    private boolean isBootstrapAdmin(String username) {
        return !adminUsername.isBlank() && adminUsername.equalsIgnoreCase(username);
    }

    private String randomId() {
        return HexFormat.of().formatHex(randomBytes(16));
    }

    private String randomToken(int length) {
        byte[] bytes = randomBytes(length);
        return HexFormat.of().formatHex(bytes).substring(0, length);
    }

    private byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private String hash(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }
}