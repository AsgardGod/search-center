package com.searchcenter.dto;

import com.searchcenter.entity.ReindexJob;
import java.time.Instant;

public record ReindexJobResponse(
    String jobId,
    String status,
    String targetIndex,
    String previousIndex,
    Long totalDocs,
    long processedDocs,
    long failedDocs,
    String errorMessage,
    Instant createdAt,
    Instant startedAt,
    Instant finishedAt
) {
    public static ReindexJobResponse from(ReindexJob job) {
        return new ReindexJobResponse(
            job.id(),
            job.status().name(),
            job.targetIndex(),
            job.previousIndex(),
            job.totalDocs(),
            job.processedDocs(),
            job.failedDocs(),
            job.errorMessage(),
            job.createdAt(),
            job.startedAt(),
            job.finishedAt()
        );
    }
}
