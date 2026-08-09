# Task 08 补充阶段：自适应混合检索

> 完成日期：2026-08-06
> 范围：知识库共享内核接入的第五阶段。此前的文档上传、版本、异步索引和 PostgreSQL 关键词检索保持不变；本阶段让它们成为一个可路由、可降级、可解释的检索入口。

## 1. 阶段目标

单一向量检索无法覆盖 OpsPilot 的两类真实查询：短 runbook 需要完整上下文，而 `HIKARI_POOL_TIMEOUT`、`spring.datasource.url`、IP:端口等稳定标识符需要精确匹配。另一方面，关键词分数与向量余弦相似度没有共同量纲，不能直接相加。

本阶段的目标是在不把 Spring AI、pgvector 或 SQL 泄漏到共享 `knowledge-core` 的前提下，交付四种检索模式：

1. `FULL_CONTEXT`：作用域内的当前发布文档能放进上下文预算时，返回全部有效 Chunk。
2. `EXACT`：发现稳定错误码、配置键、地址等信号时，优先走 PostgreSQL 关键词检索。
3. `HYBRID`：分别取关键词和向量候选，再由公共内核使用 RRF（Reciprocal Rank Fusion）融合。
4. `AUTO`：由公共内核按“精确信号 -> 全文预算 -> 混合检索”的顺序选择模式。

它位于“文档已索引”与“诊断工具组织证据”之间。输入是结构化 `RetrievalQuery` 和解析后的知识库 scope；输出是包含选中模式、降级原因、引用及各类排名/分数的 `RetrievalResult`。它依赖前三个阶段已完成的版本发布指针、`READY/PARTIAL_READY` 状态、`knowledge_chunk` 表、pgvector 和关键词索引。

本阶段不修改 `KnowledgeSearchTool` 为诊断上下文构造 `RetrievalQuery.queryContext`，也不增加 HTTP 搜索接口；这两项放在下一阶段完成，避免把诊断证据映射、API 契约和检索内核改造混为一次变更。

## 2. 完成内容

关键新增或修改如下：

| 文件 | 作用 |
| --- | --- |
| `src/main/java/com/opspilot/knowledge/config/KnowledgeRetrievalProperties.java` | 将 topK、候选数、Token 预算、RRF 常数、权重、同文档上限外置到配置。 |
| `src/main/java/com/opspilot/knowledge/config/KnowledgeRetrievalConfiguration.java` | 仅在 pgvector 启用时组装共享内核的 `DefaultAdaptiveRetriever`。 |
| `src/main/java/com/opspilot/knowledge/support/PostgresFullContextSource.java` | 只读取当前发布版本且状态为 `READY/PARTIAL_READY` 的 Chunk。 |
| `src/main/java/com/opspilot/knowledge/support/OpsPilotTokenCounter.java` | 为全文路由提供不依赖具体模型的保守 Token 估算。 |
| `src/main/java/com/opspilot/knowledge/support/OpsPilotExactSignalExtractor.java` | 提取错误码、配置键、IP/端口三类稳定运维信号。 |
| `src/main/java/com/opspilot/knowledge/support/KnowledgeRetrievalMetrics.java` | 按 `source=full_context|keyword|vector` 分别记录候选来源耗时。 |
| `src/main/java/com/opspilot/knowledge/support/PgVectorRetriever.java` | 保留 `VectorStore` Adapter，同时记录向量候选耗时。 |
| `src/main/java/com/opspilot/knowledge/support/PostgresKeywordRetriever.java` | 保留 pg_trgm Adapter，同时记录关键词候选耗时。 |
| `src/main/java/com/opspilot/knowledge/service/KnowledgeRetriever.java` | 在保留旧 `search(String)` 契约的基础上增加默认的结构化 `retrieve(RetrievalQuery)` 扩展点。 |
| `src/main/java/com/opspilot/knowledge/service/impl/KnowledgeRetrieverImpl.java` | 将 OpsPilot 配置映射为 `RetrievalQuery`，委托共享内核，并兼容旧引用 DTO。 |
| `src/test/java/com/opspilot/knowledge/KnowledgeVectorStoreIntegrationTest.java` | 使用真实 PostgreSQL/pgvector 验证显式向量、全文和 RRF 混合检索。 |

