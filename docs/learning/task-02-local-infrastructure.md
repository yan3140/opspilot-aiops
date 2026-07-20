# Task 02：本地基础设施与数据库迁移

> 完成范围：PostgreSQL/pgvector 与 Kafka 运行在 CentOS 虚拟机 Docker 中；Redis 复用该 Linux 上已有的原生服务，Compose 和测试均不创建第二个 Redis 容器。Redis 测试使用随机 key，并只做精确清理。

## 1. 阶段目标

本阶段为告警接入、可靠事件和知识库建立可验证的数据底座：PostgreSQL 保存业务状态，pgvector 为后续 RAG 准备向量列，Redis 承担去重/限流的外部依赖，Kafka 承担异步事件流，Flyway 保证表结构可重复创建。

输入是 Task 1 的 Spring Boot 工程、CentOS 虚拟机 Docker 与既有 Linux Redis。输出是 Compose 描述、开发 profile、V1 迁移和真实 Testcontainers 集成测试。Task 3 的纯指纹算法不依赖这些服务；Task 4 之后的 Redis、Kafka 和数据库语义依赖本阶段。

## 2. 完成内容

- `compose.yaml`：定义 PostgreSQL、Kafka、Alertmanager、Prometheus、Loki、Grafana 及其 healthcheck/volume；本机已有 Redis，按用户要求不再定义 Redis 服务。
- `.env.example`：提供 PostgreSQL、Kafka 广播地址和 Redis 密码环境变量模板；不含真实密码。
- `application-local.yml`：默认连接虚拟机 `192.168.25.129` 的 PostgreSQL、Kafka 和已有 Redis `6379`，Redis 密码仅从 `OPSPILOT_REDIS_PASSWORD` 读取。
- `V1__baseline.sql`：启用 `vector`，创建九张核心表；`knowledge_chunk` 承担分块向量检索，所有表和字段均使用中文注释。
- `InfrastructureTest`：通过 `@ServiceConnection` 启动 pgvector、Kafka，直连原生 Redis 验证 `PING`，并检查 SQL、Kafka topic 创建/删除、九张表及全部表/字段注释。
- `pom.xml`：加入 `flyway-database-postgresql`，使 Flyway 11 能识别 PostgreSQL 17。

虚拟机已有 Redis 启用认证，密码只保存在被 Git 忽略的 `.env`；修正凭据后 Spring 与 `redis-cli` 的认证 `PING` 均已验证为 `PONG`，密码未被输出或提交。

## 3. 执行流程

1. Maven 启动 `InfrastructureTest`。
2. Testcontainers 通过临时 SSH 隧道访问虚拟机 loopback Docker API。
3. Docker 只创建 pgvector、Kafka 测试容器；`@ServiceConnection` 将动态连接地址交给 Spring Boot，Redis 使用 local profile 直连原生实例。
4. Flyway 执行 `V1__baseline.sql`，建立 schema、`vector` 扩展、九张核心表和必要索引。
5. 测试执行 `SELECT 1`、Redis `PING`、Kafka topic create/delete，并查询九张表及 PostgreSQL 元数据注释。
6. Ryuk 在测试结束时清理 PostgreSQL/Kafka 临时容器；Redis 测试只删除本次随机 key，Compose 中 PostgreSQL/Kafka 保持在虚拟机中运行。

```mermaid
flowchart LR
    M[Maven / JUnit] --> T[Testcontainers]
    T --> S[SSH Docker tunnel]
    S --> D[CentOS Docker]
    D --> P[pgvector PostgreSQL]
    D --> K[Kafka]
    F[Flyway V1] --> P
    A[application-local.yml] --> P
    A --> K
    A --> E[Linux existing Redis]
```

事务边界在后续业务 Task 才出现；本阶段只执行 schema migration 和基础连通性操作。SSH 隧道仅用于本次验证，不把 Docker API 暴露到局域网。

## 4. 核心知识点

### Docker Compose 与 healthcheck

