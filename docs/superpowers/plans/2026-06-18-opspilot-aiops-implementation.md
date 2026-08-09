# OpsPilot AI 智能运维诊断平台 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在四周内交付一个可一键演示、可测试、可压测的高并发 AI 运维诊断平台，完成告警接入、削峰去重、证据采集、RAG、Agent 推理、SSE 展示和可观测性闭环。

**Architecture:** 采用按业务能力分包的模块化单体，PostgreSQL 保存业务状态和 Outbox，Redis 负责告警风暴抑制，Kafka 异步驱动诊断。诊断引擎先从 Prometheus、Loki 和知识库收集证据，再通过受并发保护的 Spring AI ChatClient 生成结构化结果；模型不可用时返回降级报告。

**Tech Stack:** Java 21、Spring Boot 4.0.0、Spring AI 2.0.0、Maven、PostgreSQL/pgvector、Redis、Kafka、Flyway、Testcontainers、Resilience4j、OpenTelemetry、Prometheus、Grafana、Loki、Thymeleaf、原生 JavaScript、k6、Docker Compose。

---

## 0. 文件结构

```text
opspilot-aiops/
├── pom.xml
├── compose.yaml
├── .env.example
├── src/main/java/com/opspilot/
│   ├── OpsPilotApplication.java
│   ├── alert/          # 传统 MVC：controller、service、repository、entity、dto、exception、support
│   ├── event/          # Outbox 发布与 Kafka 配置
│   ├── diagnosis/      # 状态机、任务消费、编排与结果
│   ├── evidence/       # Prometheus/Loki 只读客户端
│   ├── knowledge/      # 文档导入、切块、检索与引用
│   ├── agent/          # Spring AI 提示词、并发保护、结构化推理
│   ├── progress/       # 进度事件、SSE、断线续传
│   └── shared/         # ID、时钟、错误响应等跨模块基础类型
├── src/main/resources/
│   ├── application.yml
│   ├── db/migration/
│   ├── prompts/
│   ├── templates/
│   └── static/
├── src/test/java/com/opspilot/
├── demo/               # 可注入故障的示例服务及告警规则
├── observability/      # Prometheus、Grafana、Loki 配置
├── load-tests/         # k6 场景
└── docs/               # 运行、演示、压测和架构文档
```

边界规则：业务模块只能通过公开 application service、record DTO 或 Spring 领域事件交互；Controller 不直接调用 Repository；Agent 不接受任意 PromQL、LogQL 或 Shell 文本。

分层规则：所有业务模块使用统一 MVC 目录。HTTP 模块使用 `controller`、`service`、`service/impl`、`repository`、`entity`、`dto`、`exception`、`config`、`support`；后台模块可省略 `controller`，但 `service` 只能放接口，具体实现必须位于 `service/impl`。

数据访问规则（2026-07-20 全局迁移后生效）：业务关系表统一采用 MyBatis/MyBatis-Plus，简单 CRUD/条件查询使用 `BaseMapper` 与 Wrapper，复杂关联、聚合、批量及锁查询使用 Mapper XML；禁止新增 JPA/Hibernate/Spring Data JPA。JSONB 与 UUID 统一使用共享 TypeHandler。Spring AI PgVectorStore 保留为向量基础设施适配器。Task 9–14 的新增持久化代码必须遵守此规则，并由 `PersistenceArchitectureTest` 防止回退。

**全局持久化迁移记录（2026-07-20）：已完成。** 6 个业务 Repository 全部迁移为 MyBatis-Plus `BaseMapper`，6 个实体改为显式表映射；Outbox 的 `FOR UPDATE SKIP LOCKED` 移入 Mapper XML；新增 JSONB/UUID TypeHandler；ServiceImpl 中原先依赖脏检查的状态变化改为显式 `updateById`。数据库 schema 未改变，因此不新增 Flyway 版本。`mvn dependency:tree` 确认无 JPA/Hibernate 依赖；通过 SSH 隧道执行 Dragonwell JDK 21 `mvn clean test`，结果为 `Tests run: 66, Failures: 0, Errors: 0, Skipped: 0`，总耗时 2:12。迁移说明见 `docs/learning/refactor-mybatis-persistence.md`。

## 第一周：基础设施与可靠告警链路

### Task 1: 引导工程并验证指定版本

**Files:**
- Create: `pom.xml`
- Create: `.gitignore`
- Create: `src/main/java/com/opspilot/OpsPilotApplication.java`
- Create: `src/main/resources/application.yml`
- Test: `src/test/java/com/opspilot/OpsPilotApplicationTest.java`

- [x] **Step 1: 创建 Maven 工程描述**

`pom.xml` 锁定 `java.version=21`、Spring Boot `4.0.0` 和 Spring AI BOM `2.0.0`。加入 Web MVC、Validation、Actuator、MyBatis-Plus Spring Boot 4 Starter、Data Redis、Kafka、Flyway、PostgreSQL、Spring AI OpenAI model、pgvector store、Tika document reader、Resilience4j、Micrometer tracing bridge OTel、OTLP exporter、Testcontainers、ArchUnit 和 Spring Boot Test。AI 组件使用 `spring-ai-starter-model-openai`、`spring-ai-starter-vector-store-pgvector` 与 `spring-ai-tika-document-reader`。2026-07-20 移除原 Data JPA 依赖并统一迁移至 MyBatis-Plus 3.5.17。

- [x] **Step 2: 验证依赖能够解析**

Run: `mvn -B -U dependency:go-offline`

Expected: `BUILD SUCCESS`。若 `4.0.0` 或 `2.0.0` 无法解析，保存完整 Maven 错误并停止；未经用户确认不得修改主版本。

- [x] **Step 3: 写启动失败测试**

```java
package com.opspilot;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
    "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration"
})
class OpsPilotApplicationTest {
    @Test void contextLoads() {}
}
```

- [x] **Step 4: 运行测试确认失败**

Run: `mvn -B -Dtest=OpsPilotApplicationTest test`

Expected: FAIL，原因是 `OpsPilotApplication` 尚不存在。

- [x] **Step 5: 添加最小启动类与默认配置**

```java
package com.opspilot;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class OpsPilotApplication {
    public static void main(String[] args) {
        SpringApplication.run(OpsPilotApplication.class, args);
    }
}
```

`application.yml` 设置应用名 `opspilot`、默认 profile `local`、虚拟线程、Actuator health/info/prometheus 暴露和 `server.shutdown=graceful`。`.gitignore` 忽略 `target/`、`.idea/`、`.env`、日志和本地上传目录。

- [x] **Step 6: 运行测试并提交**

Run: `mvn -B -Dtest=OpsPilotApplicationTest test`

Expected: PASS。

```powershell
git add pom.xml .gitignore src
git commit -m "build: bootstrap OpsPilot application"
```

### Task 2: 本地基础设施与数据库迁移

**Status:** 已完成（用户调整后的范围）。2026-07-13 已验证 Docker Engine 29.3.0，并通过仅绑定虚拟机 loopback 的 Docker API 和 SSH 隧道让 Testcontainers 连接远程 daemon；宿主机本地代理经 SSH 反向隧道成功用于镜像拉取。用户明确要求复用 Linux 原生 Redis，因此 Compose 只常驻 PostgreSQL 与 Kafka，`application-local.yml` 指向既有 `6379`，并通过 `OPSPILOT_REDIS_PASSWORD` 接收认证信息。2026-07-13 更正 Redis 凭据后，原生 Redis 认证 `PING` 返回 `PONG`，凭据已迁移至被 Git 忽略的根目录 `.env`；受版本控制的 profile 不含密码。2026-07-20 又清理了测试代码中残留的 Redis Testcontainer，测试只删除自己的精确 key，禁止对原生实例执行 `FLUSHALL`。2026-07-16 在首次向虚拟机真实数据库执行 Flyway 前，按“全面、关联、小巧、精致、解耦”复审 V1：保留 9 张核心业务表，补齐 `knowledge_chunk`、中文表/字段注释、事件幂等字段和必要索引；该修订已由 Testcontainers 验证。

**Files:**
- Create: `compose.yaml`
- Create: `.env.example`
- Create: `src/main/resources/application-local.yml`
- Create: `src/main/resources/db/migration/V1__baseline.sql`
- Create: `src/test/java/com/opspilot/support/InfrastructureTest.java`

