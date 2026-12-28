package com.searchcenter.controller;

import com.searchcenter.dto.ReindexAcceptedResponse;
import com.searchcenter.dto.ReindexJobResponse;
import com.searchcenter.dto.SyncStatusResponse;
import com.searchcenter.service.ReindexService;
import com.searchcenter.service.SyncService;
import com.searchcenter.entity.ReindexJob;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {
    private final ReindexService reindexService;
    private final SyncService syncService;

    public AdminController(ReindexService reindexService, SyncService syncService) {
        this.reindexService = reindexService;
        this.syncService = syncService;
    }

    @PostMapping("/reindex")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ReindexAcceptedResponse reindex() {
        ReindexJob job = reindexService.trigger();
        return new ReindexAcceptedResponse(job.id(), job.status().name());
    }

    @GetMapping("/reindex/{jobId}")
    public ReindexJobResponse reindexStatus(@PathVariable("jobId") String jobId) {
        return ReindexJobResponse.from(reindexService.getJob(jobId));
    }

    @GetMapping("/sync/status")
    public SyncStatusResponse syncStatus() {
        return SyncStatusResponse.from(syncService.getStatus());
    }
}