Compose 版本化描述开发依赖、端口和 volume。healthcheck 检查“服务真正可用”，而不是仅检查进程存在：PostgreSQL 用 `pg_isready`，Kafka 用 `kafka-topics.sh`。本项目的 [`compose.yaml`](../../compose.yaml) 让 PostgreSQL 和 Kafka 可在虚拟机稳定运行。

### Testcontainers 与 `@ServiceConnection`

Compose 是长期开发环境；Testcontainers 是每次测试的短生命周期真实依赖。`@ServiceConnection` 从容器推导 JDBC、Kafka 连接信息，测试不硬编码随机端口。Redis 是用户明确指定的原生环境例外，测试依靠随机 key 和精确删除避免相互污染。若改用 mock，SQL 方言、Kafka broker 和 Redis Lua/协议问题都可能被漏掉。

### Flyway 与 PostgreSQL 模块

Flyway 把 schema 变更按版本保存。Flyway 11 将 PostgreSQL 支持拆到 `flyway-database-postgresql`；只引入 starter 会在 PostgreSQL 17.10 上报 `Unsupported Database`。该模块和 V1 迁移共同保证空库能创建相同结构。

### pgvector 与知识分块

`CREATE EXTENSION vector` 为 `knowledge_chunk.embedding vector(1536)` 提供类型支持。向量属于可检索、可引用的文档分块，而非整篇文档；`knowledge_document` 保留完整正文、来源和内容哈希，`knowledge_chunk` 通过外键关联文档、保存章节和分块序号，并建立余弦距离 HNSW 索引。它仍不是本阶段的 RAG 实现；Task 8 才会写入 Embedding、执行检索并评估召回质量。

### Redis 外部化认证

已有 Redis 启用认证时，密码不得写进 YAML 或 Git。`application-local.yml` 使用环境变量并导入被忽略的本地 `.env`，开发者也可在 IDE Run Configuration 或本机环境中设置。没有密码或密码不匹配时，不能将“端口可达”误说成“业务连接已验证”。本次用户修正凭据后认证 `PING` 返回 `PONG`，并已从 profile 迁移到 `.env`。

## 5. 关键代码讲解

[`TestInfrastructureConfiguration.java`](../../src/test/java/com/opspilot/support/TestInfrastructureConfiguration.java) 只声明 PostgreSQL 与 Kafka 容器；[`InfrastructureTest.java`](../../src/test/java/com/opspilot/support/InfrastructureTest.java) 另用 Spring 配置连接原生 Redis。测试检查九张表与 PostgreSQL 元数据注释，避免只证明“能连数据库”却漏掉迁移或遗漏可读的数据字典。

```java
assertThat(jdbcTemplate.queryForObject("select 1", Integer.class)).isEqualTo(1);
assertThat(redisTemplate.execute((RedisCallback<String>) connection -> connection.ping()))
    .isEqualTo("PONG");
```

Kafka 使用 `AdminClient` 创建并删除 `infrastructure-test`，验证真实 broker 管理协议。`V1__baseline.sql` 的唯一约束为后续幂等与 Outbox 提供数据库级保护，而不是仅依赖 Java 内存判断。2026-07-16 的 schema 契约测试还读取 PostgreSQL 的 `obj_description` 与 `col_description`，要求九张核心表和每个字段都有注释；这让 DataGrip 中的结构可直接作为学习材料阅读。

## 6. 设计取舍

当前选择是“虚拟机 Docker + 临时 SSH 隧道”。优点是无需在 Windows 安装 Docker Desktop，也不把 Docker API 公开到局域网；成本是测试命令需要建立隧道。

另一选择是 Docker Desktop，本机工具链更直接但增加资源开销。另一选择是共享数据库/消息服务，不如 Testcontainers 可重复，且容易被历史数据污染。

Redis 是当前用户环境的例外：不创建 Compose Redis，避免端口冲突与重复实例。一个月学习项目可接受这一取舍；生产系统会使用受管 Redis、ACL、TLS、备份和独立容量规划。

