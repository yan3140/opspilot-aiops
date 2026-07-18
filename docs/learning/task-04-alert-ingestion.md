# Task 04：Webhook 接入、Redis 去重与限流

## 1. 阶段目标

本阶段把外部告警变成受控的内部写入：HTTP 请求先校验，再用 Redis 原子判定接受、重复或限流。输入是服务、环境、规则和标签；普通 JSON API 统一输出 `code`、`message`、`data`，HTTP 状态仍表达协议语义（`202`、`400`、`429`、`500`）。依赖 Task 2 的表与 Redis、Task 3 的稳定指纹；Outbox/Kafka 留给 Task 5。

## 2. 完成内容

- `AlertWebhookController` 与 `AlertManagerPayload`：`POST /api/v1/alerts/webhook`，校验必填字段。
- `AlertSuppressionService` / `AlertSuppressionServiceImpl` 与 `accept-alert.lua`：接口声明抑制能力，实现类执行 Lua 脚本完成秒级计数、指纹计数和 TTL。
- `AlertIngestionService` / `AlertIngestionServiceImpl`：接口声明接入能力，实现类首次保存 `AlertEntity`，重复更新聚合并保存 `AlertOccurrenceEntity`，限流不访问数据库。
- 新增 occurrence repository、Spring Boot 4 MVC 测试 starter，以及 `shared/api` 中的 `ApiResponse`、错误码和全局异常映射。

当前告警模块采用传统 Spring MVC 目录：`controller` 接收 HTTP，`service` 只声明业务接口，`service/impl` 放接入和 Redis 抑制的具体实现，`repository` 读写数据库，`entity` 映射表，`dto` 承载请求和服务返回值，`exception` 放业务异常，`support` 放稳定指纹等无状态辅助类型。

本阶段未创建 Outbox、Kafka topic、消费者、重试或死信；这些是 Task 5/6 的职责。

## 3. 执行流程

1. Controller 用 Bean Validation 拒绝缺少 `service` 的请求。
2. payload 转为不可变 `IncomingAlert`，计算 Task 3 指纹。
3. Lua 先递增全局秒级键；超限返回 `RATE_LIMITED`，不再碰指纹键。
4. 未超限时递增指纹键：首次为 `ACCEPTED`，窗口内为 `DUPLICATE`。
5. 服务在事务内按决策保存新告警或新增 occurrence；限流抛异常，由全局 Advice 映射 429。
6. Controller 成功时返回统一 `SUCCESS` 响应；校验、限流和未知异常分别返回统一错误码，且不泄露内部异常文本。

```mermaid
flowchart LR
    H[Webhook] --> V[校验]
    V --> F[稳定指纹]
    F --> L[Redis Lua]
    L -->|ACCEPTED| A[保存 Alert]
    L -->|DUPLICATE 且主告警存在| O[更新 Alert + 保存 Occurrence]
    L -->|DUPLICATE 且主告警缺失| X[Task 5 恢复 Alert + Outbox]
    L -->|RATE_LIMITED| R[全局异常映射 429]
```

Redis 调用是网络边界，不参与 PostgreSQL 事务。Task 5 已将数据库写入拆到独立 `AlertPersistenceServiceImpl`：一次请求只执行一次 Redis，数据库瞬时故障最多尝试 3 次；`DUPLICATE` 但主告警缺失时恢复 Alert + Outbox。

## 4. 核心知识点

`AlertFingerprint` 是业务聚合键；`pod` 等易变标签不会把同一故障拆成新 Redis 键。Lua 的价值是把“读计数、加一、设置过期、判断”放在 Redis 单线程脚本内，避免多个请求竞争。

白名单稳定标签解决“同一故障”；全局秒级键解决“总体流量”；两个键不能互相替代。`AlertSuppressionService` 只声明抑制能力，`AlertSuppressionServiceImpl` 封装 Redis Lua 调用；`AlertIngestionServiceImpl` 读取它返回的 `AlertDecision`、count、TTL，并在 Task 5 后把事务持久化委托给 `AlertPersistenceServiceImpl`。