`src/main/resources/application.yml` 的默认策略为 `top-k=5`、`candidate-k=10`、8,192 Token 输入预算、1,024 Token 预留输出、512 Token 安全余量、RRF 常数 60，以及每篇文档最多两个 Chunk。它们是可调运行参数，不再散落为 `KnowledgeRetrieverImpl` 的硬编码常量。

旧 `KnowledgeCitation.score` 继续优先表达向量相似度；关键词/混合场景没有向量相似度时才回退为关键词分数或最终分数。真正的 `vectorSimilarity`、`keywordScore`、`rrfScore`、`finalScore` 存在共享结果中，下一阶段会映射为诊断证据元数据，防止旧字段在不同模式下产生歧义。

## 3. 执行流程

一次结构化检索的真实执行路径如下。

1. `KnowledgeRetrieverImpl.retrieve` 接收 `RetrievalQuery`，不自己决定 SQL 或向量调用。
2. `DefaultAdaptiveRetriever` 通过 `KnowledgeScopeResolver` 得到本次允许读取的文档 ID 集合，所有 Adapter 都再次使用这个 scope 过滤。
3. `OpsPilotExactSignalExtractor` 检查查询中是否存在错误码、配置键或地址。若存在且请求为 `AUTO`，选择 `EXACT`。
4. 若没有精确信号，`PostgresFullContextSource` 查询当前版本的有效 Chunk。`OpsPilotTokenCounter` 计算总 Token；能满足 `ContextBudget` 时，`AUTO` 选择 `FULL_CONTEXT`。
5. 超出全文预算时，关键词 Adapter 在 pg_trgm 索引中取得候选，向量 Adapter 经 Spring AI `VectorStore` 从 pgvector 取得候选。
6. 公共 `RrfRankFusion` 使用各自从 1 开始的 rank 计算加权 RRF，合并相同 Chunk，限制同文档 Chunk 数，再截断为最终 topK。
7. 一个来源失败时，内核返回尚可用来源的结果，并填写 `degraded=true` 与例如 `VECTOR_UNAVAILABLE` 的降级原因；它不会捏造缺失证据。
8. `KnowledgeRetrievalMetrics` 在每次来源调用外侧记录计时，Prometheus 暴露为 Timer 指标并按 `source` 标签区分。

```mermaid
flowchart TD
    Q["RetrievalQuery"] --> S["Scope Resolver"]
    S --> E["Exact Signal Extractor"]
    E -->|"命中稳定标识"| K["PostgreSQL Keyword Adapter"]
    E -->|"无精确信号"| F["Full Context Source"]
    F --> B["Token Counter + ContextBudget"]
    B -->|"预算内"| C["FULL_CONTEXT citations"]
    B -->|"超预算"| K
    B -->|"超预算"| V["Spring AI / pgvector Adapter"]
    K --> R["RRF Rank Fusion"]
    V --> R
    R --> D["去重 + 同文档上限 + topK"]
    D --> O["RetrievalResult"]
```

事务和线程边界：本阶段的检索是同步只读路径，不新开数据库事务，也不跨线程调度。向量调用由 Spring AI `VectorStore` 在当前请求线程执行；它和 SQL 都可能失败，因此共享内核在候选源边界捕获异常并做有限降级。异步 Embedding、重试与版本发布仍属于前一阶段的索引任务链路。

## 4. 核心知识点

### 4.1 结构化 RetrievalQuery

直觉上，字符串不足以说明“这次查的是哪个服务、能拿多少上下文、用户要求哪种模式”。精确定义上，`RetrievalQuery` 是共享内核的输入值对象，包含知识库 ID、查询、上下文属性、过滤条件、请求模式、候选与最终数量、Token 预算和 traceId。

项目实现位置在 `KnowledgeRetrieverImpl` 与 `knowledge-core` 的 `RetrievalQuery`。OpsPilot Adapter 负责赋值，公共内核只依据通用字段决策。若继续只传字符串，诊断层只能把 service、ruleName、environment 拼进自然语言，既难过滤，也难解释为什么走了某条检索路径。

