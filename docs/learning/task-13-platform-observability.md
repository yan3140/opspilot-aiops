# Task 13 学习报告：平台指标、日志与 Grafana 可观测性

## 5.1 阶段目标

本阶段解决的问题是：Task 12 已经能制造可重复延迟故障并把 Alertmanager 告警送进 OpsPilot，但平台自身还缺少“看见瓶颈”的能力。没有平台指标和仪表盘，Task 14 做压测时只能看到 k6 的外部延迟，无法判断瓶颈在 webhook、Redis、PostgreSQL、Outbox、Kafka consumer、诊断编排还是模型调用。

Task 13 位于完整链路的横向观测层，覆盖：

1. 告警接入数量和抑制数量。
2. 诊断编排耗时。
3. 模型调用并发和失败次数。
4. Kafka consumer lag 的指标入口。
5. JSON 日志和 trace/alert/diagnosis 关联字段。
6. Grafana 数据源、仪表盘和 Loki 配置。

输入是各业务模块发生的运行事件；输出是 Micrometer 指标、JSON 日志和 Grafana 面板配置。

## 5.2 完成内容

新增或修改的关键文件：

- `src/main/java/com/opspilot/observability/support/OpsPilotMetrics.java`：平台级指标门面。
- `src/main/java/com/opspilot/alert/service/impl/AlertIngestionServiceImpl.java`：记录告警接入和去重/限流抑制指标。
- `src/main/java/com/opspilot/diagnosis/service/impl/DiagnosisOrchestratorImpl.java`：记录诊断耗时，并把 `alertId`、`diagnosisId` 放入 MDC。
- `src/main/java/com/opspilot/diagnosis/service/impl/SpringAiAgentDiagnosisClient.java`：记录模型 inflight 和模型失败指标。
- `src/main/resources/logback-spring.xml`：输出 JSON 日志，包含 `traceId`、`spanId`、`alertId`、`diagnosisId` 字段。
- `observability/grafana/provisioning/datasources/datasources.yml`：配置 Prometheus 和 Loki 数据源。
- `observability/grafana/provisioning/dashboards/dashboards.yml`：配置 dashboard 自动加载目录。
- `observability/grafana/dashboards/opspilot.json`：OpsPilot 平台仪表盘。
- `observability/loki/loki.yml`：Loki 本地文件存储配置。
- `src/test/java/com/opspilot/observability/support/OpsPilotMetricsTest.java`：指标注册和更新测试。
- `src/test/java/com/opspilot/observability/support/DependencyFailureTest.java`：依赖失败和幂等行为测试。

本阶段没有做的内容：

- 没有把 Grafana/Loki 配置挂进 `compose.yaml`，因为实施计划把 Compose 终态集成放在 Task 14。
- 没有引入 Toxiproxy 容器做网络级故障注入；本阶段用服务边界模拟模型超时、Redis 失败和 Kafka 重复事件。网络级 Toxiproxy 验证可在后续扩展中补充。
- Kafka lag 当前提供平台指标入口和 Grafana 面板，尚未接入真实 consumer group lag 周期采集。

## 5.3 执行流程

一次告警进入后的指标流如下：

1. `AlertWebhookController` 调用 `AlertIngestionServiceImpl.ingest`。
2. `AlertIngestionServiceImpl` 先调用 `OpsPilotMetrics.recordAlertReceived`。
3. Redis Lua 返回 `DUPLICATE` 或 `RATE_LIMITED` 时，调用 `recordAlertSuppressed`。
4. 事件进入 Kafka 后，consumer 创建或跳过诊断任务；重复 eventId 直接返回，避免重复任务。
5. `DiagnosisOrchestratorImpl.diagnose` 在 MDC 中设置 `alertId` 和 `diagnosisId`。
6. `OpsPilotMetrics.recordDiagnosis(task::status, ...)` 包住整个 Graph 诊断流程，结束时按最终状态记录耗时。
7. `SpringAiAgentDiagnosisClient.complete` 调用模型时增加 `opspilot_model_inflight`，异常时增加 `opspilot_model_failures`，finally 中归零 inflight。
8. Prometheus scrape `/actuator/prometheus`，Grafana 用 dashboard JSON 展示 QPS、P95、抑制率、Kafka lag、诊断耗时、模型并发、模型失败和日志。

