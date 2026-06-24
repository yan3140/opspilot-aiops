# Task 01：工程引导、启动类与基础配置

## 1. 阶段目标

本阶段解决的问题是：把只有设计文档的仓库变成一个能够解析依赖、编译、加载 Spring ApplicationContext 并产出可执行 JAR 的 Java 工程。

它位于完整告警诊断链路的最前端。后续告警接入、Redis 去重、Kafka 削峰、RAG 检索和 AI 诊断都依赖一个稳定的构建系统与 Spring Boot 运行时。如果工程版本、自动配置或测试上下文在最开始就不稳定，后续每个 Task 都会把基础问题误判为业务问题。

本阶段的输入是：

- `AGENTS.md` 中的协作、TDD 和完成门槛；
- 架构设计中指定的 Java 21、Spring Boot 4 和 Spring AI 2；
- 实施计划 Task 1 给出的文件、命令与预期结果；
- 本机 Alibaba Dragonwell JDK 21.0.10。

本阶段的输出是：

- Maven 工程描述；
- Spring Boot 启动类；
- 默认应用配置；
- Spring 上下文启动测试；
- 可执行 Spring Boot JAR；
- 本学习报告。

本阶段不依赖任何已完成的业务 Task，因为它是 Task 1。它也不启动 PostgreSQL、Redis、Kafka 或模型服务。

## 2. 完成内容

关键文件如下：

- `pom.xml`：锁定 Java 21、Spring Boot 4.0.0 和 Spring AI 2.0.0，并声明后续阶段需要的基础依赖。
- `.gitignore`：排除 Maven 构建产物、IDE 文件、`.env`、日志和本地上传目录。
- `src/main/java/com/opspilot/OpsPilotApplication.java`：Spring Boot 唯一应用入口。
- `src/main/resources/application.yml`：应用名、默认 profile、虚拟线程、Actuator 暴露范围、优雅停机以及未接入 AI 能力的默认关闭策略。
- `src/test/java/com/opspilot/OpsPilotApplicationTest.java`：验证 Spring Boot 能找到启动配置并成功创建 ApplicationContext。

可观察结果：

- Maven 能解析计划指定的 Spring Boot 4.0.0 和 Spring AI 2.0.0。
- 测试日志显示应用使用 Java 21.0.10.0.10 启动。
- 默认 profile 为 `local`。
- Actuator 暴露 `health`、`info`、`prometheus` 三个端点。
- Maven 能生成 `target/opspilot-aiops-0.0.1-SNAPSHOT.jar`，并由 Spring Boot Maven Plugin 重新打包为可执行 JAR。

未包含的内容：

- 没有创建 `compose.yaml`、数据库迁移或 Testcontainers 集成测试，因为它们属于 Task 2。
- 没有实现任何告警领域类型或 API，因为它们属于 Task 3 和 Task 4。
- 没有配置真实 OpenAI API Key。密钥不能写入仓库，且 AI 编排属于 Task 9。
- 没有声称系统已经连接 PostgreSQL、Redis、Kafka 或模型服务。

## 3. 执行流程

一次 `mvn test` 的真实流程如下：

1. Maven 读取 `pom.xml`，继承 Spring Boot Parent，并通过 BOM 确定受管理依赖版本。
2. Maven Compiler Plugin 使用 `--release 21` 编译启动类和测试类。
3. Maven Surefire Plugin 启动 JUnit Platform。
4. `@SpringBootTest` 从测试所在包 `com.opspilot` 向上搜索 `@SpringBootConfiguration`。
5. Spring 找到 `OpsPilotApplication` 上的 `@SpringBootApplication`。
6. Spring Boot 读取 `application.yml`，将 `local` 作为默认 profile，并应用虚拟线程、Actuator 和 AI 开关配置。
7. 测试属性排除 DataSource 自动配置，使 Task 1 不依赖尚未创建的数据库环境。
8. Spring 完成 ApplicationContext 创建，`contextLoads()` 通过。

