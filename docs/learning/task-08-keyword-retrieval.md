# Task 08：PostgreSQL 关键词检索

## 1. 阶段目标

本阶段完成共享知识库接入方案的第四阶段：为 OpsPilot 增加 PostgreSQL 关键词和精确检索能力，并将它接入已有的异步索引版本状态机。

实际要解决的问题是：向量检索擅长语义相近的自然语言，却不能可靠处理 `HIKARI_POOL_EXHAUSTED`、Prometheus 指标名、Java 类名、配置键、端口或版本号等精确字符串。运维诊断正好频繁包含这些信号，因此不能把所有检索责任交给 Embedding。

本阶段的输入是公共内核 `RetrievalQuery`、已经由 Scope Resolver 给出的可访问文档集合，以及一个候选数量；输出是带 keyword rank、关键词分数、精确命中标记和来源元数据的 `RetrievalCandidate`。它依赖上一阶段的文档版本、发布指针、异步任务和 pgvector 分块表。

本阶段不实现 RRF、混合检索、全文上下文、检索 API 或改变 `KnowledgeSearchTool` 的旧调用路径。这些属于下一阶段的路由和编排工作，保留已有诊断行为是本阶段的约束。

## 2. 完成内容

新增 [V6__add_knowledge_keyword_search.sql](D:/CSLEARNING/opspilot-aiops/src/main/resources/db/migration/V6__add_knowledge_keyword_search.sql)，启用 PostgreSQL `pg_trgm` 扩展，并对 `knowledge_chunk.content`、JSON metadata 的 `title` 和 `source` 建立 GIN trigram 索引。

新增 [PostgresKeywordRetriever.java](D:/CSLEARNING/opspilot-aiops/src/main/java/com/opspilot/knowledge/support/PostgresKeywordRetriever.java)，作为公共 `KeywordRetriever` port 的 OpsPilot Adapter。它只查询：

- Scope 内的文档；
- `current_version_id` 指向的版本；
- 状态为 `READY` 或 `PARTIAL_READY` 的版本；
- `keyword_availability = READY` 的版本。

版本创建时的 `IndexProfile` 现为关键词与向量均启用。worker 在切块和向量调用前确认关键词可用；pg_trgm 索引由 PostgreSQL 在数据写入时维护，所以该确认不需要额外复制索引数据。

当向量索引最终失败而关键词已经成功时，版本转为 `PARTIAL_READY` 并发布到 `current_version_id`。这满足 OpsPilot 的策略：`requireKeyword=true`、`requireVector=false`、`allowPartial=true`。

## 3. 执行流程

1. 上传事务创建版本，两个索引可用性初始均为 `PENDING`。
2. 索引 worker 领取任务，把版本转为 `INDEXING`。
3. worker 调用 `KnowledgeIndexTaskStateService.markKeywordReady`。因为 version 与 chunk 已经持久化，PostgreSQL 的 pg_trgm GIN 索引会同步维护其倒排/三元组结构。
4. worker 在事务外执行切块、Embedding 和 pgvector 写入。
5. 向量成功时，版本的 keyword/vector 都为 READY，因此总状态为 `READY`。
6. 向量连续失败到死信时，vector 为 `FAILED`、keyword 为 `READY`；策略计算出 `PARTIAL_READY`，状态服务发布该版本。
7. `PostgresKeywordRetriever` 查询 `knowledge_chunk`，连接文档与版本表，过滤发布范围和关键词可用性，再用 `ILIKE` 精确子串匹配和 `similarity` 模糊候选排序。

```mermaid
flowchart LR
    U[上传文档] --> V[版本: keyword/vector PENDING]
    V --> W[异步索引 worker]
    W --> K[pg_trgm 关键词可用]
    W --> E[Embedding + pgvector]
    E -->|成功| R[READY 并发布]
    E -->|重试耗尽| P[PARTIAL_READY 并发布]
    K --> Q[PostgresKeywordRetriever]
    P --> Q
    R --> Q
```

