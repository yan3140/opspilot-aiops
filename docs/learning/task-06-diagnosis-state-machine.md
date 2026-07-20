# Task 06：幂等诊断消费、状态机与死信恢复

## 1. 阶段目标

Task 5 已把首次接受的告警可靠发布为 Kafka 事件，但“消息到达 Kafka”不等于“诊断已经开始”。本阶段负责可靠链路的消费端：读取 `alert.accepted.v1`，在 PostgreSQL 中创建一个诊断任务，并为后续 SSE 保存第一条进度事件。

本阶段位于完整链路的中间：输入是 Task 5 产生的 `AlertAcceptedEvent(eventId, alertId, service)`；输出是状态为 `PENDING` 的 `diagnosis_task` 和序号为 1 的 `DIAGNOSIS_CREATED` 进度。它依赖 PostgreSQL、Kafka、Task 2 的表结构和 Task 5 的稳定事件契约。Task 7 才开始采集 Prometheus/Loki 证据，Task 9 才真正编排状态流转和 AI 推理，因此本阶段不会生成诊断结论。

成功标准如下：

- 同一 `eventId` 重复投递只产生一个任务和一条首进度；
- 状态只能沿显式路径迁移，终态不可退出；
- task 与首进度在同一数据库事务中提交；
- schema 错误不做无意义重试，直接进入 `alert.accepted.v1.dlt`；
- 可恢复异常按 1、2、4 秒重试三次，仍失败才进入 DLT；
- 数据库事务成功后才确认 Kafka record；
- DLT 保留原 topic、partition、offset 和异常类型，便于人工恢复。

## 2. 完成内容

关键文件及职责：

- `diagnosis/dto/DiagnosisStatus.java`：定义七种合法状态。
- `diagnosis/entity/DiagnosisTaskEntity.java`：映射诊断任务、幂等键和生命周期时间。
- `diagnosis/support/DiagnosisStateMachine.java`：集中保存允许的状态迁移图。
- `diagnosis/repository/DiagnosisTaskRepository.java`：按 `sourceEventId` 查询和计数。
- `diagnosis/service/AlertAcceptedConsumerService.java`：后台消费能力接口。
- `diagnosis/service/impl/AlertAcceptedConsumerServiceImpl.java`：Kafka listener、schema 校验和短事务实现。
- `diagnosis/exception/AlertEventSchemaException.java`：标识不可重试的事件契约错误。
- `progress/entity/ProgressEventEntity.java`、`repository/ProgressEventRepository.java`：保存首个诊断进度；Task 10 会在此基础上增加 SSE 查询和推送。
- `event/config/KafkaErrorConfiguration.java`：配置指数退避、错误分类和死信发布。
- `event/config/KafkaConfiguration.java`、`KafkaTopics.java`：声明固定 DLT 主题及 6 个分区。
- `application.yml`：设置消费组和 record ack。

可观察结果是：发送一条有效 Kafka 消息后，数据库出现一个 `PENDING` 任务和一条 `DIAGNOSIS_CREATED`；重复消费不增加记录；发送 `{}` 会快速进入 DLT；引用不存在 `alertId` 的消息会经历约 1+2+4 秒退避后进入 DLT。

未包含证据采集、知识检索、模型推理、诊断结果和 SSE 网络推送。状态机已经定义这些阶段，但当前只真正创建 `PENDING`，后续 Task 7–10 才会驱动其余状态。

## 3. 执行流程

一次真实消息的执行步骤如下：