`AlertEntity.recordDuplicate()` 更新聚合次数/最后出现时间，`AlertOccurrenceEntity` 保留每次审计快照。前者利于工作台查询，后者利于回溯；不把每次告警都误当成独立诊断。

`ApiResponse<T>` 是普通 JSON API 的外层契约：成功固定为 `SUCCESS`，失败由 `ApiErrorCode` 同时定义机器可读 code、中文 message 和 HTTP 状态。`GlobalApiExceptionHandler` 只处理 Controller 抛出的异常；它不通过 `ResponseBodyAdvice` 强行包装所有响应，因此未来的 SSE 和 Actuator 协议不会被破坏。

秒级限流依赖时间边界。`AlertSuppressionServiceImpl` 在生产构造器中使用 `Clock.systemUTC()`，测试构造器可接收固定 `Clock`；这使“同一秒内第三个请求被限流”的测试不会因机器恰好跨秒而偶发失败。

## 5. 关键代码讲解

[`accept-alert.lua`](../../src/main/resources/redis/accept-alert.lua) 先处理全局键，超限即返回；只有未超限才递增指纹键，因此被拒绝请求不会污染重复计数。[`AlertIngestionServiceImpl`](../../src/main/java/com/opspilot/alert/service/impl/AlertIngestionServiceImpl.java) 用 `switch` 将三个决策显式分开，`RATE_LIMITED` 分支在任何 repository 调用前退出。

[`ApiResponse`](../../src/main/java/com/opspilot/shared/api/ApiResponse.java) 把成功与失败的字段顺序固定为 `code`、`message`、`data`。[`GlobalApiExceptionHandler`](../../src/main/java/com/opspilot/shared/api/GlobalApiExceptionHandler.java) 将 Bean Validation 的字段错误放入 `data`，将限流和未知异常映射为安全的业务码；未知异常不会把数据库、Redis 或堆栈细节返回给调用者。

`AlertWebhookControllerTest` 验证 HTTP 契约；`AlertIngestionServiceImplTest` 验证决策与重试编排；`AlertPersistenceServiceImplTest` 验证数据库写入分支；`AlertSuppressionServiceImplTest` 使用真实 Redis 容器验证脚本行为。这些测试分别保护接口、应用规则、事务职责和基础设施协议。

## 6. 设计取舍

当前用一个 Lua 脚本而非 Java 的 `GET`/`SET` 多次往返：后者在并发下会产生竞态。当前键按单个全局秒限流，简单但可能让一个服务影响另一个服务；真实大型系统可改为按租户/服务分片的令牌桶。

结果、限流、重复记录没有拆成更多表；Redis 是短期控制面，PostgreSQL 是审计/业务事实。Outbox 不提前塞进本 Task，避免在没有事件模型时制造浅模块。响应统一采用显式 `ApiResponse` 而非全局自动包装：前者让每个 JSON Controller 的契约可见，后者会误处理 SSE、文件下载或监控端点。当前选择 MVC 而不继续保留 Port/Adapter：模块只有一种 Redis 实现，直连 `AlertSuppressionService` 更易理解；未来确有多种抑制实现、跨服务边界或替换成本时，再提取接口并非困难。

## 7. 高并发、可靠性与 AI 意义

Lua 保证单 Redis 实例内原子性，TTL 防止键无限增长。Task 5 已接入数据库有限重试、缺失记录恢复和 Outbox，但 Redis 不可用、主从切换、跨 Redis 分片以及吞吐量仍未压测；Kafka 采用至少一次投递，因此不能声称端到端 exactly-once。

本阶段不调用 AI；它通过抑制重复告警保护后续昂贵模型调用，避免告警风暴放大模型成本。

## 8. 问题与排查过程

1. 初始 MockMvc 测试缺少 Spring Boot 4 的 MVC 测试模块；加入 `spring-boot-starter-webmvc-test` 后使用真实 `@WebMvcTest`。
2. 完整上下文首次失败：adapter 有两个构造器，Spring 无法选择。给生产构造器标记 `@Autowired` 后通过。
3. 429 测试先失败并抛出未处理异常；增加 `@RestControllerAdvice` 后稳定返回 429。
4. 收尾时发现成功、校验错误和限流错误的 JSON 结构不一致；先将 MockMvc 断言改为统一外层结构，得到 3 个失败，再添加共享响应类型和全局异常处理器后通过。额外测试确认未知异常仅返回安全的 `INTERNAL_ERROR`。
5. MVC 重构后的完整回归首次有 1 项失败：三个限流请求跨越秒边界，第三个进入新 Redis 键而返回 `ACCEPTED`。将时间源改为可注入 `Clock`，测试使用固定时间后完整回归稳定通过。