事务边界保持和上一阶段一致。关键词状态确认、任务失败收敛及发布指针更新是短数据库事务；Embedding 和 pgvector 写入仍然在事务之外。关键词查询是一条只读 SQL，不会接触 Spring AI `VectorStore`。

## 4. 核心知识点

### pg_trgm 而不是默认 tsvector

`pg_trgm` 将文本拆成连续三元字符并建立相似度索引。它对中文子串、错误码、下划线标识符、类名和配置键都直接可用，不依赖 PostgreSQL 默认全文分词器是否理解中文。

`tsvector + GIN` 在英文自然语言全文检索中非常强，但中文通常需要额外分词方案。当前项目没有引入可靠中文分词词典，因此选择 `pg_trgm` 是更诚实、更易演示的第一步。代价是长文档索引体积可能较大，查询语义不等同于语言学分词；未来有真实语料和词典后可以新增 `tsvector`，但不能静默替换本阶段语义。

### 精确匹配与模糊候选

SQL 先把 `ILIKE '%needle%'` 的候选标记为 `exact_match`，同时计算 title、source 和 content 三者的最大 trigram similarity。结果按照“精确命中优先、关键词分数次之、chunk id 最后”排序。

这两个分数不能和向量余弦相似度直接相加。此阶段 `finalScore` 暂时等于 keywordScore，只为单源关键词模式提供排序；下一阶段必须使用公共 `RrfRankFusion` 对两个候选列表按排名融合。

### 发布版本和 Scope 双重约束

SQL 的 `document.current_version_id = chunk.document_version_id` 防止旧版本被召回，`version.keyword_availability = 'READY'` 防止尚未建好关键词索引的版本泄漏。随后 `KnowledgeBaseScope` 的 document ID 列表被转换为 SQL `IN` 参数，防止 Adapter 绕开上层的知识库/权限范围。

只有在数据库表、发布指针和 Scope 三层都满足条件时，一个 chunk 才能成为候选。这比只搜索 `knowledge_chunk` 更重要，因为 pgvector 与关键词索引可能在版本切换过程中短暂存在多份数据。

### PARTIAL_READY 的业务含义

`IndexAvailabilityPolicy(true, false, true)` 规定关键词是必需索引，向量是可降级索引。关键词就绪而向量失败时，诊断仍可用精确错误码、指标名和配置键寻找证据，因此版本不能被简单标为 `FAILED`。

这不是降低证据要求：后续检索结果需要携带 `VECTOR_UNAVAILABLE` 降级原因。此阶段先确保数据库状态正确，阶段五再把该原因透传为统一 `RetrievalResult`。

## 5. 关键代码讲解

`PostgresKeywordRetriever` 的核心 SQL 连接了三个事实表：

```sql
FROM knowledge_chunk chunk
JOIN knowledge_document document
  ON document.id = chunk.document_id
 AND document.current_version_id = chunk.document_version_id
JOIN knowledge_document_version version
  ON version.id = chunk.document_version_id
WHERE chunk.document_id::text IN (:documentIds)
  AND version.keyword_availability = 'READY'
```

这段连接不是装饰。缺少 `current_version_id` 条件会让旧版本继续影响新诊断；缺少 availability 条件会让失败或未完成索引成为证据。

`KnowledgeDocumentVersionEntity.markKeywordReady` 与 `markVectorFailed` 不再各自硬编码最终状态，而是通过共享 `IndexAvailabilityPolicy` 收敛状态：

```java
DocumentVersionStatus target = AVAILABILITY_POLICY.resolveStatus(
    new IndexAvailability(keywordAvailability, vectorAvailability)
);
```

因此同一套状态规则可以覆盖完全成功、部分成功和向量重试。测试 [KnowledgeDocumentVersionEntityTest.java](D:/CSLEARNING/opspilot-aiops/src/test/java/com/opspilot/knowledge/entity/KnowledgeDocumentVersionEntityTest.java) 验证 `INDEXING -> PARTIAL_READY -> INDEXING -> READY`。