1. Task 5 的发布器把 JSON 消息写入 `alert.accepted.v1`，`service` 是 Kafka key。
2. Kafka 消费线程调用 `AlertAcceptedConsumerServiceImpl.onAlertAccepted`；此时进入 Spring 管理的 PostgreSQL 事务。
3. listener 使用 `ObjectMapper` 反序列化，并检查 `eventId`、`alertId`、`service`。JSON 或必要字段不合法时抛 `AlertEventSchemaException`。
4. 按 `sourceEventId` 查询任务。已存在说明是至少一次投递造成的重放，方法直接返回，不再产生进度。
5. 不存在时插入 `diagnosis_task`，状态为 `PENDING`；数据库的 `source_event_id` 和 `alert_id` 唯一约束是并发重复的最终防线。
6. 使用刚生成的任务 ID 插入 `progress_event`，序号为 1、类型为 `DIAGNOSIS_CREATED`。
7. 两次写入都成功后 PostgreSQL 事务提交；任一写入失败则一起回滚。
8. listener 成功返回后，Kafka 容器按 record 模式确认当前位置。若事务提交抛异常，则 listener 不成功返回，错误处理器接管。
9. `AlertEventSchemaException` 直接由 recoverer 投递 DLT；其他异常等待 1、2、4 秒后各重试一次，三次仍失败再投递 DLT。
10. DLT record 保留原消息，并带来源与异常 header；原 record 随后可被跳过，避免一条毒消息永久阻塞分区。

```mermaid
sequenceDiagram
    participant O as Outbox Publisher
    participant K as Kafka alert.accepted.v1
    participant L as AlertAcceptedConsumerServiceImpl
    participant PG as PostgreSQL
    participant EH as DefaultErrorHandler
    participant DLT as Kafka alert.accepted.v1.dlt

    O->>K: eventId + alertId + service
    K->>L: poll record（Kafka 消费线程）
    rect rgb(235, 245, 255)
        Note over L,PG: 一个短 PostgreSQL 事务
        L->>L: JSON 解析与 schema 校验
        L->>PG: 按 source_event_id 查重
        alt 首次消费
            L->>PG: INSERT diagnosis_task(PENDING)
            L->>PG: INSERT progress_event(seq=1)
        else 重复 eventId
            L-->>L: 直接返回
        end
    end
    alt 事务提交成功
        L-->>K: listener 返回，record ack
    else schema 错误
        L->>EH: AlertEventSchemaException
        EH->>DLT: 直接投递并附来源 header
    else 其他异常
        L->>EH: 数据库/运行异常
        loop 1秒、2秒、4秒
            EH->>L: 重试同一 record
        end
        EH->>DLT: 仍失败后投递
    end
```

要特别注意：PostgreSQL 事务和 Kafka offset 不是一个分布式事务。可能出现“数据库已提交、offset 尚未提交时进程崩溃”，恢复后同一消息再次到达；这正是 `eventId` 幂等存在的原因。

## 4. 核心知识点

### 4.1 至少一次投递与业务幂等

Kafka 与 Task 5 Outbox 都选择“宁可重复，不可静默丢失”。ACK 后、Outbox 标记前崩溃会重复发布；数据库提交后、消费者 offset 提交前崩溃会重复消费。`eventId` 是一次业务事件的稳定身份，`diagnosis_task.source_event_id` 的唯一约束把多次传输收敛为一次业务生效。

代码先用 MyBatis-Plus Wrapper 执行 `selectBySourceEventId`，这是正常重放的快速路径；数据库唯一约束才是并发竞争的最终正确性保障。只做“先查再插”并不能从理论上消除并发窗口，因为两个事务可能同时查不到。

### 4.2 显式有限状态机

状态机不是简单枚举。枚举只说明“有哪些状态”，`DiagnosisStateMachine` 的 `Map<DiagnosisStatus, Set<DiagnosisStatus>>` 才说明“当前状态可以去哪”。成功主路径固定为：

```text
PENDING -> COLLECTING_EVIDENCE -> RETRIEVING_KNOWLEDGE -> REASONING -> SUCCEEDED
```

任意非终态都可进入 `DEGRADED` 或 `FAILED`；`SUCCEEDED/DEGRADED/FAILED` 的目标集合为空。非法迁移抛异常，防止重试、重复回调或代码错误把任务从完成状态改回执行中。

