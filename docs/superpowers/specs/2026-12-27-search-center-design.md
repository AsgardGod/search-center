# search-center 设计规格

- 日期：2026-12-27
- 状态：待用户评审
- 代码根目录：`E:\project\idea project\search-center\search-center-java`
- 项目坐标（默认）：`com.searchcenter:search-center-java`，基础包 `com.searchcenter`

## 1. 目标与范围

### 1.1 目标

建设一个基于 Elasticsearch 的通用业务搜索后端服务：

- 支持中文全文检索、结构化过滤、排序、高亮和聚合。
- 以 MySQL 为事实源，首期通过通用表 `search_document` 承载业务数据。
- 定时轮询同步 MySQL 增量变更到 Elasticsearch，支持软删除同步。
- 支持手动触发全量重建，通过索引别名原子切换，重建期间不影响正常搜索。
- 为后续接入向量/混合检索预留扩展点。

### 1.2 一期范围

- 文档新增/更新、软删除、按 ID 查询。
- 搜索接口：关键词、分类/状态/标签过滤、排序、分页、高亮、聚合。
- 增量同步调度、同步状态查询。
- 异步全量重建及作业状态查询。
- Flyway 数据库迁移、OpenAPI 文档、Actuator 健康检查。
- 单元测试、Web 切片测试、基于 Testcontainers 的集成测试。

### 1.3 非目标（一期不做）

- 向量检索、混合检索、rerank。
- 同义词/分词词典管理后台。
- 多租户、字段级权限。
- Kafka/CDC 实时同步、微服务拆分。
- 用户与权限体系（生产部署前通过网关或后续引入 Spring Security 补齐认证）。

## 2. 已确认的技术决策

| 决策项 | 结论 |
|---|---|
| 搜索引擎 | Elasticsearch 9.5.9（服务端）+ IK 9.5.9 分词插件 |
| 搜索客户端 | Spring Data Elasticsearch 6.2.1 + Elasticsearch Java Client 9.5.9 |
| 基础框架 | Spring Boot 4.2.1，Java 21，Maven 3.8.1（同时提供 Maven Wrapper 3.10.3） |
| 连接池 | Alibaba Druid 1.2.28，使用 `druid-spring-boot-4-starter`，排除 HikariCP |
| 数据访问 | `spring-boot-starter-jdbc` + `JdbcClient`，不引入 JPA/MyBatis/Lombok |
| 数据源方案 | MySQL 通用表 `search_document` + 定时轮询增量同步 + 手动全量重建 |
| API 文档 | springdoc-openapi 3.3.1（`springdoc-openapi-starter-webmvc-api`，仅 OpenAPI JSON，不打包 Swagger UI） |
| 服务鉴权 | 一期不引入 Spring Security，生产部署必须前置鉴权与网络隔离 |

### 2.1 搜索引擎选择说明

- 选择 Elasticsearch 9.5.9 而非 9.6.0：9.5.9 于 2026-12-22 发布，包含同期安全修复；9.6.0 发布更早，未包含这批修复。9.5.x 也与 Spring Data Elasticsearch 6.2.1 内置客户端线一致。
- Spring Data Elasticsearch 6.2.1 默认管理 Elasticsearch Java Client 9.5.7，本项目显式对齐到 9.5.9。若集成验证发现 9.5.9 客户端与 Spring Data 6.2.1 不兼容，则回退到 9.5.7 并重新执行漏洞核对，同时记录变更原因。
- 未选 OpenSearch 3.10.1：其 Spring 集成由社区维护（`spring-data-opensearch` 3.2.0，对应 Boot 4.2.0），版本跟随略慢；仅当 Apache 2.0 许可证或 AWS 托管成为硬约束时作为替代。
- 未选 Solr、Meilisearch、Typesense、Vespa：分别在 Spring 集成、分布式与复杂查询、相关度调优与业务搜索深度或运维复杂度上不适合作为一期主引擎。
- 许可证提示：Elasticsearch 采用 Elastic License 2.0 / SSPL / AGPLv3 三选一。作为独立服务内部调用通常不传染业务代码；若未来对外提供托管或转售服务，需要法务评估。

