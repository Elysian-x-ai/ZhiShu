# 知枢（ZhiShu）

知枢是一套面向企业和团队的知识工作台。它把文档入库、权限控制、检索、回答、引用回溯和用量治理放在同一条工作流里。

它不是一个把文件上传后交给大模型自由发挥的聊天页面。知枢的核心约束是：回答尽量先查知识库，检索结果必须经过访问权限过滤，回答可以回到具体文档片段，模型调用还要受到额度和速率控制。

## 它解决什么问题

普通文件管理解决的是“文件放在哪里”，普通聊天机器人解决的是“模型能不能回答”。企业真正需要的是一条可管理的知识链路：

```text
文档上传
  -> 分片与对象存储
  -> 异步解析、切块、向量化
  -> 带权限的关键词 + 语义检索
  -> 带来源的流式回答
  -> 会话、反馈、用量与额度治理
```

知枢的价值在于把这条链路做成可部署的系统，而不是单独演示某个向量搜索或某个模型接口。

## 相较普通知识库的优势

### 1. 权限参与检索，而不是只隐藏页面

`HybridSearchService` 在执行 KNN 和文本检索时同时加入访问过滤：用户自己的文档、公开文档，以及用户所属组织标签（包含父级标签）对应的文档。这样，未授权内容不会先进入提示词再依赖模型“自觉保密”。

组织标签由 `OrganizationTag` 表示，支持父子层级；`OrgTagCacheService` 会计算用户的有效标签并缓存；注册用户会自动得到默认空间和个人空间。资源权限还会在 `OrgTagAuthorizationFilter` 中对文件、文档和知识资源请求进行二次校验。

相关实现：

- `src/main/java/com/yizhaoqi/smartpai/service/HybridSearchService.java`
- `src/main/java/com/yizhaoqi/smartpai/service/OrgTagCacheService.java`
- `src/main/java/com/yizhaoqi/smartpai/config/OrgTagAuthorizationFilter.java`
- `src/main/java/com/yizhaoqi/smartpai/model/OrganizationTag.java`

### 2. 回答可以追溯到文档片段

知识检索工具返回文件名、文件 MD5、片段编号、页码、相关性分数和命中文本。提示词要求模型对检索片段作答并标注来源编号；前端保留引用映射，可以打开文档预览、定位页码和查看命中片段。

这使“答案来自哪里”成为产品流程的一部分，而不是只在日志中留下一个搜索分数。

相关实现：

- `src/main/java/com/yizhaoqi/smartpai/service/AgentToolRegistry.java`
- `src/main/java/com/yizhaoqi/smartpai/service/LlmProviderRouter.java`
- `src/main/java/com/yizhaoqi/smartpai/service/ChatGenerationStateService.java`
- `frontend/src/views/chat/modules/chat-message.vue`
- `frontend/src/views/chat/modules/reference-preview-page.vue`
- `src/main/java/com/yizhaoqi/smartpai/service/DocumentService.java`

### 3. 检索同时照顾语义和关键词

查询先通过 Embedding 生成向量，在 Elasticsearch 中进行 KNN 召回，再用 BM25 文本匹配重排。关键词可以保留产品名、错误码和专有术语，语义检索则覆盖用户换一种说法的场景；Embedding 失败时还有纯文本检索回退。

相关实现：`src/main/java/com/yizhaoqi/smartpai/service/HybridSearchService.java`。

### 4. 大文件入库是异步、可恢复的流程

上传服务使用 Redis Bitmap 记录分片进度，同时以数据库分片记录和 MinIO 对象是否存在作为最终校验，并对重复请求做幂等处理。文件合并后由 Kafka 投递处理任务，消费者依次执行解析、分块和向量化，失败时交给 Kafka 错误处理器重试或进入死信流程。

非 PDF 文档由 Apache Tika 流式解析；PDF 支持页级解析，按配置可接入 LiteParse 和 OCR。解析器采用父块与子切片策略，并在处理前检查内存阈值，避免把整份大文件一次性加载到内存。

相关实现：

- `src/main/java/com/yizhaoqi/smartpai/service/UploadService.java`
- `src/main/java/com/yizhaoqi/smartpai/consumer/FileProcessingConsumer.java`
- `src/main/java/com/yizhaoqi/smartpai/service/ParseService.java`
- `src/main/java/com/yizhaoqi/smartpai/service/FileTypeValidationService.java`
- `src/main/java/com/yizhaoqi/smartpai/service/VectorizationService.java`

当前支持的主要文档格式包括 PDF、Word、Excel、PowerPoint、TXT、RTF、Markdown、OpenDocument、HTML、XML、JSON、CSV 和 EPUB。图片、音视频、压缩包和数据库文件会被类型校验拒绝。

### 5. 模型接入和成本控制可以运营

管理员可以分别配置 LLM 和 Embedding 提供商，选择 active provider 并执行连接测试。模型 API Key 以 AES-GCM 加密保存，界面只显示掩码。LLM 请求通过 `LlmProviderRouter` 动态路由，并按流式响应中的实际用量结算。

`UsageQuotaService` 同时支持用户日额度、全局分钟预算和全局日预算，能够在调用前预留 Token，成功后按实际用量结算，失败时回滚预留。管理端还可以查看趋势、用户用量排行和接近额度上限的告警。

相关实现：