### 4.2 全文上下文与 Token 预算

全文模式不是“把数据库正文拼成大字符串”，而是带着 `documentId`、`documentVersionId`、标题、章节和来源的 Chunk 列表，因此模型结论仍可回溯到文档位置。`PostgresFullContextSource` 通过 `knowledge_document.current_version_id` 关联，避免历史版本混入。

`OpsPilotTokenCounter` 对 CJK 字符按 1 个 Token、其他非空白字符每四个按 1 个 Token 估计。它不是供应商 tokenizer，也不用于计费；它的用途只是宁可保守地放弃全文，也不让诊断提示词挤掉输出预算。换成具体模型 tokenizer 会更精确，但会把公共路由绑定到模型；当前一个月项目优先使用无模型依赖的估算器。

### 4.3 精确信号优先

`OpsPilotExactSignalExtractor` 使用正则识别 `HIKARI_POOL_TIMEOUT`、`spring.datasource.url`、`10.0.0.1:5432`。这些字符串的字面含义比语义相似更重要，向量检索可能把“连接池超时”扩展成相近概念，却漏掉包含同一错误码的 runbook。

提取器只输出 `ExactSignal` 与公共 `ExactMatchType`，不直接决定加分或 SQL 排序。排序语义仍在共享内核 `DefaultAdaptiveRetriever` 和 `RrfRankFusion.Config` 中，保证另一个项目接入时不会因 Adapter 私自加权而得到不同结果。

### 4.4 RRF，而不是相加原始分数

RRF 的核心公式为：

```text
score(d) = keywordWeight / (k + keywordRank(d))
         + vectorWeight  / (k + vectorRank(d))
```

其中 `k` 为 `rrfRankConstant`，本项目默认 60。关键词 `similarity` 和向量 cosine similarity 的数值并不具有相同统计含义，直接相加会把某个 Adapter 的实现细节误当业务偏好。RRF 只关心各通道的相对排序，并将两条通道都命中的 Chunk 自然提到前面。

`RrfRankFusionTest` 证明没有相加原始分数、相同 Chunk 会合并、同一文档的候选不会占满结果。大型生产系统还可以离线学习权重或引入 cross-encoder reranker；当前不引入额外模型，以保持可解释性、延迟和实现规模可控。

### 4.5 候选源可观测性与降级

`KnowledgeRetrievalMetrics` 用 Micrometer `Timer` 记录 `opspilot.knowledge.retrieval.duration`，标签 `source` 分别为 `full_context`、`keyword`、`vector`。融合后的总耗时不能告诉我们“慢的是 pgvector 还是 SQL”，拆开后才能为容量和超时策略提供证据。

候选源异常时，`DefaultAdaptiveRetriever` 不将成功通道的结果丢弃。例如向量失败、关键词成功时选中模式降为 `KEYWORD` 并给出 `VECTOR_UNAVAILABLE`。这是一种有限降级，不等于查询正确性保证：调用方仍必须把降级状态传入诊断证据与最终结论。

## 5. 关键代码讲解

`KnowledgeRetrievalConfiguration` 是装配边界：

```java
@Configuration
@ConditionalOnProperty(name = "spring.ai.vectorstore.type", havingValue = "pgvector")
class KnowledgeRetrievalConfiguration {
    @Bean
    AdaptiveRetriever knowledgeAdaptiveRetriever(...) {
        return new DefaultAdaptiveRetriever(..., new RrfRankFusion.Config(...));
    }
}
```

条件注解很重要。Web 层的轻量测试不会提供 pgvector 的 `VectorStore`、关键词 Adapter 或完整上下文 Adapter；若无条件创建 Bean，会让与知识库无关的上下文启动失败。该条件同时表达运行事实：没有 pgvector 配置时，当前知识库检索功能未启用。

`PostgresFullContextSource` 的查询包含两个不可破坏的约束：

```sql
JOIN knowledge_document document
  ON document.id = chunk.document_id
 AND document.current_version_id = chunk.document_version_id
...
WHERE chunk.document_id::text IN (:documentIds)
  AND version.status IN ('READY', 'PARTIAL_READY')
```

