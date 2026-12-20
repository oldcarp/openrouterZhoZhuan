package com.openrouter.relay.traffic;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface ModelTrafficDailyRepository extends JpaRepository<ModelTrafficDailyEntity, String> {

    Optional<ModelTrafficDailyEntity> findByModelIdAndDate(String modelId, LocalDate date);

    List<ModelTrafficDailyEntity> findByDateGreaterThanEqual(LocalDate from);
}