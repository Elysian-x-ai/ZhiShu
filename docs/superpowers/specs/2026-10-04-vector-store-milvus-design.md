# ES 与 Milvus 向量存储统一接入设计

## 1. 背景与目标

知枢当前使用 Elasticsearch 保存文档分块、Embedding 向量和权限元数据，并由 Elasticsearch 同时承担关键词检索、KNN 检索、权限过滤和 BM25 重排。现有实现将 Elasticsearch 客户端直接注入多个业务服务，导致向量存储无法在运行时替换。

本设计引入 Milvus 作为第一套专业向量数据库，同时保留 Elasticsearch 作为默认实现。管理员可以配置、测试、启用和切换向量存储。系统需要支持：

- 业务服务通过统一接口访问向量存储；
- 默认 ES 行为保持兼容；
- ES 与 Milvus 双写和历史数据回灌；
- 影子检索、质量校验和全局切换；
- Milvus 故障时回退到 ES；
- 迁移、重试、删除和双写具备幂等性；
- 保留现有权限过滤、引用字段和 Chat/Agent 检索协议。

第一阶段采用全局切换。接口预留知识库上下文，未来可以扩展到按知识库切换，但本次不引入按组织或按知识库独立路由。

## 2. 范围与非目标

本次范围包括向量存储抽象、ES 适配、Milvus 适配、管理员配置、双写、迁移、影子检索、切换、回滚、补偿任务和监控指标。

本次不改变 Embedding 模型供应商协议，不重写现有文档解析和分块逻辑，不改变用户权限模型，不要求 Milvus 完全复制 Elasticsearch 的 BM25 查询 DSL，也不在第一阶段实现多租户独立向量库路由。

## 3. 当前实现约束

当前主要耦合点如下：

- `VectorizationService` 生成向量后调用 `ElasticsearchService.bulkIndex`；
- `HybridSearchService` 直接注入 `ElasticsearchClient`，拼接 KNN、关键词、ACL 和 BM25 rescore 查询；
- `DocumentService` 和 `BootstrapKnowledgeInitializer` 直接调用 ES 删除和计数；
- `AgentToolRegistry` 直接使用 ES 客户端获取知识库统计；
- `EsConfig` 和 `EsIndexInitializer` 默认创建并初始化 ES 客户端与索引；
- MySQL `document_vectors` 保存文本和元数据，不保存真实向量；真实向量目前只在 ES 中；
- ES mapping 的向量维度当前固定为 2048；
- 当前向量文档使用随机 UUID，双写或迁移重试会产生重复记录风险。

因此，切换向量库不仅是替换一个客户端，还必须抽取写入、检索、删除、计数和健康检查边界，并补充向量数据迁移能力。

## 4. 总体架构

```mermaid
flowchart TD
    A[VectorizationService] --> R[VectorStoreRouter]
    B[HybridSearchService] --> R
    C[DocumentService] --> R
    D[BootstrapKnowledgeInitializer] --> R
    E[AgentToolRegistry] --> S[VectorStoreStats]

    R --> V[VectorStore]
    V --> ES[ElasticsearchVectorStore]
    V --> M[MilvusVectorStore]
    R --> DW[DualWriteVectorStore]
    DW --> ES
    DW --> M
    R --> Cfg[VectorStoreConfigService]
    R --> Sync[VectorStoreSyncTaskService]
```

### 4.1 统一领域对象

业务层不再使用 `EsDocument` 作为存储接口参数，新增与厂商无关的领域对象：

- `VectorRecord`：稳定 ID、文件 MD5、chunk ID、文本、页码、锚点、权限字段、向量、模型版本、维度；
- `VectorSearchQuery`：查询向量、关键词、topK、权限过滤、检索模式和可选知识库上下文；
- `VectorSearchResult`：稳定 ID、文档字段、距离或相关性分数、检索来源；
- `VectorStoreCapabilities`：语义检索、关键词检索、混合检索、标量过滤等能力声明。

稳定 ID 采用以下形式：

```text
{fileMd5}:{chunkId}:{embeddingModelVersion}
```

如果同一模型版本只允许一套向量，则 Collection 和索引层仍必须记录 `modelVersion` 与 `dimension`，防止错误混写。

### 4.2 VectorStore 接口

统一接口至少提供：

```java
void upsertBatch(List<VectorRecord> records);
List<VectorSearchResult> search(VectorSearchQuery query);
void deleteByFile(String fileMd5);
void deleteByFileAndUser(String fileMd5, String userId);
long countByFile(String fileMd5);
VectorStoreHealth health();
VectorStoreCapabilities capabilities();
```

`ElasticsearchVectorStore` 封装现有 ES bulk、delete-by-query、count、KNN、关键词和 BM25 查询 DSL。`MilvusVectorStore` 负责 Collection、向量索引、向量检索和标量过滤，不向业务层暴露 Milvus SDK 类型。

