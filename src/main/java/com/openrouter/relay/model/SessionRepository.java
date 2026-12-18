package com.openrouter.relay.model;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface SessionRepository extends JpaRepository<SessionEntity, String> {
    List<SessionEntity> findByUserIdOrderByUpdatedAtDesc(String userId);

    List<SessionEntity> findByExpiresAtBefore(LocalDateTime time);

    @Modifying
    @Query("delete from SessionEntity session where session.expiresAt < :time")
    int deleteByExpiresAtBefore(@Param("time") LocalDateTime time);
}