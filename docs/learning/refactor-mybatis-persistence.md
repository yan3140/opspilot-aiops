# 全局重构：统一 MyBatis 与 MyBatis-Plus 持久化

> 日期：2026-07-20。性质：Task 8 与 Task 9 之间的全局架构重构，不占用 Task 1–14 编号。目标是在不改变 HTTP、消息、事务和数据库 schema 行为的前提下，将业务关系表从 JPA 统一迁移到 MyBatis/MyBatis-Plus。

## 1. 阶段目标

迁移前，OpsPilot 的关系表使用 Spring Data JPA，复杂查询也通过 JPA native query 表达；用户明确要求项目技术栈统一为“简单查询 MyBatis-Plus、复杂查询 MyBatis”。本次重构解决三个问题：技术栈与学习目标不一致、JPA 脏检查隐藏真实更新 SQL、后续 Task 9–14 可能继续产生两套数据访问风格。

输入是 Task 1–8 已完成的告警、Outbox、诊断任务、进度和知识文档代码；输出是保持相同行为的 MyBatis Mapper、显式实体映射、PostgreSQL 类型处理器、复杂 SQL XML、架构护栏和同步文档。数据库表、接口 URL、Kafka 契约、Redis Lua 和 pgvector 表契约均不改变。

## 2. 完成内容

关键变化：

- `pom.xml`：移除 `spring-boot-starter-data-jpa`，加入官方 Spring Boot 4 starter `mybatis-plus-spring-boot4-starter:3.5.17`。
- `application.yml`：配置 Mapper XML 路径、下划线转驼峰和数据库自增主键策略。
- `alert/diagnosis/event/knowledge/progress` 下 6 个 Repository：统一继承 `BaseMapper`；简单条件查询使用 `QueryWrapper`。
- 6 个 Entity：移除 JPA/Hibernate 注解，使用 `@TableName`、`@TableId`、`@TableField`。
- `JsonbTypeHandler`、`UuidTypeHandler`：集中处理 PostgreSQL 特有类型。
- `mapper/event/OutboxEventRepository.xml`：承载 `FOR UPDATE SKIP LOCKED` 复杂锁查询。
- ServiceImpl：所有插入改为 `insert`；重复告警计数和 Outbox 发布时间改为显式 `updateById`。
- `PersistenceArchitectureTest`：禁止主代码重新依赖 JPA、Hibernate、Spring Data JPA。
- 测试环境：删除残留 Redis Testcontainer，按用户环境直连 Linux 原生 Redis；只删除随机测试 key，禁止 `FLUSHALL`。

未改变 Flyway SQL，因为本次只替换 Java 数据访问实现，表、列、约束和索引没有变化。Spring AI `PgVectorStore` 也没有改写为自定义 Mapper：它是标准向量基础设施适配器，继续通过 Spring JDBC 访问 `knowledge_chunk`，并不承担业务关系表 ORM。

## 3. 执行流程

以首次告警为例：

1. Controller 校验 Alertmanager payload，Service 计算稳定指纹并调用 Redis Lua。
2. `AlertPersistenceServiceImpl.saveAccepted` 开启 Spring JDBC 事务。
3. `AlertRepository.insert` 由 MyBatis-Plus 生成单表 INSERT，PostgreSQL 自增 `id` 回填到 `AlertEntity`。
4. `OutboxEventRepository.insert` 在同一连接、同一事务写入 Outbox；UUID 和 JSONB 由 TypeHandler 转换。
5. 事务提交后 HTTP 返回；Kafka 不在请求线程发送。
6. 调度器进入另一事务，通过 XML 查询执行 `FOR UPDATE SKIP LOCKED`。
7. Kafka ACK 成功后，实体执行 `markPublished`，Repository 显式 `updateById` 持久化 `published_at`。
8. 任一步数据库操作失败，Spring 事务回滚；Kafka 失败时不更新发布时间，下一轮继续领取。

```mermaid
sequenceDiagram
    participant S as AlertPersistenceServiceImpl
    participant AM as AlertRepository(BaseMapper)
    participant OM as OutboxEventRepository
    participant DB as PostgreSQL
    participant K as Kafka

    S->>AM: insert(AlertEntity)
    AM->>DB: INSERT alert RETURNING id
    S->>OM: insert(OutboxEventEntity)
    OM->>DB: INSERT outbox_event
    DB-->>S: 同一事务提交
    OM->>DB: XML claim + FOR UPDATE SKIP LOCKED
    OM-->>K: service key + JSON payload
    K-->>OM: ACK
    OM->>DB: updateById(publishedAt)
```

