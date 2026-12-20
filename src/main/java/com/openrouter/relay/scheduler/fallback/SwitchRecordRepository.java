package com.openrouter.relay.scheduler.fallback;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface SwitchRecordRepository extends JpaRepository<SwitchRecordEntity, Long>,
        JpaSpecificationExecutor<SwitchRecordEntity> {
    Page<SwitchRecordEntity> findAllByOrderBySwitchTimeDesc(Pageable pageable);
}