- [x] **Step 1: 写基础设施连通性测试**

使用 `@ServiceConnection` 启动 `pgvector/pgvector:pg17` 和 `apache/kafka:4.0.0` Testcontainers；Redis 直接连接 Linux 原生实例。测试执行 `SELECT 1`、原生 Redis `PING`，并创建后删除 Kafka topic `infrastructure-test`。

- [x] **Step 2: 运行测试确认失败**

Run: `mvn -B -Dtest=InfrastructureTest test`

Expected: FAIL，原因是数据库配置和 schema 尚未创建。

- [x] **Step 3: 添加 Compose 和迁移**

`compose.yaml` 定义 `postgres`、`kafka`、`alertmanager`、`prometheus`、`loki` 和 `grafana`，全部包含 healthcheck 与具名 volume；用户要求复用 Linux 原生 Redis，故不创建第二个 Redis 服务。`V1__baseline.sql` 启用 `vector` 扩展，并建立 `alert`、`alert_occurrence`、`outbox_event`、`diagnosis_task`、`diagnosis_evidence`、`diagnosis_result`、`progress_event`、`knowledge_document`、`knowledge_chunk` 九张表；`fingerprint`、`event_id`、`source_event_id`、`alert_id` 分别具有唯一约束，所有表和字段均有中文注释。

- [x] **Step 4: 启动并验证**

```powershell
Copy-Item .env.example .env
docker compose up -d postgres kafka
mvn -B -Dtest=InfrastructureTest test
```

Expected: PostgreSQL、Kafka 容器 healthy，既有 Redis 由 `OPSPILOT_REDIS_*` 配置接入，测试 PASS。

- [x] **Step 5: 提交**

```powershell
git add compose.yaml .env.example src/main/resources src/test/java/com/opspilot/support
git commit -m "build: add local data infrastructure"
```

### Task 3: 告警指纹与领域模型

**Status**: 已完成（2026-07-13）。2026-07-18 已随 Task 4 收尾整理为传统 MVC 目录，行为不变。

**Files:**
- Create: `src/main/java/com/opspilot/alert/support/AlertFingerprint.java`
- Create: `src/main/java/com/opspilot/alert/dto/IncomingAlert.java`
- Create: `src/main/java/com/opspilot/alert/entity/AlertEntity.java`
- Create: `src/main/java/com/opspilot/alert/repository/AlertRepository.java`
- Test: `src/test/java/com/opspilot/alert/support/AlertFingerprintTest.java`

- [x] **Step 1: 写指纹测试**

```java
@Test
void fingerprint_is_stable_when_label_order_changes() {
    var a = IncomingAlert.sample("checkout", "prod", "HighLatency",
        Map.of("zone", "cn-a", "instance", "10.0.0.1"));
    var b = IncomingAlert.sample("checkout", "prod", "HighLatency",
        new LinkedHashMap<>(Map.of("instance", "10.0.0.1", "zone", "cn-a")));
    assertThat(AlertFingerprint.from(a)).isEqualTo(AlertFingerprint.from(b));
}
```

再覆盖：不同环境、规则或稳定标签必须产生不同指纹；`pod`、`timestamp` 等易变标签不得进入指纹。

- [x] **Step 2: 运行测试确认失败**

Run: `mvn -B -Dtest=AlertFingerprintTest test`

Expected: FAIL，类型不存在。

- [x] **Step 3: 实现 SHA-256 指纹**

`AlertFingerprint.from` 将 `service|environment|rule|sortedStableLabels` 转为 UTF-8，计算 SHA-256 小写十六进制；稳定标签白名单为 `cluster`、`namespace`、`zone`、`severity`。

- [x] **Step 4: 运行测试并提交**

Run: `mvn -B -Dtest=AlertFingerprintTest test`

Expected: PASS。

```powershell
git add src/main/java/com/opspilot/alert src/test/java/com/opspilot/alert
git commit -m "feat: model alerts and stable fingerprints"
```

### Task 4: Webhook、Redis 去重与限流

**Status**: 已完成（2026-07-18）。Outbox 原子写入已按依赖关系调整至 Task 5。收尾修正已为普通 JSON API 增加统一 `code`、`message`、`data` 响应与全局异常映射，并将告警模块收敛为传统 MVC 目录；SSE 和 Actuator 等协议型端点不适用该包装。

**Files:**
- Create: `src/main/java/com/opspilot/alert/controller/AlertWebhookController.java`
- Create: `src/main/java/com/opspilot/alert/dto/AlertManagerPayload.java`
- Create: `src/main/java/com/opspilot/alert/service/AlertIngestionService.java`
- Create: `src/main/java/com/opspilot/alert/service/AlertSuppressionService.java`
- Create: `src/main/java/com/opspilot/alert/service/impl/AlertIngestionServiceImpl.java`
- Create: `src/main/java/com/opspilot/alert/service/impl/AlertSuppressionServiceImpl.java`
- Create: `src/main/java/com/opspilot/alert/exception/AlertRateLimitedException.java`
- Create: `src/main/java/com/opspilot/shared/api/ApiResponse.java`
- Create: `src/main/java/com/opspilot/shared/api/GlobalApiExceptionHandler.java`
- Create: `src/main/resources/redis/accept-alert.lua`
- Test: `src/test/java/com/opspilot/alert/controller/AlertWebhookControllerTest.java`
- Test: `src/test/java/com/opspilot/alert/service/impl/AlertSuppressionServiceImplTest.java`

- [x] **Step 1: 写 API 与 Redis 原子行为测试**

MockMvc 测试 `POST /api/v1/alerts/webhook`：合法 payload 返回 `202` 和 `alertId`；缺少 service 返回 `400`。Redis 集成测试要求相同指纹首次返回 `ACCEPTED`，窗口内再次返回 `DUPLICATE` 并将 count 从 1 增至 2，超过每秒阈值返回 `RATE_LIMITED`。

- [x] **Step 2: 运行测试确认失败**

Run: `mvn -B -Dtest=AlertWebhookControllerTest,AlertSuppressionServiceImplTest test`

Expected: FAIL，Controller 与 Adapter 不存在。

- [x] **Step 3: 实现原子脚本与接入服务**

Lua 脚本在一个执行单元内完成全局秒级计数、指纹窗口计数和首次标记；返回三元组 `{decision,count,ttl}`。`ACCEPTED` 保存告警；`DUPLICATE` 在数据库已有主告警时增加 occurrence；`RATE_LIMITED` 返回 429，不调用数据库或模型。Task 5 后续补充了“Redis 判为重复但数据库为空时恢复 alert/outbox”以及数据库瞬时故障有限重试。Outbox 的创建与告警写入同事务的保证归入 Task 5，避免在 Outbox 类型、Repository 与发布器尚未建立前跨越任务边界。

- [x] **Step 4: 运行测试并提交**

Run: `mvn -B -Dtest=AlertWebhookControllerTest,AlertIngestionServiceImplTest,AlertSuppressionServiceImplTest,InfrastructureTest test`

Expected: PASS。

```powershell
git add src/main/java/com/opspilot/alert src/main/resources/redis src/test/java/com/opspilot/alert
git commit -m "feat: ingest and suppress alert storms"
```

### Task 5: Transactional Outbox 与 Kafka 投递

**状态：已完成（2026-07-18）**

