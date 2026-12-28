package com.searchcenter.service;

import com.searchcenter.config.SearchCenterProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class SyncScheduler {
    private static final Logger log = LoggerFactory.getLogger(SyncScheduler.class);

    private final SyncService syncService;
    private final SearchCenterProperties properties;

    public SyncScheduler(SyncService syncService, SearchCenterProperties properties) {
        this.syncService = syncService;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${search-center.sync.fixed-delay-ms:5000}")
    public void run() {
        if (!properties.getSync().isEnabled()) {
            return;
        }
        try {
            syncService.syncOnce();
        } catch (RuntimeException ex) {
            log.error("Incremental sync failed", ex);
        }
    }
}
