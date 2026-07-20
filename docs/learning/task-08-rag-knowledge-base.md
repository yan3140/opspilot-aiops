# Task 08：RAG 知识文档导入、切块与向量检索

## 1. 阶段目标

Task 6 已能可靠创建诊断任务，Task 7 已能采集指标和日志事实，但这些事实只能说明“现在发生了什么”，未必包含“过去如何处理过类似故障”。Task 8 解决知识证据问题：把 Markdown 运行手册和 PDF 历史故障文档转成可检索向量，并在相似度足够时返回带来源的引用。

本阶段输入有两类：一是 `POST /api/v1/knowledge/documents` 上传的单个 Markdown/PDF 文件；二是后续编排器传给 `KnowledgeRetriever.search(query)` 的自然语言检索词。导入输出为文档 ID、标题、来源、本次分块数和是否重复；检索输出为不可变的 `List<KnowledgeCitation>`。每条引用包含 `documentId/title/source/section/chunkIndex/content/similarity`，因而能够回到真实文档，而不是只给模型一段失去出处的文本。

依赖包括 Task 2 的 PostgreSQL、Flyway 与 pgvector，Task 6 的诊断状态将在 Task 9 进入 `RETRIEVING_KNOWLEDGE`，Task 7 的指标/日志证据也将在 Task 9 与知识引用合并。本阶段不调用聊天模型、不生成根因、不自动执行处置，也不宣称真实知识召回率。

成功条件：

- 只接收 Markdown/PDF，单文件最多 10MB，伪造 PDF 文件头会被拒绝；
- 同一原始字节内容按 SHA-256 去重，不重复解析和向量化；
- Markdown 按标题边界切分，章节内目标块 700 字符、重叠 100 字符；PDF 提取文本后沿用相同策略；
- 每个向量分块带完整引用 metadata；
- 检索下推 `topK=5`、`similarityThreshold=0.72`，返回端再次过滤；
- 无匹配返回空列表，绝不虚构知识；
- Flyway 表结构与 Spring AI PgVectorStore 真实写入、查询兼容。

## 2. 完成内容

关键文件与职责：

- `knowledge/controller/KnowledgeController.java`：multipart HTTP 入口，统一返回 `ApiResponse`。
- `knowledge/service/KnowledgeDocumentService.java` 与 `service/impl/KnowledgeDocumentServiceImpl.java`：导入接口及业务编排实现。
- `knowledge/service/KnowledgeRetriever.java` 与 `service/impl/KnowledgeRetrieverImpl.java`：知识检索接口及 VectorStore 实现。
- `knowledge/support/DocumentParser.java`：UTF-8 Markdown 与 Apache Tika PDF 解析。
- `knowledge/support/KnowledgeChunker.java`：标题感知、定长重叠、稳定 chunk UUID 和 metadata。
- `knowledge/entity/KnowledgeDocumentEntity.java`、`repository/KnowledgeDocumentRepository.java`：完整文档和 SHA-256 去重根记录。
- `knowledge/dto/KnowledgeDocumentImportResult.java`、`KnowledgeCitation.java`：HTTP/内部返回契约。
- `knowledge/exception/InvalidKnowledgeDocumentException.java`：受控输入错误。
- `V2__align_knowledge_chunk_with_vector_store.sql`：把原始分块表迁移为 PgVectorStore 兼容结构，同时保留文档外键和文档内序号唯一性。
- `application.yml`、`application-local.yml`、`.env.example`：增加 multipart、Embedding 与 PgVectorStore 可选配置。
- `GlobalApiExceptionHandler.java`：统一处理非法文档和容器层超限异常。

可观察行为：上传新文档返回 HTTP 201；重复字节返回 HTTP 200 且 `duplicate=true/chunkCount=0`；非法格式或超限返回统一错误；激活 pgvector 与 EmbeddingModel 后，同一事务写入完整文档和向量分块；检索只返回达标引用。

没有包含文档列表、删除、重新切块、批量目录抓取、OCR、对象存储、权限模型、模型推理和检索效果评测。它们不是 Task 8 的依赖闭环，提前加入会扩大范围。默认配置仍为 `embedding=none/vectorstore=none`，没有模型凭据时应用可正常启动；设置 `OPSPILOT_AI_EMBEDDING_MODEL=openai`、`OPSPILOT_VECTOR_STORE_TYPE=pgvector` 和本地密钥后才激活知识入口。

## 3. 执行流程

一次真实上传同步经过以下步骤：

