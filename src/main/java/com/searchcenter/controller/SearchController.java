package com.searchcenter.controller;

import com.searchcenter.dto.SearchFilters;
import com.searchcenter.dto.SearchRequest;
import com.searchcenter.dto.SearchResponse;
import com.searchcenter.service.SearchService;
import com.searchcenter.model.SearchQuery;
import com.searchcenter.model.SearchResult;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/search")
public class SearchController {
    private final SearchService service;

    public SearchController(SearchService service) {
        this.service = service;
    }

    @PostMapping
    public SearchResponse search(@Valid @RequestBody SearchRequest req) {
        SearchFilters filters = req.filters() == null ? new SearchFilters(null, null, null) : req.filters();
        SearchResult result = service.search(new SearchQuery(
            req.query(),
            filters.categories(),
            filters.statuses(),
            filters.tags(),
            req.sort(),
            req.page() == null ? 1 : req.page(),
            req.size() == null ? 10 : req.size()
        ));
        return SearchResponse.from(result);
    }
}
