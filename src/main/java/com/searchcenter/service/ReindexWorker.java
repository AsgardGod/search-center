package com.searchcenter.service;

import com.searchcenter.config.SearchCenterProperties;
import com.searchcenter.exception.ReindexJobNotFoundException;
import com.searchcenter.entity.ReindexJob;
import com.searchcenter.entity.ReindexStatus;
import com.searchcenter.entity.SearchDocument;
import com.searchcenter.dao.DocumentRepository;
import com.searchcenter.dao.JobLockRepository;
import com.searchcenter.dao.ReindexJobRepository;
import com.searchcenter.dao.SearchIndexRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class ReindexWorker {
    private static final Logger log = LoggerFactory.getLogger(ReindexWorker.class);

    private final DocumentRepository documents;
    private final SearchIndexRepository searchIndex;
    private final ReindexJobRepository jobs;
    private final JobLockRepository locks;
    private final SearchCenterProperties properties;
    private final Clock clock;

    public ReindexWorker(
        DocumentRepository documents,
        SearchIndexRepository searchIndex,
        ReindexJobRepository jobs,
        JobLockRepository locks,
        SearchCenterProperties properties,
        Clock clock
    ) {
        this.documents = documents;
        this.searchIndex = searchIndex;
        this.jobs = jobs;
        this.locks = locks;
        this.properties = properties;
        this.clock = clock;
    }

    public void execute(String jobId, String owner) {
        ReindexJob job = null;
        String target = null;
        Instant startedAt = null;
        boolean swapCompleted = false;
        try {
            ReindexJob loaded = jobs.findById(jobId)
                .orElseThrow(() -> new ReindexJobNotFoundException("Reindex job not found: " + jobId));
            job = loaded;
            startedAt = clock.instant();
            target = searchIndex.createVersionedIndex(startedAt);
            long total = documents.countActive();
            job = new ReindexJob(jobId, ReindexStatus.RUNNING, target, null, total, 0, 0,
                null, loaded.createdAt(), startedAt, null, startedAt);
            jobs.save(job);
            log.info("Reindex job {} started: targetIndex={}, totalDocs={}", jobId, target, total);

            long processed = 0;
            String lastId = "";
            int batchSize = properties.getReindex().getBatchSize();
            String lockName = properties.getMaintenanceLockName();
            Duration lease = lease();
            while (true) {
                List<SearchDocument> batch = documents.findActiveAfterId(lastId, batchSize);
                if (batch.isEmpty()) {
                    break;
                }
                searchIndex.bulkIndex(target, batch);
                processed += batch.size();
                lastId = batch.get(batch.size() - 1).id();
                Instant tick = clock.instant();
                job = new ReindexJob(jobId, ReindexStatus.RUNNING, target, null, total, processed, 0,
                    null, job.createdAt(), startedAt, null, tick);
                if (!locks.renew(lockName, owner, tick, lease)) {
                    throw new IllegalStateException("Lost maintenance lock during reindex");
                }
                jobs.save(job);
                if (batch.size() < batchSize) {
                    break;
                }
            }

            long indexed = searchIndex.refreshAndCount(target);
            if (indexed != processed) {
                throw new IllegalStateException(
                    "Indexed document count mismatch: expected " + processed + " but was " + indexed);
            }

            Instant swapAt = clock.instant();
            job = new ReindexJob(jobId, ReindexStatus.SWAPPING, target, null, total, processed, 0,
                null, job.createdAt(), startedAt, null, swapAt);
            if (!locks.renew(lockName, owner, swapAt, lease)) {
                throw new IllegalStateException("Lost maintenance lock before alias swap");
            }
            jobs.save(job);
            String previous = searchIndex.swapAliasTo(target, swapAt);
            swapCompleted = true;

            Instant finishedAt = clock.instant();
            job = new ReindexJob(jobId, ReindexStatus.SUCCEEDED, target, previous, total, processed, 0,
                null, job.createdAt(), startedAt, finishedAt, finishedAt);
            jobs.save(job);
            log.info("Reindex job {} succeeded: targetIndex={}, previousIndex={}, processedDocs={}, durationMs={}",
                jobId, target, previous, processed, Duration.between(startedAt, finishedAt).toMillis());

            if (properties.getReindex().isDeleteOldIndex()
                && previous != null
                && !previous.equals(target)) {
                try {
                    searchIndex.deleteIndex(previous);
                } catch (RuntimeException ex) {
                    log.warn("Failed to delete old search index {}", previous, ex);
                }
            }
        } catch (RuntimeException ex) {
            long durationMs = startedAt == null ? 0L : Duration.between(startedAt, clock.instant()).toMillis();
            log.warn("Reindex job {} failed after {} ms: {}", jobId, durationMs, errorText(ex));
            markFailed(jobId, job, target, !swapCompleted, ex);
            throw ex;
        } finally {
            try {
                locks.release(properties.getMaintenanceLockName(), owner);
            } catch (RuntimeException ex) {
                log.warn("Failed to release maintenance lock {}", properties.getMaintenanceLockName(), ex);
            }
        }
    }

    private void markFailed(String jobId, ReindexJob current, String target, boolean cleanupTarget, RuntimeException cause) {
        Instant now = clock.instant();
        ReindexJob base = current;
        if (base == null) {
            try {
                base = jobs.findById(jobId).orElse(null);
            } catch (RuntimeException ex) {
                log.warn("Failed to load reindex job {} while recording failure", jobId, ex);
            }
        }
        if (base == null) {
            log.error("Unable to mark reindex job {} as FAILED", jobId, cause);
            return;
        }
        String targetIndex = target != null ? target : base.targetIndex();
        Instant startedAt = base.startedAt() != null ? base.startedAt() : now;
        ReindexJob failed = new ReindexJob(
            base.id(),
            ReindexStatus.FAILED,
            targetIndex,
            base.previousIndex(),
            base.totalDocs(),
            base.processedDocs(),
            Math.max(1L, base.failedDocs()),
            errorText(cause),
            base.createdAt(),
            startedAt,
            now,
            now
        );
        try {
            jobs.save(failed);
        } catch (RuntimeException ex) {
            log.error("Failed to persist FAILED state for reindex job {}", jobId, ex);
        }
        if (cleanupTarget && targetIndex != null) {
            try {
                searchIndex.deleteIndex(targetIndex);
            } catch (RuntimeException ex) {
                log.warn("Failed to delete failed reindex target index {}", targetIndex, ex);
            }
        }
    }

    private Duration lease() {
        return Duration.ofSeconds(properties.getReindex().getLockLeaseSeconds());
    }

    private static String errorText(RuntimeException ex) {
        return ex.getMessage() == null || ex.getMessage().isBlank()
            ? ex.getClass().getSimpleName()
            : ex.getMessage();
    }
}
