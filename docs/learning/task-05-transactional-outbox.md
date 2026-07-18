# Task 05：Transactional Outbox 与 Kafka 可靠投递

## 1. 阶段目标

本阶段解决“告警已经写入 PostgreSQL，但发送 Kafka 时进程崩溃，导致诊断链路永远不知道这条告警”的双写一致性问题。Task 4 的输入仍是 Alertmanager Webhook；Task 5 的输入是其中首次被接受的告警，输出是 `alert.accepted.v1` Kafka 事件。Task 6 将消费该事件并创建诊断任务，本阶段不提前实现消费者。

依赖包括 Task 3 的告警模型、Task 4 的接入/抑制决策、Task 2 的 PostgreSQL/Flyway/Kafka 基础设施。成功标准是：告警与 Outbox 同事务落库；Kafka 确认后才标记已发布；失败可重试；同一服务使用稳定分区键；本地主题为 6 分区。

## 2. 完成内容

关键新增文件：

- `event/dto/AlertAcceptedEvent.java`：定义稳定事件契约与唯一 `eventId`。
- `event/entity/OutboxEventEntity.java`：映射 `outbox_event`，保存业务事件和发布状态。
- `event/repository/OutboxEventRepository.java`：用 `FOR UPDATE SKIP LOCKED` 领取待发布记录。
- `event/service/OutboxPublisherService.java`：发布能力接口。
- `event/service/impl/OutboxPublisherServiceImpl.java`：每 500ms 批量投递并处理 ACK/失败。
- `event/config/KafkaTopics.java`、`KafkaConfiguration.java`：集中定义主题并创建 6 分区主题。
- `support/TestInfrastructureConfiguration.java`：为完整上下文测试共享隔离的 PostgreSQL、Redis、Kafka。

`AlertIngestionServiceImpl` 的 `ACCEPTED` 分支现在先保存 `alert`，再保存引用其主键的 Outbox 事件，两次写入受同一个 `@Transactional` 边界保护。event 模块按项目统一 MVC 分层组织；它是后台发布模块，没有 HTTP 入口，所以不创建空的 controller。

本阶段未实现 Kafka 消费、诊断任务状态机、重试主题和死信主题，它们属于 Task 6。也未声称吞吐量和延迟，因为尚未执行 Task 14 的可复现压测。

## 3. 执行流程

一次首次告警的真实路径如下：

1. HTTP 工作线程进入 `AlertWebhookController.receive`，完成请求校验并调用 `AlertIngestionService.ingest`。
2. `AlertIngestionServiceImpl` 计算指纹并通过 Redis Lua 获得 `ACCEPTED`。Redis 是事务外网络调用，不参与 PostgreSQL 本地事务。
3. Spring 开启 PostgreSQL 事务，保存 `alert`；由于主键使用 IDENTITY，此时获得 `alertId`。
4. 生成随机 UUID `eventId`，以 `alertId/service` 构建 Outbox，并在同一事务保存；任一数据库写入失败，两者一起回滚。
5. HTTP 请求返回统一响应；请求线程不等待 Kafka，因此 Kafka 短暂不可用不会拖垮告警入口。
6. 调度线程每 500ms 调用发布器，在新事务中用 `SKIP LOCKED` 领取最多 100 条记录。
7. 发布器以 `service` 为 key、JSON payload 为 value 发送 `alert.accepted.v1`，最多等待 Kafka ACK 3 秒。
8. ACK 成功后设置 `published_at` 并随事务提交；失败则保持为空，下一轮重新领取。

```mermaid
sequenceDiagram
    participant AM as Alertmanager
    participant C as AlertWebhookController
    participant S as AlertIngestionServiceImpl
    participant R as Redis Lua
    participant PG as PostgreSQL
    participant P as OutboxPublisherServiceImpl
    participant K as Kafka

    AM->>C: POST Webhook
    C->>S: ingest(alert)
    S->>R: 去重与限流
    R-->>S: ACCEPTED
    rect rgb(235, 245, 255)
        Note over S,PG: 同一个 PostgreSQL 本地事务
        S->>PG: INSERT alert
        S->>PG: INSERT outbox_event
    end
    S-->>C: accepted(alertId)
    C-->>AM: 统一成功响应
    Note over P: 独立调度线程，每 500ms
    P->>PG: SELECT ... FOR UPDATE SKIP LOCKED LIMIT 100
    P->>K: send(topic, service, payload)
    alt broker ACK
        K-->>P: success
        P->>PG: UPDATE published_at
    else 超时或失败
        K-->>P: exception
        Note over P,PG: 保持 published_at 为空，等待重试
    end
```