```mermaid
sequenceDiagram
    participant Webhook as AlertWebhookController
    participant Ingest as AlertIngestionServiceImpl
    participant Metrics as OpsPilotMetrics
    participant Redis as Redis Lua
    participant Kafka as Kafka Consumer
    participant Orchestrator as DiagnosisOrchestratorImpl
    participant Model as SpringAiAgentDiagnosisClient
    participant Prom as Prometheus/Grafana

    Webhook->>Ingest: ingest(alert)
    Ingest->>Metrics: recordAlertReceived
    Ingest->>Redis: suppress(fingerprint)
    Redis-->>Ingest: ACCEPTED/DUPLICATE/RATE_LIMITED
    Ingest->>Metrics: recordAlertSuppressed when suppressed
    Kafka->>Orchestrator: diagnose(task, alert)
    Orchestrator->>Metrics: recordDiagnosis(task::status)
    Orchestrator->>Model: complete(prompt)
    Model->>Metrics: model inflight + failures
    Prom->>Metrics: scrape /actuator/prometheus
```

事务边界没有改变。指标记录与业务状态写入不是同一个一致性边界，指标是观测数据，数据库仍是业务事实来源。

## 5.4 核心知识点

### Micrometer

Micrometer 是 Spring Boot 生态里的指标门面。业务代码只注册 Counter、Timer 和 Gauge，具体导出给 Prometheus、StatsD 还是其他系统由 registry 决定。

本项目新增的关键指标：

- `opspilot_alerts_received`：Prometheus 导出为 `opspilot_alerts_received_total`。
- `opspilot_alerts_suppressed`：导出为 `opspilot_alerts_suppressed_total`。
- `opspilot_diagnosis_duration`：Timer 导出为 `_seconds_count`、`_seconds_sum`、`_seconds_bucket`。
- `opspilot_model_inflight`：Gauge，表示模型并发调用数。
- `opspilot_model_failures`：导出为 `opspilot_model_failures_total`。
- `opspilot_kafka_consumer_lag`：Gauge，保留 lag 指标入口。

### Counter、Timer、Gauge 的区别

Counter 只能递增，适合告警接入总数、抑制总数、模型失败总数。Timer 记录耗时分布，适合诊断耗时和 P95/P99。Gauge 表示当前值，适合模型 inflight 和 Kafka lag。

如果把 inflight 做成 Counter，就只能知道历史调用次数，无法知道当前并发。反过来，如果把失败次数做成 Gauge，就可能丢失历史累计意义。

### 指标门面

`OpsPilotMetrics` 把指标名称和标签集中起来，serviceImpl 不直接创建 meter 名称。这样后续改标签、改描述、加 histogram 时不会散落在业务代码里。

这是一个“小接口、深实现”的设计：外部只调用 `recordAlertReceived`、`recordModelCall` 等语义方法，内部负责 Micrometer 细节。

### JSON 日志和 MDC

`logback-spring.xml` 把控制台日志改成 JSON 字段：

```json
{"traceId":"...","spanId":"...","alertId":"...","diagnosisId":"..."}
```

`traceId`、`spanId` 来自 Micrometer tracing 的 MDC；`alertId` 和 `diagnosisId` 在 `DiagnosisOrchestratorImpl` 进入一次诊断时通过 MDC 设置。这样诊断链路内的日志可以用 Loki 按字段过滤。

### Grafana Provisioning

