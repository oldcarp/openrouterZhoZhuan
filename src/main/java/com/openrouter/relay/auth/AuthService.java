package com.openrouter.relay.auth;

import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.model.UserEntity;
import lombok.RequiredArgsConstructor;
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
@RequiredArgsConstructor
public class AuthService {

    private static final String KEY_PREFIX = "ork_";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository userRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final PasswordEncoder passwordEncoder;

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
        UserEntity user = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.notFound("用户不存在"));
        return issueKey(user, name);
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
        String plainKey = KEY_PREFIX + randomToken(32);
        ApiKeyEntity apiKey = new ApiKeyEntity();
        apiKey.setId(randomId());
        apiKey.setKeyHash(hash(plainKey));
        apiKey.setPrefix(plainKey.substring(0, Math.min(16, plainKey.length())));
        apiKey.setUserId(user.getId());
        apiKey.setName(name);
        apiKey.setCreatedAt(LocalDateTime.now());
        apiKeyRepository.save(apiKey);
        return AuthResult.builder().userId(user.getId()).username(user.getUsername()).token(plainKey).build();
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
