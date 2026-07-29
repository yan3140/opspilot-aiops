# Task 12 学习报告：可重复延迟故障演示

## 5.1 阶段目标

本阶段解决的问题是：OpsPilot 已经有告警接入、可靠事件、诊断状态机、证据采集、RAG、AI 诊断、SSE 进度和工作台，但还缺少一个可以反复触发的真实故障来源。没有可重复 demo，后续压测、演示和面试讲解就容易停留在“手工造一条告警”的层面。

Task 12 位于完整链路的最前端故障源：

1. demo 服务产生 `/checkout` 延迟。
2. Prometheus 采集 demo 的 HTTP 指标。
3. Prometheus 规则触发 `DemoCheckoutHighLatency`。
4. Alertmanager 把原生 webhook 转发给 OpsPilot。
5. OpsPilot 从 Task 4-11 的链路继续处理告警、诊断和展示。

输入是 demo 服务请求、Prometheus 指标和 Alertmanager webhook。输出是进入 OpsPilot 的真实告警，以及可以在工作台观察的诊断任务。

## 5.2 完成内容

新增的关键文件：

- `demo/pom.xml`：独立 Spring Boot 4 demo 模块。
- `demo/src/main/java/com/opspilot/demo/DemoApplication.java`：demo 应用入口。
- `demo/src/main/java/com/opspilot/demo/controller/CheckoutController.java`：暴露 `/checkout`。
- `demo/src/main/java/com/opspilot/demo/controller/FaultController.java`：在 `demo` profile 下暴露故障开关。
- `demo/src/main/java/com/opspilot/demo/service/FaultScenarioService.java`：故障场景接口。
- `demo/src/main/java/com/opspilot/demo/service/impl/FaultScenarioServiceImpl.java`：用 `AtomicBoolean` 控制 800-1200ms 延迟。
- `demo/src/main/resources/application.yml`：暴露 health 和 prometheus endpoint，并为 HTTP 请求启用 histogram。
- `demo/src/test/java/com/opspilot/demo/controller/FaultScenarioTest.java`：验证正常请求、故障注入和关闭故障。
- `observability/prometheus/prometheus.yml`：5 秒采集间隔、加载告警规则、配置 Alertmanager。
- `observability/prometheus/alerts.yml`：定义 `DemoCheckoutHighLatency`。
- `observability/alertmanager/alertmanager.yml`：把告警转发到 OpsPilot webhook。
- `docs/demo-script.md`：从启动、注入、观察到关闭的演示手册。

修改的必要主应用文件：

- `src/main/java/com/opspilot/alert/dto/AlertManagerPayload.java`：兼容原有简化 JSON 和 Alertmanager 原生 webhook JSON。
- `src/test/java/com/opspilot/alert/controller/AlertWebhookControllerTest.java`：新增原生 Alertmanager payload 的控制器测试。

未包含的内容：

- 没有把 demo 服务加入 `compose.yaml`，因为实施计划把 Compose 终态集成放在 Task 14。
- 没有声明吞吐量、延迟 P95、准确率等数字，这些必须等 Task 14 实测。
- 没有自动执行运维修复，OpsPilot 当前仍只提供诊断和人工建议。

## 5.3 执行流程

一次真实延迟故障会这样流动：

1. 操作者启动 demo 服务，并启用 `demo` profile。
2. 正常情况下，`GET /checkout` 立即返回 `{"service":"checkout","status":"OK"}`。
3. 操作者调用 `POST /internal/faults/latency?enabled=true`。
4. `FaultScenarioServiceImpl` 把内存中的 `AtomicBoolean` 切为 `true`。
5. 后续每次 `/checkout` 请求都会睡眠 800-1200ms。
6. Micrometer 记录 `http.server.requests`，Prometheus 从 `/actuator/prometheus` 拉取 histogram。
7. `DemoCheckoutHighLatency` 规则计算 30 秒窗口内 `/checkout` P95。
8. P95 大于 500ms 且持续 30 秒后，Prometheus 把告警发给 Alertmanager。
9. Alertmanager 把原生 webhook payload POST 到 `/api/v1/alerts/webhook`。
10. `AlertManagerPayload` 从 `commonLabels.alertname/service/environment` 和 `alerts[0].labels` 提取 OpsPilot 所需字段。
11. `AlertWebhookController` 调用告警接入服务，后续进入 Redis 去重、PostgreSQL、Outbox、Kafka 和诊断链路。