**Files:**
- Create: `src/main/java/com/opspilot/event/dto/AlertAcceptedEvent.java`
- Create: `src/main/java/com/opspilot/event/entity/OutboxEventEntity.java`
- Create: `src/main/java/com/opspilot/event/repository/OutboxEventRepository.java`
- Create: `src/main/java/com/opspilot/event/service/OutboxPublisherService.java`
- Create: `src/main/java/com/opspilot/event/service/impl/OutboxPublisherServiceImpl.java`
- Create: `src/main/java/com/opspilot/event/config/KafkaTopics.java`
- Create: `src/main/java/com/opspilot/event/config/KafkaConfiguration.java`
- Modify: `src/main/java/com/opspilot/alert/service/impl/AlertIngestionServiceImpl.java`
- Create: `src/main/java/com/opspilot/alert/service/AlertPersistenceService.java`
- Create: `src/main/java/com/opspilot/alert/service/impl/AlertPersistenceServiceImpl.java`
- Create: `src/main/java/com/opspilot/alert/support/TransientDatabaseRetryExecutor.java`
- Test: `src/test/java/com/opspilot/alert/service/impl/AlertPersistenceServiceImplTest.java`
- Test: `src/test/java/com/opspilot/alert/support/TransientDatabaseRetryExecutorTest.java`
- Test: `src/test/java/com/opspilot/event/dto/AlertAcceptedEventTest.java`
- Test: `src/test/java/com/opspilot/event/entity/OutboxEventEntityTest.java`
- Test: `src/test/java/com/opspilot/event/service/impl/OutboxPublisherServiceImplTest.java`
- Test: `src/test/java/com/opspilot/support/InfrastructureTest.java`
- Learn: `docs/learning/task-05-transactional-outbox.md`
- Summary: `docs/learning/week-1-summary.md`

- [x] **Step 1: 写可靠投递测试**

测试告警和 Outbox 在同一事务提交；发布成功后 `published_at` 非空；Kafka 失败时记录仍未发布；重复调度不会再次发送已发布事件。消息 key 必须为 `service`，value 必须包含唯一 `eventId` 与 `alertId`。

- [x] **Step 2: 运行测试确认失败**

Run: `mvn -B -Dtest=OutboxPublisherServiceImplTest,AlertIngestionServiceImplTest test`

Actual: FAIL，Outbox entity/repository/publisher 类型尚不存在，编译失败；失败原因与预期一致。

- [x] **Step 3: 实现发布器**

`AlertIngestionServiceImpl` 每个请求只执行一次 Redis 决策，PostgreSQL 动作由独立 `AlertPersistenceServiceImpl` 在新事务中完成；连接异常、死锁等瞬时故障按 100ms、300ms 退避最多共尝试 3 次，非瞬时异常不重试。Redis 返回 `DUPLICATE` 但数据库无主告警时，恢复创建 alert 与 Outbox。首次告警与 Outbox 通过 MyBatis-Plus `insert` 在同一事务写入；重复告警显式 `updateById` 并插入 occurrence。`OutboxPublisherServiceImpl` 每 500ms 调用 MyBatis XML 中的 `FOR UPDATE SKIP LOCKED`，领取最多 100 条未发布事件，调用 `KafkaTemplate.send(...).get(3, SECONDS)`，成功后显式 `updateById` 写入 `published_at`；topic 为 `alert.accepted.v1`，默认 6 分区、复制因子在本地为 1。事件以 `service` 为 key，并携带唯一 `eventId` 和 `alertId`。

- [x] **Step 4: 运行测试并提交**

Run: `mvn -B test`（通过 SSH 临时隧道连接虚拟机 Docker，Testcontainers 使用隔离 PostgreSQL/Kafka，Redis 连接 Linux 原生实例）

Actual: PASS，最终 `Tests run: 30, Failures: 0, Errors: 0, Skipped: 0`，总耗时 20.633 秒。集成断言包含真实 alert/outbox 同库提交、Redis 已判重但 PostgreSQL 无记录时的恢复，以及 `alert.accepted.v1` 主题 6 分区。

```powershell
git add AGENTS.md docs src/main/java/com/opspilot/alert src/main/java/com/opspilot/event src/test/java
git commit -m "feat: publish alerts through transactional outbox"
```

## 第二周：诊断状态机、观测工具与 RAG

### Task 6: 幂等诊断消费与状态机

**Status:** 已完成。2026-07-19 按测试先行实现 `alert.accepted.v1` 消费端：相同 `eventId` 只创建一个 `PENDING` 诊断任务和一条 `DIAGNOSIS_CREATED` 进度；显式状态机限制主路径、失败/降级终态和终态不可回退；schema 错误直接进入固定 DLT，其余异常按 1、2、4 秒重试三次后进入 DLT。Kafka 使用 record ack，数据库事务提交失败时 listener 抛出异常且不确认当前记录。真实 Testcontainers Kafka/PostgreSQL 验证了消费、重试、死信 header 和幂等行为，全量回归 39 个测试通过。

**Files:**
- Create: `src/main/java/com/opspilot/diagnosis/dto/DiagnosisStatus.java`
- Create: `src/main/java/com/opspilot/diagnosis/entity/DiagnosisTaskEntity.java`
- Create: `src/main/java/com/opspilot/diagnosis/support/DiagnosisStateMachine.java`
- Create: `src/main/java/com/opspilot/diagnosis/repository/DiagnosisTaskRepository.java`
- Create: `src/main/java/com/opspilot/diagnosis/service/AlertAcceptedConsumerService.java`
- Create: `src/main/java/com/opspilot/diagnosis/service/impl/AlertAcceptedConsumerServiceImpl.java`
- Create: `src/main/java/com/opspilot/diagnosis/exception/AlertEventSchemaException.java`
- Create: `src/main/java/com/opspilot/event/config/KafkaErrorConfiguration.java`
- Create: `src/main/java/com/opspilot/progress/entity/ProgressEventEntity.java`
- Create: `src/main/java/com/opspilot/progress/repository/ProgressEventRepository.java`
- Modify: `src/main/java/com/opspilot/event/config/KafkaConfiguration.java`
- Modify: `src/main/java/com/opspilot/event/config/KafkaTopics.java`
- Modify: `src/main/resources/application.yml`
- Test: `src/test/java/com/opspilot/diagnosis/support/DiagnosisStateMachineTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/entity/DiagnosisTaskEntityTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/service/impl/AlertAcceptedConsumerTest.java`
- Test: `src/test/java/com/opspilot/event/config/KafkaErrorConfigurationTest.java`
- Modify: `src/test/java/com/opspilot/support/InfrastructureTest.java`

- [x] **Step 1: 写状态与重复消费测试**

允许的主路径为 `PENDING -> COLLECTING_EVIDENCE -> RETRIEVING_KNOWLEDGE -> REASONING -> SUCCEEDED`；任意非终态可进入 `DEGRADED` 或 `FAILED`；终态不可迁移。相同 `eventId` 消费两次只能创建一个任务并只发出一次首个进度事件。可重试异常按 1 秒、2 秒、4 秒退避三次，随后消息进入 `alert.accepted.v1.dlt`；不可重试的 schema 错误直接进入死信主题。

- [x] **Step 2: 运行测试确认失败**

Run: `mvn -B -Dtest=DiagnosisStateMachineTest,AlertAcceptedConsumerTest test`

Expected: FAIL。

- [x] **Step 3: 实现状态机和消费者**

状态机以显式 `Map<DiagnosisStatus, Set<DiagnosisStatus>>` 校验迁移，非法迁移抛 `IllegalStateException`。消费者在短事务内按 `eventId` 插入任务，依赖数据库唯一约束处理并发重复；ack 仅在事务成功后完成。`KafkaErrorConfiguration` 使用 `DefaultErrorHandler` 和 `DeadLetterPublishingRecoverer` 落入固定 DLT，并为死信消息添加原 topic、partition、offset 和异常类型 header。

- [x] **Step 4: 运行测试并提交**

Run: `mvn -B -Dtest=DiagnosisStateMachineTest,DiagnosisTaskEntityTest,KafkaErrorConfigurationTest,AlertAcceptedConsumerTest,InfrastructureTest test`

Actual: PASS，`Tests run: 13, Failures: 0, Errors: 0, Skipped: 0`。随后执行 `mvn -B test`，全量 `Tests run: 39, Failures: 0, Errors: 0, Skipped: 0`。

```powershell
git add docs src/main/java/com/opspilot/diagnosis src/main/java/com/opspilot/progress src/main/java/com/opspilot/event/config src/main/resources/application.yml src/test/java
git commit -m "feat: add idempotent diagnosis state machine"
```

### Task 7: Prometheus 与 Loki 受控只读客户端

**Status:** 已完成。2026-07-20 按测试先行实现 Prometheus/Loki 受控证据客户端：调用方只能传入 service、environment、可选 traceId 和最长 30 分钟时间范围；所有 PromQL/LogQL 均来自 `QueryTemplateRegistry` 白名单并对标签值转义。客户端使用 `RestClient`，连接超时 1 秒、读取超时 3 秒，每类证据最多返回 50 条；正常空结果返回空列表，429、500、网络超时及 HTTP 200 但响应契约损坏均抛出带来源信息的 `EvidenceCollectionException`。WireMock 契约测试 10 个通过，Task 1–7 全量回归 49 个测试通过。

