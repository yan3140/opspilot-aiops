# Task 08 补充阶段：诊断证据接入与离线评测基础

> 完成日期：2026-08-06
> 阶段状态：工程实现完成；真实运维文档集与人工标注问题集尚未提供，不能声明真实 RAG 准确率。

## 1. 阶段目标

上一阶段的共享检索内核已经能返回 `RetrievalResult`，但 OpsPilot 诊断工具仍然调用旧的 `search(String)`，于是诊断报告只能看到旧 `similarity`，看不到实际选中的模式、文档版本、RRF 名次或降级事实。这会让“诊断有知识库引用”与“引用是怎么得到的”之间断开。

本阶段解决两个问题：

1. `KnowledgeSearchTool` 使用统一 `RetrievalQuery`，把告警画像中的 `service`、`ruleName`、`environment` 放入 `queryContext`，并把结构化检索事实映射到既有 `EvidenceBundle.EvidenceRecord.metadata`。
2. 提供不依赖数据库或模型的离线评测器，统一计算 Recall@K、Precision@K、MRR、nDCG、引用准确率、无结果率、模式比例、降级比例和 P95 耗时。

它位于“检索内核返回结果”与“Agent 消费证据”之间。输入包括 `AlertProfile`、`RetrievalResult` 及人工标注的期望 Chunk ID；输出包括兼容的诊断证据和可复现的 `RetrievalEvaluationSummary`。

本阶段不改变 `metric.query -> log.search -> knowledge.search` 的诊断顺序，不改 Agent 推理提示词，不调用真实模型做评测，也不填写任何未经实测的 Recall、准确率或延迟数字。

## 2. 完成内容

| 文件 | 作用 |
| --- | --- |
| `src/main/java/com/opspilot/diagnosis/tool/impl/KnowledgeSearchTool.java` | 用 `RetrievalQuery` 调用知识库，映射模式、版本、分数、名次与降级元数据。 |
| `src/main/java/com/opspilot/knowledge/core/domain/KnowledgeCitation.java` | 增加 `keywordRank`、`vectorRank`，并保留旧构造签名。 |
| `src/main/java/com/opspilot/knowledge/core/retrieval/DefaultAdaptiveRetriever.java` | 将候选的两个 rank 带入最终引用。 |
| `src/main/java/com/opspilot/knowledge/evaluation/*.java` | 评测标注、一次观测、汇总模型和纯 Java 指标计算器。 |
| `src/main/java/com/opspilot/knowledge/support/KnowledgeRetrievalMetrics.java` | 新增 `opspilot.knowledge.embedding.duration`。 |
| `src/main/java/com/opspilot/knowledge/service/impl/KnowledgeIndexTaskWorker.java` | 在事务外包裹 `VectorStore.add`，记录 Embedding 与向量写入总耗时。 |
| `src/test/java/com/opspilot/diagnosis/tool/impl/DiagnosisToolTest.java` | 验证结构化查询和 metadata 映射，保留工具结果结构。 |
| `src/test/java/com/opspilot/knowledge/evaluation/KnowledgeRetrievalEvaluatorTest.java` | 验证离线指标、模式比例和来源 P95。 |
| `src/test/java/com/opspilot/knowledge/KnowledgeVectorStoreIntegrationTest.java` | 真实 PostgreSQL/pgvector 下验证文档可经诊断工具变成可追溯证据。 |

诊断证据结构没有新增字段，因此 `EvidenceBundle` 与 Agent、工作台的现有契约保持兼容。丰富信息仅以字符串 metadata 附加，主要键包括：

```text
documentId, documentVersionId, chunkId
requestedMode, selectedMode, degraded, degradationReasons, totalElapsedMillis
keywordRank, vectorRank, vectorSimilarity, keywordScore, rrfScore, finalScore
exactMatch, exactType
```

## 3. 执行流程

