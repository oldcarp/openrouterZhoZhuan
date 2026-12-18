package com.openrouter.relay.scheduler.fallback;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SwitchRecordRepository extends JpaRepository<SwitchRecordEntity, Long> {
    Page<SwitchRecordEntity> findAllByOrderBySwitchTimeDesc(Pageable pageable);
}
