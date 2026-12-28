package com.searchcenter.entity;

import java.time.Instant;

public record SyncCheckpoint(
    String syncName,
    Instant lastUpdatedAt,
    String lastId,
    Instant lastRunAt,
    String lastStatus,
    String lastError,
    Instant updatedAt
) {
}
