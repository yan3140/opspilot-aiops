# Task 03：告警领域模型与稳定指纹

> 完成范围：实现告警输入值对象、稳定 SHA-256 指纹、`alert` 表 MyBatis-Plus 映射与按指纹查询 Mapper。本阶段不接收 HTTP 请求、不访问 Redis、不写数据库、不投递 Kafka；这些动作留给后续 Task。2026-07-20 已从原 JPA 映射迁移为统一 MyBatis-Plus 技术栈。

## 1. 阶段目标

同一故障会因 Pod 重建、实例变化或时间推进反复告警。若把每份原始 payload 都当成新告警，后续去重、诊断任务和 AI 调用都会重复。本阶段定义“什么算同一类告警”：服务、环境、规则和一组经过筛选的稳定标签共同决定业务身份。

它处于链路最前方：Task 4 将把 Webhook 转成 `IncomingAlert` 并计算指纹，随后才会进行 Redis 去重、数据库写入和事件投递。输入为 `service`、`environment`、`rule`、`labels`；输出为 64 位 SHA-256 指纹及可对应 `alert` 表的 `AlertEntity`。依赖 Task 1 的 Spring/MyBatis-Plus 工程与 Task 2 创建的表结构。

## 2. 完成内容

- [`IncomingAlert.java`](../../src/main/java/com/opspilot/alert/dto/IncomingAlert.java)：不可变告警输入；构造时用 `Map.copyOf` 固化标签快照。
- [`AlertFingerprint.java`](../../src/main/java/com/opspilot/alert/support/AlertFingerprint.java)：保留 `cluster`、`namespace`、`zone`、`severity`，按键排序后对规范串进行 UTF-8 SHA-256。
- [`AlertEntity.java`](../../src/main/java/com/opspilot/alert/entity/AlertEntity.java)：映射 `alert` 的指纹、业务维度、JSONB 标签和创建时间。
- [`AlertRepository.java`](../../src/main/java/com/opspilot/alert/repository/AlertRepository.java)：继承 `BaseMapper`，用 QueryWrapper 提供 `selectByFingerprint`。
- [`AlertFingerprintTest.java`](../../src/test/java/com/opspilot/alert/support/AlertFingerprintTest.java)：验证顺序无关、稳定维度敏感、易变标签忽略。

未做输入格式校验、Webhook DTO、Redis Lua、实体持久化或并发冲突处理。它们需要 Task 4 的接入协议和事务语义，提前实现只会制造临时接口。

## 3. 执行流程

1. Task 4 的接入层会构造 `IncomingAlert`，其标签随后不能被调用方修改。
2. `AlertFingerprint.from` 过滤掉不在稳定白名单的标签。
3. 剩余标签按键排序，形成 `key=value` 列表。
4. 代码拼出 `service|environment|rule|sortedStableLabels`，并以 UTF-8 字节计算 SHA-256。
5. 后续用例可用指纹查询 `AlertRepository` 或构造 `AlertEntity`；本阶段没有线程切换、网络调用、事务或消息投递。

```mermaid
flowchart LR
    W[Webhook payload：Task 4] --> I[IncomingAlert]
    I --> F[稳定标签过滤]
    F --> C[排序后的规范串]
    C --> H[SHA-256 AlertFingerprint]
    H --> R[AlertRepository / alert 表]
```

`AlertEntity` 的 `createdAt` 由构造器调用 `Instant.now()` 记录。真正的数据库事务会在 Task 4 定义；当前图中最后一步只是未来持久化的接口准备。

## 4. 核心知识点

### 值对象与 `record`

`IncomingAlert`、`AlertFingerprint` 是“值是什么”的对象，而不是有可变生命周期的记录，因此使用 Java `record`。record 自动基于组件提供相等性，测试能直接比较两个指纹。`IncomingAlert` 的 `Map.copyOf` 是防御性复制：调用方后续改原 Map，不会改变已经接入的告警。

`AlertEntity` 不使用 record，因为它有数据库回填的自增主键、重复次数和最后出现时间等可变生命周期；MyBatis 也需要实例化并回填字段。值对象和实体的区别在于：前者描述不可变业务身份，后者承载会被显式持久化的状态变化。

### 规范化与排序

Hash 只处理字节，不理解 Map 的语义。相同标签若按不同顺序遍历，直接拼接会得到不同字节和不同 hash。`AlertFingerprint.from` 先筛选、再 `sorted(Map.Entry.comparingByKey())`，让相同键值集合总得到同一规范串。这是去重正确性的前置条件。

### 稳定标签白名单

当前业务身份包含服务、环境、规则以及 `cluster`、`namespace`、`zone`、`severity`。`pod`、`instance`、`timestamp` 这类随部署或观测改变的高频标签不参与身份。白名单比黑名单保守：上游新增未知标签不会悄悄改变聚合规则；代价是必须有意识地评审新维度。