**Files:**
- Modify: `pom.xml`
- Modify: `src/main/resources/application.yml`
- Create: `src/main/java/com/opspilot/evidence/dto/EvidenceQuery.java`
- Create: `src/main/java/com/opspilot/evidence/dto/EvidenceItem.java`
- Create: `src/main/java/com/opspilot/evidence/exception/EvidenceCollectionException.java`
- Create: `src/main/java/com/opspilot/evidence/service/PrometheusEvidenceClient.java`
- Create: `src/main/java/com/opspilot/evidence/service/impl/PrometheusEvidenceClientImpl.java`
- Create: `src/main/java/com/opspilot/evidence/service/LokiEvidenceClient.java`
- Create: `src/main/java/com/opspilot/evidence/service/impl/LokiEvidenceClientImpl.java`
- Create: `src/main/java/com/opspilot/evidence/support/QueryTemplateRegistry.java`
- Test: `src/test/java/com/opspilot/evidence/service/impl/EvidenceClientTest.java`

- [x] **Step 1: 写 WireMock 契约测试**

覆盖 Prometheus `/api/v1/query_range` 和 Loki `/loki/api/v1/query_range` 的成功、空结果、429、500 与超时；断言请求只能来自 `QueryTemplateRegistry`，时间范围最大 30 分钟，每类证据最多返回 50 条。

- [x] **Step 2: 运行测试确认失败**

Run: `mvn -B -Dtest=EvidenceClientTest test`

Expected: FAIL。

- [x] **Step 3: 实现模板化查询**

注册 `http-latency-p95`、`http-error-rate`、`jvm-heap`、`db-pool-pending` 四个 PromQL 模板和 `service-error-logs`、`trace-logs` 两个 LogQL 模板。输入仅为 service、environment、traceId 和起止时间；使用 `RestClient`，连接超时 1 秒、读取超时 3 秒。

- [x] **Step 4: 运行测试并提交**

Run: `mvn -B -Dtest=EvidenceClientTest test`

Actual: PASS，`Tests run: 10, Failures: 0, Errors: 0, Skipped: 0`。随后执行 `mvn -B test`，全量 `Tests run: 49, Failures: 0, Errors: 0, Skipped: 0`。

```powershell
git add pom.xml docs src/main/java/com/opspilot/evidence src/main/resources/application.yml src/test/java/com/opspilot/evidence
git commit -m "feat: collect guarded operational evidence"
```

### Task 8: 文档导入、切块与向量检索

**Files:**
- Create: `src/main/java/com/opspilot/knowledge/service/KnowledgeDocumentService.java`
- Create: `src/main/java/com/opspilot/knowledge/service/impl/KnowledgeDocumentServiceImpl.java`
- Create: `src/main/java/com/opspilot/knowledge/support/DocumentParser.java`
- Create: `src/main/java/com/opspilot/knowledge/support/KnowledgeChunker.java`
- Create: `src/main/java/com/opspilot/knowledge/service/KnowledgeRetriever.java`
- Create: `src/main/java/com/opspilot/knowledge/service/impl/KnowledgeRetrieverImpl.java`
- Create: `src/main/java/com/opspilot/knowledge/dto/KnowledgeCitation.java`
- Create: `src/main/java/com/opspilot/knowledge/controller/KnowledgeController.java`
- Create: `src/main/resources/db/migration/V2__align_knowledge_chunk_with_vector_store.sql`
- Test: `src/test/java/com/opspilot/knowledge/support/KnowledgeChunkerTest.java`
- Test: `src/test/java/com/opspilot/knowledge/service/impl/KnowledgeRetrieverTest.java`

- [x] **Step 1: 写切块与引用测试**

Markdown 按标题边界切分，目标块 700 字符、重叠 100 字符；PDF 提取后沿用相同切块策略。每个 chunk metadata 必须包含 `documentId`、`title`、`source`、`section`、`chunkIndex`。检索只返回相似度达到 `0.72` 的前 5 条，并保留引用信息。

- [x] **Step 2: 运行测试确认失败**

Run: `mvn -B -Dtest=KnowledgeChunkerTest,KnowledgeRetrieverTest test`

Expected: FAIL。

- [x] **Step 3: 实现导入与检索**

上传接口限制 Markdown/PDF、单文件 10MB；先计算 SHA-256 防重复，再解析、切块并写入 `VectorStore`。`KnowledgeRetriever.search(query)` 返回不可变的 `List<KnowledgeCitation>`，无结果时返回空列表而非虚构内容。

- [x] **Step 4: 运行测试并提交**

Run: `mvn -B -Dtest=KnowledgeChunkerTest,KnowledgeRetrieverTest test`

Expected: PASS。

```powershell
git add src/main/java/com/opspilot/knowledge src/test/java/com/opspilot/knowledge
git commit -m "feat: ingest and retrieve operational knowledge"
```

#### Task 8 重点优化：诊断上下文多查询检索与二次融合

**状态：** 已完成实现与验证。该扩展只优化诊断阶段的 RAG 查询与引用汇总，不改变知识文档导入、切块、Embedding 和持久化协议。

**问题与边界：**

- 当前诊断只使用 `service + ruleName + environment` 做一次检索，Prometheus 指标和 Loki 日志虽然已经取证，但不会影响知识库召回。
- 指标值、日志原文属于本次事故的运行时证据，不直接写入知识库；检索前只提取受控、限长的症状文本。
- 本阶段不引入模型改写检索词，避免新增模型延迟、成本和不可重复性；先用确定性查询规划建立可测基线。

**目标设计：**

1. 保留告警语义查询：`service + ruleName + environment`，使用 `AUTO` 模式保留精确匹配和小知识库全文上下文能力。
2. 当已获得观测证据时，分别生成指标症状查询和日志症状查询；查询文本只取有限条证据并限制长度，使用 `HYBRID` 模式执行关键词与向量召回。
3. 再生成一条“告警 + 指标 + 日志”的复合查询，补充需要跨现象理解才能命中的知识块；对重复查询文本去重，并限制总查询数。
4. 对各查询结果按 `chunkId` 做第二层加权 RRF：同一 chunk 被多路命中时只保留一条引用并获得更高融合分；最终继续遵守 `topK` 和单文档最大 chunk 数限制。
5. 引用元数据必须记录命中的查询类型、命中查询数、融合分、各路检索模式及降级原因。单路检索失败时保留其他路结果并标记降级；全部失败时才返回工具失败。

**Files:**

- Modify: `src/main/java/com/opspilot/diagnosis/tool/ToolInput.java`
- Modify: `src/main/java/com/opspilot/diagnosis/support/DiagnosisAgentGraphWorkflow.java`
- Modify: `src/main/java/com/opspilot/diagnosis/tool/impl/KnowledgeSearchTool.java`
- Create: `src/main/java/com/opspilot/diagnosis/support/KnowledgeQueryPlanner.java`
- Test: `src/test/java/com/opspilot/diagnosis/tool/impl/DiagnosisToolTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/service/impl/DiagnosisOrchestratorTest.java`

- [x] **Step 1: RED - 观测证据参与分开查询和复合查询**

为知识检索工具补充行为测试：存在 Prometheus/Loki 证据时，必须产生告警、指标、日志和复合查询；没有观测证据时保持原单查询行为。

- [x] **Step 2: GREEN - 实现受控查询规划和工作流上下文传递**

让知识检索工具只接收已完成的前序工具结果，规范化空白并限制证据条数和查询长度；不得把运行时证据写入知识库。

- [x] **Step 3: RED/GREEN - 实现跨查询融合、去重和引用元数据**

测试并实现基于 `chunkId` 的第二层加权 RRF、`topK`、单文档 chunk 上限、确定性排序和多查询命中来源记录。

- [x] **Step 4: RED/GREEN - 实现单路失败降级**

一条查询失败时结果仍为成功且证据标记降级；所有查询失败时返回 `FAILED`，错误信息不得吞掉失败查询类型。

