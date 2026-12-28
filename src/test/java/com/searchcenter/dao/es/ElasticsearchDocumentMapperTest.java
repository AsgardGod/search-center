package com.searchcenter.dao.es;

import static org.assertj.core.api.Assertions.assertThat;

import com.searchcenter.entity.SearchDocument;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ElasticsearchDocumentMapperTest {
    private final ElasticsearchDocumentMapper mapper = new ElasticsearchDocumentMapper();

    @Test
    void mapsDocumentToSourceWithIsoUtcDates() {
        Instant t = Instant.parse("2026-12-27T08:00:00.123Z");
        SearchDocument doc = new SearchDocument("doc-1", "标题", "正文", "技术",
            List.of("搜索"), "PUBLISHED", Map.of("author", "张三"), false, t, t);

        Map<String, Object> source = mapper.toSource(doc);

        assertThat(source)
            .containsEntry("id", "doc-1")
            .containsEntry("title", "标题")
            .containsEntry("category", "技术")
            .containsEntry("status", "PUBLISHED")
            .containsEntry("createdAt", "2026-12-27T08:00:00.123Z")
            .containsEntry("updatedAt", "2026-12-27T08:00:00.123Z")
            .doesNotContainKey("deleted");
    }

    @Test
    void parsesSourceBackIntoDocument() {
        Map<String, Object> source = Map.of(
            "id", "doc-1", "title", "标题", "content", "正文", "category", "技术",
            "tags", List.of("搜索"), "status", "PUBLISHED", "attributes", Map.of("author", "张三"),
            "createdAt", "2026-12-27T08:00:00Z", "updatedAt", "2026-12-27T08:00:00Z");

        SearchDocument doc = mapper.fromSource("doc-1", source);

        assertThat(doc.id()).isEqualTo("doc-1");
        assertThat(doc.tags()).containsExactly("搜索");
        assertThat(doc.attributes()).containsEntry("author", "张三");
        assertThat(doc.deleted()).isFalse();
        assertThat(doc.createdAt()).isEqualTo(Instant.parse("2026-12-27T08:00:00Z"));
    }
}