Grafana provisioning 让数据源和仪表盘随配置启动，而不是手工点击页面创建。`datasources.yml` 固定了 `uid: Prometheus` 和 `uid: Loki`，dashboard JSON 可以稳定引用它们。

## 5.5 关键代码讲解

`OpsPilotMetrics.recordModelCall` 的关键是 finally：

```java
modelInflight.incrementAndGet();
try {
    return call.get();
} catch (RuntimeException exception) {
    Counter.builder("opspilot_model_failures").register(registry).increment();
    throw exception;
} finally {
    modelInflight.decrementAndGet();
}
```

这保证模型调用成功、失败或抛异常时，inflight 都不会泄漏。

`DiagnosisOrchestratorImpl` 的关键是用最终状态作为 Timer 标签：

```java
return metrics.recordDiagnosis(task::status, () -> graphWorkflow.run(task, alert));
```

`task::status` 会在 finally 中读取，因此 Timer 标签是 `SUCCEEDED`、`DEGRADED` 或 `FAILED` 等最终状态，而不是进入时的 `PENDING`。

`AlertIngestionServiceImpl` 在 Redis 判定后记录抑制：

```java
case DUPLICATE -> {
    metrics.recordAlertSuppressed(AlertDecision.DUPLICATE, alert);
    yield databaseRetryExecutor.execute(...);
}
case RATE_LIMITED -> {
    metrics.recordAlertSuppressed(AlertDecision.RATE_LIMITED, alert);
    throw new AlertRateLimitedException();
}
```

这样 Task 14 做告警风暴压测时，可以直接计算重复请求被挡住的比例。

`DependencyFailureTest` 证明三个关键故障边界：

- Redis 失败时不触碰数据库。
- Kafka 重复 eventId 不创建第二个诊断任务。
- 模型超时时诊断结果降级为 `DEGRADED`，不会伪造成功。

## 5.6 设计取舍

当前方案选择 Micrometer + Prometheus + Grafana + Loki。

替代方案一是直接在日志里打印耗时和计数。这种方式简单，但压测时很难做 P95、rate、lag 和多维聚合。

替代方案二是引入更完整的 OpenTelemetry Collector、Tempo、复杂日志采集 sidecar。真实生产系统可能需要，但当前学习项目更需要先把关键指标闭环跑通。

当前一个月项目选择：

- 业务代码只接入少量关键指标。
- Grafana dashboard 先覆盖压测定位必需面板。
- JSON 日志保留关联字段，但不引入额外 logstash encoder 依赖。

真实大型生产系统可能会：

- 使用 OpenTelemetry Collector 汇聚 traces、metrics 和 logs。
- 使用 Tempo/Jaeger 做 trace 查询。
- 用 Promtail/Alloy 采集文件日志并统一加标签。
- 为 Kafka lag 接入真实 consumer group exporter。

## 5.7 高并发、可靠性与 AI 意义

高并发意义：

- `opspilot_alerts_received_total` 和 `opspilot_alerts_suppressed_total` 可以衡量 webhook 吞吐和风暴抑制率。
- Webhook P95 面板能直接观察告警入口是否被打慢。
- Kafka lag 面板为 Task 14 判断削峰是否积压提供入口。

可靠性意义：

- Redis 失败测试证明依赖不可用时不会继续写数据库制造半截状态。
- Kafka 重复事件测试证明 consumer 幂等。
- 模型超时测试证明诊断会降级，不会输出伪成功。

AI 意义：

- `opspilot_model_inflight` 防止模型并发失控。
- `opspilot_model_failures_total` 让模型可用性变成可量化事实。
- `DEGRADED` 诊断耗时可以和模型失败率一起看，帮助区分“业务故障”和“AI 诊断依赖故障”。

本阶段还没有真实 k6 数据，所以不能写任何吞吐量、P95 或并发能力结论。

## 5.8 问题与排查过程

实际遇到的问题：

