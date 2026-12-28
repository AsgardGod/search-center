package com.searchcenter.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.searchcenter.dao.DocumentRepository;
import com.searchcenter.dto.DocumentCommand;
import com.searchcenter.entity.SearchDocument;
import com.searchcenter.exception.DocumentNotFoundException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DocumentServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-27T10:00:00.123Z");
    private static final Instant CREATED = Instant.parse("2026-12-01T00:00:00.000Z");

    @Mock
    private DocumentRepository repository;

    private DocumentService service;

    @BeforeEach
    void setUp() {
        service = new DocumentService(repository, new DocumentValidator(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createsNewDocumentWithClockTimestamps() {
        when(repository.findById("doc-1")).thenReturn(Optional.empty());
        DocumentCommand command = new DocumentCommand("标题", "正文", "技术", List.of("搜索"), "PUBLISHED", Map.of("year", 2026));

        SearchDocument saved = service.upsert("doc-1", command);

        assertThat(saved.createdAt()).isEqualTo(NOW);
        assertThat(saved.updatedAt()).isEqualTo(NOW);
        assertThat(saved.deleted()).isFalse();
        verify(repository).save(saved);
    }

    @Test
    void updatesExistingDocumentPreservingCreatedAtAndReactivatesSoftDeleted() {
        SearchDocument existing = new SearchDocument("doc-1", "旧标题", "旧正文", "技术",
            List.of("搜索"), "PUBLISHED", Map.of(), true, CREATED, CREATED.minusSeconds(60));
        when(repository.findById("doc-1")).thenReturn(Optional.of(existing));

        SearchDocument saved = service.upsert("doc-1",
            new DocumentCommand("新标题", "新正文", null, null, "DRAFT", null));

        assertThat(saved.createdAt()).isEqualTo(CREATED);
        assertThat(saved.updatedAt()).isEqualTo(NOW);
        assertThat(saved.deleted()).isFalse();
        assertThat(saved.title()).isEqualTo("新标题");
        assertThat(saved.tags()).isEmpty();
        assertThat(saved.attributes()).isEmpty();
        verify(repository).save(saved);
    }

    @Test
    void getReturnsActiveDocumentAndHidesDeleted() {
        SearchDocument active = new SearchDocument("doc-1", "标题", "正文", null,
            List.of(), "PUBLISHED", Map.of(), false, CREATED, CREATED);
        SearchDocument deleted = new SearchDocument("doc-2", "标题", "正文", null,
            List.of(), "PUBLISHED", Map.of(), true, CREATED, CREATED);
        when(repository.findById("doc-1")).thenReturn(Optional.of(active));
        when(repository.findById("doc-2")).thenReturn(Optional.of(deleted));
        when(repository.findById("missing")).thenReturn(Optional.empty());

        assertThat(service.get("doc-1")).isEqualTo(active);
        assertThatThrownBy(() -> service.get("doc-2")).isInstanceOf(DocumentNotFoundException.class);
        assertThatThrownBy(() -> service.get("missing")).isInstanceOf(DocumentNotFoundException.class);
    }

    @Test
    void deleteMarksActiveDocumentAsDeleted() {
        SearchDocument existing = new SearchDocument("doc-1", "标题", "正文", null,
            List.of(), "PUBLISHED", Map.of(), false, CREATED, CREATED);
        when(repository.findById("doc-1")).thenReturn(Optional.of(existing));

        service.delete("doc-1");

        ArgumentCaptor<SearchDocument> captor = ArgumentCaptor.forClass(SearchDocument.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().deleted()).isTrue();
        assertThat(captor.getValue().createdAt()).isEqualTo(CREATED);
        assertThat(captor.getValue().updatedAt()).isEqualTo(NOW);
    }

    @Test
    void deleteIsIdempotentForAlreadyDeletedDocument() {
        SearchDocument deleted = new SearchDocument("doc-1", "标题", "正文", null,
            List.of(), "PUBLISHED", Map.of(), true, CREATED, CREATED);
        when(repository.findById("doc-1")).thenReturn(Optional.of(deleted));

        service.delete("doc-1");

        verify(repository, never()).save(any());
    }

    @Test
    void deleteThrowsWhenDocumentDoesNotExist() {
        when(repository.findById("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.delete("missing")).isInstanceOf(DocumentNotFoundException.class);
    }
}