1. 诊断编排创建 `ToolInput(AlertProfile)`，其中有 service、ruleName 和 environment。
2. `KnowledgeSearchTool` 以这三个值构建查询文本，并写入 `RetrievalQuery.queryContext`；检索模式请求为 `AUTO`，预算与候选数量读取 `KnowledgeRetrievalProperties`。
3. `KnowledgeRetriever.retrieve` 委托共享 `DefaultAdaptiveRetriever`，选择全文、精确、向量或混合模式，返回版本化引用与降级事实。
4. 工具把每条 `KnowledgeCitation` 转为原有 `EvidenceRecord`。来源引用仍为 `source#section:chunkIndex`，metadata 额外保存结构化事实。
5. 后续 `AgentEvidenceRegistry` 为它分配稳定 evidenceId；模型只能引用已经登记的证据。
6. 离线评测时，评测运行器把人工标注的 `RetrievalEvaluationCase` 与真实 `RetrievalResult` 组合为 `RetrievalEvaluationObservation`，调用 `KnowledgeRetrievalEvaluator` 输出汇总指标。
7. 索引阶段的 `VectorStore.add` 记录 `opspilot.knowledge.embedding.duration`；关键词、向量与全文查询继续记录上一阶段已有的 `opspilot.knowledge.retrieval.duration{source=...}`。

```mermaid
sequenceDiagram
    participant Alert as AlertProfile
    participant Tool as KnowledgeSearchTool
    participant Core as AdaptiveRetriever
    participant DB as PostgreSQL/pgvector
    participant Evidence as EvidenceBundle
    participant Eval as Offline Evaluator

    Alert->>Tool: service, ruleName, environment
    Tool->>Core: RetrievalQuery(AUTO, queryContext)
    Core->>DB: full / keyword / vector candidates
    DB-->>Core: versioned citations
    Core-->>Tool: RetrievalResult(mode, ranks, scores, degraded)
    Tool->>Evidence: compatible EvidenceRecord + metadata
    Core-->>Eval: RetrievalResult + timing observations
    Eval-->>Eval: Recall@K, MRR, nDCG, P95
```

事务与线程边界：诊断检索仍是同步读路径，工具不创建事务。`KnowledgeIndexTaskWorker` 的 `VectorStore.add` 仍在任务状态事务之外；计时包装不改变这个边界，避免外部 Embedding 变慢时占住数据库连接。

## 4. 核心知识点

### 4.1 queryContext 是业务上下文，不是公共领域字段

`RetrievalQuery` 固定模型不新增 `service`、`ruleName` 或 `environment`。OpsPilot 把它们放到 `queryContext`，让另一个项目也能复用公共检索内核而不继承运维告警模型。当前 `PublishedKnowledgeScopeResolver` 还只处理全局发布知识库；这些字段已经作为可观测、可扩展的查询事实保留，未来可以由 Scope 或字段过滤 Adapter 消费。

如果把这三个值只拼进自然语言，调用方无法准确判断“该查询对应哪个服务”；如果直接写进 `knowledge-core`，公共模块会被 OpsPilot 领域污染。

### 4.2 EvidenceBundle 兼容扩展

`EvidenceBundle.EvidenceRecord` 已有 `metadata: Map<String, String>`。本阶段复用它而不修改 record 字段，因此 Agent、证据登记和工作台不会因为 DTO 形状变化而回归。metadata 不是自由文本说明，而是保留类型语义后的字符串表示：例如 `finalScore` 与 `vectorSimilarity` 独立保存，避免把 RRF 分数误报成余弦相似度。

`degraded=true` 和 `degradationReasons` 是 AI 可靠性约束：向量不可用、上下文超预算或无结果时，诊断层获得真实缺口，不能以“检索正常”掩盖证据不足。

### 4.3 rank 为什么要进入 KnowledgeCitation

RRF 是排名融合。若最终引用只保留 `rrfScore`，诊断人员无法判断它是关键词第一、向量第二，还是两个单通道都未命中。`KnowledgeCitation` 现在同时保留可选的 `keywordRank` 与 `vectorRank`；全文引用两者为 null，这是正确的“未经过候选召回”事实。