`DiagnosisTaskEntity.transitionTo` 同时维护 `startedAt`、`updatedAt`、`completedAt` 和失败原因，保证状态与生命周期时间一起变化。若各 Service 自己随意 `setStatus`，这些约束很快会分散并互相矛盾。

### 4.3 Kafka ack 与数据库事务边界

`ack-mode: record` 表示逐条消息处理成功后确认。listener 的 `@Transactional` 事务拦截器会先完成数据库提交，再让方法成功返回；提交失败会以异常离开 listener，错误处理器因此能够重试。

这不等于 Kafka exactly-once，也不是 XA。当前方案利用“数据库事务 + 消费重放 + eventId 幂等”获得可解释的最终一致性，复杂度比跨 Kafka/PostgreSQL 两阶段提交低。

### 4.4 异常分类与指数退避

schema 错误由消息本身决定，再试一百次也不会变正确，因此 `AlertEventSchemaException` 被配置为不可重试。数据库暂时不可用、锁冲突或依赖短暂故障可能自行恢复，因此执行有限重试。

退避序列是 1 秒、2 秒、4 秒，共三次重试，加上首次调用总共最多四次处理。指数退避减少故障期间对数据库和日志系统的持续冲击。当前没有 jitter，严格符合实施计划且便于测试；大规模生产环境通常会加入随机抖动，避免多个消费者同时重试形成惊群。

### 4.5 Dead Letter Topic

DLT 是超过恢复能力后的隔离区，不是“自动修好消息”的机制。固定主题 `alert.accepted.v1.dlt` 与源主题同为 6 分区，recoverer 保持原 partition，并由 Spring Kafka 添加原 topic、partition、offset、异常类等 header。

没有 DLT 时，一条永久失败的毒消息可能持续占用分区；直接丢弃又失去审计和人工补偿依据。引入 DLT 的成本是必须监控积压、分析原因并设计安全重放流程，这些运营能力将在后续可观测性任务补充。

### 4.6 首进度与任务同事务

任务创建和 `DIAGNOSIS_CREATED` 必须一起成功。若任务提交后进度写入失败，Task 10 的 SSE 时间线会从中间开始；若进度存在而任务回滚，又会产生孤儿事件。当前同一事务和外键共同防止这两种情况。

## 5. 关键代码讲解

状态迁移的决定性逻辑集中在一张不可变映射中：

```java
if (!ALLOWED_TRANSITIONS.getOrDefault(current, Set.of()).contains(target)) {
    throw new IllegalStateException("非法诊断状态迁移: " + current + " -> " + target);
}
```

消费者的幂等事务只做三件事：校验、查重、写 task/progress。它不在事务中调用 Prometheus、Loki 或模型，避免慢网络调用长期占用数据库连接和锁。

```java
if (diagnosisTaskRepository.selectBySourceEventId(event.eventId()).isPresent()) {
    return;
}
DiagnosisTaskEntity task = DiagnosisTaskEntity.pending(event);
diagnosisTaskRepository.insert(task);
progressEventRepository.insert(ProgressEventEntity.diagnosisCreated(task));
```

错误处理配置明确区分不可恢复错误：

```java
var errorHandler = new DefaultErrorHandler(recoverer, retryBackOff);
errorHandler.addNotRetryableExceptions(AlertEventSchemaException.class);
```

测试如何证明行为：

- `DiagnosisStateMachineTest` 覆盖完整成功路径、非终态进入失败/降级以及三个终态不可退出。
- `DiagnosisTaskEntityTest` 证明首次迁移记录开始时间、终态记录完成时间和失败原因。
- `KafkaErrorConfigurationTest` 精确断言 backoff 为 1000、2000、4000、STOP。
- `AlertAcceptedConsumerTest` 通过真实 PostgreSQL/Kafka 验证重复消费、真实 topic 消费、record ack、schema 直达 DLT、数据库外键失败重试后进入 DLT，并检查来源 header。
- `InfrastructureTest` 验证源主题与 DLT 都存在且都是 6 分区，同时把旧的全表计数断言改为按本次 `alertId` 验证，消除共享上下文的数据串扰。

