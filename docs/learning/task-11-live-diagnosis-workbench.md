# Task 11 学习报告：简洁诊断工作台

## 5.1 阶段目标

本阶段解决的问题是：OpsPilot 已经有告警接入、可靠事件、诊断任务、证据采集、RAG 检索、Agent 诊断、SSE 进度流和详情 API，但还缺一个能给人看的工作台。没有页面时，演示只能靠 curl、数据库查询和测试日志；这对学习和求职展示都不直观。

Task 11 位于完整链路的展示层：

1. Task 4–5 保证告警可靠进入系统。
2. Task 6–9 负责诊断任务、证据、RAG 和 Agent 结论。
3. Task 10 提供实时进度、详情查询和反馈 API。
4. Task 11 用服务端渲染页面把这些能力组织成“用户能看懂”的工作台。

本阶段输入是 `DiagnosisQueryService.detail` 返回的 `DiagnosisDetailResponse`，以及 Task 10 的 SSE `/api/v1/diagnoses/{id}/events`；输出是首页、诊断详情页、404 页面和少量原生 JavaScript 交互。

## 5.2 完成内容

新增或修改的关键文件：

- `pom.xml`：新增 `spring-boot-starter-thymeleaf`。
- `src/main/java/com/opspilot/workbench/controller/WorkbenchController.java`：工作台页面入口。
- `src/main/resources/templates/index.html`：首页工作台壳。
- `src/main/resources/templates/diagnosis.html`：诊断详情页。
- `src/main/resources/templates/error/404.html`：未知诊断的 404 页面。
- `src/main/resources/static/app.css`：苹果风格的极简视觉系统。
- `src/main/resources/static/diagnosis.js`：原生 `EventSource` 订阅进度流，原生 `fetch` 提交反馈。
- `src/test/java/com/opspilot/workbench/controller/WorkbenchControllerTest.java`：页面 smoke test。

本阶段没有引入 Node、React、Vue、Vite 或前端打包链。原因是当前项目优先做可演示纵向闭环，页面复杂度还不需要 SPA；服务端渲染更小巧，也更符合“模块化单体 + 学习项目”的阶段目标。

首页目前是工作台外壳与最近诊断容器，暂未接入分页列表 API。诊断详情页已经渲染状态、时间线、证据、引用、根因候选、处置建议和反馈入口。

## 5.3 执行流程

打开首页：

1. 浏览器请求 `GET /`。
2. `WorkbenchController.home` 设置 `pageTitle`。
3. Thymeleaf 渲染 `templates/index.html`。
4. 浏览器加载 `/app.css`。
5. 用户看到极简工作台壳和最近诊断容器。

打开诊断详情页：

1. 浏览器请求 `GET /diagnoses/{diagnosisId}`。
2. `WorkbenchController.diagnosis` 调用 `DiagnosisQueryService.detail(diagnosisId)`。
3. 如果诊断存在，Thymeleaf 渲染 `templates/diagnosis.html`。
4. 页面把 `diagnosisId` 写入 `body[data-diagnosis-id]`。
5. 浏览器加载 `/diagnosis.js`。
6. `diagnosis.js` 创建 `EventSource('/api/v1/diagnoses/{id}/events')`。
7. 后端每产生一条进度事件，前端把它追加到 `#progress-timeline`。
8. 用户点击“有帮助/无帮助”，前端用 `fetch` 调用 Task 10 的反馈 API。
9. 如果诊断不存在，Controller 返回 `templates/error/404.html`，HTTP 状态为 404。

```mermaid
sequenceDiagram
    participant Browser as Browser
    participant Page as WorkbenchController
    participant Query as DiagnosisQueryService
    participant Template as Thymeleaf
    participant SSE as DiagnosisProgressController
    participant Feedback as DiagnosisFeedbackController

    Browser->>Page: GET /diagnoses/{id}
    Page->>Query: detail(id)
    Query-->>Page: DiagnosisDetailResponse
    Page->>Template: render diagnosis.html
    Template-->>Browser: HTML + CSS + diagnosis.js
    Browser->>SSE: EventSource /api/v1/diagnoses/{id}/events
    SSE-->>Browser: diagnosis-progress events
    Browser->>Feedback: POST /api/v1/diagnoses/{id}/feedback
    Feedback-->>Browser: ApiResponse
```

线程切换方面，页面首屏是普通 Spring MVC 请求；SSE 是浏览器保持的长连接；反馈是独立的 POST 请求。

## 5.4 核心知识点

### Thymeleaf 是什么

Thymeleaf 是 Java 生态中常用的服务端模板引擎。Controller 返回模板名，模板中通过 `th:text`、`th:each`、`th:href` 等属性把后端 Model 渲染成 HTML。

