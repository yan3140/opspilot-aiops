# 第二周学习总结：从可靠事件到可引用诊断证据

## 本周交付结果

第二周完成 Task 6–8，把第一周停在 Kafka 的告警事件推进成“可执行、可取证、可检索”的诊断准备链路：Kafka 消费者幂等创建诊断任务并保存首进度；Prometheus/Loki 客户端只执行受控模板并区分空证据与依赖失败；Markdown/PDF 被解析、切块、向量化并从 pgvector 返回可追溯引用。

当前还没有 AI 诊断结论。任务通常停在 `PENDING`，Task 7/8 的服务也还没有被统一编排调用。第三周 Task 9 才会推进状态、并行收集实际证据、调用模型并落结构化结果。

## Task 6–8 端到端数据流

```mermaid
flowchart LR
    K["Kafka alert.accepted.v1"] --> C["Task 6<br/>幂等消费"]
    C --> T[("diagnosis_task PENDING")]
    C --> P[("progress_event #1")]
    T --> O["Task 9 Orchestrator<br/>下一阶段"]
    O --> M["Task 7<br/>Prometheus 白名单查询"]
    O --> L["Task 7<br/>Loki 白名单查询"]
    O --> R["Task 8<br/>VectorStore Top5 / 0.72"]
    KD["Markdown / PDF"] --> I["Task 8<br/>SHA去重/解析/700+100切块"]
    I --> DOC[("knowledge_document")]
    I --> CHUNK[("knowledge_chunk + HNSW")]
    CHUNK --> R
    M --> E["实际指标证据"]
    L --> E
    R --> Q["带来源的知识引用"]
    E --> O
    Q --> O
```

因果关系如下：

1. Task 6 先把至少一次 Kafka 投递收敛为唯一任务。没有 eventId 幂等，后续同一告警可能重复查询观测系统、重复消耗 Embedding/模型额度。
2. 显式状态机定义 `PENDING -> COLLECTING_EVIDENCE -> RETRIEVING_KNOWLEDGE -> REASONING -> SUCCEEDED`，但 Task 6 只创建 PENDING，避免在 Kafka 事务内做慢网络调用。
3. Task 7 让证据查询只能来自模板注册表，并限制维度、30 分钟窗口、3 秒单请求读取和每来源 50 条。它确保模型未来收到的是实际指标/日志，而不是任意查询生成的不可控数据。
4. Task 8 补充团队经验知识。完整文档负责去重与审计，向量块负责语义检索，metadata 负责引用。Top 5/0.72 和空列表语义阻止弱相关内容被包装成事实。
5. 三个 Task 都故意保持小接口，Task 9 才拥有跨依赖整体 deadline、重试/熔断、状态推进和降级结果的完整视角。

## 本周掌握的技术能力

### Java 与 Spring

- 用 record 表达不可变事件、证据、引用和导入结果。
- 用显式状态机而非任意 setter 保护生命周期。
- 后台模块继续遵守 MVC 分层：service 只放接口，service/impl 放 Kafka、HTTP、VectorStore 具体实现；无 HTTP 能力的模块省略 controller。
- 理解 Spring 条件装配：组件扫描类上的 `@ConditionalOnBean` 可能受注册时序影响，本周改为一致的 property 条件，让 AI 能力按配置激活。
- 区分短数据库事务与慢网络调用；Task 8 只有在共享 PostgreSQL 的 PgVectorStore 下才把两种写入放在一个本地事务。

### 数据与向量检索

- `source_event_id/alert_id` 唯一约束保护幂等诊断任务。
- Flyway V2 把 `knowledge_chunk` 对齐 Spring AI 的 UUID/content/metadata/embedding 契约。
- JSONB metadata 通过 generated columns 恢复外键和唯一约束，兼顾通用 VectorStore 与关系完整性。
- 理解 Embedding、余弦距离、1536 维向量和 HNSW 的用途与限制。
- SHA-256 去重、稳定 chunk UUID、标题感知 700/100 分块共同建立可重复知识索引。

### 消息与可靠性

- Kafka record ack 在数据库事务成功后发生，但不是 XA；数据库提交后 offset 提交前崩溃仍会重放。
- schema 错误直接 DLT，可恢复错误按 1/2/4 秒重试；DLT 是隔离与审计，不是自动修复。
- task 与首进度同事务，避免 SSE 时间线孤儿或缺失。
- 本周认识到不同层不能各自盲目重试：Task 7 一次调用准确报错，Task 9 才统一预算，否则会产生重试乘法。

### AI 与证据控制

- AI 不直接提交 PromQL/LogQL；调用方只能提供 service/environment/traceId/time range。
- HTTP 成功空结果与依赖失败严格区分，防止“观测系统不可用”被解释为“没有异常”。
- 知识检索返回内容、来源、章节、序号和相似度，无匹配不补写经验。
- 确定性测试 Embedding 只验证协议和落表，不等同真实语义能力；不能把集成测试通过写成 RAG 准确率。

