package com.openrouter.relay.quota.ledger;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface QuotaUsageRepository extends JpaRepository<QuotaUsageEntity, String> {
    Optional<QuotaUsageEntity> findByApiKeyIdAndModelIdAndDate(String apiKeyId, String modelId, LocalDate date);

    List<QuotaUsageEntity> findByApiKeyIdAndDate(String apiKeyId, LocalDate date);

    List<QuotaUsageEntity> findByDateGreaterThanEqual(LocalDate from);
}