# OpsPilot AI 智能运维诊断平台设计

## 1. 项目目标

OpsPilot 是一个基于 Spring Boot 4、Java 21 和 Spring AI 2 的高并发 AI 智能运维诊断平台。项目面向 Java 后端与 AI 应用开发岗位，用一个可稳定演示的故障闭环同时展示高并发接入、异步事件处理、缓存治理、可靠消息、RAG、Agent 工具调用、流式交互和全链路可观测性。

核心演示链路：制造服务故障，Prometheus 触发告警，系统通过 Kafka 削峰，检索运行手册和历史故障，调用 Prometheus 与 Loki 的只读工具采集证据，最后输出带出处的根因候选、置信度和处置建议。

项目计划在 AI 编程辅助下用一个月完成。目标是形成可运行、可测试、可压测、可讲解的纵向闭环，而不是建设完整的企业运维平台。

## 2. 设计原则

- 采用模块化单体，优先保证业务闭环和交付质量。
- 模块通过明确接口和领域事件协作，为后续拆分服务保留边界。
- 所有业务模块统一使用 Spring MVC 分层：`controller`、`service` 接口、`service/impl` 实现、`repository`、`entity`、`dto`、`exception`、`config`、`support`；无 HTTP 入口的后台模块可省略 `controller`。
- 关系数据库统一使用 MyBatis/MyBatis-Plus：单表 CRUD、主键查询和简单条件查询使用 MyBatis-Plus `BaseMapper`/Wrapper；关联、聚合、批量和带锁语义的复杂 SQL 使用 MyBatis XML。项目不混用 JPA/Hibernate。Spring AI PgVectorStore 作为向量基础设施适配器保留，不承担业务关系表 ORM。
- 关键业务类、事务边界、状态决策、缓存和消息语义使用中文注释说明约束，避免只有字面翻译的无效注释。
- Agent 仅执行只读诊断工具，不自动重启、扩容或执行 Shell。
- AI 结论必须关联实际指标、日志或知识库出处；证据不足时明确说明。
- 模型是受保护的昂贵下游，系统通过削峰、限流、缓存和降级维持可用性。
- 所有性能数字以实际压测为准，不在简历中使用未经验证的数据。

## 3. 总体架构

系统由六个业务模块组成。

### 3.1 告警接入

接收 Alertmanager Webhook，完成请求校验、字段标准化和告警指纹生成。指纹由服务、环境、告警规则和稳定标签共同计算。

### 3.2 事件中心

使用 Redis 原子操作进行告警去重、时间窗口计数、风暴合并和热点状态缓存。首次告警通过 Outbox 可靠写入 Kafka，Kafka 承担突发流量削峰。

### 3.3 诊断引擎

消费告警事件并维护诊断状态机，依次执行证据采集、知识检索、模型推理和报告持久化。该模块负责超时、重试、幂等和失败补偿。

### 3.4 AI Agent

使用 Spring AI 编排单 Agent 诊断流程。Agent 可调用 Prometheus 查询、Loki 日志检索和服务元数据查询工具。所有工具仅开放预定义只读操作，并限制参数范围和执行时间。

### 3.5 RAG 知识库

导入 Markdown 和 PDF 格式的运行手册及历史故障报告，完成解析、分块、向量化、检索和来源引用。首个版本采用向量检索；混合检索与重排属于增强项。

### 3.6 诊断工作台

展示告警状态、诊断阶段、证据链、根因候选、置信度、处置步骤和引用来源。后端通过 SSE 推送进度，并支持客户端按事件序号断线续传。

```mermaid
flowchart LR
    P["Prometheus / Alertmanager"] --> A["告警接入"]
    A --> K["Kafka"]
    K --> D["诊断引擎"]
    D --> G["AI Agent"]
    G --> M["Prometheus 查询工具"]
    G --> L["Loki 日志工具"]
    G --> R["RAG 知识库"]
    D --> DB["PostgreSQL / pgvector"]
    D --> S["SSE 工作台"]
    A <--> C["Redis 去重 / 限流 / 缓存"]
```

## 4. 核心数据流

