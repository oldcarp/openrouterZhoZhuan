package com.openrouter.relay.governance;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface GovernanceReportSnapshotRepository
        extends JpaRepository<GovernanceReportSnapshotEntity, String> {

    List<GovernanceReportSnapshotEntity> findAllByOrderByGeneratedAtDesc();

    Optional<GovernanceReportSnapshotEntity> findFirstByOrderByGeneratedAtDesc();
}