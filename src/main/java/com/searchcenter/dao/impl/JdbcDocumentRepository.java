package com.searchcenter.dao.impl;

import com.searchcenter.entity.SearchDocument;
import com.searchcenter.dao.DocumentRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
public class JdbcDocumentRepository implements DocumentRepository {
    private static final TypeReference<List<String>> TAGS = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> ATTRIBUTES = new TypeReference<>() {};
    private static final String COLUMNS =
        "id, title, content, category, tags, status, attributes, deleted, created_at, updated_at";

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    public JdbcDocumentRepository(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public Optional<SearchDocument> findById(String id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM search_document WHERE id = :id")
            .param("id", id)
            .query(this::mapRow)
            .optional();
    }

    @Override
    public void save(SearchDocument d) {
        jdbc.sql("""
                INSERT INTO search_document (id, title, content, category, tags, status, attributes, deleted, created_at, updated_at)
                VALUES (:id, :title, :content, :category, :tags, :status, :attributes, :deleted, :createdAt, :updatedAt) AS new
                ON DUPLICATE KEY UPDATE
                  title = new.title,
                  content = new.content,
                  category = new.category,
                  tags = new.tags,
                  status = new.status,
                  attributes = new.attributes,
                  deleted = new.deleted,
                  updated_at = new.updated_at
                """)
            .param("id", d.id())
            .param("title", d.title())
            .param("content", d.content())
            .param("category", d.category(), Types.VARCHAR)
            .param("tags", objectMapper.writeValueAsString(d.tags()))
            .param("status", d.status())
            .param("attributes", objectMapper.writeValueAsString(d.attributes()))
            .param("deleted", d.deleted())
            .param("createdAt", Timestamp.from(d.createdAt()))
            .param("updatedAt", Timestamp.from(d.updatedAt()))
            .update();
    }

    @Override
    public List<SearchDocument> findChangedAfter(Instant fromTime, String fromId, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + """

                FROM search_document
                WHERE updated_at > :fromTime OR (updated_at = :fromTime AND id > :fromId)
                ORDER BY updated_at ASC, id ASC
                LIMIT :limit
                """)
            .param("fromTime", Timestamp.from(fromTime))
            .param("fromId", fromId)
            .param("limit", limit)
            .query(this::mapRow)
            .list();
    }

    @Override
    public List<SearchDocument> findActiveAfterId(String lastId, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + """

                FROM search_document
                WHERE deleted = 0 AND id > :lastId
                ORDER BY id ASC
                LIMIT :limit
                """)
            .param("lastId", lastId)
            .param("limit", limit)
            .query(this::mapRow)
            .list();
    }

    @Override
    public long countActive() {
        return jdbc.sql("SELECT COUNT(*) FROM search_document WHERE deleted = 0")
            .query(Long.class)
            .single();
    }

    private SearchDocument mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new SearchDocument(
            rs.getString("id"),
            rs.getString("title"),
            rs.getString("content"),
            rs.getString("category"),
            objectMapper.readValue(rs.getString("tags"), TAGS),
            rs.getString("status"),
            objectMapper.readValue(rs.getString("attributes"), ATTRIBUTES),
            rs.getBoolean("deleted"),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("updated_at").toInstant()
        );
    }
}
