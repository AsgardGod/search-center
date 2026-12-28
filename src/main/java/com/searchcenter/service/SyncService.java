package com.searchcenter.service;

import com.searchcenter.config.SearchCenterProperties;
import com.searchcenter.entity.SearchDocument;
import com.searchcenter.entity.SyncCheckpoint;
import com.searchcenter.dao.DocumentRepository;
import com.searchcenter.dao.JobLockRepository;
import com.searchcenter.dao.SearchIndexRepository;
import com.searchcenter.dao.SyncCheckpointRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class SyncService {
    public static final String SYNC_NAME = "search_document";
    private static final Logger log = LoggerFactory.getLogger(SyncService.class);

    private final DocumentRepository documents;
    private final SearchIndexRepository searchIndex;
    private final SyncCheckpointRepository checkpoints;
    private final JobLockRepository locks;
    private final SearchCenterProperties properties;
    private final Clock clock;

    public SyncService(
        DocumentRepository documents,
        SearchIndexRepository searchIndex,
        SyncCheckpointRepository checkpoints,
        JobLockRepository locks,
        SearchCenterProperties properties,
        Clock clock
    ) {
        this.documents = documents;
        this.searchIndex = searchIndex;
        this.checkpoints = checkpoints;
        this.locks = locks;
        this.properties = properties;
        this.clock = clock;
    }

    public void syncOnce() {
        Instant now = clock.instant();
        String lockName = properties.getMaintenanceLockName();
        Duration lease = Duration.ofSeconds(properties.getSync().getLockLeaseSeconds());
        String owner = "sync:" + UUID.randomUUID();
        if (!locks.tryAcquire(lockName, owner, now, lease)) {
            return;
        }
        int batches = 0;
        int upserts = 0;
        int deletes = 0;
        log.debug("Incremental sync started");
        try {
            SyncCheckpoint checkpoint = checkpoints.find(SYNC_NAME).orElse(null);
            int overlapSeconds = properties.getSync().getOverlapSeconds();
            boolean hasProgress = checkpoint != null && checkpoint.lastUpdatedAt() != null;
            Instant fromTime = hasProgress
                ? checkpoint.lastUpdatedAt().minusSeconds(overlapSeconds)
                : Instant.EPOCH;
            String fromId = hasProgress && overlapSeconds <= 0 ? checkpoint.lastId() : "";

            int batchSize = properties.getSync().getBatchSize();
            String alias = properties.getIndex().getAliasName();
            while (true) {
                List<SearchDocument> rows = documents.findChangedAfter(fromTime, fromId, batchSize);
                if (rows.isEmpty()) {
                    break;
                }
                List<SearchDocument> active = rows.stream().filter(d -> !d.deleted()).toList();
                List<String> deletedIds = rows.stream()
                    .filter(SearchDocument::deleted)
                    .map(SearchDocument::id)
                    .toList();
                if (!active.isEmpty()) {
                    searchIndex.bulkIndex(alias, active);
                    upserts += active.size();
                }
                if (!deletedIds.isEmpty()) {
                    searchIndex.deleteAll(alias, deletedIds);
                    deletes += deletedIds.size();
                }
                batches++;
                Instant tick = clock.instant();
                if (!locks.renew(lockName, owner, tick, lease)) {
                    throw new IllegalStateException("Lost maintenance lock during incremental sync");
                }
                SearchDocument last = rows.get(rows.size() - 1);
                checkpoints.saveProgress(SYNC_NAME, last.updatedAt(), last.id(), tick);
                if (rows.size() < batchSize) {
                    break;
                }
                fromTime = last.updatedAt();
                fromId = last.id();
            }
            Instant finished = clock.instant();
            checkpoints.saveRunResult(SYNC_NAME, finished, "SUCCEEDED", null, finished);
            if (batches > 0) {
                log.info("Incremental sync finished: batches={}, upserts={}, deletes={}, durationMs={}",
                    batches, upserts, deletes, Duration.between(now, finished).toMillis());
            } else {
                log.debug("Incremental sync finished with no changes, durationMs={}",
                    Duration.between(now, finished).toMillis());
            }
        } catch (RuntimeException ex) {
            Instant failedAt = clock.instant();
            log.warn("Incremental sync failed after {} ms: {}",
                Duration.between(now, failedAt).toMillis(), errorText(ex));
            try {
                checkpoints.saveRunResult(SYNC_NAME, failedAt, "FAILED", truncate(errorText(ex), 1024), failedAt);
            } catch (RuntimeException recordEx) {
                ex.addSuppressed(recordEx);
            }
            throw ex;
        } finally {
            try {
                locks.release(lockName, owner);
            } catch (RuntimeException ex) {
                log.warn("Failed to release maintenance lock {}", lockName, ex);
            }
        }
    }

    public SyncCheckpoint getStatus() {
        return checkpoints.find(SYNC_NAME)
            .orElseThrow(() -> new IllegalStateException("Sync checkpoint is missing: " + SYNC_NAME));
    }

    private static String errorText(RuntimeException ex) {
        return ex.getMessage() == null || ex.getMessage().isBlank()
            ? ex.getClass().getSimpleName()
            : ex.getMessage();
    }

    private static String truncate(String value, int maxLength) {
        return value == null || value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
