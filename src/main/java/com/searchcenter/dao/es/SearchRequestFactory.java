package com.searchcenter.dao.es;

import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.query_dsl.Operator;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.TextQueryType;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.search.HighlightField;
import co.elastic.clients.util.NamedValue;
import com.searchcenter.model.SearchQuery;
import com.searchcenter.model.SortOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;

@Component
public class SearchRequestFactory {

    public SearchRequest build(SearchQuery q, int aggregationSize, String indexName) {
        String text = q.query() == null ? "" : q.query().trim();
        boolean hasQuery = !text.isEmpty();

        List<Query> filters = new ArrayList<>();
        addTermsFilter(filters, "category", q.categories());
        addTermsFilter(filters, "status", q.statuses());
        if (q.tags() != null) {
            for (String tag : q.tags()) {
                if (tag != null && !tag.isBlank()) {
                    String cleanTag = tag.trim();
                    filters.add(Query.of(x -> x.term(t -> t.field("tags").value(cleanTag))));
                }
            }
        }

        Query query;
        if (hasQuery) {
            query = Query.of(x -> x.bool(b -> {
                b.must(m -> m.multiMatch(mm -> mm
                    .query(text)
                    .fields("title^3", "content")
                    .type(TextQueryType.BestFields)
                    .operator(Operator.Or)));
                if (!filters.isEmpty()) {
                    b.filter(filters);
                }
                return b;
            }));
        } else if (!filters.isEmpty()) {
            query = Query.of(x -> x.bool(b -> b.filter(filters)));
        } else {
            query = Query.of(x -> x.matchAll(m -> m));
        }

        SortOption sort = q.sort() == null
            ? (hasQuery ? SortOption.RELEVANCE : SortOption.UPDATED_AT_DESC)
            : q.sort();
        int from = (q.page() - 1) * q.size();

        return SearchRequest.of(s -> {
            s.index(indexName)
                .from(from)
                .size(q.size())
                .trackTotalHits(t -> t.enabled(true))
                .query(query)
                .aggregations("categories", a -> a.terms(t -> t.field("category").size(aggregationSize)))
                .aggregations("statuses", a -> a.terms(t -> t.field("status").size(aggregationSize)))
                .aggregations("tags", a -> a.terms(t -> t.field("tags").size(aggregationSize)));
            if (sort == SortOption.RELEVANCE) {
                s.sort(o -> o.score(sc -> sc.order(SortOrder.Desc)));
            } else {
                SortOrder order = sort == SortOption.UPDATED_AT_ASC ? SortOrder.Asc : SortOrder.Desc;
                s.sort(o -> o.field(f -> f.field("updatedAt").order(order)));
            }
            if (hasQuery) {
                s.highlight(h -> h.preTags("<em>").postTags("</em>")
                    .fields(
                        NamedValue.of("title", HighlightField.of(f -> f)),
                        NamedValue.of("content", HighlightField.of(f -> f))));
            }
            return s;
        });
    }

    private void addTermsFilter(List<Query> filters, String field, List<String> values) {
        if (values == null) {
            return;
        }
        List<FieldValue> fieldValues = values.stream()
            .filter(Objects::nonNull)
            .map(String::trim)
            .filter(v -> !v.isEmpty())
            .map(FieldValue::of)
            .toList();
        if (!fieldValues.isEmpty()) {
            filters.add(Query.of(x -> x.terms(t -> t.field(field).terms(v -> v.value(fieldValues)))));
        }
    }
}
