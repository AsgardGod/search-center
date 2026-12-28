# search-center-java

一个以 **MySQL 为事实源、Elasticsearch 为搜索索引** 的通用业务搜索后端服务。项目提供文档的增删改查、中文全文检索、结构化过滤、排序与分页、搜索高亮、聚合统计，以及从 MySQL 到 Elasticsearch 的定时增量同步和基于索引别名切换的异步全量重建。

- **写入与检索解耦**：文档写接口只写入 MySQL，不直接写 Elasticsearch。写入成功后由后台任务同步，搜索为最终一致。
- **中文检索**：基于 Elasticsearch + IK 中文分词插件，标题权重高于正文。
- **可运维**：提供同步状态查询、重建任务进度查询、维护锁、错误记录、健康检查和 OpenAPI JSON。
- **当前定位**：通用搜索基础服务，不含业务系统权限模型，部署前需要在网关或网络层补齐认证与访问控制。

## 功能概览

| 能力 | 说明 |
|---|---|
| 文档管理 | 按业务 ID 新增或更新文档、按 ID 查询有效文档、软删除文档；支持恢复已软删除文档 |
| 全文检索 | `title`、`content` 字段的中文分词检索，`title` 权重为 3，`content` 权重为 1 |
| 结构化过滤 | 按分类、状态、标签过滤 |
| 排序与分页 | 相关度排序、更新时间倒序/正序；页码从 1 开始，限制深分页 |
| 搜索高亮 | 对标题和正文返回带 `<em>...</em>` 标记的高亮片段 |
| 聚合统计 | 返回分类、状态、标签三个字段的 Top N 统计，默认每项前 20 个值 |
| 增量同步 | 定时按 `(updated_at, id)` 游标扫描 MySQL 变更并批量写入 Elasticsearch，同步软删除 |
| 全量重建 | 异步创建新物理索引、复制有效文档、校验文档数、原子切换别名、清理旧索引 |
| 并发控制 | 同步与重建共用 MySQL 租约锁，支持多实例部署时串行化索引维护 |
| 同步检查点 | 记录同步位置、最近运行时间、成功/失败状态和错误摘要，失败批次可重试 |
| 可观测与文档 | Actuator 健康检查、OpenAPI JSON、统一 ProblemDetail 错误响应 |

## 技术栈

| 类别 | 选型 |
|---|---|
| 运行时 | Java 21 |
| 框架 | Spring Boot 4.2.1、Spring MVC、Bean Validation |
| 数据访问 | Spring JDBC `JdbcClient` + Alibaba Druid 1.2.28 |
| 事实源数据库 | MySQL（Flyway 管理表结构） |
| 搜索引擎 | Elasticsearch 9.5.9 + IK Analysis 9.5.9 |
| ES 客户端 | Elasticsearch Java Client 9.5.9（由 `spring-boot-starter-data-elasticsearch` 引入） |
| API 文档 | springdoc-openapi 3.3.1，提供 `/v3/api-docs`，不包含 Swagger UI |
| 构建 | Maven 3.10.3 Wrapper（`mvnw` / `mvnw.cmd`） |
| 测试 | JUnit、Mockito、Spring MockMvc、Testcontainers |

## 总体架构

```text
                          HTTP / JSON
                               │
                               ▼
                    Controller  (/api/v1)
                               │
                               ▼
                   Service（业务编排、校验）
                     │                     │
                     ▼                     ▼
          MySQL（search_document）   Elasticsearch（search_documents 别名）
             事实源 / 查询文档            搜索与聚合实际执行位置
                     ▲                     ▲
                     │                     │
          SyncScheduler → SyncService ─────┘   定时增量同步
                     │
          ReindexService → ReindexWorker ──────→ 新物理索引 → 原子切换别名
```

核心分层和职责：

- `controller`：REST 接口、HTTP 状态码、请求与响应 DTO 映射。
- `service`：文档校验与写入、搜索参数归一化、同步与重建编排、定时调度。
- `dao`：面向业务的数据访问接口；`dao.impl` 使用 JDBC 访问 MySQL，`dao.es` 使用 Elasticsearch Java Client 管理索引和执行查询。
- `entity` / `model` / `dto`：领域实体、查询模型和 API 数据模型。
- `exception`：业务异常与统一异常处理。