- [x] **Step 5: 回归与真实诊断验证**

Run: `mvn -B -Dtest=DiagnosisToolTest,DiagnosisOrchestratorTest test`

再运行知识检索与 Agent 相关回归测试，并用已导入文档执行一组覆盖简短告警和复杂告警的真实诊断。只有记录实际命中率、引用完整率、延迟和失败数后，才能形成效果结论。

**验收标准：**

- Prometheus/Loki 的症状文本可在捕获到的检索请求中观察到，且分开查询与复合查询均实际执行。
- 重复 chunk 最终只生成一条知识库证据，多路命中信息可追踪，排序稳定。
- 任一检索通道失败不会丢弃其他通道已有引用，全部失败才使知识工具失败。
- 每条知识库证据继续保留 `documentId`、`documentVersionId`、`chunkId` 和来源定位，不出现无引用诊断结论。
- 查询数量、文本长度、最终 `topK` 和单文档 chunk 数均有硬上限，不因日志量放大模型输入和检索成本。

## 第三周：AI 编排、实时进度与演示工作台

### Task 9: 证据约束的 AI 诊断编排

**Status:** 已完成（2026-07-23）。本任务按用户要求统一回 Spring AI 技术栈：Agent 主流程使用 Spring AI Alibaba Graph 2.0 线的 `StateGraph` 编排；中转站 `/v1/responses` 只作为 OpenAI-compatible 模型接入，由 `WenwenResponsesChatModel` 适配为 Spring AI `ChatModel`，业务侧统一通过 `ChatClient` 调用；ZhipuAI starter 用于 RAG embedding，DeepSeek model 模块仅补齐 Graph 2.0 状态序列化器需要的消息类型 classpath，不作为 Agent 模型入口。

**Files:**
- Create: `src/main/java/com/opspilot/diagnosis/config/AgentModelProperties.java`
- Create: `src/main/java/com/opspilot/diagnosis/config/AgentChatClientConfiguration.java`
- Create: `src/main/java/com/opspilot/diagnosis/dto/EvidenceBundle.java`
- Create: `src/main/java/com/opspilot/diagnosis/dto/AlertProfile.java`
- Create: `src/main/java/com/opspilot/diagnosis/dto/IncidentTimeline.java`
- Create: `src/main/java/com/opspilot/diagnosis/dto/DiagnosticSignal.java`
- Create: `src/main/java/com/opspilot/diagnosis/dto/AgentDiagnosisInput.java`
- Create: `src/main/java/com/opspilot/diagnosis/dto/AgentDiagnosisOutput.java`
- Create: `src/main/java/com/opspilot/diagnosis/dto/RootCauseHypothesis.java`
- Create: `src/main/java/com/opspilot/diagnosis/dto/ScoredHypothesis.java`
- Create: `src/main/java/com/opspilot/diagnosis/dto/RecommendedAction.java`
- Create: `src/main/java/com/opspilot/diagnosis/service/AgentDiagnosisClient.java`
- Create: `src/main/java/com/opspilot/diagnosis/service/DiagnosisOrchestrator.java`
- Create: `src/main/java/com/opspilot/diagnosis/service/impl/WenwenResponsesChatModel.java`
- Create: `src/main/java/com/opspilot/diagnosis/service/impl/SpringAiAgentDiagnosisClient.java`
- Create: `src/main/java/com/opspilot/diagnosis/service/impl/DiagnosisOrchestratorImpl.java`
- Create: `src/main/java/com/opspilot/diagnosis/tool/DiagnosisTool.java`
- Create: `src/main/java/com/opspilot/diagnosis/tool/DiagnosisToolRegistry.java`
- Create: `src/main/java/com/opspilot/diagnosis/tool/ToolCall.java`
- Create: `src/main/java/com/opspilot/diagnosis/tool/ToolInput.java`
- Create: `src/main/java/com/opspilot/diagnosis/tool/ToolResult.java`
- Create: `src/main/java/com/opspilot/diagnosis/tool/ToolPlan.java`
- Create: `src/main/java/com/opspilot/diagnosis/tool/impl/MetricEvidenceTool.java`
- Create: `src/main/java/com/opspilot/diagnosis/tool/impl/LogEvidenceTool.java`
- Create: `src/main/java/com/opspilot/diagnosis/tool/impl/KnowledgeSearchTool.java`
- Create: `src/main/java/com/opspilot/diagnosis/support/ToolPlanFactory.java`
- Create: `src/main/java/com/opspilot/diagnosis/support/AgentEvidenceRegistry.java`
- Create: `src/main/java/com/opspilot/diagnosis/support/AgentEvidenceQualityEvaluator.java`
- Create: `src/main/java/com/opspilot/diagnosis/support/AlertProfileBuilder.java`
- Create: `src/main/java/com/opspilot/diagnosis/support/IncidentTimelineBuilder.java`
- Create: `src/main/java/com/opspilot/diagnosis/support/DiagnosticSignalExtractor.java`
- Create: `src/main/java/com/opspilot/diagnosis/support/RootCauseHypothesisGenerator.java`
- Create: `src/main/java/com/opspilot/diagnosis/support/HypothesisScorer.java`
- Create: `src/main/java/com/opspilot/diagnosis/support/RecommendedActionGenerator.java`
- Create: `src/main/java/com/opspilot/diagnosis/support/AgentPromptFactory.java`
- Create: `src/main/java/com/opspilot/diagnosis/support/AgentRetryExecutor.java`
- Create: `src/main/java/com/opspilot/diagnosis/support/AgentOutputParser.java`
- Create: `src/main/java/com/opspilot/diagnosis/support/AgentOutputValidator.java`
- Create: `src/main/java/com/opspilot/diagnosis/support/DiagnosisAgentGraphWorkflow.java`
- Create: `src/main/java/com/opspilot/diagnosis/entity/DiagnosisEvidenceEntity.java`
- Create: `src/main/java/com/opspilot/diagnosis/entity/DiagnosisResultEntity.java`
- Create: `src/main/java/com/opspilot/diagnosis/repository/DiagnosisEvidenceRepository.java`
- Create: `src/main/java/com/opspilot/diagnosis/repository/DiagnosisResultRepository.java`
- Create: `src/main/resources/prompts/diagnosis-system.st`
- Test: `src/test/java/com/opspilot/diagnosis/support/AgentEvidenceRegistryTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/support/AgentEvidenceQualityEvaluatorTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/tool/DiagnosisToolRegistryTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/tool/impl/DiagnosisToolTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/support/ToolPlanFactoryTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/support/AlertProfileBuilderTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/support/IncidentTimelineBuilderTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/support/DiagnosticSignalExtractorTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/support/RootCauseHypothesisGeneratorTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/support/HypothesisScorerTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/support/RecommendedActionGeneratorTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/support/AgentPromptFactoryTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/service/impl/WenwenResponsesAgentClientTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/support/AgentOutputValidatorTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/service/impl/DiagnosisOrchestratorTest.java`

- [x] **Step 1: 写 Agent 约束、流程和分层测试**

Agent 不自动执行运维命令，而是围绕 `diagnosis` 模块构建“证据约束型诊断 Agent”。模型输入先被拆成稳定业务阶段：证据登记、告警画像、时间线、异常信号、候选根因、规则评分、人工排查建议和最终报告。模型只负责窄任务生成，所有 evidenceId、置信度、越权动作和结构化 JSON 都由本地代码校验。

Spring AI 边界：`OPENAI_API_KEY` 用于 Agent 主模型，默认中转站 endpoint 为 `https://api.wenwenai.org/v1/responses`；`ZHIPU_KEY` 用于 Task 8 RAG Embedding。中转站 HTTP 细节被封装在 `WenwenResponsesChatModel`，上层只使用 Spring AI `ChatClient`。

- [x] **Step 2: 运行测试确认失败**

Run: `mvn -B -Dtest=AgentEvidenceRegistryTest,AgentEvidenceQualityEvaluatorTest,DiagnosisToolRegistryTest,DiagnosisToolTest,ToolPlanFactoryTest,AlertProfileBuilderTest,IncidentTimelineBuilderTest,DiagnosticSignalExtractorTest,RootCauseHypothesisGeneratorTest,HypothesisScorerTest,RecommendedActionGeneratorTest,AgentPromptFactoryTest,WenwenResponsesAgentClientTest,AgentOutputValidatorTest,DiagnosisOrchestratorTest test`

