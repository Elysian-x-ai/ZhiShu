# ES 与 Milvus 向量存储统一接入 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** 在保持现有 ES 检索兼容的前提下，引入统一 VectorStore 抽象、Milvus 适配、管理员运行时切换、双写迁移、影子检索和 ES 回滚能力。

**Architecture:** 业务服务只依赖 `VectorStoreRouter` 和厂商无关 DTO。ES 与 Milvus 分别实现 `VectorStore`，Router 根据持久化运行状态选择读库、写库或双写组合；迁移服务将历史向量回灌 Milvus，校验通过后再切换全局读路由。

**Tech Stack:** Java 17, Spring Boot 3.4.2, Spring Data JPA, Elasticsearch Java Client 8.10.0, Milvus Java SDK 2.4.8, JUnit 5, Mockito, H2。

**Spec:** `docs/superpowers/specs/2026-10-04-vector-store-milvus-design.md`

## Global Constraints

- 第一阶段采用全局切换；不实现按组织或按知识库独立路由。
- 默认运行状态必须保持 `readProvider=es`、`writeProvider=es`、`dualWrite=false`。
- 业务层不得直接依赖 `ElasticsearchClient` 或 Milvus SDK 类型。
- 所有向量记录使用 `{fileMd5}:{chunkId}:{embeddingModelVersion}` 稳定 ID。
- `userId`、`orgTag`、`isPublic` 必须参与权限过滤；现有引用字段必须保留。
- Milvus 不可用时 ES 模式仍可启动和工作；Milvus 连接按配置和健康状态使用。
- 不修改现有 Embedding provider 协议、解析分块逻辑和用户权限模型。
- 保留用户当前工作区修改：`docs/docker-compose.yaml` 与 `docs/zhishu-backend-rag-test-plan.html` 不得纳入本功能提交。

## Review Focus

- 稳定 ID 是否让重复向量化、双写和迁移重试幂等；由 Task 1 的 deterministic-id 测试覆盖。
- Milvus 不可用时应用是否仍能启动并回退 ES；由 Task 4 的 optional-client 与 fallback 测试覆盖。
- 双写次库失败是否进入补偿而不伪装成成功同步；由 Task 5 的 compensation 测试覆盖。
- 切换前是否阻止未迁移、未健康或维度不匹配的 provider；由 Task 3 的 state-validation 测试覆盖。
- 新检索路径是否保留 ACL 和引用字段；由 Task 6 的 permission-and-citation 测试覆盖。

### Task 1: 建立厂商无关的 VectorStore 领域契约

**Files:**
- Create: `src/main/java/com/yizhaoqi/smartpai/vector/VectorRecord.java`
- Create: `src/main/java/com/yizhaoqi/smartpai/vector/VectorSearchQuery.java`
- Create: `src/main/java/com/yizhaoqi/smartpai/vector/VectorSearchResult.java`
- Create: `src/main/java/com/yizhaoqi/smartpai/vector/VectorStore.java`
- Create: `src/main/java/com/yizhaoqi/smartpai/vector/VectorStoreCapabilities.java`
- Create: `src/main/java/com/yizhaoqi/smartpai/vector/VectorStoreHealth.java`
- Create: `src/main/java/com/yizhaoqi/smartpai/vector/VectorStoreId.java`
- Create: `src/test/java/com/yizhaoqi/smartpai/vector/VectorStoreIdTest.java`

**Interfaces:**
- Produces `VectorStore.upsertBatch(List<VectorRecord>)`, `search(VectorSearchQuery)`, `deleteByFile(String)`, `deleteByFileAndUser(String,String)`, `countByFile(String)`, `health()`, and `capabilities()`.
- Produces immutable records containing text, page, anchor, ACL, vector, model version and dimension so later adapters need no ES entity.

- [x] **Step 1: Write the failing deterministic-ID tests**

  Add tests asserting the same `(fileMd5, chunkId, modelVersion)` returns the same ID, changing any one component changes the ID, blank input is rejected, and IDs contain no whitespace.

- [x] **Step 2: Run the focused test and verify it fails**

  Run `mvn -q -Dtest=VectorStoreIdTest test`; expected failure because the contract classes do not exist.

- [x] **Step 3: Implement immutable records and `VectorStoreId.stableId(...)`**

  Use Java records with constructor validation for required fields. `stableId(String fileMd5, int chunkId, String modelVersion)` must return `fileMd5 + ":" + chunkId + ":" + modelVersion` after rejecting null or blank values.