## 核心流程

### 1. 文档写入与读取

1. `PUT /api/v1/documents/{id}` 对请求参数和业务规则做校验与归一化。
2. 在 MySQL 事务中按主键执行 `INSERT ... ON DUPLICATE KEY UPDATE`，写入 `search_document`。
3. 首次创建时 `created_at`、`updated_at` 都取当前 UTC 时间；更新时保留原 `created_at`，刷新 `updated_at`。
4. 对已软删除的同一 ID 再次执行 `PUT` 会把 `deleted` 置回 `0`，实现文档恢复并保留原 `created_at`。
5. `DELETE` 只把 `deleted` 置为 `1` 并刷新 `updated_at`，不物理删除记录；对已删除文档重复删除是幂等空操作。
6. `GET` 只返回未删除文档；不存在或已删除均返回 `404`。
7. 写接口不访问 Elasticsearch，因此 Elasticsearch 暂时不可用时仍可写入和读取 MySQL，但搜索结果的更新会延迟到同步恢复后。

### 2. 增量同步

`SyncScheduler` 以固定延迟调度 `SyncService.syncOnce()`，默认每 5 秒执行一次，可通过 `search-center.sync.enabled` 关闭。

每轮同步的主要步骤：

1. 尝试获取 MySQL 中的索引维护锁 `search_index_maintenance`；获取失败则跳过本轮，避免与全量重建或其他实例并发写索引。
2. 读取同步检查点表 `sync_checkpoint` 中名为 `search_document` 的记录，取其 `last_updated_at` 减去回看窗口（默认 5 秒）作为起始时间；首次运行从 `1970-01-01T00:00:00Z` 开始扫描全部记录。
3. 按 `(updated_at, id)` 升序做 keyset 分页，每批默认 500 条：
   - `deleted = 0` 的记录批量写入 Elasticsearch（Bulk index，按业务 `id` 覆盖写入）；
   - `deleted = 1` 的记录批量从 Elasticsearch 删除，删除时 ES 返回的 404 视为成功。
4. 每批写入成功后，将检查点推进到本批最后一行的 `(updated_at, id)`，并续约维护锁。
5. 单批失败时，该批不推进检查点；同一轮中此前已经成功的批次仍然保留其游标。本轮记录 `FAILED` 与错误摘要，下次调度从已保存的游标重试；成功结束时记录 `SUCCEEDED`。
6. 回看窗口用于覆盖晚提交事务；由于写入 ES 使用幂等覆盖，重复扫描同一文档不会产生重复数据。

同步过程直接以数据库当前行内容覆盖 ES 文档，不读取 ES 旧值；因此重复同步是幂等的，软删除恢复后也能重新出现在索引中。

### 3. 搜索执行

`POST /api/v1/search` 将请求转换为 Elasticsearch 查询：

- 关键词非空时，对 `title^3` 和 `content` 执行 `multi_match`，类型 `best_fields`，词间关系为 `OR`。
- 关键词为空且没有过滤条件时执行 `match_all`；关键词为空但存在过滤条件时执行布尔过滤查询。
- 查询与过滤条件共同用于命中集合，聚合也基于该命中集合计算。
- 返回精确命中总数、分页信息、文档内容、相关度分数（由 ES 返回）和高亮片段。
- 具体的排序、分页、过滤和聚合规则见下方“搜索接口”章节。

### 4. 全量重建

调用 `POST /api/v1/admin/reindex` 触发全量重建，后台单线程执行器（核心线程 1、最大线程 1、队列容量 10）执行以下流程：