前者排除旧版本，后者只允许发布成功或关键词可用的部分就绪版本。这里不能只按 `document_id` 读取，否则重建索引中的历史 Chunk 有机会成为诊断证据。

为了不破坏已存在的 `KnowledgeSearchTool` 调用，本阶段没有把原接口改成第二个抽象方法：

```java
default RetrievalResult retrieve(RetrievalQuery query) {
    throw new UnsupportedOperationException(...);
}
List<KnowledgeCitation> search(String query);
```

这是一个刻意的兼容策略。项目的 `DiagnosisToolTest` 以 lambda 实现 `KnowledgeRetriever`；若 `retrieve` 是抽象方法，接口不再是函数式接口，既有调用立即编译失败。实际实现类覆写 `retrieve`，新链路得到完整结果；旧调用仍经 `search` 获得不可变的引用列表。

## 6. 设计取舍

当前选择“共享纯 Java 决策 + OpsPilot Adapter”的原因是：RRF、全文预算和降级语义需要跨项目一致，而 PostgreSQL 表结构、Spring AI Document metadata、诊断服务范围等属于 OpsPilot 事实。把 SQL 放到公共模块会使另一个项目无法复用；把 RRF 放到 Adapter 又会使行为分叉。

合理替代方案是直接在 Elasticsearch/OpenSearch 中使用 `hybrid` 查询和内置融合。它能提供更成熟的全文检索、过滤和高并发扩展，但会新增存储、同步链路和运维成本；当前 PostgreSQL + pg_trgm + pgvector 已经与既有数据和教学目标匹配。

另一种替代是始终混合检索，不使用全文模式。它在大知识库中简单统一，却会让一个短 runbook 失去完整步骤顺序和边界条件，并增加两次检索调用。当前 `AUTO` 优先全文是基于“范围受控且预算充足”这一明确前提，而不是无条件把全部文档放给模型。

限制：Token 估算不是模型真 tokenizer；关键词 SQL 当前不是 `tsvector` 分词搜索；候选源没有独立 timeout/circuit breaker；诊断工具尚未把完整评分和降级元数据呈现给用户。这些是下一阶段或后续可靠性阶段的工作，不应被表述为已经完成。

## 7. 高并发、可靠性与 AI 意义

本阶段不增加写路径，因此不涉及事务 Outbox、幂等消费或消息削峰。检索读路径的主要并发风险是候选源分别变慢或不可用：pgvector 查询、关键词 SQL 和未来的远程向量服务都可能构成尾延迟。当前用独立 Timer 建立观测基础，用 `RetrievalResult.degraded` 保留故障事实；尚未实测并发吞吐、p95/p99 或熔断阈值。

AI 质量上，全文模式降低短文档被切块截断的风险；精确模式降低关键错误码被语义泛化的风险；RRF 避免将不兼容的分数当成可信概率。无论哪种模式，引用仍包含版本和章节信息，这是诊断结论可审计的前提。若没有结果或发生降级，模型侧应明确证据不足而非扩写猜测。

## 8. 问题与排查过程

本阶段实际遇到三件问题：

1. 第一次 Maven 执行使用了非 Java 21 的终端 JDK，编译器报 `错误: 不支持发行版本 21`。通过固定 `JAVA_HOME=C:\Users\Ellen\.jdks\dragonwell-21.0.10` 后恢复。
2. 最初将 `KnowledgeRetriever.retrieve` 设计为抽象方法，`DiagnosisToolTest` 的 lambda 编译失败，因为接口拥有两个抽象方法。将新增方法改为默认方法后，保留函数式接口兼容性，同时具体实现覆写结构化检索。
3. 既有集成测试调用旧 `search` 并断言向量相似度 `>= 0.72`。接入 `AUTO` 后，短文档按设计选择 `FULL_CONTEXT`，旧断言不再描述真实契约。测试改为显式请求 `VECTOR` 验证向量阈值，另加 `FULL_CONTEXT` 与 `HYBRID` 用例验证新行为。

最可能的后续故障与诊断方法：

