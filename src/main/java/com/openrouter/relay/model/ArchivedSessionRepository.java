package com.openrouter.relay.model;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface ArchivedSessionRepository extends JpaRepository<ArchivedSessionEntity, String> {

    @Modifying
    @Query("delete from ArchivedSessionEntity session where session.expiresAt < :time")
    int deleteByExpiresAtBefore(@Param("time") LocalDateTime time);

    long countByExpiresAtBefore(LocalDateTime time);

    Page<ArchivedSessionEntity> findAllByOrderByArchivedAtDesc(Pageable pageable);

    Page<ArchivedSessionEntity> findByUserIdOrderByArchivedAtDesc(String userId, Pageable pageable);

    @Query("""
            select session from ArchivedSessionEntity session
            where (:archivedBefore is not null and session.archivedAt <= :archivedBefore)
               or (:expiredBefore is not null and session.expiresAt <= :expiredBefore)
            order by session.archivedAt asc
            """)
    List<ArchivedSessionEntity> findCleanupCandidates(@Param("archivedBefore") LocalDateTime archivedBefore,
                                                       @Param("expiredBefore") LocalDateTime expiredBefore,
                                                       Pageable pageable);

    @Query("select coalesce(sum(session.messageCount), 0) from ArchivedSessionEntity session")
    Long sumMessageCount();

    @Query("select min(session.archivedAt) from ArchivedSessionEntity session")
    LocalDateTime findOldestArchivedAt();

    @Query("select max(session.archivedAt) from ArchivedSessionEntity session")
    LocalDateTime findNewestArchivedAt();

    @Query("select min(session.expiresAt) from ArchivedSessionEntity session")
    LocalDateTime findOldestExpiresAt();

    @Query("select max(session.expiresAt) from ArchivedSessionEntity session")
    LocalDateTime findNewestExpiresAt();
}