## 4. 核心知识点

### 4.1 Transactional Outbox

直觉上，Outbox 是“和业务数据放在同一个数据库事务里的发件箱”。精确定义是：业务事务只提交业务行和待发布事件行，事务提交后再由独立发布器把事件转发到消息系统。它避免数据库提交成功、Kafka 发送失败造成的永久丢失，也避免 Kafka 先成功、数据库后回滚造成的幽灵事件。

本项目的事务入口是 `AlertIngestionServiceImpl.ingest`。不采用 XA/两阶段提交，因为 Kafka 与 PostgreSQL 的分布式事务复杂、耦合高，对一个月学习项目没有必要。Outbox 的代价是事件不是瞬时发布，需要轮询表、清理历史数据，并接受至少一次投递。

### 4.2 `eventId` 与至少一次投递

`eventId` 是每个业务事件的 UUID，不等于数据库自增 id，也不等于告警 id。发布器可能在“Kafka 已收到，数据库尚未提交 `published_at`”时崩溃，恢复后会再次发送同一事件。Task 6 的消费者必须以 `eventId` 做幂等判断，才能把至少一次投递转化为业务上的一次生效。

### 4.3 Kafka key 与分区顺序

Kafka 只保证同一分区内有序。本项目使用 `service` 作为 key，使同一服务的告警稳定进入同一分区，便于后续按服务维持诊断顺序；不同服务可分散到 6 个分区并行处理。6 分区不是性能结论，只是当前本地并行度配置，最终容量要经压测验证。

### 4.4 `FOR UPDATE SKIP LOCKED`

`FOR UPDATE` 锁住本轮领取的行；`SKIP LOCKED` 让其他发布实例跳过这些行继续领取，而不是等待同一批记录。这样多个实例可并行扫描一个 Outbox 表。当前实现把数据库锁持有到 Kafka ACK 完成，这是简单且易证明的方案，但 broker 变慢时会延长锁持有时间；生产规模扩大后可采用 claim 状态/租约字段缩短事务。

### 4.5 ACK、超时与状态更新

`KafkaTemplate.send(...).get(3, SECONDS)` 明确等待 broker 结果。只有 future 成功才调用 `markPublished()`；异常只记录警告，不修改状态。线程被中断时恢复中断标志并停止本批次，避免吞掉 JVM 的停止信号。

## 5. 关键代码讲解

`AlertIngestionServiceImpl.saveAcceptedAlert` 决定一致性：

```java
AlertEntity savedAlert = alertRepository.save(new AlertEntity(fingerprint, alert));
outboxEventRepository.save(OutboxEventEntity.alertAccepted(savedAlert.id(), alert.service()));
```

它位于带 `@Transactional` 的公共 `ingest` 调用链内。Outbox 工厂只接收标量 `alertId/service`，因此 event 模块不依赖 alert 模块实体，减少模块耦合。

`OutboxEventRepository.claimUnpublished` 只返回 `published_at is null` 的记录，并限制 100 条。`OutboxPublisherServiceImpl.publishPending` 在事务中同步等待 ACK，成功后的实体脏检查会把 `published_at` 写回数据库。失败路径没有 `markPublished`，测试通过 Mockito 明确验证这一点。

测试保护关系：

- `AlertIngestionServiceImplTest`：只有 `ACCEPTED` 写告警和 Outbox；重复告警只写 occurrence；限流不落库。
- `OutboxEventEntityTest`：直接证明初始 `publishedAt` 为空，标记后非空，并验证实体与 alert 类型解耦。
- `AlertAcceptedEventTest`：两次创建得到不同 `eventId`，payload 保留路由字段。
- `OutboxPublisherServiceImplTest`：ACK 后标记、Kafka 失败不标记、第二轮不重复发送、topic/key/value 正确。
- `InfrastructureTest`：真实 PostgreSQL 同时出现 alert/outbox，Flyway 表与中文注释完整；真实 Kafka 中主题存在且为 6 分区。

## 6. 设计取舍

当前选择“数据库 Outbox + 定时轮询 + 同步 ACK”。它优先满足小巧、可解释和可靠：无需引入 Debezium/Kafka Connect，也无需维护第二套 CDC 基础设施。与“业务代码直接双写数据库和 Kafka”相比，它消除了永久丢失窗口；与 XA 相比，它更容易部署和恢复。