1. 客户端以 multipart 上传 `file`；Servlet 层先执行 10MB 文件限制和 11MB 请求限制。
2. `KnowledgeController` 调用 Service 接口，不参与解析、事务或向量逻辑。
3. `KnowledgeDocumentServiceImpl.importDocument` 进入 PostgreSQL 事务，规范化文件名并再次检查空文件、大小和扩展名。
4. 请求线程读取字节并计算 SHA-256；按 `content_hash` 查询 `knowledge_document`。
5. 若已存在，直接返回旧文档 ID，不调用解析器、切块器和 Embedding API。
6. 若是新文档，Markdown 用严格 UTF-8 解码并提取首个一级标题；PDF 先验证 `%PDF-` 文件头，再由 `TikaDocumentReader` 提取正文。
7. 用 MyBatis-Plus `insert` 保存完整文档；PostgreSQL 自增主键立即回填为 `documentId`。
8. `KnowledgeChunker` 按 Markdown 标题形成章节，在章节内部以 700 字符上限、100 字符重叠切块；PDF 无 Markdown 标题时以文档标题作为章节。
9. 每块正文前加章节标题，并附加五个引用 metadata；`documentId:chunkIndex` 生成稳定 UUID。
10. `VectorStore.add` 调用 EmbeddingModel 取得 1536 维向量，再由 PgVectorStore 写入 `knowledge_chunk`。这里可能发生模型网络调用；测试使用本地确定性模型，不发生外网调用。
11. MyBatis-Plus 和 PgVectorStore 使用同一 DataSource/事务管理器，方法正常返回时事务提交；异常则回滚完整文档和分块。
12. Controller 返回统一 JSON。

检索时，`KnowledgeRetrieverImpl` 创建 `SearchRequest(query, topK=5, threshold=0.72)`；PgVectorStore 调用 EmbeddingModel 向量化 query，使用余弦距离查询 HNSW 索引并映射 `Document`。Service 再次执行分数过滤、最多五条限制和 metadata 到 `KnowledgeCitation` 的转换。没有结果就返回 `List.of()`。

```mermaid
sequenceDiagram
    participant U as 上传客户端
    participant C as KnowledgeController
    participant S as KnowledgeDocumentServiceImpl
    participant R as KnowledgeDocumentRepository
    participant P as DocumentParser
    participant K as KnowledgeChunker
    participant E as EmbeddingModel
    participant V as PgVectorStore
    participant DB as PostgreSQL/pgvector

    U->>C: multipart Markdown/PDF
    C->>S: importDocument(file)
    rect rgb(235, 245, 255)
        Note over S,DB: 同一 PostgreSQL 事务
        S->>S: 文件边界 + SHA-256
        S->>R: findByContentHash
        alt 内容已存在
            R-->>S: existing document
            S-->>C: duplicate=true, chunkCount=0
        else 新文档
            S->>P: parse(filename, bytes)
            P-->>S: title/source/content
            S->>R: INSERT knowledge_document + flush
            S->>K: chunk(documentId,...)
            K-->>S: metadata 完整的 Documents
            S->>V: add(chunks)
            V->>E: embed(chunk texts)（可发生网络调用）
            E-->>V: 1536维向量
            V->>DB: INSERT knowledge_chunk
            S-->>C: duplicate=false + chunkCount
        end
    end
    C-->>U: ApiResponse
```

## 4. 核心知识点

### 4.1 RAG 与本阶段边界

RAG（Retrieval-Augmented Generation）是“先检索事实，再让模型基于事实生成”。Task 8 只实现 R：文档摄取与检索；Task 9 才实现 G：把指标、日志、知识引用放进受控 prompt 并解析结构化结果。

如果没有检索，模型只能依赖训练知识，无法知道本团队运行手册。若只把整份文档塞进 prompt，会增加 token、延迟和噪声。分块检索让模型只看到相关片段，但也引入切块边界、召回率和阈值调优问题。

### 4.2 Markdown/PDF 解析

Markdown 是可预测 UTF-8 文本，首个 `#` 标题可作为文档标题，后续标题又能提供章节边界。PDF 是页面描述格式，不等于纯文本；`TikaDocumentReader` 通过 Apache Tika/PDFBox 抽取文字。本项目先验文件头再解析，防止仅改扩展名的普通文本被 Tika 当作可接受输入。

Tika 不等于 OCR。扫描版 PDF 可能提取为空并被拒绝；复杂双栏、表格和页眉页脚也可能顺序失真。真实生产系统可能增加 OCR、版面分析、病毒扫描和解析沙箱。