本项目选择 Thymeleaf，是因为 Task 11 只需要轻量工作台，不需要复杂前端状态管理。它让页面可以直接消费后端 DTO，避免引入 Node 构建系统和前后端分离部署复杂度。

### 服务端渲染和前端 SPA 的区别

服务端渲染的首屏 HTML 由后端生成，浏览器拿到后就能展示。SPA 通常先加载 JavaScript bundle，再调用 API 拉数据。Task 11 选择服务端渲染，优点是简单、稳定、便于测试；缺点是复杂交互能力不如 SPA。

当前项目的策略是：首屏结构服务端渲染，实时进度和反馈用一点原生 JS 增强。这叫渐进增强：没有 JavaScript 时页面仍能看基础诊断详情，有 JavaScript 时获得实时更新。

### EventSource 在页面中的作用

Task 10 已经提供 SSE API。Task 11 的 `diagnosis.js` 只负责连接它：

- 从 `body.dataset.diagnosisId` 读取诊断 ID。
- 创建 `new EventSource('/api/v1/diagnoses/{id}/events')`。
- 监听 `diagnosis-progress` 事件。
- 把新事件追加到时间线。

这样前端没有重新实现诊断状态机，只是展示服务端事实。

### 为什么状态色只能辅助

计划要求“状态色仅作辅助，文本始终显示”。这是可访问性要求。只用绿色、红色、橙色表达状态，对色弱用户不友好，也不利于屏幕阅读器。Task 11 中状态 badge 既有颜色，也有 `SUCCEEDED`、`DEGRADED`、`FAILED` 等文本。

### 苹果风格如何落到代码

这里没有照搬 Apple 品牌，而是提炼几个可执行规则：

- 大留白，少边框。
- 白色半透明卡片和柔和阴影。
- 圆角使用较大半径。
- 蓝色只作为行动点缀。
- 信息密度克制，先让用户知道“现在发生了什么”。
- 移动端单列显示，不堆复杂栅格。

这和 VoltAgent `awesome-design-md` 的思路一致：先把视觉系统拆成颜色、间距、层级、组件节奏，再落到页面实现中。

## 5.5 关键代码讲解

`WorkbenchController` 是标准 MVC 页面 Controller：

```java
@GetMapping("/diagnoses/{diagnosisId}")
public String diagnosis(@PathVariable Long diagnosisId, Model model, HttpServletResponse response) {
    try {
        model.addAttribute("detail", diagnosisQueryService.detail(diagnosisId));
        return "diagnosis";
    } catch (ResourceNotFoundException exception) {
        response.setStatus(HttpServletResponse.SC_NOT_FOUND);
        model.addAttribute("message", exception.getMessage());
        return "error/404";
    }
}
```

关键点是 Controller 不查数据库、不拼业务规则，只调用 `DiagnosisQueryService`。未知诊断返回页面版 404，而不是 JSON `ApiResponse`，因为这是浏览器页面请求。

`diagnosis.html` 的核心结构是“首屏概要 + 网格卡片”：

```html
<body th:attr="data-diagnosis-id=${detail.diagnosisId()}">
...
<ol id="progress-timeline" class="timeline">
    <li th:each="event : ${detail.progress()}">
        ...
    </li>
</ol>
```

`data-diagnosis-id` 给前端脚本提供最小上下文。模板渲染已有历史进度，脚本只追加后续实时事件。

`diagnosis.js` 的核心：

```javascript
const source = new EventSource(`/api/v1/diagnoses/${diagnosisId}/events`);
source.addEventListener("diagnosis-progress", appendProgress);
```

它没有任何框架依赖。反馈提交同样用浏览器原生 `fetch`，并把 session ID 保存在 `localStorage`，与 Task 10 的 `(diagnosis_task_id, session_id)` 幂等约束配合。

测试 `WorkbenchControllerTest` 验证三个用户可观察行为：

1. `/` 返回 200，并包含 `diagnosis-list` 容器。
2. `/diagnoses/42` 返回 200，并包含状态、时间线、证据、引用、根因和建议区域。
3. `/diagnoses/404` 返回 404 页面，并显示错误信息和“返回工作台”。

## 5.6 设计取舍

当前方案：Spring MVC + Thymeleaf + 原生 JavaScript。

替代方案一：React/Vue SPA。优点是前端交互能力强、组件生态丰富；缺点是需要 Node 构建链、前端路由、状态管理和部署资源。当前项目更需要快速形成可演示闭环，所以暂不引入。

替代方案二：纯 JSON API + Postman/curl 演示。它适合后端调试，但不适合向面试官展示“完整产品体验”。

替代方案三：WebFlux + SSE 页面。Task 10 已讨论过，当前系统主体是 MVC + MyBatis，同步模型更一致；为了一个页面阶段切换响应式栈，成本高于收益。

当前方案的成本和边界：

