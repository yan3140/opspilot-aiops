# Task 02：本地基础设施（已跳过，非完成）

> 状态说明：2026-07-13，用户明确要求暂时跳过 Docker 部署。本报告记录已经完成的测试先行尝试、受阻证据、相关技术的设计意图以及恢复路径；它不是 Task 02 完成报告，不能据此宣称 PostgreSQL、Redis、Kafka、Flyway 或 pgvector 已接入。

## 1. 阶段目标

Task 02 原本要为 OpsPilot 建立可重复启动的本地数据基础设施：PostgreSQL + pgvector 保存业务与向量数据，Redis 支撑去重和限流，Kafka 承接可靠事件流，Flyway 管理 schema 演进，并用 Testcontainers 把这些依赖放入自动化测试。

它位于完整链路中告警接入之前：Task 3 的稳定指纹是纯领域计算，可不依赖容器；但 Task 4 的 Redis 去重、Task 5 的 Outbox/Kafka、Task 8 的 pgvector 都不能把本 Task 当作已完成。

输入是 Task 1 的 Spring Boot/Maven 工程以及实施计划。原定输出为 `compose.yaml`、本地 profile、Flyway 基线迁移和 `InfrastructureTest`。本次实际输出只有本报告和计划中的跳过状态。

## 2. 完成内容

本次没有创建或保留以下计划内实现文件：

- `compose.yaml` 与 `.env.example`；
- `application-local.yml`；
- `V1__baseline.sql`；
- `InfrastructureTest.java`。

测试先行阶段曾临时编写 `InfrastructureTest`，用于启动 PostgreSQL、Redis 和 Kafka，并检查 `SELECT 1`、Redis `PING`、Kafka topic 的创建和删除。该测试在本机没有可用 Docker 运行时而失败；随后已删除临时测试，避免仓库出现一个本机必然失败、又无法完成验证的半成品。

本阶段不包含 Docker Desktop 安装、虚拟机网络暴露、远程 Docker 配置、Compose 部署或替代数据库实现。这些都会改变用户当前明确限定的范围。

## 3. 执行流程

原定的验证链路如下；其中第 1 步实际执行并在 Docker 环境探测处停止。

1. JUnit 启动 Testcontainers 定义的 PostgreSQL、Redis 与 Kafka 容器。
2. Testcontainers 通过 Docker API 创建网络、容器和端口映射。
3. Spring 的 `@ServiceConnection` 把容器连接信息注入测试 ApplicationContext。
4. 测试连接数据库执行 `SELECT 1`，连接 Redis 执行 `PING`，再通过 Kafka AdminClient 创建并删除测试 topic。
5. Flyway 在 PostgreSQL 上执行 `V1__baseline.sql`，使表与 `vector` 扩展成为可验证状态。

```mermaid
flowchart LR
    T[JUnit InfrastructureTest] --> TC[Testcontainers]
    TC --> D[Docker API]
    D --> PG[PostgreSQL + pgvector]
    D --> R[Redis]
    D --> K[Kafka]
    T --> F[Flyway migration]
    F --> PG
```

实际流程在 `TC --> D` 处终止：本机 PATH、Docker Desktop 默认路径和 Podman 均未发现可用运行时，Testcontainers 无法创建任何容器。因此没有发生数据库事务、消息投递、网络调用或模型调用。

## 4. 核心知识点

### 4.1 Docker Compose

Docker Compose 用一个版本化的 YAML 文件描述多个协作服务、网络、卷和 healthcheck。它解决的是“每位开发者手工启动服务、参数不同”的问题。Task 02 原计划让 PostgreSQL、Redis、Kafka、Prometheus、Loki、Grafana 等服务有统一启动方式。

Compose 适合本地开发和演示，不等同于生产编排。生产环境可能使用 Kubernetes、托管数据库或独立的可观测性平台。当前没有 Compose 文件，所以不能声称这些服务存在或可一键启动。

### 4.2 Testcontainers 与 `@ServiceConnection`

Testcontainers 在测试期间用 Docker API 创建短生命周期真实依赖，而不是用内存替身模拟 PostgreSQL、Redis 或 Kafka。它能发现 SQL 方言、序列化协议和 Kafka 管理 API 等真实集成问题。

Spring Boot 的 `@ServiceConnection` 可以从容器对象推导连接地址、端口和凭据，减少硬编码端口。代价是测试必须有可运行的 Docker daemon，启动也比纯单元测试慢。本机缺少这个前提，故正确结果是失败，而不是跳过后伪造通过。

### 4.3 Flyway

Flyway 用带版本号的 SQL 文件管理 schema 演进，例如 `V1__baseline.sql`。它会记录已应用迁移，避免不同环境的表结构靠人工记忆漂移。Task 02 计划在基线中启用 PostgreSQL `vector` 扩展，并创建告警、Outbox、诊断和知识库相关表。

不使用 Flyway 的短期做法是手工建表；代价是 CI、开发机和演示环境无法可靠重建同一 schema。Flyway 本身也需要真实数据库执行，当前尚未验证。

