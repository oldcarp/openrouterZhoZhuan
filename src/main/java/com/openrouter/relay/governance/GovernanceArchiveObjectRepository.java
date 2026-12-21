package com.openrouter.relay.governance;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface GovernanceArchiveObjectRepository
        extends JpaRepository<GovernanceArchiveObjectEntity, String> {

    List<GovernanceArchiveObjectEntity> findAllByOrderByArchivedAtDesc();

    List<GovernanceArchiveObjectEntity> findBySnapshotIdOrderByArchivedAtDesc(String snapshotId);

    List<GovernanceArchiveObjectEntity> findByVerificationStatusOrderByArchivedAtAsc(String status);

    List<GovernanceArchiveObjectEntity> findAllByOrderByLastVerifiedAtAsc();
}