## 6. 设计取舍

当前选择“同步 listener + 短本地事务 + record ack + 数据库唯一约束 + 有限阻塞退避 + 固定 DLT”。它的优势是语义直观、组件少、容易用真实集成测试证明，适合当前模块化单体和一个月项目范围。

合理替代方案包括：

- **重试主题**：把失败消息转发到 1s/2s/4s 延迟主题，避免当前 partition 的消费线程在 backoff 期间阻塞。吞吐更好，但增加主题、路由和顺序语义复杂度。本阶段消息量和重试时间受限，先用 `DefaultErrorHandler`。
- **Kafka exactly-once / XA**：不能自动覆盖 PostgreSQL 与 Kafka 的跨资源原子性，配置与运维成本高。当前用幂等消费吸收重放更小巧。
- **把整个诊断放进 listener 事务**：会让 Prometheus、Loki、向量检索和模型调用占用数据库连接数秒甚至更久，故本阶段只创建任务，后续编排在独立边界执行。

当前方案的限制是：重试时该分区暂停；没有 DLT 告警和自动重放工具；消费者并发数尚未显式配置；并发唯一冲突主要依赖 listener 重试收敛。真实大型系统可能采用 retry topic、消费并发调优、DLT 管理台、租约式任务领取和更完整的故障指标。

MVC 结构方面，diagnosis 是后台模块，暂时没有 HTTP controller。`service` 只放接口，`service/impl` 放 listener 和业务实现，repository/entity/dto/exception/support 各自承担单一职责；不存在扁平包或把实现塞进接口目录的情况。

## 7. 高并发、可靠性与 AI 意义

- **并发**：Kafka 6 分区提供并行上限，同一 `service` 仍由 key 保持分区内顺序。当前没有实测消费吞吐，不能把 6 分区解释为性能结论。
- **幂等**：eventId 快速查重加数据库唯一约束，处理 Outbox 和 offset 提交窗口造成的重复。
- **背压**：1/2/4 秒阻塞退避会暂停失败消息所在分区，有限次数防止无限重试；大量故障时仍可能放大 lag。
- **一致性**：task 与首进度同事务；Kafka offset 在事务成功后确认。跨系统仍是最终一致，不是分布式原子事务。
- **恢复**：schema 直接 DLT，可恢复异常三次重试后 DLT；DLT header 保留诊断证据。
- **可观测性**：本阶段可从 DLT 和异常 header 排查，但尚无 retry 次数、DLT 数量、consumer lag 指标，Task 13 再补。
- **AI 意义**：本阶段不调用 AI。它建立唯一、可追踪且状态受控的诊断任务，防止同一告警重复消耗模型额度，也为后续证据约束和降级结果提供生命周期骨架。

## 8. 问题与排查过程

1. **状态机 RED**：首次测试因 `DiagnosisStatus` 和 `DiagnosisStateMachine` 不存在而编译失败；补最小类型后成功路径转绿。增加终态测试后再次先失败，再补齐失败/降级和终态映射。
2. **真实 Kafka RED**：消费者单元路径已绿，但向 `alert.accepted.v1` 发送消息后数据库一直没有任务，说明尚无 listener；增加 `@KafkaListener` 后转绿。
3. **schema 错误错误地重试**：最初 `{}` 被成功反序列化为全空 record，随后数据库写入失败，被当作可重试错误，约 7 秒后才进 DLT。新增“3 秒内进入 DLT”的失败断言，再增加必要字段校验和 `AlertEventSchemaException` 分类，最终快速进入 DLT。
4. **共享数据库导致旧测试误报**：Task 6 集成测试先创建了多条 alert，旧 `InfrastructureTest` 仍断言全表数量等于 1，实际得到 3。修复为按本次 `alertId/aggregate_id` 验证，测试之间不再依赖执行顺序。
5. **PostgreSQL 参数类型不匹配**：第一次修正隔离断言时把 `aggregate_id bigint` 参数传成 String，PostgreSQL 报 `operator does not exist: bigint = character varying`；改传 Long 后通过。
6. **错误的 ObjectMapper Bean 假设**：代码审计时尝试构造器注入 Jackson 2 `ObjectMapper`，全量测试出现 10 个上下文错误，根因是当前 Spring Boot 4 依赖组合没有该类型 Bean。恢复简单事件专用 mapper 后，39 个测试全部通过。若未来载荷加入时间或自定义模块，应显式建立共享 JSON 配置，而不是再次假设自动配置存在。

