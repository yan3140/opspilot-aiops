# Task 11 学习报告：桌面端 AI 诊断工作台

## 5.1 阶段目标

本阶段解决的问题是：OpsPilot 已经具备告警接入、事件落库、诊断任务、证据采集、RAG、Agent 分析和 SSE 实时进度，但用户还缺一个能直接观察完整诊断链路的网页工作台。

Task 11 位于端到端链路的展示层：

1. Task 4–5 保证告警可靠进入系统。
2. Task 6–9 生成诊断任务、证据和 AI 结论。
3. Task 10 提供实时进度、详情查询和反馈接口。
4. Task 11 把这些能力组织成一个桌面端 Incident Command Center。

本阶段输入是数据库中的 `alert`、`diagnosis_task`、`diagnosis_result`、`progress_event` 等表，以及 `DiagnosisQueryService.detail(id)` 返回的详情 DTO。输出是 `/` 首页工作台、`/diagnoses/{id}` 详情页、CSS/JS 交互和页面级测试。

本阶段只做桌面网页端，不做移动端。原因是当前项目首先需要一个可演示、可讲解、信息密度足够的浏览器工作台，移动端会放到后续优化。

## 5.2 完成内容

新增或修改的关键文件：

- `docs/frontend/task-11-workbench-redesign.md`：桌面端前端完整实现方案。
- `src/main/java/com/opspilot/workbench/controller/WorkbenchController.java`：首页和详情页入口。
- `src/main/java/com/opspilot/workbench/service/WorkbenchQueryService.java`：首页工作台查询接口。
- `src/main/java/com/opspilot/workbench/service/impl/WorkbenchQueryServiceImpl.java`：首页查询实现。
- `src/main/java/com/opspilot/workbench/repository/WorkbenchQueryRepository.java`：MyBatis 查询仓储。
- `src/main/resources/mapper/workbench/WorkbenchQueryRepository.xml`：首页统计和诊断列表多表 SQL。
- `src/main/java/com/opspilot/workbench/dto/*`：首页列表、统计和查询 DTO。
- `src/main/java/com/opspilot/diagnosis/dto/DiagnosisDetailResponse.java`：扩展详情页需要的告警上下文展示字段。
- `src/main/java/com/opspilot/alert/entity/AlertEntity.java`：补充 `occurrenceCount()` 读取方法。
- `src/main/resources/templates/index.html`：桌面端 Incident Command Center 首页。
- `src/main/resources/templates/diagnosis.html`：AI 诊断详情页。
- `src/main/resources/static/app.css`：深色开发者工具风格视觉系统。
- `src/main/resources/static/diagnosis.js`：SSE 进度追加、证据高亮、反馈提交。
- `src/test/java/com/opspilot/workbench/controller/WorkbenchControllerTest.java`：工作台页面测试。
- `src/test/java/com/opspilot/diagnosis/controller/DiagnosisQueryControllerTest.java`：适配详情 DTO 变更。

核心可观察结果：

- 首页展示真实诊断队列、统计卡片、搜索/环境/状态筛选和右侧预览。
- 详情页展示告警上下文、AI 分析、根因候选、证据链、引用映射、实时进度和反馈区。
- 无 AI 结果时明确显示等待证据或尚未生成，不伪造诊断结论。
- 时间展示统一为北京时间，而不是直接暴露原始 ISO 字符串。

未包含内容：

- 移动端响应式：本阶段明确延期。
- React/Vue/Vite：当前 SSR + 原生 JS 足够支撑学习展示，减少前端构建复杂度。
- 自动执行修复：OpsPilot 当前只给人工处置建议，避免“误操作生产”的危险暗示。
- 复杂图表：Task12/13 做故障演示和可观测性时再引入更合适。

## 5.3 执行流程

首页请求流程：

1. 浏览器请求 `GET /`，可带 `service`、`environment`、`status`、`keyword` query 参数。
2. `WorkbenchController.home` 将参数封装为 `DiagnosisListQuery`。
3. `WorkbenchQueryServiceImpl.overview` 调用 `WorkbenchQueryRepository`。
4. MyBatis XML 查询统计和最近诊断列表。
5. Controller 把 `overview` 和 `query` 放入 Model。
6. Thymeleaf 渲染 `templates/index.html`。
7. 浏览器加载 `app.css`，形成桌面端工作台。

详情页请求流程：

1. 浏览器请求 `GET /diagnoses/{diagnosisId}`。
2. `WorkbenchController.diagnosis` 调用 `DiagnosisQueryService.detail(id)`。
3. `DiagnosisQueryServiceImpl` 聚合诊断任务、告警、结果、证据和进度。
4. Thymeleaf 渲染 `templates/diagnosis.html`。
5. `diagnosis.js` 从 `body[data-diagnosis-id]` 获取诊断 ID。
6. JS 建立 `EventSource('/api/v1/diagnoses/{id}/events')`。
7. 新进度事件追加到 `#progress-timeline`，并加 `is-new` 入场动效。
8. 用户点击 citation 时，高亮对应 evidence。
9. 用户提交反馈时，JS 调用 `/api/v1/diagnoses/{id}/feedback`。

