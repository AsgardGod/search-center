# search-center Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在 `E:\project\idea project\search-center\search-center-java` 交付可运行的通用业务搜索后端服务：MySQL 为事实源，Elasticsearch 9.5.9 + IK 9.5.9 提供中文全文检索，支持增量轮询同步与别名切换的全量重建。

**Architecture:** 模块化单体，按 `api → application → domain ← infrastructure` 分层，领域端口隔离 MySQL 与 Elasticsearch。MySQL 通过 `JdbcClient` + Flyway 访问，连接池使用 Druid 1.2.28；ES 通过官方 `ElasticsearchClient` 访问，写路径经索引维护锁串行化，全量重建使用版本化物理索引与 `search_documents` 别名原子切换。

**Tech Stack:** JDK 21, Spring Boot 4.2.1, Maven 3.8.1（Wrapper 3.10.3）, Spring Data Elasticsearch 6.2.1, Elasticsearch Java Client 9.5.9, Elasticsearch 9.5.9 + IK 9.5.9, Alibaba Druid 1.2.28, MySQL, Flyway 12.11.0, springdoc 3.3.1, JUnit 6 / Mockito / Testcontainers 2.0.5.

**Spec:** `docs/superpowers/specs/2026-12-27-search-center-design.md`

## Global Constraints

- 代码根目录：`E:\project\idea project\search-center\search-center-java`；Maven 坐标 `com.searchcenter:search-center-java`；基础包 `com.searchcenter`。
- 版本：Spring Boot `4.2.1`、JDK `21`、`elasticsearch-client.version=9.5.9`、Druid `1.2.28`（`druid-spring-boot-4-starter`）、springdoc `3.3.1`、OWASP dependency-check `13.1.0`。
- 连接池仅使用 Druid：从 `spring-boot-starter-jdbc` 排除 `com.zaxxer:HikariCP`，不引入 JPA、MyBatis、Lombok。
- 时间统一使用 UTC `Instant`，数据库字段 `DATETIME(3)`，ES 文档字段为 ISO-8601 UTC 字符串。
- 索引别名 `search_documents`；物理索引名 `search_documents_v{yyyyMMddHHmmss}`（UTC）；mapping 使用 `dynamic: strict`，`title/content` 索引期 `ik_max_word`、查询期 `ik_smart`，`title^3` 加权。
- 写接口与管理接口不引入 Spring Security；生产安全边界由网关/网络隔离负责，Druid 监控台默认关闭。
- 错误响应统一为 `ProblemDetail`（`application/problem+json`）并带扩展属性 `code`。
- 工作目录当前不是 git 仓库；除非用户明确要求，不执行 `git init` 或提交。
- 所有代码变更必须有自动化验证；`mvn test` 必须在无 Docker 环境下全部通过。集成测试命名 `*IT`，由 Failsafe 在 `mvn verify` 执行，使用 `@Testcontainers(disabledWithoutDocker = true)`。
- 环境现状：本地 Maven 3.8.1，本地 MySQL 8.0.33，Docker Desktop 当前未启动。

## File Structure

```text
search-center-java/
├── pom.xml
├── .gitignore
├── mvnw / mvnw.cmd / .mvn/wrapper/maven-wrapper.properties   # 生成
├── compose.yaml
├── docker/elasticsearch-ik/Dockerfile
├── docs/superpowers/...                                      # 已有设计文档
└── src/
    ├── main/java/com/searchcenter/
    │   ├── SearchCenterApplication.java
    │   ├── config/{SearchCenterProperties,SchedulingConfig,ClockConfig,OpenApiConfig,ReindexExecutorConfig}.java
    │   ├── domain/{exception,model,port}/...
    │   ├── application/{DocumentValidator,DocumentService,SearchService,SyncService,ReindexService,ReindexWorker,SyncScheduler}.java
    │   ├── api/{DocumentController,SearchController,AdminController,GlobalExceptionHandler}.java
    │   ├── api/dto/...
    │   └── infrastructure/
    │       ├── persistence/{JdbcDocumentRepository,JdbcSyncCheckpointRepository,JdbcReindexJobRepository,JdbcJobLockRepository}.java
    │       └── search/{ElasticsearchDocumentMapper,SearchRequestFactory,ElasticsearchIndexAdapter}.java
    ├── main/resources/{application.yml,application-local.yml,db/migration/V1__init.sql}
    └── test/java/com/searchcenter/...
```

---

### Task 1: Maven 骨架、配置属性与本地 ES/IK 基础设施

**Files:**
- Create: `pom.xml`, `.gitignore`, `compose.yaml`, `docker/elasticsearch-ik/Dockerfile`
- Create: `src/main/java/com/searchcenter/SearchCenterApplication.java`
- Create: `src/main/java/com/searchcenter/config/SearchCenterProperties.java`
- Create: `src/main/java/com/searchcenter/config/SchedulingConfig.java`
- Create: `src/main/java/com/searchcenter/config/ClockConfig.java`
- Create: `src/main/java/com/searchcenter/config/OpenApiConfig.java`
- Create: `src/main/resources/application.yml`, `src/main/resources/application-local.yml`
- Generate: Maven Wrapper (`mvnw`, `mvnw.cmd`, `.mvn/wrapper/maven-wrapper.properties`)

**Interfaces:**
- Produces: 可编译的 Spring Boot 应用入口；`SearchCenterProperties`（前缀 `search-center`）及嵌套 `Index`、`Sync`、`Reindex` 配置对象；`Clock` Bean；`OpenAPI` Bean。

- [ ] **Step 1: 创建 `pom.xml`**

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>
    <parent>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-parent</artifactId>
        <version>4.2.1</version>
        <relativePath/>
    </parent>

    <groupId>com.searchcenter</groupId>
    <artifactId>search-center-java</artifactId>
    <version>0.0.1-SNAPSHOT</version>
    <name>search-center-java</name>
    <description>Generic business search service backed by MySQL and Elasticsearch</description>

    <properties>
        <java.version>21</java.version>
        <elasticsearch-client.version>9.5.9</elasticsearch-client.version>
        <druid.version>1.2.28</druid.version>
        <springdoc.version>3.3.1</springdoc.version>
        <dependency-check.version>13.1.0</dependency-check.version>
    </properties>

    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-webmvc</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-validation</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-actuator</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-jdbc</artifactId>
            <exclusions>
                <exclusion>
                    <groupId>com.zaxxer</groupId>
                    <artifactId>HikariCP</artifactId>
                </exclusion>
            </exclusions>
        </dependency>
        <dependency>
            <groupId>com.alibaba</groupId>
            <artifactId>druid-spring-boot-4-starter</artifactId>
            <version>${druid.version}</version>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-flyway</artifactId>
        </dependency>
        <dependency>
            <groupId>org.flywaydb</groupId>
            <artifactId>flyway-mysql</artifactId>
        </dependency>
        <dependency>
            <groupId>com.mysql</groupId>
            <artifactId>mysql-connector-j</artifactId>
            <scope>runtime</scope>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-data-elasticsearch</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springdoc</groupId>
            <artifactId>springdoc-openapi-starter-webmvc-api</artifactId>
            <version>${springdoc.version}</version>
        </dependency>

        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-webmvc-test</artifactId>
            <scope>test</scope>
        </dependency>
        <dependency>
            <groupId>org.testcontainers</groupId>
            <artifactId>testcontainers-junit-jupiter</artifactId>
            <scope>test</scope>
        </dependency>
        <dependency>
            <groupId>org.testcontainers</groupId>
            <artifactId>testcontainers-mysql</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
            </plugin>
            <plugin>
                <groupId>org.apache.maven.plugins</groupId>
                <artifactId>maven-failsafe-plugin</artifactId>
                <executions>
                    <execution>
                        <goals>
                            <goal>integration-test</goal>
                            <goal>verify</goal>
                        </goals>
                    </execution>
                </executions>
            </plugin>
        </plugins>
    </build>

    <profiles>
        <profile>
            <id>security</id>
            <build>
                <plugins>
                    <plugin>
                        <groupId>org.owasp</groupId>
                        <artifactId>dependency-check-maven</artifactId>
                        <version>${dependency-check.version}</version>
                        <configuration>
                            <failBuildOnCVSS>7</failBuildOnCVSS>
                            <skipTestScope>true</skipTestScope>
                        </configuration>
                    </plugin>
                </plugins>
            </build>
        </profile>
    </profiles>
</project>
```

- [ ] **Step 2: 创建入口与配置类**

`SearchCenterApplication.java`：

```java
package com.searchcenter;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class SearchCenterApplication {
    public static void main(String[] args) {
        SpringApplication.run(SearchCenterApplication.class, args);
    }
}
```

`SearchCenterProperties.java`：

```java
package com.searchcenter.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "search-center")
public class SearchCenterProperties {
    private String maintenanceLockName = "search_index_maintenance";
    private final Index index = new Index();
    private final Sync sync = new Sync();
    private final Reindex reindex = new Reindex();

    public String getMaintenanceLockName() { return maintenanceLockName; }
    public void setMaintenanceLockName(String maintenanceLockName) { this.maintenanceLockName = maintenanceLockName; }
    public Index getIndex() { return index; }
    public Sync getSync() { return sync; }
    public Reindex getReindex() { return reindex; }

    public static class Index {
        private String aliasName = "search_documents";
        private int shards = 1;
        private int replicas = 0;
        private int aggregationSize = 20;
        public String getAliasName() { return aliasName; }
        public void setAliasName(String aliasName) { this.aliasName = aliasName; }
        public int getShards() { return shards; }
        public void setShards(int shards) { this.shards = shards; }
        public int getReplicas() { return replicas; }
        public void setReplicas(int replicas) { this.replicas = replicas; }
        public int getAggregationSize() { return aggregationSize; }
        public void setAggregationSize(int aggregationSize) { this.aggregationSize = aggregationSize; }
    }

    public static class Sync {
        private boolean enabled = true;
        private long fixedDelayMs = 5000;
        private int batchSize = 500;
        private int overlapSeconds = 5;
        private int lockLeaseSeconds = 60;
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public long getFixedDelayMs() { return fixedDelayMs; }
        public void setFixedDelayMs(long fixedDelayMs) { this.fixedDelayMs = fixedDelayMs; }
        public int getBatchSize() { return batchSize; }
        public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
        public int getOverlapSeconds() { return overlapSeconds; }
        public void setOverlapSeconds(int overlapSeconds) { this.overlapSeconds = overlapSeconds; }
        public int getLockLeaseSeconds() { return lockLeaseSeconds; }
        public void setLockLeaseSeconds(int lockLeaseSeconds) { this.lockLeaseSeconds = lockLeaseSeconds; }
    }