| 症状 | 优先检查 |
| --- | --- |
| 结果出现旧版本文档 | 检查 `current_version_id` 连接条件、版本状态与向量 metadata。 |
| AUTO 总是走混合而不走全文 | 检查 scope 是否过大、`ContextBudget` 配置和 Token 估算结果。 |
| 混合结果排序异常 | 查看 keyword/vector rank、RRF 常数、权重和每文档上限，不要比较原始分数。 |

## 9. 测试与验证

测试使用 Java `21.0.10.0.10`（Dragonwell）及经 Docker TCP 转发访问的 Linux Docker。关键命令如下：

```text
JAVA_HOME=C:\Users\Ellen\.jdks\dragonwell-21.0.10
DOCKER_HOST=tcp://127.0.0.1:23750
TESTCONTAINERS_HOST_OVERRIDE=192.168.25.129
D:\apache-maven-3.8.9\bin\mvn.cmd -B \
  -Dtest=KnowledgeRetrieverTest,DefaultAdaptiveRetrieverTest,RrfRankFusionTest,PgVectorRetrieverTest,OpsPilotTokenCounterTest,OpsPilotExactSignalExtractorTest,DiagnosisToolTest,KnowledgeVectorStoreIntegrationTest test
```

结果：16 tests run，0 failures，0 errors，0 skipped。其中特别覆盖：RRF 不混加异构分数、向量失败降级到关键词、错误码/配置键/地址识别、Token 预算、旧接口兼容，以及真实 PostgreSQL/pgvector 中的 `VECTOR`、`FULL_CONTEXT`、`HYBRID` 三种模式。

完整回归：

```text
D:\apache-maven-3.8.9\bin\mvn.cmd -B test
```

结果：132 tests run，0 failures，0 errors，1 skipped。跳过项是既有测试配置，不由本阶段新增。完整回归证明条件化装配没有破坏无 pgvector 的 Web 测试上下文，也没有破坏告警、诊断、工作台等模块。

尚未验证的风险：没有性能基准、没有针对大文档集合的 SQL `EXPLAIN ANALYZE`、没有在真实 Embedding 供应商故障下测量端到端降级耗时，且 Timer 指标尚未在 Grafana 面板中验证。

## 10. 面试讲解

### 60 秒项目讲解

“OpsPilot 的知识库不是普通聊天 RAG，而是诊断证据源。我们把跨项目一致的自适应决策放进纯 Java 的 `knowledge-core`，让 OpsPilot 只实现 PostgreSQL、pgvector 和 Spring AI Adapter。查询先识别错误码、配置键等精确信号；没有精确信号时，如果当前发布 runbook 的全部 Chunk 能放进 Token 预算就走全文，超预算才并行取得关键词和向量候选。两类原始分数不能直接相加，所以用可配置的 RRF 根据名次融合，并限制同文档返回数量。检索来源独立记录 Micrometer 耗时，某一路不可用时返回带降级原因的证据而不是伪造结果。旧的知识库接口仍兼容，下一步再把结构化结果映射进诊断证据。”

### 问题与参考回答

1. **为什么不能把关键词分数和 cosine similarity 直接相加？**  它们的计算方法和范围语义不同，数值大小不代表同等相关性。RRF 只比较每个通道内的排名，因此更稳定，也可通过权重表达业务偏好。
2. **全文模式怎么避免历史版本泄漏？**  `PostgresFullContextSource` 用文档的 `current_version_id` 与 Chunk 的 version ID 做连接，并限制版本为 `READY/PARTIAL_READY`，不是只按文档 ID 查询。
3. **为什么 Token Counter 不直接调用模型 tokenizer？**  这里的目标是路由而非计费。通用保守估算避免共享模块绑定具体模型；若模型固定且上下文非常紧张，可由 OpsPilot 更换为供应商 tokenizer Adapter。
4. **向量库不可用时结果还能信吗？**  只能说关键词证据可用，不能声称完整检索成功。结果会标记 `degraded=true` 和 `VECTOR_UNAVAILABLE`，诊断编排需据此降低结论可信度。
5. **怎样定位检索慢？**  先看 `opspilot.knowledge.retrieval.duration` 的 `source` 标签，区分全文 SQL、关键词 SQL、向量通道，再结合数据库慢查询和 pgvector 索引检查，而非只看一个总耗时。

