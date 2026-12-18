package com.openrouter.relay.model;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SessionRepository extends JpaRepository<SessionEntity, String> {
    List<SessionEntity> findByUserIdOrderByUpdatedAtDesc(String userId);
}