### 2.2 Druid 接入说明

- 依赖：`com.alibaba:druid-spring-boot-4-starter:1.2.28`，并从 `spring-boot-starter-jdbc` 排除 `com.zaxxer:HikariCP`。
- 兼容性：该 starter 以 Boot 4.0.0-M3 编译，其引用的 `org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration`、`DataSourceProperties` 等类经核对仍存在于 Boot 4.2.1 的 `spring-boot-jdbc` 模块中；Boot BOM 会把传递依赖统一到 4.2.1。实现时用启动测试验证实际生效的是 `DruidDataSource`。
- 若运行时验证该 starter 与 Boot 4.2.1 自动配置存在不兼容，则回退为直接依赖 `com.alibaba:druid:1.2.28` 并手动声明 `DruidDataSource` Bean，不引入其他连接池。
- 默认连接池配置：`initial-size=5`、`min-idle=5`、`max-active=20`、`max-wait=3000ms`、`validation-query=SELECT 1`、`test-while-idle=true`、`test-on-borrow=false`、`test-on-return=false`、`time-between-eviction-runs-millis=60000`、`min-evictable-idle-time-millis=300000`，均可通过配置覆盖。
- 监控：启用 `stat` 过滤器与慢 SQL 日志（默认慢 SQL 阈值 1000ms）；Druid `StatViewServlet` 与 `WebStatFilter` 默认关闭，禁止无鉴权暴露监控页面。

## 3. 依赖与版本

### 3.1 运行时与构建

| 组件 | 版本 | 说明 |
|---|---|---|
| JDK | 21（本地 21.0.12.1 LTS） | `maven.compiler.release=21` |
| Spring Boot | 4.2.1 | 继承 `spring-boot-starter-parent`，大部分依赖由 BOM 管理 |
| Maven | 本地 3.8.1；Wrapper 3.10.3 | Boot 4.2 要求 Maven >= 3.6.3；项目需同时支持本地 3.8.1 与 Wrapper |
| Maven Wrapper | 3.10.3 | 提交 `mvnw` / `mvnw.cmd` 及 wrapper 配置 |
| Elasticsearch Server | 9.5.9 | Docker Compose / 部署使用 |
| IK Analysis | 9.5.9 | 与 ES 9.5.9 精确匹配 |

### 3.2 应用依赖

| 依赖 | 版本来源 | 版本 | 用途 |
|---|---|---|---|
| `spring-boot-starter-parent` | 显式 | 4.2.1 | 父 POM 与依赖管理 |
| `spring-boot-starter-webmvc` | Boot BOM | 4.2.1 | REST API、Tomcat 11.0.30 |
| `spring-boot-starter-validation` | Boot BOM | 4.2.1 | 请求参数校验 |
| `spring-boot-starter-actuator` | Boot BOM | 4.2.1 | 健康检查与运行信息 |
| `spring-boot-starter-jdbc` | Boot BOM | 4.2.1 | JDBC 与事务；排除 HikariCP |
| `druid-spring-boot-4-starter` | 显式 | 1.2.28 | Druid 连接池与监控配置 |
| `spring-boot-starter-flyway` | Boot BOM | 4.2.1 | 数据库迁移 |
| `flyway-mysql` | Boot BOM | 12.11.0 | MySQL 支持 |
| `com.mysql:mysql-connector-j` | Boot BOM | 26.10.0 | MySQL 驱动 |
| `spring-boot-starter-data-elasticsearch` | Boot BOM | 4.2.1 | 引入 Spring Data Elasticsearch 6.2.1 |
| `co.elastic.clients:elasticsearch-java` | 显式覆盖 | 9.5.9 | 与 ES 服务端对齐 |
| `org.springdoc:springdoc-openapi-starter-webmvc-api` | 显式 | 3.3.1 | OpenAPI JSON（`/v3/api-docs`）；不引入含漏洞的 Swagger UI 静态资源 |
| `spring-boot-starter-test` | Boot BOM | 4.2.1 | 单元与 Web 测试（JUnit Jupiter 6.1.3、AssertJ 3.27.7、Mockito 5.24.0） |
| Web 测试 starter | Boot BOM | 4.2.1 | 实现阶段按 Boot 4 模块化测试依赖选择对应 starter |
| `org.testcontainers` 模块 | Boot BOM | 2.0.5 | 集成测试；实现阶段核对 2.x 模块坐标 |
| `org.owasp:dependency-check-maven` | 显式 | 13.1.0 | 漏洞扫描插件（要求 Maven >= 3.8.1、Java >= 11） |

