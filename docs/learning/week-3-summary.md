# 第三周学习总结：从 AI 诊断到可演示故障闭环

## 本周端到端数据流

第三周覆盖 Task 9-12，目标是把前两周的告警、事件、证据和知识库能力，串成可以被用户观察和演示的 AI 诊断闭环。

```mermaid
flowchart LR
    Demo["Task 12 demo /checkout"] --> Prom["Prometheus rule"]
    Prom --> AM["Alertmanager webhook"]
    AM --> Ingest["Task 4 Alert Webhook"]
    Ingest --> Outbox["Task 5 Outbox + Kafka"]
    Outbox --> Task["Task 6 diagnosis_task"]
    Task --> Evidence["Task 7/8 Evidence + RAG"]
    Evidence --> Agent["Task 9 Agent Graph"]
    Agent --> SSE["Task 10 SSE Progress"]
    SSE --> UI["Task 11 Workbench"]
```

因果关系是：Task 12 负责制造真实症状，Task 4-6 负责把告警可靠变成诊断任务，Task 7-8 负责把指标、日志和知识库变成证据，Task 9 负责在证据约束下生成诊断，Task 10-11 负责让用户看到诊断过程和结论。

## 本周掌握能力

Java 和 Spring：

- 用 Spring MVC 分层保持 controller、service、service/impl、repository 边界。
- 用独立 demo 模块模拟被监控业务，避免污染主应用。
- 用 Actuator 和 Micrometer 暴露健康检查与 Prometheus 指标。
- 用 record DTO 兼容简化 payload 和 Alertmanager 原生 payload。

数据和消息：

- 诊断任务、证据、结果和进度继续以 PostgreSQL 为事实来源。
- Outbox 和 Kafka 仍承担告警事件可靠投递。
- Redis 去重让 Task 12 产生的重复告警不会无限写入数据库。

AI 和证据：

- Task 9 把诊断过程拆成 profile、工具调用、证据注册、质量门禁、假设生成、动作建议和结果校验。
- Task 10-11 把 AI 诊断从黑盒输出变成可观察进度、证据链和 citation map。
- Task 12 让 AI 诊断面对真实指标告警，而不是手工构造数据。

可观测性：

- Prometheus 采集 demo HTTP 指标。
- Alertmanager 把告警转给 OpsPilot。
- HTTP histogram 支撑 P95 告警规则。
- 仍缺 Grafana 仪表盘、平台级指标和故障注入测试，这些是 Task 13 的重点。

## 薄弱或未验证点

- 尚未真实启动 Prometheus/Alertmanager 做端到端 smoke。
- `host.docker.internal` 在 Linux VM 上可能需要替换为具体主机地址或 Compose 服务名。
- 没有平台级 metrics，比如告警 QPS、Kafka lag、模型 inflight 和模型失败率。
- 没有 k6 压测数据，不能声明万级并发或 P95 数字。
- 没有验证 Loki 日志和 demo 故障之间的完整关联。

## 综合故障推演

题目：demo 打开延迟故障后，Prometheus targets 显示 `opspilot-demo` 为 UP，但 OpsPilot 工作台没有出现告警，应该怎么排查？

参考分析：

1. 先在 Prometheus 查询 P95 表达式，确认是否真的超过 0.5 秒。
2. 检查告警规则是否处于 pending 或 firing，注意 `for: 30s` 会延迟触发。
3. 检查 Alertmanager 是否收到告警，以及 webhook receiver 是否指向 `http://opspilot:8080/api/v1/alerts/webhook`。
4. 检查 OpsPilot webhook 是否能接收 Alertmanager 原生 payload，重点看 `commonLabels.alertname/service/environment`。
5. 如果 webhook 成功但工作台没有任务，继续检查 Redis 去重、`alert`、`outbox_event`、Kafka consumer 和 `diagnosis_task`。
6. 如果诊断任务存在但没有结果，检查证据客户端、RAG、模型配置和是否降级为 `DEGRADED`。

## 下一周学习重点

下一步进入 Task 13 和 Task 14：

- 为平台自身增加 metrics、tracing、Grafana dashboard。
- 用故障注入验证 Redis、Kafka、模型超时和重复消息下的恢复行为。
- 用 k6 分别压普通 webhook、告警风暴和端到端诊断链路。
- 把实测结果写入 `docs/load-test-report.md`，只使用真实数据，不写未经验证的性能数字。