知识文档导入仍是一个本地 PostgreSQL 事务：MyBatis-Plus 写 `knowledge_document`，PgVectorStore 写 `knowledge_chunk`。两者共享 DataSource 和 Spring 事务管理器，因此模型或向量写入抛异常时两表一起回滚。

## 4. 核心知识点

### 4.1 MyBatis-Plus 负责简单查询

`BaseMapper<T>` 提供 `insert`、`selectById`、`updateById`、`deleteById`、`selectCount` 等单表操作。按指纹、内容哈希、事件 ID 查询只包含一个等值条件，Repository 默认方法使用 `QueryWrapper.eq` 即可。这样保留 SQL 可预测性，又避免重复写机械 SQL。

本项目不把 Wrapper 放进 Controller，也不让 Service 拼列名；数据访问细节仍封装在 `repository`。这保证 MVC 层次没有因为使用 Mapper 而变成“Controller 直调数据库”。

### 4.2 MyBatis XML 负责复杂 SQL

Outbox 领取不是普通列表查询：`FOR UPDATE SKIP LOCKED` 必须在事务中持有行锁，让多个发布器跳过已被其他实例领取的行。它还包含排序、批量上限和 PostgreSQL 方言。放在 XML 后，SQL 能被完整审查，ResultMap 与 TypeHandler 也清晰可见。

未来多表关联、聚合报表、批量更新和动态历史查询也遵守同一边界。不是“所有 SQL 都必须 XML”，而是按复杂度选择表达方式。

### 4.3 TypeHandler 是 Java/JDBC 类型桥梁

PostgreSQL `jsonb` 不能可靠地按普通 varchar 写入。`JsonbTypeHandler` 先用 Jackson 序列化 Map，再构造 `PGobject(type=jsonb)`；读取时复用 MyBatis-Plus 的 Jackson 解析能力。

MyBatis 3.5.19 没有内置 PostgreSQL UUID 映射，本次真实 XML 加载首先报 `No typehandler found for property eventId`。`UuidTypeHandler` 用 `setObject(UUID)` 写入，并兼容 JDBC 返回 UUID 或字符串的情况。两个 Handler 放在 `shared/persistence`，所有模块复用同一行为。

### 4.4 MyBatis 没有脏检查

JPA 管理实体时，事务内修改字段可能在提交时自动生成 UPDATE；MyBatis 不跟踪对象状态。以下两个位置若只修改 Java 对象而不显式更新，会出现静默数据错误：

- 重复告警调用 `recordDuplicate()` 后，必须 `alertRepository.updateById(existingAlert)`。
- Kafka ACK 后调用 `markPublished()`，必须 `outboxEventRepository.updateById(event)`。

显式更新代码更长一点，但 SQL 发生位置更容易阅读、测试和面试讲解。

### 4.5 Spring 事务没有消失

迁移 ORM 不等于移除事务。MyBatis-Plus 使用同一个 DataSource 和 `DataSourceTransactionManager`；`@Transactional` 仍控制连接绑定、提交和回滚。告警与 Outbox 同事务、任务与首进度同事务、知识文档与向量分块同事务的语义全部保留。

## 5. 关键代码讲解

简单查询由 Repository 封装：

```java
default Optional<AlertEntity> selectByFingerprint(String fingerprint) {
    return Optional.ofNullable(selectOne(
        new QueryWrapper<AlertEntity>().eq("fingerprint", fingerprint)
    ));
}
```

复杂锁查询位于 XML：

```sql
SELECT ...
FROM outbox_event
WHERE published_at IS NULL
ORDER BY created_at
FOR UPDATE SKIP LOCKED
LIMIT #{limit}
```

显式状态持久化位于 ServiceImpl：

```java
event.markPublished();
repository.updateById(event);
```

测试不只检查方法被调用。`InfrastructureTest` 在真实 PostgreSQL 中验证自增主键、JSONB 写入与读取、重复计数 UPDATE、occurrence INSERT 以及 XML 锁查询；`AlertAcceptedConsumerTest` 验证 UUID/枚举映射、外键失败重试和 Kafka DLT；`KnowledgeVectorStoreIntegrationTest` 验证 MyBatis-Plus 与 PgVectorStore 的跨适配器本地事务。

## 6. 设计取舍

当前方案选择“一套关系持久化技术 + 一个标准向量适配器”：业务表统一 MyBatis/MyBatis-Plus，向量表保留 Spring AI PgVectorStore。优点是学习主题清晰、SQL 可控、简单 CRUD 代码量适中；成本是失去 JPA 关联导航、脏检查和派生查询，必须显式维护更新与 TypeHandler。