### 可观测性与测试

- WireMock 验证真实 query_range URL、参数、状态、超时和 JSON 契约。
- Testcontainers 验证 Kafka/DLT、真实 PostgreSQL 事务、Flyway V2、Redis 与 PgVectorStore。
- Task 8 最终全量回归为 63 个测试，0 失败、0 错误、0 跳过。
- 仍缺业务 metrics、trace、DLT/lag/检索命中仪表盘；这些属于 Task 13。

## 本周最重要的设计认识

第一，可靠诊断不是“Kafka 收到消息就完成”。Task 6 必须把传输层重放收敛为唯一业务任务，并把状态、进度和异常恢复语义固化。

第二，证据为空和证据不可用是不同事实。Task 7/8 都返回空集合表示成功但没有匹配；超时、损坏响应和配置错误必须显式失败。只有这样 Task 9 才能诚实降级。

第三，RAG 的价值不只是向量相似度，而是引用链。没有 documentId/source/section/chunkIndex，模型即使引用了真实文字，用户也无法复核。

第四，解耦需要说明适用边界。业务依赖 VectorStore 接口是代码解耦；但当前原子性仍依赖 PgVectorStore 和 MyBatis-Plus 共用 PostgreSQL DataSource/事务。换外部向量库时必须重新设计一致性，不能假设接口抽象自动解决分布式事务。

第五，真实集成测试能发现 mock 看不到的问题。本周发现了 Controller 条件装配时序、旧表 ID/metadata 不兼容、PgVectorStore SQL 契约和 Tika 对伪造 PDF 的宽松识别。

## 仍然薄弱或未经验证的知识点

- Task 6 只创建 PENDING；状态机后续迁移、证据落库和诊断结果仍未编排。
- Kafka 阻塞式 1/2/4 秒重试会暂停故障分区，没有 retry topic、DLT 告警和安全重放工具。
- Prometheus/Loki 模板尚未与 Task 12 demo 指标、标签和真实日志联调；顺序查询可能超过整体预算。
- Evidence 客户端没有业务 metrics/tracing，也没有整体 deadline、熔断和受限并行。
- 真实 OpenAI Embedding 未调用，中文 Recall@5、0.72 阈值和分块参数均未评测。
- 同一内容并发首次上传由唯一索引防重复，但其中一个请求可能收到冲突；还没有友好收敛。
- 扫描 PDF OCR、复杂版面、恶意文件、并发内存、向量规模和 HNSW 参数未验证。
- 没有 k6 压测，因此消费、证据采集、导入和检索的吞吐/P95/P99 均不可写入简历。

## 综合故障推演

场景：同一 `alert.accepted.v1` 因 offset 提交窗口重放两次；任务创建成功。Task 9 开始诊断时 Prometheus 返回 429，Loki 返回正常但无日志，知识库检索因为 Embedding API 超时失败。

参考分析：

1. Task 6 按 eventId 查重，数据库仍只有一个 diagnosis_task 和一条 `DIAGNOSIS_CREATED`；不能创建第二个任务。
2. Prometheus 429 是依赖失败，不是空指标。Task 7 抛带来源/状态码的 `EvidenceCollectionException`。
3. Loki 正常空列表表示查询成功但没有匹配日志，这项事实可被记录，但不能反推“服务无异常”。
4. Embedding 超时意味着知识证据不可用，不应返回空列表冒充“无相似文档”；VectorStore 异常应上抛。
5. Task 9 要在整体 8 秒预算内决定有限重试/熔断，并根据已有证据进入 DEGRADED，而不是编造根因或无限等待。
6. 降级结果应明确写出：Prometheus 因 429 缺失、Loki 查询成功无命中、知识检索超时；只陈述可由其他证据支持的内容。
7. 监控层最终应观察 consumer 重放、429 次数、Embedding timeout、诊断降级率和总耗时；当前这些业务指标尚待 Task 13。

## 下一周学习重点

第三周从 Task 9 开始，把现有独立能力组成首个 AI 诊断闭环：

1. 用 `DiagnosisOrchestrator` 推进状态并设置整体 deadline。
2. 受限并行调用 Prometheus/Loki，随后检索知识；保存实际证据。
3. 对模型调用配置 bulkhead、retry、circuit breaker 和 TimeLimiter，避免故障放大。
4. 构造证据约束 prompt，校验结构化输出和引用，证据不足时生成明确 DEGRADED 结果。
5. Task 10 建立 SSE 序号、断线续传和反馈幂等；Task 11 再做可演示工作台。

继续遵守每个 Task 的 RED→GREEN→REFACTOR、完整回归、学习报告、本地提交和强制暂停点。