1. RED 测试首次失败，原因是 `OpsPilotMetrics` 类不存在。修复方式是新增指标门面。
2. 第一次 GREEN 后，模型超时测试断言证据只写一次，但 Graph 实际会注册多条 metric/log/knowledge 证据。修复为 `atLeastOnce()`，测试语义改为“超时前已经保存证据”。
3. 初次 `mvn -B verify` 失败，根因是 Windows 当前 PATH 中没有本地 Docker，Testcontainers 报 `Could not find a valid Docker environment`。随后复用 Task 02 的虚拟机 Docker：通过 SSH alias `opspilot-task2-vm` 建立 `127.0.0.1:23750 -> /var/run/docker.sock` 隧道，并设置 `DOCKER_HOST=tcp://127.0.0.1:23750`、`TESTCONTAINERS_HOST_OVERRIDE=192.168.25.129`，全量验证通过。
4. 终端输出仍可能因 Windows 编码显示乱码；本阶段所有文件按 UTF-8 写入，校验通过读取源码和配置真实内容完成。

防止回归的测试：

- `OpsPilotMetricsTest` 验证指标注册、标签、Timer、Gauge 和失败计数。
- `DependencyFailureTest` 验证 Redis 失败、Kafka 重复事件和模型超时降级。
- 影响范围回归验证告警接入和诊断编排仍可运行。
- 全量 `mvn -B verify` 通过，覆盖需要 Testcontainers 的 PostgreSQL/Kafka 集成测试。

## 5.9 测试与验证

实际执行命令：

```bash
mvn -B -Dtest=OpsPilotMetricsTest,DependencyFailureTest test
```

结果：

```text
OpsPilotMetricsTest tests=3 failures=0 errors=0 skipped=0
DependencyFailureTest tests=3 failures=0 errors=0 skipped=0
```

实际执行命令：

```bash
mvn -B -Dtest=AlertIngestionServiceImplTest,AlertWebhookControllerTest,DiagnosisOrchestratorTest,WenwenResponsesAgentClientTest,AgentDiagnosisEvaluationTest test
```

结果：

```text
total tests=14 failures=0 errors=0 skipped=1
```

配置静态校验：

- `observability/grafana/dashboards/opspilot.json` 可被 JSON 解析。
- `src/main/resources/logback-spring.xml` 可被 XML 解析。
- Prometheus、Alertmanager、Grafana、Loki 配置中的关键目标和查询存在。

全量验证使用虚拟机 Docker：

```text
SSH tunnel: 127.0.0.1:23750 -> opspilot-task2-vm:/var/run/docker.sock
DOCKER_HOST=tcp://127.0.0.1:23750
TESTCONTAINERS_HOST_OVERRIDE=192.168.25.129
```

实际执行命令：

```bash
mvn -B verify
```

结果：

```text
Tests run: 103, Failures: 0, Errors: 0, Skipped: 1
BUILD SUCCESS
```

尚未验证的风险：

- Grafana/Loki 配置尚未挂入 Compose 实际启动。
- Kafka lag 当前是平台指标入口，尚未接真实 consumer group lag 查询。
- Toxiproxy 网络级故障注入尚未执行。

## 5.10 面试讲解

60 秒讲解：

> Task 13 我给 OpsPilot 补了平台可观测性。因为后续要做 k6 压测，如果只有外部延迟，就不知道瓶颈在 webhook、Redis、数据库、Kafka、诊断编排还是模型调用。我新增了 `OpsPilotMetrics` 指标门面，统一注册 Micrometer 指标：告警接入总数、重复或限流抑制总数、诊断耗时、模型 inflight、模型失败次数和 Kafka lag 入口。告警接入服务在 Redis 判定前后记录 received 和 suppressed；诊断编排入口用最终任务状态记录 Timer；模型 client 用 finally 保证 inflight 不泄漏，异常时记录失败。同时我把日志改成 JSON 格式，并在诊断入口把 alertId 和 diagnosisId 放入 MDC，便于 Loki 按字段检索。Grafana dashboard 覆盖 QPS、P95、抑制率、Kafka lag、诊断耗时、模型并发、模型失败和关联日志，为 Task 14 压测定位瓶颈做准备。