合理替代方案一是保留 JPA 与 MyBatis 双栈：迁移成本低，但实体、事务故障排查和团队规范会分裂，不符合本项目的明确学习目标。方案二是全部使用原生 MyBatis XML：SQL 最显式，但 6 个模块的单表 CRUD 会产生大量重复映射。方案三是连 PgVectorStore 也自行实现：技术上可行，却会复制 Spring AI 已验证的向量协议，增加 Task 8 之外的维护面。

一个月项目选择当前边界。大型生产系统可能按服务团队选择不同持久化方案，但同一个有界上下文内仍应保持一致，并用规范限制动态 SQL、安全和事务。

## 7. 高并发、可靠性与 AI 意义

- 并发：`FOR UPDATE SKIP LOCKED` 的 SQL 和事务边界保持不变，多发布器可并行领取；尚未做多实例压力测试。
- 幂等：数据库唯一约束仍是最终防线，Wrapper 的先查再插只提供快速路径。
- 一致性：去除脏检查后，关键 UPDATE 被显式测试；告警/Outbox、task/progress、document/chunk 的本地事务不变。
- 重试：数据库瞬时故障重试、Kafka 发布重试和消费 DLT 行为不变。
- AI：本次不改变分块、Embedding、TopK、阈值或引用；只保证 RAG 根文档持久化继续与向量写入原子提交。
- 性能：没有执行 MyBatis 与 JPA 的基准对比，不能声称迁移提升 QPS 或延迟。Task 14 才能提供可复现数字。

## 8. 问题与排查过程

1. 架构 RED：新测试首次发现 85 处 JPA/Hibernate/Spring Data JPA 依赖，证明迁移护栏有效。全部替换后测试转绿。
2. Boot 4 API 差异：官方旧示例中的 `JacksonTypeHandler<T>` 与 3.5.17 实际 API不同；通过 `javap` 检查本地 jar，确认它是非泛型类并修正继承签名。
3. PostgreSQL 驱动 scope：自定义 JSONB Handler 需要编译期引用 `PGobject`，原 runtime scope 导致编译失败；改为默认 compile scope。
4. UUID XML 映射：真实 Spring 上下文报 `No typehandler found for property eventId`，补 `UuidTypeHandler` 后 Mapper XML 成功加载。
5. Mockito 重载：MyBatis-Plus 3.5.17 同时提供单实体与集合 `insert`，无类型 `any()` 产生歧义；测试改用具体实体类型。
6. 原生 Redis 污染：完整回归中固定指纹命中上次测试 TTL，预期 `ACCEPTED` 实际 `DUPLICATE`；测试输入改为随机，并只删除本次 key。
7. 测试配置偏离用户环境：发现两处 Redis Testcontainer 残留后移除；原生实例禁止 `FLUSHALL`，防止破坏开发数据。

## 9. 测试与验证

环境：Windows 宿主机；Alibaba Dragonwell 21.0.10；Maven 3.8.9；远端 CentOS Stream 9、Docker 29.3.0、约 1674MB；Testcontainers 2.0.2。Docker 仅启动隔离 PostgreSQL/pgvector 和 Kafka；Redis 使用 Linux 原生实例。Docker API 通过测试期间临时 SSH 隧道访问，脚本结束后自删除。

实际命令与结果：

1. `mvn -Dtest=PersistenceArchitectureTest test`：RED，85 个架构违规；迁移后 GREEN，1/1。
2. `mvn -Dtest=PersistenceArchitectureTest,AlertPersistenceServiceImplTest,OutboxPublisherServiceImplTest,KnowledgeDocumentServiceImplTest test`：10/10 通过。
3. `mvn -Dtest=InfrastructureTest test`：真实 PostgreSQL/Kafka + 原生 Redis，7/7 通过。
4. `mvn -Dtest=AlertSuppressionServiceImplTest test`：原生 Redis Lua，2/2 通过，未创建 Redis 容器。
5. `mvn dependency:tree -Dincludes=org.springframework.boot:spring-boot-starter-data-jpa,org.springframework.data:spring-data-jpa,org.hibernate.orm:hibernate-core`：BUILD SUCCESS，匹配依赖为 0。
6. `mvn clean test`：`Tests run: 66, Failures: 0, Errors: 0, Skipped: 0`，总耗时 2:12。

仍未验证：MyBatis 相对 JPA 的性能差异、多实例 Outbox 锁竞争、极端并发下唯一冲突的友好恢复、生产数据量下 XML 查询计划。数据库 schema 无变化，所以不需要也没有执行生产数据迁移。

## 10. 面试讲解

### 60 秒项目讲解