```mermaid
sequenceDiagram
    participant M as Maven
    participant S as Surefire/JUnit
    participant T as SpringBootTest
    participant A as OpsPilotApplication
    participant C as ApplicationContext

    M->>M: 解析 Parent、BOM 与依赖
    M->>S: 编译后启动测试
    S->>T: 执行 contextLoads
    T->>A: 搜索 @SpringBootConfiguration
    A->>C: 触发自动配置与配置文件加载
    C-->>T: 上下文创建成功
    T-->>S: 1 个测试通过
    S-->>M: BUILD SUCCESS
```

本阶段没有数据库事务、消息投递、业务线程切换、网络 API 调用或模型调用。依赖解析阶段会访问 Maven 镜像仓库，这是唯一外部网络行为。Spring 测试内部启用了 Java 21 虚拟线程配置，但当前没有业务任务提交到虚拟线程执行器。

## 4. 核心知识点

### 4.1 Maven Parent 与 BOM

直觉上，Parent 和 BOM 都在帮助项目避免给每个依赖手写版本，但职责不同。

Spring Boot Parent 不仅提供依赖版本，还提供 Maven 插件版本、Java 编译参数、资源处理和 Spring Boot 打包约定。项目通过：

```xml
<parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>4.0.0</version>
</parent>
```

获得整套构建默认值。

Spring AI BOM 只负责一组 Spring AI 组件的版本一致性。`spring-ai-starter-model-openai`、`spring-ai-starter-vector-store-pgvector` 和 `spring-ai-tika-document-reader` 因此不需要分别写版本。

如果不使用 BOM，各模块可能落到不兼容版本，例如 starter 使用 2.0.0，而某个 vector store 模块仍是旧版本，最终产生类缺失或方法签名不一致。

Parent 与 BOM 的区别是：Parent 是一个项目只能直接继承一个的构建父级；BOM 可以在 `dependencyManagement` 中导入多个，专注管理依赖版本。

### 4.2 Spring Boot 自动配置

`@SpringBootApplication` 是三个核心注解的组合：

- `@SpringBootConfiguration`：声明这是 Boot 应用的主配置源；
- `@EnableAutoConfiguration`：根据 classpath、配置属性和已有 Bean 决定加载哪些配置；
- `@ComponentScan`：从 `com.opspilot` 开始扫描组件。

本项目把启动类放在顶层包 `com.opspilot`，因此未来的 `alert`、`event`、`diagnosis` 等子包都会自然进入扫描范围。如果把启动类放到 `com.opspilot.bootstrap`，默认扫描将无法覆盖同级业务包，除非额外指定扫描路径。

自动配置不是“看到依赖就无条件创建所有 Bean”。它通过 `@ConditionalOnClass`、`@ConditionalOnProperty`、`@ConditionalOnMissingBean` 等条件判断。本阶段真实遇到的 OpenAI 与 pgvector 失败，正好证明 classpath 和属性会直接改变上下文结构。

### 4.3 配置层级与 profile

`application.yml` 是所有环境共享的基础配置。`spring.profiles.default=local` 表示：没有显式激活 profile 时使用 `local`，但显式设置 `SPRING_PROFILES_ACTIVE` 或命令行参数仍可覆盖它。

配置优先级的简化理解是：

1. `application.yml` 提供默认值；
2. `application-{profile}.yml` 提供环境覆盖；
3. 环境变量和命令行参数提供部署时覆盖；
4. 测试注解中的 properties 可以为单次测试覆盖配置。

Task 1 测试利用最后一层排除了 DataSource 自动配置。Task 2 将创建 `application-local.yml`，提供真实本地基础设施连接参数。

### 4.4 测试上下文

`@SpringBootTest` 不是普通单元测试。它会加载接近真实应用的完整 Spring 上下文，因此能发现：

- 启动类缺失；
- 自动配置条件不满足；
- Bean 依赖缺失；
- 配置文件无法绑定；
- classpath 版本不兼容。

它的成本是启动较慢。本阶段单个测试约需要数秒，不能用它代替所有细粒度单元测试。后续领域算法，例如告警指纹，应使用不启动 Spring 的快速单元测试。