面试问题：

1. 为什么要把指标封装成 `OpsPilotMetrics`？
   答：避免业务代码到处拼 meter 名称和标签，让业务只表达事件语义。后续改指标名、标签或 histogram 策略时影响范围小。

2. Counter、Timer、Gauge 怎么选？
   答：累计事件用 Counter，比如 received 和 failures；耗时分布用 Timer，比如 diagnosis duration；当前状态用 Gauge，比如 model inflight 和 Kafka lag。

3. 为什么模型 inflight 必须在 finally 中递减？
   答：模型调用可能成功、失败或抛异常。只有 finally 能保证并发数不会因为异常路径泄漏。

4. 为什么诊断 Timer 用最终状态做标签？
   答：压测时需要区分成功、降级、失败的耗时。如果只记录进入时的 PENDING，就无法判断降级是否拖慢。

5. JSON 日志和指标有什么互补关系？
   答：指标告诉我们“哪里异常”和趋势，日志告诉我们“某一次请求/诊断发生了什么”。traceId、alertId、diagnosisId 把两者关联起来。

追问：

- Kafka lag 当前为什么只是入口？
  思路：真实 lag 需要 consumer group offset 和 end offset 的周期采集，可以接 Kafka AdminClient 或 exporter。当前先定义指标和 dashboard，Task 14 再接入真实采集或外部 exporter。

- 如果本机没有 Docker，怎么跑 Testcontainers？
  思路：可以用 SSH 隧道把本地 TCP 端口转发到虚拟机 Docker socket，并设置 `DOCKER_HOST` 与 `TESTCONTAINERS_HOST_OVERRIDE`。

可以写入简历的内容：接入 Micrometer 平台指标、JSON 关联日志、Grafana/Loki 配置，并用测试验证模型超时降级、Redis 失败保护和 Kafka 重复事件幂等。

暂不能写入简历的内容：实际 QPS、P95、压测容量、Grafana 线上截图和全量集成通过结论。

## 5.11 掌握检查

1. 如果 `opspilot_model_inflight` 只递增不递减，压测时会误导出什么结论？
2. 为什么 `opspilot_alerts_suppressed_total / opspilot_alerts_received_total` 是告警风暴压测的重要比例？
3. 如果诊断结果大量 `DEGRADED`，应该同时看哪些指标？
4. 如果 Grafana dashboard 引用 datasource uid，但 provisioning 没设置 uid，会发生什么？
5. 如果移除 MDC 中的 `diagnosisId`，Loki 排查一次诊断会困难在哪里？

参考答案：

1. 会误以为模型并发持续升高，实际可能只是异常路径泄漏了 Gauge。
2. 它直接表示重复告警或限流被挡住的比例，是 Redis 去重/限流是否生效的证据。
3. 看模型失败率、模型 inflight、诊断耗时、证据采集失败日志和 Kafka lag。
4. dashboard 可能找不到对应数据源，需要手工修正或显示空面板。
5. 只能靠文本搜索或时间窗口猜测，无法按诊断任务精确过滤日志。

## 5.12 扩展练习

1. 难度：中，预计 1 小时  
   用 Kafka AdminClient 周期采集真实 consumer lag，并更新 `opspilot_kafka_consumer_lag`。

2. 难度：中，预计 1.5 小时  
   恢复 Docker 后使用 Toxiproxy 模拟 Redis 和模型接口网络超时，把当前服务边界测试升级为网络级集成测试。

3. 难度：高，预计 2 小时  
   把 Grafana/Loki provisioning 挂入 `compose.yaml`，启动后自动出现 OpsPilot dashboard，并截图验证每个 panel 有数据。
