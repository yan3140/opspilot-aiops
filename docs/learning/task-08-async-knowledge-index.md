# Task 08：异步知识索引任务

## 1. 阶段目标

本阶段把知识文档上传链路中的切块、Embedding 与 pgvector 写入，从 HTTP 上传事务中迁出，改为关系数据库中可恢复的索引任务（durable index outbox）。

它位于 OpsPilot 的 RAG 链路最前面：运维人员上传 Markdown 或 PDF，系统先保存逻辑文档、不可变版本与索引任务；后台 worker 再把该版本切块、生成向量并写入 pgvector。只有向量写入成功，版本才会变为 `READY`，逻辑文档的 `current_version_id` 才会切换。之后诊断服务的知识检索才会看到它。

输入是一个已通过格式和大小校验的 `MultipartFile`；输出是含 `documentId`、`versionId`、`taskId` 与 `RECEIVED` 状态的导入结果。依赖此前已完成的文档版本模型、`KnowledgeChunker`、Spring AI `VectorStore`、PostgreSQL/pgvector 和 MyBatis-Plus。

本阶段不做关键词索引、混合检索、RRF 重排、文档编辑/重新上传 API 或索引任务管理页。这些属于共享方案中的后续 Phase IV/V，避免在可靠异步索引尚未闭环前扩大范围。

## 2. 完成内容

关键新增文件：

- `src/main/resources/db/migration/V5__add_knowledge_index_tasks.sql`：`knowledge_index_task` 表、状态约束和领取索引。
- `src/main/java/com/opspilot/knowledge/entity/KnowledgeIndexTaskEntity.java`：任务状态、租约、指数退避、死信和重放规则。
- `src/main/java/com/opspilot/knowledge/service/impl/KnowledgeIndexTaskStateService.java`：短事务领取、完成、失败与重放的状态收敛点。
- `src/main/java/com/opspilot/knowledge/service/impl/KnowledgeIndexTaskWorker.java`：定时领取任务，并在事务外执行切块、Embedding 与向量写入。
- `src/main/resources/mapper/knowledge/KnowledgeIndexTaskRepository.xml`：带 `FOR UPDATE SKIP LOCKED` 的并发领取查询。

导入服务 `KnowledgeDocumentServiceImpl` 现在只在一个数据库事务里持久化文档、版本和任务，返回 `RECEIVED`，不再调用 `VectorStore`。上传成功并不再意味着已经可检索，`taskId` 是异步状态的关联键。

新增运维入口 `POST /api/v1/knowledge/index-tasks/{taskId}/replay`。它只允许重放已进入 `DEAD_LETTER` 的任务；普通失败不会被无限自动循环。

## 3. 执行流程

1. `KnowledgeController.upload` 接收 `POST /api/v1/knowledge/documents`。
2. `KnowledgeDocumentServiceImpl.importDocument` 校验文件、计算内容哈希、解析文本，并在同一事务中插入 `knowledge_document`、`knowledge_document_version` 与 `knowledge_index_task`。
3. 事务提交后，上传接口返回 `201 Created` 和 `RECEIVED/taskId`。此时没有外部 Embedding 网络调用，也没有向量数据。
4. `KnowledgeIndexTaskWorker.processAvailable` 每 500ms 调用 `KnowledgeIndexTaskStateService.claimAvailable`。
5. Mapper 用 `FOR UPDATE SKIP LOCKED` 领取可执行任务；状态服务把版本改为 `INDEXING`，给任务写入 worker 租约并增加尝试次数，随后立即提交这个短事务。
6. worker 在事务外调用 `KnowledgeChunker` 和 `VectorStore.add`。Embedding 慢、超时或失败不会长期占用数据库锁或上传事务连接。
7. 成功时 `complete` 在一个短事务中把版本置为 `READY`、在版本未过期时更新文档发布指针，并把任务置为 `SUCCEEDED`。
8. 失败时 `fail` 按尝试次数写入 `RETRY_WAIT`；第 3 次失败转 `DEAD_LETTER`，同时版本转 `FAILED`。管理员可以显式调用 replay 重新进入 `PENDING`。

```mermaid
sequenceDiagram
    participant U as Upload client
    participant S as Document service
    participant DB as PostgreSQL
    participant W as Index worker
    participant V as Embedding and pgvector

    U->>S: POST document
    S->>DB: Tx: document + version(RECEIVED) + task(PENDING)
    DB-->>S: commit
    S-->>U: 201, versionId, taskId, RECEIVED
    W->>DB: Tx: FOR UPDATE SKIP LOCKED, lease task, version INDEXING
    DB-->>W: commit
    W->>V: chunk, embed, VectorStore.add (outside Tx)
    V-->>W: success or error
    alt success
        W->>DB: Tx: version READY, publish pointer, task SUCCEEDED
    else retry exhausted
        W->>DB: Tx: task DEAD_LETTER, version FAILED
    else retryable
        W->>DB: Tx: task RETRY_WAIT with backoff
    end
```

