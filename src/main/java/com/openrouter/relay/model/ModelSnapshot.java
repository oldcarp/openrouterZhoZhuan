package com.openrouter.relay.model;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record ModelSnapshot(LocalDate fetchedDate, LocalDateTime fetchedAt, List<ModelInfo> models) {
}