## 7. 高并发、可靠性与 AI 意义

本阶段没有性能数据，不能声称 QPS、延迟或 Kafka 吞吐。Kafka 为 Task 5 的削峰和可靠投递提供运行环境；PostgreSQL 的唯一约束为 Task 4/5/6 的去重和幂等奠定基础。

Flyway 降低 schema 漂移风险，Testcontainers 降低“开发机依赖碰巧可用”的风险。`idx_outbox_event_unpublished` 避免后续发布器每 500ms 全表扫描待投递事件；告警、观测和任务状态索引服务于历史查询与状态推进。超时、重试、死信和 Outbox 尚未实现。AI 仅准备 pgvector 表结构；Embedding、引用、幻觉控制与模型成本不涉及。

## 8. 问题与排查过程

1. 本机无 Docker：最初 Testcontainers 报 `Could not find a valid Docker environment`。通过用户提供的虚拟机 Docker 和 SSH 密钥解决。
2. Testcontainers 不支持 `ssh://` Docker URI：改为 SSH 隧道转发虚拟机 loopback Docker API，并设置 `TESTCONTAINERS_HOST_OVERRIDE` 为虚拟机 IP。
3. 虚拟机 Docker Hub 拉取超时：旧代理 `192.168.25.1:7897` 不可用。用 SSH 反向隧道将虚拟机 `127.0.0.1:7897` 连接到宿主机代理 `127.0.0.1:10090`，镜像拉取成功。
4. Flyway 报 PostgreSQL 17 不支持：加入 `flyway-database-postgresql`。
5. Redis `6379` 被原生服务占用：用户要求复用它，因此删除 Compose Redis 而非停止既有服务。
6. 用户在本地 profile 填入 Redis 凭据后，首次 `AUTH <password>` 与 `AUTH default <password>` 均失败。更正凭据后认证 `PING` 返回 `PONG`。未输出凭据，且没有提交该用户修改。

7. V1 初版只包含八张表且未写表/字段注释；设计复审发现它无法承载 Task 8 的分块检索，也无法直接保存 Task 9 的根因候选、处置建议和引用。由于虚拟机真实数据库仍为空且尚未执行 Flyway，改在 V1 中以最小新增表数修订：新增 `knowledge_chunk`，用 `diagnosis_result` 的 JSONB 保存不需要跨诊断检索的结构化结果，并补充中文注释、事件幂等字段和查询索引。禁止用手工 SQL 绕过 Flyway，以免产生无迁移历史的漂移。
8. 2026-07-20 发现共享测试配置与抑制测试仍残留 Redis Testcontainer；统一删除后首次完整回归因原生 Redis 旧指纹 key 得到 `DUPLICATE`。将测试输入随机化，并从 `FLUSHALL` 改为精确删除本次 key 后转绿，避免破坏开发数据。

每个临时 Python 脚本均在执行结束后自删除；未留下密码、代理凭据或临时测试容器。

## 9. 测试与验证

实际命令与结果：

1. `mvn -B -Dtest=InfrastructureTest test`（RED）
   - 先后发现 Redis 回调编译歧义、Docker 缺失、Flyway `Unsupported Database: PostgreSQL 17.10`。
2. 同一命令（GREEN，借助 SSH Docker 隧道）
   - `Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`。
   - 当时的初版 V1 中，PostgreSQL/pgvector、测试 Redis、Kafka、Flyway 和八张表均通过；该结果随后被 2026-07-16 的九表修订测试取代。
3. `mvn -B -Dtest=InfrastructureTest test`（2026-07-16，临时 SSH Docker 隧道 + Dragonwell JDK 21）
   - RED：预期 9 张表但实际为 8，且 8 张表均无表注释。
   - GREEN：`Tests run: 2, Failures: 0, Errors: 0, Skipped: 0`；验证 Flyway 在空库创建九张核心表，并为所有表/字段写入中文注释。
