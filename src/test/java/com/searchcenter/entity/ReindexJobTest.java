package com.searchcenter.entity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ReindexJobTest {
    private ReindexJob job(ReindexStatus status) {
        Instant now = Instant.parse("2026-12-27T00:00:00Z");
        return new ReindexJob("j1", status, null, null, null, 0, 0, null, now, null, null, now);
    }

    @Test
    void activeStatusesArePendingRunningAndSwapping() {
        assertThat(job(ReindexStatus.PENDING).isActive()).isTrue();
        assertThat(job(ReindexStatus.RUNNING).isActive()).isTrue();
        assertThat(job(ReindexStatus.SWAPPING).isActive()).isTrue();
        assertThat(job(ReindexStatus.SUCCEEDED).isActive()).isFalse();
        assertThat(job(ReindexStatus.FAILED).isActive()).isFalse();
    }
}