- 页面交互适合轻量增强，不适合复杂图表编辑器。
- 首页还没有真实分页列表 API。
- 详情页依赖后端 DTO 结构，如果 DTO 变化，模板也要同步调整。
- 多语言、深色模式、复杂筛选不在本阶段范围。

## 5.7 高并发、可靠性与 AI 意义

高并发方面，Task 11 本身不新增后端重计算，只读取 Task 10 的详情 API 和 SSE API。页面层不要轮询详情接口，避免给数据库增加无谓压力。

可靠性方面，首屏服务端渲染历史进度，SSE 追加新进度。浏览器刷新后仍能看到数据库里的进度历史，实时连接断掉后由 Task 10 的 `Last-Event-ID` 机制兜底。

AI 意义方面，工作台让 AI 诊断从“黑盒输出一段文字”变成“有过程、有证据、有引用、有反馈”的体验。用户能看到 Agent 正在采集什么、引用了什么、结论来自哪里，并能通过反馈告诉系统这次诊断是否有用。

本阶段不新增模型调用、RAG 检索或诊断算法；它的价值是把已有 AI 能力产品化、可演示化。

## 5.8 问题与排查过程

实际遇到的问题：

1. RED 阶段首次编译失败，因为测试引用的 `WorkbenchController` 尚未实现。这是预期失败。
2. 测试里最初使用了旧版 Spring Boot 的 `org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest`，项目使用 Spring Boot 4，需要改成 `org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest`。排查方式是查看现有 Controller 测试的 import。
3. 本地启动页面做视觉检查时，为了避免 Kafka listener 消费旧消息，启动参数显式加入 `--spring.kafka.listener.auto-startup=false`。
4. 首次桌面截图发现中文大标题把“工作台”拆得不自然，最终通过模板显式 `<br>` 断行解决。

如果未来出现页面 500，优先排查：

- Thymeleaf 模板表达式是否和 DTO 字段一致。
- `DiagnosisQueryService.detail` 是否抛出未处理异常。
- 静态资源路径 `/app.css`、`/diagnosis.js` 是否被正确复制到 `target/classes/static`。

## 5.9 测试与验证

实际执行命令：

1. RED：

   `mvn -B -Dtest=WorkbenchControllerTest test`

   结果：失败，先后暴露 `WebMvcTest` 包名错误和 `WorkbenchController` 缺失。

2. GREEN：

   `mvn -B -Dtest=WorkbenchControllerTest test`

   结果：`Tests run: 3, Failures: 0, Errors: 0, Skipped: 0`。

3. Web 层回归：

   `mvn -B -Dtest=WorkbenchControllerTest,DiagnosisProgressControllerTest,DiagnosisFeedbackControllerTest,DiagnosisQueryControllerTest,AlertWebhookControllerTest,KnowledgeControllerTest test`

   结果：`Tests run: 14, Failures: 0, Errors: 0, Skipped: 0`。

4. 非 Docker 回归：

   `mvn -B -Dtest=AiEmbeddingLocalConfigurationTest,PersistenceArchitectureTest,WorkbenchControllerTest,DiagnosisProgressControllerTest,KnowledgeControllerTest,DocumentParserTest,KnowledgeChunkerTest,KnowledgeDocumentServiceImplTest,KnowledgeRetrieverTest,EvidenceClientTest,KafkaErrorConfigurationTest,AlertAcceptedEventTest,OutboxEventEntityTest,OutboxPublisherServiceImplTest,DiagnosisFeedbackControllerTest,DiagnosisQueryControllerTest,DiagnosisTaskEntityTest,AgentDiagnosisEvaluationTest,AgentEvidenceQualityEvaluatorTest,AgentEvidenceRegistryTest,AgentOutputValidatorTest,AgentPromptFactoryTest,AlertProfileBuilderTest,DiagnosisStateMachineTest,DiagnosticSignalExtractorTest,HypothesisScorerTest,IncidentTimelineBuilderTest,RecommendedActionGeneratorTest,RootCauseHypothesisGeneratorTest,ToolPlanFactoryTest,DiagnosisToolRegistryTest,DiagnosisToolTest,AlertAcceptedConsumerServiceImplTest,DiagnosisFeedbackServiceImplTest,DiagnosisOrchestratorTest,WenwenResponsesAgentClientTest,AlertWebhookControllerTest,AlertFingerprintTest,TransientDatabaseRetryExecutorTest,AlertIngestionServiceImplTest,AlertPersistenceServiceImplTest,AlertSuppressionServiceImplTest test`

   结果：`Tests run: 81, Failures: 0, Errors: 0, Skipped: 1`。跳过项为需显式开启的 Agent 评测集。