- `src/main/java/com/yizhaoqi/smartpai/service/ModelProviderConfigService.java`
- `src/main/java/com/yizhaoqi/smartpai/service/LlmProviderRouter.java`
- `src/main/java/com/yizhaoqi/smartpai/utils/SecretCryptoService.java`
- `src/main/java/com/yizhaoqi/smartpai/service/UsageQuotaService.java`
- `src/main/java/com/yizhaoqi/smartpai/service/UsageDashboardService.java`

### 6. 流式聊天具备状态管理和取消能力

聊天通过 WebSocket 推送模型输出。Redis 保存生成任务的元数据、已生成内容和引用映射，生成任务区分进行中、完成、失败和取消状态；客户端断线或刷新后可以依据生成 ID 恢复状态，也可以发送受保护的停止指令主动取消上游流。

会话记录最终保存到 MySQL，Redis 负责短期生成态和缓存，不承担持久历史的唯一存储职责。

相关实现：

- `src/main/java/com/yizhaoqi/smartpai/handler/ChatWebSocketHandler.java`
- `src/main/java/com/yizhaoqi/smartpai/service/ChatHandler.java`
- `src/main/java/com/yizhaoqi/smartpai/service/ChatGenerationStateService.java`
- `src/main/java/com/yizhaoqi/smartpai/service/ConversationService.java`

## 一次问答如何完成

1. 用户上传文档。前端把文件拆成分片，后端校验文件类型、MD5、组织标签和公开状态，并把分片写入 MinIO。
2. Kafka 消费者下载文件，调用 Tika 或 PDF 页级解析器提取文本，按父块和子切片保存文档片段。
3. 向量化服务批量调用当前 Embedding provider，将向量与原文、页码、组织标签等元数据写入 Elasticsearch。
4. 用户发起问题后，知识工具调用带权限的混合检索。查询向量负责语义召回，文本匹配负责术语精排。
5. LLM provider 根据检索片段和对话历史生成流式回答。系统保留引用映射，前端可以打开原文预览。
6. 请求用量、反馈和生成状态分别写入 Redis 或 MySQL 对应的数据结构，供恢复和管理端统计使用。

## 当前的工具能力

知枢目前注册了四个面向知识工作流的工具：

- `search_knowledge`：按当前用户权限检索知识片段。
- `generate_summary`：检索指定主题后生成结构化摘要。
- `submit_feedback`：记录用户对回答的明确评价。
- `knowledge_stats`：返回文档数、片段数、索引容量和最近更新时间。

因此，当前版本可以称为“具备受控工具调用的知识工作台”。它还不是通用的 MCP 市场或无限扩展的 Agent 平台，后续扩展工具时应继续复用权限、审计和额度约束。

## 本地部署

### 环境

- Java 17
- Maven
- Node.js 18.20 及以上
- pnpm 8.7 及以上
- Docker 和 Docker Compose

### 启动基础服务

复制根目录环境模板并按本机情况填写：

```bash
cp .env.example .env
```

使用 Docker Compose 启动 MySQL、Redis、Kafka、Elasticsearch 和 MinIO：

```bash
docker compose -f docs/docker-compose.yaml up -d
```

Compose 文件使用命名卷保存数据。首次运行时请确认本机端口 `3306`、`6379`、`9092`、`9200`、`19000` 和 `19001` 未被占用，并把服务密码改成自己的值。

### 启动后端

后端会读取项目根目录 `.env`。基础服务就绪后，在项目根目录执行：

```bash
mvn spring-boot:run
```

默认 API 端口为 `8081`。也可以在 IDE 中运行 Spring Boot 主类。

### 启动前端

```bash
cd frontend
pnpm install
pnpm run dev
```

开发前端默认访问 `http://localhost:9527`，API 通过 Vite 代理连接后端。

## 已知边界

- 检索质量依赖文档切块、Embedding 模型和 Elasticsearch 索引配置；“有引用”不等于每个回答都绝对正确，仍需要展示证据并允许人工核验。
- Embedding provider 不是随意热切换的。向量维度或模型改变后，已有文档通常需要重新嵌入；管理界面会对受限制的切换给出提示。
- 当前知识工具覆盖检索、摘要、反馈和统计，尚未提供通用外部系统操作能力；不要把它描述成已经具备完整 MCP 或通用 Agent 编排能力。
- 运行依赖仍包含 MySQL、Redis、Kafka、Elasticsearch 和 MinIO，单机部署的资源占用高于只使用数据库的传统文档系统。
- Redis 中的生成态有 30 分钟 TTL，长期会话历史以 MySQL 为准。清理或重置 Redis 不应被当作历史数据备份方案。
- 用量统计服务目前按用户读取快照并汇总，用户规模很大时应继续优化批量查询和统计任务。

## 代码导航

```text
src/main/java/com/yizhaoqi/smartpai/
├── controller/   REST API
├── service/      上传、解析、检索、聊天、模型和额度业务
├── consumer/     Kafka 异步处理消费者
├── handler/      WebSocket 聊天处理器
├── model/        JPA 领域模型
├── repository/   MySQL/Redis 数据访问
└── config/       安全、ES、Kafka、MinIO、WebSocket 等配置

frontend/src/
├── layouts/      应用壳和导航
├── views/chat/   流式聊天与引用预览
├── views/knowledge-base/
├── views/model-provider/
├── views/usage-monitor/
└── service/      前端 API 封装
```

知枢的判断标准不是“模型回答得像不像人”，而是知识是否能被正确入库、只被正确的人检索、能否回到来源，以及系统是否能在真实成本和故障条件下持续运行。