### 追问思路

**追问：RRF 常数 60 如何确定？**  当前是业界常见保守起点，不声称已调优。应使用固定标注集比较不同常数、权重和 candidateK 的 Recall@K、MRR 与人工判定质量后再调整。

**追问：大规模生产怎么扩展？**  PostgreSQL 适用于当前模块化单体和中等规模。高写入或更复杂文本检索可以拆出专用搜索集群，但要设计版本同步、幂等写入、延迟监控和回滚，不能只迁移查询语句。

简历可写：实现了带版本过滤、全文预算、精确检索、RRF 融合和降级标记的知识库检索链路，并通过真实 Testcontainers PostgreSQL/pgvector 集成测试验证。暂时不能写：QPS、p95、召回率、准确率等数字，因为本阶段未实测。

## 11. 掌握检查

1. 为什么 `FULL_CONTEXT` 返回的 Chunk 仍必须携带文档和版本引用？
2. `AUTO` 查询含有 `HIKARI_POOL_TIMEOUT` 时，为什么不优先做全文预算判断？
3. 若向量候选第一名与关键词候选第一名是同一个 Chunk，RRF 为什么会提高它的排序？
4. 移除 `current_version_id` 连接条件后，故障诊断最危险的错误是什么？
5. 为什么新增 `retrieve` 被设计为接口默认方法？

<details>
<summary>参考答案</summary>

1. 否则模型可见内容无法回溯，全文模式会破坏证据链可审计性。
2. 错误码是高价值稳定标识，精确检索能防止语义相近但不包含该错误码的文档覆盖真正 runbook。
3. 它同时获得 keyword 和 vector 两项倒数排名分，表明两个独立通道都认为它相关。
4. 已撤销或正在重建的历史版本可能作为当前操作建议，被模型引用。
5. 既有诊断测试以 lambda 实现单抽象方法接口；默认方法增加能力但不破坏这个编译期契约。

</details>

## 12. 扩展练习

1. **中等，约 1 小时：** 为 `KnowledgeRetrievalMetrics` 加 `SimpleMeterRegistry` 单测，验证三个来源都产生独立计时。验证方式：查询对应 `source` 的 Timer count 为 1。
2. **中等，约 2 小时：** 建一个 20 条带人工相关性标记的 runbook 集，比较 `keywordWeight`、`vectorWeight`、RRF 常数 20/60/100 的 Recall@5 与 MRR。验证方式：输出可复现 CSV，不直接改默认配置。
3. **偏难，约 3 小时：** 为关键词 SQL 增加 `EXPLAIN ANALYZE` 基准脚本并记录不同文档规模的查询计划。验证方式：确认索引路径与候选数增加时的延迟变化；该练习不能绕过版本发布过滤。

## 13. 重点优化补充：诊断上下文多查询与二次融合

### 13.1 为什么要补这一层

原诊断工具只用 `service + ruleName + environment` 发出一次知识检索。Prometheus 和 Loki 已经先于 RAG 完成取证，但这些运行时症状没有参与检索，因此“连接池等待、下游超时、错误码”等更有区分度的词无法帮助召回。

本次优化没有把观测数据写入知识库，也没有改文档切块或 Embedding。`DiagnosisAgentGraphWorkflow` 只在执行 `knowledge.search` 时，把已经完成的指标和日志 `ToolResult` 放入 `ToolInput.priorResults`；`KnowledgeQueryPlanner` 再确定性地产生最多四类查询：

1. `ALERT`：服务、规则、环境，使用 `AUTO`。
2. `METRIC`：服务和限长的指标症状，使用 `HYBRID`。
3. `LOG`：服务和限长的日志症状，使用 `HYBRID`。
4. `COMPOSITE`：告警、指标、日志的复合表达，使用 `HYBRID`。

每类观测最多取三条证据，指标/日志查询最多 320 字符，复合查询最多 640 字符；相同查询文本会去重。这样查询数量和文本大小不会随日志量无限增长，也没有增加一次模型改写调用。

