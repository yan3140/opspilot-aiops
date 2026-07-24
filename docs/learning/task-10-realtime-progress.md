# Task 10 学习报告：实时进度、SSE 断线续传与反馈 API

## 5.1 阶段目标

本阶段解决的问题是：AI 诊断不是一个瞬时接口。一次诊断可能经历“任务创建、采集证据、检索知识库、模型推理、成功或降级”等多个阶段。如果前端只能等最终结果，用户会误以为系统卡死，也无法在失败时知道失败卡在哪里。

Task 10 位于完整链路的展示入口前一层：

1. Task 4 接收告警。
2. Task 5 通过 Outbox 和 Kafka 可靠投递告警事件。
3. Task 6 创建诊断任务。
4. Task 7/8/9 采集证据、检索 RAG、调用 Agent 并落库诊断结果。
5. Task 10 把这些阶段性状态变成前端可订阅、可恢复、可查询、可反馈的 API。

输入是 `diagnosis_task`、`progress_event`、`diagnosis_evidence`、`diagnosis_result` 这些已落库数据；输出包括 SSE 进度流、诊断详情 JSON、用户反馈记录。

## 5.2 完成内容

本阶段新增或修改的关键文件：

- `src/main/java/com/opspilot/progress/controller/DiagnosisProgressController.java`：SSE HTTP 入口。
- `src/main/java/com/opspilot/progress/service/ProgressEventService.java`：进度服务接口。
- `src/main/java/com/opspilot/progress/service/impl/ProgressEventServiceImpl.java`：进度补发、在线推送、heartbeat、终态关闭。
- `src/main/java/com/opspilot/progress/entity/ProgressEventEntity.java`：补充进度事件工厂和 getter。
- `src/main/java/com/opspilot/progress/repository/ProgressEventRepository.java`：按诊断任务和序号读取进度。
- `src/main/java/com/opspilot/diagnosis/controller/DiagnosisQueryController.java`：诊断详情查询入口。
- `src/main/java/com/opspilot/diagnosis/service/impl/DiagnosisQueryServiceImpl.java`：组装告警、证据、结论、进度视图。
- `src/main/java/com/opspilot/diagnosis/controller/DiagnosisFeedbackController.java`：诊断反馈入口。
- `src/main/java/com/opspilot/diagnosis/service/impl/DiagnosisFeedbackServiceImpl.java`：反馈新增或更新。
- `src/main/java/com/opspilot/diagnosis/entity/DiagnosisFeedbackEntity.java`：反馈实体。
- `src/main/resources/db/migration/V3__diagnosis_feedback.sql`：反馈表、唯一约束、中文表注释和字段注释。
- `src/main/java/com/opspilot/shared/api/ResourceNotFoundException.java`、`ApiErrorCode.java`、`GlobalApiExceptionHandler.java`：补齐 404 统一响应。
- `src/main/java/com/opspilot/diagnosis/support/DiagnosisAgentGraphWorkflow.java`：在关键 Agent 阶段写入进度事件。

本阶段没有做前端页面，那是 Task 11 的范围；也没有做多节点 SSE 广播，当前是单节点学习项目，先用内存 `SseEmitter` registry 足够演示机制。

## 5.3 执行流程

一次真实诊断的进度链路如下：

1. `AlertAcceptedConsumerServiceImpl.consume` 消费 Kafka 中的告警接收事件。
2. 创建 `DiagnosisTaskEntity` 后，调用 `ProgressEventService.append` 写入 `DIAGNOSIS_CREATED`。
3. `DiagnosisOrchestratorImpl` 触发 `DiagnosisAgentGraphWorkflow.run`。
4. Graph 进入证据采集、知识库检索、推理、成功或降级阶段时，继续调用 `ProgressEventService.append`。
5. `ProgressEventServiceImpl.append` 先把事件写入 PostgreSQL 的 `progress_event`，再推送给当前在线的 SSE 连接。
6. 前端通过 `GET /api/v1/diagnoses/{id}/events` 建立 `EventSource`。
7. 如果前端断线重连并带上 `Last-Event-ID`，服务端从 PostgreSQL 查询序号更大的事件补发。
8. 任务进入 `SUCCEEDED`、`DEGRADED` 或 `FAILED` 后，服务端发送终态事件并关闭 emitter。
9. 用户打开详情页时，`GET /api/v1/diagnoses/{id}` 一次性返回告警、证据、结论和进度历史。
10. 用户点击“有帮助/无帮助”时，`POST /api/v1/diagnoses/{id}/feedback` 写入或更新反馈。