事务边界是刻意设计的：上传事务只包含本地关系数据；领取、完成、失败和重放各自是短事务；`VectorStore.add` 明确在这些事务之外。线程切换来自 Spring `@Scheduled` 的调度线程；向量写入可能触发远程 Embedding 调用，不能放在数据库锁中等待。

## 4. 核心知识点

### Durable index outbox

它是将“必须做的后续工作”作为一行关系数据，与业务数据在同一个本地事务写入的模式。这里的任务键为 `KNOWLEDGE_INDEX:{documentId}:{versionId}`，由表上的唯一约束保护。即使应用在 HTTP 返回后或 worker 执行前崩溃，任务仍在数据库中，重启后的 worker 可以继续领取。

它不同于本项目告警链路的 Kafka transactional outbox：本阶段的消费者和状态机都在同一模块、同一 PostgreSQL 中，任务本身就是待办事实，不需要先投递到 Kafka。未来若索引独立为外部服务，可以再加 relay，将该任务转换为消息，但不能因此丢掉数据库中的可靠状态。

### `FOR UPDATE SKIP LOCKED` 与租约

`KnowledgeIndexTaskRepository.xml` 选取 `PENDING`、到期的 `RETRY_WAIT` 或租约过期的 `RUNNING` 任务。`FOR UPDATE SKIP LOCKED` 使多个 OpsPilot 实例不会阻塞在同一行：已被一个事务锁住的任务会被其他 worker 跳过。领取后任务写入 `lease_owner` 和两分钟 `lease_expires_at`；进程崩溃没有机会回写时，租约到期后另一实例能重新领取。

锁只保护“谁获得执行权”，不保护慢速的向量调用。没有 `SKIP LOCKED` 时，多个实例会产生锁等待和吞吐下降；没有租约时，崩溃中的 `RUNNING` 任务会永久搁置。

### 数据库时钟

本地 Windows JVM 与远端 Docker 虚拟机的 PostgreSQL 时钟在真实集成测试中存在偏差。若用 `Instant.now()` 写 `next_attempt_at`，数据库的 `CURRENT_TIMESTAMP` 会认为新任务尚未到期。`KnowledgeIndexTaskStateService.databaseNow` 因此统一读取 PostgreSQL 的时间，再传入实体的 `claim`、`recordFailure`、`markSucceeded` 和 `replay`。

这使“租约两分钟”和“退避 2/4/8 秒”与领取 SQL 的时间基准一致。即使生产环境正常运行 NTP，也不应假定所有应用节点与数据库绝对同步。

### 重试、死信与显式重放

`KnowledgeIndexTaskEntity` 在领取时增加 `attemptCount`，失败后使用 `2^attemptCount` 秒退避，最大尝试次数为 3。未耗尽时状态为 `RETRY_WAIT`；耗尽后变为 `DEAD_LETTER`，版本同步变为 `FAILED`。`replay` 会清除错误和租约并将次数归零，但实体禁止对非死信任务重放。

自动重试适合短暂的 Embedding 服务抖动；死信适合配置错误、损坏文档或持续不可用的依赖。两者缺一不可：只有重试会放大故障，只有失败终止会降低短暂故障下的可用性。

### 版本发布保护

worker 可以乱序完成。`KnowledgeIndexTaskStateService.shouldPublish` 会读取逻辑文档当前指向的版本，仅当候选版本不旧于当前版本时才切换 `current_version_id`。未知当前版本也选择不覆盖，宁可暴露数据不一致而不悄悄把检索结果回退到旧文档。

本月项目尚未提供重新上传产生 `versionNo > 1` 的 API，但该保护已经针对未来版本并发索引建立。它和 `DocumentVersionStatus` 的迁移规则一起保证“向量写成功”与“对检索可见”是不同但有顺序的事实。

## 5. 关键代码讲解

`KnowledgeDocumentServiceImpl.importNew` 的关键不在于解析，而在于它的事务内最后两步：

```java
versionRepository.insert(version);
KnowledgeIndexTaskEntity task = KnowledgeIndexTaskEntity.index(document.id(), version.id());
taskRepository.insert(task);
```

没有 `vectorStore.add`。如果这两次插入中的任意一次失败，Spring 事务会一起回滚；若都提交成功，任务永远可被恢复。返回的 `chunkCount` 为 `null` 是诚实表达：切块尚未发生。

`KnowledgeIndexTaskWorker.process` 读取已领取任务后才进行如下慢操作：