### 3.3 其他由 Boot 4.2.1 管理的版本

Spring Framework 7.1.1、Spring Security 7.2.1（一期不引入）、Jackson 3.1.9、Logback 1.6.8、Micrometer 1.18.1、Hibernate Validator（随 validation starter）、Tomcat 11.0.30。

### 3.4 漏洞与版本策略

- “无漏洞的新版本”定义为：审计时点无已知漏洞，不能保证未来不出现 0-day。
- 审计时点已核对核心依赖的 OSV 记录及官方安全公告；Elasticsearch 服务端漏洞不纳入 OSV 完整覆盖，需持续跟踪 Elastic 安全公告。
- 通过 Maven Profile `security` 执行 `dependency-check:check`，CVSS >= 7.0 时构建失败；误报需写入经过评审的 suppression 文件。
- 已记录误报：`io.opentelemetry:opentelemetry-api:1.68.0` 命中 CVE-2026-54285，但该漏洞实际影响 OpenTelemetry JavaScript 客户端（`@opentelemetry/core` < 2.8.0 / Node.js，GHSA-8988-4f7v-96qf），依据写入 `dependency-check-suppressions.xml`。
- 本地 MySQL 8.0.33 仅用于开发；生产建议使用仍在支持期的最新补丁（优先 MySQL 8.4 LTS），上线前执行 Flyway 12.11 + 集成测试验证兼容性。

## 4. 总体架构

采用模块化单体，不拆微服务，不引入消息队列或额外中间件。

```text
com.searchcenter
├── SearchCenterApplication.java
├── config            配置属性、线程池/调度/时钟、OpenAPI
├── controller        REST Controller
├── service           文档、搜索、同步、重建业务编排与调度
├── dao               数据访问接口
│   ├── impl          JDBC 实现（MySQL 事实源）
│   └── es            Elasticsearch 实现、索引管理、查询构建
├── entity            SearchDocument、SyncCheckpoint、ReindexJob 等实体
├── model             SearchQuery、SearchResult、SearchHit 等查询与结果模型
├── dto               请求/响应 DTO 与 DocumentCommand
└── exception         自定义异常与 GlobalExceptionHandler
```

### 4.1 分层职责

- `controller`：仅处理 HTTP 协议、参数校验和 DTO 映射，不直接依赖 JDBC/ES 客户端类型。
- `service`：编排事务、业务规则、同步和重建流程，依赖 `dao` 接口。
- `dao`：数据访问接口，包括 `DocumentRepository`、`SearchIndexRepository`、`SyncCheckpointRepository`、`ReindexJobRepository`、`JobLockRepository`。
- `dao.impl`：基于 `JdbcClient` 实现 MySQL 数据访问，时间统一使用 UTC 写入 `DATETIME(3)`。
- `dao.es`：使用原生 `ElasticsearchClient` 实现 Bulk、别名、建索引、查询与高亮；不把 ES 类型泄漏到 Controller/Service。
- `entity` / `model`：领域实体与检索查询/结果模型。
- `dto`：API 请求、响应与内部命令对象。
- `exception`：自定义异常与全局异常处理。
- `config`：配置属性、Bean 装配、时钟/线程池/调度与 OpenAPI。
- 不采用直接暴露 Spring Data Repository 的方案，避免复杂查询、重建、同步和后续切换引擎受限于 Repository 抽象。

## 5. 数据模型

