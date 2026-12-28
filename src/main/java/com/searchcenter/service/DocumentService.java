package com.searchcenter.service;

import com.searchcenter.dao.DocumentRepository;
import com.searchcenter.dto.DocumentCommand;
import com.searchcenter.entity.SearchDocument;
import com.searchcenter.exception.DocumentNotFoundException;
import java.time.Clock;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DocumentService {
    private final DocumentRepository repository;
    private final DocumentValidator validator;
    private final Clock clock;

    public DocumentService(DocumentRepository repository, DocumentValidator validator, Clock clock) {
        this.repository = repository;
        this.validator = validator;
        this.clock = clock;
    }

    @Transactional
    public SearchDocument upsert(String id, DocumentCommand command) {
        DocumentCommand normalized = validator.validate(id, command);
        Instant now = clock.instant();
        Instant createdAt = repository.findById(id).map(SearchDocument::createdAt).orElse(now);
        SearchDocument document = new SearchDocument(
            id,
            normalized.title(),
            normalized.content(),
            normalized.category(),
            normalized.tags(),
            normalized.status(),
            normalized.attributes(),
            false,
            createdAt,
            now
        );
        repository.save(document);
        return document;
    }

    public SearchDocument get(String id) {
        return repository.findById(id)
            .filter(document -> !document.deleted())
            .orElseThrow(() -> new DocumentNotFoundException("Document not found: " + id));
    }

    @Transactional
    public void delete(String id) {
        SearchDocument existing = repository.findById(id)
            .orElseThrow(() -> new DocumentNotFoundException("Document not found: " + id));
        if (existing.deleted()) {
            return;
        }
        SearchDocument deleted = new SearchDocument(
            existing.id(),
            existing.title(),
            existing.content(),
            existing.category(),
            existing.tags(),
            existing.status(),
            existing.attributes(),
            true,
            existing.createdAt(),
            clock.instant()
        );
        repository.save(deleted);
    }
}
