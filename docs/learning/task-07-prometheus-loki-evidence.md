# Task 07：Prometheus 与 Loki 受控证据采集

## 1. 阶段目标

Task 6 已能把 Kafka 告警事件转换为唯一的 `PENDING` 诊断任务，但任务还没有任何可用于分析的事实。Task 7 解决“如何安全、有限、可测试地从观测系统取得证据”这一问题：提供 Prometheus 指标客户端和 Loki 日志客户端，将外部响应归一化为统一 `EvidenceItem`。

本阶段的输入不是任意 PromQL 或 LogQL，而是 `EvidenceQuery(service, environment, traceId, start, end)`。查询语句全部由 `QueryTemplateRegistry` 控制；时间范围最长 30 分钟；每种来源最多返回 50 条。输出是不可变证据列表，或者明确的 `EvidenceCollectionException`。

它依赖 Task 3/4 已规范化的 service、environment、labels 和 Task 6 的诊断任务语义。Task 7 只交付可调用的后台客户端，没有把它们接到 Kafka listener：Task 9 的 `DiagnosisOrchestrator` 才会根据 `alertId` 读取完整告警、推进状态并调用这些客户端。本阶段也不持久化 `diagnosis_evidence`，避免提前跨入编排任务。

## 2. 完成内容

关键新增和修改文件：

- `evidence/dto/EvidenceQuery.java`：限定 service、environment、可选 traceId 和起止时间，并在网络调用前验证空值、时间顺序和 30 分钟上限。
- `evidence/dto/EvidenceItem.java`：统一 Prometheus/Loki 的来源、模板 ID、观测时间、正文和 metadata。
- `evidence/support/QueryTemplateRegistry.java`：保存 4 个 PromQL、2 个 LogQL 白名单，替换参数时执行转义；无 traceId 时跳过 trace 查询。
- `evidence/service/PrometheusEvidenceClient.java`、`LokiEvidenceClient.java`：只暴露 `collect(EvidenceQuery)` 接口。
- `evidence/service/impl/PrometheusEvidenceClientImpl.java`：调用 `/api/v1/query_range`，发送 `step=30s`，解析 matrix。
- `evidence/service/impl/LokiEvidenceClientImpl.java`：调用 `/loki/api/v1/query_range`，使用纳秒时间戳和 `limit=50`，解析 streams。
- `evidence/exception/EvidenceCollectionException.java`：区分空结果与依赖失败，保留来源和可选 HTTP 状态码。
- `application.yml`：增加 `OPSPILOT_PROMETHEUS_URL`、`OPSPILOT_LOKI_URL` 可覆盖配置。
- `pom.xml`：加入 WireMock 3.13.2 shaded standalone 测试依赖。
- `EvidenceClientTest.java`：10 个真实 HTTP 契约测试。

注册的 PromQL 模板：

```text
http-latency-p95
http-error-rate
jvm-heap
db-pool-pending
```

注册的 LogQL 模板：

```text
service-error-logs
trace-logs（只有 traceId 存在时执行）
```

可观察行为包括：合法查询返回归一化证据；正常空结果返回空列表；空 service/environment、反向时间和超过 30 分钟在发网前失败；429、500、3 秒读取超时和损坏响应不会伪装成空结果；每个来源最多返回 50 条。

## 3. 执行流程

一次未来由 Task 9 发起的 Prometheus 采集流程如下：

1. 编排器根据告警创建 `EvidenceQuery`，例如 checkout/prod、最近 10 分钟。
2. DTO 构造器同步验证业务维度和时间范围；无效请求不会发生网络调用。
3. `PrometheusEvidenceClientImpl.collect` 向模板注册表请求 4 条渲染后的 PromQL。调用方没有传入查询文本的入口。
4. 注册表对 service/environment 中的反斜杠、换行和双引号转义，再替换模板占位符。
5. 当前调用线程依次向 `/api/v1/query_range` 发起 4 次 GET；每次带 query、start、end 和 `step=30s`。
6. JDK HttpClient 的连接超时为 1 秒；请求读取超时为 3 秒。这里没有数据库事务和线程切换。
7. HTTP 2xx 且 JSON 满足 `status=success/resultType=matrix/data.result[]` 时，逐个 sample 转换为 `EvidenceItem`。
8. 四个模板结果合并后最多保留 50 条，返回不可变列表。
9. HTTP 429/500、网络失败、超时或响应契约损坏时抛 `EvidenceCollectionException`；Task 9 将据此决定重试或降级。