记录新增字段会改变 canonical constructor，所以提供旧构造函数重载。既有 Adapter 可以继续构造不带 rank 的引用，新路径才传 rank，避免一次字段演进打断源代码兼容性。

### 4.4 离线指标的含义

评测器的判定事实是人工标注 `expectedCitationIds`，同时保留预期 documentId 与 section 作一致性约束。当前实现使用微平均 Recall@K、Precision@K 和引用准确率；MRR 按每个查询第一个正确引用的倒数名次取平均；nDCG 对正确引用出现得越靠前赋予越高值；P95 使用 nearest-rank 算法。

`RetrievalEvaluationObservation` 不负责执行检索。它接收已经发生的 `RetrievalResult` 和 `embedding/keyword/vector` 来源耗时，因此评测器既可用于 Testcontainers，也可用于真实环境导出的运行样本，不会把标签答案写回生产库。

### 4.5 Embedding 与向量写入耗时

Spring AI 的 `VectorStore.add` 内部先取得 Embedding 再写 pgvector，对当前抽象无法区分两段。`opspilot.knowledge.embedding.duration` 因而准确表达“Embedding + 向量写入这个外部边界”的总耗时，而不是虚构一个只有模型请求的精确时间。关键词和向量读取则继续通过 `source=keyword|vector` 的 Timer 分开观测。

## 5. 关键代码讲解

`KnowledgeSearchTool.execute` 的关键不是自己做检索，而是构造受配置约束的结构化请求：

```java
new RetrievalQuery(
    "opspilot", query,
    Map.of("service", profile.service(), "ruleName", profile.ruleName(), "environment", profile.environment()),
    Map.of(), RetrievalMode.AUTO,
    properties.topK(), properties.candidateK(), budget,
    "diagnosis-alert-" + profile.alertId()
)
```

工具仍负责捕获运行时异常并返回 `ToolResult.failure`，所以检索故障不会中断 metric/log 工具已有的证据结果。

元数据构造有意对 null 分数不写键：

```java
putIfPresent(metadata, "keywordRank", citation.keywordRank());
putIfPresent(metadata, "vectorSimilarity", citation.vectorSimilarity());
putIfPresent(metadata, "rrfScore", citation.rrfScore());
```

这使全文模式不会伪造 keyword/vector 分数，消费方可以按键是否存在判断检索路径。

评测器的关键是按引用名次判定相关性：

```java
if (isExpectedCitation(citation, evaluationCase)) {
    if (firstRelevantRank == 0) firstRelevantRank = index + 1;
    dcg += 1.0D / log2(index + 2);
}
```

不要将向量相似度当作正确性标签。相似度是召回器内部信号；正确与否必须由标注答案定义。

## 6. 设计取舍

当前选择在 `EvidenceRecord.metadata` 扩展，而不是新增一个 RAG 专用 EvidenceRecord 子类型。前者保持 Agent 证据注册与工作台的统一消费模式；成本是 metadata 需要字符串转换，类型安全在读取端较弱。真实大型系统可以新增 schema 版本或 Protobuf/Avro 事件，但当前模块化单体不应为一个证据来源引入第二套模型。

当前评测器是库，不是自动跑 30 篇文档的命令。这样先冻结指标定义和输入格式，再等待真实标注集。替代方案是立刻用 deterministic embedding 测一组虚构文档并填百分比；这会证明测试夹具，不会证明真实语义检索，项目明确禁止这样表述。

Embedding Timer 覆盖 Embedding 与向量写入整体。替代方案是把 Spring AI 的 EmbeddingModel 包一层计时 Adapter，可得到更细指标，但会增加模型配置与测试复杂度；当需要区分供应商耗时和 pgvector 写入耗时时再实施。

## 7. 高并发、可靠性与 AI 意义

