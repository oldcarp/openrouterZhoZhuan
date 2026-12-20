package com.openrouter.relay.model;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface SessionRepository extends JpaRepository<SessionEntity, String> {
    List<SessionEntity> findByUserIdOrderByUpdatedAtDesc(String userId);

    List<SessionEntity> findByExpiresAtBefore(LocalDateTime time);

    long countByExpiresAtBefore(LocalDateTime time);

    @Query("""
            select session from SessionEntity session
            where session.status = :status
              and session.updatedAt < :cutoff
              and (session.expiresAt is null or session.expiresAt >= :now)
            order by session.updatedAt asc
            """)
    List<SessionEntity> findArchiveCandidates(@Param("status") String status,
                                              @Param("cutoff") LocalDateTime cutoff,
                                              @Param("now") LocalDateTime now,
                                              Pageable pageable);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            delete from SessionEntity session
            where session.id = :id
              and session.status = :status
              and session.updatedAt = :updatedAt
            """)
    int deleteIfUnchanged(@Param("id") String id,
                          @Param("status") String status,
                          @Param("updatedAt") LocalDateTime updatedAt);

    @Modifying
    @Query("delete from SessionEntity session where session.expiresAt < :time")
    int deleteByExpiresAtBefore(@Param("time") LocalDateTime time);
}