### 4.4 pgvector

pgvector 是 PostgreSQL 扩展，为向量列和相似度检索提供数据库能力。它会在 Task 8 承载知识库 Embedding 的存储与检索，而不是在本阶段实现 RAG 或模型调用。

它的优势是减少早期项目的额外向量数据库运维；代价是大规模向量检索需要关注索引、召回、延迟和数据库资源隔离。当前没有安装扩展，也没有任何检索质量或性能数据。

## 5. 关键代码讲解

没有可保留的 Task 02 业务代码。最关键的“代码级事实”是计划中本应存在的 `InfrastructureTest`：它的价值不是测试 Java 语法，而是要求 PostgreSQL、Redis、Kafka 均能以真实协议被访问。

测试的最小意图可概括为：

```java
assertThat(jdbcTemplate.queryForObject("select 1", Integer.class)).isEqualTo(1);
assertThat(redisTemplate.execute(connection -> connection.ping())).isEqualTo("PONG");
```

前者证明 JDBC 能对真实 PostgreSQL 执行 SQL；后者证明 Redis 连接可用。Kafka 则需要额外验证 AdminClient 的 topic 创建与删除。由于 Docker 环境在容器创建前失败，保留这些断言不会产生有效绿色测试，故没有提交。

## 6. 设计取舍

当前决定是“记录为跳过、保留未勾选步骤”，而非“创建不经验证的配置文件后标为完成”。这符合项目的完成门槛：基础设施任务必须有真实测试证据。

合理替代方案是把虚拟机 Docker daemon 以远程方式提供给宿主机，例如经受控网络连接设置 `DOCKER_HOST`，再运行 Testcontainers。这样能保留真实验证，但需要用户提供连接方式并承担网络与访问控制配置。

另一个替代方案是安装本机 Docker Desktop。它操作更直接，但与用户“Docker 在虚拟机里、暂时不做 Docker 部署”的当前选择不一致。

对一个月学习项目而言，先推进 Task 3 的纯领域模型是合理的；但不能把这种推进扩展为绕过 Redis、Kafka 或数据库行为的“假集成”。真实大型系统还会把 Compose 配置、容器镜像扫描、备份、资源限制和生产编排分层管理。

## 7. 高并发、可靠性与 AI 意义

高并发方面，Redis 和 Kafka 原计划分别支撑接入侧去重/限流与异步削峰，但本阶段未启动服务，未验证并发竞争、背压、分区吞吐或限流效果。

可靠性方面，Flyway 迁移与 PostgreSQL 基线原计划为 Outbox 和幂等唯一约束提供数据基础；这些表与约束尚未创建，因此没有事务一致性、重试或恢复证据。

AI 方面，pgvector 仅是 Task 8 检索存储的前提。本阶段没有 Embedding、文档解析、召回评估、引用约束或模型调用。

可观测性方面，Compose 中的 Prometheus、Loki、Grafana 也未实现。没有可报告的容器健康状态、资源消耗或性能数据。

## 8. 问题与排查过程

### 实际问题：Testcontainers 找不到 Docker 环境

在修正 Testcontainers 2 的 API 编译差异后，执行基础设施测试得到：

```text
Could not find a valid Docker environment
Tests run: 1, Failures: 0, Errors: 1, Skipped: 0
```

排查结果：本机 PATH 中没有 `docker`；`C:/Program Files/Docker/Docker/resources/bin/docker.exe` 与 Docker Desktop 默认可执行文件均不存在；`podman`、`docker-compose` 也不可用。用户随后确认 Docker 位于虚拟机，并要求跳过 Docker 部署。

这说明失败是测试外部前置条件缺失，而不是 PostgreSQL SQL、Redis 命令、Kafka API 或 Flyway migration 的实现错误。修复不是修改断言或标注 `@Disabled`，而是在恢复阶段提供可用 Docker daemon 后，从 RED 测试重新开始。

最可能的后续问题包括：镜像拉取失败、容器 healthcheck 超时、Flyway SQL 与 PostgreSQL 版本不兼容。分别应检查 Docker 日志/网络、容器 health 状态，以及 Flyway 的迁移历史与 PostgreSQL 日志。

## 9. 测试与验证

实际执行过的关键命令：

1. `mvn -B -Dtest=InfrastructureTest test`
   - 结果：`BUILD FAILURE`。
   - Tests run: 1，Failures: 0，Errors: 1，Skipped: 0。
   - 原因：`Could not find a valid Docker environment`。

2. 本机运行时探测
   - 结果：未发现 `docker`、Docker Desktop 默认路径、`podman` 或 `docker-compose`。

未执行：`docker compose up`、Flyway 迁移、pgvector 扩展检查、Redis `PING`、Kafka topic 操作及完整回归测试。临时 RED 测试未保留在仓库，因此目前不存在可运行的 Task 02 自动化测试。

