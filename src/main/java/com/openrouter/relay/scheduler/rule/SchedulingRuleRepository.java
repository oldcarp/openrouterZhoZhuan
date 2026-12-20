package com.openrouter.relay.scheduler.rule;

import org.springframework.data.jpa.repository.JpaRepository;

public interface SchedulingRuleRepository extends JpaRepository<SchedulingRuleEntity, String> {
}