5. 视觉验证：

   本地启动：

   `mvn -B spring-boot:run -Dspring-boot.run.arguments="--server.port=18080 --spring.kafka.listener.auto-startup=false"`

   使用 Edge/Playwright 检查桌面与移动端首页截图，确认桌面标题断行、卡片留白、按钮风格和移动端单列布局可读。

尚未验证：

- 没有用真实诊断记录截图验证详情页视觉。
- 没有做跨浏览器兼容测试。
- 没有做前端可访问性自动扫描。

## 5.10 面试讲解

60 秒讲解：

> Task 11 我给 OpsPilot 做了一个轻量诊断工作台。后端仍然保持 MVC：`WorkbenchController` 只负责页面路由，诊断数据通过 `DiagnosisQueryService` 获取，具体业务逻辑不写在 Controller。页面使用 Thymeleaf 服务端渲染，避免引入 Node 构建链；诊断详情页首屏直接展示告警状态、进度历史、证据、引用、根因候选和处置建议。实时进度用浏览器原生 `EventSource` 连接 Task 10 的 SSE API，反馈用原生 `fetch` 调用反馈接口。视觉上采用苹果风格的留白、圆角卡片、柔和阴影和克制蓝色点缀，同时状态都有文本，不只依赖颜色。

面试问题：

1. 为什么这个阶段不用 React？

   答：当前目标是快速形成可演示闭环，页面交互不复杂。Thymeleaf + 原生 JS 足够，避免增加 Node 构建、前端路由、状态管理和部署复杂度。

2. 服务端渲染如何接实时更新？

   答：首屏由 Thymeleaf 渲染历史数据，页面加载后用 `EventSource` 订阅 SSE，收到新进度后追加到时间线。这是渐进增强。

3. Controller 为什么不直接查 Repository？

   答：项目统一 MVC 分层，Controller 只做 HTTP/page 适配。查询聚合逻辑放在 `DiagnosisQueryServiceImpl`，页面层不会越过业务边界。

4. 为什么未知诊断返回 404 页面，而不是统一 JSON？

   答：浏览器访问页面时期待 HTML；JSON API 仍然用统一 `ApiResponse`。页面请求和 API 请求的错误表现可以不同，但都应有明确状态码。

5. 状态为什么不能只靠颜色？

   答：只靠颜色不利于色弱用户和屏幕阅读器。页面用颜色辅助，同时显示 `SUCCEEDED`、`DEGRADED` 等文本。

追问：

- 如果后续首页要展示最近 20 条诊断，怎么做？

  应新增查询 service 方法和分页 DTO，用 MyBatis/MyBatis-Plus 查询任务与告警摘要，Controller 只把分页结果放进 Model，不在模板里查数据库。

- 如果前端复杂度继续升高，什么时候考虑 SPA？

  当出现复杂过滤、拖拽编排、图表联动、前端缓存和多页面状态共享时，再考虑 React/Vue；届时也要保留后端 API 边界。

简历可写：实现了基于 Spring MVC + Thymeleaf 的诊断工作台，使用原生 EventSource 接入 SSE 实时进度，完成无构建链的渐进增强页面。

暂不能写：前端性能指标、可访问性评分、用户转化或满意度；这些还未实测。

## 5.11 掌握检查

1. Thymeleaf 服务端渲染和 React SPA 的主要差异是什么？
2. 为什么 `diagnosis.js` 不应该重新实现诊断状态机？
3. 页面 Controller 和 JSON API Controller 的错误响应为什么可以不同？
4. 如果移除 `EventSource`，诊断页还能展示什么？会失去什么？
5. 为什么移动端要单列显示，而不是保留桌面双列网格？

参考答案：

1. Thymeleaf 在服务端生成 HTML；SPA 在浏览器加载 JS 后再拉 API 渲染。前者简单稳定，后者交互能力强但工程成本高。
2. 状态机是后端业务规则。前端只展示后端事实，避免两套规则不一致。
3. 页面请求需要 HTML 和用户可读导航；API 请求需要机器可解析 JSON。二者都应保留正确 HTTP 状态码。
4. 仍能展示服务端渲染出来的历史详情；失去实时追加进度和即时状态更新。
5. 移动端宽度有限，双列会压缩内容，证据和建议变得难读；单列更符合可读性优先。

## 5.12 扩展练习

1. 难度：中；预计 1–2 小时。新增最近诊断分页 API，并把首页列表接入真实数据。验证方式：Controller 测试断言首页包含最近诊断摘要。
2. 难度：中；预计 1 小时。给详情页增加“复制诊断报告”按钮。验证方式：浏览器测试或 JS 单元测试确认按钮存在并调用 Clipboard API。
3. 难度：高；预计 3 小时。做一次无障碍审计，补充 ARIA、键盘焦点样式和对比度检查。验证方式：记录 Lighthouse 或 axe 检查结果。
