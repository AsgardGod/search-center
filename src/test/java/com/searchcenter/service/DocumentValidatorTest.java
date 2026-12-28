package com.searchcenter.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.searchcenter.dto.DocumentCommand;
import com.searchcenter.exception.InvalidRequestException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DocumentValidatorTest {
    private final DocumentValidator validator = new DocumentValidator();

    private DocumentCommand validCommand() {
        return new DocumentCommand("标题", "正文", "技术", List.of("搜索"), "PUBLISHED", Map.of("year", 2026));
    }

    @Test
    void acceptsValidDocumentAndNormalizesOptionalFields() {
        DocumentCommand normalized = validator.validate("doc-1", new DocumentCommand(
            "  标题  ", "正文", "   ", List.of(" 搜索 ", "Java"), " PUBLISHED ", null));

        assertThat(normalized.title()).isEqualTo("标题");
        assertThat(normalized.content()).isEqualTo("正文");
        assertThat(normalized.category()).isNull();
        assertThat(normalized.tags()).containsExactly("搜索", "Java");
        assertThat(normalized.status()).isEqualTo("PUBLISHED");
        assertThat(normalized.attributes()).isEmpty();
    }

    @Test
    void rejectsInvalidIds() {
        assertThatThrownBy(() -> validator.validate("bad id", validCommand()))
            .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate("a".repeat(65), validCommand()))
            .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate(null, validCommand()))
            .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void rejectsInvalidTitleAndContent() {
        assertThatThrownBy(() -> validator.validate("doc-1",
            new DocumentCommand("  ", "正文", null, null, "PUBLISHED", null)))
            .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate("doc-1",
            new DocumentCommand("a".repeat(513), "正文", null, null, "PUBLISHED", null)))
            .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate("doc-1",
            new DocumentCommand("标题", " ", null, null, "PUBLISHED", null)))
            .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate("doc-1",
            new DocumentCommand("标题", "a".repeat(1_000_001), null, null, "PUBLISHED", null)))
            .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void rejectsInvalidCategoryStatusAndTags() {
        assertThatThrownBy(() -> validator.validate("doc-1",
            new DocumentCommand("标题", "正文", "c".repeat(65), null, "PUBLISHED", null)))
            .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate("doc-1",
            new DocumentCommand("标题", "正文", null, null, " ", null)))
            .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate("doc-1",
            new DocumentCommand("标题", "正文", null, null, "s".repeat(33), null)))
            .isInstanceOf(InvalidRequestException.class);
        List<String> tooManyTags = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            tooManyTags.add("t" + i);
        }
        assertThatThrownBy(() -> validator.validate("doc-1",
            new DocumentCommand("标题", "正文", null, tooManyTags, "PUBLISHED", null)))
            .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate("doc-1",
            new DocumentCommand("标题", "正文", null, List.of("ok", " "), "PUBLISHED", null)))
            .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate("doc-1",
            new DocumentCommand("标题", "正文", null, List.of("t".repeat(51)), "PUBLISHED", null)))
            .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void acceptsPrimitiveAttributesAndRejectsNestedStructures() {
        Map<String, Object> valid = new HashMap<>();
        valid.put("text", "value");
        valid.put("number", 42);
        valid.put("flag", true);
        valid.put("empty", null);
        assertThat(validator.validate("doc-1",
            new DocumentCommand("标题", "正文", null, null, "PUBLISHED", valid)).attributes())
            .containsEntry("text", "value")
            .containsEntry("number", 42)
            .containsEntry("flag", true)
            .containsKey("empty");

        assertThatThrownBy(() -> validator.validate("doc-1",
            new DocumentCommand("标题", "正文", null, null, "PUBLISHED", Map.of("nested", Map.of("a", 1)))))
            .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate("doc-1",
            new DocumentCommand("标题", "正文", null, null, "PUBLISHED", Map.of("list", List.of("a")))))
            .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate("doc-1",
            new DocumentCommand("标题", "正文", null, null, "PUBLISHED", Map.of("long", "v".repeat(1025)))))
            .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate("doc-1",
            new DocumentCommand("标题", "正文", null, null, "PUBLISHED", Map.of("k".repeat(65), "v"))))
            .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void rejectsTooManyAttributeKeys() {
        Map<String, Object> tooMany = new HashMap<>();
        for (int i = 0; i < 51; i++) {
            tooMany.put("k" + i, i);
        }
        assertThatThrownBy(() -> validator.validate("doc-1",
            new DocumentCommand("标题", "正文", null, null, "PUBLISHED", tooMany)))
            .isInstanceOf(InvalidRequestException.class);
    }
}
