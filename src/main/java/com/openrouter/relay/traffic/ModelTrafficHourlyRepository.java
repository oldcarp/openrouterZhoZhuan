package com.openrouter.relay.traffic;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ModelTrafficHourlyRepository extends JpaRepository<ModelTrafficHourlyEntity, String> {

    Optional<ModelTrafficHourlyEntity> findByModelIdAndPoolAndRequestTypeAndHourStart(
            String modelId, String pool, String requestType, LocalDateTime hourStart);

    List<ModelTrafficHourlyEntity> findByHourStartGreaterThanEqualOrderByHourStartAsc(LocalDateTime from);
}