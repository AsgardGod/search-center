package com.searchcenter.dao.impl;

import com.searchcenter.entity.ReindexJob;
import com.searchcenter.entity.ReindexStatus;
import com.searchcenter.dao.ReindexJobRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcReindexJobRepository implements ReindexJobRepository {
    private static final String COLUMNS = """
        id, status, target_index, previous_index, total_docs, processed_docs, failed_docs,
        error_message, created_at, started_at, finished_at, updated_at
        """;

    private final JdbcClient jdbc;

    public JdbcReindexJobRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void save(ReindexJob job) {
        String error = truncate(job.errorMessage(), 2048);
        jdbc.sql("""
                INSERT INTO reindex_job (
                  id, status, target_index, previous_index, total_docs, processed_docs, failed_docs,
                  error_message, created_at, started_at, finished_at, updated_at
                )
                VALUES (
                  :id, :status, :targetIndex, :previousIndex, :totalDocs, :processedDocs, :failedDocs,
                  :errorMessage, :createdAt, :startedAt, :finishedAt, :updatedAt
                ) AS new
                ON DUPLICATE KEY UPDATE
                  status = new.status,
                  target_index = new.target_index,
                  previous_index = new.previous_index,
                  total_docs = new.total_docs,
                  processed_docs = new.processed_docs,
                  failed_docs = new.failed_docs,
                  error_message = new.error_message,
                  started_at = new.started_at,
                  finished_at = new.finished_at,
                  updated_at = new.updated_at
                """)
            .param("id", job.id())
            .param("status", job.status().name())
            .param("targetIndex", job.targetIndex(), Types.VARCHAR)
            .param("previousIndex", job.previousIndex(), Types.VARCHAR)
            .param("totalDocs", job.totalDocs(), Types.BIGINT)
            .param("processedDocs", job.processedDocs())
            .param("failedDocs", job.failedDocs())
            .param("errorMessage", error, Types.VARCHAR)
            .param("createdAt", Timestamp.from(job.createdAt()))
            .param("startedAt", toTimestamp(job.startedAt()), Types.TIMESTAMP)
            .param("finishedAt", toTimestamp(job.finishedAt()), Types.TIMESTAMP)
            .param("updatedAt", Timestamp.from(job.updatedAt()))
            .update();
    }

    @Override
    public Optional<ReindexJob> findById(String id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM reindex_job WHERE id = :id")
            .param("id", id)
            .query(this::mapRow)
            .optional();
    }

    @Override
    public Optional<ReindexJob> findActive() {
        return jdbc.sql("SELECT " + COLUMNS + """
                 FROM reindex_job
                WHERE status IN ('PENDING', 'RUNNING', 'SWAPPING')
                ORDER BY created_at DESC, id DESC
                LIMIT 1
                """)
            .query(this::mapRow)
            .optional();
    }

    private ReindexJob mapRow(ResultSet rs, int rowNum) throws SQLException {
        long total = rs.getLong("total_docs");
        Long totalDocs = rs.wasNull() ? null : total;
        return new ReindexJob(
            rs.getString("id"),
            ReindexStatus.valueOf(rs.getString("status")),
            rs.getString("target_index"),
            rs.getString("previous_index"),
            totalDocs,
            rs.getLong("processed_docs"),
            rs.getLong("failed_docs"),
            rs.getString("error_message"),
            rs.getTimestamp("created_at").toInstant(),
            toInstant(rs.getTimestamp("started_at")),
            toInstant(rs.getTimestamp("finished_at")),
            rs.getTimestamp("updated_at").toInstant()
        );
    }

    private static Timestamp toTimestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static String truncate(String value, int maxLength) {
        return value == null || value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
