package com.openrouter.relay.audit;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ManagementAuditRepository extends JpaRepository<ManagementAuditEntity, Long> {

    @Query("""
            select audit from ManagementAuditEntity audit
            where (:actorUserId is null or audit.actorUserId = :actorUserId)
              and (:action is null or audit.action = :action)
              and (:targetType is null or audit.targetType = :targetType)
            order by audit.createdAt desc, audit.id desc
            """)
    Page<ManagementAuditEntity> search(@Param("actorUserId") String actorUserId,
                                       @Param("action") String action,
                                       @Param("targetType") String targetType,
                                       Pageable pageable);
}