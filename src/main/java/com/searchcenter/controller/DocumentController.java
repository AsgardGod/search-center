package com.searchcenter.controller;

import com.searchcenter.dto.DocumentResponse;
import com.searchcenter.dto.UpsertDocumentRequest;
import com.searchcenter.dto.DocumentCommand;
import com.searchcenter.service.DocumentService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/documents")
public class DocumentController {
    private final DocumentService service;

    public DocumentController(DocumentService service) {
        this.service = service;
    }

    @PutMapping("/{id}")
    public DocumentResponse upsert(@PathVariable("id") String id, @Valid @RequestBody UpsertDocumentRequest req) {
        return DocumentResponse.from(service.upsert(id, new DocumentCommand(
            req.title(), req.content(), req.category(), req.tags(), req.status(), req.attributes())));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("id") String id) {
        service.delete(id);
    }

    @GetMapping("/{id}")
    public DocumentResponse get(@PathVariable("id") String id) {
        return DocumentResponse.from(service.get(id));
    }
}
