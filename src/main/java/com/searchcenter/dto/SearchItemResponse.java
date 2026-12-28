package com.searchcenter.dto;

import com.searchcenter.entity.SearchDocument;
import com.searchcenter.model.SearchHit;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public record SearchItemResponse(
    String id,
    String title,
    String content,
    String category,
    List<String> tags,
    String status,
    Map<String, Object> attributes,
    Instant createdAt,
    Instant updatedAt,
    Double score,
    Map<String, List<String>> highlights
) {
    public static SearchItemResponse from(SearchHit hit) {
        SearchDocument document = hit.document();
        return new SearchItemResponse(
            document.id(),
            document.title(),
            document.content(),
            document.category(),
            document.tags(),
            document.status(),
            document.attributes(),
            document.createdAt(),
            document.updatedAt(),
            hit.score(),
            hit.highlights() == null ? Map.of() : hit.highlights()
        );
    }
}