```mermaid
sequenceDiagram
    participant Kafka as Kafka alert.accepted.v1
    participant Consumer as AlertAcceptedConsumerServiceImpl
    participant Agent as DiagnosisAgentGraphWorkflow
    participant Progress as ProgressEventServiceImpl
    participant DB as PostgreSQL
    participant UI as Browser EventSource

    Kafka->>Consumer: 告警已接收事件
    Consumer->>DB: insert diagnosis_task
    Consumer->>Progress: append(DIAGNOSIS_CREATED)
    Progress->>DB: insert progress_event
    UI->>Progress: GET /api/v1/diagnoses/{id}/events
    Progress->>DB: 查询 Last-Event-ID 之后事件
    Progress-->>UI: text/event-stream 补发历史
    Agent->>Progress: append(COLLECTING_EVIDENCE)
    Progress->>DB: insert progress_event
    Progress-->>UI: diagnosis-progress
    Agent->>Progress: append(RETRIEVING_KNOWLEDGE/REASONING)
    Progress-->>UI: diagnosis-progress
    Agent->>Progress: append(SUCCEEDED 或 DEGRADED)
    Progress->>DB: insert progress_event
    Progress-->>UI: 终态事件并关闭连接
```

事务边界在 `append` 方法上：事件写库本身是事务性的；SSE 推送发生在同一个方法里，但“可恢复性”依赖数据库事件，而不是内存连接。

## 5.4 核心知识点

### SSE 是什么

SSE，全称 Server-Sent Events，是浏览器通过一个普通 HTTP 长连接持续接收服务端事件的机制。它适合“服务端单向推送”：诊断进度、任务状态、日志尾随、通知。

本项目使用的是 Spring MVC 的 `SseEmitter`。它不要求引入 WebFlux，也不需要 WebSocket 的双向通道。Task 10 只需要服务端把状态推给前端，用户反馈另走普通 POST，所以 SSE 更小巧。

如果不用 SSE，前端只能轮询，比如每 2 秒请求一次详情。这会增加数据库查询次数，也让实时性变差。SSE 的成本是服务端需要维护长连接，并要处理断线、超时、heartbeat 和终态关闭。

### Last-Event-ID 是什么

SSE 事件可以带 `id`。浏览器断线后重连时，可以通过 `Last-Event-ID` 告诉服务端：“我最后收到的是第几个事件”。本项目把 `progress_event.sequence_number` 作为 SSE id。

代码位置：

- `DiagnosisProgressController.events` 读取 `Last-Event-ID` 请求头。
- `ProgressEventServiceImpl.listAfter` 查询序号大于该值的事件。
- `ProgressEventServiceImpl.sendEvent` 把 `sequenceNumber` 写成 SSE `id`。

这比纯内存推送可靠，因为浏览器掉线后还能从 PostgreSQL 补历史。

### 为什么进度要先落库再推送

如果先推送再落库，可能出现用户看到了进度，但刷新详情页后进度消失；也可能在推送成功后进程崩溃，数据库里没有对应记录。Task 10 的约束是“先写 `progress_event`，再发送给在线 emitter”。这样数据库是事实来源，SSE 只是实时传输层。

### 为什么反馈要幂等

用户可能重复点击“有帮助/无帮助”，浏览器也可能重试 POST。`diagnosis_feedback` 使用 `(diagnosis_task_id, session_id)` 唯一约束，同一诊断同一会话只保留一条最新反馈。应用层先查再更新，数据库唯一约束兜底。

这类反馈未来可以服务三件事：

1. 构造 Agent 评测集。
2. 做用户与 Agent 对话上下文 memory。
3. 反推 prompt、RAG 文档和工具链的问题。

### 统一响应与 404

详情和反馈 API 继续使用 `ApiResponse`。Task 10 新增 `ResourceNotFoundException` 和 `NOT_FOUND` 错误码，让不存在的诊断任务返回统一结构，而不是裸异常页面。

SSE 本身没有包一层 `ApiResponse`，因为 `text/event-stream` 是流式协议，前端关心的是事件 `id/event/data`，不是单个 JSON 响应壳。

## 5.5 关键代码讲解

`DiagnosisProgressController` 很薄：

```java
@GetMapping(value = "/{diagnosisId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE + ";charset=UTF-8")
public SseEmitter events(
    @PathVariable Long diagnosisId,
    @RequestHeader(value = "Last-Event-ID", required = false) Long lastEventId
) {
    return progressEventService.subscribe(diagnosisId, lastEventId);
}
```

