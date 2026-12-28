package com.searchcenter.entity;

import java.time.Instant;

public record ReindexJob(
    String id,
    ReindexStatus status,
    String targetIndex,
    String previousIndex,
    Long totalDocs,
    long processedDocs,
    long failedDocs,
    String errorMessage,
    Instant createdAt,
    Instant startedAt,
    Instant finishedAt,
    Instant updatedAt
) {
    public boolean isActive() {
        return status == ReindexStatus.PENDING
            || status == ReindexStatus.RUNNING
            || status == ReindexStatus.SWAPPING;
    }
}
