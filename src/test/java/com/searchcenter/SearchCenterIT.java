package com.searchcenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.alibaba.druid.pool.DruidDataSource;
import com.searchcenter.dto.DocumentCommand;
import com.searchcenter.service.DocumentService;
import com.searchcenter.service.ReindexService;
import com.searchcenter.service.SearchService;
import com.searchcenter.service.SyncService;
import com.searchcenter.entity.ReindexJob;
import com.searchcenter.entity.ReindexStatus;
import com.searchcenter.model.SearchQuery;
import com.searchcenter.model.SearchResult;
import com.searchcenter.model.SortOption;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.ClassUtils;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "search-center.sync.enabled=false",
    "spring.flyway.enabled=true"
})
class SearchCenterIT {
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
        .withDatabaseName("search_center")
        .withUsername("search")
        .withPassword("search");

    @Container
    static final GenericContainer<?> ES = new GenericContainer<>(DockerImageName.parse("search-center-es-ik:9.5.9"))
        .withExposedPorts(9200)
        .withEnv("discovery.type", "single-node")
        .withEnv("xpack.security.enabled", "false")
        .withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m")
        .waitingFor(Wait.forHttp("/").forPort(9200).forStatusCode(200).withStartupTimeout(Duration.ofMinutes(3)));

    @BeforeAll
    static void grantFlywayPrivileges() throws Exception {
        String user = MYSQL.getUsername();
        ExecResult result = MYSQL.execInContainer("mysql", "-uroot", "-p" + MYSQL.getPassword(), "-e",
            "GRANT SELECT ON performance_schema.user_variables_by_thread TO '" + user + "'@'%'; FLUSH PRIVILEGES;");
        if (result.getExitCode() != 0) {
            throw new IllegalStateException("Failed to grant Flyway privilege: " + result.getStderr());
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.elasticsearch.uris",
            () -> "http://" + ES.getHost() + ":" + ES.getMappedPort(9200));
    }

    @Autowired
    DataSource dataSource;
    @Autowired
    DocumentService documents;
    @Autowired
    SearchService searches;
    @Autowired
    SyncService sync;
    @Autowired
    ReindexService reindex;
    @Value("${local.server.port}")
    int port;

    @Test
    void usesDruidWithoutHikariAndAppliesFlyway() {
        assertThat(dataSource).isInstanceOf(DruidDataSource.class);
        assertThat(ClassUtils.isPresent("com.zaxxer.hikari.HikariDataSource", getClass().getClassLoader())).isFalse();
    }

    @Test
    void exposesOpenApiDocsHealthAndProblemDetailOverHttp() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        HttpResponse<String> docs = client.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v3/api-docs")).GET().build(),
            HttpResponse.BodyHandlers.ofString());
        assertThat(docs.statusCode()).isEqualTo(200);
        assertThat(docs.body()).contains("/api/v1/search").contains("/api/v1/documents/{id}");

        HttpResponse<String> health = client.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health")).GET().build(),
            HttpResponse.BodyHandlers.ofString());
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(health.body()).contains("\"UP\"");

        HttpResponse<String> missing = client.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/documents/missing-doc")).GET().build(),
            HttpResponse.BodyHandlers.ofString());
        assertThat(missing.statusCode()).isEqualTo(404);
        assertThat(missing.headers().firstValue("Content-Type").orElse("")).contains("application/problem+json");
        assertThat(missing.body()).contains("\"code\":\"NOT_FOUND\"").doesNotContain("Exception");
    }

    @Test
    void syncsChineseDocumentsAndMirrorsSoftDelete() {
        documents.upsert("doc-1", new DocumentCommand(
            "Elasticsearch 实战",
            "介绍中文分词与全文检索",
            "技术",
            List.of("搜索", "Java"),
            "PUBLISHED",
            Map.of("year", 2026)
        ));
        documents.upsert("doc-2", new DocumentCommand(
            "MySQL 指南",
            "数据库索引与事务",
            "技术",
            List.of("数据库"),
            "DRAFT",
            Map.of()
        ));
        sync.syncOnce();

        SearchResult first = searches.search(new SearchQuery(
            "中文分词",
            List.of("技术"),
            List.of("PUBLISHED"),
            List.of("搜索"),
            SortOption.RELEVANCE,
            1,
            10
        ));
        assertThat(first.total()).isEqualTo(1);
        assertThat(first.items().get(0).document().id()).isEqualTo("doc-1");
        assertThat(first.items().get(0).highlights()).isNotEmpty();
        assertThat(first.aggregations().get("categories")).extracting(bucket -> bucket.key()).contains("技术");
        assertThat(first.aggregations().get("statuses")).extracting(bucket -> bucket.key()).contains("PUBLISHED");
        assertThat(first.aggregations().get("tags")).extracting(bucket -> bucket.key()).contains("搜索");

        SearchResult all = searches.search(new SearchQuery(
            "",
            List.of(),
            List.of(),
            List.of(),
            SortOption.UPDATED_AT_DESC,
            1,
            10
        ));
        assertThat(all.total()).isEqualTo(2);
        assertThat(all.items()).hasSize(2);
        assertThat(all.items().get(0).document().updatedAt())
            .isAfterOrEqualTo(all.items().get(1).document().updatedAt());

        documents.delete("doc-1");
        sync.syncOnce();
        SearchResult afterDelete = searches.search(new SearchQuery(
            "中文分词",
            List.of(),
            List.of(),
            List.of(),
            SortOption.RELEVANCE,
            1,
            10
        ));
        assertThat(afterDelete.total()).isZero();
    }

    @Test
    void reindexSwapsAliasAndCleanupOldIndex() {
        documents.upsert("doc-r1", new DocumentCommand(
            "重建测试",
            "全量重建与别名切换",
            "技术",
            List.of("重建"),
            "PUBLISHED",
            Map.of()
        ));
        ReindexJob accepted = reindex.trigger();
        Awaitility.await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            ReindexStatus status = reindex.getJob(accepted.id()).status();
            assertThat(status).isIn(ReindexStatus.SUCCEEDED, ReindexStatus.FAILED);
        });
        assertThat(reindex.getJob(accepted.id()).status()).isEqualTo(ReindexStatus.SUCCEEDED);
        assertThat(reindex.getJob(accepted.id()).previousIndex()).isNotBlank();
        SearchResult result = searches.search(new SearchQuery(
            "全量重建",
            List.of(),
            List.of(),
            List.of(),
            SortOption.RELEVANCE,
            1,
            10
        ));
        assertThat(result.total()).isGreaterThanOrEqualTo(1);
    }
}