1. 尝试获取索引维护锁；锁被占用时返回 `409 REINDEX_IN_PROGRESS`。
2. 获取锁后检查是否还有 `PENDING`、`RUNNING` 或 `SWAPPING` 的旧作业。若存在，由于此时已能取得已过期的锁，会先将旧作业标记为 `FAILED` 并记录“锁过期后恢复”的错误；旧作业有目标索引且不处于 `SWAPPING` 时，尽力删除其目标索引。
3. 创建 `PENDING` 作业并提交后台执行。
4. 后台任务创建带版本号的新物理索引，默认命名为 `search_documents_v{yyyyMMddHHmmss}`（UTC）。如果该秒已经被占用，则继续尝试后续秒数，最多尝试 60 个候选名称。
5. 统计 MySQL 中 `deleted = 0` 的文档数作为 `totalDocs`，按主键 `id` 升序批量读取有效文档并写入目标物理索引，每批更新 `processedDocs` 并续约维护锁。
6. 刷新目标索引并核对 ES 中的文档数与已处理文档数；数量不一致视为失败。
7. 校验通过后先把作业状态改为 `SWAPPING`，再通过 Elasticsearch 别名 API 原子地将 `search_documents` 别名从旧物理索引切换到新物理索引。
8. 作业状态改为 `SUCCEEDED`，记录 `previousIndex`；默认清理旧物理索引（`delete-old-index: true`）。旧索引删除失败只记录告警，不会把已成功的重建改判失败。
9. 任一步骤失败时，作业标记为 `FAILED`，`failedDocs` 至少为 1，并记录错误信息。若失败发生在别名切换前，会尽力删除目标索引，原有别名和旧索引保持不变；若切换已经完成，则不清理目标索引。
10. 在 `finally` 中仅当锁仍属于当前任务时才释放锁。

作业状态流转为：

```text
PENDING ──→ RUNNING ──→ SWAPPING ──→ SUCCEEDED
               │            │
               └────────────┴──────→ FAILED
```

全量重建期间增量同步会因为共用维护锁而暂时跳过；重建完成后，增量同步从原检查点继续，并通过回看窗口补齐重建期间 MySQL 中的变更。重建时数据库仍可正常接受写入。

### 5. 索引生命周期

- 应用启动时由 `SearchIndexInitializer` 检查 `search_documents` 别名是否存在。
- 别名不存在时，自动创建一个带版本号的空物理索引，并建立指向它的写别名。
- 之后所有文档写入、删除、搜索和聚合都通过别名访问，不直接依赖某个固定物理索引名。
- 启动时只保证索引和别名可用，不会同步阻塞地搬运 MySQL 数据；首次启动后的数据由增量同步从起始游标逐步写入，也可以立即调用全量重建。
- ES 索引 mapping 使用 `dynamic: strict`，未声明的字段会被拒绝，避免字段结构漂移。

## 数据模型

所有表由 Flyway 脚本 [V1__init.sql](src/main/resources/db/migration/V1__init.sql) 在启动时自动创建，时间字段统一按 UTC 存储，精度为毫秒。

| 表 | 作用 | 关键字段 |
|---|---|---|
| `search_document` | 文档事实源和增量同步扫描表 | `id`（主键，同时也是 ES `_id`）、`title`、`content`、`category`、`tags`（JSON 字符串数组）、`status`、`attributes`（JSON 对象）、`deleted`、`created_at`、`updated_at`；索引 `idx_search_document_sync(updated_at, id)` |
| `sync_checkpoint` | 增量同步检查点 | `sync_name`（主键，当前固定为 `search_document`）、`last_updated_at`、`last_id`、`last_run_at`、`last_status`、`last_error`、`updated_at` |
| `reindex_job` | 全量重建作业及进度 | `id`（UUID）、`status`、`target_index`、`previous_index`、`total_docs`、`processed_docs`、`failed_docs`、`error_message`、`created_at`、`started_at`、`finished_at`、`updated_at` |
| `job_lock` | 同步与重建共用的租约锁 | `lock_name`（主键）、`owner`、`locked_until`、`updated_at` |

Elasticsearch 文档字段如下：

| 字段 | ES 类型 | 用途 |
|---|---|---|
| `id` | `keyword` | 业务 ID，同时作为 `_id` |
| `title` | `text`，`ik_max_word` 索引、`ik_smart` 搜索，并带 `title.keyword` 子字段 | 标题检索和加权 |
| `content` | `text`，`ik_max_word` 索引、`ik_smart` 搜索 | 正文检索 |
| `category` | `keyword` | 分类过滤与聚合 |
| `status` | `keyword` | 状态过滤与聚合 |
| `tags` | `keyword` | 标签过滤与聚合 |
| `attributes` | `flattened` | 扩展属性 |
| `createdAt` / `updatedAt` | `date` | ISO-8601 UTC 时间，`updatedAt` 用于排序 |

索引默认 1 个分片、0 个副本，可在配置中调整。