所有表由 Flyway `V1__init.sql` 创建。时间字段统一存储 UTC。

### 5.1 `search_document`

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `VARCHAR(64)` | PK | 业务文档 ID，同时作为 ES 文档 `_id` |
| `title` | `VARCHAR(512)` | NOT NULL | 标题 |
| `content` | `LONGTEXT` | NOT NULL | 正文 |
| `category` | `VARCHAR(64)` | NULL | 分类 |
| `tags` | `JSON` | NOT NULL | 字符串数组，默认 `[]` |
| `status` | `VARCHAR(32)` | NOT NULL | 状态值 |
| `attributes` | `JSON` | NOT NULL | 扁平化扩展属性对象，默认 `{}` |
| `deleted` | `TINYINT(1)` | NOT NULL DEFAULT 0 | 软删除标记 |
| `created_at` | `DATETIME(3)` | NOT NULL | 创建时间 |
| `updated_at` | `DATETIME(3)` | NOT NULL | 更新时间 |

索引：`idx_search_document_sync (updated_at, id)` 用于增量同步游标扫描。

### 5.2 `sync_checkpoint`

| 字段 | 类型 | 说明 |
|---|---|---|
| `sync_name` | `VARCHAR(64)` PK | 同步任务名，默认 `search_document` |
| `last_updated_at` | `DATETIME(3)` NULL | 已成功同步位置的时间部分 |
| `last_id` | `VARCHAR(64)` NULL | 已成功同步位置的 ID 部分 |
| `last_run_at` | `DATETIME(3)` NULL | 最近一次运行时间 |
| `last_status` | `VARCHAR(16)` NULL | `SUCCEEDED` / `FAILED` |
| `last_error` | `VARCHAR(1024)` NULL | 最近一次错误摘要 |
| `updated_at` | `DATETIME(3)` NOT NULL | 记录更新时间 |

### 5.3 `reindex_job`

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | `VARCHAR(36)` PK | UUID 作业 ID |
| `status` | `VARCHAR(16)` NOT NULL | `PENDING` / `RUNNING` / `SWAPPING` / `SUCCEEDED` / `FAILED` |
| `target_index` | `VARCHAR(128)` NULL | 目标物理索引名 |
| `previous_index` | `VARCHAR(128)` NULL | 切换前的物理索引名 |
| `total_docs` | `BIGINT` NULL | 从 MySQL 读取并处理的文档总数 |
| `processed_docs` | `BIGINT` NOT NULL DEFAULT 0 | 处理成功数 |
| `failed_docs` | `BIGINT` NOT NULL DEFAULT 0 | 处理失败数 |
| `error_message` | `VARCHAR(2048)` NULL | 失败原因摘要 |
| `created_at` | `DATETIME(3)` NOT NULL | 创建时间 |
| `started_at` | `DATETIME(3)` NULL | 开始执行时间 |
| `finished_at` | `DATETIME(3)` NULL | 完成时间 |
| `updated_at` | `DATETIME(3)` NOT NULL | 更新时间 |

### 5.4 `job_lock`

| 字段 | 类型 | 说明 |
|---|---|---|
| `lock_name` | `VARCHAR(64)` PK | 默认 `search_index_maintenance` |
| `owner` | `VARCHAR(128)` NOT NULL | 持锁实例与任务标识 |
| `locked_until` | `DATETIME(3)` NOT NULL | 租约到期时间 |
| `updated_at` | `DATETIME(3)` NOT NULL | 更新时间 |

用途：增量同步与全量重建共用同一把索引维护锁，保证多实例下同一时刻只有一个写入 ES 的任务。持锁期间定期续约（默认租约 60 秒，每 20 秒续约）；实例异常退出后租约到期可被重新获取。获取锁使用条件更新/事务保证原子性。

## 6. 写入与增量同步

### 6.1 文档写入

- `PUT /api/v1/documents/{id}` 在 MySQL 事务中写入或更新 `search_document`，`created_at` 仅首次写入，`updated_at` 每次由服务端更新为当前 UTC 时间。
- `DELETE /api/v1/documents/{id}` 将 `deleted` 置为 1 并更新 `updated_at`，不物理删除。
- MySQL 写入成功后即返回，不等待 ES 同步；搜索为最终一致，延迟由轮询间隔决定。