### 4.5 Java 21 虚拟线程

`spring.threads.virtual.enabled=true` 告诉 Spring Boot 优先使用 Java 虚拟线程支持。虚拟线程适合大量阻塞式 I/O 任务，因为线程等待网络或数据库时不会长期占用一个昂贵的平台线程。

本阶段只是打开框架能力，没有证明系统获得了更高吞吐，也没有进行并发测试。虚拟线程不能自动解决数据库连接池、Kafka 分区数、模型并发额度等下游瓶颈。

### 4.6 默认关闭未配置的 AI 能力

引入 OpenAI starter 后，Spring AI 2.0 默认会尝试自动配置多个模型类型。没有凭据时，上下文会在创建模型 Bean 时失败。项目没有使用假 API Key，而是在基础配置中把尚未实现的模型选择设为 `none`。

同理，pgvector starter 在 `spring.ai.vectorstore.type` 未设置时默认匹配 pgvector。Task 1 尚无 `JdbcTemplate`，所以基础配置将 vector store 类型设为 `none`。

这是“默认安全、按阶段显式启用”的策略。Task 8 和 Task 9 必须在具备数据库、Embedding 和模型配置后显式启用相应能力。

## 5. 关键代码讲解

### 5.1 启动入口

`src/main/java/com/opspilot/OpsPilotApplication.java` 中真正决定行为的是：

```java
@SpringBootApplication
public class OpsPilotApplication {
    public static void main(String[] args) {
        SpringApplication.run(OpsPilotApplication.class, args);
    }
}
```

类所在包决定默认组件扫描根。`SpringApplication.run` 创建 Environment、读取配置、建立 ApplicationContext、执行自动配置并启动内嵌 Web Server。测试不直接调用 `main`，而是使用同一配置类建立测试上下文。

### 5.2 上下文测试

`src/test/java/com/opspilot/OpsPilotApplicationTest.java` 使用：

```java
@SpringBootTest(properties = {
    "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration"
})
```

排除 DataSource 的原因不是数据库不重要，而是 Task 2 才负责提供数据库配置与 schema。若 Task 1 强行连接本地数据库，测试结果会依赖开发机状态，无法证明“纯工程骨架能够加载”。

测试先在没有启动类时运行，得到 `Unable to find a @SpringBootConfiguration`。加入启动类后，Spring 能找到 `OpsPilotApplication`。这条红—绿证据说明测试确实保护了启动入口，而不是写完代码后立即通过的装饰性测试。

### 5.3 基础配置

`application.yml` 中：

- `spring.application.name=opspilot` 进入日志和可观测性标识；
- `spring.profiles.default=local` 给开发环境一个明确默认值；
- `spring.threads.virtual.enabled=true` 开启 Java 21 虚拟线程支持；
- Actuator 仅暴露 `health`、`info`、`prometheus`；
- `server.shutdown=graceful` 允许服务停止时等待正在处理的请求；
- AI model 和 vector store 默认关闭，避免无凭据、无数据库时创建不完整 Bean。

## 6. 设计取舍

### 当前方案

采用单 Maven 模块、按业务能力分包的模块化单体。现在只有一个启动类和一个上下文测试，后续模块继续放入 `com.opspilot` 子包。

它满足一个月项目的关键约束：

- 构建与部署简单；
- Spring Bean 之间可以使用进程内调用；
- 测试和故障演示更容易整体启动；
- 仍可通过包边界、application service 和 ArchUnit 保持模块边界。

### 替代方案：Maven 多模块

可以为 alert、event、diagnosis、knowledge 分别创建 Maven module。优点是编译级依赖边界更强，缺点是早期配置量大、跨模块测试和 Spring Boot 打包更复杂，而且当前业务边界还会在实现中继续校准。

本阶段选择单模块，不代表大型生产系统永远不拆分。真实大型系统可能在团队规模、独立发布频率或资源隔离需求出现后，先拆 Maven 模块，再评估是否拆服务。

### 替代方案：Spring Initializr 生成工程