Loki 路径相同，但有三点区别：接口为 `/loki/api/v1/query_range`；start/end 使用纳秒字符串；没有 traceId 时只执行 `service-error-logs`，有 traceId 时再执行 `trace-logs`。

```mermaid
sequenceDiagram
    participant O as DiagnosisOrchestrator（Task 9）
    participant Q as EvidenceQuery
    participant C as Prometheus/Loki ClientImpl
    participant R as QueryTemplateRegistry
    participant P as Prometheus/Loki HTTP API

    O->>Q: service/environment/traceId/start/end
    Q->>Q: 非空、时间顺序、最长30分钟
    O->>C: collect(query)
    C->>R: 渲染白名单模板
    R->>R: 标签值转义
    R-->>C: 固定查询列表
    loop 每个注册模板
        C->>P: GET query_range（网络调用）
        alt success + 合法契约
            P-->>C: matrix/streams JSON
            C->>C: 归一化 EvidenceItem
        else 429/500/超时/损坏契约
            P-->>C: 错误
            C-->>O: EvidenceCollectionException
        end
    end
    C-->>O: 不可变列表，最多50条
```

## 4. 核心知识点

### 4.1 Prometheus `query_range`

Prometheus 保存时间序列。`/api/v1/query_range` 在 start 到 end 之间按 step 计算表达式，返回 matrix：每个 series 有 metric 标签和多个 `[timestamp, value]`。本项目固定 `step=30s`，是为了满足接口契约并限制 30 分钟窗口中的样本密度；它不是经过压测得到的性能参数。

`http-latency-p95` 使用 histogram bucket 计算 0.95 分位数；`http-error-rate` 使用 5xx 速率除以请求总速率；`jvm-heap` 和 `db-pool-pending` 分别观察 JVM 堆和 HikariCP 等待连接。模板必须与实际指标标签匹配，Task 12/13 才会通过 demo 与仪表盘验证真实数据。

### 4.2 Loki `query_range`

Loki 以标签选择日志流，再用管道表达式过滤内容。`service-error-logs` 限定 service/environment 后匹配 error/exception；`trace-logs` 在同一范围内过滤 traceId。Loki API 使用纳秒级 epoch 字符串，本实现用 `BigInteger` 转换，避免乘法溢出或丢失纳秒精度。

本项目保存的是诊断相关日志证据，不是把 Loki 全量日志复制进 PostgreSQL。客户端每个请求带 `limit=50`，聚合后仍执行来源级 50 条上限。

### 4.3 模板白名单与查询注入防护

如果让 AI 或 HTTP 调用方直接提交 PromQL/LogQL，它可能扫描全库、生成超大范围查询，甚至通过查询语法扩大数据边界。`EvidenceQuery` 根本没有 queryText 字段；唯一可变内容是 service、environment、traceId 和时间。

`QueryTemplateRegistry` 是查询语句的唯一事实来源。替换标签值前转义反斜杠、换行和双引号，防止输入提前关闭字符串选择器。这个边界比在 Controller 中校验一串“看起来像合法查询”的文本更容易证明。

### 4.4 超时不是重试

连接超时 1 秒约束建立 TCP 连接的等待，读取超时 3 秒约束请求发出后等待响应的时间。Task 7 只负责一次受控调用，不在客户端内部重试：429 或依赖故障时立即抛统一异常。重试、熔断、整体 8 秒诊断预算属于 Task 9 的编排职责，避免每一层各自重试形成乘法放大。

单次 3 秒不等于一次 `collect` 最多 3 秒。Prometheus 当前顺序执行 4 个模板，多个“接近但未超时”的响应可能累计超过 3 秒；这是后续编排的明确风险，需要整体 TimeLimiter 或受限并行解决。

### 4.5 空结果、失败与损坏响应

`result=[]` 是合法事实：“查询成功，但这个窗口没有匹配证据”，返回空列表。HTTP 429/500、网络超时和 HTTP 200 但缺少 success/resultType/result 则表示“无法确认是否有证据”，必须抛异常。

如果把后两者也返回空列表，AI 会把“观测系统坏了”错误理解为“系统没有异常”，产生没有事实基础的结论。`EvidenceCollectionException` 因此保存来源和 HTTP 状态码，供 Task 9 降级报告明确写出证据缺失原因。

### 4.6 证据归一化

