package com.searchcenter.service;

import com.searchcenter.config.SearchCenterProperties;
import com.searchcenter.exception.ReindexConflictException;
import com.searchcenter.exception.ReindexJobNotFoundException;
import com.searchcenter.entity.ReindexJob;
import com.searchcenter.entity.ReindexStatus;
import com.searchcenter.dao.JobLockRepository;
import com.searchcenter.dao.ReindexJobRepository;
import com.searchcenter.dao.SearchIndexRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

@Service
public class ReindexService {
    private static final Logger log = LoggerFactory.getLogger(ReindexService.class);

    private final SearchCenterProperties properties;
    private final Clock clock;
    private final JobLockRepository locks;
    private final ReindexJobRepository jobs;
    private final SearchIndexRepository searchIndex;
    private final ReindexWorker worker;
    private final java.util.concurrent.Executor executor;

    public ReindexService(
        SearchCenterProperties properties,
        Clock clock,
        JobLockRepository locks,
        ReindexJobRepository jobs,
        SearchIndexRepository searchIndex,
        ReindexWorker worker,
        @Qualifier("reindexExecutor") java.util.concurrent.Executor executor
    ) {
        this.properties = properties;
        this.clock = clock;
        this.locks = locks;
        this.jobs = jobs;
        this.searchIndex = searchIndex;
        this.worker = worker;
        this.executor = executor;
    }

    public ReindexJob trigger() {
        String jobId = UUID.randomUUID().toString();
        String owner = "reindex:" + jobId;
        Instant now = clock.instant();
        String lockName = properties.getMaintenanceLockName();
        Duration lease = Duration.ofSeconds(properties.getReindex().getLockLeaseSeconds());
        if (!locks.tryAcquire(lockName, owner, now, lease)) {
            throw new ReindexConflictException("Index maintenance is already in progress");
        }
        boolean submitted = false;
        try {
            Optional<ReindexJob> active = jobs.findActive();
            if (active.isPresent()) {
                ReindexJob stale = active.get();
                Instant failedAt = clock.instant();
                ReindexJob failed = new ReindexJob(
                    stale.id(),
                    ReindexStatus.FAILED,
                    stale.targetIndex(),
                    stale.previousIndex(),
                    stale.totalDocs(),
                    stale.processedDocs(),
                    stale.failedDocs(),
                    "Recovered stale job after maintenance lock expiry",
                    stale.createdAt(),
                    stale.startedAt(),
                    failedAt,
                    failedAt
                );
                jobs.save(failed);
                if (stale.status() != ReindexStatus.SWAPPING && stale.targetIndex() != null) {
                    try {
                        searchIndex.deleteIndex(stale.targetIndex());
                    } catch (RuntimeException ex) {
                        log.warn("Failed to clean stale reindex target index {}", stale.targetIndex(), ex);
                    }
                }
            }
            ReindexJob job = new ReindexJob(jobId, ReindexStatus.PENDING, null, null, null, 0, 0,
                null, now, null, null, now);
            jobs.save(job);
            executor.execute(() -> {
                try {
                    worker.execute(jobId, owner);
                } catch (RuntimeException ex) {
                    log.error("Reindex job {} failed", jobId, ex);
                }
            });
            submitted = true;
            return job;
        } finally {
            if (!submitted) {
                try {
                    locks.release(lockName, owner);
                } catch (RuntimeException ex) {
                    log.warn("Failed to release maintenance lock {}", lockName, ex);
                }
            }
        }
    }

    public ReindexJob getJob(String jobId) {
        return jobs.findById(jobId)
            .orElseThrow(() -> new ReindexJobNotFoundException("Reindex job not found: " + jobId));
    }
}