如果某类硬件告警确实要按 `instance` 区分，应调整白名单并增加测试与迁移策略，而不是把所有标签默认放入 hash。

### SHA-256 与编码

实现使用 `MessageDigest.getInstance("SHA-256")`、`StandardCharsets.UTF_8` 与 `HexFormat.of().formatHex`。SHA-256 产出 32 字节，十六进制编码为 64 个小写字符，匹配 `alert.fingerprint VARCHAR(64)`。它用于跨进程可复算的业务标识，不是以密码学名义替代数据库并发约束。

与 MD5 相比，SHA-256 是新系统更稳妥的通用摘要选择；与数据库自增 ID 相比，它可在落库前用于判断业务身份。

### MyBatis-Plus、JSONB 与唯一性

[`AlertEntity.java`](../../src/main/java/com/opspilot/alert/entity/AlertEntity.java) 用 `@TableName(autoResultMap = true)` 对应 [`V1__baseline.sql`](../../src/main/resources/db/migration/V1__baseline.sql) 的 `alert` 表；`JsonbTypeHandler` 在 Map 与 PostgreSQL `jsonb` 之间转换。MyBatis 注解不建表，`UNIQUE(fingerprint)` 只定义在 Flyway。真正处理多线程/多实例竞争的仍是数据库约束，不是 Wrapper 的先查询再写。

## 5. 关键代码讲解

[`AlertFingerprint.from`](../../src/main/java/com/opspilot/alert/support/AlertFingerprint.java) 决定指纹语义：

```java
String labels = alert.labels().entrySet().stream()
    .filter(entry -> STABLE_LABELS.contains(entry.getKey()))
    .sorted(Map.Entry.comparingByKey())
    .map(entry -> entry.getKey() + "=" + entry.getValue())
    .collect(Collectors.joining(","));
String canonical = String.join("|", alert.service(), alert.environment(), alert.rule(), labels);
```

筛选防止易变字段进入身份，排序消除 Map 顺序，顶层竖线固定四段边界。随后私有 `sha256` 明确使用 UTF-8，避免依赖机器默认字符集。

测试没有断言某个硬编码摘要，而是断言业务不变量：不同插入顺序相等，环境/规则/稳定 `zone` 变化不等，只有 Pod/时间变化仍相等。这比锁定实现细节更能保护需求。`AlertEntity` 接收已计算的 `AlertFingerprint`，不重复实现 hash 规则，保证算法只有一个事实来源。

## 6. 设计取舍

本阶段选择“稳定白名单 + 排序 + SHA-256”。优点是部署抖动不会使诊断工作重复；成本是过少的稳定维度可能过度合并，白名单需要维护。

合理替代方案是把所有标签排序后 hash。它区分更细，却会让 Pod、实例、时间等高基数字段破坏去重。另一方案是黑名单，只排除已知易变字段；新增标签时身份可能无声变化。一个月学习项目选择白名单，便于审查和讲解；生产系统通常按告警规则维护版本化的分组策略、审计与灰度。

数据库自增 ID 也是合理的技术主键，但不能在写入前跨请求识别同一告警，所以本项目同时保留 `id` 和业务唯一 `fingerprint`。

## 7. 高并发、可靠性与 AI 意义

本阶段没有实测吞吐或延迟，不能声称性能数据。它提供确定性聚合键：多个线程或实例对同一语义输入计算同一结果，后续可与 Redis Lua 和 PostgreSQL `UNIQUE(fingerprint)` 共同降低重复处理。

竞争窗口、事务、重试、限流、死信、熔断和恢复尚未实现。SHA-256 也不替代唯一约束：并发写入的最终裁决仍应在数据库。

RAG、模型调用、引用和幻觉控制不涉及。间接价值是未来不会把同一故障的短暂实例变化重复送进 AI 诊断。

## 8. 问题与排查过程

实际测试先行过程：

1. 先创建仅含“标签顺序变化仍相等”的测试。
2. 执行 `mvn -B -Dtest=AlertFingerprintTest test`，Maven 编译失败，因为 `IncomingAlert`、`AlertFingerprint` 类型尚不存在。这是预期 RED。
3. 以最小 record 和 hash 实现满足第一个测试后，同一命令通过。
4. 随后补入“稳定维度变化”和“易变标签忽略”的边界测试；完整白名单实现当时已存在，因此它们首次运行通过，是回归补强，不能伪称各自经历了 RED。