```mermaid
sequenceDiagram
    participant User as Operator
    participant Demo as opspilot-demo
    participant Prom as Prometheus
    participant AM as Alertmanager
    participant Ops as OpsPilot Webhook
    participant Pipeline as Diagnosis Pipeline

    User->>Demo: POST /internal/faults/latency?enabled=true
    User->>Demo: GET /checkout
    Demo-->>User: 800-1200ms response
    Prom->>Demo: GET /actuator/prometheus every 5s
    Prom->>Prom: P95 /checkout > 500ms for 30s
    Prom->>AM: DemoCheckoutHighLatency
    AM->>Ops: POST /api/v1/alerts/webhook
    Ops->>Pipeline: ingest alert and create diagnosis
```

事务边界不在 demo 服务中产生。demo 服务只负责制造可观测症状；OpsPilot 主链路的事务仍发生在告警持久化、Outbox 和诊断结果写入阶段。

## 5.4 核心知识点

### 可重复故障

可重复故障是指同一套命令可以稳定制造同一类症状。本阶段的症状是 `/checkout` 高延迟，故障开关在 `FaultScenarioServiceImpl` 中用 `AtomicBoolean` 保存，避免依赖外部状态。

如果没有这个机制，演示只能靠手工构造告警 payload，无法证明 Prometheus、Alertmanager 和 OpsPilot 之间的真实集成。

### Actuator 和 Micrometer

Spring Boot Actuator 提供 `/actuator/health` 和 `/actuator/prometheus`。Micrometer 自动记录 HTTP 服务端请求耗时，Prometheus scrape 后可以得到请求计数、耗时 bucket 等指标。

本项目在 `demo/src/main/resources/application.yml` 中启用：

```yaml
management:
  endpoints:
    web:
      exposure:
        include:
          - health
          - prometheus
  metrics:
    distribution:
      percentiles-histogram:
        http.server.requests: true
```

这里启用 histogram 是因为 Prometheus 侧需要用 `histogram_quantile` 计算 P95。

### Prometheus 告警规则

`observability/prometheus/alerts.yml` 使用 `histogram_quantile(0.95, ...) > 0.5` 判断 P95 是否超过 500ms，并设置 `for: 30s` 防止一次偶发慢请求立即触发告警。

如果没有 `for`，瞬时抖动也可能触发演示告警。真实生产系统通常也会设置持续时间、标签维度和抑制策略。

### Alertmanager 原生 payload

Alertmanager 默认 webhook 格式包含 `commonLabels`、`alerts`、`annotations` 等字段，不是 OpsPilot 早期测试用的简化 JSON。为了让 `alertmanager.yml` 可以直接转发，本阶段让 `AlertManagerPayload` 同时支持两种格式：

- 简化格式：`service/environment/rule/labels`
- 原生格式：从 `commonLabels` 和第一条 `alerts[].labels` 推导字段

这不是横向重构，而是 Task 12 演示闭环必需的兼容层。

## 5.5 关键代码讲解

`FaultScenarioServiceImpl` 是 demo 故障的核心：

```java
private final AtomicBoolean checkoutLatencyEnabled = new AtomicBoolean(false);

public void applyCheckoutLatencyIfEnabled() {
    if (!checkoutLatencyEnabled.get()) {
        return;
    }
    int delayMillis = ThreadLocalRandom.current().nextInt(800, 1_201);
    Thread.sleep(delayMillis);
}
```

使用 `AtomicBoolean` 的原因是故障开关会被 HTTP 请求线程读取和更新。它不需要数据库，也不需要复杂锁。

`CheckoutController` 只做两件事：

```java
faultScenarioService.applyCheckoutLatencyIfEnabled();
return Map.of("service", "checkout", "status", "OK", ...);
```

这样测试可以通过 HTTP 公共接口观察行为，而不是检查内部字段。

`AlertManagerPayload` 的关键是合并标签：

```java
putAllNonBlank(mergedLabels, commonLabels);
putAllNonBlank(mergedLabels, alerts.getFirst().labels());
putAllNonBlank(mergedLabels, labels);

service = firstNonBlank(service, mergedLabels.get("service"), mergedLabels.get("job"));
environment = firstNonBlank(environment, mergedLabels.get("environment"), mergedLabels.get("env"));
rule = firstNonBlank(rule, mergedLabels.get("rule"), mergedLabels.get("alertname"));
```