1. Alertmanager 将告警发送至 Webhook。
2. 接入模块生成稳定指纹，并通过 Redis 原子脚本完成去重和频率计数。
3. 重复告警更新发生次数和最后出现时间，不再次触发模型诊断。
4. 首次告警在同一数据库事务中写入告警记录和 Outbox 事件。
5. Outbox 发布器将事件投递至 Kafka；事件按服务标识分区，使同一服务有序、不同服务并行。
6. 消费者使用事件 ID 和数据库唯一约束创建幂等诊断任务。
7. 诊断引擎查询指标和日志，检索相关运行手册，将压缩后的证据交给模型推理。
8. 每个阶段持久化进度事件并通过 SSE 推送。
9. 最终结果以结构化格式保存，包括根因候选、证据、置信度、处置步骤和引用来源。

### 4.1 数据访问约束

- `entity` 只表达表字段与必要的状态行为，通过 `@TableName`、`@TableId`、`@TableField` 完成显式映射，不建立 ORM 对象关联；外键使用 `Long`/`UUID` 字段表达。
- `repository` 是 MVC 的数据访问层，同时也是 MyBatis Mapper；简单查询可以在接口默认方法中组合 Wrapper，复杂 SQL 必须放在 `src/main/resources/mapper/**` 并写清锁和事务语义。
- PostgreSQL `jsonb`、`uuid` 使用共享 TypeHandler，避免每个模块重复序列化逻辑。
- MyBatis 没有脏检查：领域对象发生持久化状态变化后，ServiceImpl 必须显式调用 `updateById` 或 Mapper 更新语句；事务边界仍由 Spring `@Transactional` 管理。
- Flyway SQL 是库表结构、唯一约束、外键和中文注释的唯一事实来源，MyBatis 注解不负责建表。

## 5. 高并发与一致性策略

- Webhook 当前使用 Redis Lua 秒级固定窗口限流；请求主体限制大小，并设置短超时。
- Redis 在短时间窗口内合并相同指纹的告警风暴，避免重复排队。
- 一次接入请求只执行一次 Redis 决策；PostgreSQL 连接异常、死锁等瞬时故障最多尝试 3 次，每次使用新事务。Redis 判为重复但数据库缺少主告警时恢复 Alert 与 Outbox。
- Kafka 吸收突发流量，消费者并发度与分区数受配置控制。
- 模型调用使用独立信号量或隔离线程池，严格限制并发数。
- 相同检索请求按规范化查询指纹进行短期缓存。
- 告警、Outbox 事件和诊断任务分别使用唯一约束保证幂等。
- 诊断状态只能按状态机合法迁移，防止重试造成状态回退或重复完成。
- SSE 事件具有单调递增序号，重连后可从最后确认位置继续读取。

## 6. 失败处理与降级

- 临时网络错误采用带抖动的指数退避，并限制最大重试次数。
- 超过重试次数或不可恢复的消息进入死信主题，并记录失败原因。
- 模型超时或熔断时，系统生成不含模型推断的规则化证据报告。
- Prometheus 或 Loki 不可用时，结果标记对应证据缺失，不伪造数据。
- RAG 未达到最低相关性阈值时，明确显示知识库证据不足。
- Redis 短暂不可用时，接入链路停止依赖去重优化，但仍通过数据库唯一约束避免持久化重复数据。
- 使用 `traceId`、`alertId` 和 `diagnosisId` 关联日志、指标和任务记录。

## 7. 功能范围

### 7.1 必须完成

- Alertmanager Webhook 告警接入。
- Redis 告警指纹去重和滑动窗口限流。
- Outbox 可靠事件发布、Kafka 异步诊断和幂等消费。
- Prometheus 指标查询和 Loki 日志检索工具。
- Markdown/PDF 运维文档入库。
- 向量检索及回答来源引用。
- 单 Agent 分步骤诊断。
- SSE 实时诊断进度。
- 诊断记录、用户反馈和历史查询。
- OpenTelemetry、Prometheus 指标和 Grafana 面板。
- k6 压测报告及优化前后对比。
- 一个可稳定复现的故障场景，首选接口延迟升高或数据库连接池耗尽。
- Docker Compose 一键启动开发和演示环境。

