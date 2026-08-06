# Task 08 补充：知识库共享内核接入桥接

## 阶段目标

原有 RAG 知识库能够上传 Markdown、切块并写入 pgvector，但“文档、分块、索引状态和引用”都只存在于 OpsPilot 自己的实现里，另一个项目无法共享稳定的领域语义。本阶段把 OpsPilot 接入已经落地的 `knowledge/core` 公共内核：导入产生可发布的文档版本，分块具有稳定 ID，检索候选携带版本引用。

它位于“知识文档上传 -> 向量检索 -> AI 诊断引用”的中间。输入是 Markdown 文件和查询文本；输出是已发布的 `KnowledgeDocumentVersion`，以及可追溯到 `documentId + documentVersionId + chunkId` 的检索候选。依赖 Task 08 已有的 Spring AI、pgvector、Flyway 和 MyBatis-Plus 基础设施。

本阶段仍是同步写向量的桥接版本。异步索引任务、关键词索引、混合检索、重建和回收不在此范围，后续阶段必须以本阶段的版本记录为基础实现。

## 完成内容

- 新增 `V4__version_knowledge_documents_for_shared_core.sql`：建立 `knowledge_document_version`，并在文档根记录上维护 `current_version_id` 发布指针。
- `KnowledgeDocumentServiceImpl` 导入时依次创建版本、标记 `INDEXING`、写向量、标记 `READY`、发布当前版本。
- `DocumentParser` 实现公共 `DocumentParser` port，`KnowledgeChunker` 委托公共 `MarkdownChunker`，并使用 `KnowledgeChunk.stableId` 生成文本型 chunk ID。
- 新增 `PgVectorRetriever` 与 `PublishedKnowledgeScopeResolver`。前者把 Spring AI `VectorStore` 结果转成 `RetrievalCandidate`，后者只放行 `current_version_id` 已发布的文档。
- 旧 `KnowledgeRetriever` API 保持不变，内部改为调用公共 `VectorRetriever` port，因此现有诊断调用方无需修改。
- 处理了 MyBatis UUID 注册与 JSONB Handler 的冲突：只注册 `UUID + JDBC OTHER`，不扫描整个 persistence 包。
- 删除无调用方的旧 `ParsedKnowledgeDocument`，避免同一概念并存两个解析结果类型。

关键文件：

- `src/main/java/com/opspilot/knowledge/core/`
- `src/main/java/com/opspilot/knowledge/service/impl/KnowledgeDocumentServiceImpl.java`
- `src/main/java/com/opspilot/knowledge/support/PgVectorRetriever.java`
- `src/main/java/com/opspilot/knowledge/support/PublishedKnowledgeScopeResolver.java`
- `src/main/resources/db/migration/V4__version_knowledge_documents_for_shared_core.sql`

## 执行流程

1. HTTP 控制器把上传文件交给 `KnowledgeDocumentServiceImpl.importDocument`。
2. `DocumentParser` 读取 UTF-8 Markdown，作为公共 `ParsedDocument` 返回标题、来源和正文；服务按内容哈希去重。
3. 服务写入 `knowledge_document` 根记录与 `knowledge_document_version`，版本初始为 `RECEIVED`，随后在同一事务内变为 `INDEXING`。
4. `KnowledgeChunker` 调用 core 的 `MarkdownChunker`，为每段写入 `documentId`、`documentVersionId`、标题、来源、章节、序号；ID 格式为 `documentId:documentVersionId:chunkIndex`。
5. Spring AI `VectorStore.add` 生成 embedding 并写入 `knowledge_chunk`；写入成功后版本变为 `READY`，根记录的 `current_version_id` 才指向该版本。
6. 查询时 `KnowledgeRetrieverImpl` 创建公共 `RetrievalQuery`，`PublishedKnowledgeScopeResolver` 从关系库取当前已发布文档范围。
7. `PgVectorRetriever` 把 pgvector 相似度结果映射为公共 `RetrievalCandidate`，再按 Scope 过滤；兼容层把候选转回原有 `KnowledgeCitation`。

```mermaid
sequenceDiagram
    participant U as 上传者
    participant S as KnowledgeDocumentService
    participant C as knowledge-core
    participant DB as PostgreSQL
    participant V as pgvector
    U->>S: Markdown 文件
    S->>C: Parser + MarkdownChunker
    S->>DB: 文档根记录与 RECEIVED 版本
    S->>DB: 版本 -> INDEXING
    S->>V: add(稳定 chunk ID + version metadata)
    S->>DB: 版本 -> READY，发布 current_version_id
    U->>S: 搜索文本
    S->>DB: 解析已发布 Scope
    S->>V: similaritySearch
    V-->>S: versioned chunks
    S-->>U: 可引用 KnowledgeCitation
```

事务边界在 `importDocument`。本阶段向量调用仍在数据库事务中，因而一次上传要么完成版本发布，要么整体回滚；这不适合大文件和高吞吐场景，后续异步索引会把网络调用移出事务并通过任务状态收敛。

## 核心知识点

