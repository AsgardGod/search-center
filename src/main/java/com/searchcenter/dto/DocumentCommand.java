package com.searchcenter.dto;

import java.util.List;
import java.util.Map;

public record DocumentCommand(
    String title,
    String content,
    String category,
    List<String> tags,
    String status,
    Map<String, Object> attributes
) {
}
