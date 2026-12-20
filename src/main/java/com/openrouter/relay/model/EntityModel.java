package com.openrouter.relay.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "models")
public class EntityModel {

    @Id
    @Column(length = 128)
    private String id;

    @Column(length = 256)
    private String name;

    private Long contextLength;
    private Double inputCost;
    private Double outputCost;

    private boolean reasoning;
    private boolean tools;
    private boolean enabled;

    @Column(length = 64)
    private String modality;

    @Column(length = 64)
    private String category;

    @Column(length = 16)
    private String priority;
    @Column(length = 16)
    private String tier;

    @Column(length = 1024)
    private String description;

    @Column(length = 2048)
    private String inputModalities;

    @Column(length = 2048)
    private String supportedParameters;

    private boolean chinaAvailable;
    private double healthScore = 100.0D;
    private LocalDateTime updatedAt;
    private LocalDateTime rateLimitedUntil;
    private Integer rateLimitCount;
}