## 9. 测试与验证

测试环境：Windows 宿主机，Alibaba Dragonwell 21.0.10；远端 CentOS Stream 9、Docker Engine 29.3.0，可用内存约 1674MB；Testcontainers 2.0.2；当前容器镜像为 `pgvector/pgvector:pg17`、`apache/kafka:4.0.0`，Redis 直连 Linux 原生实例。测试期间通过 SSH 临时隧道访问虚拟机 Docker API，结束后关闭。

主要 RED 证据：

```text
DiagnosisStateMachineTest：编译失败，状态类型/状态机尚不存在。
AlertAcceptedConsumerTest：编译失败，消费服务与持久化类型尚不存在。
真实 Kafka 消费测试：超时，尚未注册 listener。
KafkaErrorConfigurationTest：编译失败，重试配置尚不存在。
schema 直达 DLT 测试：初版约 7 秒后才收到，违反小于 3 秒断言。
定向回归：InfrastructureTest 预期 alert 总数 1，实际为 3（测试隔离问题）。
定向回归：bigint 与 varchar 比较导致 BadSqlGrammarException。
全量回归：ObjectMapper Bean 不存在，39 个测试中 10 个上下文错误。
```

最终实际命令与结果：

```text
mvn -B -Dtest=DiagnosisStateMachineTest,DiagnosisTaskEntityTest,KafkaErrorConfigurationTest,AlertAcceptedConsumerTest,InfrastructureTest test
Tests run: 13, Failures: 0, Errors: 0, Skipped: 0

mvn -B test
Tests run: 39, Failures: 0, Errors: 0, Skipped: 0
Surefire suite time: 59.932 s
```

集成测试真实启动了 PostgreSQL、Redis、Kafka，验证了数据库事务、Kafka listener、1/2/4 秒退避、DLT 和 header，而不是只使用 mock。尚未验证的风险：消费者多实例在极端重平衡时的并发唯一冲突、实际 broker/数据库断网后的恢复、DLT 自动告警与重放、长期 lag、吞吐与 P95/P99。

## 10. 面试讲解

### 60 秒项目讲解

“OpsPilot 的 Outbox 以至少一次语义把告警发到 Kafka，所以消费端用 eventId 做业务幂等。消费者在一个短 PostgreSQL 事务里创建 PENDING 诊断任务和首条进度事件，成功提交后才按 record 模式确认 Kafka 消息；如果数据库提交后 offset 提交前崩溃，重放会被 source_event_id 唯一约束收敛。状态机显式限制证据采集、知识检索、推理到成功的顺序，任意非终态可降级或失败，终态不可回退。schema 错误直接进 DLT，其他异常按 1、2、4 秒重试三次后进 DLT，并保留原 topic、partition、offset 和异常 header。当前全量 39 个测试通过，性能数字仍等待压测。”

### 面试问题与参考回答

1. **为什么消费端还要幂等，生产端不是已经使用 Outbox 了吗？**
   Outbox 避免丢消息，但 ACK 成功后、`published_at` 提交前崩溃会重复发布；消费端数据库提交后、offset 提交前崩溃也会重放。可靠发布与幂等消费必须同时存在。

