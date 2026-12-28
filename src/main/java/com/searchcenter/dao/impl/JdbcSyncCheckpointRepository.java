package com.searchcenter.dao.impl;

import com.searchcenter.entity.SyncCheckpoint;
import com.searchcenter.dao.SyncCheckpointRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcSyncCheckpointRepository implements SyncCheckpointRepository {
    private static final String COLUMNS =
        "sync_name, last_updated_at, last_id, last_run_at, last_status, last_error, updated_at";

    private final JdbcClient jdbc;

    public JdbcSyncCheckpointRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<SyncCheckpoint> find(String syncName) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM sync_checkpoint WHERE sync_name = :name")
            .param("name", syncName)
            .query(this::mapRow)
            .optional();
    }

    @Override
    public void saveProgress(String syncName, Instant lastUpdatedAt, String lastId, Instant updatedAt) {
        jdbc.sql("""
                UPDATE sync_checkpoint
                SET last_updated_at = :lastUpdatedAt, last_id = :lastId, updated_at = :updatedAt
                WHERE sync_name = :name
                """)
            .param("lastUpdatedAt", Timestamp.from(lastUpdatedAt))
            .param("lastId", lastId)
            .param("updatedAt", Timestamp.from(updatedAt))
            .param("name", syncName)
            .update();
    }

    @Override
    public void saveRunResult(String syncName, Instant lastRunAt, String status, String error, Instant updatedAt) {
        String truncated = error == null || error.length() <= 1024 ? error : error.substring(0, 1024);
        jdbc.sql("""
                UPDATE sync_checkpoint
                SET last_run_at = :lastRunAt, last_status = :status, last_error = :error, updated_at = :updatedAt
                WHERE sync_name = :name
                """)
            .param("lastRunAt", Timestamp.from(lastRunAt))
            .param("status", status)
            .param("error", truncated, Types.VARCHAR)
            .param("updatedAt", Timestamp.from(updatedAt))
            .param("name", syncName)
            .update();
    }

    private SyncCheckpoint mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new SyncCheckpoint(
            rs.getString("sync_name"),
            toInstant(rs.getTimestamp("last_updated_at")),
            rs.getString("last_id"),
            toInstant(rs.getTimestamp("last_run_at")),
            rs.getString("last_status"),
            rs.getString("last_error"),
            toInstant(rs.getTimestamp("updated_at"))
        );
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
