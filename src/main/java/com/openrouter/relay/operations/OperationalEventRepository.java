package com.openrouter.relay.operations;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface OperationalEventRepository extends JpaRepository<OperationalEventEntity, Long> {

    List<OperationalEventEntity> findByOccurredAtGreaterThanEqualOrderByOccurredAtDesc(LocalDateTime from);
}