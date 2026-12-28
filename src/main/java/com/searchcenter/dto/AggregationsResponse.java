package com.searchcenter.dto;

import java.util.List;

public record AggregationsResponse(
    List<AggregationBucketResponse> categories,
    List<AggregationBucketResponse> statuses,
    List<AggregationBucketResponse> tags
) {
}
