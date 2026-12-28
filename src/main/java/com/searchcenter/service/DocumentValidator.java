package com.searchcenter.service;

import com.searchcenter.dto.DocumentCommand;
import com.searchcenter.exception.InvalidRequestException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class DocumentValidator {
    private static final Pattern ID_PATTERN = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
    private static final int MAX_TITLE_LENGTH = 512;
    private static final int MAX_CONTENT_LENGTH = 1_000_000;
    private static final int MAX_CATEGORY_LENGTH = 64;
    private static final int MAX_TAGS = 20;
    private static final int MAX_TAG_LENGTH = 50;
    private static final int MAX_STATUS_LENGTH = 32;
    private static final int MAX_ATTRIBUTE_KEYS = 50;
    private static final int MAX_ATTRIBUTE_KEY_LENGTH = 64;
    private static final int MAX_ATTRIBUTE_STRING_LENGTH = 1024;

    public DocumentCommand validate(String id, DocumentCommand command) {
        validateId(id);
        if (command == null) {
            throw new InvalidRequestException("Request body is required");
        }
        String title = requireText(command.title(), "title", MAX_TITLE_LENGTH);
        String content = requireText(command.content(), "content", MAX_CONTENT_LENGTH);
        String category = normalizeCategory(command.category());
        List<String> tags = normalizeTags(command.tags());
        String status = requireText(command.status(), "status", MAX_STATUS_LENGTH).trim();
        Map<String, Object> attributes = normalizeAttributes(command.attributes());
        return new DocumentCommand(title.trim(), content, category, tags, status, attributes);
    }

    private void validateId(String id) {
        if (id == null || !ID_PATTERN.matcher(id).matches()) {
            throw new InvalidRequestException("id must match [A-Za-z0-9._:-]{1,64}");
        }
    }

    private String requireText(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new InvalidRequestException(field + " must not be blank");
        }
        if (value.length() > maxLength) {
            throw new InvalidRequestException(field + " must not exceed " + maxLength + " characters");
        }
        return value;
    }

    private String normalizeCategory(String category) {
        if (category == null) {
            return null;
        }
        String trimmed = category.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > MAX_CATEGORY_LENGTH) {
            throw new InvalidRequestException("category must not exceed " + MAX_CATEGORY_LENGTH + " characters");
        }
        return trimmed;
    }

    private List<String> normalizeTags(List<String> tags) {
        if (tags == null) {
            return List.of();
        }
        if (tags.size() > MAX_TAGS) {
            throw new InvalidRequestException("tags must not contain more than " + MAX_TAGS + " items");
        }
        List<String> normalized = new ArrayList<>(tags.size());
        for (String tag : tags) {
            if (tag == null || tag.isBlank()) {
                throw new InvalidRequestException("tags must not contain blank items");
            }
            String trimmed = tag.trim();
            if (trimmed.length() > MAX_TAG_LENGTH) {
                throw new InvalidRequestException("each tag must not exceed " + MAX_TAG_LENGTH + " characters");
            }
            normalized.add(trimmed);
        }
        return List.copyOf(normalized);
    }

    private Map<String, Object> normalizeAttributes(Map<String, Object> attributes) {
        if (attributes == null) {
            return Map.of();
        }
        if (attributes.size() > MAX_ATTRIBUTE_KEYS) {
            throw new InvalidRequestException("attributes must not contain more than " + MAX_ATTRIBUTE_KEYS + " keys");
        }
        Map<String, Object> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : attributes.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                throw new InvalidRequestException("attribute keys must not be blank");
            }
            if (key.length() > MAX_ATTRIBUTE_KEY_LENGTH) {
                throw new InvalidRequestException("attribute keys must not exceed " + MAX_ATTRIBUTE_KEY_LENGTH + " characters");
            }
            validateAttributeValue(key, entry.getValue());
            normalized.put(key, entry.getValue());
        }
        return normalized;
    }

    private void validateAttributeValue(String key, Object value) {
        if (value == null || value instanceof Number || value instanceof Boolean) {
            return;
        }
        if (value instanceof String text) {
            if (text.length() > MAX_ATTRIBUTE_STRING_LENGTH) {
                throw new InvalidRequestException(
                    "attribute '" + key + "' string value must not exceed " + MAX_ATTRIBUTE_STRING_LENGTH + " characters");
            }
            return;
        }
        throw new InvalidRequestException(
            "attribute '" + key + "' must be a string, number, boolean or null");
    }
}
