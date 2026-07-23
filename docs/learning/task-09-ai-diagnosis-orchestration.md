# Task 09 学习报告：证据约束的 AI 诊断编排

## 5.1 阶段目标

本阶段解决的问题是：系统接到告警并完成诊断任务创建后，如何把告警、指标、日志和知识库证据组织成一份可解释、可追溯、不会乱编的 AI 诊断报告。

它位于完整链路的中后段：

1. Task 4 接收 AlertManager Webhook。
2. Task 5 通过 Outbox 把“告警已接收事件”可靠投递到 Kafka。
3. Task 6 消费事件并创建 `diagnosis_task`。
4. Task 7 提供 Prometheus / Loki 受控查询。
5. Task 8 提供 RAG 知识库检索。
6. Task 9 编排证据、调用模型、校验输出并落库诊断结果。

输入是 `DiagnosisTaskEntity` 与 `AlertEntity`，输出是 `AgentDiagnosisOutput`，同时会写入 `diagnosis_evidence` 和 `diagnosis_result`。

## 5.2 完成内容

关键新增内容：

- 模型接入配置：`AgentModelProperties`、`AgentChatClientConfiguration`。
- Spring AI 模型适配：`WenwenResponsesChatModel` 将中转站 Responses API 包装为 Spring AI `ChatModel`。
- 模型调用入口：`SpringAiAgentDiagnosisClient` 通过 Spring AI `ChatClient` 调用模型。
- Agent 编排：`DiagnosisAgentGraphWorkflow` 使用 Spring AI Alibaba Graph `StateGraph` 编排诊断步骤。
- 证据与报告 DTO：`EvidenceBundle`、`AlertProfile`、`IncidentTimeline`、`DiagnosticSignal`、`RootCauseHypothesis`、`ScoredHypothesis`、`RecommendedAction`、`AgentDiagnosisOutput`。
- 工具抽象：`DiagnosisTool`、`ToolPlanFactory`、`DiagnosisToolRegistry`、`MetricEvidenceTool`、`LogEvidenceTool`、`KnowledgeSearchTool`。
- 输出安全：`AgentOutputParser`、`AgentOutputValidator`、`AgentRetryExecutor`。
- 持久化：`DiagnosisEvidenceEntity`、`DiagnosisResultEntity` 以及对应 MyBatis-Plus Repository。

本阶段不做自动修复、不执行 SSH / kubectl / 删除资源，也不做多 Agent 协作；这些会显著扩大风险面，不适合当前学习项目的 Task 9。

## 5.3 执行流程

一次诊断请求的执行顺序：

1. `DiagnosisOrchestratorImpl.diagnose(task, alert)` 作为 MVC serviceImpl 入口开启事务。
2. `DiagnosisAgentGraphWorkflow.run` 调用 Spring AI Alibaba Graph。
3. `profile` 节点把任务推进到 `COLLECTING_EVIDENCE`，并构建 `AlertProfile`。
4. `planTools` 节点生成固定工具计划：指标、日志、知识库。
5. `callTools` 节点执行 `metric.query`、`log.search`、`knowledge.search`；进入知识库阶段时任务状态推进到 `RETRIEVING_KNOWLEDGE`。
6. `registerEvidence` 节点把所有证据统一编号并写入 `diagnosis_evidence`。
7. `qualityGate` 节点评估证据质量，并把任务推进到 `REASONING`；证据不足则直接降级，不调用模型。
8. `buildTimeline` 和 `extractSignals` 将证据压缩成时间线与异常信号。
9. `generateHypotheses` 调用模型生成候选根因。
10. `scoreHypotheses` 用本地规则重算置信度。
11. `generateActions` 调用模型生成“人工排查建议”。
12. `validateAndComplete` 校验输出，成功则写 `diagnosis_result` 并标记 `SUCCEEDED`，否则进入 `DEGRADED`。

```mermaid
flowchart TD
  A["DiagnosisOrchestratorImpl"] --> B["DiagnosisAgentGraphWorkflow"]
  B --> C["profile: 告警画像"]
  C --> D["planTools: 固定工具计划"]
  D --> E["callTools: 指标/日志/RAG"]
  E --> F["registerEvidence: 证据落库"]
  F --> G["qualityGate: 证据质量门禁"]
  G --> H{"证据足够?"}
  H -- 否 --> I["降级报告"]
  H -- 是 --> J["timeline/signals"]
  J --> K["ChatClient 调模型"]
  K --> L["本地校验与评分"]
  L --> M["结果落库"]
```

事务边界在 `DiagnosisOrchestratorImpl.diagnose`。模型网络调用发生在 `RootCauseHypothesisGenerator` 和 `RecommendedActionGenerator` 内部，经由 `SpringAiAgentDiagnosisClient -> ChatClient -> WenwenResponsesChatModel`。

## 5.4 核心知识点

