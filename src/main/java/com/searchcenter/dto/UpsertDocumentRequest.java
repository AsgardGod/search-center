package com.searchcenter.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

public record UpsertDocumentRequest(
    @NotBlank @Size(max = 512) String title,
    @NotBlank @Size(max = 1_000_000) String content,
    @Size(max = 64) String category,
    @Size(max = 20) List<@NotBlank @Size(max = 50) String> tags,
    @NotBlank @Size(max = 32) String status,
    Map<String, Object> attributes
) {
}
