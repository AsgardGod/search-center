package com.searchcenter.dao;

import com.searchcenter.entity.SearchDocument;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface DocumentRepository {
    Optional<SearchDocument> findById(String id);

    void save(SearchDocument document);

    List<SearchDocument> findChangedAfter(Instant fromTime, String fromId, int limit);

    List<SearchDocument> findActiveAfterId(String lastId, int limit);

    long countActive();
}