## API 说明

所有业务接口前缀为 `/api/v1`，请求和响应均为 JSON（错误响应为 `application/problem+json`）。

### 接口总览

| 方法 | 路径 | 功能 | 成功响应 |
|---|---|---|---|
| `PUT` | `/api/v1/documents/{id}` | 新增、覆盖更新或恢复文档 | `200 OK` |
| `GET` | `/api/v1/documents/{id}` | 查询有效文档 | `200 OK` |
| `DELETE` | `/api/v1/documents/{id}` | 软删除文档 | `204 No Content` |
| `POST` | `/api/v1/search` | 搜索、过滤、分页、高亮、聚合 | `200 OK` |
| `POST` | `/api/v1/admin/reindex` | 触发异步全量重建 | `202 Accepted` |
| `GET` | `/api/v1/admin/reindex/{jobId}` | 查询重建作业进度 | `200 OK` |
| `GET` | `/api/v1/admin/sync/status` | 查询增量同步检查点状态 | `200 OK` |

其他端点：

- `GET /actuator/health`、`GET /actuator/info`：暴露健康检查和基本信息（健康详情默认不返回）。
- `GET /v3/api-docs`：OpenAPI JSON；项目没有打包 Swagger UI 页面。

### 文档管理接口

#### `PUT /api/v1/documents/{id}`

请求示例：

```http
PUT /api/v1/documents/doc-1
Content-Type: application/json
```

```json
{
  "title": "Elasticsearch 实战",
  "content": "介绍中文分词与全文检索。",
  "category": "技术",
  "tags": ["搜索", "Java"],
  "status": "PUBLISHED",
  "attributes": {
    "author": "张三",
    "year": 2026
  }
}
```

成功返回完整文档，包括 `id`、`createdAt`、`updatedAt`：

```json
{
  "id": "doc-1",
  "title": "Elasticsearch 实战",
  "content": "介绍中文分词与全文检索。",
  "category": "技术",
  "tags": ["搜索", "Java"],
  "status": "PUBLISHED",
  "attributes": {
    "author": "张三",
    "year": 2026
  },
  "createdAt": "2026-12-27T08:00:00Z",
  "updatedAt": "2026-12-27T08:00:00Z"
}
```

字段校验与归一化规则：

| 字段 | 规则 |
|---|---|
| 路径 `id`（`PUT`） | 必填，匹配 `[A-Za-z0-9._:-]{1,64}` |
| `title` | 非空白，不超过 512 字符；保存前去除首尾空白 |
| `content` | 非空白，不超过 1,000,000 字符；正文内容不做 trim |
| `category` | 可空；填写时不超过 64 字符，去除首尾空白后若为空则保存为 `null` |
| `tags` | 可空，字符串数组；最多 20 个，元素不能为空白且单个不超过 50 字符；去除各标签首尾空白，不自动去重 |
| `status` | 非空白，不超过 32 字符；去除首尾空白，不限定枚举值 |
| `attributes` | 可空 JSON 对象；最多 50 个键，每个键非空白且不超过 64 字符；值只允许字符串（不超过 1024 字符）、数值、布尔值或 `null`，禁止嵌套对象、数组等其他类型 |

`GET /api/v1/documents/{id}` 返回同样的文档结构；文档不存在或已软删除时返回 404。

`DELETE /api/v1/documents/{id}`：文档不存在返回 404；文档有效时执行软删除并返回 204；文档已经软删除时也返回 204，不重复写入。

### 搜索接口

#### `POST /api/v1/search`

请求示例：

```json
{
  "query": "中文分词",
  "filters": {
    "categories": ["技术"],
    "statuses": ["PUBLISHED"],
    "tags": ["搜索", "Java"]
  },
  "sort": "RELEVANCE",
  "page": 1,
  "size": 10
}
```

响应示例：