“OpsPilot 最初用 JPA 做关系表访问，后来为了统一技术栈，我用测试驱动迁移到 MyBatis-Plus 3.5.17。6 个 Repository 都继承 BaseMapper，单表 CRUD 和等值查询用 Wrapper；Outbox 的 FOR UPDATE SKIP LOCKED 保留为 XML，因为它包含 PostgreSQL 锁语义。迁移中我实现 JSONB 和 UUID TypeHandler，并识别出 MyBatis 没有脏检查，所以重复告警计数和 Kafka ACK 后的 published_at 都改为显式 updateById。Spring 事务语义保持不变，PgVectorStore 作为向量适配器继续共享 DataSource。最后用 ArchUnit 禁止 JPA 回流，真实 PostgreSQL/Kafka、原生 Redis 和 pgvector 全量 66 个测试通过，但没有伪造性能提升数据。”

### 题目与参考回答

1. 为什么简单查询用 MyBatis-Plus、复杂查询用 XML？
   - BaseMapper/Wrapper 减少单表机械 SQL；关联、聚合和锁查询需要完整可审查 SQL、明确 ResultMap 和方言语义，XML 更合适。
2. 去掉 JPA 后事务还有效吗？
   - 有效。事务由 Spring 和 DataSource 管理，不由 JPA 专属提供。MyBatis SqlSession 使用事务绑定连接。
3. 为什么必须显式 `updateById`？
   - MyBatis 不维护持久化上下文，也不在提交时比较实体快照；只改 Java 字段不会自动落库。
4. TypeHandler 解决什么问题？
   - 把 Java 类型与 JDBC/数据库类型双向转换。本项目集中处理 PostgreSQL JSONB 和 UUID。
5. 为什么 PgVectorStore 没一起替换？
   - 它是 Spring AI 标准向量存储适配器，不是业务 ORM；替换会重复实现向量 SQL和 metadata 契约，收益小、风险高。

追问一：两个消费者同时“先查无记录再插入”怎么办？答案是先查不能消除并发窗口，最终依赖 `source_event_id` 唯一约束；应用可捕获唯一冲突并回查。追问二：`SKIP LOCKED` 为什么必须在事务里？行锁只在事务生命周期内有效；若查询后立即自动提交，其他发布器会重新领取同一行。

可写简历：统一迁移 MyBatis/MyBatis-Plus、复杂锁 SQL XML、JSONB/UUID TypeHandler、显式事务更新、架构护栏和 66 项回归。不可写：吞吐提升比例、延迟下降、生产稳定性，均未压测。

## 11. 掌握检查

1. BaseMapper 与 Mapper XML 的边界是什么？
2. 若删除 `event.markPublished()` 后的 `updateById`，会出现什么现象？
3. JSONB 为什么不能总按 varchar 写入？
4. 为什么查询到未发布 Outbox 后要保持事务？
5. 如果重新引入 JPA starter，哪个测试会阻止它进入主代码？

<details>
<summary>参考答案</summary>

1. 单表机械 CRUD/简单条件用 BaseMapper/Wrapper，复杂关联、聚合、批量、动态或锁 SQL 用 XML。2. 数据库 `published_at` 始终为空，事件会被反复发送。3. PostgreSQL 参数有类型，varchar 不一定能隐式赋给 jsonb；Handler 显式声明 jsonb。4. 锁必须覆盖领取与发布状态更新，否则 `SKIP LOCKED` 失去互斥窗口。5. `PersistenceArchitectureTest` 会检查主代码对 JPA/Hibernate/Spring Data JPA 的依赖。

</details>

## 12. 扩展练习

1. 中等，45 分钟：为 `AlertRepository.selectByFingerprint` 编写专用 Mapper 集成测试，打开 MyBatis SQL 日志核对生成 SQL；验证方式是测试通过且日志只含单表等值查询。
2. 中等，90 分钟：启动两个并发事务领取同一批 Outbox，证明结果集合不重叠；验证方式是事件 ID 交集为空、总数等于待领取数。
3. 高级，2 小时：使用 Testcontainers + JMH 或 k6 对比单条/批量 Outbox 发布，但必须固定 JVM、数据库资源和数据量；验证方式是报告 P50/P95/P99 与执行计划，不预设 MyBatis 一定更快。

扩展练习不自动纳入项目范围。

## 参考资料

- [MyBatis-Plus 官方安装文档](https://baomidou.com/en/getting-started/install/)
- [MyBatis-Plus 官方字段 TypeHandler 文档](https://baomidou.com/en/guides/type-handler/)
- [MyBatis-Plus 官方注解文档](https://baomidou.com/en/reference/annotation/)
