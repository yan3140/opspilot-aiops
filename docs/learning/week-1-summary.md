# 第一周学习总结：从工程启动到可靠告警事件

## 本周交付结果

第一周完成 Task 1–5，形成了第一条可运行的纵向链路：Spring Boot 应用能够启动，基础设施和九张核心表可重复创建，Alertmanager Webhook 可以校验告警，稳定指纹将同一问题归并，Redis Lua 原子完成限流与去重，PostgreSQL 瞬时故障可有限重试，Redis 已判重但数据库为空时能够恢复告警与 Outbox，后台发布器最终把事件发送到 Kafka。

这不是 AI 诊断闭环的终点。当前事件停在 `alert.accepted.v1`，第二周将从 Kafka 消费开始创建诊断任务，再采集指标、日志和知识证据。

## Task 1–5 的端到端数据流

```mermaid
flowchart LR
    A["Task 1<br/>Spring Boot 4 / Java 21"] --> B["Task 2<br/>PostgreSQL / Redis / Kafka / Flyway"]
    B --> C["Task 3<br/>IncomingAlert / Fingerprint / AlertEntity"]
    C --> D["Task 4<br/>Webhook / Redis Lua / MVC Service"]
    D --> E["Task 5<br/>Transactional Outbox / Kafka"]
    E --> F["Task 6<br/>诊断任务状态机（下一周）"]

    AM["Alertmanager"] --> D
    D -->|"ACCEPTED"| PG[("alert + outbox_event")]
    D -->|"DUPLICATE"| OCC[("alert_occurrence")]
    D -->|"RATE_LIMITED"| RESP["HTTP 429"]
    PG --> PUB["Outbox Publisher"]
    PUB --> K["alert.accepted.v1"]
```

一次请求背后的因果关系是：

1. Task 1 的启动类和配置层级让后续组件能由 Spring 自动装配；Java 21 是编译和运行基线，虚拟线程只是并发工具，不是性能结论。
2. Task 2 用 Flyway 把数据库结构变成可版本化事实，用 Testcontainers 保证测试不依赖手工初始化状态；pgvector 为后续 RAG 预留向量存储能力。
3. Task 3 先规范化标签再计算 SHA-256 指纹，使“同一故障”的判定稳定。没有稳定指纹，Task 4 的去重 key 会漂移，数据库聚合也会失真。
4. Task 4 把高频竞争前移到 Redis Lua：限流计数、指纹计数和 TTL 在 Redis 单线程脚本中原子执行。只有 `ACCEPTED` 进入主告警表，`DUPLICATE` 记录 occurrence，`RATE_LIMITED` 立即返回。
5. Task 5 处理两层可靠性：接入层只执行一次 Redis 决策，数据库动作通过独立事务 ServiceImpl 对瞬时故障最多尝试 3 次；若上游重发被 Redis 判为重复但数据库无记录，则恢复创建 alert/outbox。随后告警和 Outbox 同事务提交，请求线程不依赖 Kafka；后台等 broker ACK 后才标记发布。Kafka 重复投递通过唯一 eventId 留给 Task 6 幂等消费。

## 技术能力串联

### Java 与 Spring

- 使用 Java 21、record 值对象、switch 分支和不可变事件 DTO 表达清晰状态。
- 理解 Spring Boot Parent/BOM、自动配置条件、profile 与外部环境变量优先级。
- 统一采用 MVC 目录：controller、dto、service 接口、service/impl、repository、entity、exception、config、support。后台 event 模块没有 HTTP controller，但其他层职责一致。
- 用 `@Transactional` 明确 PostgreSQL 事务边界；通过独立 ServiceImpl 保证每次重试获得新事务，并认识到 Redis 调用和 Kafka 调用不自动加入本地事务。

### 数据与一致性

- PostgreSQL 用唯一索引、JSONB、外键和中文表/字段注释保存精简模型。
- Flyway 把 schema 迁移与应用启动绑定，空库可重复重建九张核心表。
- 稳定指纹连接了 API 输入、Redis key、数据库唯一性和重复告警聚合。
- Transactional Outbox 把跨系统双写改成一次本地事务加异步转发，语义为至少一次，而非 exactly-once。
- 有限数据库重试只覆盖连接异常、死锁等瞬时故障；100ms、300ms 退避后最多共 3 次，非瞬时异常快速失败。

### 消息与并发

- Kafka 主题 `alert.accepted.v1` 配置为 6 分区，本地复制因子 1。
- `service` 作为 key，保证同服务消息进入同一分区；不同服务具备并行基础。
- `FOR UPDATE SKIP LOCKED` 使多个发布器可跳过其他事务已领取的行。
- 批次上限 100、500ms 调度和 3 秒 ACK 超时限定单轮工作，但尚未等价于完整背压机制。

### AI 与证据链

