package com.searchcenter.dto;

import com.searchcenter.model.AggregationBucket;
import com.searchcenter.model.SearchHit;
import com.searchcenter.model.SearchResult;
import java.util.List;
import java.util.Map;

public record SearchResponse(
    long total,
    int page,
    int size,
    List<SearchItemResponse> items,
    AggregationsResponse aggregations
) {
    public static SearchResponse from(SearchResult result) {
        Map<String, List<AggregationBucket>> aggregations = result.aggregations() == null
            ? Map.of()
            : result.aggregations();
        List<SearchItemResponse> items = result.items() == null
            ? List.of()
            : result.items().stream().map(SearchItemResponse::from).toList();
        return new SearchResponse(
            result.total(),
            result.page(),
            result.size(),
            items,
            new AggregationsResponse(
                buckets(aggregations.get("categories")),
                buckets(aggregations.get("statuses")),
                buckets(aggregations.get("tags"))
            )
        );
    }

    private static List<AggregationBucketResponse> buckets(List<AggregationBucket> source) {
        if (source == null) {
            return List.of();
        }
        return source.stream()
            .map(bucket -> new AggregationBucketResponse(bucket.key(), bucket.docCount()))
            .toList();
    }
}
