# Task 11 网页端工作台完整实现方案

## 1. 范围说明

本阶段只实现桌面网页端，不做移动端适配。页面按 1280px 以上工作台场景设计，优先保证告警列表、AI 分析、证据链、实时进度和反馈闭环能在一个浏览器窗口里被清楚理解。

移动端、登录权限、复杂图表、故障演示大屏和独立前端框架暂不纳入 Task 11。这样做是为了先把“运维同学打开页面就能看懂一次诊断”的核心体验打磨出来，而不是把时间花在响应式细节上。

## 2. 产品定位

OpsPilot 前端不是营销首页，也不是传统后台表格，而是一个面向开发/运维学习场景的 Incident Command Center。

用户进入页面后应该能回答：

- 当前有哪些诊断任务，哪些还在跑，哪些成功、降级或失败。
- 某个告警来自哪个服务、环境、规则、严重级别和指纹。
- AI 给出了什么结论、置信度、根因候选和处置建议。
- 结论引用了哪些指标、日志或知识库证据。
- 实时诊断进度走到了哪一步，用户是否能给分析结果反馈。

## 3. 设计参考与取舍

本阶段参考的是现代开发者工具风格，不直接复制某个产品。

- Linear：高信息密度、低噪声列表、细边框和克制的状态色。
- Vercel：深色命令面板、清晰 badge、轻量按钮和快速反馈。
- Datadog Incident Management：incident timeline、上下文和诊断结论聚合在同一个事件视图里。
- Sentry Issue Details：证据链和事件面包屑帮助用户追溯“为什么出问题”。

取舍：

- 选择原生 Thymeleaf + CSS + JS，不引入 React/Vue/Vite，保持模块化单体和 Task11 学习重点一致。
- 选择桌面固定工作台，不做移动端，避免为响应式牺牲信息密度。
- 选择轻动效，只给实时事件、证据引用和状态变化加提示，不做强装饰动画。

## 4. 页面信息架构

```text
OpsPilot Incident Command Center
├── 首页 /
│   ├── Command Bar：搜索、环境、状态筛选
│   ├── Stat Strip：今日告警、运行中、成功、降级、失败
│   ├── Diagnosis Queue：真实诊断任务列表
│   └── Selected Incident：选中诊断预览与入口
└── 详情页 /diagnoses/{id}
    ├── Incident Hero：服务、规则、环境、严重级别、告警 ID、出现次数
    ├── AI Analysis：总结、置信度、失败/降级原因
    ├── Root Cause Candidates：根因候选
    ├── Evidence Trail：指标、日志、知识库证据
    ├── Recommended Actions：人工处置建议
    ├── Alert Context：指纹、labels、首次/末次出现时间
    ├── Live Timeline：SSE 实时进度
    ├── Citations：AI 引用到证据的映射
    └── Feedback：有用/无用 + 评论
```

## 5. 后端 MVC 结构

首页列表和统计属于多表聚合查询，按项目规则使用 MyBatis XML，不使用 MyBatis-Plus Wrapper 硬拼复杂 SQL。

```text
workbench
├── controller
│   └── WorkbenchController.java
├── dto
│   ├── DiagnosisListItemResponse.java
│   ├── DiagnosisListQuery.java
│   ├── WorkbenchOverviewResponse.java
│   └── WorkbenchOverviewStats.java
├── repository
│   └── WorkbenchQueryRepository.java
├── service
│   ├── WorkbenchQueryService.java
│   └── impl
│       └── WorkbenchQueryServiceImpl.java
└── resources/mapper/workbench
    └── WorkbenchQueryRepository.xml
```

关键 SQL 关联：

- `diagnosis_task`：诊断任务状态。
- `alert`：服务、环境、规则、labels、指纹和出现次数。
- `diagnosis_result`：AI summary、confidence。
- `progress_event`：最新进度摘要。

## 6. 前端模块

### 6.1 首页

首页展示真实诊断队列和统计，不再是空壳欢迎页。

已实现内容：

- `id="stat-strip"`：五个统计卡片。
- `id="diagnosis-list"`：诊断队列。
- `id="diagnosis-preview"`：右侧选中诊断预览。
- 搜索、环境、状态筛选通过 query param 回传后端。
- 列表时间统一显示为北京时间 `MM-dd HH:mm`，避免直接暴露原始 ISO 时间戳。

### 6.2 详情页

详情页围绕“告警是什么、AI 怎么判断、证据在哪里、下一步做什么”组织。

已实现内容：

- `id="alert-context"`：服务、环境、规则、fingerprint、labels、首次/末次出现时间。
- `id="root-causes-section"`：根因候选。
- `id="evidence-section"`：证据链。
- `id="citations-section"`：引用映射。
- `id="actions-section"`：人工处置建议。
- `id="progress-timeline"`：实时进度时间线。
- `id="feedback-comment"`：反馈评论输入。

### 6.3 JS 交互

`diagnosis.js` 只处理必要增强：

- 使用 `EventSource` 连接 Task10 的 SSE 进度接口。
- 新进度事件追加到 timeline，并加 `is-new` 入场动效。
- 点击 citation 时高亮对应 evidence。
- 反馈提交携带 `sessionId`、评分和评论。

如果浏览器不支持 EventSource，页面仍保留静态诊断结果，不影响阅读。

### 6.4 CSS 视觉系统

视觉目标是“深色开发者工具 + 克制苹果式层级”，不是炫技动画。

核心特征：

- 深色背景 + radial gradient。
- 半透明 panel、细边框、柔和 hover。
- 状态色：蓝色运行中、绿色成功、琥珀降级、红色失败、紫色 AI。
- 轻动画：AI orb、timeline 新事件、citation 高亮。
- 支持 `prefers-reduced-motion`，用户关闭动效时减少动画。

## 7. 测试计划

每个模块完成后至少跑一次 `WorkbenchControllerTest`：

```bash
mvn -B -Dtest=WorkbenchControllerTest test
```

整体验收需要跑：

```bash
mvn -B -Dtest=WorkbenchControllerTest,DiagnosisProgressControllerTest,DiagnosisFeedbackControllerTest,DiagnosisQueryControllerTest,AlertWebhookControllerTest,KnowledgeControllerTest test
```

真实页面探测：

```text
GET http://127.0.0.1:18080/
GET http://127.0.0.1:18080/diagnoses/{latestId}
```

浏览器视觉验收：

- 首页截图确认统计区、队列、预览区可读。
- 详情截图确认 AI 分析、告警上下文、证据链和实时进度布局可读。
- SSE 页面不能用 `networkidle` 作为截图等待条件，因为 EventSource 会保持长连接，应使用 `domcontentloaded`。

## 8. 验收标准

业务验收：

- 首页能看到真实诊断列表，而不是空壳。
- 详情页能查看基础告警信息和 AI 分析。
- 详情页能看到证据、引用、进度和反馈。
- 当前无 AI 结论时要明确显示“等待足够证据/尚未生成”，不能伪造结果。

架构验收：

- Controller 只负责 HTTP 与 Model 绑定。
- Service 接口与 ServiceImpl 分离。
- 多表列表和统计查询使用 MyBatis XML。
- 前端不引入额外构建链。

视觉验收：

- 页面是工作台，不是 landing page。
- 信息密度高但不拥挤。
- 状态可一眼识别。
- 动效服务于状态变化，不影响阅读。

## 9. 本阶段不做

- 移动端响应式。
- 用户登录与权限。
- 复杂图表和可拖拽布局。
- 故障演示注入。
- 前端工程化框架。
- 自动运维执行按钮。