### 4.3 标题边界、700 字符与 100 重叠

标题边界优先保证不同故障章节不会被机械拼在同一块。章节超过目标长度时才做定长切分，下一块从上一块末尾前 100 字符开始，使跨边界的一句话仍可能完整出现在至少一个块中。每块正文还以前缀形式带章节标题，让 EmbeddingModel 不读取 metadata 时也能感知语义。

700/100 是实施计划给定的工程起点，不是经过召回率实验得到的最优值。字符也不等于 token：中文常接近一字一 token，英文和代码不同。真实优化需要用查询集比较 Recall@K、MRR、上下文长度和模型成本。

### 4.4 Embedding、余弦相似度与 HNSW

EmbeddingModel 把文本映射为 1536 维浮点向量；语义越接近，向量方向通常越接近。pgvector 的 `vector_cosine_ops` 用余弦距离建立 HNSW 索引。HNSW 是近似最近邻图索引，查询快，但索引占空间、写入更贵，而且可能牺牲少量精确召回。

`0.72` 是当前检索门槛：低于它的片段不交给模型。阈值过低会注入噪声，过高会漏掉有用文档。测试只证明阈值被正确下推和防御性执行，不证明 0.72 对真实文档最优。

### 4.5 VectorStore 解耦

业务层只依赖 Spring AI `VectorStore.add/similaritySearch`，不拼接 pgvector SQL，也不直接调用 EmbeddingModel。这样检索策略与存储实现解耦，单元测试可以 mock VectorStore，实际环境使用 PgVectorStore。

解耦不是“实现可随意替换且语义完全相同”。本阶段事务原子性依赖 PgVectorStore 与 MyBatis-Plus 共享 PostgreSQL DataSource；若换成外部向量 SaaS，本地事务无法覆盖远端写入，需要 outbox、补偿或异步索引状态。

### 4.6 SHA-256 内容去重

哈希针对原始上传字节，而不是解析后的文本。相同字节一定命中；文件名改变也不会重复向量化。不同 PDF metadata 或换行格式可能得到不同哈希，即使视觉正文相同；这是确定性和计算成本之间的选择。

应用先查 `content_hash` 是快速路径，数据库唯一约束是最终防线。当前没有对同一哈希建立事务级互斥，因此极端并发下两个首次上传可能同时查不到，数据库仍不会保存两份，但其中一个请求可能收到唯一冲突。此风险已保留给后续并发强化，不应误称为完全并发幂等。

### 4.7 引用 metadata 与不可变结果

分块 metadata 固定包含 `documentId/title/source/section/chunkIndex`。V2 用 JSONB 保存 metadata，并通过 generated column 生成 `document_id/section/chunk_index`；外键和唯一约束仍由数据库执行，PgVectorStore 又只需写标准四列。

检索结果用 `stream().toList()` 返回不可变列表。无匹配返回空集合，而不是生成“可能相关”的文本。Task 9 可以据此明确降级为“知识库无高置信匹配”。

## 5. 关键代码讲解

切块 metadata 是后续可引用性的决定性契约：

```java
Map<String, Object> metadata = Map.of(
    "documentId", documentId,
    "title", title,
    "source", source,
    "section", section.title(),
    "chunkIndex", chunkIndex
);
```

稳定 ID 让同一文档分块重复写入时执行 upsert，而不是产生随机重复行：

```java
UUID.nameUUIDFromBytes((documentId + ":" + chunkIndex)
    .getBytes(StandardCharsets.UTF_8)).toString();
```

检索参数先下推，再在业务层防御：

```java
SearchRequest request = SearchRequest.builder()
    .query(query.strip())
    .topK(5)
    .similarityThreshold(0.72)
    .build();

return matches.stream()
    .filter(document -> document.getScore() != null)
    .filter(document -> document.getScore() >= 0.72)
    .limit(5)
    .map(this::toCitation)
    .toList();
```

V2 的 generated column 把通用 VectorStore metadata 和关系完整性连接起来：

```sql
document_id BIGINT
    GENERATED ALWAYS AS ((metadata ->> 'documentId')::BIGINT) STORED,
CONSTRAINT fk_knowledge_chunk_document
    FOREIGN KEY (document_id) REFERENCES knowledge_document(id) ON DELETE CASCADE
```

测试的保护关系：