Expected: FAIL（红灯阶段缺少 Agent DTO、工具抽象、模型适配器和 Graph 工作流）。

- [x] **Step 3: 阶段 A：实现证据登记、告警画像和证据质量门禁**

`AgentEvidenceRegistry` 将告警、Prometheus、Loki 和 RAG 证据统一登记为 `alert:A1`、`metric:M1`、`log:L1`、`knowledge:K1` 等稳定 evidenceId。`AlertProfileBuilder` 生成可传给模型的告警画像。`AgentEvidenceQualityEvaluator` 输出 `SUFFICIENT`、`PARTIAL` 或 `INSUFFICIENT`；证据不足时不调用模型，直接降级。

- [x] **Step 4: 阶段 B：实现工具计划、时间线和异常信号提取**

`ToolPlanFactory` 固定生成 `metric.query -> log.search -> knowledge.search` 工具顺序。`DiagnosisToolRegistry` 只允许执行已注册工具。`MetricEvidenceTool`、`LogEvidenceTool`、`KnowledgeSearchTool` 分别复用 Task 7/8 的 Prometheus、Loki 和 RAG 能力。`IncidentTimelineBuilder` 与 `DiagnosticSignalExtractor` 把原始证据压缩成模型可读的异常信号。

- [x] **Step 5: 阶段 C：实现候选根因、规则评分和人工排查建议**

`RootCauseHypothesisGenerator` 只生成 1–3 个候选根因；`HypothesisScorer` 用指标、日志、知识库引用和反证对模型初始置信度做规则校准；`RecommendedActionGenerator` 只生成“人工排查建议”，禁止自动 SSH、删除资源或修改配置。

- [x] **Step 6: 阶段 D：实现 Spring AI 模型接入与失败重试**

`WenwenResponsesChatModel` 实现 Spring AI `ChatModel`，把中转站 Responses API 响应包装为 `ChatResponse`。`SpringAiAgentDiagnosisClient` 使用 `ChatClient` 调用模型。`AgentRetryExecutor` 只重试连接/读取超时、HTTP 429 和 5xx；HTTP 400/401/403/404 不重试，直接进入降级路径。

- [x] **Step 7: 阶段 E：实现结构化输出解析、修复和校验**

`AgentOutputParser` 只接受合法 JSON；`AgentOutputValidator` 校验字段完整性、置信度范围、evidenceId 是否真实存在以及建议是否越权。模型输出不合法时，生成器会携带校验错误再请求一次 JSON 修复，第二次仍失败则降级。

- [x] **Step 8: 阶段 F：实现 Spring AI Alibaba Graph 诊断编排**

`DiagnosisOrchestratorImpl` 保持 MVC serviceImpl 入口，只负责事务边界和用例调用。`DiagnosisAgentGraphWorkflow` 使用 Spring AI Alibaba Graph `StateGraph` 编排 `profile -> planTools -> callTools -> registerEvidence -> qualityGate -> buildTimeline -> extractSignals -> generateHypotheses -> scoreHypotheses -> generateActions -> validateAndComplete`。数据库状态仍映射到 Task 6 已定义的 `COLLECTING_EVIDENCE`、`RETRIEVING_KNOWLEDGE`、`REASONING`、`SUCCEEDED`、`DEGRADED`、`FAILED`。

- [x] **Step 9: 运行测试并提交**

Run: `mvn -B -Dtest=AgentEvidenceRegistryTest,AgentEvidenceQualityEvaluatorTest,DiagnosisToolRegistryTest,DiagnosisToolTest,ToolPlanFactoryTest,AlertProfileBuilderTest,IncidentTimelineBuilderTest,DiagnosticSignalExtractorTest,RootCauseHypothesisGeneratorTest,HypothesisScorerTest,RecommendedActionGeneratorTest,AgentPromptFactoryTest,WenwenResponsesAgentClientTest,AgentOutputValidatorTest,DiagnosisOrchestratorTest test`

Actual: PASS，`Tests run: 17, Failures: 0, Errors: 0, Skipped: 0`。

- [ ] **后续优化：Agent 生产侧有界并发执行**

本项来自 2026-07-23 的 Agent-only 50 条真实评测：顺序调用 50 次模型耗时约 5 分 38 秒，评测器改为 8 并发后降至约 50 秒，说明多条诊断任务之间必须支持并发执行。

优化方向：生产侧不要为每个告警简单 `new Thread`，而是采用有界并发模型：`Kafka 并发消费 / 诊断任务 worker -> 有界 Agent 线程池 -> 超时 + 重试 + 限流 + 降级`。单个诊断内部的根因生成、评分、建议生成仍按依赖顺序执行；不同告警之间允许并发。后续实现时需要补充队列容量、拒绝策略、模型并发上限、超时阈值、429/5xx 重试、降级输出以及并发压测。

- [ ] **后续优化：诊断 Memory 与用户-Agent 上下文交流**

当前 Task 9 只实现了单次诊断内的证据约束 Agent：RAG 知识库属于文档记忆，但尚未实现“系统自己经历过的诊断历史记忆”，也没有实现用户与 Agent 围绕某次诊断继续追问、补充信息、修正判断的会话上下文。后续需要设计两类 memory：第一类是业务诊断记忆，基于历史告警、历史证据、诊断结果和用户反馈，按 service、rule、fingerprint 与向量相似度检索相似事故，并作为 `SimilarIncidentEvidence` 进入下一次诊断；第二类是交互式会话记忆，支持用户对某次诊断继续问“为什么这么判断”“还有没有其他可能”“我补充一段日志后重新分析”，Agent 需要带着该诊断的上下文、已引用证据、用户追问和补充信息回答。该优化应在 Task10 进度/反馈能力稳定后再展开，避免把实时展示、反馈采集和多轮对话 memory 混在同一阶段实现。

```powershell
git add docs src/main/java/com/opspilot/diagnosis src/main/resources/prompts src/test/java/com/opspilot/diagnosis pom.xml
git commit -m "feat: orchestrate evidence-grounded AI diagnosis"
```


### Task 10: 进度事件、SSE 断线续传与查询 API

**Files:**
- Create: `src/main/java/com/opspilot/progress/service/ProgressEventService.java`
- Create: `src/main/java/com/opspilot/progress/service/impl/ProgressEventServiceImpl.java`
- Modify: `src/main/java/com/opspilot/progress/entity/ProgressEventEntity.java`（Task 6 已创建首个进度事件模型）
- Modify: `src/main/java/com/opspilot/progress/repository/ProgressEventRepository.java`（Task 6 已创建最小仓储）
- Create: `src/main/java/com/opspilot/progress/controller/DiagnosisProgressController.java`
- Create: `src/main/java/com/opspilot/diagnosis/controller/DiagnosisQueryController.java`
- Create: `src/main/java/com/opspilot/diagnosis/dto/DiagnosisDetailResponse.java`
- Create: `src/main/java/com/opspilot/diagnosis/controller/DiagnosisFeedbackController.java`
- Create: `src/main/java/com/opspilot/diagnosis/entity/DiagnosisFeedbackEntity.java`
- Create: `src/main/resources/db/migration/V3__diagnosis_feedback.sql`
- Test: `src/test/java/com/opspilot/progress/controller/DiagnosisProgressControllerTest.java`
- Test: `src/test/java/com/opspilot/diagnosis/controller/DiagnosisFeedbackControllerTest.java`

- [x] **Step 1: 写 SSE 行为测试**

首次连接 `/api/v1/diagnoses/{id}/events` 依次收到持久化事件；携带 `Last-Event-ID: 3` 时只返回序号大于 3 的事件；每 15 秒发送 heartbeat；任务进入终态后发送 `complete` 并关闭连接。反馈接口 `POST /api/v1/diagnoses/{id}/feedback` 只接受 `HELPFUL` 或 `NOT_HELPFUL` 和最多 500 字的 comment；同一诊断与匿名 session 只能保留一条反馈。

- [x] **Step 2: 运行测试确认失败**

Run: `mvn -B -Dtest=DiagnosisProgressControllerTest,DiagnosisFeedbackControllerTest test`