Initializr 可以快速生成骨架，但本 Task 需要明确验证固定版本、依赖坐标与失败过程。手工维护 `pom.xml` 更便于学习 BOM、starter 和插件职责，也能避免生成计划外文件。

### 成本和边界

- 完整上下文测试速度比纯单元测试慢。
- classpath 中提前加入后续依赖，会让自动配置提前介入，所以必须控制默认开关。
- 默认关闭 AI 意味着后续阶段必须明确启用并提供安全的外部配置，否则能力不会自动出现。

## 7. 高并发、可靠性与 AI 意义

### 高并发

本阶段只启用了虚拟线程配置，没有实现接入限流、背压、Redis 去重、Kafka 削峰或模型并发保护，也没有性能测试。不能据此声称任何 QPS 或延迟数据。

### 可靠性

`server.shutdown=graceful` 为后续可靠停机提供基础，但目前没有验证停机期间的请求、事务或消息处理行为。依赖版本锁定与启动测试降低了“开发机能运行、其他环境不能运行”的风险。

### AI

AI starter 已进入依赖图，但所有模型和 VectorStore 默认关闭。这个选择避免：

- 为通过测试而伪造 API Key；
- 应用启动时意外访问外部模型；
- 在数据库未准备好时创建 pgvector Bean；
- 把“依赖存在”误认为“AI 能力已实现”。

RAG、引用、幻觉控制和模型成本本阶段不涉及。

### 可观测性

Actuator 已暴露 `health`、`info` 和 `prometheus` 入口，但尚未定义 OpsPilot 自有业务指标，也没有配置 OpenTelemetry Collector 或 Grafana。业务可观测性属于 Task 13。

## 8. 问题与排查过程

### 问题 1：默认 Java 是 17

症状：`java -version` 显示 Temurin 17，而 `pom.xml` 锁定 Java 21。

排查：检查 IDE 截图和本机 `.jdks`，找到 `C:\Users\Ellen\.jdks\dragonwell-21.0.10`，分别运行 `java -version` 和 `javac -version`。

修复：每条 Maven 验证命令仅在当前 PowerShell 进程中设置 `JAVA_HOME` 和 `Path`，没有修改系统全局 Java。

### 问题 2：Testcontainers 2 模块坐标变化

症状：第一次 `dependency:go-offline` 报告 `postgresql`、`kafka`、`junit-jupiter` 缺少版本。

排查：读取本地下载的 `testcontainers-bom-2.0.2.pom`，确认 BOM 管理的实际 artifactId 为：

- `testcontainers-postgresql`
- `testcontainers-kafka`
- `testcontainers-junit-jupiter`

修复：只修正 artifactId，保持 Testcontainers 2.0.2，不降低 Spring Boot 或 Spring AI 主版本。

### 问题 3：依赖下载超时

症状：第二次 `dependency:go-offline` 超过 180 秒工具时限。

排查：确认 Java 下载进程已经结束，并检查没有不一致的工作区变更。

修复：使用更长超时时间重跑相同命令。缓存已建立后，命令在 2.806 秒内完成并返回 `BUILD SUCCESS`。

### 问题 4：OpenAI 自动配置要求凭据

症状：加入启动类后的第一次 GREEN 运行失败，`openAiSdkAudioSpeechModel` 提示必须提供 credential、apiKey 或 adminApiKey。

排查：读取 Spring AI 依赖 JAR 内的 `spring-configuration-metadata.json`，确认 `spring.ai.model.*` 是模型选择开关。

修复：默认将尚未接入的 chat、embedding、image、moderation、speech 和 transcription 设为 `none`。没有添加假密钥。

### 问题 5：pgvector 自动配置缺少 JdbcTemplate

症状：关闭模型后，测试继续失败，`PgVectorStoreAutoConfiguration` 缺少 `JdbcTemplate`。

排查：使用 `javap -v` 检查自动配置类，确认其条件是：

- 属性名 `spring.ai.vectorstore.type`
- 期望值 `pgvector`
- `matchIfMissing=true`