原有简化 payload 仍然优先保留；Alertmanager payload 则从常见标签推导。测试 `accepts_a_native_alertmanager_webhook_payload` 证明原生格式不会再被 400 校验挡住。

## 5.6 设计取舍

当前选择是独立 `demo/` Spring Boot 应用，而不是在主应用里加一个演示接口。

优点：

- 演示故障不会污染 OpsPilot 主业务代码。
- demo 服务可以模拟被监控业务，职责更真实。
- 后续 Task 14 可以单独压测 demo、OpsPilot 和观测链路。

替代方案是在 OpsPilot 主应用里加 `/checkout` 和故障开关。这样开发更快，但会把“被诊断对象”和“诊断平台”混在一起，面试时也不好解释边界。

当前一个月项目选择简单内存开关和固定延迟；真实大型生产系统可能使用故障注入平台、服务网格、Toxiproxy、Chaos Mesh 或流量回放系统。

## 5.7 高并发、可靠性与 AI 意义

本阶段不做高并发压测，但为 Task 14 做了压测前置：

- demo 服务有稳定故障源，可以持续产生指标变化。
- Prometheus 规则有明确阈值和持续时间。
- Alertmanager webhook 可以进入 OpsPilot 的真实接入接口。

可靠性意义：

- `for: 30s` 避免一次偶发慢请求误报。
- `send_resolved: false` 避免恢复通知在当前阶段被误当成新告警。
- OpsPilot 侧仍依赖 Redis fingerprint 去重来抵抗重复告警。

AI 意义：

- AI 诊断不再只面对手工输入，而是面对来自指标系统的真实故障证据。
- 如果 Prometheus、Loki 或模型不可用，诊断应降级为 `DEGRADED`，不能伪造成功。

本阶段不涉及模型成本、RAG 召回准确率和 k6 性能数据。

## 5.8 问题与排查过程

实际遇到的问题：

1. 首次运行 `mvn -B -f demo/pom.xml test` 时失败，原因是当前 shell 默认 Java 不支持 release 21。修复方式是显式使用 `C:\Users\Ellen\.jdks\dragonwell-21.0.10`。
2. 使用 JDK 21 后，RED 失败变为预期问题：缺少 `@SpringBootConfiguration`，说明 demo 应用入口尚未实现。
3. 原生 Alertmanager payload 测试首次失败，返回 400。原因是主应用早期只支持简化 JSON，没有识别 `commonLabels` 和 `alerts[].labels`。
4. 终端输出曾因编码显示为乱码。最终用 UTF-8 读取源码并用 Unicode 形式确认真实中文内容，避免根据控制台渲染误判文件内容。

防止回归的测试：

- `FaultScenarioTest` 保护 demo 故障开关和延迟范围。
- `AlertWebhookControllerTest` 保护简化 payload、原生 Alertmanager payload、参数校验和限流异常映射。

## 5.9 测试与验证

实际执行命令：

```bash
mvn -B -f demo/pom.xml test
```

结果：

```text
FaultScenarioTest tests=2 failures=0 errors=0 skipped=0
```

实际执行命令：

```bash
mvn -B -Dtest=AlertWebhookControllerTest test
```

结果：

```text
AlertWebhookControllerTest tests=5 failures=0 errors=0 skipped=0
```

这些测试保护的行为：

- `/checkout` 正常模式下 P95 小于 100ms。
- 打开延迟故障后，请求耗时落在 800-1200ms 附近。
- 关闭故障后，请求恢复低延迟。
- Alertmanager 原生 webhook 可以被 OpsPilot 接收。

尚未验证的风险：

- 当前没有真实启动 Prometheus 和 Alertmanager 做端到端 smoke。
- `host.docker.internal:18081` 在不同 Docker/Linux 环境中可能需要调整。
- 没有验证 Grafana 展示和 Kafka lag，这些属于 Task 13/14。

## 5.10 面试讲解

60 秒讲解：

