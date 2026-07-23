# Task 9 Agent 根因评测记录

## 评测目标

本轮只评测 Agent 根因生成能力，不走告警接入、数据库事务、Transactional Outbox、Kafka 消费、RAG 入库等工程链路。

评测入口是测试代码中的 `AgentDiagnosisClient.complete(instructions, input)`，再经过项目已有的 `RootCauseHypothesisGenerator`、`AgentOutputParser` 和 `AgentOutputValidator`。因此它验证的是：

- 真实模型能否按照项目 prompt 返回结构化 JSON。
- 返回的候选根因是否引用了输入中存在的证据编号。
- Top-1 / Top-3 根因是否命中人工标注的标准答案。

## 评测集

评测集位置：

`src/test/java/com/opspilot/diagnosis/evaluation/AgentDiagnosisEvaluationTest.java`

共 50 条带标准答案的案例，覆盖以下根因类型：

- Redis 连接池耗尽
- PostgreSQL 慢 SQL / 缺索引
- Kafka 消费滞后 / rebalance / 毒丸消息
- 下游依赖超时
- JVM GC / 内存压力
- Kubernetes CPU throttling
- 限流 / 突发流量
- DNS / CoreDNS 解析失败
- 磁盘空间耗尽
- TLS 证书过期
- 缓存击穿 / 缓存雪崩
- 发布或配置回归
- 数据库锁竞争
- 线程池耗尽

每条案例包含：

- 告警画像
- Prometheus 风格指标证据
- Loki 风格日志证据
- 知识库摘要证据
- 抽取后的诊断信号
- 人工标注标准根因

## 执行命令

真实模型评测需要显式开启：

```bash
mvn -B -Dopspilot.agent.eval=true -Dtest=AgentDiagnosisEvaluationTest test
```

默认以 8 并发调用模型；可通过参数调整并发度：

```bash
mvn -B -Dopspilot.agent.eval=true -Dopspilot.agent.eval.concurrency=8 -Dtest=AgentDiagnosisEvaluationTest test
```

普通编译检查不调用模型：

```bash
mvn -B -Dtest=AgentDiagnosisEvaluationTest test
```

## 第一轮顺序评测结果

执行时间：

`2026-07-23 19:03–19:09`

真实评测 runId：

`agent-eval-1784804624198`

生成报告：

`target/agent-eval/agent-eval-1784804624198.md`

原始自动评分：

- total: 50
- validOutput: 50
- failedCalls: 0
- top1Accuracy: 96.0%
- top3Accuracy: 96.0%

人工复核后说明：

自动评分漏判了 2 条 Kafka 案例。模型输出的是“Kafka 消费滞后 / 再均衡”，语义上命中 `KAFKA_CONSUMER_LAG`，但第一版关键词匹配器只识别了 `consumer lag`、`rebalance`、`消息堆积` 等别名，没有覆盖中文“消费滞后”和“再均衡”。已补充匹配别名。

因此本轮更合理的解读是：

- 结构化输出稳定性：50 / 50
- API 调用失败：0 / 50
- 自动匹配 Top-1：48 / 50
- 人工复核 Top-1：50 / 50
- 发现的问题：评测器别名覆盖不足，而不是模型根因误判。

## 第二轮并发评测结果

为了验证 Agent-only 评测不应串行等待 50 次模型调用，评测器已改成有界并发。默认并发度为 8，每条案例完成后打印进度。

执行命令：

```bash
mvn -B -Dopspilot.agent.eval=true -Dopspilot.agent.eval.concurrency=8 -Dtest=AgentDiagnosisEvaluationTest test
```

真实评测 runId：

`agent-eval-1784805128331`

生成报告：

`target/agent-eval/agent-eval-1784805128331.md`

并发评测结果：

- total: 50
- concurrency: 8
- validOutput: 50
- failedCalls: 0
- top1Accuracy: 98.0%
- top3Accuracy: 98.0%
- Maven 总耗时：50.250s
- 测试用例耗时：47.16s

人工复核说明：

唯一自动 miss 的 `downstream-timeout-03`，模型输出为 `user-service 响应超时导致 gateway 高延迟`，语义上命中 `DOWNSTREAM_TIMEOUT`。第一版别名包含“接口超时”“下游”“upstream”等表达，但没有覆盖“响应超时”，已补充。

因此第二轮更合理的解读是：

- 结构化输出稳定性：50 / 50
- API 调用失败：0 / 50
- 自动匹配 Top-1：49 / 50
- 人工复核 Top-1：50 / 50
- 性能现象：8 并发将 50 条真实模型评测从约 5 分 38 秒降到约 50 秒。
- 后续动作：已将“Agent 生产侧有界并发执行”加入实施计划 Task 9 后续优化，生产实现需要采用有界线程池/worker、超时、重试、限流和降级，而不是每条告警直接创建无限线程。

## 边界与风险

这套评测集仍然偏“证据清晰”的离线案例，不能直接代表真实生产准确率。后续要继续提高可信度，需要加入：

- 证据互相矛盾的案例。
- 只有弱证据的案例。
- 多根因并发的案例。
- 噪声日志很多但关键证据很少的案例。
- 真实故障演示产生的指标、日志和告警样本。

## 当前结论

在这 50 条人工构造、证据明确的 Agent-only 案例中，当前 prompt 和模型接入能稳定返回合规结构化结果，并且人工复核根因命中率达到 50 / 50。

这个结论只能写成“离线构造样本评测结果”，不能直接写成“生产真实准确率 100%”。