### 6.2 增量轮询

- 调度：`@Scheduled` 固定延迟执行，默认间隔 5000ms，批大小 500，回看重叠窗口 5 秒；均通过配置属性覆盖。
- 获取索引维护锁；获取失败则跳过本轮（说明重建或其他实例正在执行）。
- 游标查询按 `(updated_at, id)` 字典序 keyset 分页：

```sql
SELECT ... FROM search_document
WHERE updated_at > :fromTime OR (updated_at = :fromTime AND id > :fromId)
ORDER BY updated_at ASC, id ASC
LIMIT :batch
```

- 每轮开始位置为 `checkpoint.last_updated_at - overlap`、ID 从空串开始，以覆盖晚提交事务；首次运行（无检查点）从最早时间开始。由于每次读取的都是数据库当前最新行并幂等 upsert，重叠扫描不会造成陈旧覆盖。
- 游标查询不筛选 `deleted`：根据每行当前状态决定操作，`deleted = 0` 执行 ES upsert，`deleted = 1` 执行 ES 删除（ES 返回 404 视为成功）；若 MySQL 中该行已物理删除（仅可能在同步间隙发生），同样执行 ES 删除。
- Bulk 请求逐项检查失败结果：任一项失败则本批不推进检查点，记录错误并在下一轮重试；成功批次完成后将检查点更新为本批最后一行的 `(updated_at, id)`。
- 幂等性：ES 以文档 `id` 为 `_id` 全量替换 upsert，重复同步安全。若 MySQL 中文档已不存在（物理删除），同样执行 ES 删除并视为成功。
- 同步失败时更新 `last_run_at`、`last_status=FAILED`、`last_error`，但不移动游标。

## 7. 全量重建

### 7.1 触发

- `POST /api/v1/admin/reindex` 创建 `PENDING` 作业并返回 `202 Accepted` 与作业 ID。
- 若索引维护锁被占用或已有 `PENDING`/`RUNNING`/`SWAPPING` 作业，则返回 `409 Conflict`。
- 后台单线程执行器消费作业。

### 7.2 执行步骤

1. 获取索引维护锁（阻塞重试或依赖锁释放后由后台线程重试），状态置为 `RUNNING`，记录开始时间。
2. 生成物理索引名：`search_documents_v{yyyyMMddHHmmss}`，使用显式 settings/mapping 创建索引。
3. 按主键 keyset 分页读取 `deleted = 0` 的文档：`WHERE id > :lastId ORDER BY id ASC LIMIT :batch`，批量 Bulk 写入目标索引，并更新 `total_docs`、`processed_docs`、`failed_docs`。
4. 若读取或 Bulk 出现失败项：终止任务，删除目标索引（尽力而为），状态置为 `FAILED`，原别名与旧索引保持不变。
5. 刷新目标索引，校验目标索引文档数与成功写入数一致且失败数为 0；校验失败按失败流程处理。
6. 状态置为 `SWAPPING`，调用 ES 别名 API 原子地将 `search_documents` 别名从旧索引切换到目标索引，并记录 `previous_index`。
7. 状态置为 `SUCCEEDED`，设置结束时间；释放锁。默认删除旧物理索引；若删除失败只记录告警，不影响搜索与任务成功状态。
8. 增量同步在锁释放后恢复，从原检查点继续扫描并携带重叠窗口，补齐重建期间 MySQL 发生的新增/更新/删除。

### 7.3 索引生命周期与启动

- 首次启动若 `search_documents` 别名不存在，则自动创建一个空的初始物理索引和别名，保证服务可启动、查询可用。
- 应用对 ES 的所有读写均通过别名 `search_documents` 进行。
- 进程崩溃恢复：锁租约到期后允许新任务获取；`RUNNING` 且租约过期的历史作业在后续重建启动时标记为 `FAILED`，其遗留目标索引尽力清理。

