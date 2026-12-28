package com.searchcenter.model;

import java.util.List;
import java.util.Map;

public record SearchResult(
    long total,
    int page,
    int size,
    List<SearchHit> items,
    Map<String, List<AggregationBucket>> aggregations
) {
}
