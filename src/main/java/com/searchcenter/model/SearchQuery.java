package com.searchcenter.model;

import java.util.List;

public record SearchQuery(
    String query,
    List<String> categories,
    List<String> statuses,
    List<String> tags,
    SortOption sort,
    int page,
    int size
) {
}