```java
List<Document> chunks = chunker.chunk(...);
vectorStore.add(chunks);
stateService.complete(task.id());
```

异常由 worker 捕获后调用 `stateService.fail`。注意 `complete` 与 `fail` 不是在同一个长事务里包住 `VectorStore.add`；这保证数据库连接池不会被网络 I/O 耗尽。

`KnowledgeIndexTaskEntity.recordFailure` 先清除租约，再根据尝试次数设置 `RETRY_WAIT` 或 `DEAD_LETTER`。它返回布尔值，让状态服务只在进入死信时把对应文档版本标为 `FAILED`。

## 6. 设计取舍

当前选择是 PostgreSQL 任务表加轮询 worker，而不是直接在上传请求中同步写 pgvector，也不是立即引入 Kafka 消费者。

同步写入的优点是接口简单，调用方立即知道向量化结果；缺点是响应时间受 Embedding 服务支配，事务跨网络调用，数据库连接和锁会被慢依赖拖住，崩溃恢复也更困难。对于 OpsPilot 的知识上传路径，最终一致性可接受，因此选择异步。

Kafka 方案更适合索引服务独立部署、吞吐量很高或需要跨团队消费任务的生产系统。当前模块化单体中，让 PostgreSQL 同时保存版本和任务可减少一个一致性边界，也便于学习和演示。代价是轮询延迟约为 500ms，任务表需要后续监控和归档。

真实大型系统还可能使用分布式任务队列、可配置的并发度、动态限流、删除向量的补偿任务和独立的任务管理 UI。本阶段不提前实现这些，以免掩盖可靠任务基本语义。

## 7. 高并发、可靠性与 AI 意义

并发方面，同一任务靠任务键和 `SKIP LOCKED` 避免重复领取；不同任务可由多个实例并行处理。当前批量大小为 10、轮询间隔 500ms，是保守默认值，尚未压测，不能写入简历性能数据。

可靠性方面，上传事务和任务同提交，worker 崩溃可依赖租约恢复，失败有退避和死信，重放是显式动作。`VectorStore.add` 的底层是否对同一稳定 chunk ID 完全幂等取决于 Spring AI/pgvector 的 upsert 行为；当前通过稳定 ID 与单任务领取降低重复概率，后续可补充崩溃后重复写入的契约测试。

AI 意义在于：RAG 只检索 `READY` 的已发布版本，诊断结论引用的 `source` 是稳定 `upload://...` URI 而非瞬时上传对象。索引失败不会伪装成知识可用，避免模型在没有证据时输出貌似有依据的结论。

本阶段不涉及模型选择、提示词、熔断器或答案生成；它为后续 RAG 混合检索和 AI 诊断提供可靠的证据供给。

## 8. 问题与排查过程

实际遇到的问题如下。

1. 首轮测试先失败编译：新测试引用的任务实体、仓库、worker 和 `taskId` 尚不存在。这是预期的 RED 阶段，说明测试确实约束了异步边界。
2. Mockito 中对 `long` 参数使用 `any()`，自动拆箱 `null` 触发 NPE。修复为 `anyLong()`，并保留 worker 成功后才调用 `complete` 的测试。
3. pgvector 集成测试中任务已落库却无法领取。通过直接查询 `knowledge_index_task` 发现 `next_attempt_at <= CURRENT_TIMESTAMP` 为 false。原因是运行 Maven 的 JVM 与远端虚拟机 PostgreSQL 时钟不同。修复为 `PENDING` 立即可领取，且所有租约/退避写入使用数据库时钟。
4. 集成测试原先期望引用来源是 `runbook.md`，异步版本改为持久化的 `upload://hash/runbook.md`。这是共享内核要求的可追溯 URI，因此测试改为校验 URI 前缀与文件名尾部。

最可能的后续故障包括：Embedding 服务持续失败（检查任务的 `last_error`、尝试次数与死信状态）、某实例崩溃后任务未恢复（检查 `lease_expires_at` 和数据库时钟）、以及版本切换错误（检查 `current_version_id`、versionNo 和任务完成顺序）。

## 9. 测试与验证

实际执行命令：

```powershell
mvn -B -Dtest=KnowledgeControllerTest,KnowledgeDocumentServiceImplTest,KnowledgeIndexTaskWorkerTest,KnowledgeIndexTaskEntityTest,KnowledgeIndexTaskStateServiceTest test
mvn -B -Dtest=KnowledgeVectorStoreIntegrationTest test
mvn -B test
```

执行环境：Windows 本机使用 Dragonwell JDK 21；Testcontainers 通过 SSH 隧道连接虚拟机 Docker（CentOS Stream 9、Docker 29.3.0、约 1674MB 内存）。集成测试实际启动 Kafka、Redis 与 `pgvector/pgvector:pg17`，Flyway 成功执行至 V5。