## 9. 测试与验证

- RED：`AlertWebhookControllerTest`，Controller/Service 类型不存在；随后通过。
- RED：`AlertSuppressionServiceImplTest` 对应的 Lua 抑制实现与决策类型不存在；随后 2/0/0/0。
- RED：`AlertIngestionServiceImplTest`，occurrence repository、聚合更新、限流异常不存在；随后 3/0/0/0。
- 最初最终命令：`mvn -B -Dtest=AlertWebhookControllerTest,AlertIngestionServiceImplTest,AlertSuppressionServiceImplTest,InfrastructureTest test`（临时 SSH Docker 隧道与 Dragonwell 21）。重构后以 MVC 接口/实现结构再次回归。
- 响应收尾 RED：`mvn -B -Dtest=AlertWebhookControllerTest test`，结果 3 个断言失败，证明旧契约不统一；实现后同命令结果 4/0/0/0（Dragonwell 21）。
- 响应收尾回归：`mvn -B -Dtest=AlertWebhookControllerTest,AlertIngestionServiceImplTest test`，结果 7/0/0/0（Dragonwell 21）。
- MVC 重构：先运行 7/0/0/0 基线，再只移动包、收敛 `Port/Adapter` 为 `AlertSuppressionService`；完整命令 `mvn -B -Dtest=AlertWebhookControllerTest,AlertIngestionServiceImplTest,AlertSuppressionServiceImplTest,InfrastructureTest test` 在临时 SSH Docker 隧道与 Dragonwell 21 环境下结果为 11/0/0/0。

未验证：真实 Alertmanager 完整 payload 格式、Redis 故障降级、并发压测和远程开发库的 Flyway 执行。

## 10. 面试讲解

60 秒：OpsPilot 的告警入口先计算稳定指纹，再用 Redis Lua 在一次执行中完成全局限流和窗口去重。首次告警保存聚合记录，正常重复告警更新次数并留审计记录，超限直接 429。Task 5 进一步保证一次请求只执行一次 Redis，数据库瞬时故障有限重试；若 Redis 判重但数据库无主告警，则恢复 Alert + Outbox。Lua 消除 Redis 多命令竞态，PostgreSQL 事务只覆盖数据库写入。

问题：为什么 Lua？原子避免竞态。为什么仍保存 occurrence？审计与趋势。Redis 挂了怎么办？后续由数据库唯一约束兜底，但本阶段未实现降级。为什么 429 不写库？保护下游。为什么 Outbox 后置？它需要独立事件模型与同事务测试。

追问：全局限流公平吗？不完全公平，可按服务分片。Redis 重复键与数据库不一致怎么办？Task 5 在数据库无主告警时恢复 Alert + Outbox，并只重试独立 PostgreSQL 事务，不重复执行 Lua。简历可写 Redis Lua 告警去重/限流和真实容器测试；不能写 QPS、抑制率或生产可靠性数字。

## 11. 掌握检查

1. 为什么 `INCR` 和 `EXPIRE` 要在 Lua 中？
2. 如果先递增指纹键、再判断全局限流会怎样？
3. 为什么 `RATE_LIMITED` 不应写 occurrence？
4. 去掉 `AlertOccurrenceEntity` 会失去什么？

<details><summary>参考答案</summary>

1. 避免并发间隔。2. 被拒请求会污染重复统计。3. 它未被系统接收。4. 无法审计每次原始观测与时间。

</details>

## 12. 扩展练习

1. 简单，20 分钟：为 Redis 键 TTL 写断言。
2. 中等，40 分钟：按 service 拆分限流键并增加测试。
3. 中等，60 分钟：用并发 100 请求验证 Lua 只有一个 ACCEPTED；该实验不自动加入范围。