## 8. Elasticsearch 索引与查询设计

### 8.1 Mapping 字段

`dynamic: strict`，未知字段直接拒绝，防止结构漂移。

| 字段 | ES 类型 | 说明 |
|---|---|---|
| `id` | `keyword` | 业务 ID（同时使用 `_id`） |
| `title` | `text`，`analyzer=ik_max_word`，`search_analyzer=ik_smart`，子字段 `title.keyword`（`ignore_above=256`） | 标题参与全文检索与精确排序 |
| `content` | `text`，`analyzer=ik_max_word`，`search_analyzer=ik_smart` | 正文全文检索 |
| `category` | `keyword` | 过滤、排序、聚合 |
| `status` | `keyword` | 过滤、聚合 |
| `tags` | `keyword` | 过滤、聚合 |
| `attributes` | `flattened` | 扁平扩展属性 |
| `createdAt` | `date` | ISO-8601 UTC 时间 |
| `updatedAt` | `date` | ISO-8601 UTC 时间，排序 |

- 软删除文档不写入 ES；同步到删除状态时从 ES 移除。
- Settings：`number_of_shards`、`number_of_replicas` 配置化；本地开发默认 1 分片、0 副本，生产建议至少 1 副本并按数据量调整分片。
- IK 插件提供 `ik_max_word` / `ik_smart` 分析器名称，无需额外自定义 analysis 定义。

### 8.2 查询行为

- 请求包含 `query`、`filters`（`categories`、`statuses`、`tags`）、`sort`、`page`、`size`。
- `query` 为空时使用 `match_all`；非空时对 `title^3`、`content` 做 `multi_match`，`type=best_fields`，默认 `operator=OR`。`query` 最大长度 500 字符。
- 过滤：`category`、`status`、`tags` 使用 `term`/`terms`。同一字段多个值之间为 OR，不同字段之间为 AND；多标签过滤采用 AND 语义（文档必须包含所有指定标签）。
- 排序：`RELEVANCE`、`UPDATED_AT_DESC`、`UPDATED_AT_ASC`。`sort` 省略时，非空关键词默认 `RELEVANCE`，空关键词默认 `UPDATED_AT_DESC`；若空关键词显式指定 `RELEVANCE`，返回 400 校验错误。
- 分页：`page` 从 1 开始，默认 1；`size` 默认 10，最大 100；限制 `page * size <= 10000`，超限返回 400。深分页后续演进为 `search_after`。
- 高亮：`title` 与 `content`，前置 `<em>`、后置 `</em>`。
- 聚合：返回 `category`、`status`、`tags` 的 `terms` 聚合，默认每个聚合返回前 20 项；聚合基于当前查询与全部过滤条件计算，后续如需分面联动再改用 `post_filter`。
- 响应包含 `total`、`page`、`size`、`items`、`aggregations`；`items` 含文档字段、相关度分数（若有）和高亮片段。

### 8.3 后续向量检索扩展点

一期不实现。后续可在 mapping 增加 `dense_vector` 字段，查询层扩展 kNN 与混合排序（如 RRF）；`SearchIndexRepository` 与查询 DTO 已隔离 ES 细节，演进不影响 API 层与同步主流程。

## 9. REST API 契约

统一前缀 `/api/v1`。请求与响应为 JSON。

### 9.1 文档接口

| 方法 | 路径 | 说明 | 成功响应 |
|---|---|---|---|
| `PUT` | `/api/v1/documents/{id}` | 新增或更新文档（写 MySQL） | `200 OK`，返回完整文档 |
| `DELETE` | `/api/v1/documents/{id}` | 软删除；不存在返回 404，已删除返回 204 | `204 No Content` |
| `GET` | `/api/v1/documents/{id}` | 查询有效文档；不存在或已删除返回 404 | `200 OK` |

`PUT` 请求体：

```json
{
  "title": "Elasticsearch 实战",
  "content": "全文检索与中文分词……",
  "category": "技术",
  "tags": ["搜索", "Java"],
  "status": "PUBLISHED",
  "attributes": { "author": "张三", "year": 2026 }
}
```

