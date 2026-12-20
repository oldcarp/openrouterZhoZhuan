package com.openrouter.relay.model;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;

public interface ArchivedSessionRepository extends JpaRepository<ArchivedSessionEntity, String> {

    @Modifying
    @Query("delete from ArchivedSessionEntity session where session.expiresAt < :time")
    int deleteByExpiresAtBefore(@Param("time") LocalDateTime time);
}
