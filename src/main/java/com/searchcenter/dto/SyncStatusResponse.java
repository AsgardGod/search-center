package com.searchcenter.dto;

import com.searchcenter.entity.SyncCheckpoint;
import java.time.Instant;

public record SyncStatusResponse(
    String syncName,
    Instant lastUpdatedAt,
    String lastId,
    Instant lastRunAt,
    String lastStatus,
    String lastError,
    Instant updatedAt
) {
    public static SyncStatusResponse from(SyncCheckpoint checkpoint) {
        return new SyncStatusResponse(
            checkpoint.syncName(),
            checkpoint.lastUpdatedAt(),
            checkpoint.lastId(),
            checkpoint.lastRunAt(),
            checkpoint.lastStatus(),
            checkpoint.lastError(),
            checkpoint.updatedAt()
        );
    }
}
