package com.searchcenter.dao.es;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.Refresh;
import co.elastic.clients.elasticsearch._types.aggregations.Aggregate;
import co.elastic.clients.elasticsearch._types.aggregations.StringTermsAggregate;
import co.elastic.clients.elasticsearch._types.aggregations.StringTermsBucket;
import co.elastic.clients.elasticsearch._types.mapping.DynamicMapping;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import co.elastic.clients.elasticsearch.core.bulk.BulkResponseItem;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.elasticsearch.indices.GetAliasResponse;
import co.elastic.clients.elasticsearch.indices.update_aliases.Action;
import com.searchcenter.config.SearchCenterProperties;
import com.searchcenter.exception.SearchIndexException;
import com.searchcenter.model.AggregationBucket;
import com.searchcenter.entity.SearchDocument;
import com.searchcenter.model.SearchHit;
import com.searchcenter.model.SearchQuery;
import com.searchcenter.model.SearchResult;
import com.searchcenter.dao.SearchIndexRepository;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class ElasticsearchIndexRepository implements SearchIndexRepository {
    private static final Logger log = LoggerFactory.getLogger(ElasticsearchIndexRepository.class);
    private static final DateTimeFormatter INDEX_VERSION_FORMAT =
        DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);

    private final ElasticsearchClient client;
    private final SearchCenterProperties properties;
    private final ElasticsearchDocumentMapper documentMapper;
    private final SearchRequestFactory requestFactory;
    private final Clock clock;

    public ElasticsearchIndexRepository(
        ElasticsearchClient client,
        SearchCenterProperties properties,
        ElasticsearchDocumentMapper documentMapper,
        SearchRequestFactory requestFactory,
        Clock clock
    ) {
        this.client = client;
        this.properties = properties;
        this.documentMapper = documentMapper;
        this.requestFactory = requestFactory;
        this.clock = clock;
    }

    @Override
    public void ensureIndexReady() {
        String alias = aliasName();
        try {
            if (client.indices().existsAlias(e -> e.name(alias)).value()) {
                return;
            }
            String index = createVersionedIndex(clock.instant());
            client.indices().updateAliases(u -> u.actions(
                Action.of(a -> a.add(ad -> ad.index(index).alias(alias).isWriteIndex(true)))
            ));
            log.info("Created initial search index {} with alias {}", index, alias);
        } catch (IOException | ElasticsearchException ex) {
            throw new SearchIndexException("Failed to initialize search index alias " + alias, ex);
        }
    }

    @Override
    public String createVersionedIndex(Instant now) {
        String alias = aliasName();
        try {
            for (int offset = 0; offset < 60; offset++) {
                String candidate = alias + "_v" + INDEX_VERSION_FORMAT.format(now.plusSeconds(offset));
                if (client.indices().exists(e -> e.index(candidate)).value()) {
                    continue;
                }
                createPhysicalIndex(candidate);
                return candidate;
            }
        } catch (IOException | ElasticsearchException ex) {
            throw new SearchIndexException("Failed to create versioned index for alias " + alias, ex);
        }
        throw new SearchIndexException("Unable to allocate a unique index name for alias " + alias);
    }

    @Override
    public void bulkIndex(String indexOrAlias, List<SearchDocument> documents) {
        if (documents == null || documents.isEmpty()) {
            return;
        }
        try {
            List<BulkOperation> operations = documents.stream()
                .map(doc -> BulkOperation.of(o -> o.index(i -> i
                    .index(indexOrAlias)
                    .id(doc.id())
                    .document(documentMapper.toSource(doc)))))
                .toList();
            BulkResponse response = client.bulk(b -> b.operations(operations).refresh(Refresh.WaitFor));
            if (response.errors()) {
                String details = response.items().stream()
                    .filter(item -> item.error() != null)
                    .limit(5)
                    .map(item -> item.id() + ":" + (item.error().reason() == null ? item.error().type() : item.error().reason()))
                    .collect(Collectors.joining("; "));
                throw new SearchIndexException("Bulk index failed for items: " + details);
            }
        } catch (IOException | ElasticsearchException ex) {
            throw new SearchIndexException("Bulk index request failed for index " + indexOrAlias, ex);
        }
    }

    @Override
    public void deleteAll(String indexOrAlias, List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        List<String> cleanIds = ids.stream().filter(Objects::nonNull).toList();
        if (cleanIds.isEmpty()) {
            return;
        }
        try {
            List<BulkOperation> operations = cleanIds.stream()
                .map(id -> BulkOperation.of(o -> o.delete(d -> d.index(indexOrAlias).id(id))))
                .toList();
            BulkResponse response = client.bulk(b -> b.operations(operations).refresh(Refresh.WaitFor));
            if (response.errors()) {
                List<BulkResponseItem> failures = response.items().stream()
                    .filter(item -> item.status() != 404 && item.error() != null)
                    .toList();
                if (!failures.isEmpty()) {
                    String details = failures.stream()
                        .limit(5)
                        .map(item -> item.id() + ":" + (item.error().reason() == null ? item.error().type() : item.error().reason()))
                        .collect(Collectors.joining("; "));
                    throw new SearchIndexException("Bulk delete failed for items: " + details);
                }
            }
        } catch (IOException | ElasticsearchException ex) {
            throw new SearchIndexException("Bulk delete request failed for index " + indexOrAlias, ex);
        }
    }

    @Override
    public long refreshAndCount(String physicalIndex) {
        try {
            client.indices().refresh(r -> r.index(physicalIndex));
            return client.count(c -> c.index(physicalIndex)).count();
        } catch (IOException | ElasticsearchException ex) {
            throw new SearchIndexException("Failed to refresh and count index " + physicalIndex, ex);
        }
    }

    @Override
    public String swapAliasTo(String newIndex, Instant now) {
        String alias = aliasName();
        try {
            List<String> previousIndices = new ArrayList<>();
            if (client.indices().existsAlias(e -> e.name(alias)).value()) {
                GetAliasResponse current = client.indices().getAlias(g -> g.name(alias));
                previousIndices.addAll(current.aliases().keySet());
            }
            List<String> oldIndices = previousIndices.stream()
                .filter(index -> !index.equals(newIndex))
                .toList();
            List<Action> actions = new ArrayList<>();
            for (String oldIndex : oldIndices) {
                actions.add(Action.of(a -> a.remove(r -> r.index(oldIndex).alias(alias))));
            }
            actions.add(Action.of(a -> a.add(ad -> ad.index(newIndex).alias(alias).isWriteIndex(true))));
            client.indices().updateAliases(u -> u.actions(actions));
            if (oldIndices.size() > 1) {
                log.warn("Alias {} previously pointed to multiple indices: {}", alias, oldIndices);
            }
            return oldIndices.isEmpty() ? null : oldIndices.get(0);
        } catch (IOException | ElasticsearchException ex) {
            throw new SearchIndexException("Failed to swap alias " + alias + " to " + newIndex, ex);
        }
    }

    @Override
    public void deleteIndex(String indexName) {
        if (indexName == null || indexName.isBlank()) {
            return;
        }
        try {
            if (client.indices().exists(e -> e.index(indexName)).value()) {
                client.indices().delete(d -> d.index(indexName));
            }
        } catch (ElasticsearchException ex) {
            if (ex.status() == 404) {
                return;
            }
            throw new SearchIndexException("Failed to delete index " + indexName, ex);
        } catch (IOException ex) {
            throw new SearchIndexException("Failed to delete index " + indexName, ex);
        }
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public SearchResult search(SearchQuery query) {
        String alias = aliasName();
        SearchRequest request = requestFactory.build(query, properties.getIndex().getAggregationSize(), alias);
        try {
            SearchResponse<Map> response = client.search(request, Map.class);
            long total = response.hits().total() == null ? 0L : response.hits().total().value();
            List<SearchHit> items = new ArrayList<>();
            for (Hit<Map> hit : response.hits().hits()) {
                if (hit.source() == null) {
                    continue;
                }
                Map<String, Object> source = (Map<String, Object>) hit.source();
                SearchDocument document = documentMapper.fromSource(hit.id(), source);
                Map<String, List<String>> highlights = hit.highlight() == null ? Map.of() : hit.highlight();
                items.add(new SearchHit(document, hit.score(), highlights));
            }
            Map<String, List<AggregationBucket>> aggregations = new LinkedHashMap<>();
            aggregations.put("categories", aggregationBuckets(response, "categories"));
            aggregations.put("statuses", aggregationBuckets(response, "statuses"));
            aggregations.put("tags", aggregationBuckets(response, "tags"));
            return new SearchResult(total, query.page(), query.size(), items, aggregations);
        } catch (IOException | ElasticsearchException ex) {
            throw new SearchIndexException("Search request failed on index " + alias, ex);
        }
    }

    @SuppressWarnings("rawtypes")
    private List<AggregationBucket> aggregationBuckets(SearchResponse<Map> response, String name) {
        Aggregate aggregate = response.aggregations() == null ? null : response.aggregations().get(name);
        if (aggregate == null || !aggregate.isSterms()) {
            return List.of();
        }
        StringTermsAggregate terms = aggregate.sterms();
        if (terms.buckets() == null || !terms.buckets().isArray()) {
            return List.of();
        }
        List<AggregationBucket> buckets = new ArrayList<>();
        for (StringTermsBucket bucket : terms.buckets().array()) {
            FieldValue key = bucket.key();
            if (key != null && key.isString()) {
                buckets.add(new AggregationBucket(key.stringValue(), bucket.docCount()));
            }
        }
        return buckets;
    }

    private void createPhysicalIndex(String index) throws IOException {
        String shards = String.valueOf(properties.getIndex().getShards());
        String replicas = String.valueOf(properties.getIndex().getReplicas());
        client.indices().create(c -> c.index(index)
            .settings(s -> s.numberOfShards(shards).numberOfReplicas(replicas))
            .mappings(m -> m
                .dynamic(DynamicMapping.Strict)
                .properties("id", p -> p.keyword(k -> k))
                .properties("title", p -> p.text(t -> t
                    .analyzer("ik_max_word")
                    .searchAnalyzer("ik_smart")
                    .fields("keyword", f -> f.keyword(k -> k.ignoreAbove(256)))))
                .properties("content", p -> p.text(t -> t
                    .analyzer("ik_max_word")
                    .searchAnalyzer("ik_smart")))
                .properties("category", p -> p.keyword(k -> k))
                .properties("status", p -> p.keyword(k -> k))
                .properties("tags", p -> p.keyword(k -> k))
                .properties("attributes", p -> p.flattened(f -> f))
                .properties("createdAt", p -> p.date(d -> d))
                .properties("updatedAt", p -> p.date(d -> d))));
    }

    private String aliasName() {
        return properties.getIndex().getAliasName();
    }
}