Expected: FAIL。

- [x] **Step 3: 实现进度流与查询**

进度先持久化再推送；单节点使用内存 emitter registry，断线恢复从 PostgreSQL 读取。查询 API 提供分页告警列表和单个诊断详情，证据与引用按采集顺序返回，不暴露内部 prompt 或密钥。`V3__diagnosis_feedback.sql` 建立反馈表和 `(diagnosis_id, session_id)` 唯一约束，Controller 对重复提交执行更新而不是新增。

- [x] **Step 4: 运行测试并提交**

Run: `mvn -B -Dtest=DiagnosisProgressControllerTest,DiagnosisFeedbackControllerTest test`

Expected: PASS。

实际完成记录：

- RED：`mvn -B -Dtest=DiagnosisProgressControllerTest,DiagnosisFeedbackControllerTest,DiagnosisQueryControllerTest test`，首次失败于缺少 Task10 Controller/Service/DTO 与进度补发能力。
- GREEN：`mvn -B -Dtest=DiagnosisProgressControllerTest,DiagnosisFeedbackControllerTest,DiagnosisQueryControllerTest,DiagnosisFeedbackServiceImplTest,AlertAcceptedConsumerServiceImplTest,DiagnosisOrchestratorTest test`，结果 `Tests run: 8, Failures: 0, Errors: 0, Skipped: 0`。
- 非 Docker 回归：`mvn -B -Dtest=AiEmbeddingLocalConfigurationTest,PersistenceArchitectureTest,DiagnosisProgressControllerTest,KnowledgeControllerTest,DocumentParserTest,KnowledgeChunkerTest,KnowledgeDocumentServiceImplTest,KnowledgeRetrieverTest,EvidenceClientTest,KafkaErrorConfigurationTest,AlertAcceptedEventTest,OutboxEventEntityTest,OutboxPublisherServiceImplTest,DiagnosisFeedbackControllerTest,DiagnosisQueryControllerTest,DiagnosisTaskEntityTest,AgentDiagnosisEvaluationTest,AgentEvidenceQualityEvaluatorTest,AgentEvidenceRegistryTest,AgentOutputValidatorTest,AgentPromptFactoryTest,AlertProfileBuilderTest,DiagnosisStateMachineTest,DiagnosticSignalExtractorTest,HypothesisScorerTest,IncidentTimelineBuilderTest,RecommendedActionGeneratorTest,RootCauseHypothesisGeneratorTest,ToolPlanFactoryTest,DiagnosisToolRegistryTest,DiagnosisToolTest,AlertAcceptedConsumerServiceImplTest,DiagnosisFeedbackServiceImplTest,DiagnosisOrchestratorTest,WenwenResponsesAgentClientTest,AlertWebhookControllerTest,AlertFingerprintTest,TransientDatabaseRetryExecutorTest,AlertIngestionServiceImplTest,AlertPersistenceServiceImplTest,AlertSuppressionServiceImplTest test`，结果 `Tests run: 78, Failures: 0, Errors: 0, Skipped: 1`，跳过项为需显式开启的 Agent 评测集。
- 真实 VM schema smoke：启动 Linux Docker 中 PostgreSQL/Kafka 后运行 `mvn -B -Dtest=LocalVmTask10SchemaSmokeTest test`，结果 `Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`；该测试为一次性环境探针，已删除，不进入仓库。

```powershell
git add src/main/java/com/opspilot/progress src/main/java/com/opspilot/diagnosis/controller src/main/java/com/opspilot/diagnosis/dto src/main/java/com/opspilot/diagnosis/entity/DiagnosisFeedbackEntity.java src/main/resources/db/migration/V3__diagnosis_feedback.sql src/test/java/com/opspilot/progress src/test/java/com/opspilot/diagnosis/controller/DiagnosisFeedbackControllerTest.java
git commit -m "feat: stream resumable diagnosis progress"
```

### Task 11: 简洁诊断工作台

**Files:**
- Create: `src/main/java/com/opspilot/workbench/controller/WorkbenchController.java`
- Create: `src/main/resources/templates/index.html`
- Create: `src/main/resources/templates/diagnosis.html`
- Create: `src/main/resources/static/app.css`
- Create: `src/main/resources/static/diagnosis.js`
- Test: `src/test/java/com/opspilot/workbench/controller/WorkbenchControllerTest.java`

- [x] **Step 1: 写页面烟雾测试**

验证 `/` 返回 200，包含告警列表容器；`/diagnoses/{id}` 返回 200，包含状态、时间线、证据、引用、根因候选和处置建议区域；未知 ID 返回 404 页面。

- [x] **Step 2: 运行测试确认失败**

Run: `mvn -B -Dtest=WorkbenchControllerTest test`

Expected: FAIL。

- [x] **Step 3: 实现无构建链工作台**

使用 Thymeleaf 服务端渲染和原生 `EventSource`。状态色仅作辅助，文本始终显示；诊断页将 evidence ID 与引用来源做可点击对应；移动端保持单列可读。前端不引入 Node 构建系统。

- [x] **Step 4: 运行测试并提交**

Run: `mvn -B -Dtest=WorkbenchControllerTest test`

Expected: PASS。

实际完成记录：

- RED：`mvn -B -Dtest=WorkbenchControllerTest test`，首次失败于缺少 `WorkbenchController`；同时发现 Spring Boot 4 的 `@WebMvcTest` 包名应使用 `org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest`。
- GREEN：`mvn -B -Dtest=WorkbenchControllerTest test`，结果 `Tests run: 3, Failures: 0, Errors: 0, Skipped: 0`。
- Web 层回归：`mvn -B -Dtest=WorkbenchControllerTest,DiagnosisProgressControllerTest,DiagnosisFeedbackControllerTest,DiagnosisQueryControllerTest,AlertWebhookControllerTest,KnowledgeControllerTest test`，结果 `Tests run: 14, Failures: 0, Errors: 0, Skipped: 0`。
- 非 Docker 回归：`mvn -B -Dtest=AiEmbeddingLocalConfigurationTest,PersistenceArchitectureTest,WorkbenchControllerTest,DiagnosisProgressControllerTest,KnowledgeControllerTest,DocumentParserTest,KnowledgeChunkerTest,KnowledgeDocumentServiceImplTest,KnowledgeRetrieverTest,EvidenceClientTest,KafkaErrorConfigurationTest,AlertAcceptedEventTest,OutboxEventEntityTest,OutboxPublisherServiceImplTest,DiagnosisFeedbackControllerTest,DiagnosisQueryControllerTest,DiagnosisTaskEntityTest,AgentDiagnosisEvaluationTest,AgentEvidenceQualityEvaluatorTest,AgentEvidenceRegistryTest,AgentOutputValidatorTest,AgentPromptFactoryTest,AlertProfileBuilderTest,DiagnosisStateMachineTest,DiagnosticSignalExtractorTest,HypothesisScorerTest,IncidentTimelineBuilderTest,RecommendedActionGeneratorTest,RootCauseHypothesisGeneratorTest,ToolPlanFactoryTest,DiagnosisToolRegistryTest,DiagnosisToolTest,AlertAcceptedConsumerServiceImplTest,DiagnosisFeedbackServiceImplTest,DiagnosisOrchestratorTest,WenwenResponsesAgentClientTest,AlertWebhookControllerTest,AlertFingerprintTest,TransientDatabaseRetryExecutorTest,AlertIngestionServiceImplTest,AlertPersistenceServiceImplTest,AlertSuppressionServiceImplTest test`，结果 `Tests run: 81, Failures: 0, Errors: 0, Skipped: 1`，跳过项为需显式开启的 Agent 评测集。
- 视觉验证：本地以 `--server.port=18080 --spring.kafka.listener.auto-startup=false` 启动应用，使用 Edge/Playwright 检查桌面与移动端首页截图；确认标题断行、卡片留白、按钮换行和单列移动端布局可读。