Controller 只做 HTTP 参数适配，这是 MVC 架构要求；补发、注册连接和推送都在 `ProgressEventServiceImpl`。

最关键的业务顺序在 `ProgressEventServiceImpl.append`：

```java
ProgressEventEntity event = ProgressEventEntity.of(diagnosisTaskId, nextSequence, eventType, payload);
repository.insert(event);
for (SseEmitter emitter : emitters.getOrDefault(diagnosisTaskId, new CopyOnWriteArrayList<>())) {
    sendEvent(emitter, event);
}
```

这里先 `insert`，后 `sendEvent`。测试 `DiagnosisProgressControllerTest` 验证携带 `Last-Event-ID: 3` 时只补发序号 4 和 5 的事件，证明断线续传的核心行为成立。

详情查询在 `DiagnosisQueryServiceImpl.detail`：

```java
return new DiagnosisDetailResponse(
    task.id(),
    task.status(),
    task.failureReason(),
    new DiagnosisDetailResponse.AlertView(...),
    resultRepository.selectByDiagnosisTaskId(task.id()).map(this::resultView).orElse(null),
    evidenceRepository.selectByDiagnosisTaskId(task.id()).stream().map(this::evidenceView).toList(),
    progressEventRepository.selectByDiagnosisTaskId(task.id()).stream().map(this::progressView).toList()
);
```

它只返回详情页需要的视图，不返回 prompt、API key、内部工具调用原始参数。`DiagnosisQueryControllerTest` 明确断言响应中不包含 `prompt` 和 `apiKey`。

反馈表迁移 `V3__diagnosis_feedback.sql` 中最重要的是唯一约束：

```sql
UNIQUE (diagnosis_task_id, session_id)
```

它保证重复反馈不会膨胀成多条脏数据。`DiagnosisFeedbackServiceImplTest` 验证第一次插入、第二次同 session 更新原记录。

## 5.6 设计取舍

当前选择：Spring MVC + `SseEmitter` + PostgreSQL 持久化补发。

替代方案一：前端轮询详情接口。它更简单，但会造成更多重复查询，也无法自然表达事件序号和断线补发。对学习“实时进度”这个主题来说，轮询价值偏低。

替代方案二：WebSocket。它支持双向通信，但本阶段只需要服务端推送进度；引入 WebSocket 会让连接管理、鉴权、心跳和前端协议更重。

替代方案三：WebFlux + SSE。它更适合大量长连接和响应式链路，但当前系统其他部分是 MVC、MyBatis、同步业务服务。为了一个单向进度流立刻切 WebFlux，会增加栈复杂度。真实大规模生产环境如果有几万并发长连接，可以再评估 WebFlux 或独立推送网关。

当前方案的限制：

- 单节点内存 emitter registry 不能跨节点广播。
- `sequence_number` 目前由查询最新序号后加一得到，同一诊断任务极端并发 append 需要进一步用数据库锁或序列表增强。
- Heartbeat 只保护连接活性，不代表后端诊断一定在推进。

## 5.7 高并发、可靠性与 AI 意义

高并发方面，SSE 会占用服务端连接资源。Task 10 使用 `CopyOnWriteArrayList` 保存同一诊断的在线 emitter，并在 completion、timeout、error 时清理，避免连接泄漏。后续如果要支撑大量用户，需要限制每个诊断的订阅数、全局 emitter 数，以及单独配置异步请求线程池。

可靠性方面，进度事件持久化后再推送，所以断线不会丢阶段状态。终态事件会关闭连接，避免前端无限等待。

AI 意义方面，Task 10 让“AI 在干什么”可观察：用户能看到正在采集证据、检索 RAG、推理还是降级。反馈接口则是未来评测和 memory 的入口。没有反馈数据，Agent 优化就只能靠主观感觉；有反馈后才能逐步形成“哪些结论有用、哪些场景误判”的数据闭环。

本阶段不涉及 Kafka 重试或 Agent 模型重试的新增实现；这些已经分别在 Task 5、Task 6、Task 9 覆盖。

## 5.8 问题与排查过程

真实遇到的问题：