结果：聚焦单测 9 项通过；真实 pgvector 集成测试 1 项通过；全量 Maven 测试 124 项通过、0 failure、0 error、1 项既有 skipped。集成测试证明文档先以 `RECEIVED/PENDING` 落库，手动领取后写入真实 `knowledge_chunk` 向量表，版本转 `READY`、发布指针切换并能检索到可追溯引用。

尚未验证的风险：没有在多实例下进行高并发领取压测；没有模拟 `VectorStore.add` 已成功但进程在 `complete` 前崩溃的重复写入场景；没有对死信任务重放执行真实 pgvector 集成测试。

## 10. 面试讲解

### 60 秒讲解

OpsPilot 的知识库上传没有在 HTTP 事务里直接调用 Embedding。上传时我把逻辑文档、不可变版本和索引任务一起写入 PostgreSQL，接口立即返回 `RECEIVED` 和 taskId。后台 worker 用 `FOR UPDATE SKIP LOCKED` 在短事务里领取任务并写两分钟租约，随后在事务外完成切块、Embedding 和 pgvector 写入。成功后才把版本置为 READY 并切换发布指针；失败按指数退避重试，超过三次进入死信并支持人工重放。这样既避免慢模型调用占用数据库事务，又能在应用崩溃后通过持久化任务和租约恢复，还通过版本号避免旧任务覆盖新版本。

### 常见问题

1. 为什么不用同步上传？
   同步上传会把模型网络延迟放进 HTTP 请求和数据库事务，造成连接池占用、超时和恢复困难；知识库可接受最终一致性。
2. `SKIP LOCKED` 解决什么问题？
   多个 worker 并行领取时跳过已锁定任务，避免所有实例阻塞在同一行，提升吞吐并减少重复执行。
3. 为什么还需要租约？
   行锁随领取事务提交而释放。若 worker 崩溃，任务会留在 RUNNING；租约到期让其他实例可以恢复它。
4. 为什么使用数据库时间？
   领取 SQL 用数据库 `CURRENT_TIMESTAMP` 判断到期。应用节点时钟不一致会让 Java 写入的租约或退避不准确；统一时钟避免该分布式时间 bug。
5. 死信和自动重试如何取舍？
   短暂网络故障适合退避重试，持续配置错误不应无限消耗资源，所以超过上限进入死信并要求显式重放。

追问一：向量写入成功但状态更新前崩溃怎么办？回答思路是稳定 chunk ID、任务租约重领和向量存储的幂等/upsert 契约；当前需补充真实崩溃测试。

追问二：新旧版本并行索引如何避免回退？回答思路是版本作为发布边界，完成时比较 `versionNo`，只有不旧于当前指针的候选版本可以发布。

简历可写“实现基于 PostgreSQL durable task、租约、退避死信的异步 pgvector 索引链路，并通过 Testcontainers 完成端到端验证”。不可写吞吐量、P99 或恢复时延，除非完成压测和故障实验。

## 11. 掌握检查

1. 为什么上传事务只写任务而不写向量？
2. 若 worker 在 `VectorStore.add` 后崩溃，数据库中各对象分别可能处于什么状态？
3. 移除 `SKIP LOCKED` 后，多实例领取任务会怎样？
4. 为什么 `RUNNING` 任务需要 `lease_expires_at`？
5. 为什么不能让任意失败任务直接 replay？

<details>
<summary>参考答案</summary>

1. 将外部慢调用移出事务，缩短锁与连接占用，同时靠同事务任务实现恢复。
2. 向量可能已存在，版本仍 INDEXING、任务 RUNNING；租约到期后重领，稳定 chunk ID 和幂等语义承担重复执行。
3. worker 会在同一行上等待锁，吞吐下降，可能形成连接池和调度线程堆积。
4. 事务提交后行锁释放，只有租约才能识别崩溃遗留的执行权并允许恢复。
5. 死信表示已耗尽自动重试；限制 replay 状态能避免正常运行任务被运维操作扰乱或形成无限循环。
</details>

## 12. 扩展练习

1. 难度中，预计 1 小时：新增任务查询 API，按 `PENDING/RUNNING/DEAD_LETTER` 展示 attempts、lastError 与租约。验证：MockMvc 测试和真实任务查询。
2. 难度高，预计 2 小时：模拟 worker 在向量写入后终止，验证租约过期重领不会产生重复可见结果。验证：Testcontainers + 可控 VectorStore spy。
3. 难度高，预计 2-3 小时：增加 worker 并发度与任务堆积指标，使用 Micrometer 输出领取数量、成功/失败数和任务年龄。验证：多实例或多线程压力测试。
