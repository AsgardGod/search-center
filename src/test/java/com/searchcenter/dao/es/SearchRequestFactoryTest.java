package com.searchcenter.dao.es;

import static org.assertj.core.api.Assertions.assertThat;

import com.searchcenter.model.SearchQuery;
import com.searchcenter.model.SortOption;
import java.util.List;
import org.junit.jupiter.api.Test;

class SearchRequestFactoryTest {
    private final SearchRequestFactory factory = new SearchRequestFactory();

    @Test
    void blankQueryBuildsMatchAllWithUpdatedAtSort() {
        var request = factory.build(new SearchQuery("  ", List.of("技术"), List.of("PUBLISHED"),
            List.of("搜索"), SortOption.UPDATED_AT_DESC, 2, 10), 20, "search_documents");

        assertThat(request.index()).containsExactly("search_documents");
        assertThat(request.from()).isEqualTo(10);
        assertThat(request.size()).isEqualTo(10);
        assertThat(request.query().isBool()).isTrue();
        assertThat(request.query().bool().filter()).hasSize(3);
        assertThat(request.sort()).hasSize(1);
        assertThat(request.aggregations()).containsKeys("categories", "statuses", "tags");
        assertThat(request.highlight()).isNull();
    }

    @Test
    void emptyQueryAndNoFiltersBuildsMatchAll() {
        var request = factory.build(new SearchQuery("", List.of(), List.of(), List.of(),
            SortOption.UPDATED_AT_DESC, 1, 10), 20, "search_documents");

        assertThat(request.query().isMatchAll()).isTrue();
        assertThat(request.trackTotalHits().enabled()).isTrue();
    }

    @Test
    void keywordQueryBuildsBoostedMultiMatchHighlightAndRelevanceSort() {
        var request = factory.build(new SearchQuery("中文分词", List.of(), List.of(), List.of(),
            SortOption.RELEVANCE, 1, 10), 20, "search_documents");

        assertThat(request.query().isBool()).isTrue();
        var must = request.query().bool().must();
        assertThat(must).hasSize(1);
        assertThat(must.get(0).isMultiMatch()).isTrue();
        var multiMatch = must.get(0).multiMatch();
        assertThat(multiMatch.query()).isEqualTo("中文分词");
        assertThat(multiMatch.fields()).containsExactly("title^3", "content");
        assertThat(multiMatch.type().jsonValue()).isEqualTo("best_fields");
        assertThat(multiMatch.operator().jsonValue()).isEqualTo("or");
        assertThat(request.highlight()).isNotNull();
        assertThat(request.highlight().fields()).extracting(nv -> nv.name()).containsExactly("title", "content");
        assertThat(request.highlight().preTags()).containsExactly("<em>");
        assertThat(request.highlight().postTags()).containsExactly("</em>");
        assertThat(request.sort()).hasSize(1);
        assertThat(request.sort().get(0).isScore()).isTrue();
    }
}