Prometheus sample 和 Loki log entry 的 JSON 形状不同，但后续编排只依赖 `EvidenceItem`：

```text
sourceType  来源类型
templateId  证据由哪个白名单模板产生
observedAt  观测时间
content     指标值或日志正文
metadata    metric/stream 标签快照
```

metadata 在 record 构造时执行 `Map.copyOf`，返回列表也不可变，防止下游意外修改已经采集的证据。

## 5. 关键代码讲解

查询 DTO 在发网前阻断宽时间窗口：

```java
Duration window = Duration.between(start, end);
if (window.compareTo(Duration.ofMinutes(30)) > 0) {
    throw new IllegalArgumentException("证据查询时间范围不能超过 30 分钟");
}
```

调用方只能选择业务上下文，客户端从注册表获得实际查询：

```java
templateRegistry.renderPrometheusQueries(query).forEach((templateId, promql) -> {
    // 构造并执行 query_range
});
```

PromQL 含 `{...}`。不能把未经编码的字符串直接交给 Spring URI template builder，否则花括号会被解释为 URI 变量。本实现先构建、编码为 URI，再交给 RestClient。

依赖失败被统一成明确异常：

```java
catch (RestClientResponseException exception) {
    throw new EvidenceCollectionException(
        SourceType.PROMETHEUS,
        exception.getStatusCode().value(),
        "Prometheus 查询失败...",
        exception
    );
}
```

测试保护关系：

- Prometheus 成功测试：4 个固定模板、query_range 参数、step、matrix 解析和实际请求只来自注册表。
- Loki 成功测试：2 个固定模板、纳秒 start/end、limit、streams 解析。
- 无 traceId 测试：只发送 service error 查询。
- DTO 边界测试：空 service/environment 与超过 30 分钟在网络前失败。
- 空结果测试：合法空 matrix/streams 返回空列表。
- 上限测试：Prometheus 原始 80 条、Loki 原始 60 条均截为 50 条。
- HTTP 错误测试：Prometheus 429、Loki 500 转换为带来源/状态的异常。
- 超时测试：WireMock 延迟 3.5 秒，两种客户端都在 4 秒内抛超时异常。
- 契约损坏测试：HTTP 200 `{}` 不会被伪装为空结果。

## 6. 设计取舍

当前选择“固定模板注册表 + 小型上下文 DTO + 同步 RestClient + 来源级结果上限 + 明确异常”。它优先保证安全边界和可解释性，适合当前模块化单体。

替代方案一是允许调用方传任意 PromQL/LogQL，再做正则校验。查询能力更灵活，但很难可靠判断成本、租户边界和语义；尤其不能把该能力直接交给模型。本项目选择预定义工具语义。

替代方案二是每个模板建立独立 Java 方法，例如 `queryP95`、`queryHeap`。类型更显式，但会产生大量重复 HTTP/解析代码。当前注册表保留稳定模板 ID，客户端统一处理协议，接口更小。

替代方案三是客户端内部并行查询并自动重试。它能降低总耗时，但需要线程池/虚拟线程、并发上限、整体 deadline、重试分类和部分成功语义。本阶段先保持顺序、无重试，Task 9 在拥有完整诊断预算后统一编排。

成本和限制：当前每个来源发生一次错误就终止该来源的后续模板；顺序请求的总耗时可能累积；50 条按模板顺序截断，前面的模板可能占据更多配额；模板与 demo 实际指标标签尚未做真实联调。大型生产系统可能增加模板级并发、每模板配额、缓存、租户隔离、查询成本估算和审计日志。

MVC 结构符合项目约束：后台 evidence 模块没有 HTTP controller；`service` 仅放接口，`service/impl` 放 RestClient 具体实现，`dto/exception/support` 分别承载契约、错误和白名单机制。

## 7. 高并发、可靠性与 AI 意义

- **并发**：Spring 中两个客户端是单例，内部 RestClient/JDK HttpClient 可复用；当前模板顺序执行，没有主动创建线程。Task 9 才会设计 Prometheus/Loki 之间的受控并行。
- **背压**：30 分钟窗口、Loki request limit 和来源级 50 条共同限制响应与 AI 上下文大小。
- **超时**：连接 1 秒、读取 3 秒，避免单个网络请求无限占用诊断线程；尚无整个 collect 的 deadline。
- **重试/熔断**：本阶段不涉及。错误上抛，由 Task 9 的 Resilience4j 策略统一处理。
- **幂等/事务**：本阶段是只读 HTTP 调用，不写数据库，没有事务和幂等写入问题。
- **可观测性**：异常携带来源和状态，但还没有调用耗时、错误计数、模板维度 metrics/tracing，Task 13 再补。
- **AI 意义**：AI 不接触任意查询文本，只消费有来源、时间和模板 ID 的实际证据；依赖失败不会伪装为“无异常”，为后续幻觉控制和降级报告建立事实边界。

