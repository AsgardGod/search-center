package com.searchcenter.dto;

import java.util.List;

public record SearchFilters(List<String> categories, List<String> statuses, List<String> tags) {
}
