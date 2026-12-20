package com.openrouter.relay.operations;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface OperationalMetricsDailyRepository extends JpaRepository<OperationalMetricsDailyEntity, String> {

    Optional<OperationalMetricsDailyEntity> findByDate(LocalDate date);

    List<OperationalMetricsDailyEntity> findByDateGreaterThanEqual(LocalDate from);
}