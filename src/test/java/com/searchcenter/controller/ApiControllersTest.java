package com.searchcenter.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.searchcenter.dto.DocumentCommand;
import com.searchcenter.service.DocumentService;
import com.searchcenter.service.ReindexService;
import com.searchcenter.service.SearchService;
import com.searchcenter.service.SyncService;
import com.searchcenter.exception.DocumentNotFoundException;
import com.searchcenter.exception.GlobalExceptionHandler;
import com.searchcenter.exception.InvalidRequestException;
import com.searchcenter.exception.ReindexConflictException;
import com.searchcenter.exception.ReindexJobNotFoundException;
import com.searchcenter.exception.SearchIndexException;
import com.searchcenter.model.AggregationBucket;
import com.searchcenter.entity.ReindexJob;
import com.searchcenter.entity.ReindexStatus;
import com.searchcenter.entity.SearchDocument;
import com.searchcenter.model.SearchHit;
import com.searchcenter.model.SearchQuery;
import com.searchcenter.model.SearchResult;
import com.searchcenter.model.SortOption;
import com.searchcenter.entity.SyncCheckpoint;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@ExtendWith(MockitoExtension.class)
class ApiControllersTest {
    private static final Instant NOW = Instant.parse("2026-12-27T10:00:00Z");

    @Mock
    private DocumentService documentService;
    @Mock
    private SearchService searchService;
    @Mock
    private ReindexService reindexService;
    @Mock
    private SyncService syncService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(
                new DocumentController(documentService),
                new SearchController(searchService),
                new AdminController(reindexService, syncService))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    private SearchDocument document() {
        return new SearchDocument("doc-1", "标题", "正文", "技术", List.of("搜索"), "PUBLISHED",
            Map.of("year", 2026), false, NOW, NOW);
    }