本阶段没有新增并发执行器、消息主题或写事务。读取侧增加的 metadata 是少量字符串映射，不改变候选数量和检索算法。计时器有固定名称和有限标签，不使用 documentId、query 或 traceId 作为 Micrometer tag，避免高基数指标压垮监控系统。

可靠性上，索引 Worker 仍坚持“外部 Embedding 调用在事务外”。工具层保留失败状态，诊断编排可以据此把知识库证据视作缺失而不是继续假设它存在。

AI 角度最关键的变化是解释性：模型引用的知识片段现在可追到文档版本、实际检索模式和候选排名。离线评测器定义了以后调 RRF 权重、候选数或 Embedding 模型时必须对比的指标，但没有对模型或 RAG 效果作未经实测的结论。

## 8. 问题与排查过程

本阶段实际经历的测试先行过程：

1. 新增诊断工具测试后，测试报 `diagnostic tool must not fall back to search(String)`，栈定位到 `KnowledgeSearchTool.execute` 调用了旧接口。这证明测试准确覆盖了改造目标。
2. 新增 rank 字段后，一个全文模式测试构造器少传了一个 null 评分字段，编译器指出没有匹配 `KnowledgeCitation` 构造器。补齐 15 参数 canonical 形式后恢复。
3. 新增评测测试先报 `cannot find symbol KnowledgeRetrievalEvaluator` 等缺少模型错误；实现评测器后转绿。
4. Embedding 指标测试先报 Worker 构造器参数数量不匹配；注入 `KnowledgeRetrievalMetrics` 并在 `VectorStore.add` 外包裹 `recordEmbedding` 后转绿。

最可能的后续问题：

| 症状 | 诊断方式 |
| --- | --- |
| 诊断证据没有 `selectedMode` | 检查是否走到 `KnowledgeSearchTool.retrieve`，而非旧 `search` 兼容接口。 |
| `FULL_CONTEXT` 却出现 vector 分数 | 检查 metadata 的 null 过滤与 citation 构造路径。 |
| 评测 Recall 过高 | 检查是否用 deterministic embedding 或将同一 Chunk 同时当文档、章节、引用答案。 |
| Embedding Timer 偏高 | 先看 Embedding 供应商、批大小和 pgvector 写入；当前指标不能单独归因两者。 |

## 9. 测试与验证

环境：Java `21.0.10.0.10`（Dragonwell），Docker TCP `127.0.0.1:23750`，Testcontainers host override `192.168.25.129`。

测试先行的红灯：

```text
mvn -B -Dtest=DiagnosisToolTest test
```

结果：2 tests 中 1 failure，错误为旧 `search(String)` 被调用，符合预期。

工程聚焦验证：

```text
mvn -B -Dtest=KnowledgeVectorStoreIntegrationTest,KnowledgeIndexTaskWorkerTest,KnowledgeRetrievalEvaluatorTest,DiagnosisToolTest,DefaultAdaptiveRetrieverTest,RrfRankFusionTest,KnowledgeRetrieverTest test
```

结果：15 tests，0 failures，0 errors，0 skipped。包括真实 PostgreSQL/pgvector 上传、索引、发布、诊断证据映射，及 Embedding Timer 创建。

完整回归：

```text
mvn -B test
```

结果：135 tests，0 failures，0 errors，1 skipped。跳过项为既有测试配置，不由本阶段新增。

真实 RAG 评测尚未执行。工作区已有 [rag-evaluation.md](D:/CSLEARNING/opspilot-aiops/docs/rag-evaluation.md) 也明确记录：尚缺约 30 篇可提交运维文档及每篇至少一个人工标注问题。因此本报告不提供 Recall、Precision、MRR 或 P95 的真实性能数值。

## 10. 面试讲解

### 60 秒项目讲解