### 7.2 有余力再做

- 多模型路由、熔断和模型降级。
- 混合检索、重排和扩展 RAG 评测集。
- 更复杂的告警风暴聚合。
- k3s 部署。
- 第二种故障场景。

### 7.3 明确不做

- 多 Agent 协作。
- 自动重启、扩容、配置修改或 Shell 执行。
- 完整 CMDB、工单和权限审批系统。
- 为展示技术而拆分微服务。
- 复杂前端或移动端。
- 模型训练或微调。

## 8. 数据与接口约束

核心实体包括 `Alert`、`AlertOccurrence`、`DiagnosisTask`、`DiagnosisEvidence`、`DiagnosisResult`、`ProgressEvent`、`KnowledgeDocument`、`KnowledgeChunk` 和 `OutboxEvent`。

诊断任务状态限定为 `PENDING`、`COLLECTING_EVIDENCE`、`RETRIEVING_KNOWLEDGE`、`REASONING`、`SUCCEEDED`、`DEGRADED` 和 `FAILED`。终态不可回退。

模型输出采用受约束的结构化 schema；解析失败视为可重试错误。外部查询工具只接受服务名、受控时间范围和预定义查询模板，不接受模型生成的任意 PromQL、LogQL 或命令文本。

## 9. 测试策略

- 单元测试覆盖告警指纹、诊断状态机、文本分块和降级决策。
- PostgreSQL、Redis 和 Kafka 集成测试使用 Testcontainers。
- 契约测试模拟 Alertmanager、Prometheus、Loki 和模型响应。
- 故障测试覆盖模型超时、Kafka 重复消息、Redis 不可用和 SSE 断线重连。
- 建立约 30 个问题的 RAG 评测集，统计检索命中率和引用准确率。
- 使用 k6 分别执行正常流量和告警风暴场景。

## 10. 验收指标

以下为目标值，最终文档和简历使用实测结果替换：

- Webhook 接入单机达到 1,000 QPS。
- 不包含异步诊断的 Webhook 接口 P95 低于 100 ms。
- 重复告警削减率高于 90%。
- Kafka 重复投递不产生重复诊断任务。
- 实际模型并发始终不超过配置阈值。
- RAG 引用准确率达到 85% 左右。
- 模型或观测数据源故障时可进入明确的降级终态，并在依赖恢复后继续处理新任务。

## 11. 四周交付计划

### 第一周：基础设施与告警链路

- 建立 Spring Boot 模块化工程。
- 配置 PostgreSQL、Redis、Kafka 和 Docker Compose。
- 完成 Webhook、指纹去重、Outbox、Kafka 消费和状态机骨架。
- 建立 Testcontainers 集成测试。

### 第二周：RAG 与诊断工具

- 完成文档解析、分块、向量化和入库。
- 实现 Prometheus 与 Loki 只读工具。
- 定义结构化诊断结果和引用来源。
- 建立基础 RAG 评测集。

### 第三周：Agent 与工作台

- 实现单 Agent 诊断编排。
- 加入超时、重试、熔断和降级。
- 实现 SSE 进度推送及简洁工作台。
- 打通可重复的完整故障演示。

### 第四周：工程化与项目包装

- 执行 k6 压测并完成针对性优化。
- 完成 OpenTelemetry、Prometheus 和 Grafana 可观测性。
- 固化 Docker Compose 一键演示环境。
- 输出架构图、演示视频、压测报告、简历描述和面试讲解材料。

若进度不足，依次移除 k3s、第二故障场景、重排和多模型路由；告警到诊断结论的核心闭环不得移除。

## 12. 完成定义

用户可通过一条明确命令制造示例服务故障，并在工作台观察告警进入、去重、排队、证据采集、知识检索、模型推理和诊断结论的完整过程。项目可通过 Docker Compose 在新环境启动，自动化测试通过，压测报告包含环境、数据、瓶颈、优化措施和优化前后对比，所有 AI 结论均能追溯到实际证据或明确标记证据不足。