1. 初始 RED 测试失败于缺少 `DiagnosisProgressController`、`DiagnosisFeedbackController`、`DiagnosisQueryController` 等类。这是预期失败，说明测试确实先约束了行为。
2. 真实 VM smoke 首次失败于 PostgreSQL 端口拒绝连接。排查发现 Linux Docker 里只运行了 Elasticsearch，没有运行 PostgreSQL/Kafka。通过 `/opt/opspilot/docker compose up -d postgres kafka` 启动后继续验证。
3. VM smoke 第二次失败于 Spring 上下文无法创建 `ProgressEventServiceImpl`：为了测试新增两个构造器后，Spring 无法自动判断使用哪个构造器。修复方式是在生产构造器 `ProgressEventServiceImpl(ProgressEventRepository repository)` 上添加 `@Autowired`。
4. Maven 直接运行时曾使用到错误 JDK，报“不支持发行版本 21”。验证时临时设置 `JAVA_HOME=C:\Users\Ellen\.jdks\dragonwell-21.0.10` 后通过。

防回归测试：

- `DiagnosisProgressControllerTest` 保护 SSE 补发行为。
- `DiagnosisFeedbackControllerTest` 保护反馈枚举、长度校验和统一响应。
- `DiagnosisFeedbackServiceImplTest` 保护同 session 更新而不是重复新增。
- `LocalVmTask10SchemaSmokeTest` 曾作为一次性环境探针确认 V3 表、中文注释和唯一约束；验证后已删除，避免把环境依赖测试留在普通单测中。

## 5.9 测试与验证

实际执行命令与结果：

1. RED：

   `mvn -B -Dtest=DiagnosisProgressControllerTest,DiagnosisFeedbackControllerTest,DiagnosisQueryControllerTest test`

   结果：失败，原因是 Task10 相关类和方法尚未实现。

2. Task10 受影响回归：

   `mvn -B -Dtest=DiagnosisProgressControllerTest,DiagnosisFeedbackControllerTest,DiagnosisQueryControllerTest,DiagnosisFeedbackServiceImplTest,AlertAcceptedConsumerServiceImplTest,DiagnosisOrchestratorTest test`

   结果：`Tests run: 8, Failures: 0, Errors: 0, Skipped: 0`。

3. 非 Docker 回归：

   `mvn -B -Dtest=AiEmbeddingLocalConfigurationTest,PersistenceArchitectureTest,DiagnosisProgressControllerTest,KnowledgeControllerTest,DocumentParserTest,KnowledgeChunkerTest,KnowledgeDocumentServiceImplTest,KnowledgeRetrieverTest,EvidenceClientTest,KafkaErrorConfigurationTest,AlertAcceptedEventTest,OutboxEventEntityTest,OutboxPublisherServiceImplTest,DiagnosisFeedbackControllerTest,DiagnosisQueryControllerTest,DiagnosisTaskEntityTest,AgentDiagnosisEvaluationTest,AgentEvidenceQualityEvaluatorTest,AgentEvidenceRegistryTest,AgentOutputValidatorTest,AgentPromptFactoryTest,AlertProfileBuilderTest,DiagnosisStateMachineTest,DiagnosticSignalExtractorTest,HypothesisScorerTest,IncidentTimelineBuilderTest,RecommendedActionGeneratorTest,RootCauseHypothesisGeneratorTest,ToolPlanFactoryTest,DiagnosisToolRegistryTest,DiagnosisToolTest,AlertAcceptedConsumerServiceImplTest,DiagnosisFeedbackServiceImplTest,DiagnosisOrchestratorTest,WenwenResponsesAgentClientTest,AlertWebhookControllerTest,AlertFingerprintTest,TransientDatabaseRetryExecutorTest,AlertIngestionServiceImplTest,AlertPersistenceServiceImplTest,AlertSuppressionServiceImplTest test`

   结果：`Tests run: 78, Failures: 0, Errors: 0, Skipped: 1`。跳过项是需显式开启的 Agent 评测集。

4. 真实 VM schema smoke：

   `mvn -B -Dtest=LocalVmTask10SchemaSmokeTest test`

   结果：`Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`。该一次性测试确认 Linux Docker PostgreSQL 中 `diagnosis_feedback` 表、中文注释和唯一约束存在。

尚未验证的风险：

- 没有做大规模 SSE 长连接压测。
- 没有验证浏览器原生 `EventSource` 页面行为；这是 Task 11 范围。
- 没有验证多节点部署下的进度广播；当前是单节点模块化单体。

## 5.10 面试讲解

60 秒讲解：