- [x] **Step 4: Run the focused test**

  Run `mvn -q -Dtest=VectorStoreIdTest test`; expected PASS.

- [x] **Step 5: Commit**

  `git add src/main/java/com/yizhaoqi/smartpai/vector src/test/java/com/yizhaoqi/smartpai/vector && git commit -m "feat: add vector store domain contracts"`

### Task 2: Encapsulate the existing Elasticsearch implementation

**Files:**
- Create: `src/main/java/com/yizhaoqi/smartpai/vector/ElasticsearchVectorStore.java`
- Modify: `src/main/java/com/yizhaoqi/smartpai/service/ElasticsearchService.java`
- Modify: `src/main/java/com/yizhaoqi/smartpai/service/VectorizationService.java`
- Modify: `src/main/java/com/yizhaoqi/smartpai/service/DocumentService.java`
- Modify: `src/main/java/com/yizhaoqi/smartpai/config/BootstrapKnowledgeInitializer.java`
- Modify: `src/main/java/com/yizhaoqi/smartpai/service/AgentToolRegistry.java`
- Create: `src/test/java/com/yizhaoqi/smartpai/vector/ElasticsearchVectorStoreTest.java`

**Interfaces:**
- Consumes Task 1 `VectorStore` DTOs.
- Produces `ElasticsearchVectorStore implements VectorStore`; existing `ElasticsearchService` becomes a compatibility facade or is removed after all callers migrate.

- [x] **Step 1: Add adapter contract tests with mocked `ElasticsearchClient`**

  Cover stable-ID bulk upsert, `deleteByFile`, `deleteByFileAndUser`, `countByFile`, health failure mapping, and conversion of ES hits to `VectorSearchResult` without dropping page or anchor fields.

- [x] **Step 2: Run the focused test and verify it fails**

  Run `mvn -q -Dtest=ElasticsearchVectorStoreTest test`; expected failure because the adapter is absent.

- [x] **Step 3: Move ES bulk/delete/count behavior into `ElasticsearchVectorStore`**

  Keep index `knowledge_base`, existing mapping field names, KNN field `vector`, and current ACL fields. Map search hits to the new DTO and expose capabilities indicating semantic, keyword, hybrid and scalar-filter support.

- [x] **Step 4: Replace direct ES dependencies in write/delete/bootstrap/stat paths**

  Inject `VectorStore` or the future Router boundary into `VectorizationService`, `DocumentService`, `BootstrapKnowledgeInitializer`, and `AgentToolRegistry`. Keep `ElasticsearchService` only as a delegating compatibility layer until no production caller remains. Remove direct `ElasticsearchClient` statistics access from `AgentToolRegistry`.

- [x] **Step 5: Run adapter and existing service tests**

  Run `mvn -q -Dtest=ElasticsearchVectorStoreTest,BootstrapKnowledgeInitializerTest,UploadServiceTest,ConversationServiceTest test`; expected PASS.

- [x] **Step 6: Commit**

  `git add src/main/java src/test/java && git commit -m "refactor: encapsulate Elasticsearch vector store"`

### Task 3: Add persisted vector-store settings and Router state validation

**Files:**
- Create: `src/main/java/com/yizhaoqi/smartpai/model/VectorStoreConfig.java`
- Create: `src/main/java/com/yizhaoqi/smartpai/repository/VectorStoreConfigRepository.java`
- Create: `src/main/java/com/yizhaoqi/smartpai/service/VectorStoreConfigService.java`
- Create: `src/main/java/com/yizhaoqi/smartpai/service/VectorStoreRouter.java`
- Modify: `src/main/java/com/yizhaoqi/smartpai/controller/AdminController.java`
- Modify: `docs/databases/ddl.sql`
- Create: `src/test/java/com/yizhaoqi/smartpai/service/VectorStoreConfigServiceTest.java`
- Create: `src/test/java/com/yizhaoqi/smartpai/service/VectorStoreRouterTest.java`

**Interfaces:**
- Consumes Task 1 `VectorStore` and Task 2 ES adapter.
- Produces `VectorStoreRouter` implementing the same write/search/delete/count surface plus runtime state snapshot.
- Produces admin methods `getSettings()`, `updateSettings(UpdateVectorStoreRequest,String)`, `testConnection(String,ConnectionTestRequest)`, and `updateRuntime(RuntimeUpdateRequest,String)`.

- [x] **Step 1: Write failing settings and Router tests**

  Assert default ES-only state, rejection of disabled read/write provider, rejection of Milvus dimension mismatch, rejection of cutover before successful migration, and atomic preservation of the previous snapshot after invalid updates.