Spring AI `ChatModel` 是模型供应商适配层。本项目没有让业务代码直接调用中转站 HTTP，而是在 `WenwenResponsesChatModel` 中实现 `ChatModel`，把 Responses API 的响应变成 Spring AI 的 `ChatResponse`。

Spring AI `ChatClient` 是业务侧推荐使用的调用入口。`SpringAiAgentDiagnosisClient` 只依赖 `ChatClient`，这样后续从中转站换成标准 OpenAI endpoint 时，上层生成器不用改。

Spring AI Alibaba Graph 是 Agent 流程编排层。`DiagnosisAgentGraphWorkflow` 用 `StateGraph` 表达固定业务流，避免把一大堆 prompt 塞给模型让模型自己决定流程。

证据约束是防幻觉核心。模型只能引用已经登记的 evidenceId；`AgentOutputValidator` 会拒绝不存在的引用。

降级机制保证系统可用性。模型失败、输出非法或证据不足时，系统仍返回结构化的 degraded 报告，而不是让诊断任务一直卡住。

## 5.5 关键代码讲解

`DiagnosisOrchestratorImpl` 很薄，只负责 MVC serviceImpl 层的事务入口：

```java
@Transactional
public AgentDiagnosisOutput diagnose(DiagnosisTaskEntity task, AlertEntity alert) {
    return graphWorkflow.run(task, alert);
}
```

真正的流程在 `DiagnosisAgentGraphWorkflow`：

```java
new StateGraph("opsPilotDiagnosisAgent", keyStrategies(), new GraphJacksonStateSerializer())
    .addNode("profile", node_async(this::profileNode))
    .addNode("planTools", node_async(this::planToolsNode))
    .addNode("callTools", node_async(this::callToolsNode))
    .addNode("registerEvidence", node_async(this::registerEvidenceNode))
    .addNode("qualityGate", node_async(this::qualityGateNode))
```

这里每个节点只做一件事。比如 `qualityGateNode` 判断证据是否足够，不足时直接生成 degraded 输出，后面的模型节点会跳过。

模型接入层在 `WenwenResponsesChatModel`。它仍然调用用户配置的中转站 `/v1/responses`，但对上层暴露的是 Spring AI `ChatModel`。这就是“中转站只是 API 接入，不改变 Spring AI 技术栈”的实现。

测试证明：

- `WenwenResponsesAgentClientTest` 验证中转站 headers、响应解析、429 重试和 403 不重试。
- `DiagnosisOrchestratorTest` 验证 Graph 能把证据落库、生成根因、写结果并把任务标记成功。
- `AgentOutputValidatorTest` 验证不存在的 evidenceId 或越权建议会被拒绝。

## 5.6 设计取舍

当前选择：固定业务流 + Spring AI Graph 编排 + 小模型调用。

替代方案一：把所有上下文塞进一个大 prompt，让模型自己分析。优点是代码少，缺点是不可控、难测试、难解释，也不符合“证据不足时必须降级”的约束。

替代方案二：完全不用 Graph，手写 service 流程。优点是简单，缺点是后续加入条件分支、暂停恢复、流式进度时会膨胀。

本阶段选择 Graph，是为了让 Agent 流程显式化、可测试、可讲清楚。真实大型系统可能会进一步把 Graph 状态持久化、加入人工确认节点、多模型路由和成本控制；当前一个月学习项目先保持模块化单体和可演示闭环。

## 5.7 高并发、可靠性与 AI 意义

高并发方面，本阶段不直接处理 Kafka 消费并发，那属于 Task 6；但本阶段要求诊断任务幂等地落库结果，并且状态推进必须受状态机保护。

可靠性方面：

- 工具失败不会直接让任务失败，而是形成 `ToolResult.failure`，影响证据质量。
- 模型 transient error 会重试，非 transient error 不盲目重试。
- 输出非法会触发一次 JSON 修复，再失败则降级。

AI 意义方面：

- 所有结论必须引用 evidenceId。
- 模型只做候选生成，置信度由本地规则再校准。
- 证据不足时不让模型硬编答案。

## 5.8 问题与排查过程

真实遇到的问题：

1. 一开始误把中转站 HTTP 调用做成普通 client。用户指出技术栈必须是 Spring AI 后，改为 `ChatModel + ChatClient`。
2. Spring AI Alibaba Graph 2.0 默认状态序列化器会注册 DeepSeek/Zhipu 消息类型。解决方式是保持 Graph 2.0，并补齐必要 classpath；其中 DeepSeek 模块只作为 Graph 序列化兼容依赖，不作为 Agent 模型入口。
3. Graph checkpoint 需要处理 `Instant`，因此 `DiagnosisAgentGraphWorkflow` 提供带 `JavaTimeModule` 的状态序列化器。
4. WireMock 使用 JDK HttpClient 时出现本机连接中断，测试改用 `SimpleClientHttpRequestFactory`，避免连接复用干扰。
5. `BaseMapper.insert` 有重载，Mockito `any()` 匹配不明确，测试改为显式类型匹配。