```mermaid
sequenceDiagram
    participant Browser as Browser
    participant Workbench as WorkbenchController
    participant WQ as WorkbenchQueryServiceImpl
    participant Repo as WorkbenchQueryRepository XML
    participant DQ as DiagnosisQueryService
    participant SSE as DiagnosisProgressController
    participant Feedback as DiagnosisFeedbackController

    Browser->>Workbench: GET /
    Workbench->>WQ: overview(query)
    WQ->>Repo: stats + recent diagnoses
    Repo-->>WQ: WorkbenchOverview
    WQ-->>Workbench: DTO
    Workbench-->>Browser: index.html

    Browser->>Workbench: GET /diagnoses/{id}
    Workbench->>DQ: detail(id)
    DQ-->>Workbench: DiagnosisDetailResponse
    Workbench-->>Browser: diagnosis.html + diagnosis.js
    Browser->>SSE: EventSource /api/v1/diagnoses/{id}/events
    SSE-->>Browser: diagnosis-progress events
    Browser->>Feedback: POST feedback
    Feedback-->>Browser: ApiResponse
```

事务边界：Task 11 本身主要是查询和渲染，不新开写事务。反馈写入沿用 Task10 的反馈服务。线程切换：普通页面请求走 Spring MVC servlet 线程；SSE 是长连接读取进度事件；前端 JS 在浏览器事件循环中追加 DOM。

## 5.4 核心知识点

### Spring MVC 分层

Spring MVC 是本项目统一的 Web 分层方式。Controller 只处理 HTTP 参数和 Model，业务查询放在 ServiceImpl，数据库访问放在 Repository。

本阶段对应位置：

- Controller：`WorkbenchController`
- Service 接口：`WorkbenchQueryService`
- ServiceImpl：`WorkbenchQueryServiceImpl`
- Repository：`WorkbenchQueryRepository`
- Mapper XML：`WorkbenchQueryRepository.xml`

如果把 SQL 或复杂查询逻辑写在 Controller，页面会很快变成“模板脚本混合物”，后续筛选、统计、分页都难维护。

### 为什么首页使用 MyBatis XML

首页查询不是简单单表 CRUD，它需要关联 `diagnosis_task`、`alert`、`diagnosis_result` 和 `progress_event`，还要做统计、筛选和 latest progress 子查询。按项目规则，这类查询使用 MyBatis XML 更合适。

MyBatis-Plus 更适合单表 CRUD 和简单条件查询。这里如果硬用 Wrapper 拼复杂 join，可读性会明显变差，也难表达 lateral latest progress 这类 SQL。

### Thymeleaf 的角色

Thymeleaf 负责把后端 DTO 渲染为 HTML。它适合当前阶段，因为页面主要是读多写少的工作台，服务端一次渲染即可把首屏内容交给浏览器。

与 SPA 相比，SSR 的优势是更简单、更容易测试、不需要 Node 构建链。缺点是复杂交互不如 React/Vue 方便。OpsPilot 当前选择 SSR + 少量原生 JS，是“一月项目”的合适取舍。

### EventSource / SSE

EventSource 是浏览器原生的 SSE 客户端。Task10 已经提供服务端实时进度接口，Task11 的 `diagnosis.js` 只负责订阅和渲染。

需要注意：SSE 会保持 HTTP 长连接，所以用 Playwright 截图时不能等待 `networkidle`，否则会一直等不到网络空闲。本阶段视觉验证改用 `domcontentloaded` 后截图。

### 证据引用高亮

AI 结论必须关联证据。详情页中的 Citation Map 不是装饰，它让用户能从“AI 说了什么”跳回“AI 凭什么这么说”。`diagnosis.js` 使用 `data-evidence-target` 找到对应 evidence，并短暂加上 `highlight-evidence` 类。

如果没有引用高亮，用户只能看到一堆证据和一段结论，但难判断它们之间的因果关系。

## 5.5 关键代码讲解

`WorkbenchController.home` 的关键行为是把 query 参数转为查询对象，并交给 Service：

```java
var query = DiagnosisListQuery.of(service, environment, status, keyword, 24, 0);
var overview = workbenchQueryService.overview(query);
model.addAttribute("query", query);
model.addAttribute("overview", overview);
return "index";
```

这保证 Controller 不直接关心 SQL，也不关心统计如何计算。

`WorkbenchQueryServiceImpl.overview` 的关键约束是：列表为空时也要返回稳定 DTO，页面不能因为没有诊断记录而空指针。