### 13.2 二次 RRF 与可靠性

每条查询内部仍由知识检索内核融合关键词和向量候选。`KnowledgeSearchTool` 在外层再按查询类型做一次加权 RRF：

```text
multiQueryScore(chunk) += queryWeight / (rrfRankConstant + rank)
```

聚合键是 `chunkId`。同一个 chunk 被告警、指标和复合查询共同命中时只保留一条证据，但获得三路倒数排名分；最后统一执行 `topK` 和单文档 chunk 上限。引用元数据新增 `queryTypes`、`matchedQueryCount`、`multiQueryRrfScore`、`requestedModes`、`selectedModes` 和 `failedQueryTypes`，原有文档 ID、版本 ID、chunk ID、来源和内层分数继续保留。

单个查询抛出异常时只记录该通道失败，其他检索结果继续进入融合并标记 `degraded=true`；只有所有查询都失败时，知识工具才返回 `FAILED`，错误信息会列出失败查询类型。

### 13.3 TDD 与实际验证

本次实际经历了三轮 RED/GREEN：

1. 新测试先因 `ToolInput` 不支持前序结果而编译失败，随后实现上下文传递和四类查询规划。
2. 融合测试最初得到 `single, shared, shared`，证明存在重复且未提升多路命中；实现二次 RRF 后变为 `shared, single`。
3. 单路异常测试最初使整个工具返回 `FAILED`；实现通道级隔离后，已有引用被保留并记录 `failedQueryTypes=LOG`。

定向回归命令：

```text
JAVA_HOME=C:\Users\Ellen\.jdks\dragonwell-21.0.10
D:\apache-maven-3.8.9\bin\mvn.cmd -B -Dtest=DiagnosisToolTest,DiagnosisOrchestratorTest,ToolPlanFactoryTest,DiagnosisToolRegistryTest,AgentEvidenceRegistryTest,AgentEvidenceQualityEvaluatorTest,DefaultAdaptiveRetrieverTest,RrfRankFusionTest,RetrievalQueryTest,KnowledgeRetrieverTest,KnowledgeRetrievalEvaluatorTest test
```

结果：23 tests run，0 failures，0 errors，0 skipped。

真实 PostgreSQL/pgvector 验证使用当前已导入知识文档，覆盖两种输入。简短告警只执行 `ALERT` 查询，返回 4 条引用，总耗时约 `2811ms`；复杂告警加入模拟的 checkout 指标/日志症状后，四类查询全部执行，`ALERT=AUTO`，其余为 `HYBRID`，仍按最终 `topK` 返回 4 条去重引用。复杂场景排名前两条分别被三路查询共同命中，`multiQueryRrfScore` 约为 `0.05246` 和 `0.05188`，单路命中引用约为 `0.01587`，说明交叉支持确实影响最终排序。四路检索总耗时约 `3286ms`。随后对简短场景真实调用 Agent，模型产出 3 个根因和 6 个动作；因指标/日志缺失而按证据质量降级，置信度为 `0.211`。这些都是单次功能验证结果，不是并发性能或准确率结论。

同一次环境检查还发现两个不属于本次 RAG 改动的既有前置问题：默认 Prometheus/Loki 地址指向 `localhost`；改为 VM 地址后客户端调用成功，但告警时间窗口内没有观测样本，因此四路验证使用了明确标记的模拟症状。Kafka 生产、消费和 lag 均正常，但生产 consumer 当前只创建 `PENDING` 诊断任务，没有生产组件调用 `DiagnosisOrchestrator.diagnose`；本次没有越界修改该启动链路。

### 13.4 面试表达边界

可以表述为：“我把单查询 RAG 改造成告警、指标、日志分开检索加复合检索，并用第二层加权 RRF 按 chunk 去重融合；单通道失败可降级，引用会记录命中查询和版本来源。真实 pgvector 功能验证中，多路命中 chunk 的融合分高于单路命中。”

不能把本次 `3286ms` 写成 p95/p99，也不能声称召回率或准确率提升；这些必须使用固定标注集和多轮并发压测后再下结论。