防回归测试集中覆盖了以上问题。

## 5.9 测试与验证

已执行：

```powershell
mvn -B -Dtest=DiagnosisOrchestratorTest test
```

结果：`Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`。

已执行：

```powershell
mvn -B -Dtest=AgentEvidenceRegistryTest,AgentEvidenceQualityEvaluatorTest,DiagnosisToolRegistryTest,DiagnosisToolTest,ToolPlanFactoryTest,AlertProfileBuilderTest,IncidentTimelineBuilderTest,DiagnosticSignalExtractorTest,RootCauseHypothesisGeneratorTest,HypothesisScorerTest,RecommendedActionGeneratorTest,AgentPromptFactoryTest,WenwenResponsesAgentClientTest,AgentOutputValidatorTest,DiagnosisOrchestratorTest test
```

结果：`Tests run: 17, Failures: 0, Errors: 0, Skipped: 0`。

尚未验证风险：真实中转站模型端到端调用、真实 Prometheus/Loki/RAG 数据质量对诊断效果的影响、并发消费下同一告警多任务竞争。

## 5.10 面试讲解

60 秒讲解：

OpsPilot 的 AI 诊断不是把告警直接丢给大模型，而是先把告警、指标、日志和知识库检索结果登记成带 evidenceId 的证据包，再用 Spring AI Alibaba Graph 编排诊断流程。模型通过 Spring AI ChatClient 调用，只负责生成候选根因和人工排查建议；本地代码会校验证据引用、过滤越权动作，并用规则重新计算置信度。证据不足或模型失败时，任务会降级为可解释报告，不会伪造结论。这样既能展示 AI 能力，又能保证诊断结果可追溯、可测试、可降级。

面试问题：

1. 为什么不用一个大 prompt 直接诊断？
   - 因为大 prompt 不好控制证据边界。OpsPilot 把流程拆成 Graph 节点，模型只处理窄任务，输出必须引用真实 evidenceId。

2. Spring AI 在这里做了什么？
   - Spring AI 提供 `ChatModel` 和 `ChatClient` 抽象。中转站 HTTP 被包装成 `ChatModel`，业务代码只依赖 `ChatClient`。

3. 为什么还要规则评分？
   - 模型初始置信度不可完全相信。本项目用指标、日志、知识库支持情况和反证对置信度做本地校准。

4. 模型输出非法怎么办？
   - 先让模型按校验错误修复一次 JSON；如果仍失败，任务进入 `DEGRADED`，返回证据摘要和缺失信息。

5. 为什么建议不能自动执行命令？
   - 当前项目定位是诊断平台，自动执行运维动作需要权限、审批、回滚和审计，本阶段只生成人工排查建议。

追问：

- 如果 evidenceId 被模型编造怎么办？答：`AgentOutputValidator` 会拒绝不存在的 evidenceId。
- 如果工具部分失败怎么办？答：失败被记录为 `ToolResult.failure`，证据质量变为 `PARTIAL` 或 `INSUFFICIENT`，影响降级或 missingEvidence。

目前可以写进简历：Spring AI + Graph 编排、证据约束诊断、结构化输出校验、模型失败降级。不能写实测准确率、吞吐量或延迟，因为还没有 Task 14 的压测与评估数据。

## 5.11 掌握检查

1. 为什么 `DiagnosisOrchestratorImpl` 不直接写全部业务步骤？
2. `EvidenceBundle` 的 evidenceId 解决了什么 AI 风险？
3. 为什么 HTTP 403 不应该被 AgentRetryExecutor 重试？
4. 如果移除 `AgentOutputValidator`，最危险的问题是什么？
5. 为什么 Zhipu embedding 和 Agent 主模型配置要分开？

参考答案：

1. serviceImpl 只保留事务入口，Graph 负责流程编排，职责更清晰。
2. 让模型结论必须绑定真实证据，减少幻觉和不可追溯推理。
3. 403 是权限/凭据问题，重试不会恢复，还会浪费资源。
4. 模型可能引用不存在证据，甚至输出越权自动操作建议。
5. Embedding 是向量化，Agent 是推理生成，密钥、模型、endpoint 和成本控制都不同。

## 5.12 扩展练习

1. 难度：中等，预计 1 小时。为 `DiagnosisAgentGraphWorkflow` 增加一个 evidence quality 分支图导出测试，验证 Mermaid 节点和代码节点一致。
2. 难度：中等，预计 2 小时。新增一个模型返回越权建议的集成测试，证明系统会降级或拒绝该输出。
3. 难度：较高，预计 3 小时。用真实中转站模型做一次 smoke test，并记录模型响应、证据引用和降级行为，但不要把 API Key 写入仓库。