2. **先查询 eventId 再插入是否足够？**
   不足够，两个事务可能同时查不到。查询是常见重放的快速路径，`source_event_id` 唯一约束才是并发正确性的最终防线；Kafka listener 的重试会让冲突后的再次执行看到已有记录。

3. **为什么 schema 错误不重试？**
   它由消息内容决定，等待不会改变内容。直接 DLT 能释放分区并保留人工修复依据；网络或数据库短暂故障才适合有限退避。

4. **record ack 和 `@Transactional` 如何配合？**
   listener 调用期间开启 PostgreSQL 事务，事务提交成功后方法才正常返回，容器随后确认 record；提交异常则交给错误处理器。两者不是跨系统原子事务，重复窗口由 eventId 幂等吸收。

5. **状态机为什么比直接 setStatus 更好？**
   所有合法边集中在一个映射中，能阻止跳阶段、终态回退和重试覆盖完成结果；实体同时维护开始/更新时间、完成时间和失败原因，避免约束散落在多个 ServiceImpl。

追问一：**1、2、4 秒退避期间会发生什么？**
该 listener 的失败分区暂停处理，降低依赖压力但增加 lag；其他消费者/分区仍可工作。高流量生产系统可改用 retry topic，代价是主题与顺序处理更复杂。

追问二：**DLT 中的消息如何恢复？**
先依据异常类和原 topic/partition/offset 定位根因，修复 schema 或依赖后，用受控工具重新发布原 payload；不能无脑循环回灌，否则会形成 DLT 风暴。重放仍依赖 eventId 幂等。

可以写入简历：实现 Kafka 至少一次场景下的 eventId 幂等消费、显式状态机、task/progress 同事务、错误分类、指数退避和带来源 header 的 DLT，并以真实 Testcontainers 验证。不能写入简历：消费 TPS、端到端延迟、故障恢复时间和“exactly-once”，这些尚未实测或并非当前语义。

## 11. 掌握检查

1. 为什么 `source_event_id` 和 `alert_id` 都需要唯一约束，它们各自保护什么？
2. 数据库事务提交成功但 Kafka offset 提交前进程崩溃，恢复后会走哪条代码路径？
3. 如果移除状态机、允许任意 `setStatus`，重试和并发可能造成哪些错误？
4. `{}` 与“引用不存在 alertId 的合法 JSON”为什么分别直达 DLT和延迟 DLT？
5. 为什么当前 listener 事务内不应该执行 Prometheus、Loki 或模型调用？

<details>
<summary>参考答案</summary>

1. `source_event_id` 防同一事件重放，`alert_id` 保证一条聚合告警最多启动一个诊断；两者语义不同。
2. Kafka 重放同一 eventId，`findBySourceEventId` 找到任务并直接返回；即使并发竞争，唯一约束仍阻止第二条任务。
3. 可能跳过证据阶段、从成功回到处理中、用迟到失败覆盖成功、时间字段与状态不一致。
4. `{}` 缺必要字段，是永久 schema 错误；不存在的 alertId 通过 schema 校验但触发数据库外键错误，被归为可能恢复的异常，按 1/2/4 秒重试后 DLT。
5. 慢网络调用会长期占用数据库连接和事务，扩大锁范围、降低并发并增加回滚成本；本阶段事务只创建任务和首进度。

</details>

## 12. 扩展练习

1. **初级，30–45 分钟**：增加 DLT 消息计数和最近异常类型查询；用 Micrometer 测试验证计数。难度：低。
2. **中级，60–90 分钟**：用两个线程同时消费同一 eventId，观察唯一约束冲突与 listener 重试收敛，并增加稳定集成测试。难度：中。
3. **高级，2–3 小时**：用 retry topic 替换阻塞 backoff，对比同分区后续消息延迟、顺序和主题复杂度。难度：高。

这些练习不自动加入当前范围，只有用户明确选择后才实施。