`AgentToolRegistry` 的统计能力通过 `VectorStoreStats` 或 `VectorStore` 统计接口完成，消除对 `ElasticsearchClient` 的旁路依赖。

### 4.3 Router 与工厂职责

`VectorStoreFactory` 负责根据 provider 配置创建和缓存适配器客户端；`VectorStoreRouter` 根据运行时读写状态选择单库或双写组合。业务服务只依赖 Router 或 VectorStore 接口，不自行判断 provider。

Router 的选择依据包括 `readProvider`、`writeProvider`、`dualWrite`、健康状态和迁移状态。配置刷新使用线程安全的 volatile 快照或不可变 settings 对象，更新后无需重启。

## 5. 管理员配置与运行状态

新增独立的 `vector_store_configs` 表，不复用 `model_provider_configs`。Embedding 模型和向量存储拥有不同的生命周期：前者变化通常需要重新生成向量，后者变化通常只需要迁移索引。

配置字段包括：

- `provider_code`：`es` 或 `milvus`；
- `display_name`；
- `endpoint`、`database_name`、`collection_name`；
- `dimension`、`metric_type`；
- `model_version`：目标向量库使用的 Embedding 模型版本，格式与 Embedding 客户端保持一致；
- 加密保存的认证信息；
- `enabled`、`active`；
- `updated_by`、创建和更新时间。

运行时状态单独保存或由配置服务维护：

- `read_provider`：当前读请求使用的后端；
- `write_provider`：单写模式下的写入后端；
- `dual_write`：是否同时写入两个后端；
- `migration_status`：`IDLE`、`RUNNING`、`SUCCEEDED`、`FAILED`；
- `shadow_provider`：影子检索使用的后端。

默认状态为：

```text
readProvider = es
writeProvider = es
dualWrite = false
migrationStatus = IDLE
```

管理员接口：

```text
GET  /api/v1/admin/vector-stores
PUT  /api/v1/admin/vector-stores
POST /api/v1/admin/vector-stores/{provider}/test
POST /api/v1/admin/vector-stores/migration
GET  /api/v1/admin/vector-stores/migration/{id}
```

更新配置时必须原子校验：读库必须启用且健康，写库必须启用；默认仍校验 Milvus 维度与当前 Embedding 模型一致，显式配置目标 `model_version` 时允许目标模型使用不同维度，但必须先完成对应的重嵌入迁移后才能切换读取。迁移运行中禁止直接切换 Embedding 模型。

## 6. Milvus 数据模型

Milvus Collection 按 Embedding 模型和维度版本隔离，建议命名为：

```text
knowledge_base__{modelVersion}__{dimension}
```

Collection 至少包含：

- 主键：稳定文档 ID；
- 向量字段：固定维度的 float 向量；
- `fileMd5`、`chunkId`；
- `textContent`、`pageNumber`、`anchorText`；
- `userId`、`orgTag`、`isPublic`；
- `modelVersion`、`dimension`。

`userId`、`orgTag`、`isPublic` 必须可作为标量过滤字段使用，确保 Milvus 检索与 ES 检索具备相同的权限边界。文本和引用字段保留在 Milvus 结果中，避免命中后再依赖另一套不一致的数据源。

Milvus 的索引类型、`nlist`、`nprobe` 或同类参数作为 provider 配置的一部分管理。具体参数通过固定查询集和压测结果确定，不把某一组参数硬编码为业务协议。

## 7. 写入、删除与一致性

向量化成功后由 `VectorStoreRouter` 执行写入：

- 单写模式只写当前写库；
- 双写模式先写主库，再写次库；
- 主库失败则任务失败并保留现有向量化失败状态；
- 次库失败不阻塞用户流程，写入 `vector_store_sync_tasks`，由后台补偿；
- 所有 upsert 使用稳定 ID，重试不会产生重复向量；
- 删除和重建通过 Router 同步两边，次库失败也必须记录补偿任务。

`vector_store_sync_tasks` 至少包含：

```text
operation_type  UPSERT / DELETE
file_md5
chunk_ids
source_provider
target_provider
retry_count
status
last_error
next_retry_at
created_at
updated_at
```

## 8. 历史迁移与切换流程

### 8.1 迁移来源

当目标 Milvus 的模型版本和维度与现有 ES 一致时，优先从 ES 导出已有向量，避免重复消耗 Embedding Token。当模型或维度不一致时，从 MySQL `document_vectors` 读取文本并重新调用目标模型的 Embedding 服务。目标模型版本由向量库配置持久化，迁移过程按批次生成新向量并继续使用稳定 ID。

### 8.2 迁移任务

