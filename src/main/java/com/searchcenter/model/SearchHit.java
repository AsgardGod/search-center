package com.searchcenter.model;

import com.searchcenter.entity.SearchDocument;
import java.util.List;
import java.util.Map;

public record SearchHit(
    SearchDocument document,
    Double score,
    Map<String, List<String>> highlights
) {
}
