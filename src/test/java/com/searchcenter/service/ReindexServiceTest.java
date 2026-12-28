package com.searchcenter.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.searchcenter.config.SearchCenterProperties;
import com.searchcenter.exception.ReindexConflictException;
import com.searchcenter.exception.ReindexJobNotFoundException;
import com.searchcenter.entity.ReindexJob;
import com.searchcenter.entity.ReindexStatus;
import com.searchcenter.dao.JobLockRepository;
import com.searchcenter.dao.ReindexJobRepository;
import com.searchcenter.dao.SearchIndexRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ReindexServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-27T10:00:00.000Z");
    private static final Instant CREATED = Instant.parse("2026-12-27T09:00:00.000Z");
    private static final String LOCK = "search_index_maintenance";
    private static final Duration LEASE = Duration.ofSeconds(60);

    @Mock
    private JobLockRepository locks;
    @Mock
    private ReindexJobRepository jobs;
    @Mock
    private SearchIndexRepository searchIndex;
    @Mock
    private ReindexWorker worker;
    @Mock
    private Executor executor;

    private ReindexService service;

    @BeforeEach
    void setUp() {
        SearchCenterProperties properties = new SearchCenterProperties();
        service = new ReindexService(properties, Clock.fixed(NOW, ZoneOffset.UTC), locks, jobs, searchIndex, worker, executor);
    }

    @Test
    void returnsConflictWhenMaintenanceLockIsHeld() {
        when(locks.tryAcquire(eq(LOCK), anyString(), eq(NOW), eq(LEASE))).thenReturn(false);

        assertThatThrownBy(() -> service.trigger()).isInstanceOf(ReindexConflictException.class);

        verify(jobs, never()).findActive();
        verify(executor, never()).execute(any());
        verify(locks, never()).release(anyString(), anyString());
    }

    @Test
    void createsPendingJobAndSubmitsWorker() {
        when(locks.tryAcquire(eq(LOCK), anyString(), eq(NOW), eq(LEASE))).thenReturn(true);
        when(jobs.findActive()).thenReturn(Optional.empty());

        ReindexJob job = service.trigger();

        assertThat(job.status()).isEqualTo(ReindexStatus.PENDING);
        assertThat(job.id()).isNotBlank();
        assertThat(job.createdAt()).isEqualTo(NOW);
        verify(jobs).save(job);
        ArgumentCaptor<Runnable> runnable = ArgumentCaptor.forClass(Runnable.class);
        verify(executor).execute(runnable.capture());
        verify(locks, never()).release(anyString(), anyString());

        runnable.getValue().run();
        verify(worker).execute(job.id(), "reindex:" + job.id());
    }

    @Test
    void recoversStaleActiveJobBeforeStartingNewOne() {
        ReindexJob stale = new ReindexJob("stale-1", ReindexStatus.RUNNING, "search_documents_v_old", null,
            10L, 5L, 0L, null, CREATED, CREATED, null, CREATED);
        when(locks.tryAcquire(eq(LOCK), anyString(), eq(NOW), eq(LEASE))).thenReturn(true);
        when(jobs.findActive()).thenReturn(Optional.of(stale));

        ReindexJob job = service.trigger();

        ArgumentCaptor<ReindexJob> captor = ArgumentCaptor.forClass(ReindexJob.class);
        verify(jobs, org.mockito.Mockito.times(2)).save(captor.capture());
        List<ReindexJob> saved = captor.getAllValues();
        ReindexJob recovered = saved.get(0);
        assertThat(recovered.id()).isEqualTo("stale-1");
        assertThat(recovered.status()).isEqualTo(ReindexStatus.FAILED);
        assertThat(recovered.errorMessage()).contains("stale");
        assertThat(recovered.finishedAt()).isEqualTo(NOW);
        assertThat(saved.get(1).id()).isEqualTo(job.id());
        assertThat(saved.get(1).status()).isEqualTo(ReindexStatus.PENDING);
        verify(searchIndex).deleteIndex("search_documents_v_old");
        verify(executor).execute(any(Runnable.class));
    }

    @Test
    void doesNotDeleteTargetOfStaleSwappingJobInCaseAliasAlreadyPointsToIt() {
        ReindexJob stale = new ReindexJob("stale-swap", ReindexStatus.SWAPPING, "search_documents_v_live", null,
            10L, 10L, 0L, null, CREATED, CREATED, null, CREATED);
        when(locks.tryAcquire(eq(LOCK), anyString(), eq(NOW), eq(LEASE))).thenReturn(true);
        when(jobs.findActive()).thenReturn(Optional.of(stale));

        ReindexJob job = service.trigger();

        verify(searchIndex, never()).deleteIndex(anyString());
        ArgumentCaptor<ReindexJob> captor = ArgumentCaptor.forClass(ReindexJob.class);
        verify(jobs, org.mockito.Mockito.times(2)).save(captor.capture());
        assertThat(captor.getAllValues().get(0).status()).isEqualTo(ReindexStatus.FAILED);
        assertThat(captor.getAllValues().get(1).id()).isEqualTo(job.id());
        assertThat(captor.getAllValues().get(1).status()).isEqualTo(ReindexStatus.PENDING);
    }

    @Test
    void releasesLockWhenSavingJobFails() {
        when(locks.tryAcquire(eq(LOCK), anyString(), eq(NOW), eq(LEASE))).thenReturn(true);
        when(jobs.findActive()).thenReturn(Optional.empty());
        doThrow(new RuntimeException("db down")).when(jobs).save(any());

        assertThatThrownBy(() -> service.trigger()).hasMessage("db down");

        verify(executor, never()).execute(any());
        verify(locks).release(eq(LOCK), anyString());
    }

    @Test
    void getJobReturnsJobOrThrowsWhenMissing() {
        ReindexJob job = new ReindexJob("job-1", ReindexStatus.SUCCEEDED, null, null, 0L, 0, 0,
            null, CREATED, CREATED, NOW, NOW);
        when(jobs.findById("job-1")).thenReturn(Optional.of(job));
        when(jobs.findById("missing")).thenReturn(Optional.empty());

        assertThat(service.getJob("job-1")).isEqualTo(job);
        assertThatThrownBy(() -> service.getJob("missing")).isInstanceOf(ReindexJobNotFoundException.class);
    }
}
