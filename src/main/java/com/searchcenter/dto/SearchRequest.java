package com.searchcenter.dto;

import com.searchcenter.model.SortOption;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

public record SearchRequest(
    @Size(max = 500) String query,
    SearchFilters filters,
    SortOption sort,
    @Min(1) Integer page,
    @Min(1) @Max(100) Integer size
) {
}
