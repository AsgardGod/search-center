package com.searchcenter.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.searchcenter.config.SearchCenterProperties;
import com.searchcenter.exception.SearchIndexException;
import com.searchcenter.entity.SearchDocument;
import com.searchcenter.entity.SyncCheckpoint;
import com.searchcenter.dao.DocumentRepository;
import com.searchcenter.dao.JobLockRepository;
import com.searchcenter.dao.SearchIndexRepository;
import com.searchcenter.dao.SyncCheckpointRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SyncServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-27T10:00:00.000Z");
    private static final Instant T1 = Instant.parse("2026-12-27T09:59:00.000Z");
    private static final Instant T2 = Instant.parse("2026-12-27T09:59:01.000Z");
    private static final String LOCK = "search_index_maintenance";
    private static final String ALIAS = "search_documents";
    private static final Duration LEASE = Duration.ofSeconds(60);

    @Mock
    private DocumentRepository documents;
    @Mock
    private SearchIndexRepository searchIndex;
    @Mock
    private SyncCheckpointRepository checkpoints;
    @Mock
    private JobLockRepository locks;

    private SearchCenterProperties properties;
    private SyncService service;

    @BeforeEach
    void setUp() {
        properties = new SearchCenterProperties();
        service = new SyncService(documents, searchIndex, checkpoints, locks, properties,
            Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private SearchDocument doc(String id, boolean deleted, Instant updatedAt) {
        return new SearchDocument(id, "标题-" + id, "正文", "技术", List.of("搜索"), "PUBLISHED",
            java.util.Map.of(), deleted, T1.minusSeconds(3600), updatedAt);
    }

    @Test
    void skipsEntireRunWhenMaintenanceLockIsHeld() {
        when(locks.tryAcquire(eq(LOCK), anyString(), eq(NOW), eq(LEASE))).thenReturn(false);

        service.syncOnce();

        verifyNoInteractions(documents, searchIndex, checkpoints);
        verify(locks, never()).release(anyString(), anyString());
    }

    @Test
    void emptyChangeSetOnlyRecordsSuccessfulRun() {
        when(locks.tryAcquire(eq(LOCK), anyString(), eq(NOW), eq(LEASE))).thenReturn(true);
        when(checkpoints.find(SyncService.SYNC_NAME)).thenReturn(Optional.of(
            new SyncCheckpoint(SyncService.SYNC_NAME, null, null, null, null, null, NOW)));
        when(documents.findChangedAfter(Instant.EPOCH, "", 500)).thenReturn(List.of());

        service.syncOnce();

        verify(searchIndex, never()).bulkIndex(anyString(), any());
        verify(searchIndex, never()).deleteAll(anyString(), any());
        verify(checkpoints, never()).saveProgress(anyString(), any(), any(), any());
        verify(checkpoints).saveRunResult(SyncService.SYNC_NAME, NOW, "SUCCEEDED", null, NOW);
        verify(locks).release(eq(LOCK), anyString());
    }

    @Test
    void dispatchesUpsertsAndDeletesAndAdvancesCheckpoint() {
        when(locks.tryAcquire(eq(LOCK), anyString(), eq(NOW), eq(LEASE))).thenReturn(true);
        when(checkpoints.find(SyncService.SYNC_NAME)).thenReturn(Optional.of(
            new SyncCheckpoint(SyncService.SYNC_NAME, T1, "doc-1", NOW, "SUCCEEDED", null, NOW)));
        SearchDocument active = doc("doc-2", false, T1);
        SearchDocument deleted = doc("doc-3", true, T2);
        when(documents.findChangedAfter(T1.minusSeconds(5), "", 500)).thenReturn(List.of(active, deleted));
        when(locks.renew(eq(LOCK), anyString(), eq(NOW), eq(LEASE))).thenReturn(true);

        service.syncOnce();

        InOrder order = inOrder(searchIndex, checkpoints, locks);
        order.verify(searchIndex).bulkIndex(ALIAS, List.of(active));
        order.verify(searchIndex).deleteAll(ALIAS, List.of("doc-3"));
        order.verify(locks).renew(eq(LOCK), anyString(), eq(NOW), eq(LEASE));
        order.verify(checkpoints).saveProgress(SyncService.SYNC_NAME, T2, "doc-3", NOW);
        order.verify(checkpoints).saveRunResult(SyncService.SYNC_NAME, NOW, "SUCCEEDED", null, NOW);
        order.verify(locks).release(eq(LOCK), anyString());
    }

    @Test
    void bulkFailureLeavesCheckpointUntouchedAndRecordsFailure() {
        when(locks.tryAcquire(eq(LOCK), anyString(), eq(NOW), eq(LEASE))).thenReturn(true);
        when(checkpoints.find(SyncService.SYNC_NAME)).thenReturn(Optional.of(
            new SyncCheckpoint(SyncService.SYNC_NAME, null, null, null, null, null, NOW)));
        SearchDocument active = doc("doc-1", false, T1);
        when(documents.findChangedAfter(Instant.EPOCH, "", 500)).thenReturn(List.of(active));
        doThrow(new SearchIndexException("es down")).when(searchIndex).bulkIndex(ALIAS, List.of(active));

        assertThatThrownBy(() -> service.syncOnce()).isInstanceOf(SearchIndexException.class);

        verify(checkpoints, never()).saveProgress(anyString(), any(), any(), any());
        verify(locks, never()).renew(anyString(), anyString(), any(), any());
        verify(checkpoints).saveRunResult(eq(SyncService.SYNC_NAME), eq(NOW), eq("FAILED"), anyString(), eq(NOW));
        verify(locks).release(eq(LOCK), anyString());
    }

    @Test
    void continuesWithKeysetCursorAcrossMultipleBatches() {
        properties.getSync().setBatchSize(2);
        when(locks.tryAcquire(eq(LOCK), anyString(), eq(NOW), eq(LEASE))).thenReturn(true);
        when(checkpoints.find(SyncService.SYNC_NAME)).thenReturn(Optional.of(
            new SyncCheckpoint(SyncService.SYNC_NAME, T1, "doc-0", NOW, "SUCCEEDED", null, NOW)));
        SearchDocument d1 = doc("doc-1", false, T1);
        SearchDocument d2 = doc("doc-2", false, T2);
        SearchDocument d3 = doc("doc-3", false, T2);
        when(documents.findChangedAfter(T1.minusSeconds(5), "", 2)).thenReturn(List.of(d1, d2));
        when(documents.findChangedAfter(T2, "doc-2", 2)).thenReturn(List.of(d3));
        when(locks.renew(eq(LOCK), anyString(), any(), eq(LEASE))).thenReturn(true);

        service.syncOnce();

        verify(searchIndex).bulkIndex(ALIAS, List.of(d1, d2));
        verify(searchIndex).bulkIndex(ALIAS, List.of(d3));
        verify(checkpoints).saveProgress(SyncService.SYNC_NAME, T2, "doc-2", NOW);
        verify(checkpoints).saveProgress(SyncService.SYNC_NAME, T2, "doc-3", NOW);
        verify(checkpoints).saveRunResult(SyncService.SYNC_NAME, NOW, "SUCCEEDED", null, NOW);
        verify(locks).release(eq(LOCK), anyString());
    }

    @Test
    void lostLeaseAbortsWithoutAdvancingCheckpoint() {
        when(locks.tryAcquire(eq(LOCK), anyString(), eq(NOW), eq(LEASE))).thenReturn(true);
        when(checkpoints.find(SyncService.SYNC_NAME)).thenReturn(Optional.of(
            new SyncCheckpoint(SyncService.SYNC_NAME, null, null, null, null, null, NOW)));
        SearchDocument active = doc("doc-1", false, T1);
        when(documents.findChangedAfter(Instant.EPOCH, "", 500)).thenReturn(List.of(active));
        when(locks.renew(eq(LOCK), anyString(), eq(NOW), eq(LEASE))).thenReturn(false);

        assertThatThrownBy(() -> service.syncOnce()).isInstanceOf(IllegalStateException.class);

        verify(checkpoints, never()).saveProgress(anyString(), any(), any(), any());
        verify(checkpoints).saveRunResult(eq(SyncService.SYNC_NAME), eq(NOW), eq("FAILED"), anyString(), eq(NOW));
        verify(locks).release(eq(LOCK), anyString());
    }

    @Test
    void returnsCheckpointStatus() {
        SyncCheckpoint checkpoint = new SyncCheckpoint(SyncService.SYNC_NAME, T1, "doc-1", NOW, "SUCCEEDED", null, NOW);
        when(checkpoints.find(SyncService.SYNC_NAME)).thenReturn(Optional.of(checkpoint));

        org.assertj.core.api.Assertions.assertThat(service.getStatus()).isEqualTo(checkpoint);
    }
}