修复：基础配置将 vector store 类型设为 `none`。Task 2 和 Task 8 准备好数据库与 Embedding 后再显式启用。

## 9. 测试与验证

使用的 JDK：

```text
Alibaba Dragonwell 21.0.10.0.10
```

实际命令与结果：

1. `mvn -B -U dependency:go-offline`
   - 第一次：失败，Testcontainers 2 旧 artifactId 不受 BOM 管理。
   - 第二次：工具超时，不能据此判定构建结果。
   - 修正坐标并重跑：`BUILD SUCCESS`，总耗时 2.806 秒。

2. `mvn -B -Dtest=OpsPilotApplicationTest test`（RED）
   - 结果：`BUILD FAILURE`。
   - Tests run: 1，Failures: 0，Errors: 1，Skipped: 0。
   - 预期错误：无法找到 `@SpringBootConfiguration`。

3. `mvn -B -Dtest=OpsPilotApplicationTest test`（GREEN 调试）
   - 第一次：失败，OpenAI speech model 缺少凭据。
   - 第二次：失败，pgvector 缺少 `JdbcTemplate`。
   - 第三次：`BUILD SUCCESS`。
   - Tests run: 1，Failures: 0，Errors: 0，Skipped: 0。

4. `mvn -B test`
   - 结果：`BUILD SUCCESS`。
   - Tests run: 1，Failures: 0，Errors: 0，Skipped: 0。

5. `mvn -B -DskipTests package`
   - 结果：`BUILD SUCCESS`。
   - 生成可执行 JAR。
   - 测试按命令明确跳过；该命令只验证编译和打包，不替代前一条测试命令。

测试保护的行为：

- Maven 使用 Java 21 编译；
- Spring 能定位应用主配置；
- 默认配置可以在没有数据库和模型凭据时加载；
- Actuator 端点配置可以进入上下文；
- 应用可以被 Spring Boot 插件打包。

尚未验证的风险：

- 尚未验证真实进程监听端口后的 HTTP health 响应；
- 尚未验证数据库、Redis、Kafka、Flyway 和 pgvector；
- 尚未验证 graceful shutdown 的在途请求处理；
- 尚未验证 AI 配置启用后的模型连接；
- 尚未验证任何性能指标。

## 10. 面试讲解

### 60 秒项目讲解

OpsPilot 的第一阶段先建立了 Java 21、Spring Boot 4.0.0 和 Spring AI 2.0.0 的模块化单体骨架。我用 Spring Boot Parent 管理构建插件和基础依赖，用 Spring AI BOM 保证 AI 模块版本一致，并通过 `@SpringBootTest` 做测试先行：测试最初因为缺少 `@SpringBootConfiguration` 失败，加入最小启动类后才进入绿色。过程中还发现 Spring AI 2 默认会自动创建 OpenAI 模型和 pgvector store，所以没有用假密钥绕过，而是把未接入能力默认设为 `none`，后续阶段具备数据库和安全配置后再显式启用。目前能证明的是依赖可解析、上下文可加载、Actuator 基础端点已配置、可执行 JAR 可生成；基础设施和性能尚未验证。

### 问题 1：为什么同时使用 Spring Boot Parent 和 Spring AI BOM？

参考回答：Boot Parent 除了管理依赖，还管理 Maven 插件和构建默认值；Spring AI BOM 管理 Spring AI 模块之间的版本一致性。两者职责互补。项目只能直接继承一个 Parent，但可以导入多个 BOM。

### 问题 2：`@SpringBootTest` 与普通单元测试有什么区别？

参考回答：`@SpringBootTest` 创建完整或接近完整的 Spring ApplicationContext，适合验证自动配置、Bean 依赖和配置绑定，但启动慢。像告警指纹这种纯算法应使用快速单元测试，不能所有测试都启动 Spring。

### 问题 3：为什么启动类放在 `com.opspilot`？

参考回答：`@SpringBootApplication` 默认从所在包向下扫描。放在顶层包可以覆盖 `alert`、`event`、`diagnosis` 等子模块，避免手写宽泛的 `scanBasePackages`，也让包层级反映模块边界。

