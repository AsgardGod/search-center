package com.searchcenter.entity;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record SearchDocument(
    String id,
    String title,
    String content,
    String category,
    List<String> tags,
    String status,
    Map<String, Object> attributes,
    boolean deleted,
    Instant createdAt,
    Instant updatedAt
) {
}
