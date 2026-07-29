# OpsPilot 可重复延迟故障演示脚本

## 目标

这个演示用于证明 OpsPilot 可以从真实指标告警进入诊断链路，而不是手工伪造一条数据库记录。

演示链路如下：

1. `opspilot-demo` 暴露 `/checkout` 和 `/actuator/prometheus`。
2. Prometheus 每 5 秒采集 demo 服务指标。
3. 打开延迟故障后，`/checkout` 会稳定延迟 800-1200ms。
4. Prometheus 规则 `DemoCheckoutHighLatency` 在 P95 超过 500ms 并持续 30 秒后触发。
5. Alertmanager 把原生 webhook payload 转发到 OpsPilot `/api/v1/alerts/webhook`。
6. OpsPilot 执行 Redis 去重、PostgreSQL 持久化、Outbox、Kafka 和后续诊断链路。

## 启动前检查

确认本机使用 JDK 21：

```bash
java -version
```

启动 demo 服务：

```bash
mvn -B -f demo/pom.xml spring-boot:run -Dspring-boot.run.profiles=demo
```

健康检查：

```bash
curl http://127.0.0.1:18081/actuator/health
curl http://127.0.0.1:18081/checkout
curl http://127.0.0.1:18081/actuator/prometheus
```

## 启动观测组件

Prometheus 配置文件：

```text
observability/prometheus/prometheus.yml
observability/prometheus/alerts.yml
```

Alertmanager 配置文件：

```text
observability/alertmanager/alertmanager.yml
```

当前 Prometheus 配置默认在 Docker 环境中通过 `host.docker.internal:18081` 访问本机 demo 服务。如果运行在 Linux VM，需要把 `observability/prometheus/prometheus.yml` 中的 demo target 改成 VM 可访问的主机地址，或者在后续 Task 14 的 Compose 集成中把 demo 服务加入同一个 Docker 网络。

## 注入故障

打开延迟故障：

```bash
curl -X POST "http://127.0.0.1:18081/internal/faults/latency?enabled=true"
```

持续产生请求：

```bash
for i in {1..60}; do curl -s http://127.0.0.1:18081/checkout > /dev/null; done
```

在 Prometheus 中查询：

```promql
histogram_quantile(
  0.95,
  sum by (le) (
    rate(http_server_requests_seconds_bucket{job="opspilot-demo",uri="/checkout",status=~"2.."}[30s])
  )
)
```

预期结果：P95 超过 `0.5` 秒，并在 30 秒后触发 `DemoCheckoutHighLatency`。

## 观察 OpsPilot

打开工作台：

```text
http://127.0.0.1:8080/
```

应该能观察到：

- `checkout` 服务的 `DemoCheckoutHighLatency` 告警进入系统。
- 相同 fingerprint 的重复告警被 Redis 去重或抑制。
- 诊断任务进入 `PENDING`、`COLLECTING_EVIDENCE`、`RETRIEVING_KNOWLEDGE`、`REASONING` 或降级状态。
- 诊断详情页可以看到进度、证据和最终结果。

## 关闭故障

关闭延迟故障：

```bash
curl -X POST "http://127.0.0.1:18081/internal/faults/latency?enabled=false"
```

再次请求：

```bash
curl http://127.0.0.1:18081/checkout
```

预期结果：请求恢复到正常低延迟。Prometheus 告警会在后续评估周期恢复。

## 常见问题

1. Prometheus 没有采集到 demo 指标  
   检查 `targets` 页面，确认 `opspilot-demo` target 是 `UP`。如果是 Linux VM，重点检查 `host.docker.internal` 是否可解析。

2. Alertmanager webhook 返回 400  
   确认 OpsPilot 已包含 Alertmanager 原生 payload 兼容逻辑，`commonLabels.alertname`、`commonLabels.service` 和 `commonLabels.environment` 会被映射为告警规则、服务和环境。

3. 工作台没有看到诊断结果  
   先看告警是否进入 `alert` 和 `outbox_event`，再看 Kafka、consumer 和模型配置。模型不可用时，预期应该生成 `DEGRADED` 结果，而不是伪造成功诊断。

## 演示边界

本演示只证明延迟故障可以被 Prometheus 捕获并进入 OpsPilot 告警诊断链路。它不声明吞吐量、P95、准确率或模型质量数字；这些必须等 Task 14 压测和评估后才能写入 README 或简历。