```json
{
  "total": 1,
  "page": 1,
  "size": 10,
  "items": [
    {
      "id": "doc-1",
      "title": "Elasticsearch 实战",
      "content": "介绍中文分词与全文检索。",
      "category": "技术",
      "tags": ["搜索", "Java"],
      "status": "PUBLISHED",
      "attributes": {
        "author": "张三",
        "year": 2026
      },
      "createdAt": "2026-12-27T08:00:00Z",
      "updatedAt": "2026-12-27T08:00:00Z",
      "score": 1.25,
      "highlights": {
        "content": ["介绍<em>中文分词</em>与全文检索。"]
      }
    }
  ],
  "aggregations": {
    "categories": [
      { "key": "技术", "docCount": 1 }
    ],
    "statuses": [
      { "key": "PUBLISHED", "docCount": 1 }
    ],
    "tags": [
      { "key": "Java", "docCount": 1 },
      { "key": "搜索", "docCount": 1 }
    ]
  }
}
```

请求字段与检索语义：

| 字段 | 规则 |
|---|---|
| `query` | 可省略或为空；非空时去除首尾空白，最长 500 字符。对 `title^3`、`content` 执行 `multi_match`，`best_fields`，默认 `OR` 语义 |
| `filters.categories` | 分类取值列表；同一字段内多个值为 `OR`，与其它过滤字段为 `AND` |
| `filters.statuses` | 状态取值列表；同一字段内多个值为 `OR`，与其它过滤字段为 `AND` |
| `filters.tags` | 标签取值列表；多个标签必须同时满足，即 `AND` 语义 |
| `sort` | `RELEVANCE` 按相关度分数降序；`UPDATED_AT_DESC`、`UPDATED_AT_ASC` 按 `updatedAt` 字段降序或升序；不传时，有关键词默认 `RELEVANCE`，无关键词默认 `UPDATED_AT_DESC` |
| `page` | 页码从 1 开始，默认 1 |
| `size` | 每页条数，默认 10，范围 1–100 |

补充约束：

- `page * size` 不得超过 10,000，超过时返回 400。
- 关键词为空时显式指定 `sort: "RELEVANCE"` 返回 400。
- 只有关键词非空时才生成高亮，字段为 `title` 和 `content`，标签为 `<em>` / `</em>`。
- 聚合名称为 `categories`、`statuses`、`tags`，分别对应 ES 的 `category`、`status`、`tags` 字段；每项聚合默认返回按文档数排序的前 20 个桶。
- 返回的 `total` 为精确命中总数；`items` 中包含完整文档字段，而不仅是摘要。

### 运维管理接口

#### 触发全量重建

```http
POST /api/v1/admin/reindex
```

成功返回 `202 Accepted`：

```json
{
  "jobId": "6a8ef8f4-8e92-4d7a-9e0d-3fa3a6f6f8a3",
  "status": "PENDING"
}
```

以下情况返回 `409 Conflict`：

- 当前维护锁仍被增量同步或另一个重建任务持有；
- 其他实例正在执行索引维护，尚未释放租约。

#### 查询重建作业

```http
GET /api/v1/admin/reindex/{jobId}
```

响应字段：

```json
{
  "jobId": "6a8ef8f4-8e92-4d7a-9e0d-3fa3a6f6f8a3",
  "status": "RUNNING",
  "targetIndex": "search_documents_v20261227100000",
  "previousIndex": null,
  "totalDocs": 1200,
  "processedDocs": 500,
  "failedDocs": 0,
  "errorMessage": null,
  "createdAt": "2026-12-27T10:00:00Z",
  "startedAt": "2026-12-27T10:00:01Z",
  "finishedAt": null
}
```

未知 `jobId` 返回 404。`status` 取值：`PENDING`、`RUNNING`、`SWAPPING`、`SUCCEEDED`、`FAILED`。

#### 查询增量同步状态

```http
GET /api/v1/admin/sync/status
```

响应字段：

```json
{
  "syncName": "search_document",
  "lastUpdatedAt": "2026-12-27T09:59:58Z",
  "lastId": "doc-1",
  "lastRunAt": "2026-12-27T10:00:02Z",
  "lastStatus": "SUCCEEDED",
  "lastError": null,
  "updatedAt": "2026-12-27T10:00:02Z"
}
```

`lastUpdatedAt` 与 `lastId` 表示已经成功同步到的游标，`lastRunAt`、`lastStatus`、`lastError` 表示最近一次同步运行结果。同步失败时错误摘要会保存到 `lastError`（最长 1024 字符）。

### 错误响应

所有业务异常统一转换为 RFC 7807 `ProblemDetail`，响应类型为 `application/problem+json`，包含 `title`、`status`、`detail`、`instance`，并带有业务错误码 `code`。