- [x] **Step 2: Run focused tests and verify failure**

  Run `mvn -q -Dtest=VectorStoreConfigServiceTest,VectorStoreRouterTest test`; expected failure because entities, service and Router are absent.

- [x] **Step 3: Implement config entity/repository and service validation**

  Persist encrypted credentials using the existing `SecretCryptoService` pattern. Keep volatile immutable settings. Seed ES as enabled and active from application properties when no database row exists.

- [x] **Step 4: Implement Router modes**

  Resolve `readProvider`, `writeProvider`, `dualWrite`, and optional `shadowProvider` into adapter instances. Reject cutover unless target is enabled, healthy, dimension-compatible and migration status is `SUCCEEDED`.

- [x] **Step 5: Add administrator endpoints**

  Add `GET/PUT /api/v1/admin/vector-stores` and provider connection-test endpoints using existing `validateAdmin`, response envelope, JWT and audit logging conventions. Add runtime state update endpoint only through the config service so updates are atomic.

- [x] **Step 6: Run focused tests and existing admin tests**

  Run `mvn -q -Dtest=VectorStoreConfigServiceTest,VectorStoreRouterTest,ModelProviderConfigServiceTest,RateLimitConfigServiceTest test`; expected PASS.

- [x] **Step 7: Commit**

  `git add src/main/java src/test/java docs/databases/ddl.sql && git commit -m "feat: add vector store routing configuration"`

### Task 4: Add an optional Milvus adapter and collection lifecycle

**Files:**
- Modify: `pom.xml`
- Create: `src/main/java/com/yizhaoqi/smartpai/vector/MilvusVectorStore.java`
- Create: `src/main/java/com/yizhaoqi/smartpai/config/MilvusConfig.java`
- Modify: `src/main/resources/application.yml`
- Modify: `src/main/resources/application-dev.yml`
- Modify: `src/main/resources/application-docker.yml`
- Modify: `src/main/resources/application-prod.yml`
- Create: `src/test/java/com/yizhaoqi/smartpai/vector/MilvusVectorStoreTest.java`

**Interfaces:**
- Consumes Task 1 DTOs and Task 3 provider settings.
- Produces a `MilvusVectorStore` that is created only when Milvus is configured/enabled and reports unavailable health without preventing ES startup.

- [x] **Step 1: Add failing Milvus adapter tests around a mocked client boundary**

  Cover versioned collection naming, schema validation, batch upsert mapping, scalar ACL expression generation, result conversion, and unavailable-client health.

- [x] **Step 2: Add `io.milvus:milvus-sdk-java:2.4.8` and configuration properties**

  Add the exact SDK version `2.4.8`, keep connection properties disabled by default, and do not make the Spring context require a live Milvus endpoint. Use the SDK's `MilvusServiceClient`/`ConnectParam` boundary only inside the adapter and config package.

- [x] **Step 3: Implement collection creation and index lifecycle**

  Name collections `knowledge_base__{modelVersion}__{dimension}`. Store stable ID, vector, text, page, anchor, file, chunk, model and ACL fields. Validate dimension and metric before writes.

- [x] **Step 4: Implement semantic search, scalar filtering, upsert, delete, count and health**

  Map `userId`, `orgTag`, and `isPublic` to Milvus scalar filters. Preserve citation fields in returned results. Keep all SDK calls inside this adapter.

- [x] **Step 5: Run adapter tests and compile with Milvus disabled**

  Run `mvn -q -Dtest=MilvusVectorStoreTest test` and then `mvn -q -DskipTests compile`; expected PASS with no live Milvus service.

- [x] **Step 6: Commit**

  `git add pom.xml src/main/java src/main/resources src/test/java && git commit -m "feat: add optional Milvus vector store"`

### Task 5: Implement dual-write compensation and deterministic writes

**Files:**
- Create: `src/main/java/com/yizhaoqi/smartpai/model/VectorStoreSyncTask.java`
- Create: `src/main/java/com/yizhaoqi/smartpai/repository/VectorStoreSyncTaskRepository.java`
- Create: `src/main/java/com/yizhaoqi/smartpai/service/VectorStoreSyncTaskService.java`
- Modify: `src/main/java/com/yizhaoqi/smartpai/service/VectorStoreRouter.java`
- Modify: `src/main/java/com/yizhaoqi/smartpai/service/VectorizationService.java`
- Modify: `src/main/java/com/yizhaoqi/smartpai/service/DocumentService.java`
- Create: `src/test/java/com/yizhaoqi/smartpai/service/VectorStoreSyncTaskServiceTest.java`
- Create: `src/test/java/com/yizhaoqi/smartpai/service/VectorStoreRouterDualWriteTest.java`

