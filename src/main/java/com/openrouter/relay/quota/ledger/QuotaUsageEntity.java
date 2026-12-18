package com.openrouter.relay.quota.ledger;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;

@Getter
@Setter
@Entity
@Table(name = "api_key_quotas", indexes = {
        @Index(name = "idx_quotas_key", columnList = "api_key_id"),
        @Index(name = "idx_quotas_date", columnList = "date")
})
public class QuotaUsageEntity {

    @Id
    @Column(length = 256)
    private String id;

    @Column(name = "api_key_id", nullable = false, length = 64)
    private String apiKeyId;

    @Column(name = "model_id", nullable = false, length = 128)
    private String modelId;

    @Column(name = "date", nullable = false)
    private LocalDate date;

    @Column(nullable = false)
    private int usedTokens;

    @Column(nullable = false)
    private int tokenLimit;

    @Column(nullable = false)
    private int requestWindowUsed;

    @Column(nullable = false)
    private int requestWindowLimit;
}