| HTTP 状态 | `code` | 场景 |
|---|---|---|
| 400 | `VALIDATION_ERROR` | Bean Validation 校验失败（`@Valid`）；响应含 `errors` 数组，每项包含 `field`、`message` |
| 400 | `INVALID_REQUEST` | 业务规则校验失败，例如非法 ID、文档字段超限、分页参数或排序组合非法 |
| 400 | `INVALID_REQUEST_BODY` | 请求体不是合法 JSON、缺少请求体或枚举值无法反序列化 |
| 404 | `NOT_FOUND` | 文档不存在/已软删除，或重建作业不存在 |
| 409 | `REINDEX_IN_PROGRESS` | 维护锁被占用或已有重建任务在运行 |
| 503 | `SEARCH_UNAVAILABLE` | Elasticsearch 请求或索引操作失败，客户端只收到统一提示，不泄露底层堆栈 |
| 500 | `INTERNAL_ERROR` | 未预期的服务端异常 |

示例：

```json
{
  "type": "about:blank",
  "title": "Not Found",
  "status": 404,
  "detail": "Document not found: missing",
  "instance": "/api/v1/documents/missing",
  "code": "NOT_FOUND"
}
```

## 配置说明

配置文件位置：

- 通用配置：[application.yml](src/main/resources/application.yml)
- 本地调试日志配置：[application-local.yml](src/main/resources/application-local.yml)（仅把 `com.searchcenter` 日志级别调为 `DEBUG`）
- 本地 Elasticsearch + IK 容器定义：[compose.yaml](compose.yaml)

### 环境变量

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `SERVER_PORT` | `8080` | HTTP 服务端口 |
| `DB_URL` | `jdbc:mysql://localhost:3306/search_center?...&serverTimezone=UTC...` | MySQL JDBC 地址 |
| `DB_USERNAME` | `root` | MySQL 用户名 |
| `DB_PASSWORD` | 配置文件内预置了非空默认值 | MySQL 密码，应通过环境变量覆盖 |
| `ES_URIS` | `https://127.0.0.1:9200` | Elasticsearch 地址 |
| `ES_USERNAME` | `elastic` | Elasticsearch 用户名 |
| `ES_PASSWORD` | 配置文件内预置了非空默认值 | Elasticsearch 密码，应通过环境变量覆盖 |

> 安全提示：仓库的 [application.yml](src/main/resources/application.yml) 中写有可直接使用的默认口令，只适合本地开发；任何共享或生产环境都应轮换并使用环境变量/密钥管理覆盖。

### 业务配置

| 配置项 | 默认值 | 说明 |
|---|---|---|
| `search-center.maintenance-lock-name` | `search_index_maintenance` | 同步与重建共用的锁名 |
| `search-center.index.alias-name` | `search_documents` | 搜索别名 |
| `search-center.index.shards` | `1` | 新建物理索引的分片数 |
| `search-center.index.replicas` | `0` | 新建物理索引的副本数；生产建议至少 1 |
| `search-center.index.aggregation-size` | `20` | 每个聚合返回的最大桶数 |
| `search-center.sync.enabled` | `true` | 是否启用定时增量同步 |
| `search-center.sync.fixed-delay-ms` | `5000` | 上一轮结束后距下一轮调度的延迟（毫秒） |
| `search-center.sync.batch-size` | `500` | 增量同步每批处理的文档数 |
| `search-center.sync.overlap-seconds` | `5` | 增量同步回看窗口，用于覆盖晚提交事务 |
| `search-center.sync.lock-lease-seconds` | `60` | 同步维护锁的租约时长 |
| `search-center.reindex.batch-size` | `500` | 全量重建每批读取的文档数 |
| `search-center.reindex.delete-old-index` | `true` | 别名切换成功后是否删除旧物理索引 |
| `search-center.reindex.lock-lease-seconds` | `60` | 重建维护锁的租约时长 |

其他基础配置：