**Interfaces:**
- Consumes Task 3 Router and Task 4 Milvus adapter.
- Produces idempotent `upsertBatch` and delete orchestration plus retryable `vector_store_sync_tasks` records.

- [x] **Step 1: Write failing dual-write and compensation tests**

  Assert primary failure propagates, secondary failure creates one retry task, repeated retry updates the same task, successful retry marks it complete, and delete operations use the same semantics.

- [x] **Step 2: Implement the sync-task entity, repository and service**

  Persist operation, file, chunk IDs, source/target providers, retry count, status, error and next retry time. Use a unique idempotency key derived from operation, target and stable vector IDs.

- [x] **Step 3: Implement Router dual-write orchestration**

  Write primary first, enqueue secondary failures, and make repeated upserts safe. Do not mark vectorization complete based solely on secondary success.

- [x] **Step 4: Add scheduled bounded retry processing**

  Retry due tasks with a maximum attempt policy, preserve the original error, and expose pending counts for administrators. Do not retry permanently invalid dimension/schema errors indefinitely.

- [x] **Step 5: Run focused tests and vectorization tests**

  Run `mvn -q -Dtest=VectorStoreSyncTaskServiceTest,VectorStoreRouterDualWriteTest,UploadServiceTest test`; expected PASS.

- [x] **Step 6: Commit**

  `git add src/main/java src/test/java && git commit -m "feat: add vector store dual write compensation"`

### Task 6: Refactor search orchestration and preserve ACL/citations

**Files:**
- Modify: `src/main/java/com/yizhaoqi/smartpai/service/HybridSearchService.java`
- Modify: `src/main/java/com/yizhaoqi/smartpai/service/AgentToolRegistry.java`
- Modify: `src/main/java/com/yizhaoqi/smartpai/entity/SearchResult.java`
- Create: `src/main/java/com/yizhaoqi/smartpai/service/VectorSearchFusionService.java`
- Create: `src/test/java/com/yizhaoqi/smartpai/service/VectorSearchFusionServiceTest.java`
- Create: `src/test/java/com/yizhaoqi/smartpai/service/HybridSearchServiceVectorStoreTest.java`

**Interfaces:**
- Consumes Task 3 Router and provider capability declarations.
- Produces the existing `SearchResult` shape and retrieval modes expected by `SearchController`, `ChatHandler`, references and Agent tools.

- [x] **Step 1: Write failing ACL, citation and fallback tests**

  Assert `userId`, `orgTag`, and `isPublic` filters are passed to the Router; page/anchor/file/chunk fields survive conversion; Milvus failure falls back to ES; embedding failure falls back to text search; and anonymous search remains restricted to the existing public path.

- [x] **Step 2: Implement `VectorSearchFusionService`**

  Provide deterministic RRF or weighted fusion for semantic and keyword candidates. Deduplicate by stable vector ID and preserve the highest-priority citation metadata.

- [x] **Step 3: Refactor `HybridSearchService` to call Router**

  Move provider-specific DSL out of the service. Build `VectorSearchQuery` with effective organization tags and user identity. Use Router capabilities to choose semantic-only, keyword-only or fused execution and mark fallback modes.

- [x] **Step 4: Remove remaining direct ES access from Agent tools**

  Route stats and search through the abstraction while preserving existing tool names, top-K defaults and response fields.

- [x] **Step 5: Run focused and existing search-related tests**

  Run `mvn -q -Dtest=VectorSearchFusionServiceTest,HybridSearchServiceVectorStoreTest,SmartPaiApplicationTests test`; expected PASS.

- [x] **Step 6: Commit**

  `git add src/main/java src/test/java && git commit -m "refactor: route hybrid search through vector stores"`

### Task 7: Add migration, shadow verification and cutover APIs

**Files:**
- Create: `src/main/java/com/yizhaoqi/smartpai/service/VectorStoreMigrationService.java`
- Create: `src/main/java/com/yizhaoqi/smartpai/model/VectorStoreMigration.java`
- Create: `src/main/java/com/yizhaoqi/smartpai/repository/VectorStoreMigrationRepository.java`
- Modify: `src/main/java/com/yizhaoqi/smartpai/controller/AdminController.java`
- Modify: `src/main/java/com/yizhaoqi/smartpai/service/VectorStoreRouter.java`
- Create: `src/test/java/com/yizhaoqi/smartpai/service/VectorStoreMigrationServiceTest.java`

