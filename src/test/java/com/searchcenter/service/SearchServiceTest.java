package com.searchcenter.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.searchcenter.exception.InvalidRequestException;
import com.searchcenter.exception.SearchIndexException;
import com.searchcenter.model.SearchQuery;
import com.searchcenter.model.SearchResult;
import com.searchcenter.model.SortOption;
import com.searchcenter.dao.SearchIndexRepository;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SearchServiceTest {
    @Mock
    private SearchIndexRepository searchIndex;

    @InjectMocks
    private SearchService service;

    private void stubEmptyResult() {
        when(searchIndex.search(any())).thenReturn(new SearchResult(0, 1, 10, List.of(), Map.of()));
    }

    @Test
    void rejectsInvalidPaging() {
        assertThatThrownBy(() -> service.search(new SearchQuery("q", null, null, null, null, 0, 10)))
            .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.search(new SearchQuery("q", null, null, null, null, 1, 0)))
            .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.search(new SearchQuery("q", null, null, null, null, 1, 101)))
            .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.search(new SearchQuery("q", null, null, null, null, 1000, 11)))
            .isInstanceOf(InvalidRequestException.class);
        verifyNoInteractions(searchIndex);
    }

    @Test
    void rejectsRelevanceSortForBlankQuery() {
        SearchQuery query = new SearchQuery("  ", List.of(), List.of(), List.of(), SortOption.RELEVANCE, 1, 10);
        assertThatThrownBy(() -> service.search(query)).isInstanceOf(InvalidRequestException.class);
        verifyNoInteractions(searchIndex);
    }

    @Test
    void defaultsBlankQueryToUpdatedAtDescAndCleansFilters() {
        stubEmptyResult();

        service.search(new SearchQuery(null, Arrays.asList(" 技术 ", null, "  "), null, Arrays.asList("", " 搜索 "), null, 1, 10));

        ArgumentCaptor<SearchQuery> captor = ArgumentCaptor.forClass(SearchQuery.class);
        verify(searchIndex).search(captor.capture());
        SearchQuery normalized = captor.getValue();
        assertThat(normalized.query()).isEmpty();
        assertThat(normalized.sort()).isEqualTo(SortOption.UPDATED_AT_DESC);
        assertThat(normalized.categories()).containsExactly("技术");
        assertThat(normalized.statuses()).isEmpty();
        assertThat(normalized.tags()).containsExactly("搜索");
    }

    @Test
    void defaultsKeywordQueryToRelevanceAndTrimsText() {
        stubEmptyResult();

        service.search(new SearchQuery("  中文分词  ", null, null, null, null, 2, 20));

        ArgumentCaptor<SearchQuery> captor = ArgumentCaptor.forClass(SearchQuery.class);
        verify(searchIndex).search(captor.capture());
        assertThat(captor.getValue().query()).isEqualTo("中文分词");
        assertThat(captor.getValue().sort()).isEqualTo(SortOption.RELEVANCE);
        assertThat(captor.getValue().page()).isEqualTo(2);
        assertThat(captor.getValue().size()).isEqualTo(20);
    }

    @Test
    void acceptsBlankQueryWithUpdatedAtSort() {
        stubEmptyResult();

        service.search(new SearchQuery(" ", null, null, null, SortOption.UPDATED_AT_ASC, 1, 10));

        ArgumentCaptor<SearchQuery> captor = ArgumentCaptor.forClass(SearchQuery.class);
        verify(searchIndex).search(captor.capture());
        assertThat(captor.getValue().sort()).isEqualTo(SortOption.UPDATED_AT_ASC);
    }

    @Test
    void propagatesSearchIndexException() {
        when(searchIndex.search(any())).thenThrow(new SearchIndexException("es down"));

        assertThatThrownBy(() -> service.search(new SearchQuery("q", null, null, null, null, 1, 10)))
            .isInstanceOf(SearchIndexException.class)
            .hasMessage("es down");
    }
}