- `KnowledgeChunkerTest`：标题边界、700 上限、100 重叠、PDF 无标题回退、五个 metadata 和全局 chunkIndex。
- `KnowledgeRetrieverTest`：Top 5、0.72、引用映射、低分防御、不可变列表、空结果。
- `DocumentParserTest`：Markdown 标题、真实 PDF 提取和伪造 PDF 拒绝。
- `KnowledgeDocumentServiceImplTest`：新文档落库/向量化、SHA 重复短路、格式和大小限制。
- `KnowledgeControllerTest`：multipart 路由、HTTP 201 和统一响应。
- `InfrastructureTest`：V2 数据类型、generated columns、外键和中文注释。
- `KnowledgeVectorStoreIntegrationTest`：真实 PgVectorStore 写入 `knowledge_chunk` 并检索出完整引用。

## 6. 设计取舍

当前选择“完整文档关系表 + PgVectorStore 兼容分块表 + generated relational columns”。合理替代是同时保留自定义 `knowledge_chunk(content, embedding, section...)`，再新增 Spring AI 默认 `vector_store`。那样接入简单，却会把分块正文和向量重复存储两份，并产生同步问题。另一替代是完全放弃关系列，只用 JSON metadata；表更通用，但数据库无法验证 `documentId` 真实存在。本方案用一张表同时满足 VectorStore 契约和外键约束。

导入采用同步 HTTP。优点是结果明确、实现小；缺点是 PDF 解析和远程 Embedding 会占用请求线程并延长响应。当前单文件 10MB、学习项目流量有限；大型生产系统通常上传到对象存储后异步解析、分块、向量化，并暴露 indexing 状态。

分块采用自定义标题感知字符切分，而不是 Spring AI 通用 TokenTextSplitter。它能清楚证明 700/100 和章节语义，适合中英文运行手册；代价是不了解模型 tokenizer，也不处理 Markdown 代码块、表格和链接的特殊边界。生产级方案会按文档类型选择 parser/splitter，并用评测集调参。

默认关闭 Embedding/VectorStore，是为了没有密钥时 Task 1–7 仍可启动和测试。知识 Controller、ServiceImpl 和 Retriever 由同一个 `spring.ai.vectorstore.type=pgvector` 条件激活。替代是永远注册接口并在运行时返回 503；它让 API 始终可见，但会把配置错误延迟到请求时。本阶段选择启动期能力开关。

V2 会重建旧 `knowledge_chunk`，并在发现已有行时主动中止。原因是 Task 8 之前没有写入路径，实际环境已只读确认行数为 0。生产中若已有向量数据，必须写数据迁移而不能 drop/recreate。

## 7. 高并发、可靠性与 AI 意义

- **并发**：解析、切块和 Embedding 都在请求线程同步进行；10MB 限制约束单请求内存，但高并发上传仍可能占满 HTTP 线程、数据库连接或模型配额。尚无限流和异步队列。
- **幂等**：SHA-256 快速查重与唯一索引防止持久化重复；稳定 chunk UUID 防止同一 documentId/index 随机重复。并发首次上传的友好响应尚未完全处理。
- **一致性**：当前 PgVectorStore 与 MyBatis-Plus 共用 PostgreSQL DataSource 和 Spring JDBC 事务，导入方法回滚可覆盖两表。替换外部 VectorStore 后该保证失效。
- **索引**：HNSW 改善近似查询扩展性，但没有基准数据，不能声称检索延迟或 QPS。
- **超时/重试**：本阶段没有自定义 Embedding 超时、重试、熔断和批量背压。模型失败会让事务回滚；Task 9 的诊断检索需负责降级，但导入侧仍应在未来增加异步任务和有限重试。
- **安全**：扩展名、UTF-8、PDF 签名、大小都被校验；尚无恶意 PDF 沙箱、压缩炸弹防护、病毒扫描、租户权限和内容审核。
- **AI**：每条上下文有真实来源和相似度，空结果不伪造；但测试 Embedding 只是确定性向量，只证明协议和数据库链路，不证明语义质量、召回率或最终诊断准确率。
- **可观测性**：尚未增加导入耗时、解析失败、分块数、Embedding 调用和检索命中率指标，Task 13 再统一补充。

## 8. 问题与排查过程