`WorkbenchQueryRepository.xml` 中 `WorkbenchWhere` 片段集中处理筛选条件。这样统计查询和列表查询复用同一套过滤逻辑，避免首页统计和列表口径不一致。

`DiagnosisDetailResponse.AlertView` 增加 `displayCreatedAt()` 和 `displayLastSeenAt()`。格式化放在 DTO 展示层，而不是模板里硬写复杂表达式，也不污染数据库实体。

`diagnosis.js` 的关键逻辑是渐进增强：没有 JS 时页面仍能看静态结果；有 JS 时才开启 SSE、citation 高亮和反馈提交。

测试如何证明实现成立：

- `WorkbenchControllerTest` 验证首页包含统计区、诊断列表、预览区、真实诊断字段、详情链接和北京时间展示。
- 同一测试验证详情页包含 AI 分析、告警上下文、证据、引用、根因、处置建议和反馈区。
- JS 静态资源测试验证存在 `EventSource`、`is-new`、`highlight-evidence` 和 `feedback-comment`。
- Web 回归测试验证 Task11 没破坏告警接入、进度 SSE、反馈、详情查询和知识库入口。

## 5.6 设计取舍

当前方案解决的约束：

- 项目是模块化单体，前端不能引入过重的工程链。
- 用户需要快速看到端到端效果。
- 页面需要和 MVC/MyBatis 架构保持一致。
- AI 结论必须可解释，不能只展示一句话。

替代方案：React + REST API + Vite。它适合复杂交互和长期产品化，但会新增前端构建、状态管理、接口拆分和部署复杂度。当前 Task11 的核心是学习“服务端渲染 + 实时增强 + 证据型 AI 页面”，所以没有选择 SPA。

另一个替代方案：只保留简单详情页，不做首页列表。这会少写很多代码，但用户无法从系统视角查看多个诊断任务，不符合“工作台”的目标。

当前一个月项目的选择是：SSR + 原生 JS + MyBatis XML 查询。真实大型生产系统可能会使用独立前端、WebSocket/SSE 网关、权限系统、图表组件和更细的 API 层。

## 5.7 高并发、可靠性与 AI 意义

本阶段不直接引入新的并发写入机制，但它暴露并验证了前面阶段的可靠链路：

- 首页列表帮助观察诊断任务是否积压。
- 状态统计让运行中、成功、降级、失败一眼可见。
- SSE 实时进度让用户不用刷新页面就能看到诊断推进。
- AI 分析必须和 Evidence Trail / Citation Map 一起展示，减少“模型拍脑袋”的感觉。
- 无证据或无结论时显示降级文案，不伪造成功结果。

可靠性边界：

- 详情页没有做自动重试，它只展示当前查询结果。
- SSE 断线续传机制由 Task10 提供，Task11 负责消费。
- 反馈提交失败时前端显示失败状态，不假装已保存。

后续优化：

- 诊断列表可以接入 SSE 或短轮询自动刷新。
- Agent 调用侧后续需要有界线程池、超时、重试、限流和降级。
- Agent memory 与用户追问上下文需要在后续阶段设计。

## 5.8 问题与排查过程

真实遇到的问题：

1. 使用默认 shell 启动应用时失败：

   ```text
   UnsupportedClassVersionError: class file version 65.0,
   this version of the Java Runtime only recognizes up to 61.0
   ```

   原因是项目使用 JDK21 编译，但当前 shell 默认拿到 Java 17。修复方式是在启动和测试命令中显式设置 `JAVA_HOME=C:\Users\Ellen\.jdks\dragonwell-21.0.10`。

2. Maven 启动参数被错误解析：

   ```text
   Unrecognized option: --spring.kafka.listener.auto-startup=false
   ```

   原因是 Windows 下 `-Dspring-boot.run.arguments=...` 的值包含空格，需要整体作为一个参数传给 Maven。后续使用 Python `subprocess` 参数数组规避引号问题。

3. Playwright 截图详情页等待 `networkidle` 超时。

   原因是详情页会建立 SSE 长连接，网络不会进入空闲状态。验证方式改为等待 `domcontentloaded` 后短暂延迟截图。

最可能出现的后续问题：

- 首页统计和列表筛选口径不一致：检查 `WorkbenchWhere` 是否被两条 SQL 复用。
- 某些旧诊断没有 AI 结果：确认页面是否显示等待/降级文案。
- feedback 保存失败：查看浏览器 network 和 `/api/v1/diagnoses/{id}/feedback` 返回体。

## 5.9 测试与验证

实际执行命令一：

```bash
mvn -B -Dtest=WorkbenchControllerTest test
```

结果：

```text
Tests run: 4, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

实际执行命令二：

```bash
mvn -B -Dtest=WorkbenchControllerTest,DiagnosisProgressControllerTest,DiagnosisFeedbackControllerTest,DiagnosisQueryControllerTest,AlertWebhookControllerTest,KnowledgeControllerTest test
```

结果：

```text
Tests run: 15, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

