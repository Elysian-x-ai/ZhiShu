# 知枢（ZhiShu）

知枢是一个面向团队的企业 RAG 知识工作台。它把文档入库、权限过滤、混合检索、可追溯回答和模型用量管理放在同一条工作流里，让团队可以知道答案来自哪里、谁可以看到它，以及系统运行成本是多少。

项目地址：[github.com/Elysian-x-ai/ZhiShu](https://github.com/Elysian-x-ai/ZhiShu)

## 为什么不是普通知识库

很多知识库只完成“上传文件 + 向量搜索 + 对话”三步。知枢在检索和运营层补上了企业落地时最容易出问题的部分：

- **权限进入检索链路**：检索结果会同时检查用户自己的文档、公开文档和用户所属组织标签，未授权内容不会进入模型上下文。
- **回答可以回溯**：结果保留文件名、切片、页码、命中片段和分数，聊天界面可以打开对应引用，方便核验答案。
- **大文件入库可持续**：分片上传、断点续传、Redis 位图状态、MinIO 原文件存储和 Kafka 异步解析组成完整的入库链路。
- **模型供应商可替换**：LLM 与 Embedding 分开配置，支持多个 provider、连接测试和模型切换，密钥使用 AES-GCM 加密保存。
- **用量可运营**：支持用户额度、全局限流、Token 预留、实际结算和失败回滚，并提供趋势、排行、余额和告警数据。
- **对话具备恢复能力**：生成过程和引用会暂存，支持停止生成、断线恢复、失败状态区分和会话持久化。

因此，知枢更适合内部制度、产品手册、技术文档、客服知识和项目资料等需要权限边界与证据链的场景。

## 工作流

```mermaid
flowchart LR
    A[上传文档] --> B[分片与对象存储]
    B --> C[Kafka 异步解析]
    C --> D[分块与 Embedding]
    D --> E[(Elasticsearch)]
    Q[用户问题] --> F[权限感知混合检索]
    E --> F
    F --> G[带引用的上下文]
    G --> H[LLM 流式回答]
    H --> I[会话与用量记录]
```

## 主要能力

### 知识入库

- 支持 PDF、Office、OpenDocument、网页、EPUB 和纯文本等常见格式。
- 大文件支持分片上传和断点续传；原文件保存在 MinIO，解析和向量化通过 Kafka 异步处理。
- PDF 解析保留页码信息，便于回答时展示引用位置；可选用 LiteParse 与 OCR 处理扫描件。

### 权限与组织

- 文档可以是私有、组织共享或公开资源。
- 组织标签参与检索过滤，权限边界在后端查询阶段生效，不依赖前端隐藏。
- 管理员可以查看用户、组织、模型和用量数据。

### 检索与回答

- Elasticsearch 同时执行向量 KNN 与 BM25 关键词检索，再合并排序。
- LLM 只接收通过权限过滤的上下文。
- 回答支持文件名、切片和页码引用；没有足够证据时会明确返回无相关信息。

### 模型与成本

- LLM 和 Embedding provider 独立配置，可分别切换。
- API Key 加密存储，Embedding 维度变更会检查重新嵌入约束。
- 用量配额、速率限制、Token 预留和实际结算帮助控制成本。

## 技术栈

后端使用 Spring Boot 3.4、Java 17、Spring Data JPA、Spring Security、JWT、MySQL、Redis、Elasticsearch、Kafka、MinIO、Apache Tika 和 WebSocket。前端使用 Vue 3、TypeScript、Vite、Pinia、Vue Router、Naive UI、UnoCSS、SCSS 和 pnpm。

## 项目结构

```text
src/main/java/com/yizhaoqi/smartpai/
├── controller/       REST API
├── service/          文档、检索、向量化、对话和用量服务
├── consumer/         Kafka 文件处理消费者
├── handler/          WebSocket 实时通信
├── repository/       JPA 数据访问
└── config/           安全、模型和启动初始化

frontend/src/
├── views/             聊天、知识库、组织和管理页面
├── layouts/           应用布局与导航
├── store/             Pinia 状态管理
├── service/           API 与 WebSocket 客户端
└── components/        可复用业务组件
```

## 本地启动

### 1. 启动依赖服务

Docker Compose 文件位于 `docs/docker-compose.yaml`。在仓库根目录复制环境变量模板，按注释填写数据库、JWT、模型和对象存储配置，再启动依赖：

```bash
cp .env.example .env
docker compose -f docs/docker-compose.yaml up -d
```

默认前端地址为 `http://localhost:9527`，后端地址为 `http://localhost:8081`。

### 2. 启动后端

```bash
mvn spring-boot:run
```

默认会导入 `docs/zhishu.md` 作为示例知识库文档。生产环境可以通过 `KNOWLEDGE_BOOTSTRAP_ENABLED=false` 关闭，或用 `KNOWLEDGE_BOOTSTRAP_PATH` 指定自己的种子文档。

### 3. 启动前端

```bash
cd frontend
pnpm install
pnpm dev
```

常用检查命令：

```bash
pnpm typecheck
pnpm build
mvn test
```

## 配置兼容说明

本次品牌迁移只改变产品呈现和文档，不改动已有数据契约。以下名称暂时保留，避免现有环境无法启动：Java 包名 `com.yizhaoqi.smartpai`、Maven artifactId `SmartPAI`、MySQL 数据库名 `PaiSmart`、Compose 项目名 `pai_smart`、部署目录 `/home/www/PaiSmart-Front` 以及 `VITE_STORAGE_PREFIX=PaiSmart_`。后续如需迁移这些标识，应单独制定数据和部署迁移方案。

## 当前边界

知枢已经具备权限感知检索、来源引用、异步入库、模型切换和用量控制，但目前 Agent 工具集中在检索、摘要、反馈和统计，不应把它描述为通用 MCP 平台或完整 Agent 编排系统。企业审计、复杂工作流编排和跨知识库联邦检索仍属于后续扩展方向。

## 许可证

本项目使用 MIT License，详见 [LICENSE](LICENSE)。
