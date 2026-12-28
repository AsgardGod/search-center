package com.searchcenter.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.searchcenter.config.SearchCenterProperties;
import com.searchcenter.exception.SearchIndexException;
import com.searchcenter.entity.ReindexJob;
import com.searchcenter.entity.ReindexStatus;
import com.searchcenter.entity.SearchDocument;
import com.searchcenter.dao.DocumentRepository;
import com.searchcenter.dao.JobLockRepository;
import com.searchcenter.dao.ReindexJobRepository;
import com.searchcenter.dao.SearchIndexRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ReindexWorkerTest {
    private static final Instant NOW = Instant.parse("2026-12-27T10:00:00.000Z");
    private static final Instant CREATED = Instant.parse("2026-12-27T09:59:50.000Z");
    private static final String JOB_ID = "job-1";
    private static final String OWNER = "reindex:job-1";
    private static final String TARGET = "search_documents_v20261227100000";
    private static final String OLD_INDEX = "search_documents_v20261227095959";
    private static final String LOCK = "search_index_maintenance";
    private static final String ALIAS = "search_documents";

    @Mock
    private DocumentRepository documents;
    @Mock
    private SearchIndexRepository searchIndex;
    @Mock
    private ReindexJobRepository jobs;
    @Mock
    private JobLockRepository locks;

    private SearchCenterProperties properties;
    private ReindexWorker worker;

    @BeforeEach
    void setUp() {
        properties = new SearchCenterProperties();
        worker = new ReindexWorker(documents, searchIndex, jobs, locks, properties, Clock.fixed(NOW, ZoneOffset.UTC));
        ReindexJob pending = new ReindexJob(JOB_ID, ReindexStatus.PENDING, null, null, null, 0, 0,
            null, CREATED, null, null, CREATED);
        when(jobs.findById(JOB_ID)).thenReturn(Optional.of(pending));
    }

    private SearchDocument doc(String id) {
        return new SearchDocument(id, "标题-" + id, "正文", "技术", List.of("重建"), "PUBLISHED",
            Map.of(), false, CREATED, CREATED);
    }

    @Test
    void rebuildsIndexAndSwapsAlias() {
        SearchDocument a = doc("a");
        SearchDocument b = doc("b");
        when(searchIndex.createVersionedIndex(NOW)).thenReturn(TARGET);
        when(documents.countActive()).thenReturn(2L);
        when(documents.findActiveAfterId("", 500)).thenReturn(List.of(a, b));
        when(locks.renew(eq(LOCK), eq(OWNER), any(Instant.class), eq(Duration.ofSeconds(60)))).thenReturn(true);
        when(searchIndex.refreshAndCount(TARGET)).thenReturn(2L);
        when(searchIndex.swapAliasTo(TARGET, NOW)).thenReturn(OLD_INDEX);

        worker.execute(JOB_ID, OWNER);

        verify(searchIndex).bulkIndex(TARGET, List.of(a, b));
        verify(searchIndex).swapAliasTo(TARGET, NOW);
        verify(searchIndex).deleteIndex(OLD_INDEX);
        verify(locks).release(LOCK, OWNER);

        ArgumentCaptor<ReindexJob> captor = ArgumentCaptor.forClass(ReindexJob.class);
        verify(jobs, org.mockito.Mockito.times(4)).save(captor.capture());
        List<ReindexJob> saved = captor.getAllValues();
        assertThat(saved.get(0).status()).isEqualTo(ReindexStatus.RUNNING);
        assertThat(saved.get(0).targetIndex()).isEqualTo(TARGET);
        assertThat(saved.get(0).totalDocs()).isEqualTo(2L);
        assertThat(saved.get(1).status()).isEqualTo(ReindexStatus.RUNNING);
        assertThat(saved.get(1).processedDocs()).isEqualTo(2L);
        assertThat(saved.get(2).status()).isEqualTo(ReindexStatus.SWAPPING);
        ReindexJob finished = saved.get(3);
        assertThat(finished.status()).isEqualTo(ReindexStatus.SUCCEEDED);
        assertThat(finished.previousIndex()).isEqualTo(OLD_INDEX);
        assertThat(finished.processedDocs()).isEqualTo(2L);
        assertThat(finished.failedDocs()).isZero();
        assertThat(finished.finishedAt()).isEqualTo(NOW);
        assertThat(finished.createdAt()).isEqualTo(CREATED);
    }

    @Test
    void iteratesWithKeysetPagination() {
        properties.getReindex().setBatchSize(1);
        SearchDocument a = doc("a");
        SearchDocument b = doc("b");
        when(searchIndex.createVersionedIndex(NOW)).thenReturn(TARGET);
        when(documents.countActive()).thenReturn(2L);
        when(documents.findActiveAfterId("", 1)).thenReturn(List.of(a));
        when(documents.findActiveAfterId("a", 1)).thenReturn(List.of(b));
        when(documents.findActiveAfterId("b", 1)).thenReturn(List.of());
        when(locks.renew(eq(LOCK), eq(OWNER), any(Instant.class), eq(Duration.ofSeconds(60)))).thenReturn(true);
        when(searchIndex.refreshAndCount(TARGET)).thenReturn(2L);
        when(searchIndex.swapAliasTo(TARGET, NOW)).thenReturn(OLD_INDEX);

        worker.execute(JOB_ID, OWNER);

        verify(searchIndex).bulkIndex(TARGET, List.of(a));
        verify(searchIndex).bulkIndex(TARGET, List.of(b));
        verify(searchIndex).swapAliasTo(TARGET, NOW);
    }

    @Test
    void bulkFailureMarksJobFailedAndDeletesTargetWithoutSwapping() {
        SearchDocument a = doc("a");
        when(searchIndex.createVersionedIndex(NOW)).thenReturn(TARGET);
        when(documents.countActive()).thenReturn(1L);
        when(documents.findActiveAfterId("", 500)).thenReturn(List.of(a));
        doThrow(new SearchIndexException("bulk failed")).when(searchIndex).bulkIndex(TARGET, List.of(a));

        assertThatThrownBy(() -> worker.execute(JOB_ID, OWNER)).isInstanceOf(SearchIndexException.class);

        ArgumentCaptor<ReindexJob> captor = ArgumentCaptor.forClass(ReindexJob.class);
        verify(jobs, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        ReindexJob last = captor.getAllValues().get(captor.getAllValues().size() - 1);
        assertThat(last.status()).isEqualTo(ReindexStatus.FAILED);
        assertThat(last.errorMessage()).contains("bulk failed");
        assertThat(last.failedDocs()).isGreaterThanOrEqualTo(1);
        assertThat(last.finishedAt()).isEqualTo(NOW);
        verify(searchIndex).deleteIndex(TARGET);
        verify(searchIndex, never()).swapAliasTo(anyString(), any());
        verify(locks).release(LOCK, OWNER);
    }

    @Test
    void countMismatchFailsJobWithoutSwapping() {
        SearchDocument a = doc("a");
        when(searchIndex.createVersionedIndex(NOW)).thenReturn(TARGET);
        when(documents.countActive()).thenReturn(1L);
        when(documents.findActiveAfterId("", 500)).thenReturn(List.of(a));
        when(locks.renew(eq(LOCK), eq(OWNER), any(Instant.class), eq(Duration.ofSeconds(60)))).thenReturn(true);
        when(searchIndex.refreshAndCount(TARGET)).thenReturn(0L);

        assertThatThrownBy(() -> worker.execute(JOB_ID, OWNER)).isInstanceOf(IllegalStateException.class);

        ArgumentCaptor<ReindexJob> captor = ArgumentCaptor.forClass(ReindexJob.class);
        verify(jobs, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        ReindexJob last = captor.getAllValues().get(captor.getAllValues().size() - 1);
        assertThat(last.status()).isEqualTo(ReindexStatus.FAILED);
        assertThat(last.errorMessage()).contains("count mismatch");
        verify(searchIndex, never()).swapAliasTo(anyString(), any());
        verify(searchIndex).deleteIndex(TARGET);
        verify(locks).release(LOCK, OWNER);
    }

    @Test
    void lostLeaseFailsJobAndCleansUpTarget() {
        SearchDocument a = doc("a");
        when(searchIndex.createVersionedIndex(NOW)).thenReturn(TARGET);
        when(documents.countActive()).thenReturn(1L);
        when(documents.findActiveAfterId("", 500)).thenReturn(List.of(a));
        when(locks.renew(eq(LOCK), eq(OWNER), any(Instant.class), eq(Duration.ofSeconds(60)))).thenReturn(false);

        assertThatThrownBy(() -> worker.execute(JOB_ID, OWNER)).isInstanceOf(IllegalStateException.class);

        ArgumentCaptor<ReindexJob> captor = ArgumentCaptor.forClass(ReindexJob.class);
        verify(jobs, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        ReindexJob last = captor.getAllValues().get(captor.getAllValues().size() - 1);
        assertThat(last.status()).isEqualTo(ReindexStatus.FAILED);
        assertThat(last.processedDocs()).isEqualTo(1L);
        verify(searchIndex, never()).refreshAndCount(TARGET);
        verify(searchIndex, never()).swapAliasTo(anyString(), any());
        verify(searchIndex).deleteIndex(TARGET);
        verify(locks).release(LOCK, OWNER);
    }
}