1. **核心 RED**：`KnowledgeChunkerTest/KnowledgeRetrieverTest` 首次编译产生 16 个错误，缺少 Chunker、Retriever 和 Citation；实现最小契约后 4/4 转绿。
2. **纵向入口 RED**：Parser、Service、Controller 三组测试首次产生 33 个缺失类型编译错误；补 MVC 分层、Tika、当时的数据访问实现和统一响应后 6/6 转绿。2026-07-20 数据访问层已迁移为 MyBatis-Plus，外部行为保持不变。
3. **条件装配时序错误**：基础设施测试启动时报 `KnowledgeController` 找不到 `KnowledgeDocumentService`。`@ConditionalOnBean` 放在扫描组件上受注册时序影响，改为三个组件统一使用显式 `spring.ai.vectorstore.type=pgvector` 条件，默认配置恢复启动。
4. **旧表不符合 VectorStore**：迁移测试显示 `knowledge_chunk.id=bigint` 且没有 `metadata`，而 PgVectorStore 写入需要 UUID、content、metadata、embedding。新增 V2，测试先精确失败在 id 类型，再在真实 pgvector 容器转绿。
5. **避免迁移误删数据**：修改真实结构前，通过 SSH 只读确认现有虚拟机 `knowledge_chunk` 为 0 行；V2 仍增加非空保护，任何有数据环境都会中止并要求专门迁移。
6. **扩展名伪造**：Tika 会把名为 `.pdf` 的普通文本解析成文本，新增失败测试证明仅校验后缀不足；加入 `%PDF-` 签名检查后 3/3 parser 测试通过。
7. **真实 VectorStore 验证**：mock 测试无法证明自定义表能被 PgVectorStore 使用；增加确定性 1536 维测试 EmbeddingModel，真实执行 add、HNSW/cosine search 和引用映射，1/1 通过且不消耗外部 API。
8. **PDFBox Windows 字体告警**：首次 PDF 测试构造时 PDFBox 扫描系统字体并报告一个损坏字体文件，但 PDF 生成和 Tika 提取均成功。该告警来自测试环境字体缓存，不是上传解析失败；没有把它伪装成业务故障。
9. **缺少 multipart part 被误报 500**：最终审查新增无 `file` 请求测试，实际进入兜底异常处理并返回 500；增加 `MissingServletRequestPartException` 映射后返回统一 `INVALID_REQUEST` 400。

## 9. 测试与验证

环境：Windows 宿主机、Alibaba Dragonwell 21.0.10、Maven 3.8.9；远端 CentOS Stream 9、Docker 29.3.0、可用内存约 1674MB；Testcontainers 2.0.2；当前容器镜像为 `pgvector/pgvector:pg17`、`apache/kafka:4.0.0`，Redis 直连 Linux 原生实例。Docker API 只在测试期间通过 SSH 本地端口隧道访问。

主要 RED 证据：

```text
核心测试：16 个编译错误，Task 8 生产类型不存在。
导入测试：33 个编译错误，Parser/Entity/Repository/Service/Controller 不存在。
基础设施启动：Controller 条件装配失效，缺少 KnowledgeDocumentService Bean。
迁移契约：knowledge_chunk.id 实际 bigint，预期 uuid。
伪造 PDF：预期抛异常，但 Tika 接受普通文本。
```

最终命令与结果：

```text
mvn -B -Dtest=KnowledgeChunkerTest,KnowledgeRetrieverTest test
Tests run: 4, Failures: 0, Errors: 0, Skipped: 0

mvn -B -Dtest=KnowledgeChunkerTest,KnowledgeRetrieverTest,DocumentParserTest,KnowledgeDocumentServiceImplTest,KnowledgeControllerTest test
Tests run: 12, Failures: 0, Errors: 0, Skipped: 0

mvn -B -Dtest=InfrastructureTest#knowledge_chunk_matches_pgvector_store_contract_and_keeps_document_relation test
Tests run: 1, Failures: 0, Errors: 0, Skipped: 0

mvn -B -Dtest=KnowledgeVectorStoreIntegrationTest test
Tests run: 1, Failures: 0, Errors: 0, Skipped: 0

mvn -B test
Tests run: 63, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS，Total time: 54.052 s
```

已验证真实 Markdown、测试生成 PDF、标题边界、字符上限/重叠、metadata、SHA 短路、输入限制、统一 HTTP、Flyway V2、真实 PgVectorStore add/search 和全项目回归。尚未验证真实 OpenAI Embedding API、中文语义召回、0.72 阈值质量、10MB PDF 峰值内存、并发导入、恶意 PDF、HNSW 性能和生产级迁移数据量。

## 10. 面试讲解

### 60 秒项目讲解