- Druid 连接池默认初始 5、最小空闲 5、最大活跃 20、最大等待 3000 ms；启用 `stat` 统计和慢 SQL 日志（阈值 1000 ms），Druid 监控台与 Web 统计过滤器默认关闭。
- Flyway 默认启用，启动时自动执行数据库迁移。
- Actuator 仅暴露 `health`、`info`，健康详情设置为 `never`。
- `springdoc.api-docs.enabled=true`，OpenAPI JSON 默认启用；没有配置 Swagger UI。
- 虚拟线程显式关闭（`spring.threads.virtual.enabled=false`）。

## 快速开始

### 前置条件

- JDK 21。
- Maven Wrapper 可直接使用；首次运行会下载 Maven 3.10.3。
- 可通过 JDBC 访问的 MySQL 8.x，并提前创建数据库：

```sql
CREATE DATABASE search_center
  CHARACTER SET utf8mb4
  COLLATE utf8mb4_0900_ai_ci;
```

表结构不需要手工创建，应用启动时由 Flyway 执行迁移。

- Docker Desktop（用于启动本地 Elasticsearch 或运行集成测试）。

### 1. 启动带 IK 的 Elasticsearch

```powershell
docker compose up -d --build
```

[compose.yaml](compose.yaml) 会基于 Elasticsearch 9.5.9 构建镜像并安装 IK Analysis 9.5.9，暴露 `9200` 端口，以单节点方式启动。该 Compose 设置了 `xpack.security.enabled=false`，关闭了安全认证（包括 HTTPS），因此 `9200` 使用明文 HTTP。索引 mapping 使用 `ik_max_word` 和 `ik_smart` 分析器，因此不能直接连接没有安装 IK 插件的原生 ES。

> **注意**：[application.yml](src/main/resources/application.yml) 的默认 ES 地址是 `https://127.0.0.1:9200` 且带有默认账号密码，而仓库自带的 Compose 启动的是无认证的 HTTP ES。使用该 Compose 时，必须显式设置 `ES_URIS=http://localhost:9200`，并清空 `ES_USERNAME`、`ES_PASSWORD`。连接自有安全集群时才使用 `https://` 和对应凭据。

### 2. 配置连接并启动应用

PowerShell 示例：

```powershell
$env:DB_URL = "jdbc:mysql://localhost:3306/search_center?useUnicode=true&characterEncoding=utf8&serverTimezone=UTC&useSSL=false&allowPublicKeyRetrieval=true"
$env:DB_USERNAME = "root"
$env:DB_PASSWORD = "<你的 MySQL 密码>"

# 使用仓库自带的 compose.yaml 时：
$env:ES_URIS = "http://localhost:9200"
$env:ES_USERNAME = ""
$env:ES_PASSWORD = ""

.\mvnw.cmd spring-boot:run
```

也可以打包后运行：

```powershell
.\mvnw.cmd clean package
java -jar target\search-center-java-0.0.1-SNAPSHOT.jar
```

启动后可访问：

- 健康检查：`http://localhost:8080/actuator/health`
- 基本信息：`http://localhost:8080/actuator/info`
- OpenAPI JSON：`http://localhost:8080/v3/api-docs`

首次启动时 Flyway 会创建四张表并初始化同步检查点；ES 中不存在 `search_documents` 别名时，应用会创建空的初始物理索引。之后可通过文档接口写入数据并等待定时同步完成，再调用搜索接口。

## 测试

```powershell
# 运行单元测试和 Web 切片测试（不需要 Docker）
.\mvnw.cmd test

# 运行测试并执行集成测试（需要 Docker 和已构建的 ES/IK 镜像）
.\mvnw.cmd verify
```

集成测试位于 [SearchCenterIT.java](src/test/java/com/searchcenter/SearchCenterIT.java)，使用 Testcontainers 启动 MySQL 8.4 和镜像 `search-center-es-ik:9.5.9`。运行 `verify` 前建议先执行 `docker compose build` 生成该镜像；Docker 不可用时该类会被自动跳过（`disabledWithoutDocker = true`）。集成测试覆盖 Flyway 迁移、Druid 数据源、文档写入到同步搜索、中文检索/过滤/聚合、软删除同步、全量重建与别名切换等场景。

可选的依赖漏洞扫描：

```powershell
.\mvnw.cmd -Psecurity org.owasp:dependency-check-maven:check
```

## 项目结构