成本是最多 500ms 的轮询等待、Outbox 表增长、可能重复消息，以及 Kafka 故障时数据库锁持有变长。一个月项目阶段这些成本可控。真实大型系统可能使用 Debezium CDC 捕获 Outbox、按状态分片轮询、独立发布进程、重试退避和归档分区表；是否采用取决于流量、延迟目标和运维能力，而不是技术越多越好。

MVC 方面，event 是后台模块：service 接口声明能力，service/impl 放实现，repository 负责持久化，entity 映射表，dto 定义事件契约，config 管理 Kafka。没有 HTTP 请求，所以省略 controller 是有意边界，不是漏层。

## 7. 高并发、可靠性与 AI 意义

- 并发：6 个 Kafka 分区提供按 service 路由后的并行基础；`SKIP LOCKED` 支持多个发布器实例互不阻塞地领取不同记录。
- 背压：当前每轮最多 100 条、单条最多等待 3 秒，限制单次工作量，但还没有队列积压告警和自适应退避。
- 一致性：告警与 Outbox 原子提交，Kafka 投递语义为至少一次，不承诺 exactly-once。
- 恢复：Kafka 失败时行保持未发布；调度器下轮自动重试。当前没有最大重试次数和死信策略。
- 可观测性：现在只有失败日志，Outbox backlog、发布耗时、失败计数将在后续可观测性任务补充。
- AI 意义：本阶段不调用模型，但它保证每条被接受告警最终有机会触发诊断。若事件可靠性不足，后续 RAG 和 AI 再准确也不会被执行。

## 8. 问题与排查过程

1. **RED 阶段缺少发布器类型**：首次运行 `OutboxPublisherServiceImplTest,AlertIngestionServiceImplTest` 时编译失败，证明测试确实先于实现。补最小 entity/repository/service/config 后转绿。
2. **完整上下文缺少 `ObjectMapper` Bean**：早期发布器构造器注入 `ObjectMapper`，当前依赖组合没有提供该 Bean。由于 payload 只包含 UUID 字符串、Long、String，本阶段改为发布器私有 Jackson mapper，避免为了简单序列化扩大配置面。若事件出现时间/自定义类型，应改为显式共享配置。
3. **启动测试排除 DataSource 后回归失败**：Task 1 的 `OpsPilotApplicationTest` 排除了 DataSource；Task 5 引入真实 Repository 依赖后，上下文报 `No qualifying bean of type AlertRepository`。根因不是生产代码，而是测试构造了不完整应用。最终创建共享 `TestInfrastructureConfiguration`，让启动测试和基础设施测试都使用隔离容器，防止回归。
4. **event 目录最初是扁平结构**：按用户确认的统一 MVC 规则迁移到 dto/entity/repository/service/serviceImpl/config，并把规则写入总目标，避免后续模块再次漂移。
5. **发布状态断言不够直接**：审计时发现仅验证 `markPublished()` 被调用。新增 `OutboxEventEntityTest`，测试先因 API 不存在而失败，再实现解耦工厂和状态访问后转绿。

## 9. 测试与验证

环境：Windows 宿主机；Alibaba Dragonwell 21.0.10；远端 CentOS Stream 9；Docker 29.3.0；Docker 可用内存约 1674MB；Testcontainers 2.0.2。镜像为 `pgvector/pgvector:pg17`、`redis:7-alpine`、`apache/kafka:4.0.0`。Docker API 通过测试期间的 SSH 临时隧道访问。

实际命令与结果：

```text
mvn -B -Dtest=OutboxPublisherServiceImplTest,AlertIngestionServiceImplTest test
Tests run: 6, Failures: 0, Errors: 0, Skipped: 0

mvn -B -Dtest=AlertAcceptedEventTest,OutboxPublisherServiceImplTest,AlertIngestionServiceImplTest test
Tests run: 7, Failures: 0, Errors: 0, Skipped: 0

mvn -B -Dtest=OutboxEventEntityTest test
BUILD FAILURE（预期 RED：新 API 尚不存在）

mvn -B -Dtest=OutboxEventEntityTest,AlertIngestionServiceImplTest test
Tests run: 4, Failures: 0, Errors: 0, Skipped: 0

mvn -B test
Tests run: 21, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS，Total time: 31.756 s
```

完整回归覆盖 Web 校验、指纹、Redis 抑制、告警持久化、Outbox、应用上下文、Flyway、中文注释及 Kafka 主题。尚未验证：进程在 ACK 与数据库提交之间崩溃的故障注入、多实例并发领取、长期积压恢复速度、真实吞吐和 P95/P99。