**Interfaces:**
- Consumes Task 2 ES export, Task 3 Router state, Task 4 Milvus adapter and Task 5 sync service.
- Produces migration start/status/retry operations and guarded runtime transitions: ES-only, dual-write, Milvus-shadow, Milvus-read-dual-write, Milvus-read-write.

- [x] **Step 1: Write failing migration tests**

  Assert same-model migration reads existing vectors without embedding calls, model/dimension changes use MySQL text plus EmbeddingClient, batches resume from checkpoints, failed batches are retryable, count/dimension/ACL/citation validation gates cutover, and rollback changes only the read provider.

- [x] **Step 2: Implement migration entity, repository and batch service**

  Track migration ID, source/target, total/success/failed counts, checkpoint, status and error. Use stable IDs and bounded batch sizes.

- [x] **Step 3: Implement validation and shadow metrics**

  Compare file/chunk counts, vector dimensions, ACL samples, citation fields, latency, empty-rate and Top-K overlap. Persist operational status without storing raw user queries or vectors in logs.

- [x] **Step 4: Add guarded admin migration/status endpoints and cutover actions**

  Implement the endpoints from the spec. Reject cutover unless migration succeeded, target is enabled/healthy and current Embedding dimension matches. Allow explicit rollback to ES without deleting Milvus data.

- [x] **Step 5: Run migration and controller tests**

  Run `mvn -q -Dtest=VectorStoreMigrationServiceTest,VectorStoreConfigServiceTest test`; expected PASS.

- [x] **Step 6: Commit**

  `git add src/main/java src/test/java && git commit -m "feat: add vector store migration and cutover"`

### Task 8: Add observability, optional startup behavior and final verification

**Files:**
- Modify: `src/main/java/com/yizhaoqi/smartpai/config/EsConfig.java`
- Modify: `src/main/java/com/yizhaoqi/smartpai/config/EsIndexInitializer.java`
- Create or Modify: `src/main/java/com/yizhaoqi/smartpai/config/MilvusConfig.java`
- Modify: `src/main/resources/logback-spring.xml`
- Modify: `docs/docker-compose.yaml` only if Milvus is explicitly documented as opt-in
- Create: `src/test/java/com/yizhaoqi/smartpai/config/VectorStoreStartupConditionTest.java`

**Interfaces:**
- Consumes all previous tasks.
- Produces startup behavior where ES remains the default and Milvus is optional, plus provider-safe operational logging.

- [x] **Step 1: Write startup and logging tests**

  Assert the application context can construct ES-only configuration without a live Milvus endpoint, disabled Milvus does not create a required client, and health/fallback logs omit credentials, raw queries and vector contents.

- [x] **Step 2: Make provider clients conditional and closeable**

  Keep ES initialization behavior compatible. Create Milvus clients only when enabled/configured, handle health failure without failing ES startup, and ensure clients are closed on context shutdown.

- [x] **Step 3: Add provider operation metrics and admin-visible pending counts**

  Record provider, mode, latency, result count and fallback status. Add counters for search errors, upsert/delete failures, pending sync tasks, migration progress, overlap and empty-rate.

- [x] **Step 4: Run the complete verification suite** (compile and vector-store suite pass; full suite retains documented MySQL/baseline failures)

  Run `mvn -q -DskipTests compile`, then `mvn test`. If Milvus infrastructure is available, run the documented ES/Milvus integration profile and fixed-query performance comparison. Expected result: compilation and all repository tests pass; integration results record P95 latency, empty-rate, Top-K overlap and permission checks.

- [x] **Step 5: Review changed files and preserve unrelated work**

  Run `git status --short`, `git diff --check`, and `git diff --stat HEAD~N`. Confirm the existing `docs/docker-compose.yaml` modification and untracked test HTML remain outside feature commits unless explicitly needed for Milvus documentation.

- [x] **Step 6: Commit**

  `git add src/main/java src/main/resources src/test/java pom.xml docs/databases/ddl.sql && git commit -m "feat: complete ES and Milvus vector store integration"`

## Follow-up hardening completed

- Target vector-store configuration now persists `modelVersion`; migration resolves the configured embedding provider and re-embeds from MySQL `document_vectors` whenever target model or dimension differs.
- Existing Milvus collections are introspected before loading; vector field type/dimension and index metric must match the configured schema, and unsupported metrics fail explicitly.
- Milvus file counts use the SDK query iterator so migration validation remains correct beyond the single-query row limit.
