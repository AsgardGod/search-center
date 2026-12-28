package com.searchcenter.service;

import com.searchcenter.exception.InvalidRequestException;
import com.searchcenter.model.SearchQuery;
import com.searchcenter.model.SearchResult;
import com.searchcenter.model.SortOption;
import com.searchcenter.dao.SearchIndexRepository;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

@Service
public class SearchService {
    private static final int MAX_SIZE = 100;
    private static final long MAX_WINDOW = 10_000L;

    private final SearchIndexRepository searchIndex;

    public SearchService(SearchIndexRepository searchIndex) {
        this.searchIndex = searchIndex;
    }

    public SearchResult search(SearchQuery query) {
        if (query.page() < 1 || query.size() < 1 || query.size() > MAX_SIZE) {
            throw new InvalidRequestException("page must be >= 1 and size must be between 1 and " + MAX_SIZE);
        }
        if ((long) query.page() * query.size() > MAX_WINDOW) {
            throw new InvalidRequestException("page * size must not exceed " + MAX_WINDOW);
        }
        String text = query.query() == null ? "" : query.query().trim();
        SortOption sort = query.sort();
        if (sort == null) {
            sort = text.isEmpty() ? SortOption.UPDATED_AT_DESC : SortOption.RELEVANCE;
        } else if (sort == SortOption.RELEVANCE && text.isEmpty()) {
            throw new InvalidRequestException("RELEVANCE sort requires a non-blank query");
        }
        SearchQuery normalized = new SearchQuery(
            text,
            clean(query.categories()),
            clean(query.statuses()),
            clean(query.tags()),
            sort,
            query.page(),
            query.size()
        );
        return searchIndex.search(normalized);
    }

    private List<String> clean(List<String> values) {
        if (values == null) {
            return List.of();
        }
        return values.stream()
            .filter(Objects::nonNull)
            .map(String::trim)
            .filter(value -> !value.isEmpty())
            .toList();
    }
}