> Task 12 我给 OpsPilot 做了一个可重复延迟故障演示。以前系统已经能接告警、写 Outbox、进 Kafka、做 AI 诊断和 SSE 展示，但缺少真实故障源。我新增了一个独立的 Spring Boot demo 服务，暴露 `/checkout` 和 `/internal/faults/latency`。正常情况下 checkout 很快；打开故障后，每次请求会延迟 800-1200ms。demo 暴露 Actuator Prometheus 指标，并启用 HTTP histogram。Prometheus 每 5 秒采集，规则用 `histogram_quantile` 判断 `/checkout` P95 是否超过 500ms 并持续 30 秒，然后 Alertmanager 把原生 webhook 转发给 OpsPilot。为了让链路闭合，我让 OpsPilot webhook 兼容 Alertmanager 原生 payload，从 `commonLabels` 和 `alerts[].labels` 提取 service、environment 和 alertname。这样演示不再是手工造数据，而是从真实指标告警进入诊断平台。

面试问题：

1. 为什么 demo 服务要和 OpsPilot 主应用分开？
   答：因为 demo 是被监控业务，OpsPilot 是诊断平台。分开后边界清晰，故障不会污染平台代码，也更接近真实 AIOps 场景。

2. 为什么 Prometheus 规则要用 `for: 30s`？
   答：避免单次抖动误报。持续 30 秒说明延迟问题稳定存在，适合触发诊断。

3. 为什么要启用 HTTP histogram？
   答：Prometheus 计算 P95 需要 bucket 数据。没有 histogram，只能看到 count 和 sum，不能可靠计算分位数。

4. Alertmanager webhook 和简化 JSON 有什么区别？
   答：Alertmanager 原生 payload 使用 `commonLabels`、`alerts`、`annotations` 等结构；早期简化 JSON 直接传 `service/environment/rule/labels`。Task 12 做了兼容。

5. 这个演示能不能证明系统支持高并发？
   答：不能。它只证明故障可重复、指标可采集、告警可转发。高并发能力必须等 Task 14 用 k6 实测。

追问：

- 如果 Prometheus target 是 DOWN，怎么排查？
  思路：先访问 demo 的 `/actuator/prometheus`，再看 Prometheus targets 页面，最后检查 Docker 网络地址和端口。

- 如果重复告警很多，为什么不会写爆数据库？
  思路：OpsPilot Task 4 的 Redis Lua 会基于 fingerprint 做去重和限流，Task 12 的 labels 保证同一故障形成稳定 fingerprint。

可以写入简历的内容：构建了可重复延迟故障演示链路，集成 Spring Boot Actuator、Prometheus 告警规则、Alertmanager webhook 和 OpsPilot 告警入口。

暂不能写入简历的内容：具体 QPS、P95、错误率、准确率和压测结论。

## 5.11 掌握检查

1. 如果移除 `management.metrics.distribution.percentiles-histogram.http.server.requests`，Prometheus P95 规则会遇到什么问题？
2. 为什么 Alertmanager 原生 payload 需要兼容，而不能直接沿用简化 JSON？
3. `for: 30s` 和 `scrape_interval: 5s` 分别控制什么？
4. 如果 demo 和 Prometheus 在不同网络里，最先检查哪三个地方？
5. 如果把 demo 故障接口放进 OpsPilot 主应用，会破坏什么边界？

参考答案：

1. 可能没有 bucket 序列，`histogram_quantile` 无法按预期计算 P95。
2. 因为真实 Alertmanager 不会发送早期测试用的简化字段，直接转发会被参数校验拒绝。
3. `scrape_interval` 控制采集频率，`for` 控制告警条件需要持续满足多久。
4. demo endpoint、本机/容器网络地址、Prometheus targets 页面。
5. 会混淆被诊断业务和诊断平台，不利于演示真实边界。

## 5.12 扩展练习

1. 难度：低，预计 30 分钟  
   给 demo 增加 `/internal/faults/error-rate`，让 `/checkout` 按比例返回 500，并新增 Prometheus 错误率告警。

2. 难度：中，预计 1 小时  
   把 demo 服务加入 Task 14 的 `compose.yaml`，让 Prometheus 使用 `demo:18081` 而不是 `host.docker.internal:18081`。

3. 难度：中，预计 1.5 小时  
   为 demo 增加结构化日志，并让 Loki 查询能找到同一故障窗口内的 checkout 慢请求日志。