`KnowledgeIndexTaskStateService.fail` 在任务达到最大尝试次数时，若版本已经可用，会调用已有的旧版本保护后才发布指针。这使异步失败的降级路径和正常成功路径一样不会回退到旧版本。

## 6. 设计取舍

本阶段没有给文档表凭空增加 `service`、`ruleName`、`environment` 等结构化列。当前上传接口只提供文件，文档解析器也没有可靠的元数据来源；建立永远为空的字段并声称支持过滤没有价值。现在的精确检索覆盖 title/source/content 中真实出现的服务名、规则名、错误码与指标名。

下一阶段会让 `RetrievalQuery.queryContext` 参与检索路由，并在有真实文档 Front Matter、上传元数据或知识库管理 API 后再增加结构化过滤。公共模型已为 filters/context 预留位置，Adapter 不需要推翻重写。

也没有立刻让旧 `KnowledgeRetrieverImpl` 改用关键词模式。它是诊断工具的兼容入口，过早替换会把阶段四的数据能力和阶段五的 RRF/降级决策混在一起。当前 Adapter 可独立测试；下一阶段以 `DefaultAdaptiveRetriever` 统一编排。

## 7. 高并发、可靠性与 AI 意义

GIN trigram 索引增加了上传写入成本和磁盘占用，但把关键词查询从全表扫描变成可索引的候选过滤。当前没有对索引大小、并发查询 QPS 或 P99 做测量，不能描述为性能结论。

关键词可用性独立于向量可用性，让 Embedding 供应商故障不会掩盖精确证据。索引任务仍有租约、退避、死信和重放；重试向量时不会清除已经 READY 的关键词可用性。

对 AI 诊断而言，错误码和配置键是可验证事实。关键词检索降低“语义相近但标识符错误”的风险；同时候选仍保留文档、版本、章节和来源 URI，供后续 EvidenceBundle 和最终回答引用。

本阶段不涉及模型调用、Token 预算、RRF 权重、检索耗时指标或评测集。这些是下一阶段和评测阶段的工作。

## 8. 问题与排查过程

1. RED 测试首先因 `PostgresKeywordRetriever` 不存在而无法编译，符合测试先行预期。
2. 测试中 `documentId()` 是 `long` 基本类型，错误使用 `.toString()` 导致编译失败；修复为 `Long.toString(documentId)`。
3. 第一次实体实现遗漏 `IndexAvailabilityPolicy` import，编译立即指出缺失类型；补齐后状态/worker 测试通过。
4. 在真实 Testcontainers 环境中，Flyway 成功执行 V6，`HIKARI_POOL_EXHAUSTED` 被 pg_trgm 精确召回。随后扩展测试为两份同错误码文档，确认 Scope 只返回指定文档。

今后排查关键词没有结果时，按此顺序检查：版本是否为当前发布版本、`keyword_availability` 是否 READY、Scope 是否包含 documentId、needle 是否真实出现在 title/source/content、以及 V6 migration 是否执行。

## 9. 测试与验证

实际执行：

```powershell
mvn -B -Dtest=KnowledgeDocumentVersionEntityTest,KnowledgeIndexTaskStateServiceTest,KnowledgeIndexTaskWorkerTest test
mvn -B -Dtest=KnowledgeVectorStoreIntegrationTest test
mvn -B test
```

结果：状态与 worker 聚焦测试 4 项通过；真实 PostgreSQL/pgvector 集成测试 2 项通过；全量 Maven 测试 127 项通过、0 failure、0 error、1 项既有 skipped。

集成测试由远端 Docker 上的 `pgvector/pgvector:pg17` 执行 Flyway V1-V6，导入两份都含相同错误码的 runbook，异步索引后只从 Scope 指定的当前版本返回目标 chunk。它同时验证了 V6 的 SQL、关键词状态和异步 worker 的衔接。