> Task 10 我给 OpsPilot 补了实时诊断进度能力。AI 诊断不是同步秒回接口，它会经历创建任务、采集指标日志、检索 RAG、模型推理、成功或降级这些阶段。我用 Spring MVC 的 `SseEmitter` 暴露 `/api/v1/diagnoses/{id}/events`，把每个阶段先持久化到 `progress_event`，再推送给在线前端。SSE 事件 id 使用数据库里的 `sequence_number`，浏览器断线后带 `Last-Event-ID` 重连，服务端从 PostgreSQL 补发遗漏事件。详情接口会聚合告警、证据、结论和进度，但不会暴露 prompt 或密钥。反馈接口通过 `(diagnosis_task_id, session_id)` 唯一约束做到幂等更新，为后续评测集和 memory 优化留下数据入口。

面试问题：

1. 为什么这里选 SSE，不选 WebSocket？

   答：当前只需要服务端向前端单向推送诊断进度，用户反馈可以走普通 POST。SSE 基于 HTTP，浏览器原生支持 `EventSource`，比 WebSocket 更轻。WebSocket 适合双向实时交互，比如在线协作或交互式终端。

2. 断线续传是怎么做的？

   答：每条 `progress_event` 有递增 `sequence_number`，发送 SSE 时作为事件 id。前端重连时带 `Last-Event-ID`，服务端查询该序号之后的事件补发。

3. 为什么进度先落库再推送？

   答：数据库是事实来源。先推送再落库可能造成前端看见过的进度刷新后消失；先落库再推送，即使连接断了，也可以从数据库恢复。

4. 反馈为什么要加唯一约束？

   答：用户重复点击或浏览器重试很常见。同一诊断同一 session 应该只有一条最新反馈。应用层先查后更新，数据库唯一约束兜底，避免并发时出现重复脏数据。

5. SSE 的生产风险是什么？

   答：长连接会占用线程和连接资源，需要超时清理、heartbeat、限流和连接数上限。多节点时还需要 Redis Pub/Sub、Kafka 或专门推送层来跨节点广播。

追问：

- 如果同一个诊断任务多个线程同时写进度，会怎样？

  当前通过“查最新序号再加一”生成序号，极端并发下可能冲突。当前 Agent 流程是单任务顺序推进，风险可控；生产可改为数据库序列、行锁或单诊断任务串行队列。

- WebFlux + SSE 是否一定更好？

  不一定。WebFlux 对大量长连接更友好，但会改变编程模型。当前项目主体是 MVC + MyBatis，同步业务逻辑占主导，先用 `SseEmitter` 更符合小而精原则。

简历可写：实现了基于 SSE 的诊断进度流、`Last-Event-ID` 断线续传、进度事件持久化、诊断详情聚合和反馈幂等写入。

暂不能写：支撑多少并发连接、SSE 延迟 P95、用户反馈提升了多少准确率；这些必须等 Task 14 或专项评测后再写。

## 5.11 掌握检查

1. 为什么 SSE 事件的 `id` 不能随便用随机 UUID？
2. 如果把 `ProgressEventServiceImpl.append` 改成先推送再落库，会出现什么不一致？
3. `DiagnosisQueryServiceImpl` 为什么不直接返回 Entity？
4. 同一用户重复提交反馈时，应用层和数据库层分别如何保证幂等？
5. 如果部署两个 OpsPilot 节点，为什么当前内存 emitter registry 不能让 A 节点写入的进度直接推给 B 节点上的连接？

参考答案：

1. 断线续传需要可排序、可比较的序号。随机 UUID 只能标识事件，不能表达“我最后收到第几个，之后还有哪些”。
2. 用户可能收到事件，但数据库没有记录；刷新或重连后进度丢失，造成实时视图和历史详情不一致。
3. Entity 是数据库模型，可能包含内部字段或未来敏感信息；详情接口应该返回面向前端的稳定 DTO。
4. 应用层先按 `diagnosis_task_id + session_id` 查询，存在则更新；数据库层用唯一约束兜底，防止并发重复插入。
5. emitter 存在各自 JVM 内存中，节点之间不共享。多节点需要外部消息通道或统一推送网关。

## 5.12 扩展练习

1. 难度：中；预计 1 小时。给 `ProgressEventServiceImpl` 增加连接数上限，超过上限返回 429，并为它写 Controller 测试。
2. 难度：中；预计 1–2 小时。把进度事件类型改成 enum，并检查所有调用点，减少字符串拼写错误。
3. 难度：高；预计 3–4 小时。设计多节点 SSE 广播方案，例如 PostgreSQL LISTEN/NOTIFY、Redis Pub/Sub 或 Kafka compact topic，并写一份 ADR 比较取舍。