### 文档版本与发布指针

版本不是简单的历史副本，而是索引一致性边界。一个 chunk 所属的版本明确后，诊断结论才能回答“引用的到底是哪一版 Runbook”。`knowledge_document.current_version_id` 是唯一可检索版本的发布指针；向量写失败时不切换它，因此失败数据不会成为证据。

不使用版本表时，覆盖上传会让旧 chunk、旧 embedding 和新正文混在一起；引用只带 `documentId` 也无法复现回答。大型系统可能额外采用版本冻结、回收窗口和多通道完成度；本项目先保留最小必要状态。

### Port 与 Adapter

公共内核定义 `DocumentParser`、`VectorRetriever`、`KnowledgeScopeResolver` 等端口，不依赖 Spring。OpsPilot 通过 `DocumentParser`、`PgVectorRetriever`、`PublishedKnowledgeScopeResolver` 适配自身的 Spring AI 与数据库。这样 Knode 或其他项目可以实现同一端口，而不需要复制 OpsPilot 的 service 或 SQL。

Port 描述“需要什么能力”，Adapter 描述“本项目如何做到”。把 Spring `Document` 或 `VectorStore` 放进 core 会让公共模块绑定框架，未来更换 Elasticsearch、Milvus 或 HTTP 检索服务都会扩大改动范围。

### 稳定 Chunk ID 与文本主键

`KnowledgeChunk.stableId(documentId, versionId, chunkIndex)` 使重试得到相同标识，便于幂等写入和精确清理。Spring AI pgvector 配置改为 `id-type: text`，迁移把 `knowledge_chunk.id` 改为 `text`，从而完整保存稳定 ID。版本 UUID 仍存放在 `document_version_id` 生成列中，用于数据库约束和查询。

### 检索 Scope

向量相似度不能代替权限或发布判断。`PublishedKnowledgeScopeResolver` 查询 `current_version_id is not null` 得到候选文档集合，`PgVectorRetriever` 再做防御性过滤。当前是单全局知识库；后续服务级知识库、租户、ACL 只需要扩展 Scope Resolver，不必让向量 Adapter 知道权限模型。

### UUID 与 MyBatis TypeHandler

PostgreSQL UUID 需要 `UuidTypeHandler` 使用 `setObject` 绑定。曾尝试通过 `type-handlers-package` 扫描整个 persistence 包，但 `JsonbTypeHandler` 映射了 `Object`，会抢占普通字符串参数，导致 `content_hash = ?` 被绑定为 jsonb。最终在 `MybatisUuidTypeHandlerConfig` 中只注册 UUID handler，既解决版本主键，又不破坏既有 JSONB 语义。

## 关键代码讲解

`KnowledgeDocumentServiceImpl` 的顺序不可交换：先持久化版本，后写向量，只有向量成功后才能 `markVectorReady()` 和 `document.publish(versionId)`。这使发布指针成为给检索层的强约束，而不是页面展示字段。

```java
versionRepository.insert(version);
version.startIndexing();
versionRepository.updateById(version);
vectorStore.add(chunks);
version.markVectorReady();
versionRepository.updateById(version);
document.publish(version.id());
documentRepository.updateById(document);
```

`PgVectorRetriever` 同时将相似度阈值下推给 Spring AI，并在结果端复核 `score >= 0.72`。它要求 `documentVersionId` 等引用元数据完整，缺失时失败而非伪造引用；随后根据 Scope 丢弃未发布文档。

`KnowledgeRetrieverTest` 证明兼容服务会调用 core port；`PgVectorRetrieverTest` 证明 Adapter 请求正确的 `topK`/阈值并过滤 Scope；`KnowledgeVectorStoreIntegrationTest` 在真实 PostgreSQL + pgvector 中验证导入、版本 READY、生成列、发布指针和检索结果。

## 设计取舍

当前选择“同步桥接 + 完整版本语义”，优点是改动集中、已有上传 API 不变、可先验证公共模型。缺点是 embedding 网络调用持有数据库事务，上传延迟会放大，也没有任务重试或通道级进度。

另一种选择是直接完成异步索引、关键词倒排和混合 RRF 检索。它更接近生产，但会同时引入任务表、worker、幂等、失败恢复、关键词 schema 与一致性决策，无法把公共内核接入问题单独验证。当前一个月项目先选择桥接；生产系统应演进到异步任务和可观测的重试队列。

## 高并发、可靠性与 AI 意义

- 幂等：内容哈希去重与稳定 chunk ID 避免相同文档重复建立向量行。
- 一致性：未 READY 的版本不会成为 `current_version_id`，检索 Scope 不会放行未发布根记录。
- 可靠性边界：本阶段不包含向量调用超时、重试、死信或异步背压；大文档上传仍可能长事务。
- AI 证据：每个候选都保留文档、版本、章节、来源和相似度，后续诊断编排可以把这些字段写入结论引用，降低“看似有依据但无法复现”的风险。
- 性能：本阶段没有进行吞吐或延迟压测，不能把任何性能数字写入 README 或简历。