4. 虚拟机 `docker compose ... ps`
   - PostgreSQL healthy；Kafka healthy；未创建 OpsPilot Redis 容器。
5. 既有 Linux Redis `redis-cli ... ping`
   - 未认证时返回 `NOAUTH Authentication required.`；认证密码未提供，故这不是通过项。
   - 后续从用户本地 profile 读取凭据并尝试 `AUTH <password>`、`AUTH default <password>`，首次均失败；更正凭据后认证 `PING` 返回 `PONG`。
6. `mvn -B -Dtest=OpsPilotApplicationTest test`
   - `Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`。

尚未验证：Compose 中未启动的可观测性服务、容器资源上限下的压力表现。原生 Redis 的 Spring 连接与认证 Lua 已验证；虚拟机真实 `opspilot` 数据库的迁移仍必须由应用启动执行，不能手工复制 SQL 绕过 Flyway。

## 10. 面试讲解

### 60 秒项目讲解

OpsPilot 在第二阶段把 PostgreSQL/pgvector、Kafka 和 Redis 依赖变成可验证的基础设施。我用 Testcontainers 加 `@ServiceConnection` 启动隔离 PostgreSQL/Kafka，Redis 按环境约束直连 Linux 原生实例，并用随机 key、精确删除避免污染。测试先失败暴露了 Flyway 11 缺少 PostgreSQL 模块，补齐后验证 SQL、认证 Redis PING/Lua、Kafka topic、九张核心表和中文数据字典。Docker API 只监听虚拟机 loopback，再由 SSH 隧道供测试访问。目前能证明基础设施与迁移可用；性能仍待 Task 14 实测。

### 题目与参考回答

1. 为什么 Compose 和 Testcontainers 都要？Compose 服务开发环境，Testcontainers 服务可重复集成测试。
2. Flyway 为什么需要数据库专用模块？Flyway 11 把数据库 dialect 支持拆分，核心库不能自动识别 PostgreSQL 17。
3. 为什么用唯一约束而非只用 Java 去重？约束能处理多线程、多实例并发写入。
4. 为什么 Docker API 不开放到虚拟机网卡？未加 TLS 的 Docker API 权限很高，loopback + SSH 使访问受 SSH 认证保护。
5. 为什么 Redis 密码走环境变量？避免密钥进入 Git、镜像和日志。

追问：没有 Testcontainers 时如何验证？至少连接共享环境，但会丧失隔离和可重复性。Kafka 单节点能否代表生产？不能；生产需评估副本、ISR、分区与容量。

简历可写：建立 Flyway/Testcontainers/pgvector/Kafka 本地集成环境。不能写：任何 QPS、延迟、真实 Redis 认证可靠性或 RAG 效果。

## 11. 掌握检查

1. `@ServiceConnection` 如何避免硬编码容器端口？
2. 为什么 V1 必须先执行 `CREATE EXTENSION vector`？
3. 如果移除 `event_id` 唯一约束，Outbox 会有什么并发风险？
4. 为什么 Docker API 应只绑定 loopback？
5. 已有 Redis 返回 `NOAUTH` 时，下一步应如何配置应用？

<details>
<summary>参考答案</summary>

1. Spring Boot 从容器类型推导连接属性。2. 向量列类型依赖扩展。3. 重复事件可能被并发写入。4. Docker API 可控制宿主机容器，公开风险很高。5. 在本机环境/IDE 设置 `OPSPILOT_REDIS_PASSWORD`，不写入仓库，再执行连接验证。

</details>

## 12. 扩展练习

1. 简单，20 分钟：在 IDE 设置 Redis 密码环境变量并写一个认证连接测试；验证方式是 `PING`。
2. 中等，40 分钟：为 V2 migration 添加 Outbox 索引，验证 Flyway history 与查询计划。
3. 中等，45 分钟：比较 Testcontainers 的随机端口与 Compose 固定端口，解释各自适用场景。

以上练习不自动加入项目范围。