    @Test
    void putDocumentReturnsDocumentJson() throws Exception {
        when(documentService.upsert(eq("doc-1"), any(DocumentCommand.class))).thenReturn(document());

        mockMvc.perform(put("/api/v1/documents/doc-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"title":"标题","content":"正文","category":"技术","tags":["搜索"],
                     "status":"PUBLISHED","attributes":{"year":2026}}
                    """))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.id").value("doc-1"))
            .andExpect(jsonPath("$.title").value("标题"))
            .andExpect(jsonPath("$.tags[0]").value("搜索"))
            .andExpect(jsonPath("$.attributes.year").value(2026))
            .andExpect(jsonPath("$.createdAt").value("2026-12-27T10:00:00Z"))
            .andExpect(jsonPath("$.updatedAt").value("2026-12-27T10:00:00Z"));

        ArgumentCaptor<DocumentCommand> captor = ArgumentCaptor.forClass(DocumentCommand.class);
        verify(documentService).upsert(eq("doc-1"), captor.capture());
        assertThat(captor.getValue().title()).isEqualTo("标题");
        assertThat(captor.getValue().attributes()).containsEntry("year", 2026);
    }

    @Test
    void deleteDocumentReturnsNoContent() throws Exception {
        mockMvc.perform(delete("/api/v1/documents/doc-1"))
            .andExpect(status().isNoContent());

        verify(documentService).delete("doc-1");
    }

    @Test
    void getDeletedOrMissingDocumentReturnsNotFoundProblem() throws Exception {
        when(documentService.get("missing")).thenThrow(new DocumentNotFoundException("Document not found: missing"));

        mockMvc.perform(get("/api/v1/documents/missing"))
            .andExpect(status().isNotFound())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.status").value(404))
            .andExpect(jsonPath("$.code").value("NOT_FOUND"))
            .andExpect(jsonPath("$.detail").value("Document not found: missing"))
            .andExpect(jsonPath("$.instance").value("/api/v1/documents/missing"));
    }

    @Test
    void putDocumentWithBlankTitleReturnsValidationProblem() throws Exception {
        mockMvc.perform(put("/api/v1/documents/doc-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"title":"  ","content":"正文","status":"PUBLISHED"}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
            .andExpect(jsonPath("$.errors").isArray())
            .andExpect(jsonPath("$.errors[0].field").value("title"))
            .andExpect(jsonPath("$.errors[0].message").isNotEmpty());
    }

    @Test
    void searchMapsRequestAndReturnsResponseJson() throws Exception {
        SearchDocument doc = document();
        SearchHit hit = new SearchHit(doc, 1.25, Map.of("content", List.of("……<em>中文分词</em>……")));
        SearchResult result = new SearchResult(
            2,
            1,
            10,
            List.of(hit),
            Map.of(
                "categories", List.of(new AggregationBucket("技术", 2)),
                "statuses", List.of(new AggregationBucket("PUBLISHED", 2)),
                "tags", List.of(new AggregationBucket("搜索", 2))
            )
        );
        when(searchService.search(any(SearchQuery.class))).thenReturn(result);

        mockMvc.perform(post("/api/v1/search")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"query":"中文分词",
                     "filters":{"categories":["技术"],"statuses":["PUBLISHED"],"tags":["搜索"]},
                     "sort":"RELEVANCE"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(2))
            .andExpect(jsonPath("$.page").value(1))
            .andExpect(jsonPath("$.size").value(10))
            .andExpect(jsonPath("$.items[0].id").value("doc-1"))
            .andExpect(jsonPath("$.items[0].score").value(1.25))
            .andExpect(jsonPath("$.items[0].highlights.content[0]").value("……<em>中文分词</em>……"))
            .andExpect(jsonPath("$.aggregations.categories[0].key").value("技术"))
            .andExpect(jsonPath("$.aggregations.categories[0].docCount").value(2))
            .andExpect(jsonPath("$.aggregations.statuses[0].key").value("PUBLISHED"))
            .andExpect(jsonPath("$.aggregations.tags[0].key").value("搜索"));

        ArgumentCaptor<SearchQuery> captor = ArgumentCaptor.forClass(SearchQuery.class);
        verify(searchService).search(captor.capture());
        SearchQuery query = captor.getValue();
        assertThat(query.query()).isEqualTo("中文分词");
        assertThat(query.categories()).containsExactly("技术");
        assertThat(query.statuses()).containsExactly("PUBLISHED");
        assertThat(query.tags()).containsExactly("搜索");
        assertThat(query.sort()).isEqualTo(SortOption.RELEVANCE);
        assertThat(query.page()).isEqualTo(1);
        assertThat(query.size()).isEqualTo(10);
    }

    @Test
    void searchInvalidRequestReturnsBadRequestProblem() throws Exception {
        when(searchService.search(any(SearchQuery.class)))
            .thenThrow(new InvalidRequestException("RELEVANCE sort requires a non-blank query"));

        mockMvc.perform(post("/api/v1/search")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"query":"  ","sort":"RELEVANCE"}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
            .andExpect(jsonPath("$.detail").value("RELEVANCE sort requires a non-blank query"));
    }

    @Test
    void malformedSearchBodyReturnsBadRequestProblem() throws Exception {
        mockMvc.perform(post("/api/v1/search")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"sort":"NOT_A_SORT"}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST_BODY"));
    }

    @Test
    void searchBackendFailureReturnsServiceUnavailableProblem() throws Exception {
        when(searchService.search(any(SearchQuery.class)))
            .thenThrow(new SearchIndexException("es down", new RuntimeException("connection refused")));

        mockMvc.perform(post("/api/v1/search")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"query":"x"}
                    """))
            .andExpect(status().isServiceUnavailable())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("SEARCH_UNAVAILABLE"))
            .andExpect(jsonPath("$.detail").value("Search backend is temporarily unavailable"));
    }

    @Test
    void triggerReindexReturnsAccepted() throws Exception {
        ReindexJob job = new ReindexJob("job-1", ReindexStatus.PENDING, null, null, null, 0, 0,
            null, NOW, null, null, NOW);
        when(reindexService.trigger()).thenReturn(job);

        mockMvc.perform(post("/api/v1/admin/reindex"))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.jobId").value("job-1"))
            .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void triggerReindexWhileRunningReturnsConflictProblem() throws Exception {
        when(reindexService.trigger()).thenThrow(new ReindexConflictException("Index maintenance is already in progress"));

        mockMvc.perform(post("/api/v1/admin/reindex"))
            .andExpect(status().isConflict())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("REINDEX_IN_PROGRESS"));
    }

    @Test
    void reindexStatusReturnsJobJson() throws Exception {
        ReindexJob job = new ReindexJob("job-1", ReindexStatus.SUCCEEDED,
            "search_documents_v1", "search_documents_v0", 5L, 5, 0, null, NOW, NOW, NOW, NOW);
        when(reindexService.getJob("job-1")).thenReturn(job);

        mockMvc.perform(get("/api/v1/admin/reindex/job-1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.jobId").value("job-1"))
            .andExpect(jsonPath("$.status").value("SUCCEEDED"))
            .andExpect(jsonPath("$.targetIndex").value("search_documents_v1"))
            .andExpect(jsonPath("$.previousIndex").value("search_documents_v0"))
            .andExpect(jsonPath("$.totalDocs").value(5))
            .andExpect(jsonPath("$.processedDocs").value(5))
            .andExpect(jsonPath("$.failedDocs").value(0))
            .andExpect(jsonPath("$.createdAt").value("2026-12-27T10:00:00Z"))
            .andExpect(jsonPath("$.startedAt").value("2026-12-27T10:00:00Z"))
            .andExpect(jsonPath("$.finishedAt").value("2026-12-27T10:00:00Z"));
    }

    @Test
    void unknownReindexJobReturnsNotFoundProblem() throws Exception {
        when(reindexService.getJob("missing")).thenThrow(new ReindexJobNotFoundException("Reindex job not found: missing"));

        mockMvc.perform(get("/api/v1/admin/reindex/missing"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void syncStatusReturnsCheckpointJson() throws Exception {
        SyncCheckpoint checkpoint = new SyncCheckpoint("search_document", NOW, "doc-1", NOW, "SUCCEEDED", null, NOW);
        when(syncService.getStatus()).thenReturn(checkpoint);

        mockMvc.perform(get("/api/v1/admin/sync/status"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.syncName").value("search_document"))
            .andExpect(jsonPath("$.lastUpdatedAt").value("2026-12-27T10:00:00Z"))
            .andExpect(jsonPath("$.lastId").value("doc-1"))
            .andExpect(jsonPath("$.lastRunAt").value("2026-12-27T10:00:00Z"))
            .andExpect(jsonPath("$.lastStatus").value("SUCCEEDED"))
            .andExpect(jsonPath("$.updatedAt").value("2026-12-27T10:00:00Z"));
    }
}