## 8. 问题与排查过程

1. **初始 RED**：`EvidenceClientTest` 因 EvidenceQuery、EvidenceItem、注册表和客户端不存在而编译失败，证明测试先于实现。
2. **WireMock/Jetty 版本冲突**：普通 `org.wiremock:wiremock` 在 Spring Boot 4 依赖管理下缺少兼容 Jetty 11 server factory，测试启动报 `Jetty 11 is not present`。改用官方 shaded `wiremock-standalone:3.13.2`，隔离 WireMock 的服务器依赖。
3. **PromQL 花括号被当成 URI 模板**：第一次真实调用报 `Not enough variable values available to expand`。定位到 `{service=...}` 被 Spring URI builder 当成变量；先编码 query parameter 再调用 RestClient 后通过。
4. **Loki 客户端 RED**：第二个测试因 Loki interface/impl 和模板 API 不存在而编译失败；补 streams 解析和纳秒转换后转绿。
5. **超长窗口未拦截**：31 分钟查询构造成功，失败测试证明 DTO 无边界；增加最长 30 分钟和时间顺序验证。
6. **空 trace 查询**：无 traceId 时注册表仍渲染 `|= ""` 并发送两次请求；修复为只保留 `service-error-logs`。
7. **结果无限增长**：测试构造 Prometheus 80 条，实际返回 80；增加来源级 50 条上限，并同时验证 Loki 60→50。
8. **HTTP 错误与超时异常泄漏**：429/500 最初抛 RestClientResponseException，超时抛 ResourceAccessException；统一转换为 EvidenceCollectionException，保留 source/status。
9. **缺少 Prometheus step**：WireMock 最初只验证路径，审计发现 query_range 必须包含 step；契约测试先失败，再加入 `step=30s`。
10. **损坏响应被误判为空**：HTTP 200 `{}` 最初返回空列表；增加 status/resultType/result 结构验证，改为明确采集失败。

## 9. 测试与验证

定向测试环境：Windows 11、Alibaba Dragonwell 21.0.10、Maven 3.8.9、WireMock standalone 3.13.2。WireMock 使用随机本机端口，不依赖虚拟机基础设施。

全量回归额外使用：远端 CentOS Stream 9、Docker 29.3.0、Testcontainers 2.0.2、`pgvector/pgvector:pg17`、`apache/kafka:4.0.0`；Redis 直连 Linux 原生实例。Docker API 仅在测试期间通过 SSH 临时隧道访问。

主要 RED 证据：

```text
初始测试：编译失败，evidence DTO/service/support 不存在。
首次 GREEN：WireMock 启动失败，Jetty 11 server factory 不存在。
Prometheus 请求：PromQL 花括号触发 URI 模板扩展异常。
Loki 测试：编译失败，Loki service/impl/template API 不存在。
31 分钟窗口：预期异常但未抛出。
无 traceId：注册表仍包含 trace-logs。
结果上限：预期 50，Prometheus 实际 80。
超时：预期 EvidenceCollectionException，实际 ResourceAccessException。
step 契约：WireMock 验证失败，请求缺少 step=30s。
损坏响应：预期异常但 HTTP 200 {} 被当作空结果。
```

最终实际命令与结果：

```text
mvn -B -Dtest=EvidenceClientTest test
Tests run: 10, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS，Total time: 14.005 s

mvn -B test
Tests run: 49, Failures: 0, Errors: 0, Skipped: 0
Surefire suite time: 47.111 s
```

测试已覆盖计划要求的成功、空结果、429、500、读取超时、白名单模板、30 分钟上限和 50 条上限，并额外覆盖参数非空、可选 trace、响应契约损坏及 Prometheus step。尚未验证：真实 Prometheus/Loki 版本兼容、demo 指标与标签实际存在、连接超时故障注入、模板查询成本、多个慢成功请求的累计耗时、并发吞吐。

## 10. 面试讲解

### 60 秒项目讲解