迁移按批次执行，记录 `migrationId`、总数、成功数、失败数、检查点、错误信息和状态。失败批次单独重试，重试使用稳定 ID。迁移完成后才允许把 Milvus 设置为读库。

### 8.3 校验

切换前必须完成：

- ES 与 Milvus 文件数、chunk 数一致；Milvus 计数使用 iterator 分批读取，不能受单次查询上限影响；
- 所有向量维度与模型版本一致；
- 个人、公开、组织文档的权限过滤结果无越权；
- 引用所需的文件 MD5、chunk、页码和锚点完整；
- 固定查询集的延迟、空结果率和 Top-K 重合度达到阈值；
- Milvus Collection 和索引健康。

### 8.4 影子检索与状态机

状态顺序为：

```text
ES_READ_ES_WRITE
  → ES_READ_DUAL_WRITE
  → ES_READ_DUAL_WRITE_MILVUS_SHADOW
  → MILVUS_READ_DUAL_WRITE
  → MILVUS_READ_MILVUS_WRITE
```

影子检索阶段仍返回 ES 结果，后台对相同查询执行 Milvus 检索，只记录耗时、返回数、空结果率、Top-K 重合度和错误。发现异常时直接将 `readProvider` 切回 ES，不删除 Milvus 数据。

## 9. 检索语义与降级

ES 原生支持 BM25、KNN 和 rescore，Milvus 的核心能力是向量检索与标量过滤。公共检索协议不暴露 ES DSL，而是区分：

- 语义召回；
- 关键词召回；
- 混合融合。

Milvus 负责语义召回，ES 保留关键词召回。默认混合模式由应用层使用 RRF 或加权策略融合两边候选结果；管理员选择 Milvus 纯语义模式时才跳过关键词召回。融合后的 `SearchResult` 必须保持现有 `fileMd5`、`chunkId`、页码、锚点和 `retrievalMode` 协议，确保 ChatHandler 和引用展示不需要改动。

降级顺序：

1. 当前后端检索失败时尝试另一个健康后端；
2. Milvus 不可用时回退 ES；
3. Embedding 生成失败时沿用当前文本检索降级；
4. 连续失败后标记 provider 不健康并触发熔断，避免请求持续等待。

每个 adapter 设置连接、读取、写入和批量操作超时，并限制重试次数。

## 10. 监控与安全

记录以下指标：

```text
vector_store.search.latency
vector_store.search.error
vector_store.search.fallback
vector_store.upsert.failure
vector_store.delete.failure
vector_store.dual_write.pending
vector_store.migration.progress
vector_store.result.overlap
vector_store.result.empty_rate
```

检索日志保留 provider、模式、耗时、返回数量和是否降级，不记录用户原始问题、完整文本或向量。Milvus 凭证加密保存，接口返回时只展示脱敏信息。管理员操作继续复用现有 JWT 和管理员角色校验，并记录配置变更和迁移操作审计日志。

## 11. 测试与验收

### 11.1 单元与契约测试

- `VectorStore` 适配器的写入、检索、删除、计数和健康检查；
- Router 的单写、双写、切换、回滚和非法配置；
- 稳定 ID 的幂等 upsert、重复迁移和重复删除；
- 模型版本、维度和 metric 不匹配时拒绝写入。

### 11.2 集成测试

- 真实 ES 和 Milvus Collection 初始化；
- Milvus 标量过滤与 ES ACL 结果对比；
- Milvus 故障时 ES 回退；
- 迁移断点续传、失败批次重试和校验失败禁止切换；
- 双写补偿完成后两边数量和内容一致。

### 11.3 性能与质量验收

使用固定查询集比较 ES、Milvus 和融合模式的 P95 延迟、空结果率、Top-K 重合度和人工相关性。验收不要求结果完全相同，而要求：

- 无权限泄露；
- 引用字段不丢失；
- Milvus 语义检索延迟达到预期；
- 迁移和双写可重复执行；
- provider 故障可以自动或手动回退 ES；
- 管理员可以查看健康、迁移和补偿状态。

## 12. 分阶段落地顺序

1. 抽取 `VectorStore` 领域接口和无关 DTO；
2. 将 `ElasticsearchService` 改为 `ElasticsearchVectorStore`；
3. 改造 `HybridSearchService`、`VectorizationService`、`DocumentService`、`BootstrapKnowledgeInitializer` 和 `AgentToolRegistry`，消除 ES 旁路依赖；
4. 增加 Router、配置服务、管理员接口和健康检查；
5. 实现 Milvus Collection、索引和适配器；
6. 增加稳定 ID、双写和补偿任务；
7. 实现历史迁移、影子检索和校验；
8. 在真实 ES/Milvus 环境执行集成和性能验证；
9. 最后开放管理员切换和回滚操作。