尚未验证：没有 `EXPLAIN ANALYZE` 记录来证明任意查询均走 GIN 索引；没有中文错别字/短词语料的召回评测；没有真实上传元数据，因此服务/规则字段的结构化过滤尚未启用。

## 10. 面试讲解

### 60 秒讲解

我在 OpsPilot 的 RAG 知识库里补了 PostgreSQL 关键词检索，解决向量检索不擅长错误码、指标名和配置键的问题。考虑到默认 tsvector 不可靠地支持中文，我用 pg_trgm 建 GIN 索引，对 chunk 内容、标题和来源做子串与相似度匹配。关键词索引和向量索引分别记录可用性：worker 先确认 PostgreSQL 关键词索引可用，再做事务外 Embedding。向量重试耗尽时，如果关键词已成功，版本变为 PARTIAL_READY 并发布，因此诊断仍能用精确证据降级。查询还强制 current version、关键词 READY 与 Scope 三层过滤，避免旧版本或越权文档成为 AI 证据。

### 常见问题

1. 为什么不用默认 PostgreSQL 全文检索？
   默认 `tsvector` 依赖语言分词配置，中文和标识符场景不可靠；pg_trgm 更适合本阶段的子串、错误码和混合文本。
2. 为什么关键词与向量要分别记录状态？
   依赖和失败模式不同。Embedding 故障时，关键词仍可能提供可信证据，不能把整个版本一概判失败。
3. 为什么查询还要连接 version 表？
   `knowledge_chunk` 会保留历史版本，版本连接确保只使用当前发布、状态可用的证据。
4. 关键词分数能和余弦相似度相加吗？
   不能。二者量纲不同；下一阶段会用只依赖排名的 RRF 融合。
5. pg_trgm 的限制是什么？
   长文本索引较占空间，短词和语言语义不如专门分词器，需要真实语料评测。

追问：向量失败为什么还能发布？回答：OpsPilot 策略要求关键词、允许向量降级；版本以 `PARTIAL_READY` 发布，后续统一检索结果必须声明向量不可用。

简历可以写“使用 PostgreSQL pg_trgm 构建可版本化、可降级的错误码/配置键检索，并通过 Testcontainers 验证 Scope 隔离”。不能写召回率、查询延迟或索引容量，除非完成语料评测和压测。

## 11. 掌握检查

1. 为什么 `pg_trgm` 适合错误码而默认 tsvector 未必适合中文？
2. 若删除 `current_version_id = chunk.document_version_id`，会出现什么检索错误？
3. 关键词 READY、向量 FAILED 时，为什么本项目得到 `PARTIAL_READY`？
4. 为什么混合检索不能直接相加 keywordScore 和 vectorSimilarity？
5. 关键词 SQL 中 Scope 过滤和版本过滤分别保护什么？

<details>
<summary>参考答案</summary>

1. trigram 不需要语言分词，能处理连续字符和子串；tsvector 的质量依赖词典和分词。
2. 历史版本 chunk 会混入候选，旧 runbook 可能覆盖新处理步骤。
3. 策略要求关键词、允许向量降级，关键词仍足以提供精确诊断证据。
4. 两种分数没有共同量纲；RRF 用名次而非原始分数融合。
5. Scope 防越权/跨知识库，版本过滤防旧版本和未完成版本泄漏。
</details>

## 12. 扩展练习

1. 难度中，预计 1 小时：为典型错误码、指标名和中文关键词建立小型问题集，并记录 Recall@K。验证：固定 PostgreSQL 测试语料。
2. 难度中，预计 1 小时：对长 runbook 执行 `EXPLAIN ANALYZE`，比较有无 trigram 索引的执行计划。验证：保存查询计划和数据规模。
3. 难度高，预计 2 小时：为 Markdown Front Matter 增加服务名和规则名元数据，只有定义清晰的数据来源后再实现结构化 filters。验证：Scope、版本和字段过滤组合测试。