“我把 OpsPilot 的知识检索从一个只返回 similarity 的旧接口接进了诊断证据链。告警工具会把 service、规则名和环境组成结构化 `RetrievalQuery`，共享检索内核选择全文、精确或 RRF 混合模式。结果仍转换为原来的 EvidenceBundle，避免影响 Agent，但 metadata 里会保留文档版本、keyword/vector rank、各类分数和降级原因，所以模型引用可以审计。为了避免只看功能是否通，我又实现了一个纯 Java 离线评测器，统一计算 Recall@K、MRR、nDCG、模式比例和 P95，并把 Embedding 加向量写入的外部耗时单独计时。当前工程链路有真实 pgvector 集成测试，但没有把 deterministic embedding 的结果假装成真实语义准确率。”

### 问题与参考回答

1. **为什么不直接修改 EvidenceBundle 字段？**  既有 Agent 和工作台已经消费它，metadata 扩展能保留兼容性；未来若多来源都需要强类型检索字段，再做 schema 升级。
2. **RRF 分数能表示置信度吗？**  不能。它只表达跨候选源的最终排序分数，必须与 `vectorSimilarity`、`keywordScore` 分开保存。
3. **MRR 和 Recall@K 分别说明什么？**  Recall@K 看期望引用是否被召回；MRR 更关注第一个正确引用排得是否足够靠前。
4. **为什么 Embedding 耗时包在 VectorStore.add 外？**  Spring AI 把 Embedding 和向量写入封装在该调用里。当前记录真实外部边界总耗时，不能伪称已拆出模型耗时。
5. **怎样避免监控高基数？**  Timer 标签只用有限的 `source`，不写 query、traceId、documentId 等无限增长值。

追问：

**如何得到可写进简历的检索指标？** 准备版本化公开文档集、人工标注的期望引用和固定 Embedding 配置，用此评测器实际运行并保存原始结果；只有那时才能写具体指标。

**向量不可用时模型还会回答吗？** 工具不会隐藏故障，metadata 会带 `degraded` 和原因。上层应据此判定证据是否不足，不能把关键词单通道结果包装成完整混合召回。

可写入简历：实现诊断上下文驱动的结构化 RAG 证据映射、版本和降级可追溯性、RRF 排名元数据及可复用离线评测器，并有真实 pgvector 集成测试。不可写：RAG 准确率、P95、模型成本或真实 Embedding 延迟数值。

## 11. 掌握检查

1. 为什么 queryContext 适合容纳 `service`，而不应把它加进共享公共模型？
2. `selectedMode=FULL_CONTEXT` 时，为什么不应该出现 `vectorRank`？
3. 如果引用的 `finalScore` 很高，能否直接说模型结论高置信？为什么？
4. 移除 `VectorStore.add` 外的 Timer 后，排查索引慢会少掉什么信息？
5. 为什么没有真实问题集时不能把单元测试的 100% Recall 写入 README？

<details>
<summary>参考答案</summary>

1. 它是 OpsPilot 业务上下文，另一个项目不一定有服务与告警规则；公共内核只保留可扩展 map。
2. 全文不经过关键词/向量候选召回，写出 rank 会伪造不存在的排序过程。
3. 不行，RRF 是检索排序，不是根因正确概率；结论仍取决于指标、日志、引用和反证。
4. 会无法观察 Embedding 加向量落库这一外部边界的总耗时，只能看到任务成功或失败。
5. deterministic fixture 证明程序实现，不能代表真实文档语言、真实模型和人工相关性。

</details>

## 12. 扩展练习

1. **中等，约 2 小时：** 准备 10 篇公开 runbook 和 10 个标注问题，填充 `RetrievalEvaluationCase`，比较 `AUTO` 与 `HYBRID`。验证方式：保存输入、Embedding 配置、原始引用与汇总结果。
2. **偏难，约 3 小时：** 包装 Spring AI `EmbeddingModel`，分离模型请求耗时与 pgvector 写入耗时。验证方式：两条 Timer 都有样本，且 Worker 事务边界不变化。
3. **偏难，约半天：** 为评测结果生成 JSON/CSV 报告并加版本信息。验证方式：同一文档集和配置可重复运行、可比较不同 RRF 参数。