    public static class Reindex {
        private int batchSize = 500;
        private boolean deleteOldIndex = true;
        private int lockLeaseSeconds = 60;
        public int getBatchSize() { return batchSize; }
        public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
        public boolean isDeleteOldIndex() { return deleteOldIndex; }
        public void setDeleteOldIndex(boolean deleteOldIndex) { this.deleteOldIndex = deleteOldIndex; }
        public int getLockLeaseSeconds() { return lockLeaseSeconds; }
        public void setLockLeaseSeconds(int lockLeaseSeconds) { this.lockLeaseSeconds = lockLeaseSeconds; }
    }
}
```

`SchedulingConfig.java`：

```java
package com.searchcenter.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
public class SchedulingConfig {
}
```

`ClockConfig.java`：

```java
package com.searchcenter.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ClockConfig {
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
```

`OpenApiConfig.java`：

```java
package com.searchcenter.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {
    @Bean
    public OpenAPI searchCenterOpenApi() {
        return new OpenAPI().info(new Info().title("Search Center API").version("v1"));
    }
}
```

- [ ] **Step 3: 创建配置文件**

`src/main/resources/application.yml`：

```yaml
spring:
  application:
    name: search-center
  datasource:
    url: ${DB_URL:jdbc:mysql://localhost:3306/search_center?useUnicode=true&characterEncoding=utf8&serverTimezone=UTC&useSSL=false&allowPublicKeyRetrieval=true}
    username: ${DB_USERNAME:root}
    password: ${DB_PASSWORD:}
    driver-class-name: com.mysql.cj.jdbc.Driver
    druid:
      initial-size: 5
      min-idle: 5
      max-active: 20
      max-wait: 3000
      validation-query: SELECT 1
      test-while-idle: true
      test-on-borrow: false
      test-on-return: false
      time-between-eviction-runs-millis: 60000
      min-evictable-idle-time-millis: 300000
      filters: stat
      stat-view-servlet:
        enabled: false
      web-stat-filter:
        enabled: false
      filter:
        stat:
          enabled: true
          log-slow-sql: true
          slow-sql-millis: 1000
  elasticsearch:
    uris: ${ES_URIS:http://localhost:9200}
    username: ${ES_USERNAME:}
    password: ${ES_PASSWORD:}
  flyway:
    enabled: true
  threads:
    virtual:
      enabled: false

server:
  port: ${SERVER_PORT:8080}

management:
  endpoints:
    web:
      exposure:
        include: health,info
  endpoint:
    health:
      show-details: never

springdoc:
  api-docs:
    enabled: true

search-center:
  maintenance-lock-name: search_index_maintenance
  index:
    alias-name: search_documents
    shards: 1
    replicas: 0
    aggregation-size: 20
  sync:
    enabled: true
    fixed-delay-ms: 5000
    batch-size: 500
    overlap-seconds: 5
    lock-lease-seconds: 60
  reindex:
    batch-size: 500
    delete-old-index: true
    lock-lease-seconds: 60
```

`src/main/resources/application-local.yml`：

```yaml
logging:
  level:
    com.searchcenter: DEBUG
    com.alibaba.druid: INFO
```

- [ ] **Step 4: 创建本地 ES/IK 容器定义**

`docker/elasticsearch-ik/Dockerfile`：

```dockerfile
FROM docker.elastic.co/elasticsearch/elasticsearch:9.5.9
RUN bin/elasticsearch-plugin install --batch https://release.infinilabs.com/analysis-ik/stable/elasticsearch-analysis-ik-9.5.9.zip
```

`compose.yaml`：

```yaml
services:
  elasticsearch:
    build:
      context: ./docker/elasticsearch-ik
    image: search-center-es-ik:9.5.9
    environment:
      discovery.type: single-node
      xpack.security.enabled: "false"
      ES_JAVA_OPTS: "-Xms512m -Xmx512m"
    ports:
      - "9200:9200"
    healthcheck:
      test: ["CMD-SHELL", "curl -fsS http://localhost:9200/ >/dev/null || exit 1"]
      interval: 10s
      timeout: 5s
      retries: 30
```

`.gitignore`：

```gitignore
target/
.idea/
*.iml
.env
```

- [ ] **Step 5: 生成 Maven Wrapper 并验证构建与依赖树**

Run:

```bash
cd "E:/project/idea project/search-center/search-center-java"
mvn -N wrapper:wrapper -Dmaven=3.10.3 -Dtype=only-script
./mvnw -v
mvn -DskipTests package
mvn dependency:tree -Dincludes=co.elastic.clients:elasticsearch-java,co.elastic.clients:elasticsearch-rest5-client,com.alibaba:druid,com.zaxxer:HikariCP,org.springframework.data:spring-data-elasticsearch
```

Expected: `mvnw` 报告 Maven 3.10.3；`package` BUILD SUCCESS；依赖树中 `elasticsearch-java` 与 `elasticsearch-rest5-client` 为 9.5.9，`spring-data-elasticsearch` 为 6.2.1，`druid` 为 1.2.28，**不出现 HikariCP**。若 `./mvnw` 在 Git Bash 中没有执行权限，使用 `sh ./mvnw -v`。

---

### Task 2: 领域模型、端口接口与异常

**Files:**
- Create: `src/main/java/com/searchcenter/domain/model/{SearchDocument,SearchQuery,SearchHit,AggregationBucket,SearchResult,SortOption,SyncCheckpoint,ReindexStatus,ReindexJob}.java`
- Create: `src/main/java/com/searchcenter/domain/port/{DocumentRepository,SearchIndexPort,SyncCheckpointRepository,ReindexJobRepository,JobLockPort}.java`
- Create: `src/main/java/com/searchcenter/domain/exception/{DocumentNotFoundException,ReindexJobNotFoundException,ReindexConflictException,InvalidRequestException,SearchIndexException}.java`
- Test: `src/test/java/com/searchcenter/domain/model/ReindexJobTest.java`

**Interfaces:**
- Produces: 全部领域记录类型、枚举、端口方法签名与运行时异常；后续 `application` 与 `infrastructure` 严格实现这些签名。

- [ ] **Step 1: 写领域测试**

```java
package com.searchcenter.domain.model;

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
```

- [ ] **Step 2: 实现领域模型与枚举**

```java
package com.searchcenter.domain.model;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public record SearchDocument(
    String id, String title, String content, String category,
    List<String> tags, String status, Map<String, Object> attributes,
    boolean deleted, Instant createdAt, Instant updatedAt
) {}
```

```java
package com.searchcenter.domain.model;
import java.util.List;

public record SearchQuery(
    String query, List<String> categories, List<String> statuses, List<String> tags,
    SortOption sort, int page, int size
) {}

public enum SortOption { RELEVANCE, UPDATED_AT_DESC, UPDATED_AT_ASC }

public record SearchHit(SearchDocument document, Double score, java.util.Map<String, java.util.List<String>> highlights) {}
public record AggregationBucket(String key, long docCount) {}
public record SearchResult(long total, int page, int size, java.util.List<SearchHit> items,
                           java.util.Map<String, java.util.List<AggregationBucket>> aggregations) {}
public record SyncCheckpoint(String syncName, java.time.Instant lastUpdatedAt, String lastId,
                             java.time.Instant lastRunAt, String lastStatus, String lastError, java.time.Instant updatedAt) {}
public enum ReindexStatus { PENDING, RUNNING, SWAPPING, SUCCEEDED, FAILED }

public record ReindexJob(
    String id, ReindexStatus status, String targetIndex, String previousIndex,
    Long totalDocs, long processedDocs, long failedDocs, String errorMessage,
    java.time.Instant createdAt, java.time.Instant startedAt, java.time.Instant finishedAt,
    java.time.Instant updatedAt
) {
    public boolean isActive() {
        return status == ReindexStatus.PENDING || status == ReindexStatus.RUNNING || status == ReindexStatus.SWAPPING;
    }
}
```

（以上各 public 类型拆分到同名 `.java` 文件；`SearchDocument` 单独一个文件，其余列出的类型各自一个文件。）

- [ ] **Step 3: 实现端口接口与异常**

```java
package com.searchcenter.domain.port;

import com.searchcenter.domain.model.SearchDocument;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface DocumentRepository {
    Optional<SearchDocument> findById(String id);
    void save(SearchDocument document);
    List<SearchDocument> findChangedAfter(Instant fromTime, String fromId, int limit);
    List<SearchDocument> findActiveAfterId(String lastId, int limit);
    long countActive();
}
```

```java
package com.searchcenter.domain.port;

import com.searchcenter.domain.model.SearchDocument;
import com.searchcenter.domain.model.SearchQuery;
import com.searchcenter.domain.model.SearchResult;
import java.time.Instant;
import java.util.List;

public interface SearchIndexPort {
    void ensureIndexReady();
    String createVersionedIndex(Instant now);
    void bulkIndex(String indexOrAlias, List<SearchDocument> documents);
    void deleteAll(String indexOrAlias, List<String> ids);
    long refreshAndCount(String physicalIndex);
    String swapAliasTo(String newIndex, Instant now);
    void deleteIndex(String indexName);
    SearchResult search(SearchQuery query);
}
```

```java
package com.searchcenter.domain.port;

import com.searchcenter.domain.model.SyncCheckpoint;
import java.time.Instant;
import java.util.Optional;

public interface SyncCheckpointRepository {
    Optional<SyncCheckpoint> find(String syncName);
    void saveProgress(String syncName, Instant lastUpdatedAt, String lastId, Instant updatedAt);
    void saveRunResult(String syncName, Instant lastRunAt, String status, String error, Instant updatedAt);
}
```

```java
package com.searchcenter.domain.port;

import com.searchcenter.domain.model.ReindexJob;
import java.util.Optional;

public interface ReindexJobRepository {
    void save(ReindexJob job);
    Optional<ReindexJob> findById(String id);
    Optional<ReindexJob> findActive();
}
```

```java
package com.searchcenter.domain.port;

import java.time.Duration;
import java.time.Instant;

public interface JobLockPort {
    boolean tryAcquire(String lockName, String owner, Instant now, Duration leaseTtl);
    boolean renew(String lockName, String owner, Instant now, Duration leaseTtl);
    void release(String lockName, String owner);
}
```

异常类（各自独立文件，均为 `extends RuntimeException`，提供 `(String message)` 与可选 `(String message, Throwable cause)` 构造器）：`DocumentNotFoundException`、`ReindexJobNotFoundException`、`ReindexConflictException`、`InvalidRequestException`、`SearchIndexException`。

- [ ] **Step 4: 运行测试**

Run: `mvn -q -Dtest=ReindexJobTest test`
Expected: PASS。

---

### Task 3: 数据持久层（Flyway + JDBC 适配器）

**Files:**
- Create: `src/main/resources/db/migration/V1__init.sql`
- Create: `src/main/java/com/searchcenter/infrastructure/persistence/{JdbcDocumentRepository,JdbcSyncCheckpointRepository,JdbcReindexJobRepository,JdbcJobLockRepository}.java`

**Interfaces:**
- Consumes: `DocumentRepository`、`SyncCheckpointRepository`、`ReindexJobRepository`、`JobLockPort` 与领域模型。
- Produces: 四个 `@Repository` Bean，构造器注入 `JdbcClient` 与（仅文档仓库）`tools.jackson.databind.ObjectMapper`。

- [ ] **Step 1: 创建迁移脚本 `V1__init.sql`**

```sql
CREATE TABLE search_document (
    id VARCHAR(64) NOT NULL,
    title VARCHAR(512) NOT NULL,
    content LONGTEXT NOT NULL,
    category VARCHAR(64) NULL,
    tags JSON NOT NULL,
    status VARCHAR(32) NOT NULL,
    attributes JSON NOT NULL,
    deleted TINYINT(1) NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_search_document_sync (updated_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE sync_checkpoint (
    sync_name VARCHAR(64) NOT NULL,
    last_updated_at DATETIME(3) NULL,
    last_id VARCHAR(64) NULL,
    last_run_at DATETIME(3) NULL,
    last_status VARCHAR(16) NULL,
    last_error VARCHAR(1024) NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (sync_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO sync_checkpoint (sync_name, last_updated_at, last_id, last_run_at, last_status, last_error, updated_at)
VALUES ('search_document', NULL, NULL, NULL, NULL, NULL, UTC_TIMESTAMP(3));

CREATE TABLE reindex_job (
    id VARCHAR(36) NOT NULL,
    status VARCHAR(16) NOT NULL,
    target_index VARCHAR(128) NULL,
    previous_index VARCHAR(128) NULL,
    total_docs BIGINT NULL,
    processed_docs BIGINT NOT NULL DEFAULT 0,
    failed_docs BIGINT NOT NULL DEFAULT 0,
    error_message VARCHAR(2048) NULL,
    created_at DATETIME(3) NOT NULL,
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_reindex_job_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE job_lock (
    lock_name VARCHAR(64) NOT NULL,
    owner VARCHAR(128) NOT NULL,
    locked_until DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (lock_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

- [ ] **Step 2: 实现 `JdbcDocumentRepository`**

要点（完整实现）：

```java
package com.searchcenter.infrastructure.persistence;

import com.searchcenter.domain.model.SearchDocument;
import com.searchcenter.domain.port.DocumentRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
public class JdbcDocumentRepository implements DocumentRepository {
    private static final TypeReference<List<String>> TAGS = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> ATTRIBUTES = new TypeReference<>() {};
    private static final String COLUMNS =
        "id, title, content, category, tags, status, attributes, deleted, created_at, updated_at";

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    public JdbcDocumentRepository(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public Optional<SearchDocument> findById(String id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM search_document WHERE id = :id")
            .param("id", id).query(this::mapRow).optional();
    }

    @Override
    public void save(SearchDocument d) {
        jdbc.sql("""
            INSERT INTO search_document (id, title, content, category, tags, status, attributes, deleted, created_at, updated_at)
            VALUES (:id, :title, :content, :category, :tags, :status, :attributes, :deleted, :createdAt, :updatedAt) AS new
            ON DUPLICATE KEY UPDATE
              title = new.title, content = new.content, category = new.category, tags = new.tags,
              status = new.status, attributes = new.attributes, deleted = new.deleted, updated_at = new.updated_at
            """)
            .param("id", d.id()).param("title", d.title()).param("content", d.content())
            .param("category", d.category())
            .param("tags", objectMapper.writeValueAsString(d.tags()))
            .param("status", d.status())
            .param("attributes", objectMapper.writeValueAsString(d.attributes()))
            .param("deleted", d.deleted()).param("createdAt", Timestamp.from(d.createdAt()))
            .param("updatedAt", Timestamp.from(d.updatedAt()))
            .update();
    }

    @Override
    public List<SearchDocument> findChangedAfter(Instant fromTime, String fromId, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + """
             FROM search_document
             WHERE updated_at > :fromTime OR (updated_at = :fromTime AND id > :fromId)
             ORDER BY updated_at ASC, id ASC LIMIT :limit
            """)
            .param("fromTime", Timestamp.from(fromTime)).param("fromId", fromId).param("limit", limit)
            .query(this::mapRow).list();
    }

    @Override
    public List<SearchDocument> findActiveAfterId(String lastId, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + """
             FROM search_document WHERE deleted = 0 AND id > :lastId
             ORDER BY id ASC LIMIT :limit
            """)
            .param("lastId", lastId).param("limit", limit).query(this::mapRow).list();
    }

    @Override
    public long countActive() {
        return jdbc.sql("SELECT COUNT(*) FROM search_document WHERE deleted = 0").query(Long.class).single();
    }

    private SearchDocument mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new SearchDocument(
            rs.getString("id"), rs.getString("title"), rs.getString("content"), rs.getString("category"),
            objectMapper.readValue(rs.getString("tags"), TAGS),
            rs.getString("status"),
            objectMapper.readValue(rs.getString("attributes"), ATTRIBUTES),
            rs.getBoolean("deleted"),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("updated_at").toInstant());
    }
}
```

- [ ] **Step 3: 实现其余三个 JDBC 仓库**

`JdbcSyncCheckpointRepository`：`find` 查询 `sync_checkpoint`，时间列可空（`Timestamp ts = rs.getTimestamp(...); ts == null ? null : ts.toInstant()`）；`saveProgress` 执行 `UPDATE sync_checkpoint SET last_updated_at=:t, last_id=:id, updated_at=:now WHERE sync_name=:name`；`saveRunResult` 执行 `UPDATE sync_checkpoint SET last_run_at=:runAt, last_status=:status, last_error=:error, updated_at=:now WHERE sync_name=:name`。

`JdbcReindexJobRepository`：`save` 使用 `INSERT ... AS new ON DUPLICATE KEY UPDATE status=new.status, target_index=new.target_index, ...` 更新全部可变列；`findById` 映射所有列；`findActive` 查询 `WHERE status IN ('PENDING','RUNNING','SWAPPING') ORDER BY created_at DESC LIMIT 1` 并返回 `.optional()`；错误信息超过 2048 字符时截断。

`JdbcJobLockRepository`：

```java
@Override
public boolean tryAcquire(String lockName, String owner, Instant now, Duration leaseTtl) {
    Instant until = now.plus(leaseTtl);
    jdbc.sql("""
        INSERT INTO job_lock (lock_name, owner, locked_until, updated_at)
        VALUES (:name, :owner, :until, :now) AS new
        ON DUPLICATE KEY UPDATE
          owner = IF(locked_until < :now, new.owner, owner),
          locked_until = IF(owner = new.owner, new.locked_until, locked_until),
          updated_at = IF(owner = new.owner, new.updated_at, updated_at)
        """)
        .param("name", lockName).param("owner", owner)
        .param("until", Timestamp.from(until)).param("now", Timestamp.from(now)).update();
    return jdbc.sql("SELECT owner FROM job_lock WHERE lock_name = :name")
        .param("name", lockName).query(String.class).optional().map(owner::equals).orElse(false);
}

@Override
public boolean renew(String lockName, String owner, Instant now, Duration leaseTtl) {
    return jdbc.sql("""
        UPDATE job_lock SET locked_until = :until, updated_at = :now
        WHERE lock_name = :name AND owner = :owner AND locked_until >= :now
        """)
        .param("until", Timestamp.from(now.plus(leaseTtl))).param("now", Timestamp.from(now))
        .param("name", lockName).param("owner", owner).update() == 1;
}

@Override
public void release(String lockName, String owner) {
    jdbc.sql("DELETE FROM job_lock WHERE lock_name = :name AND owner = :owner")
        .param("name", lockName).param("owner", owner).update();
}
```

- [ ] **Step 4: 编译验证**

Run: `mvn -q -DskipTests package`
Expected: BUILD SUCCESS。（真实 MySQL 行为在 Task 10 集成测试中验证；如无 Docker 可先用本地 MySQL 8.0.33 手动启动验证，但不要修改本地数据库。）

---

### Task 4: Elasticsearch 适配层

**Files:**
- Create: `src/main/java/com/searchcenter/infrastructure/search/ElasticsearchDocumentMapper.java`
- Create: `src/main/java/com/searchcenter/infrastructure/search/SearchRequestFactory.java`
- Create: `src/main/java/com/searchcenter/infrastructure/search/ElasticsearchIndexAdapter.java`
- Test: `src/test/java/com/searchcenter/infrastructure/search/ElasticsearchDocumentMapperTest.java`
- Test: `src/test/java/com/searchcenter/infrastructure/search/SearchRequestFactoryTest.java`

**Interfaces:**
- Consumes: `SearchIndexPort`、`SearchCenterProperties`、Spring Boot 自动配置的 `co.elastic.clients.elasticsearch.ElasticsearchClient`。
- Produces: `ElasticsearchDocumentMapper.toSource(SearchDocument): Map<String,Object>`、`fromSource(String id, Map<String,Object>): SearchDocument`；`SearchRequestFactory.build(SearchQuery, int aggregationSize): SearchRequest`；`ElasticsearchIndexAdapter implements SearchIndexPort`（`@Component`）。

- [ ] **Step 1: 先写 mapper 与 query factory 的单元测试**

```java
package com.searchcenter.infrastructure.search;

import static org.assertj.core.api.Assertions.assertThat;
import com.searchcenter.domain.model.SearchDocument;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ElasticsearchDocumentMapperTest {
    private final ElasticsearchDocumentMapper mapper = new ElasticsearchDocumentMapper();

    @Test
    void mapsDocumentToSourceWithIsoUtcDates() {
        Instant t = Instant.parse("2026-12-27T08:00:00.123Z");
        SearchDocument doc = new SearchDocument("doc-1", "标题", "正文", "技术",
            List.of("搜索"), "PUBLISHED", Map.of("author", "张三"), false, t, t);
        Map<String, Object> source = mapper.toSource(doc);
        assertThat(source).containsEntry("id", "doc-1").containsEntry("title", "标题")
            .containsEntry("category", "技术").containsEntry("status", "PUBLISHED")
            .containsEntry("createdAt", "2026-12-27T08:00:00.123Z")
            .containsEntry("updatedAt", "2026-12-27T08:00:00.123Z");
        assertThat(source).doesNotContainKey("deleted");
    }

    @Test
    void parsesSourceBackIntoDocument() {
        Map<String, Object> source = Map.of(
            "id", "doc-1", "title", "标题", "content", "正文", "category", "技术",
            "tags", List.of("搜索"), "status", "PUBLISHED", "attributes", Map.of("author", "张三"),
            "createdAt", "2026-12-27T08:00:00Z", "updatedAt", "2026-12-27T08:00:00Z");
        SearchDocument doc = mapper.fromSource("doc-1", source);
        assertThat(doc.tags()).containsExactly("搜索");
        assertThat(doc.attributes()).containsEntry("author", "张三");
        assertThat(doc.deleted()).isFalse();
    }
}
```

`SearchRequestFactoryTest`（使用 `SearchRequestFactory.build(query, 20)` 并断言）：

```java
package com.searchcenter.infrastructure.search;

import static org.assertj.core.api.Assertions.assertThat;
import com.searchcenter.domain.model.SearchQuery;
import com.searchcenter.domain.model.SortOption;
import java.util.List;
import org.junit.jupiter.api.Test;

class SearchRequestFactoryTest {
    private final SearchRequestFactory factory = new SearchRequestFactory();

    @Test
    void blankQueryBuildsMatchAllWithUpdatedAtSort() {
        var request = factory.build(new SearchQuery("  ", List.of("技术"), List.of("PUBLISHED"),
            List.of("搜索"), SortOption.UPDATED_AT_DESC, 2, 10), 20);
        assertThat(request.from()).isEqualTo(10);
        assertThat(request.size()).isEqualTo(10);
        assertThat(request.query().isMatchAll()).isTrue();
        assertThat(request.sort()).hasSize(1);
        assertThat(request.aggregations()).containsKeys("categories", "statuses", "tags");
        assertThat(request.highlight()).isNull();
    }

    @Test
    void keywordQueryBuildsBoostedMultiMatchHighlightAndRelevanceSort() {
        var request = factory.build(new SearchQuery("中文分词", List.of(), List.of(), List.of(),
            SortOption.RELEVANCE, 1, 10), 20);
        assertThat(request.query().isMultiMatch()).isTrue();
        var mm = request.query().multiMatch();
        assertThat(mm.query()).isEqualTo("中文分词");
        assertThat(mm.fields()).containsExactly("title^3", "content");
        assertThat(mm.operator().jsonValue()).isEqualTo("or");
        assertThat(request.highlight()).isNotNull();
        assertThat(request.highlight().fields()).extracting(f -> f.name()).containsExactly("title", "content");
        assertThat(request.highlight().preTags()).containsExactly("<em>");
        assertThat(request.highlight().postTags()).containsExactly("</em>");
        assertThat(request.trackTotalHits().enabled()).isTrue();
    }
}
```

- [ ] **Step 2: 实现 `ElasticsearchDocumentMapper` 与 `SearchRequestFactory`**

`ElasticsearchDocumentMapper`：`toSource` 用 `LinkedHashMap` 写入 `id/title/content/category/tags/status/attributes/createdAt/updatedAt`（时间为 `Instant.toString()`）；`fromSource` 用 `String.valueOf` 与 `instanceof` 安全解析列表/Map/时间（`Instant.parse`），空值使用 `List.of()`/`Map.of()` 并强制 `deleted=false`。

`SearchRequestFactory` 核心实现：

```java
@Component
public class SearchRequestFactory {
    public SearchRequest build(SearchQuery q, int aggregationSize) {
        String text = q.query() == null ? "" : q.query().trim();
        boolean hasQuery = !text.isEmpty();
        List<Query> filters = new ArrayList<>();
        addTerms(filters, "category", q.categories());
        addTerms(filters, "status", q.statuses());
        if (q.tags() != null && !q.tags().isEmpty()) {
            for (String tag : q.tags()) {
                if (tag != null && !tag.isBlank()) {
                    filters.add(Query.of(x -> x.term(t -> t.field("tags").value(tag))));
                }
            }
        }
        Query query;
        if (hasQuery) {
            query = Query.of(x -> x.bool(b -> {
                b.must(m -> m.multiMatch(mm -> mm.query(text)
                    .fields("title^3", "content").type(TextQueryType.BestFields).operator(Operator.Or)));
                if (!filters.isEmpty()) b.filter(filters);
                return b;
            }));
        } else if (!filters.isEmpty()) {
            query = Query.of(x -> x.bool(b -> b.filter(filters)));
        } else {
            query = Query.of(x -> x.matchAll(m -> m));
        }
        SortOption sort = q.sort() == null ? (hasQuery ? SortOption.RELEVANCE : SortOption.UPDATED_AT_DESC) : q.sort();
        int from = (q.page() - 1) * q.size();
        return SearchRequest.of(s -> {
            s.index("search_documents").from(from).size(q.size())
             .trackTotalHits(t -> t.enabled(true)).query(query)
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
                    .fields("title", f -> f).fields("content", f -> f));
            }
            return s;
        });
    }

    private void addTerms(List<Query> filters, String field, List<String> values) {
        if (values == null || values.stream().noneMatch(v -> v != null && !v.isBlank())) return;
        List<FieldValue> fv = values.stream().filter(v -> v != null && !v.isBlank())
            .map(FieldValue::of).toList();
        filters.add(Query.of(x -> x.terms(t -> t.field(field).terms(v -> v.value(fv)))));
    }
}
```

说明：`SearchRequestFactory` 中的索引名需由 `SearchCenterProperties.index.aliasName` 注入，因此实际实现为构造器注入 `SearchCenterProperties`，并用 `properties.getIndex().getAliasName()` 替换上例的 `"search_documents"`；单元测试使用真实属性对象。若 9.5.9 builder 的方法名与上例有差异，以编译器提示校正，保持断言语义不变。

- [ ] **Step 3: 实现 `ElasticsearchIndexAdapter`**

构造器注入 `ElasticsearchClient client`、`SearchCenterProperties properties`、`ElasticsearchDocumentMapper mapper`、`SearchRequestFactory requestFactory`。关键方法：

- `ensureIndexReady()`：`client.indices().existsAlias(e -> e.name(alias)).value()` 为 false 时调用 `createVersionedIndex(clock?)`（无 Clock 时传 `Instant.now()`，或注入 `Clock`）并用 `updateAliases` 添加别名 `alias -> index`。
- `createIndex(String index)`：
  ```java
  client.indices().create(c -> c.index(index)
      .settings(s -> s.numberOfShards(String.valueOf(cfg.getIndex().getShards()))
                     .numberOfReplicas(String.valueOf(cfg.getIndex().getReplicas())))
      .mappings(m -> m.dynamic(DynamicMapping.Strict)
          .properties("id", p -> p.keyword(k -> k))
          .properties("title", p -> p.text(t -> t.analyzer("ik_max_word").searchAnalyzer("ik_smart")
              .fields("keyword", f -> f.keyword(k -> k.ignoreAbove(256)))))
          .properties("content", p -> p.text(t -> t.analyzer("ik_max_word").searchAnalyzer("ik_smart")))
          .properties("category", p -> p.keyword(k -> k))
          .properties("status", p -> p.keyword(k -> k))
          .properties("tags", p -> p.keyword(k -> k))
          .properties("attributes", p -> p.flattened(f -> f))
          .properties("createdAt", p -> p.date(d -> d))
          .properties("updatedAt", p -> p.date(d -> d))));
  ```
  `title` 的 `.fields("keyword", ...)` 若 builder 需要 `Map`，使用 `t.fields("keyword", f -> f.keyword(k -> k.ignoreAbove(256)))`。
- `bulkIndex(indexOrAlias, docs)`：若为空直接返回；用 `client.bulk(...)` 添加 `BulkOperation.of(o -> o.index(i -> i.index(indexOrAlias).id(doc.id()).document(mapper.toSource(doc))))`；`response.errors()` 为 true 时收集失败 item id（`item.error()` 非空）并抛 `SearchIndexException`。
- `deleteAll(indexOrAlias, ids)`：空列表直接返回；Bulk delete；响应中 404 结果忽略，其他 `item.error()` 非空项抛 `SearchIndexException`。
- `refreshAndCount(physicalIndex)`：`client.indices().refresh(r -> r.index(indexName))` 后 `client.count(c -> c.index(indexName)).count()`。
- `swapAliasTo(newIndex, now)`：先 `GetAliasResponse resp = client.indices().getAlias(g -> g.name(alias))` 取 `resp.aliases().keySet()` 旧索引；构造 actions：对每个旧索引 `Action.of(a -> a.remove(r -> r.index(old).alias(alias)))`，再 `Action.of(a -> a.add(ad -> ad.index(newIndex).alias(alias)))`；一次 `client.indices().updateAliases(u -> u.actions(actions))`；返回旧索引名（单个；多个时返回第一个并记录日志）。
- `deleteIndex(name)`：忽略 404（先 `exists` 判断）。
- `search(q)`：调用 `requestFactory.build(q, cfg.getIndex().getAggregationSize())` 的响应化版本（alias 可覆盖）并用 `client.search(request, Map.class)`；解析 `hits.total().value()`、每条 `hit.source()` 经 mapper 转 `SearchDocument`、`hit.highlight()`、`hit.score()`；聚合解析 `response.aggregations().get(name).sterms().buckets().array()` 映射 `key()`（String）与 `docCount()`；返回 `SearchResult`。所有 ES 运行时异常包装为 `SearchIndexException`。

注意：`SearchRequestFactory` 应接收 alias 参数或在 adapter 中替换 index；最终实现保持工厂不依赖可变全局状态，推荐 `build(SearchQuery q, int aggregationSize, String indexName)`。

- [ ] **Step 4: 运行单元测试**

Run: `mvn -q -Dtest='ElasticsearchDocumentMapperTest,SearchRequestFactoryTest' test`
Expected: PASS。

---

### Task 5: 文档校验与文档服务

**Files:**
- Create: `src/main/java/com/searchcenter/application/DocumentValidator.java`
- Create: `src/main/java/com/searchcenter/application/DocumentCommand.java`
- Create: `src/main/java/com/searchcenter/application/DocumentService.java`
- Test: `src/test/java/com/searchcenter/application/DocumentValidatorTest.java`
- Test: `src/test/java/com/searchcenter/application/DocumentServiceTest.java`

**Interfaces:**
- Produces: `record DocumentCommand(String title, String content, String category, List<String> tags, String status, Map<String,Object> attributes)`；`DocumentValidator.validate(String id, DocumentCommand cmd): ValidatedDocument`（或返回规范化后的 `DocumentCommand`，由服务组合）；`DocumentService.upsert(String id, DocumentCommand): SearchDocument`、`get(String id): SearchDocument`、`delete(String id): void`。

- [ ] **Step 1: 写失败测试**

`DocumentValidatorTest` 覆盖：
- 合法 ID `"doc-1"` 与合法属性通过；
- `id` 含空格/超 64、`title` 空白、`content` 超 1,000,000、`tags` 超 20 或元素超 50、`attributes` 超过 50 键、属性值含嵌套 Map 或 List 或字符串超 1024、属性键超 64 均抛 `InvalidRequestException`；
- `tags == null`、`attributes == null` 被规范化为空集合；字符串属性值保持，数值/布尔/null 允许。

`DocumentServiceTest`（Mockito，`Clock.fixed(Instant.parse("2026-12-27T10:00:00Z"), UTC)`）：
- 新建：`repo.findById("doc-1")` 返回 empty，保存文档 `createdAt=now`、`updatedAt=now`、`deleted=false`，tags/attributes 规范化；
- 更新：已存在 `createdAt=t0`，保存后 `createdAt=t0`、`updatedAt=now=false?`、`deleted=false`（若原已软删除则恢复）；
- 删除：不存在抛 `DocumentNotFoundException`；已删除时不重复保存；存在且活跃时保存 `deleted=true`、`updatedAt=now`；
- 查询：已删除文档 `get` 抛 `DocumentNotFoundException`，活跃返回。

示例测试片段：

```java
@Test
void createsNewDocumentWithClockTimestamps() {
    when(repo.findById("doc-1")).thenReturn(Optional.empty());
    DocumentCommand cmd = new DocumentCommand("标题", "正文", "技术", List.of("搜索"), "PUBLISHED", Map.of("year", 2026));
    SearchDocument saved = service.upsert("doc-1", cmd);
    assertThat(saved.createdAt()).isEqualTo(NOW);
    assertThat(saved.updatedAt()).isEqualTo(NOW);
    assertThat(saved.deleted()).isFalse();
    verify(repo).save(saved);
}
```

- [ ] **Step 2: 实现 validator 与 service**

`DocumentValidator`（`@Component`）：
- `ID_PATTERN = Pattern.compile("[A-Za-z0-9._:-]{1,64}")`；
- 校验 ID/title/content/category/status/tags/attributes 规则与设计文档 9.1 完全一致；`normalizeTags` 负责去首尾空白、null → 空列表；`normalizeAttributes` null → 空 Map；
- 属性值类型仅允许 `String`（≤1024）、`Number`、`Boolean`、`null`；拒绝 `Map`/`Collection`/数组以及其他类型。

`DocumentService`（`@Service`，构造器注入 `DocumentRepository`、`DocumentValidator`、`Clock`）：
- `upsert`：`DocumentValidator.normalize(id, command)` 得到规范化值；`now = clock.instant()`；`existing = repo.findById(id)`；`createdAt = existing.map(SearchDocument::createdAt).orElse(now)`；构造 `SearchDocument(id, ..., deleted=false, createdAt, now)`；`repo.save(doc)`；返回 doc。
- `get`：`repo.findById(id).filter(d -> !d.deleted()).orElseThrow(() -> new DocumentNotFoundException("Document not found: " + id))`。
- `delete`：`existing = repo.findById(id).orElseThrow(...)`；若 `existing.deleted()` 直接返回；构造 `deleted=true`、`updatedAt=now`、其余不变的新记录保存；不需要 `@Transactional`（单条 upsert 自动提交），可加 `@Transactional` 以保证语义清晰。

- [ ] **Step 3: 运行测试**

Run: `mvn -q -Dtest='DocumentValidatorTest,DocumentServiceTest' test`
Expected: PASS。

---

### Task 6: 搜索服务

**Files:**
- Create: `src/main/java/com/searchcenter/application/SearchService.java`
- Test: `src/test/java/com/searchcenter/application/SearchServiceTest.java`

**Interfaces:**
- Consumes: 原始 `SearchQuery`（可能含 null 列表、null sort、非法分页）与 `SearchIndexPort`。
- Produces: `SearchService.search(SearchQuery query): SearchResult`，返回已规范化/校验的查询结果。

- [ ] **Step 1: 写测试**

测试点：
- `page`/`size` 由调用方归一化后传入（服务签名接收已填默认值的 `int page/size`；API 层负责默认 1/10）；`page < 1`、`size < 1`、`size > 100`、`page * size > 10000` 抛 `InvalidRequestException`；
- `query == null` 或全空白时显式 `SortOption.RELEVANCE` 抛 `InvalidRequestException`；
- `sort == null` 时：有词 → `RELEVANCE`；空词 → `UPDATED_AT_DESC`；
- 查询词 `trim()`；categories/statuses/tags null → 空列表，空白元素被过滤；传入 `SearchIndexPort` 的 `SearchQuery` 符合预期；使用 `Math.multiplyExact` 或 long 检查溢出；
- `SearchIndexException` 原样传播。

```java
@Test
void rejectsRelevanceSortForBlankQuery() {
    SearchQuery q = new SearchQuery("  ", List.of(), List.of(), List.of(), SortOption.RELEVANCE, 1, 10);
    assertThatThrownBy(() -> service.search(q)).isInstanceOf(InvalidRequestException.class);
}

@Test
void defaultsBlankQueryToUpdatedAtDesc() {
    when(index.search(any())).thenReturn(new SearchResult(0, 1, 10, List.of(), Map.of()));
    service.search(new SearchQuery(null, null, null, null, null, 1, 10));
    ArgumentCaptor<SearchQuery> cap = ArgumentCaptor.forClass(SearchQuery.class);
    verify(index).search(cap.capture());
    assertThat(cap.getValue().sort()).isEqualTo(SortOption.UPDATED_AT_DESC);
    assertThat(cap.getValue().categories()).isEmpty();
}
```

- [ ] **Step 2: 实现 `SearchService`**

```java
@Service
public class SearchService {
    private final SearchIndexPort index;
    public SearchService(SearchIndexPort index) { this.index = index; }

    public SearchResult search(SearchQuery query) {
        if (query.page() < 1 || query.size() < 1 || query.size() > 100) {
            throw new InvalidRequestException("page must be >= 1 and size must be between 1 and 100");
        }
        if ((long) query.page() * query.size() > 10_000L) {
            throw new InvalidRequestException("page * size must not exceed 10000");
        }
        String text = query.query() == null ? "" : query.query().trim();
        SortOption sort = query.sort();
        if (sort == null) {
            sort = text.isEmpty() ? SortOption.UPDATED_AT_DESC : SortOption.RELEVANCE;
        } else if (sort == SortOption.RELEVANCE && text.isEmpty()) {
            throw new InvalidRequestException("RELEVANCE sort requires a non-blank query");
        }
        SearchQuery normalized = new SearchQuery(text, clean(query.categories()), clean(query.statuses()),
            clean(query.tags()), sort, query.page(), query.size());
        return index.search(normalized);
    }

    private List<String> clean(List<String> values) {
        if (values == null) return List.of();
        return values.stream().filter(Objects::nonNull).map(String::trim).filter(v -> !v.isEmpty()).toList();
    }
}
```

- [ ] **Step 3: 运行测试**

Run: `mvn -q -Dtest=SearchServiceTest test`
Expected: PASS。

---

### Task 7: 增量同步服务与调度

**Files:**
- Create: `src/main/java/com/searchcenter/application/SyncService.java`
- Create: `src/main/java/com/searchcenter/application/SyncScheduler.java`
- Test: `src/test/java/com/searchcenter/application/SyncServiceTest.java`

**Interfaces:**
- Consumes: `DocumentRepository`、`SearchIndexPort`、`SyncCheckpointRepository`、`JobLockPort`、`SearchCenterProperties`、`Clock`。
- Produces: `SyncService.syncOnce(): void`（获取不到锁直接返回，不抛错）；`SyncService.getStatus(): SyncCheckpoint`；`SyncScheduler.run()`。

- [ ] **Step 1: 写测试**

用 Mockito 覆盖：
1. **锁被占用**：`lock.tryAcquire(...)` 返回 false → 不调用 `findChangedAfter` / `index` / 不抛异常；
2. **空变更**：`findChangedAfter` 返回空列表 → 不写检查点，`saveRunResult(..., "SUCCEEDED", null, ...)`；
3. **活跃与软删除混合批**：返回 2 条活跃 + 1 条 `deleted=true`（不足 batch limit）→ `bulkIndex(alias, activeDocs)` 一次、`deleteAll(alias, List.of(deletedId))` 一次、`saveProgress` 以最后一行的 `(updatedAt, id)` 调用（含删除行）、`saveRunResult SUCCEEDED`、`release`；
4. **Bulk 失败**：`bulkIndex` 抛 `SearchIndexException` → `saveProgress` 从未调用、`saveRunResult(..., "FAILED", nonNull, ...)`、`release`、异常向上抛出；
5. **重叠窗口**：checkpoint `lastUpdatedAt = T`、`overlapSeconds = 5` → 第一次 `findChangedAfter(T-5s, "", batchSize)`，且第二批若返回满批继续用最后一行 `(t,id)` 查询；`checkpoint == null` 时从 `Instant.EPOCH`、`""` 开始；
6. **租约续期失败**：`lock.renew` 在批处理后返回 false → 抛 `IllegalStateException`、不推进后续检查点、`release`。

示例：

```java
@Test
void dispatchesUpsertsAndDeletesAndAdvancesCheckpoint() {
    Instant now = Instant.parse("2026-12-27T10:00:00Z");
    Instant t1 = Instant.parse("2026-12-27T09:59:00Z");
    Instant t2 = Instant.parse("2026-12-27T09:59:01Z");
    when(clock.instant()).thenReturn(now);
    when(lock.tryAcquire(eq("search_index_maintenance"), anyString(), eq(now), eq(Duration.ofSeconds(60)))).thenReturn(true);
    when(checkpoints.find("search_document")).thenReturn(Optional.of(new SyncCheckpoint(
        "search_document", t1, "doc-1", now, "SUCCEEDED", null, now)));
    SearchDocument active = doc("doc-2", false, t1);
    SearchDocument deleted = doc("doc-3", true, t2);
    when(documents.findChangedAfter(t1.minusSeconds(5), "", 500)).thenReturn(List.of(active, deleted));
    when(lock.renew(eq("search_index_maintenance"), anyString(), any(), eq(Duration.ofSeconds(60)))).thenReturn(true);

    service.syncOnce();

    verify(index).bulkIndex("search_documents", List.of(active));
    verify(index).deleteAll("search_documents", List.of("doc-3"));
    verify(checkpoints).saveProgress("search_document", t2, "doc-3", now);
    verify(checkpoints).saveRunResult("search_document", now, "SUCCEEDED", null, now);
    verify(lock).release(eq("search_index_maintenance"), anyString());
}
```

- [ ] **Step 2: 实现 `SyncService` 与 `SyncScheduler`**

`SyncService` 关键逻辑：

```java
public void syncOnce() {
    Instant now = clock.instant();
    String syncName = "search_document";
    Duration lease = Duration.ofSeconds(props.getSync().getLockLeaseSeconds());
    String owner = "sync:" + UUID.randomUUID();
    if (!locks.tryAcquire(props.getMaintenanceLockName(), owner, now, lease)) {
        return;
    }
    boolean resultRecorded = false;
    try {
        SyncCheckpoint cp = checkpoints.find(syncName).orElse(null);
        Instant fromTime = cp == null || cp.lastUpdatedAt() == null ? Instant.EPOCH
            : cp.lastUpdatedAt().minusSeconds(props.getSync().getOverlapSeconds());
        String fromId = cp == null || cp.lastUpdatedAt() == null || props.getSync().getOverlapSeconds() > 0 ? "" : cp.lastId();
        int batchSize = props.getSync().getBatchSize();
        String alias = props.getIndex().getAliasName();
        while (true) {
            List<SearchDocument> rows = documents.findChangedAfter(fromTime, fromId, batchSize);
            if (rows.isEmpty()) break;
            List<SearchDocument> active = rows.stream().filter(d -> !d.deleted()).toList();
            List<String> deletedIds = rows.stream().filter(SearchDocument::deleted).map(SearchDocument::id).toList();
            if (!active.isEmpty()) index.bulkIndex(alias, active);
            if (!deletedIds.isEmpty()) index.deleteAll(alias, deletedIds);
            SearchDocument last = rows.get(rows.size() - 1);
            Instant progressedAt = clock.instant();
            checkpoints.saveProgress(syncName, last.updatedAt(), last.id(), progressedAt);
            if (!locks.renew(props.getMaintenanceLockName(), owner, progressedAt, lease)) {
                throw new IllegalStateException("Lost maintenance lock during sync");
            }
            if (rows.size() < batchSize) break;
            fromTime = last.updatedAt();
            fromId = last.id();
        }
        Instant finished = clock.instant();
        checkpoints.saveRunResult(syncName, finished, "SUCCEEDED", null, finished);
        resultRecorded = true;
    } catch (RuntimeException ex) {
        Instant failedAt = clock.instant();
        checkpoints.saveRunResult(syncName, failedAt, "FAILED", truncate(ex.getMessage(), 1024), failedAt);
        resultRecorded = true;
        throw ex;
    } finally {
        locks.release(props.getMaintenanceLockName(), owner);
    }
}

public SyncCheckpoint getStatus() {
    return checkpoints.find("search_document").orElseThrow(() -> new IllegalStateException("Sync checkpoint missing"));
}
```

说明：测试中 `clock.instant()` 多次返回同一 `now`；若 `clock` 使用固定值，则 `saveProgress` 与 `saveRunResult` 的 `updatedAt` 都是 `now`，与示例吻合。`resultRecorded` 变量最终可移除（保留不影响逻辑）；异常路径必须重新抛出交由调度器记录日志。`SyncScheduler`：

```java
@Component
public class SyncScheduler {
    private static final Logger log = LoggerFactory.getLogger(SyncScheduler.class);
    private final SyncService syncService;
    private final SearchCenterProperties properties;
    public SyncScheduler(SyncService syncService, SearchCenterProperties properties) {
        this.syncService = syncService;
        this.properties = properties;
    }
    @Scheduled(fixedDelayString = "${search-center.sync.fixed-delay-ms:5000}")
    public void run() {
        if (!properties.getSync().isEnabled()) return;
        try {
            syncService.syncOnce();
        } catch (RuntimeException ex) {
            log.error("Incremental sync failed", ex);
        }
    }
}
```

- [ ] **Step 3: 运行测试**

Run: `mvn -q -Dtest=SyncServiceTest test`
Expected: PASS。

---

### Task 8: 全量重建服务、Worker 与执行器

**Files:**
- Create: `src/main/java/com/searchcenter/application/ReindexWorker.java`
- Create: `src/main/java/com/searchcenter/application/ReindexService.java`
- Create: `src/main/java/com/searchcenter/config/ReindexExecutorConfig.java`
- Test: `src/test/java/com/searchcenter/application/ReindexWorkerTest.java`
- Test: `src/test/java/com/searchcenter/application/ReindexServiceTest.java`

**Interfaces:**
- Consumes: `DocumentRepository`、`SearchIndexPort`、`ReindexJobRepository`、`JobLockPort`、`SearchCenterProperties`、`Clock`。
- Produces: `ReindexService.trigger(): ReindexJob`（创建并提交任务，返回 PENDING 作业）；`ReindexService.getJob(String id): ReindexJob`；`ReindexWorker.execute(String jobId, String owner): void`；名为 `reindexExecutor` 的 `ThreadPoolTaskExecutor` Bean（单线程）。

- [ ] **Step 1: 写 ReindexWorker 测试（核心场景）**

1. **成功路径**：作业 `PENDING`；持有锁；`countActive=2`；`findActiveAfterId("", 500)` 返回 2 条，之后返回空；`createVersionedIndex(now)` 返回 `search_documents_v20261227100000`；`refreshAndCount` 返回 2；`swapAliasTo` 返回 `search_documents_v20261227095959`；最终 `repo.save` 收到 `SUCCEEDED`、`previousIndex`、`processedDocs=2`、`finishedAt`；旧索引调用 `deleteIndex`；释放锁。
2. **Bulk 失败**：`bulkIndex` 抛 `SearchIndexException` → 状态 `FAILED`、`failedDocs=1`（或异常前计数，按实现定义：失败时 `failedDocs` 至少 1 并记录错误）、目标索引调用 `deleteIndex`、不调用 `swapAliasTo`、释放锁。
3. **计数不一致**：`refreshAndCount` 返回 1 而写入 2 → `FAILED`、不切换别名、删除目标索引。
4. **续租失败**：`renew` 返回 false → 按失败处理、不切别名、释放锁。

（测试通过 `when(clock.instant()).thenReturn(FIXED)` 固定时间；必要时允许 `now.plusSeconds(...)` 也不影响断言时使用 `any()`。）

- [ ] **Step 2: 实现 `ReindexWorker`**

```java
@Component
public class ReindexWorker {
    private final DocumentRepository documents;
    private final SearchIndexPort index;
    private final ReindexJobRepository jobs;
    private final JobLockPort locks;
    private final SearchCenterProperties props;
    private final Clock clock;

    public void execute(String jobId, String owner) {
        String target = null;
        boolean completed = false;
        try {
            Instant now = clock.instant();
            ReindexJob job = jobs.findById(jobId).orElseThrow(() -> new ReindexJobNotFoundException(jobId));
            target = index.createVersionedIndex(now);
            job = with(job, ReindexStatus.RUNNING, target, null, documents.countActive(), 0, 0, null, now, null, now);
            jobs.save(job);
            String lastId = "";
            long processed = 0;
            int batchSize = props.getReindex().getBatchSize();
            while (true) {
                List<SearchDocument> batch = documents.findActiveAfterId(lastId, batchSize);
                if (batch.isEmpty()) break;
                index.bulkIndex(target, batch);
                processed += batch.size();
                lastId = batch.get(batch.size() - 1).id();
                Instant tick = clock.instant();
                job = with(job, ReindexStatus.RUNNING, target, null, job.totalDocs(), processed, 0, null, job.startedAt(), null, tick);
                jobs.save(job);
                if (!locks.renew(props.getMaintenanceLockName(), owner, tick, lease())) {
                    throw new IllegalStateException("Lost maintenance lock during reindex");
                }
                if (batch.size() < batchSize) break;
            }
            long indexed = index.refreshAndCount(target);
            if (indexed != processed) {
                throw new IllegalStateException("Indexed document count mismatch: expected " + processed + " but was " + indexed);
            }
            Instant swapAt = clock.instant();
            job = with(job, ReindexStatus.SWAPPING, target, null, job.totalDocs(), processed, 0, null, job.startedAt(), null, swapAt);
            jobs.save(job);
            String previous = index.swapAliasTo(target, swapAt);
            Instant doneAt = clock.instant();
            job = with(job, ReindexStatus.SUCCEEDED, target, previous, job.totalDocs(), processed, 0, null, job.startedAt(), doneAt, doneAt);
            jobs.save(job);
            completed = true;
            if (props.getReindex().isDeleteOldIndex() && previous != null && !previous.equals(target)) {
                try { index.deleteIndex(previous); } catch (RuntimeException ex) { log.warn("Failed to delete old index {}", previous, ex); }
            }
        } catch (RuntimeException ex) {
            markFailed(jobId, target, ex);
            throw ex;
        } finally {
            locks.release(props.getMaintenanceLockName(), owner);
        }
    }
}
```

（`with(...)` 为私有构造新 `ReindexJob` 的方法；`markFailed` 重新读取作业并保存 `FAILED`、`failedDocs`（若 `processedDocs==0` 时可保持 0，但异常信息写入）、截断后的 `errorMessage`、`finishedAt=now`，并尽力 `index.deleteIndex(target)` 忽略异常；`lease()` 返回 `Duration.ofSeconds(props.getReindex().getLockLeaseSeconds())`。）

- [ ] **Step 3: 实现 `ReindexService` 与执行器**

```java
@Service
public class ReindexService {
    private Duration lease() { return Duration.ofSeconds(props.getReindex().getLockLeaseSeconds()); }
    public ReindexJob trigger() {
        String jobId = UUID.randomUUID().toString();
        String owner = "reindex:" + jobId;
        Instant now = clock.instant();
        if (!locks.tryAcquire(props.getMaintenanceLockName(), owner, now, lease())) {
            throw new ReindexConflictException("Index maintenance is already in progress");
        }
        boolean submitted = false;
        try {
            Optional<ReindexJob> stale = jobs.findActive();
            if (stale.isPresent()) {
                ReindexJob old = stale.get();
                Instant failedAt = clock.instant();
                ReindexJob failed = with(old, ReindexStatus.FAILED, old.targetIndex(), old.previousIndex(),
                    old.totalDocs(), old.processedDocs(), old.failedDocs(),
                    "Recovered stale job after maintenance lock expiry", old.startedAt(), failedAt, failedAt);
                jobs.save(failed);
                if (old.targetIndex() != null) {
                    try { index.deleteIndex(old.targetIndex()); } catch (RuntimeException ex) { log.warn("Failed to clean stale index {}", old.targetIndex(), ex); }
                }
            }
            ReindexJob job = new ReindexJob(jobId, ReindexStatus.PENDING, null, null, null, 0, 0, null, now, null, null, now);
            jobs.save(job);
            final String finalOwner = owner;
            executor.execute(() -> {
                try { worker.execute(jobId, finalOwner); }
                catch (RuntimeException ex) { log.error("Reindex job {} failed", jobId, ex); }
            });
            submitted = true;
            return job;
        } finally {
            if (!submitted) locks.release(props.getMaintenanceLockName(), owner);
        }
    }
    public ReindexJob getJob(String id) {
        return jobs.findById(id).orElseThrow(() -> new ReindexJobNotFoundException(id));
    }
}
```

`ReindexExecutorConfig` 定义 `@Bean(name = "reindexExecutor") ThreadPoolTaskExecutor`：核心/最大线程数 1、队列容量 10、线程前缀 `reindex-`、`setWaitForTasksToCompleteOnShutdown(true)`、`setAwaitTerminationSeconds(30)`。`ReindexService` 通过 `@Qualifier("reindexExecutor") Executor` 注入。

`ReindexServiceTest`：锁获取失败抛 `ReindexConflictException`；获取锁成功后存在活跃旧作业时将其标记 `FAILED`（若 `targetIndex` 非空调用 `deleteIndex`）、创建并保存 `PENDING` 新作业并提交执行器；`jobs.save` 抛异常时释放锁。

- [ ] **Step 4: 运行测试**

Run: `mvn -q -Dtest='ReindexWorkerTest,ReindexServiceTest' test`
Expected: PASS。

---

### Task 9: REST API 层与 ProblemDetail 异常处理

**Files:**
- Create: `src/main/java/com/searchcenter/api/dto/{UpsertDocumentRequest,DocumentResponse,SearchRequest,SearchFilters,SearchResponse,SearchItemResponse,AggregationBucketResponse,AggregationsResponse,ReindexAcceptedResponse,ReindexJobResponse,SyncStatusResponse}.java`
- Create: `src/main/java/com/searchcenter/api/{DocumentController,SearchController,AdminController,GlobalExceptionHandler}.java`
- Test: `src/test/java/com/searchcenter/api/ApiControllersTest.java`

**Interfaces:**
- Consumes: `DocumentService`、`DocumentCommand`、`SearchService`、`ReindexService`、`SyncService`。
- Produces: `/api/v1/documents/{id}`（PUT/DELETE/GET）、`POST /api/v1/search`、`POST /api/v1/admin/reindex`、`GET /api/v1/admin/reindex/{jobId}`、`GET /api/v1/admin/sync/status`；`ProblemDetail` 错误响应。

- [ ] **Step 1: 创建 DTO**

`UpsertDocumentRequest`（record，Jakarta 校验）：

```java
public record UpsertDocumentRequest(
    @NotBlank @Size(max = 512) String title,
    @NotBlank @Size(max = 1_000_000) String content,
    @Size(max = 64) String category,
    @Size(max = 20) List<@NotBlank @Size(max = 50) String> tags,
    @NotBlank @Size(max = 32) String status,
    Map<String, Object> attributes
) {}
```

`DocumentResponse`（字段 `id,title,content,category,tags,status,attributes,createdAt,updatedAt`，`static from(SearchDocument)`）。

`SearchFilters` 与 `SearchRequest`：

```java
public record SearchFilters(List<String> categories, List<String> statuses, List<String> tags) {}
public record SearchRequest(
    @Size(max = 500) String query,
    SearchFilters filters,
    SortOption sort,
    @Min(1) Integer page,
    @Min(1) @Max(100) Integer size
) {}
```

`SearchItemResponse`（`id,title,content,category,tags,status,attributes,createdAt,updatedAt,Double score,Map<String,List<String>> highlights`）；`AggregationBucketResponse(String key, long docCount)`；`AggregationsResponse(List<AggregationBucketResponse> categories, List<AggregationBucketResponse> statuses, List<AggregationBucketResponse> tags)`；`SearchResponse(long total,int page,int size,List<SearchItemResponse> items,AggregationsResponse aggregations)`。

`ReindexAcceptedResponse(String jobId, String status)`；`ReindexJobResponse`（对应作业字段，`static from(ReindexJob)`，Instant 序列化为 ISO）；`SyncStatusResponse`（`syncName,lastUpdatedAt,lastId,lastRunAt,lastStatus,lastError,updatedAt`）。

- [ ] **Step 2: 创建 Controller**

`DocumentController`：

```java
@RestController
@RequestMapping("/api/v1/documents")
public class DocumentController {
    @PutMapping("/{id}")
    public DocumentResponse upsert(@PathVariable String id, @Valid @RequestBody UpsertDocumentRequest req) {
        return DocumentResponse.from(service.upsert(id, new DocumentCommand(
            req.title(), req.content(), req.category(), req.tags(), req.status(), req.attributes())));
    }
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) { service.delete(id); }
    @GetMapping("/{id}")
    public DocumentResponse get(@PathVariable String id) { return DocumentResponse.from(service.get(id)); }
}
```

`SearchController`：

```java
@RestController
@RequestMapping("/api/v1/search")
public class SearchController {
    @PostMapping
    public SearchResponse search(@Valid @RequestBody SearchRequest req) {
        SearchFilters f = req.filters() == null ? new SearchFilters(null, null, null) : req.filters();
        SearchResult result = service.search(new SearchQuery(
            req.query(), f.categories(), f.statuses(), f.tags(), req.sort(),
            req.page() == null ? 1 : req.page(), req.size() == null ? 10 : req.size()));
        return SearchResponse.from(result);
    }
}
```

`AdminController`：

```java
@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {
    @PostMapping("/reindex")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ReindexAcceptedResponse reindex() {
        ReindexJob job = reindexService.trigger();
        return new ReindexAcceptedResponse(job.id(), job.status().name());
    }
    @GetMapping("/reindex/{jobId}")
    public ReindexJobResponse reindexStatus(@PathVariable String jobId) {
        return ReindexJobResponse.from(reindexService.getJob(jobId));
    }
    @GetMapping("/sync/status")
    public SyncStatusResponse syncStatus() {
        return SyncStatusResponse.from(syncService.getStatus());
    }
}
```

- [ ] **Step 3: 实现 `GlobalExceptionHandler`**

```java
@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleValidation(MethodArgumentNotValidException ex, HttpServletRequest req) {
        ProblemDetail pd = problem(HttpStatus.BAD_REQUEST, "Validation failed", "VALIDATION_ERROR", req);
        List<Map<String, String>> errors = ex.getBindingResult().getFieldErrors().stream()
            .map(fe -> Map.of("field", fe.getField(), "message", fe.getDefaultMessage() == null ? "invalid" : fe.getDefaultMessage()))
            .toList();
        pd.setProperty("errors", errors);
        return response(pd);
    }
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ProblemDetail> handleUnreadable(HttpMessageNotReadableException ex, HttpServletRequest req) {
        return response(problem(HttpStatus.BAD_REQUEST, "Malformed request body", "INVALID_REQUEST_BODY", req));
    }
    @ExceptionHandler(InvalidRequestException.class)
    ResponseEntity<ProblemDetail> handleInvalid(InvalidRequestException ex, HttpServletRequest req) {
        return response(problem(HttpStatus.BAD_REQUEST, ex.getMessage(), "INVALID_REQUEST", req));
    }
    @ExceptionHandler({DocumentNotFoundException.class, ReindexJobNotFoundException.class})
    ResponseEntity<ProblemDetail> handleNotFound(RuntimeException ex, HttpServletRequest req) {
        return response(problem(HttpStatus.NOT_FOUND, ex.getMessage(), "NOT_FOUND", req));
    }
    @ExceptionHandler(ReindexConflictException.class)
    ResponseEntity<ProblemDetail> handleConflict(ReindexConflictException ex, HttpServletRequest req) {
        return response(problem(HttpStatus.CONFLICT, ex.getMessage(), "REINDEX_IN_PROGRESS", req));
    }
    @ExceptionHandler(SearchIndexException.class)
    ResponseEntity<ProblemDetail> handleSearch(SearchIndexException ex, HttpServletRequest req) {
        log.warn("Search backend unavailable", ex);
        return response(problem(HttpStatus.SERVICE_UNAVAILABLE, "Search backend is temporarily unavailable", "SEARCH_UNAVAILABLE", req));
    }
    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnexpected(Exception ex, HttpServletRequest req) {
        log.error("Unexpected error", ex);
        return response(problem(HttpStatus.INTERNAL_SERVER_ERROR, "Internal server error", "INTERNAL_ERROR", req));
    }

    private ProblemDetail problem(HttpStatus status, String detail, String code, HttpServletRequest req) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setTitle(status.getReasonPhrase());
        pd.setInstance(URI.create(req.getRequestURI()));
        pd.setProperty("code", code);
        return pd;
    }
    private ResponseEntity<ProblemDetail> response(ProblemDetail pd) {
        return ResponseEntity.status(pd.getStatus()).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(pd);
    }
}
```

- [ ] **Step 4: 写 Controller 测试**

`ApiControllersTest` 使用 `MockMvcBuilders.standaloneSetup(...)` 并注册各 Controller 与 `GlobalExceptionHandler`：
- `DocumentController`：PUT 合法请求返回 200 与文档 JSON；DELETE 返回 204；GET 在 service 抛 `DocumentNotFoundException` 时返回 404、`application/problem+json`、`$.code = NOT_FOUND`。
- `SearchController`：POST 合法请求映射为 `SearchQuery`（验证默认 page=1,size=10、filters 透传、响应 items/aggregations 字段）；`InvalidRequestException` 返回 400 `code=INVALID_REQUEST`。
- `AdminController`：`POST /api/v1/admin/reindex` 返回 202 与 jobId；冲突抛 `ReindexConflictException` 返回 409 `code=REINDEX_IN_PROGRESS`；`GET /api/v1/admin/sync/status` 返回 200。
- 校验错误：`title` 为空白 → 400、`code=VALIDATION_ERROR`、`errors` 非空。
- `SearchIndexException` → 503、`code=SEARCH_UNAVAILABLE`。

Run: `mvn -q -Dtest=ApiControllersTest test`
Expected: PASS。（若 standalone MockMvc 默认转换器不识别 Jackson 3，则通过 `MockMvcBuilders.standaloneSetup(...).setMessageConverters(...)` 配置 Boot 4 的 Jackson 3 转换器；以实际 Boot 4.2.1 API 为准，测试须覆盖实际 JSON 序列化。）

---

### Task 10: 集成测试与最终验证

**Files:**
- Create: `src/test/java/com/searchcenter/SearchCenterIT.java`

**Interfaces:**
- Consumes: 全部生产 Bean（`DataSource`、`DocumentService`、`SearchService`、`SyncService`、`ReindexService`、`ElasticsearchClient`、`JdbcClient`）。
- Produces: 端到端验证证据；无新增生产接口。

- [ ] **Step 1: 实现 `SearchCenterIT`**

```java
package com.searchcenter;

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.druid.pool.DruidDataSource;
import com.searchcenter.application.DocumentCommand;
import com.searchcenter.application.DocumentService;
import com.searchcenter.application.ReindexService;
import com.searchcenter.application.SearchService;
import com.searchcenter.application.SyncService;
import com.searchcenter.domain.model.ReindexJob;
import com.searchcenter.domain.model.ReindexStatus;
import com.searchcenter.domain.model.SearchQuery;
import com.searchcenter.domain.model.SearchResult;
import com.searchcenter.domain.model.SortOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.ClassUtils;
import javax.sql.DataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.containers.wait.strategy.Wait;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
    "search-center.sync.enabled=false",
    "spring.flyway.enabled=true"
})
class SearchCenterIT {
    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
        .withDatabaseName("search_center").withUsername("search").withPassword("search");

    @Container
    static final GenericContainer<?> ES = new GenericContainer<>(DockerImageName.parse("search-center-es-ik:9.5.9"))
        .withExposedPorts(9200)
        .withEnv("discovery.type", "single-node")
        .withEnv("xpack.security.enabled", "false")
        .withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m")
        .waitingFor(Wait.forHttp("/").forPort(9200).forStatusCode(200).withStartupTimeout(Duration.ofMinutes(3)));

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.elasticsearch.uris", () -> "http://" + ES.getHost() + ":" + ES.getMappedPort(9200));
    }

    @Autowired DataSource dataSource;
    @Autowired DocumentService documents;
    @Autowired SearchService searches;
    @Autowired SyncService sync;
    @Autowired ReindexService reindex;

    @Test
    void usesDruidWithoutHikariAndAppliesFlyway() {
        assertThat(dataSource).isInstanceOf(DruidDataSource.class);
        assertThat(ClassUtils.isPresent("com.zaxxer.hikari.HikariDataSource", getClass().getClassLoader())).isFalse();
    }

    @Test
    void syncsChineseDocumentsAndMirrorsSoftDelete() {
        documents.upsert("doc-1", new DocumentCommand("Elasticsearch 实战", "介绍中文分词与全文检索",
            "技术", List.of("搜索", "Java"), "PUBLISHED", Map.of("year", 2026)));
        documents.upsert("doc-2", new DocumentCommand("MySQL 指南", "数据库索引与事务", "技术",
            List.of("数据库"), "DRAFT", Map.of()));
        sync.syncOnce();

        SearchResult first = searches.search(new SearchQuery("中文分词", List.of("技术"), List.of("PUBLISHED"),
            List.of("搜索"), SortOption.RELEVANCE, 1, 10));
        assertThat(first.total()).isEqualTo(1);
        assertThat(first.items().get(0).document().id()).isEqualTo("doc-1");
        assertThat(first.items().get(0).highlights()).isNotEmpty();

        documents.delete("doc-1");
        sync.syncOnce();
        SearchResult afterDelete = searches.search(new SearchQuery("中文分词", List.of(), List.of(), List.of(),
            SortOption.RELEVANCE, 1, 10));
        assertThat(afterDelete.total()).isZero();
    }

    @Test
    void reindexSwapsAliasAndCleanupOldIndex() {
        documents.upsert("doc-r1", new DocumentCommand("重建测试", "全量重建与别名切换", "技术",
            List.of("重建"), "PUBLISHED", Map.of()));
        ReindexJob accepted = reindex.trigger();
        Awaitility.await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            ReindexStatus status = reindex.getJob(accepted.id()).status();
            assertThat(status).isIn(ReindexStatus.SUCCEEDED, ReindexStatus.FAILED);
        });
        assertThat(reindex.getJob(accepted.id()).status()).isEqualTo(ReindexStatus.SUCCEEDED);
        SearchResult result = searches.search(new SearchQuery("全量重建", List.of(), List.of(), List.of(),
            SortOption.RELEVANCE, 1, 10));
        assertThat(result.total()).isGreaterThanOrEqualTo(1);
    }
}
```

说明：`MySQLContainer` 2.x 提供 `org.testcontainers.mysql.MySQLContainer`（同时也保留旧包），本计划使用新包；若 `MySQLContainer` 构造器在 2.0.5 不接受 `String`，改用 `DockerImageName.parse("mysql:8.4")`。ES 使用 `GenericContainer` 而非 `ElasticsearchContainer`，以避免其默认安全/HTTPS 行为，并直接使用带 IK 插件的本地镜像。

- [ ] **Step 2: 运行无 Docker 的单元测试**

Run: `mvn test`
Expected: 所有 `*Test` 通过（不启动容器）。

- [ ] **Step 3: 构建本地 ES+IK 镜像并运行集成测试**

启动 Docker Desktop 后执行：

```bash
cd "E:/project/idea project/search-center/search-center-java"
docker compose build elasticsearch
docker images search-center-es-ik
mvn verify
```

Expected: 镜像 `search-center-es-ik:9.5.9` 构建成功；Failsafe 执行 `SearchCenterIT` 全部通过；若 Docker 未启动，`@Testcontainers(disabledWithoutDocker = true)` 应跳过 IT 而非失败（可用 `mvn -DskipITs verify` 做无 Docker 的完整包构建）。

- [ ] **Step 4: 运行安全扫描与依赖检查**

```bash
mvn -Psecurity org.owasp:dependency-check-maven:check
mvn dependency:tree -Dincludes=co.elastic.clients:elasticsearch-java,com.alibaba:druid,com.zaxxer:HikariCP,org.springframework.data:spring-data-elasticsearch
```

Expected: 依赖树中 ES client 9.5.9、Druid 1.2.28、Spring Data ES 6.2.1，无 HikariCP；安全扫描无 CVSS >= 7.0 未处置漏洞（首次扫描可能需要下载 NVD 数据并耗时较长；若网络受限，记录未完成原因，不得伪称已通过）。

- [ ] **Step 5: 最终冒烟（可选，需本地 MySQL 与 ES）**

在本地 MySQL 创建 `search_center` 数据库、启动 `docker compose up -d elasticsearch` 后运行：

```bash
mvn spring-boot:run -Dspring-boot.run.profiles=local
```

用 curl 验证 `/api/v1/documents/{id}`、`/api/v1/search`、`/api/v1/admin/sync/status`、`/api/v1/admin/reindex` 与 `/v3/api-docs`。如本地 MySQL 未启动或缺少 `search_center` 库，记录未执行而不要创建/修改用户现有数据库。

---

## Self-Review Notes

- **Spec coverage:** 规格 §1–§13 已覆盖：引擎/客户端版本与 Druid 排除 HikariCP（Task 1）、领域端口（Task 2）、Flyway 表与作业锁（Task 3）、IK mapping/查询/别名切换（Task 4）、文档校验与软删除恢复（Task 5）、搜索排序分页校验（Task 6）、游标/重叠/幂等同步（Task 7）、重建锁/状态/别名/计数校验（Task 8）、REST 契约与 ProblemDetail（Task 9）、Druid/Flyway/中文检索/重建与安全扫描验证（Task 10）。
- **Placeholder scan:** 无 TBD/TODO；所有任务均给出文件路径、方法签名、关键代码与验证命令；实现时若 Elasticsearch 9.5.9 builder 方法签名与示例不同，以编译结果为准并保持行为/断言不变。
- **Type consistency:** `SearchQuery(page,size,sort)`、`SearchResult(items,aggregations)`、`ReindexJob.isActive()`、端口方法名在各任务中保持一致；`SearchRequestFactory` 最终签名为 `build(SearchQuery, int aggregationSize, String indexName)`，Task 4 测试相应传 `"search_documents"`。