校验规则：`id` 匹配 `[A-Za-z0-9._:-]{1,64}`；`title` 非空且不超过 512 字符；`content` 非空且不超过 1,000,000 字符；`category` 可为空，填写时不超过 64 字符；`tags` 为字符串数组，最多 20 个，元素非空且单个不超过 50 字符；`status` 非空且不超过 32 字符（不限定枚举值，由业务约定）；`attributes` 必须为 JSON 对象，一期禁止嵌套对象与数组值，最多 50 个键，每个键不超过 64 字符，值仅允许字符串（不超过 1024 字符）、数值、布尔值或 null。

对已软删除的 `id` 再次执行 `PUT` 会恢复文档（`deleted` 置回 0），保留原 `created_at` 并更新 `updated_at`。

### 9.2 搜索接口

`POST /api/v1/search`

```json
{
  "query": "中文分词",
  "filters": {
    "categories": ["技术"],
    "statuses": ["PUBLISHED"],
    "tags": ["搜索"]
  },
  "sort": "RELEVANCE",
  "page": 1,
  "size": 10
}
```

响应：

```json
{
  "total": 2,
  "page": 1,
  "size": 10,
  "items": [
    {
      "id": "doc-1",
      "title": "Elasticsearch 实战",
      "content": "……",
      "category": "技术",
      "tags": ["搜索", "Java"],
      "status": "PUBLISHED",
      "attributes": { "author": "张三" },
      "createdAt": "2026-12-27T08:00:00Z",
      "updatedAt": "2026-12-27T08:00:00Z",
      "score": 1.25,
      "highlights": { "title": ["Elasticsearch 实战"], "content": ["……<em>中文分词</em>……"] }
    }
  ],
  "aggregations": {
    "categories": [{ "key": "技术", "docCount": 2 }],
    "statuses": [{ "key": "PUBLISHED", "docCount": 2 }],
    "tags": [{ "key": "搜索", "docCount": 2 }]
  }
}
```

### 9.3 管理接口

| 方法 | 路径 | 说明 | 成功响应 |
|---|---|---|---|
| `POST` | `/api/v1/admin/reindex` | 触发异步全量重建 | `202 Accepted`，返回作业 ID 与状态 |
| `GET` | `/api/v1/admin/reindex/{jobId}` | 查询重建作业状态与进度 | `200 OK`；未知 ID 返回 404 |
| `GET` | `/api/v1/admin/sync/status` | 返回检查点、最近同步时间、状态与错误摘要 | `200 OK` |

重建作业响应字段：`jobId`、`status`、`targetIndex`、`previousIndex`、`totalDocs`、`processedDocs`、`failedDocs`、`errorMessage`、`createdAt`、`startedAt`、`finishedAt`。

### 9.4 错误处理

- 统一使用 Spring `ProblemDetail`，响应类型 `application/problem+json`。
- 扩展属性 `code` 提供稳定业务错误码，校验错误包含 `errors` 字段列表。
- 状态码：参数校验失败 400；资源不存在 404；重建冲突 409；Elasticsearch 不可用导致搜索失败 503；其余未预期异常 500，不向客户端泄露堆栈。
- 文档读写失败（MySQL）不得返回成功；ES 同步失败通过同步状态接口与日志暴露。

## 10. 配置、监控与安全边界

- Profile：`application.yml` 通用配置，`application-local.yml` 本地开发，测试使用独立配置；生产依赖环境变量注入。
- 关键环境变量：`DB_URL`、`DB_USERNAME`、`DB_PASSWORD`、`ES_URIS`、`ES_USERNAME`、`ES_PASSWORD`，同步/重建批大小与并发参数可配置；仓库不提交任何真实密码。
- Actuator 仅暴露 `health`、`info`；生产环境关闭健康详情。
- OpenAPI JSON（`/v3/api-docs`）在本地/开发环境启用；生产按需关闭或置于鉴权之后。安全审计发现 `org.webjars:swagger-ui:5.36.0` 内置的 DOMPurify 3.4.17 存在已知漏洞（CVE-2026-144292、CVE-2026-140391），且 Maven Central 暂无修复版本，因此不打包 Swagger UI。
- Druid 监控台默认关闭；仅启用慢 SQL 日志与统计过滤器，避免独立登录页暴露。
- 安全边界：一期不引入 Spring Security，因此所有写接口、管理接口及 Actuator 不得直接暴露公网；生产必须由网关或后续 Spring Security 提供认证与授权，并启用 TLS、数据库/ES 最小权限账号、网络隔离和密钥管理。
- 日志记录同步/重建的开始、结束、失败原因与耗时，不在日志输出文档正文或凭据。

