package com.searchcenter.dto;

import com.searchcenter.entity.SearchDocument;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public record DocumentResponse(
    String id,
    String title,
    String content,
    String category,
    List<String> tags,
    String status,
    Map<String, Object> attributes,
    Instant createdAt,
    Instant updatedAt
) {
    public static DocumentResponse from(SearchDocument document) {
        return new DocumentResponse(
            document.id(),
            document.title(),
            document.content(),
            document.category(),
            document.tags(),
            document.status(),
            document.attributes(),
            document.createdAt(),
            document.updatedAt()
        );
    }
}
