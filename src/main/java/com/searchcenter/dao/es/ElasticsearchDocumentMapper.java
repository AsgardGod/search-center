package com.searchcenter.dao.es;

import com.searchcenter.exception.SearchIndexException;
import com.searchcenter.entity.SearchDocument;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class ElasticsearchDocumentMapper {

    public Map<String, Object> toSource(SearchDocument document) {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("id", document.id());
        source.put("title", document.title());
        source.put("content", document.content());
        source.put("category", document.category());
        source.put("tags", document.tags());
        source.put("status", document.status());
        source.put("attributes", document.attributes());
        source.put("createdAt", document.createdAt().toString());
        source.put("updatedAt", document.updatedAt().toString());
        return source;
    }

    public SearchDocument fromSource(String id, Map<String, Object> source) {
        if (source == null) {
            throw new SearchIndexException("Document source is missing for id " + id);
        }
        return new SearchDocument(
            id,
            asString(source.get("title")),
            asString(source.get("content")),
            source.get("category") instanceof String category ? category : null,
            asStringList(source.get("tags")),
            asString(source.get("status")),
            asMap(source.get("attributes")),
            false,
            parseInstant(source.get("createdAt")),
            parseInstant(source.get("updatedAt"))
        );
    }

    private static String asString(Object value) {
        return value == null ? null : value.toString();
    }

    private static List<String> asStringList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (Object item : list) {
            if (item != null) {
                result.add(item.toString());
            }
        }
        return List.copyOf(result);
    }

    private static Map<String, Object> asMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, item) -> {
            if (key != null) {
                result.put(key.toString(), item);
            }
        });
        return result;
    }

    private static Instant parseInstant(Object value) {
        if (value == null) {
            return Instant.EPOCH;
        }
        try {
            return Instant.parse(value.toString());
        } catch (RuntimeException ex) {
            throw new SearchIndexException("Invalid timestamp in search document: " + value, ex);
        }
    }
}