## 11. 测试策略

- 单元测试：请求校验、ES 查询 DSL 构建、游标分页计算、同步与重建编排、错误状态映射、ProblemDetail 转换。
- Web 切片测试：MockMvc 验证接口状态码、JSON 契约、校验错误与并发重建 409。
- 集成测试（Testcontainers，Docker Desktop 需运行）：
  - MySQL 容器（或本地 MySQL 进行开发验证）+ Elasticsearch 9.5.9 容器，容器镜像安装 IK 9.5.9 插件。若 Testcontainers 2.x 官方 ES 模块不支持自定义插件镜像，则使用 `GenericContainer` 构建带 IK 的镜像。
  - 验证 Flyway 迁移、`DataSource` 实际为 `DruidDataSource` 且类路径不存在 HikariCP。
  - 验证文档写入 → 增量同步 → 中文检索、过滤、排序、高亮、聚合；软删除同步；同步失败不推进检查点。
  - 验证全量重建创建新索引、Bulk 写入、别名原子切换、旧索引清理及作业状态。
- 安全扫描：通过 `security` Profile 运行 OWASP dependency-check-maven 13.1.0。
- 当前环境 Docker Desktop 未启动，集成测试执行前需先启动 Docker Desktop。

## 12. 验收标准

1. 在 JDK 21 下，本地 Maven 3.8.1 与 Maven Wrapper 3.10.3 均可完成构建与测试。
2. 应用可连接本地 MySQL 与 Elasticsearch 9.5.9 + IK 9.5.9 启动，Flyway 自动创建全部表，Druid 连接池生效。
3. 通过 API 写入中文文档并等待一次同步后，`POST /api/v1/search` 能检索到文档并返回高亮、过滤、排序与聚合结果。
4. 软删除文档并在同步后可检索结果中消失。
5. 触发全量重建后，别名原子切换至新索引，旧索引清理，作业状态与进度正确；重建期间搜索仍可用。
6. 搜索依赖的 Elasticsearch 不可用时返回 503 ProblemDetail；文档读写不受影响。
7. 本地环境可访问 OpenAPI 文档，错误响应符合 ProblemDetail 契约。
8. `mvn test` 全部通过；启动 Docker Desktop 后集成测试全部通过；安全扫描无 CVSS >= 7.0 未处置漏洞。

## 13. 已确认事项与实施前置检查

已确认：

- 搜索引擎采用 Elasticsearch 9.5.9 + IK 9.5.9。
- 连接池采用 Alibaba Druid 1.2.28。
- 代码目录为 `E:\project\idea project\search-center\search-center-java`。
- 其余按本规格执行：Maven 3.8.1 可构建 + Wrapper 3.10.3、通用 `search_document` 表、一期不引入 Spring Security、保留 springdoc（仅 OpenAPI JSON，不打包 Swagger UI）。

实施阶段前置检查：

- 以实际 POM 验证 Boot 4.2.1 下 `druid-spring-boot-4-starter:1.2.28` 自动配置生效；否则回退为手动 `DruidDataSource` Bean。
- 验证 Spring Data Elasticsearch 6.2.1 与 Elasticsearch Java Client 9.5.9 的兼容性。
- 核对 Boot 4.2.1 / Testcontainers 2.0.5 的 Web 测试与 ES 容器模块坐标。
- 启动 Docker Desktop 以运行集成测试。