## 10. 面试讲解

### 60 秒项目讲解

“OpsPilot 接收 Alertmanager 告警后，不能直接在同一段代码里先写 PostgreSQL 再发 Kafka，因为任一步失败都会产生不一致。我采用 Transactional Outbox：首次告警和待发布事件在一个本地事务提交，请求无需等待 Kafka。后台每 500ms 用 `FOR UPDATE SKIP LOCKED` 领取最多 100 条事件，以 service 为 Kafka key 投递到 6 分区主题，并等待最多 3 秒 ACK；确认后才写 `published_at`，失败保留待重试。这提供至少一次投递，事件带 UUID eventId，下一阶段消费者据此幂等。当前完整回归 21 个测试通过，但吞吐和延迟仍等待压测，不能提前写进简历。”

### 面试问题与参考回答

1. **为什么不能数据库提交后直接发 Kafka？** 进程可能在两步之间崩溃，数据库已有告警但 Kafka 永久缺失。反过来先发 Kafka 也会产生数据库不存在的幽灵事件。
2. **Outbox 是否提供 exactly-once？** 不提供。ACK 成功后、`published_at` 提交前崩溃会重复发送，因此是至少一次；消费者必须按 `eventId` 幂等。
3. **为什么使用 `service` 作为 key？** Kafka 对同一分区内有序；同一 service 稳定路由到同一分区，同时不同服务可并行。
4. **`SKIP LOCKED` 有什么作用？** 多个发布实例竞争时，后来的事务跳过已锁行，领取其他事件，减少等待和重复处理。
5. **同步等 ACK 会不会降低性能？** 会增加锁持有时间和单批耗时，但状态语义最清晰。本阶段用批量上限和 3 秒超时限制风险；规模扩大后可用 claim/lease 或 CDC。

追问一：**Kafka 已成功但数据库更新失败怎么办？** 记录仍未发布，下一轮会重发；下游依赖 eventId 去重。不能通过先标记来避免重复，因为那会重新引入丢消息窗口。

追问二：**Outbox 表持续增长怎么办？** 生产系统应对已发布记录按时间归档/删除，监控 backlog 和最老未发布时间；大规模时可分区表或 CDC。本任务未实现清理，避免提前扩大范围。

可以写入简历的事实：实现了同事务 Outbox、SKIP LOCKED 批量发布、Kafka key 路由、ACK 后标记及 Testcontainers 集成测试。必须等待实测的内容：每秒吞吐、P95/P99、积压恢复速度、零丢失故障演练结果。

## 11. 掌握检查

1. 为什么 `eventId` 不能直接用 `alertId`？
2. 从 `AlertWebhookController` 到 Kafka，哪两处发生网络调用，哪一段属于 PostgreSQL 事务？
3. 如果移除 Outbox、改为数据库保存后直接发送 Kafka，会出现哪两个失败窗口？
4. 两个发布器实例同时轮询时，`SKIP LOCKED` 如何影响它们？
5. 如何诊断 `outbox_event` 大量积压：先看哪些数据和外部状态？

<details>
<summary>参考答案</summary>

1. 一个告警聚合可能产生多个不同业务事件；eventId 标识事件投递，alertId 标识聚合，语义不同。
2. Redis Lua 和 Kafka send 是外部网络调用；`alert` 与 `outbox_event` 两次 PostgreSQL 写入处于 `ingest` 的本地事务中。发布器另有自己的数据库事务。
3. 数据库成功/Kafka 失败会丢事件；Kafka 成功/数据库事务回滚会产生幽灵事件。
4. 第一实例锁住的行会被第二实例跳过，第二实例继续领取其他未发布行；减少锁等待，但仍需消费者幂等处理崩溃重试。
5. 先查未发布数量、最老 `created_at`、失败日志、Kafka broker/网络状态，再看发布耗时、数据库锁与调度线程是否存活。

</details>

## 12. 扩展练习

1. **初级，30 分钟**：增加 Outbox backlog 和最老事件年龄查询；验证方式是插入未发布行后断言统计值。
2. **中级，60–90 分钟**：启动两个发布器并并发领取，验证同一批行不被两个事务同时处理；需要真实 PostgreSQL 集成测试。
3. **高级，2–3 小时**：故障注入“Kafka ACK 后、数据库提交前崩溃”，在 Task 6 消费端证明 eventId 幂等；验证最终只创建一个诊断任务。

这些练习不是当前项目范围，只有明确选择后才实施。
