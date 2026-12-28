package com.searchcenter.dao;

import com.searchcenter.entity.SearchDocument;
import com.searchcenter.model.SearchQuery;
import com.searchcenter.model.SearchResult;
import java.time.Instant;
import java.util.List;

public interface SearchIndexRepository {
    void ensureIndexReady();

    String createVersionedIndex(Instant now);

    void bulkIndex(String indexOrAlias, List<SearchDocument> documents);

    void deleteAll(String indexOrAlias, List<String> ids);

    long refreshAndCount(String physicalIndex);

    String swapAliasTo(String newIndex, Instant now);

    void deleteIndex(String indexName);

    SearchResult search(SearchQuery query);
}