“OpsPilot 的 Task 8 实现了知识库 RAG 的检索侧。上传接口只允许 10MB 内 Markdown/PDF，原始字节先做 SHA-256 去重；Markdown 按标题切分，PDF 用 Tika 提取后复用同一策略，章节内 700 字符、重叠 100。每块带 documentId、title、source、section、chunkIndex，并用稳定 UUID 写入 Spring AI PgVectorStore。数据库用一张 PgVector 兼容分块表，JSON metadata 通过 generated column 恢复文档外键和序号唯一约束，避免再复制一份正文。检索固定 Top 5 和 0.72 阈值，无结果返回空列表。单元、真实 PDF、Flyway 和真实 pgvector 集成均已覆盖，全量 62 个测试通过；真实模型召回率与并发性能尚未实测。”

### 面试问题与参考回答

1. **为什么分块要按标题，再做 700/100？**
   标题先保留章节语义，避免把不相关章节拼接；定长限制上下文大小，重叠缓解句子跨边界。700/100 是起点，最终应由检索评测调优。

2. **为什么完整文档和 chunk 分两张表？**
   完整文档负责来源、哈希去重和审计，chunk 负责检索粒度和向量索引。删除完整文档可通过 FK cascade 清理分块。

3. **为什么还要把引用信息放 metadata？**
   VectorStore 返回的是 Document，metadata 随检索结果一起回来，Service 无需再猜来源；Task 9 可以把内容与可验证引用同时交给模型和用户。

4. **HNSW 和普通精确扫描有什么区别？**
   精确扫描比较所有向量，结果准确但数据大时慢；HNSW 建图做近似最近邻，通常查询更快，代价是索引空间、写入成本和少量召回损失。

5. **为什么 mock VectorStore 还不够？**
   mock 只能证明 SearchRequest 和映射逻辑，不能证明 SQL 列类型、metadata JSON、UUID、向量维数和索引兼容；所以又用真实 PgVectorStore 与测试 EmbeddingModel做集成测试。

追问一：**如果换成外部向量数据库，`@Transactional` 还有效吗？**
无效。Spring 本地事务不能原子覆盖远端 SaaS，需要把文档标记为 PENDING、用 outbox/队列异步索引，并设计幂等 upsert、补偿删除和状态恢复。

追问二：**相同正文但 PDF metadata 不同，SHA 为什么可能不同？**
当前哈希原始字节，任何二进制差异都会改变结果。优点是快速确定；若要语义去重，可对规范化解析文本再哈希，但必须处理解析版本和格式差异。

可写入简历：Markdown/PDF 摄取、SHA-256 去重、标题感知重叠分块、Spring AI VectorStore、pgvector/HNSW、可追溯引用、真实容器集成测试。必须等待实测：召回率、阈值最优性、Embedding 成本、QPS/P95/P99、最大知识规模和诊断准确率。

## 11. 掌握检查

1. Task 8 为什么不是完整 RAG？Task 9 还缺什么？
2. `documentId/title/source/section/chunkIndex` 分别解决什么引用问题？
3. 如果移除 100 字符重叠，什么查询最容易漏召回？
4. 为什么 V2 既保存 JSONB metadata，又生成 document_id 列？
5. 空检索结果为什么必须返回空列表，而不能让模型“根据经验补充”？

<details>
<summary>参考答案</summary>

1. 本阶段只有文档摄取和检索；Task 9 还要收集指标/日志、编排状态、构造受证据约束 prompt、调用模型并校验结构化输出。
2. documentId 定位根文档，title 便于展示，source 指向来源文件，section 定位章节，chunkIndex 定位文档内稳定片段。
3. 答案恰好跨在两个机械分块边界上的查询，因为任一块可能都缺少完整上下文。
4. JSONB 满足通用 VectorStore 写入和返回；generated document_id 让 PostgreSQL 仍能执行 FK 和唯一约束。
5. 空结果是一项真实事实。伪造补充会失去来源并产生幻觉；编排器应明确降级或只依赖其他证据。

</details>

## 12. 扩展练习

1. **初级，45 分钟**：为 Markdown 代码块增加不可拆分边界，构造跨 700 字符代码块测试。验证：代码块不被切断且 chunk 不无限增长。
2. **中级，90 分钟**：准备 20 条真实运维问答，比较 500/50、700/100、1000/150 三组 Recall@5。验证：记录可复现查询集和命中文档，不凭直觉选参数。
3. **高级，2–3 小时**：把同步导入改为 PENDING/INDEXED/FAILED 异步状态与 outbox。验证：Embedding 故障后可重试、同一任务幂等、用户可查询状态。

扩展练习不自动进入当前项目范围，只有用户选择后才实施。
