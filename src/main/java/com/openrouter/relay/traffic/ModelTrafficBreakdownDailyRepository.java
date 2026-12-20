package com.openrouter.relay.traffic;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface ModelTrafficBreakdownDailyRepository
        extends JpaRepository<ModelTrafficBreakdownDailyEntity, String> {

    Optional<ModelTrafficBreakdownDailyEntity> findByModelIdAndPoolAndRequestTypeAndDate(
            String modelId, String pool, String requestType, LocalDate date);

    List<ModelTrafficBreakdownDailyEntity> findByDateGreaterThanEqual(LocalDate from);
}