本周未调用大模型。Task 2 只准备 pgvector 表，Task 5 只保证诊断触发事件可靠。这样做的意义是先建立可信数据入口：后续 AI 结论必须关联真实 alertId、指标、日志和知识引用。如果入口会丢事件或指纹不稳定，RAG 与模型效果无法被可靠评价。

### 测试与可观测性

- 遵循 RED→GREEN→REFACTOR：先观察类型/行为缺失导致的正确失败，再写最小实现。
- 单元测试验证指纹、分支决策、事件契约、ACK/失败；MockMvc 验证 HTTP；Testcontainers 验证真实 Redis Lua、Flyway、PostgreSQL 和 Kafka。
- Task 5 最终全量回归：30 个测试，0 失败、0 错误、0 跳过；包含真实 Redis/PostgreSQL 不一致恢复集成测试。
- 已有失败日志和 Actuator/Prometheus 基础配置，但业务指标、trace 和 Grafana 面板尚未实现，不能把“可观测”写成已完成能力。

## 本周最重要的设计认识

第一，边界比技术数量重要。模块化单体已经足以清楚表达 Web 接入、告警业务和后台事件发布；当前没有必要拆微服务。

第二，原子性必须明确属于哪个系统。Redis Lua 只能保证 Redis 内部原子，`@Transactional` 只能保护 PostgreSQL，Kafka ACK 只说明 broker 接受消息。Outbox 正是连接这些边界的可靠性模式，但仍需消费者幂等闭环。

数据库重试也必须尊重边界：不能把 Redis Lua 一起重试，否则会重复增加计数；不能在已经回滚的同一事务里继续尝试，因此接入编排与事务持久化必须拆成两个 Spring Bean。

第三，“小而精”不是少建表，而是每张表职责单一且关联清楚。主告警、发生明细、Outbox、诊断任务、证据、结果、进度、知识文档、知识分块九张表覆盖计划链路，同时避免为未实现功能预建复杂中间表。

第四，测试环境必须代表真实应用。Task 5 后 Repository 成为启动必需依赖，原来排除 DataSource 的上下文测试随即失真；共享 Testcontainers 配置修复了这个问题。测试如果删掉关键依赖，即使“绿”也不能证明应用能启动。

## 仍然薄弱或未经验证的知识点

- Kafka 消费端幂等、offset 与数据库事务的协调尚未实现。
- 数据库有限重试已通过单元测试覆盖，Redis/PostgreSQL 缺失恢复已通过真实容器验证，但尚未真实断开 PostgreSQL 做端到端故障注入，也未验证恢复分支的并发唯一约束竞争。
- ACK 后、`published_at` 提交前崩溃的重复消息只做了设计分析，尚未故障注入。
- 多发布器实例的 `SKIP LOCKED` 并发行为尚未做双线程集成测试。
- Outbox 积压指标、告警、归档和清理策略尚未实现。
- Redis、PostgreSQL、Kafka 的生产级认证、TLS、高可用和备份不在当前本地环境范围。
- pgvector 检索召回率、分块策略、Embedding 模型和引用质量要到 Task 8 验证。
- 没有 k6 压测，因此吞吐、P95/P99、最大并发均不可写入简历。

## 综合故障推演

场景：Alertmanager 收到 HTTP 200，PostgreSQL 中存在 alert 与 outbox_event；Kafka 短暂不可用 30 秒，恢复后诊断消费者发现同一个 eventId 收到两次。

参考分析：

1. HTTP 200 合理，因为告警与 Outbox 已原子持久化，请求不需要等待 Kafka。
2. Kafka 不可用期间 `send().get` 失败，发布器不得设置 `published_at`；应观察未发布数量增长和失败日志。
3. Kafka 恢复后发布成功。如果发布器在收到 ACK 后、数据库提交前崩溃，该行仍为空，恢复后会重发，所以出现相同 eventId 两次符合至少一次语义。
4. Task 6 消费者应在创建诊断任务前，以 eventId 或唯一业务约束做幂等写入；重复消息只确认 offset，不重复创建任务。
5. 若 eventId 不同但 alertId 相同，要先判断它们是否是两个合法业务事件，不能盲目按 alertId 全部去重。
6. 恢复验证应同时检查 Kafka 消费、Outbox published_at、诊断任务唯一性和积压归零，而不是只看一条成功日志。

## 下一周学习重点

第二周从 Task 6 开始，重点是把可靠事件转成可靠诊断任务：

1. 设计诊断任务状态机和合法状态迁移。
2. 实现 Kafka 幂等消费、数据库唯一约束、重试和死信队列。
3. 在 Task 7 受控调用 PromQL/LogQL，建立超时、参数限制和工具契约。
4. 在 Task 8 完成文档解析、分块、Embedding、pgvector 检索和引用返回。

继续遵循每个 Task 独立 RED→GREEN→REFACTOR、完整回归、学习报告、本地提交和强制暂停点。