### 问题 4：为什么不在测试里填一个假的 OpenAI API Key？

参考回答：假 Key 只会让 Bean 创建看似成功，却把外部调用失败推迟到运行时，而且容易形成错误的密钥管理习惯。当前阶段还没有 AI 编排，所以默认关闭模型，后续通过环境变量或安全配置显式启用。

### 问题 5：打开虚拟线程是否意味着系统已经具备高并发能力？

参考回答：不是。虚拟线程降低阻塞式 I/O 的线程成本，但系统吞吐仍受数据库连接池、Redis、Kafka 分区、模型并发和下游限额约束。必须等 Task 14 实际压测后才能给出性能数字。

### 追问 1：如果不用 Spring Boot Parent，只导入 BOM 可以吗？

回答思路：可以，但需要自己管理 compiler、surefire、resources、Spring Boot plugin 等插件版本和配置。企业已有统一 Parent 时常这样做；当前学习项目选择 Boot Parent 以减少无关构建配置。

### 追问 2：为什么测试只排除 DataSource，而不是把所有自动配置都排除？

回答思路：测试目标是验证真实应用骨架，排除过多会降低发现配置冲突的能力。DataSource 明确属于 Task 2 且当前没有替代实现，所以只排除它；AI 和 vector store 则通过应用的默认安全配置控制。

### 简历数据边界

现在可以写：

- 使用 Java 21、Spring Boot 4 和 Spring AI 2 搭建模块化单体工程；
- 建立 Maven BOM、自动配置控制和 Spring 上下文测试；
- 实现默认关闭未配置 AI/VectorStore 的安全启动策略。

现在不能写：

- 1,000 QPS、P95 小于 100 ms；
- 告警抑制率；
- Kafka 投递可靠性；
- RAG 命中率或引用准确率；
- AI 诊断准确率。

这些必须等待对应 Task 的自动化测试和实测报告。

## 11. 掌握检查

1. Spring Boot Parent 与 Spring AI BOM 分别解决什么问题？
2. `@SpringBootTest` 如何找到 `OpsPilotApplication`？
3. 为什么本阶段测试要排除 DataSource 自动配置？
4. 如果移除 `spring.ai.vectorstore.type=none`，当前测试会发生什么？
5. 虚拟线程已经启用，为什么仍不能声称高并发指标？

<details>
<summary>参考答案</summary>

1. Parent 管理构建与 Boot 依赖默认值；Spring AI BOM 管理 AI 模块版本一致性。
2. 测试类位于 `com.opspilot`，Spring 从该包向上搜索带 `@SpringBootConfiguration` 的类，找到同包的启动类。
3. Task 2 才提供数据库和迁移；排除后可以单独验证工程与通用自动配置。
4. pgvector 自动配置默认匹配并尝试创建 `VectorStore`，但 DataSource 被测试排除，没有 `JdbcTemplate`，上下文加载失败。
5. 虚拟线程只改变线程调度成本，数据库连接、消息分区和模型额度仍可能成为瓶颈，且当前没有压测。

</details>

## 12. 扩展练习

以下练习不自动加入项目范围。

### 练习 1：观察配置覆盖顺序

- 难度：简单
- 预计时间：20 分钟
- 内容：分别通过 `application.yml`、环境变量和测试 properties 设置应用名，观察最终日志值。
- 验证方式：记录三次启动日志并解释优先级。

### 练习 2：比较上下文测试与纯单元测试耗时

- 难度：简单
- 预计时间：20 分钟
- 内容：新增一个不加载 Spring 的 JUnit 测试，与 `OpsPilotApplicationTest` 比较耗时。
- 验证方式：使用 Maven 测试报告中的 elapsed time。

### 练习 3：检查自动配置条件

- 难度：中等
- 预计时间：40 分钟
- 内容：使用 `--debug` 或 `ConditionEvaluationReport` 观察 pgvector 自动配置在 `type=none` 与 `type=pgvector` 下的匹配差异。
- 验证方式：保存关键条件报告，并解释 `matchIfMissing=true` 的影响。
