package com.openrouter.relay.model;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ModelRepository extends JpaRepository<EntityModel, String> {
    List<EntityModel> findByEnabledTrueOrderByPriorityAsc();
}
