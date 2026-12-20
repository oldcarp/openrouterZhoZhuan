package com.openrouter.relay.auth;

import com.openrouter.relay.model.ApiKeyEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ApiKeyRepository extends JpaRepository<ApiKeyEntity, String> {
    Optional<ApiKeyEntity> findByKeyHash(String keyHash);

    List<ApiKeyEntity> findByUserIdOrderByCreatedAtDesc(String userId);

    Page<ApiKeyEntity> findAllByOrderByCreatedAtDesc(Pageable pageable);

    Page<ApiKeyEntity> findByUserIdOrderByCreatedAtDesc(String userId, Pageable pageable);
}