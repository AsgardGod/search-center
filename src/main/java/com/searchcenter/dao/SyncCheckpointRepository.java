package com.searchcenter.dao;

import com.searchcenter.entity.SyncCheckpoint;
import java.time.Instant;
import java.util.Optional;

public interface SyncCheckpointRepository {
    Optional<SyncCheckpoint> find(String syncName);

    void saveProgress(String syncName, Instant lastUpdatedAt, String lastId, Instant updatedAt);

    void saveRunResult(String syncName, Instant lastRunAt, String status, String error, Instant updatedAt);
}