真实页面验证：

```text
GET http://127.0.0.1:18080/ -> 200
GET http://127.0.0.1:18080/diagnoses/163 -> 200
```

内容检查：

- 首页包含 `Incident Command Center`、`stat-strip`、`diagnosis-list`。
- 详情页包含 `AI Analysis`、`alert-context`、`progress-timeline`、`evidence-section`、`citations-section`、`feedback-comment`。
- 浏览器截图验证首页队列和详情页布局可读。

尚未验证的风险：

- 没有做跨浏览器视觉差异测试。
- 没有做移动端，因为本阶段明确不做。
- 没有做大量诊断记录下的真实性能测试，Task14 再做压测。

## 5.10 面试讲解

60 秒讲解：

> OpsPilot 的 Task11 做的是 AI 运维诊断工作台。前面系统已经能接告警、落库、发 Kafka、采集证据、RAG 检索和调用 Agent 分析，但如果只能看日志和接口，不适合演示和排查。所以我用 Spring MVC + Thymeleaf 做了一个桌面端 Incident Command Center。首页通过 MyBatis XML 聚合 `diagnosis_task`、`alert`、`diagnosis_result` 和 `progress_event`，展示真实诊断队列和状态统计；详情页展示告警上下文、AI 总结、根因候选、证据链、引用映射、实时 SSE 进度和用户反馈。这个阶段的重点不是炫前端框架，而是把 AI 结论和证据链组织清楚，让用户能看懂系统为什么这么诊断。

面试问题：

1. 为什么首页查询不用 MyBatis-Plus Wrapper？

   因为首页是多表 join、聚合统计、latest progress 子查询和动态筛选，属于复杂 SQL。XML 更清晰，也更容易保证统计和列表复用同一套 where 条件。

2. 为什么不用 React？

   当前阶段页面主要是服务端渲染和少量实时增强，Thymeleaf + 原生 JS 足够。引入 React 会增加构建链和状态管理复杂度，不符合本阶段学习重点。

3. SSE 在页面里解决什么问题？

   它让诊断进度可以实时追加到 timeline，用户不用刷新页面。服务端持续推送 `diagnosis-progress` 事件，前端用 EventSource 接收。

4. AI 结论为什么要展示 Evidence Trail 和 Citation Map？

   因为 AIOps 诊断不能只给一句模型结论，必须让用户看到指标、日志或知识库证据，并能从 citation 找回证据来源，降低幻觉风险。

5. Controller 里为什么不写查询逻辑？

   MVC 要保持职责清晰。Controller 只处理 HTTP 和 Model，查询编排放 ServiceImpl，SQL 放 Repository/XML。这样后续分页、筛选、缓存和测试都更容易。

追问：

- 如果诊断任务很多，首页会不会慢？

  当前只取 24 条最近诊断，统计也由数据库聚合。后续可加分页、索引、缓存和列表自动刷新压测，具体性能数据要等 Task14 实测。

- SSE 断线怎么办？

  Task10 已经设计事件序号和断线续传能力。Task11 前端当前消费实时流，后续可以在前端补 `Last-Event-ID` 和可见状态提示。

简历数据：

- 可以写：实现了基于 Spring MVC/Thymeleaf 的 AI 诊断工作台，支持真实诊断列表、SSE 实时进度、证据链与反馈。
- 暂时不要写：吞吐量、延迟、准确率、并发连接数。这些必须等 Task14 实测。

## 5.11 掌握检查

1. 为什么首页列表查询适合用 MyBatis XML，而不是 MyBatis-Plus Wrapper？
2. 如果去掉 Citation Map，只保留 AI summary，会损失什么？
3. 为什么 Playwright 不能用 `networkidle` 等待 SSE 页面？
4. 如果 Controller 直接拼 SQL，后续会出现哪些维护问题？
5. 如果某条诊断没有 AI 结果，页面应该怎么展示才诚实？

参考答案：

1. 因为它是多表 join、聚合、动态筛选和 latest 子查询，XML 可读性更强。
2. 用户无法把结论追溯到证据，AI 解释性和可信度下降。
3. SSE 长连接会持续存在，网络不会空闲。
4. Controller 会变臃肿，测试困难，也破坏 MVC 分层。
5. 显示等待证据或尚未生成，不能伪造成成功结论。

## 5.12 扩展练习

1. 难度：中，预计 1 小时。给首页列表加分页，并为 `created_at`、`status`、`service` 设计索引验证查询计划。
2. 难度：中，预计 1.5 小时。让首页通过 SSE 或短轮询自动刷新运行中任务状态。
3. 难度：高，预计 3 小时。为详情页添加一个只读指标趋势小图，但必须保证证据来源仍可追溯。