“OpsPilot 不允许 AI 直接生成 PromQL 或 LogQL，而是让调用方只提供 service、environment、可选 traceId 和最长 30 分钟窗口，由 QueryTemplateRegistry 渲染 4 个 Prometheus 和 2 个 Loki 白名单模板并转义标签值。客户端通过 RestClient 调用 query_range，连接超时 1 秒、读取超时 3 秒，每个来源最多返回 50 条统一 EvidenceItem。合法空结果返回空列表，429、500、超时或损坏响应则抛带来源信息的异常，防止 AI 把观测系统故障误判成没有异常。WireMock 契约测试 10 个、全量测试 49 个全部通过，但真实模板标签和性能仍待 demo 联调与压测。”

### 面试问题与参考回答

1. **为什么不允许模型直接写 PromQL/LogQL？**
   任意查询难以限制范围、成本和数据边界，模型还可能生成不存在或高基数表达式。固定模板把 AI 工具能力缩小为可审计的业务操作。

2. **空列表和异常为什么必须区分？**
   空列表表示查询成功但没有匹配数据；异常表示无法确认证据。混淆二者会让 AI 在证据系统故障时产生错误根因判断。

3. **连接超时和读取超时有什么区别？**
   连接超时约束建立连接，读取超时约束请求发送后等待响应。当前分别为 1 秒和 3 秒，但整个 collect 的总耗时还需要编排层 deadline。

4. **如何防止一次查询把 AI 上下文撑爆？**
   时间最多 30 分钟，Loki 请求 limit=50，两个客户端在合并后再次限制每来源最多 50 条；后续还可以按模板分配配额和压缩内容。

5. **WireMock 契约测试证明了什么？**
   它启动真实本机 HTTP server，验证实际 URL、query parameter、超时、状态码和 JSON 解析，比 mock RestClient 更能发现 URI 编码、step 遗漏等协议问题。

追问一：**四个 Prometheus 模板顺序调用会不会慢？**
会。单请求 3 秒超时不限制总时长。Task 9 应设置整体 8 秒预算，并考虑虚拟线程或受限并行，同时避免无限并发压垮 Prometheus。

追问二：**为什么 Task 7 不自动重试 429/500？**
重试属于跨依赖的统一编排策略。若客户端和编排器都重试，会形成乘法次数和不可预测延迟；Task 7 只准确报告一次调用结果。

可以写入简历：实现受控 PromQL/LogQL 模板、输入转义、时间/结果边界、RestClient 超时、统一证据模型和 WireMock 契约测试。必须等待实测：查询延迟、并发能力、真实日志命中率、Prometheus/Loki 资源开销和 AI 诊断准确率。

## 11. 掌握检查

1. `EvidenceQuery` 为什么没有 queryText 字段？
2. HTTP 200 且 `result=[]` 与 HTTP 200 `{}` 应分别如何处理，为什么？
3. 如果移除 30 分钟和 50 条限制，会对 Prometheus/Loki、数据库和 AI 造成什么影响？
4. 为什么 PromQL 必须先 URI 编码，模板标签值还要单独转义？
5. 当前一个 Prometheus collect 的最坏耗时为什么可能超过 3 秒？

<details>
<summary>参考答案</summary>

1. 防止调用方或 AI 执行任意高成本/越界查询；实际语句只能来自白名单。
2. `result=[]` 是成功的空证据，返回空列表；`{}` 破坏响应契约，必须报失败，否则会把依赖异常伪装成无异常。
3. 会产生宽范围、高基数查询和大响应，消耗观测系统资源，扩大证据表和模型 token，并增加提示词污染风险。
4. URI 编码解决 HTTP 查询参数中的保留字符；标签转义解决 PromQL/LogQL 字符串边界。两者保护的协议层不同。
5. 3 秒是单个 HTTP 请求读取超时，4 个模板当前顺序执行；多个接近 3 秒但成功的请求会累计。

</details>

## 12. 扩展练习

1. **初级，30 分钟**：给每个模板分配独立结果配额，避免第一个模板占满 50 条；验证各模板都至少保留一条。难度：低。
2. **中级，60–90 分钟**：用虚拟线程并行四个 Prometheus 查询，并设置总 deadline；比较顺序与并行耗时，同时限制最大并发。难度：中。
3. **高级，2–3 小时**：连接真实 demo Prometheus/Loki，验证模板标签、返回数据和查询成本，形成可复现契约样本。难度：高。

这些练习不自动加入项目范围，只有用户明确选择后才实施。