```text
search-center-java/
├── compose.yaml                       # 本地 Elasticsearch + IK 容器
├── docker/elasticsearch-ik/           # 带 IK 插件的 ES 镜像 Dockerfile
├── pom.xml
├── mvnw / mvnw.cmd
├── docs/superpowers/                  # 设计规格与实施计划
└── src/
    ├── main/
    │   ├── java/com/searchcenter/
    │   │   ├── SearchCenterApplication.java
    │   │   ├── config/                # 配置属性、调度、时钟、线程池、OpenAPI
    │   │   ├── controller/            # 文档、搜索、管理接口
    │   │   ├── service/               # 校验、搜索、同步、重建业务
    │   │   ├── dao/                   # 数据访问接口及 JDBC / ES 实现
    │   │   ├── dto/                   # 请求、响应及命令对象
    │   │   ├── entity/                # 文档、检查点、重建作业等
    │   │   ├── model/                 # 查询、命中、排序、聚合模型
    │   │   └── exception/             # 自定义异常与全局异常处理
    │   └── resources/
    │       ├── application.yml
    │       ├── application-local.yml
    │       └── db/migration/V1__init.sql
    └── test/java/com/searchcenter/    # 单元测试、Web 测试、集成测试
```

核心实现位置：

- 文档写入与软删除：`DocumentService`、`DocumentValidator`、`JdbcDocumentRepository`
- 搜索查询构建：`SearchService`、`SearchRequestFactory`、`ElasticsearchIndexRepository`
- 增量同步：`SyncScheduler`、`SyncService`、`SyncCheckpointRepository`
- 全量重建：`ReindexService`、`ReindexWorker`、`ElasticsearchIndexRepository`
- 并发锁：`JdbcJobLockRepository`
- 索引映射与别名：`ElasticsearchIndexRepository`、`SearchIndexInitializer`

## 实现边界与注意事项

- **无内置认证授权**：项目没有引入 Spring Security，写接口、管理接口、Actuator 和 OpenAPI JSON 均未做用户认证或角色鉴权。生产部署必须放在网关/内网之后，或额外引入认证授权与 TLS；不要把管理接口直接暴露到公网。
- **最终一致**：文档写入 MySQL 成功即返回，ES 更新存在调度延迟（默认约每 5 秒一轮，再加上同步处理耗时）。写入后立刻搜索可能暂时查不到最新内容。
- **仅软删除可被同步感知**：应用不会物理删除数据库行；同步扫描的是 MySQL 中仍存在的行。如果绕过应用直接在 MySQL 中物理删除记录，增量同步无法得知该删除，ES 中可能残留旧文档，需要通过全量重建修正。
- **搜索依赖 ES，文档读写依赖 MySQL**：ES 不可用时搜索返回 503，但文档增删改查和 GET 仍可用；同步任务会记录失败并按检查点重试。MySQL 不可用时整个应用无法正常工作。
- **高亮为原始 HTML 片段**：高亮使用 `<em>` / `</em>` 标签包裹原文，原文内容未做 HTML 清洗。前端若直接渲染为 HTML，需要自行做白名单净化或按纯文本处理，避免 XSS。
- **未配置跨域**：项目没有 CORS 配置；浏览器跨域访问需由统一网关或额外配置处理。
- **重建作业队列有限**：单实例后台重建执行器只有一个工作线程，队列容量为 10；通常依靠维护锁保证同时最多一个重建任务运行。
- **当前范围之外**：向量/混合检索、同义词管理后台、多租户与字段级权限、Kafka/CDC 实时同步和用户权限体系；项目仅提供 OpenAPI JSON，未打包 Swagger UI。

## 现有自动化测试范围

- 文档校验、归一化和文档生命周期（新增、更新、恢复、软删除、幂等、未找到）。
- 搜索参数边界、默认排序、关键词与过滤归一化、ES 查询 DSL、高亮字段和聚合定义。
- REST 控制器状态码、JSON 结构、错误响应体与重建冲突映射。
- 增量同步锁竞争、空变更集、批量游标推进、软删除分发、失败不推进本批检查点、租约丢失处理。
- 全量重建锁竞争、过期作业恢复、索引创建与分页写入、数量校验失败、别名切换、旧索引清理和失败清理。
- Testcontainers 集成场景：Flyway、Druid、OpenAPI/健康检查、中文检索、软删除同步、重建别名切换。