尚未验证的风险包括镜像可拉取性、容器资源、跨服务网络、数据库 schema、Kafka broker 可用性与本地环境一致性。

## 10. 面试讲解

### 60 秒项目讲解

OpsPilot 的第二阶段原计划用 Docker Compose 和 Testcontainers 建立 PostgreSQL/pgvector、Redis、Kafka 与 Flyway 的可重复本地基础设施，并通过真实协议做集成测试。测试先行时，测试在创建容器前报告找不到有效 Docker 环境；检查后确认 Docker 仅在虚拟机内，而当前范围不做虚拟机 Docker 接入。因此我没有把无验证的 Compose 或迁移文件标为完成，而是将 Task 02 记录为用户明确跳过、保留失败证据和恢复条件。后续只推进不依赖这些服务的领域单元测试；涉及 Redis、Kafka、PostgreSQL 的功能必须先恢复这个前置验证。这个决策避免用 mock 或假通过掩盖部署依赖。

### 问题 1：为什么要同时使用 Compose 和 Testcontainers？

参考回答：Compose 面向开发与演示时的长期本地环境；Testcontainers 面向每次测试的隔离、可重复真实依赖验证。二者解决不同场景，不能互相完全替代。

### 问题 2：`@ServiceConnection` 的价值是什么？

参考回答：它让 Spring Boot 从容器对象获取连接信息，减少测试里硬编码地址、端口和密码，使测试容器的动态端口可安全注入应用上下文。

### 问题 3：为什么不能在没有 Docker 时直接 mock 掉基础设施测试？

参考回答：mock 可以测试本地调用分支，但不能证明 JDBC、Redis 协议、Kafka broker 或 Flyway SQL 能工作。把 mock 通过称为基础设施完成会扩大结论。

### 问题 4：Flyway 与手工建表有什么差别？

参考回答：Flyway 让 schema 变更版本化、可追踪、可按顺序重放；手工建表依赖人工操作，环境容易漂移。

### 问题 5：pgvector 为什么适合这个项目的早期阶段？

参考回答：知识库数据和业务数据都可先保留在 PostgreSQL，降低运维组件数；但后续需要根据数据规模评估索引和检索性能，不能预设它一定适合所有规模。

### 追问 1：如何恢复这个 Task？

回答思路：先让宿主机可以安全执行 `docker version`，或配置经用户授权的远程 Docker/VM 连接；随后从 `InfrastructureTest` 的 RED 开始，创建 Compose、迁移并执行真实 GREEN 验证。

### 追问 2：跳过基础设施如何影响后续开发？

回答思路：纯算法和领域模型仍可通过单元测试推进；任何需要持久化、缓存或消息中间件语义的任务不能宣称完成，必须恢复基础设施验证。

### 简历数据边界

现在可以写：基础设施验证因本机 Docker 前置条件缺失而被显式记录和隔离；了解 Compose、Testcontainers、Flyway 和 pgvector 的职责边界。不能写：已部署或测试 PostgreSQL、Redis、Kafka、pgvector，或任何吞吐量和延迟指标。

## 11. 掌握检查

1. Compose 与 Testcontainers 的使用时机有什么不同？
2. 为什么 Testcontainers 缺少 Docker daemon 时应失败，而不是静默跳过？
3. Flyway 怎样减少 schema 漂移？
4. 如果移除 Task 02 的真实基础设施验证，Task 5 的 Outbox 结论会缺少什么证据？
5. 为什么 Task 3 可以继续、但 Redis/Kafka 相关功能不能声称完成？

<details>
<summary>参考答案</summary>

1. Compose 用于开发/演示环境，Testcontainers 用于测试生命周期内的隔离集成测试。
2. 因为没有 Docker 就无法证明真实服务协议和容器配置；静默跳过会把前置条件错误伪装成成功。
3. 它用有序版本脚本和迁移历史记录统一重放 schema 变更。
4. 缺少真实数据库事务、唯一约束和 Kafka 投递协作的集成证据。
5. Task 3 是纯 Java 领域计算；后者的正确性依赖实际外部服务语义。

</details>

## 12. 扩展练习

以下练习不自动加入项目范围。

### 练习 1：恢复 Docker 连通性

- 难度：中等
- 预计时间：30–60 分钟
- 内容：在获得授权的前提下，让宿主机连接虚拟机 Docker，并执行 `docker version`。
- 验证方式：记录客户端/服务端版本；不要把连接凭据提交仓库。

### 练习 2：研究 Flyway 基线

- 难度：简单
- 预计时间：30 分钟
- 内容：设计 `alert` 表的最小字段、唯一指纹约束与对应回滚策略。
- 验证方式：写出 SQL 草案和其幂等性/迁移顺序说明，不自动提交。

### 练习 3：比较替代方案

- 难度：中等
- 预计时间：45 分钟
- 内容：比较 Testcontainers、共享开发数据库和 H2 在 PostgreSQL 兼容性上的差异。
- 验证方式：列出至少三类会被 H2 或 mock 漏掉的 PostgreSQL 特性。