## 问题与排查过程

1. RED 阶段的服务测试无法编译：版本实体、版本仓储和结果字段不存在，确认测试确实在约束新行为。
2. 第一次真实集成测试报 “UUID type handler was null”。原因是 MyBatis-Plus 对新 UUID 主键没有映射。补上显式 UUID 注册后恢复。
3. 全包扫描 TypeHandler 后查询报 `character varying = jsonb`。通过 SQL 与 handler 注解定位到 `JsonbTypeHandler(Object.class)` 抢占参数，改为仅注册 UUID handler。
4. 全量测试两次出现 Kafka 消费超时。单独运行通过，结合 `auto.offset.reset=latest` 和日志中的分区分配时序判断为监听器未就绪导致消息被跳过。测试在发送前等待 `getAssignedPartitions()` 非空后，全量回归通过。

## 测试与验证

实际执行命令均使用 Java 21（`C:\Users\Ellen\.jdks\dragonwell-21.0.10`）以及通过 SSH 隧道访问虚拟机 Docker：

```text
mvn -B -Dtest=KnowledgeDocumentServiceImplTest,DocumentParserTest,KnowledgeChunkerTest,KnowledgeControllerTest test
结果：10 passed

mvn -B -Dtest=KnowledgeRetrieverTest,PgVectorRetrieverTest test
结果：3 passed

mvn -B -Dtest=KnowledgeVectorStoreIntegrationTest test
结果：1 passed（真实 Flyway V4、PostgreSQL、pgvector）

mvn -B -Dtest=InfrastructureTest,AlertAcceptedConsumerTest test
结果：12 passed

mvn -B test
结果：120 tests, 0 failures, 0 errors, 1 skipped
```

未验证风险：没有对真实 embedding 服务、并发上传、失败后重建、跨项目互操作或关键词/混合检索做压力和契约验证。

## 面试讲解

### 60 秒讲解

“我把 OpsPilot 的 RAG 知识库从单一文档加向量表，升级为可共享的版本化知识库。公共内核只定义文档版本、分块、检索候选和端口，不依赖 Spring；OpsPilot 用 Adapter 对接 Spring AI pgvector。上传时先创建版本并记录索引快照，向量写成功后才发布 `current_version_id`，因此检索只能拿到完整版本。每个 chunk ID 包含文档、版本和序号，AI 诊断引用可以回到确切 Runbook 版本。我还用真实 pgvector 集成测试验证了迁移、发布指针与检索链路。”

### 常见问题

1. 为什么不能只按 documentId 引用？
   因为文档会更新；没有 versionId 无法复现回答时使用的内容，也不能安全清理旧 embedding。
2. 为什么 Scope 还要在向量返回后过滤？
   向量数据库擅长相似度，不是权限和发布系统。二次过滤是防止索引残留或 Adapter 更换导致越界证据。
3. 为什么 chunk ID 改成 text？
   公共 stable ID 包含版本与序号，文本可原样保存且重试稳定；UUID 仍用于版本主键和关联约束。
4. 为什么不立即异步化？
   异步化需要任务状态、重试、幂等与清理语义。本阶段先验证版本模型和 Adapter 边界，降低一次改动的风险。
5. MyBatis UUID 为什么不能扫整个 Handler 包？
   包内 JSONB Handler 映射 Object，会干扰其他参数；精确注册 UUID 才不会污染字符串和 JSONB 的既有行为。

追问：如何实现删除？答案应是标记版本 `DELETED`、切换发布指针、按稳定 ID 删除各索引通道，并让异步任务幂等重试。追问：如何支持多租户？把租户/ACL 查询放入 `KnowledgeScopeResolver`，向量 Adapter 只接受计算后的 Scope。

本阶段可写简历的是“版本化 RAG 文档、Spring AI pgvector Adapter、真实 Testcontainers 集成测试”。不可写任何 QPS、P99 或准确率数字，尚未实测。

## 掌握检查

1. 为什么发布指针要在向量写成功后才切换？
2. `KnowledgeBaseScope` 与向量检索本身各负责什么？
3. 把 `JsonbTypeHandler` 全局扫描会怎样，为什么？
4. 如果删除 stable chunk ID，重试和回收分别会有什么风险？

<details>
<summary>参考答案</summary>

1. 防止半成品索引成为可引用证据。2. Scope 负责可见范围，向量库负责排序候选。3. Object 映射会抢占 String 等普通参数，造成 PostgreSQL 类型错误。4. 重试会产生重复行，删除时无法精确定位某个版本的分块。
</details>

## 扩展练习

1. 中等，2 小时：把同步 `vectorStore.add` 改成索引任务，验证重复投递只产生一个版本和一组分块。
2. 中等，1 小时：为 `PublishedKnowledgeScopeResolver` 增加 service 标签过滤，并为越界文档添加回归测试。
3. 困难，半天：实现 `KeywordRetriever`，以同一 `documentVersionId` 建倒排索引，再接入 core 的 `DefaultAdaptiveRetriever` 做混合召回。