- 2026-07-28 前端返工完成记录：按用户最新要求仅完成桌面网页端，移动端延期；首页改为真实 Incident Command Center，新增 `WorkbenchQueryService` / `WorkbenchQueryServiceImpl` / `WorkbenchQueryRepository` / `WorkbenchQueryRepository.xml`，通过 MyBatis XML 聚合 `diagnosis_task`、`alert`、`diagnosis_result` 与 `progress_event`；详情页补齐 Alert Context、AI Analysis、Root Cause、Evidence Trail、Citation、Action、Live Timeline 与 Feedback；CSS/JS 重写为深色开发者工具风格与轻量实时交互。
- 2026-07-28 返工测试记录：`mvn -B -Dtest=WorkbenchControllerTest test` 通过，结果 `Tests run: 4, Failures: 0, Errors: 0, Skipped: 0`；Web 回归 `mvn -B -Dtest=WorkbenchControllerTest,DiagnosisProgressControllerTest,DiagnosisFeedbackControllerTest,DiagnosisQueryControllerTest,AlertWebhookControllerTest,KnowledgeControllerTest test` 通过，结果 `Tests run: 15, Failures: 0, Errors: 0, Skipped: 0`；真实页面探测 `GET http://127.0.0.1:18080/` 与 `GET http://127.0.0.1:18080/diagnoses/163` 均返回 200，并完成 Edge/Playwright 桌面截图检查。

```powershell
git add src/main/java/com/opspilot/workbench src/main/resources/templates src/main/resources/static src/test/java/com/opspilot/workbench
git commit -m "feat: add live diagnosis workbench"
```

### Task 12: 可重复故障演示

**Files:**
- Create: `demo/pom.xml`
- Create: `demo/src/main/java/com/opspilot/demo/DemoApplication.java`
- Create: `demo/src/main/java/com/opspilot/demo/controller/CheckoutController.java`
- Create: `demo/src/main/java/com/opspilot/demo/controller/FaultController.java`
- Create: `demo/src/main/java/com/opspilot/demo/service/FaultScenarioService.java`
- Create: `demo/src/main/java/com/opspilot/demo/service/impl/FaultScenarioServiceImpl.java`
- Test: `demo/src/test/java/com/opspilot/demo/controller/FaultScenarioTest.java`
- Create: `observability/prometheus/prometheus.yml`
- Create: `observability/prometheus/alerts.yml`
- Create: `observability/alertmanager/alertmanager.yml`
- Create: `docs/demo-script.md`

- [ ] **Step 1: 写故障场景测试**

正常模式下 `/checkout` P95 小于 100ms；调用 `POST /internal/faults/latency?enabled=true` 后响应延迟为 800ms 至 1200ms；关闭后恢复。故障接口仅在 `demo` profile 启用。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -B -f demo/pom.xml test`

Expected: FAIL。

- [ ] **Step 3: 实现示例服务与告警规则**

Prometheus 每 5 秒采集 demo 服务；规则 `DemoCheckoutHighLatency` 在 P95 超过 500ms 持续 30 秒时发送至 Alertmanager。`alertmanager.yml` 将告警转发至 `http://opspilot:8080/api/v1/alerts/webhook`，本地演示等待时间为 5 秒。`docs/demo-script.md` 给出启动、导入运行手册、开启故障、观察诊断、关闭故障的准确命令。

- [ ] **Step 4: 运行测试并提交**

Run: `mvn -B -f demo/pom.xml test`

Expected: PASS。

```powershell
git add demo observability/prometheus docs/demo-script.md
git commit -m "feat: add reproducible latency incident demo"
```

## 第四周：可观测性、压测与交付包装

### Task 13: 指标、追踪、Grafana 与故障测试

**Files:**
- Create: `src/main/java/com/opspilot/observability/support/OpsPilotMetrics.java`
- Create: `observability/grafana/provisioning/datasources/datasources.yml`
- Create: `observability/grafana/provisioning/dashboards/dashboards.yml`
- Create: `observability/grafana/dashboards/opspilot.json`
- Create: `observability/loki/loki.yml`
- Test: `src/test/java/com/opspilot/observability/support/OpsPilotMetricsTest.java`
- Test: `src/test/java/com/opspilot/observability/support/DependencyFailureTest.java`

- [ ] **Step 1: 写指标与故障测试**

断言存在 `opspilot_alerts_received_total`、`opspilot_alerts_suppressed_total`、`opspilot_diagnosis_duration_seconds`、`opspilot_model_inflight`、`opspilot_model_failures_total` 和 `opspilot_kafka_consumer_lag`。使用 Toxiproxy 模拟模型超时、Redis 断连和 Kafka 重复消息，分别断言降级、数据库唯一约束兜底和单任务结果。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -B -Dtest=OpsPilotMetricsTest,DependencyFailureTest test`

Expected: FAIL。

- [ ] **Step 3: 实现指标和仪表盘**

Grafana 面板至少包含接入 QPS、P95、抑制率、Kafka lag、各诊断阶段耗时、模型并发、模型失败率和终态分布。日志输出 JSON，并自动携带 `traceId`、`alertId`、`diagnosisId`。

- [ ] **Step 4: 运行全部自动化测试并提交**

Run: `mvn -B verify`

Expected: `BUILD SUCCESS`，无失败或跳过的关键集成测试。

```powershell
git add src observability
git commit -m "feat: add platform observability and resilience tests"
```

### Task 14: k6 压测、验收和项目文档

**Files:**
- Create: `load-tests/webhook-normal.js`
- Create: `load-tests/alert-storm.js`
- Create: `load-tests/README.md`
- Create: `docs/load-test-report.md`
- Create: `docs/architecture.md`
- Create: `docs/rag-evaluation.md`
- Create: `README.md`
- Modify: `compose.yaml`

- [ ] **Step 1: 编写两类可重复压测**

`webhook-normal.js` 在 60 秒内逐步升至 1000 VUs，使用不同指纹；阈值为 `http_req_failed < 1%`、`p(95) < 100ms`。`alert-storm.js` 使用同一指纹发送 10,000 次请求，断言系统只创建一个诊断任务且抑制率超过 90%。脚本通过环境变量读取 base URL，不包含凭据。

- [ ] **Step 2: 建立压测前基线**

```powershell
docker compose up -d --build
k6 run load-tests/webhook-normal.js
k6 run load-tests/alert-storm.js
```

Expected: 两份完整 k6 summary。将硬件、JVM 参数、容器资源、吞吐、P50/P95/P99、错误率、抑制率和 Kafka lag 写入 `docs/load-test-report.md`。

- [ ] **Step 3: 只针对实测瓶颈优化并复测**

按指标证据选择一项最小优化，例如数据库批量 Outbox、Redis 脚本键分散或 Kafka consumer 并发；在报告中记录瓶颈证据、改动、前后数据和副作用。不得为了好看删除失败样本。

- [ ] **Step 4: 执行最终验收**

```powershell
mvn -B clean verify
docker compose config --quiet
docker compose up -d --build
docker compose ps
```

Expected: Maven `BUILD SUCCESS`；Compose 配置合法；postgres、redis、kafka、alertmanager、prometheus、loki、grafana、opspilot 和 demo 均 healthy。按 `docs/demo-script.md` 完整演示一次，并确认模型不可用时仍产生 `DEGRADED` 报告。

- [ ] **Step 5: 完成交付文档**

`README.md` 包含项目价值、架构图、功能、快速启动、演示 GIF/视频链接、测试命令、压测结果和安全边界。`docs/rag-evaluation.md` 保存约 30 个问题的检索命中率和引用准确率；简历只引用最终实测数字。

- [ ] **Step 6: 提交最终交付物**

```powershell
git add README.md compose.yaml load-tests docs observability
git commit -m "docs: complete OpsPilot delivery evidence"
git status --short
```

Expected: 工作区为空。

## 1 个月执行节奏

- 第 1 周完成 Task 1–5：每天至少一次绿色提交，周末能接收告警并可靠进入 Kafka。
- 第 2 周完成 Task 6–8：周末能从真实 Prometheus/Loki 和知识库返回带引用的证据包。
- 第 3 周完成 Task 9–12：周末能演示故障触发到诊断结论的完整闭环。
- 第 4 周完成 Task 13–14：以自动化测试、压测报告、仪表盘和演示材料完成项目包装。

每日结束前运行受影响模块测试；每个任务结束后提交。若延期，按 k3s、第二故障、重排、多模型路由的顺序删除增强项，不得删除幂等、降级、证据引用和压测。