5. 最终回归第一次在当前终端失败：先前 JDK 21 编译出的 class file version 为 65，但终端 `JAVA_HOME` 指向 JDK 17（只支持 version 61）。这是构建环境不一致而非代码失败。临时将本次 Maven 进程的 `JAVA_HOME` 和 `PATH` 指向 `C:\\Users\\Ellen\\.jdks\\dragonwell-21.0.10` 后，执行 clean rebuild 通过；没有修改系统级环境变量。

最可能的后续问题：未排序导致偶发重复指纹（用不同 `LinkedHashMap` 顺序复现）；错误纳入 `pod` 导致告警暴增（比较仅 Pod 不同的输入）；MyBatis 字段/TypeHandler 与迁移不匹配（用真实 PostgreSQL 集成测试验证保存、查询和 JSONB 回读）。

## 9. 测试与验证

实际命令与结果：

1. `mvn -B -Dtest=AlertFingerprintTest test`（RED）
   - 编译失败：测试引用的 `IncomingAlert`、`AlertFingerprint` 类型不存在。
2. `mvn -B clean -Dtest=AlertFingerprintTest test`（最终 GREEN，临时使用 Dragonwell JDK 21）
   - `Tests run: 3, Failures: 0, Errors: 0, Skipped: 0`。
   - 覆盖规范化、稳定维度变化和易变标签过滤。
3. `mvn -B -Dtest=OpsPilotApplicationTest test`
   - `Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`。
   - Spring Boot 测试上下文可启动并扫描新建 repository。

尚未验证 JSONB 真正保存/读取、相同指纹的并发写冲突，以及真实 Webhook 到领域对象的映射；这些属于 Task 4，不能由纯 hash 单元测试替代。

## 10. 面试讲解

### 60 秒项目讲解

OpsPilot 第三阶段先解决告警身份：同一故障会因为 Pod 和时间戳变化不断上报，如果直接按原始 payload 去重，后面 Redis、数据库和 AI 诊断都会重复工作。我定义 `IncomingAlert` 值对象，按服务、环境、规则和稳定标签计算身份：标签先按键排序，再用 UTF-8 SHA-256 得到 64 位指纹；`pod`、`timestamp` 等易变字段不参与。指纹对应 PostgreSQL 的唯一列，并提供 repository 查询入口。测试先失败证明类型不存在，随后验证顺序无关、稳定维度变化必变、易变字段变化不变。目前证明的是领域算法和 Spring 上下文；真实并发写入与 Redis 去重会在下一阶段验证。

### 题目与参考回答

1. 为什么不能直接 hash 原始 JSON？字段顺序、无关字段和易变标签会改变字节，必须先按业务语义规范化。
2. 为什么先排序？SHA-256 对字节敏感；Map 遍历顺序不同会产生不同输入。
3. 为什么白名单优于黑名单？未知新标签默认不改变身份，代价是要维护明确的聚合维度。
4. SHA-256 能保证绝不重复吗？不能；它让碰撞极低，但并发最终由数据库唯一约束处理。
5. 为什么 Entity 不用 record？它需要回填数据库主键并显式修改重复计数/时间；纯值对象才适合不可变 record。

追问：若必须按 `instance` 区分怎么办？把它作为受控稳定维度、补回归测试，并考虑新旧指纹迁移。两个请求同时插入怎么办？后续捕获唯一约束冲突并回查已有记录，不能只用“先查再插”。

简历可写：设计基于稳定标签规范化的 SHA-256 告警业务指纹，并以 MyBatis-Plus Mapper/数据库唯一键支撑后续去重。不能写去重率、QPS、延迟、AI 节省量或生产可用性，均未实测。

## 11. 掌握检查

1. 为什么相同标签仅插入顺序不同也必须排序？
2. 把 `pod` 加入白名单会怎样？
3. `Map.copyOf` 防止了哪类问题？
4. 移除 `fingerprint` 唯一约束、只做先查后写，多线程会怎样？
5. 指纹与数据库 `id` 各解决什么问题？

<details>
<summary>参考答案</summary>

1. hash 处理字节，未排序会得到不同字节。2. 滚动发布会持续产生新身份并重复处理。3. 原 Map 后续修改不会篡改已构造告警。4. 两个请求都可能查不到并写入重复数据。5. 指纹是写入前可算的业务身份；`id` 是数据库技术主键。

</details>

## 12. 扩展练习

1. 简单，20 分钟：增加 `severity`、`namespace` 变化必须改变指纹的测试；运行 `mvn -B -Dtest=AlertFingerprintTest test`。
2. 中等，40 分钟：为标签中的空值、分隔符与空字符串先设计 payload 契约，再写失败测试，验证规范串无歧义。
3. 中等，60 分钟：在 PostgreSQL Testcontainers 中测试保存、按指纹查询和重复插入唯一约束。它与 Task 4 接入设计重叠，只有用户选择后才纳入范围。

以上练习不自动加入项目范围。
