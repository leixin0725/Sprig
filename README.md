# Sprig v0.1

Sprig 是面向复杂思考的树状 Agent Chat 工作台，以 Java 21 + JavaFX 桌面应用形态运行。它通过**话题树与可分屏工作台**、**节点认知文件（`cognition.md`）**、**共享工作区文件与跨节点检索**以及**组合式上下文构建**，降低长期多线讨论中的信息组织与重复表达成本。

## 系统总览

```mermaid
flowchart TB
    Bootstrap["bootstrap (装配与双入口)"] --> UI["ui (JavaFX 视图与主题渲染)"]
    Bootstrap --> App["application (用例协调与上下文组装)"]
    Bootstrap --> Persistence["persistence (SQLite + NIO)"]
    Bootstrap --> Model["model (LangChain4j / 假模型)"]
    Bootstrap --> Tools["tools (Agent 工具注册)"]
    Bootstrap --> Document["document (常用文件格式适配)"]
    UI --> App
    UI --> Domain["domain (纯 Java 领域模型)"]
    App --> Domain
    Persistence --> App
    Persistence --> Domain
    Model --> App
    Model --> Domain
    Tools --> App
    Tools --> Domain
    Document --> App
    Document --> Domain
```

| 模块 | 职责概要 | 源码入口 |
| --- | --- | --- |
| `domain` | 工作区、话题节点、消息、请求状态、引用与检查报告等纯 Java 记录与枚举 | [src/main/java/com/sprig/domain](src/main/java/com/sprig/domain) |
| `application` | 工作区管理、对话状态机、话题建枝/改写/归档/删除、共享文件服务、常用文件用例与事务、中文检索、来源引用、上下文组装与外部打开 | [src/main/java/com/sprig/application](src/main/java/com/sprig/application) |
| `document` | PDF、Office、ODF 与图片适配：解析、定位、检索、生成、受限修改与视觉渲染 | [src/main/java/com/sprig/document](src/main/java/com/sprig/document) |
| `persistence` | SQLite 建表与仓储实现、工作区与节点物理目录及 `cognition.md` 初始化 | [src/main/java/com/sprig/persistence](src/main/java/com/sprig/persistence) |
| `model` | LangChain4j 流式适配、受限多轮工具循环、DeepSeek 配置及离线假模型 | [src/main/java/com/sprig/model](src/main/java/com/sprig/model) |
| `tools` | 8 个工作区读取/检索/写入/文档变更/分支建议工具注册与参数边界校验 | [AgentToolRegistry.java](src/main/java/com/sprig/tools/AgentToolRegistry.java) |
| `ui` | 主窗口、设置弹窗、全窗口深浅主题管理器、话题树、文件浏览编辑面板、可分屏标签组、来源条与 Markdown 渲染 | [src/main/java/com/sprig/ui](src/main/java/com/sprig/ui) |
| `bootstrap` | 显式构造器装配与双启动入口（正式入口 / 离线预览入口） | [SprigContext.java](src/main/java/com/sprig/bootstrap/SprigContext.java) |

## 代码结构与依赖约束

```text
Sprig/
├── pom.xml                                # 单工程 Maven 构建（JDK 21 类路径）
├── DECISIONS.md                           # 关键架构决策（D01–D06、D08–D11；D07 已迁出）
├── AGENTS.md                              # 工程开发约定
├── DOCUMENTATION.md                       # 文档管理项目 Skill 的迁移入口
├── THIRD-PARTY-NOTICES.md                 # 第三方分发声明
├── docs/_working/                         # 基线需求、技术选型与阶段计划
├── docs/common-files.md                   # 常用文件支持矩阵、协议与验证记录
└── src/
    ├── main/java/com/sprig/
    │   ├── domain/                        # 无外部框架依赖的领域载体
    │   │   └── document/                  # 文档版本、片段、变更与视觉载荷契约
    │   ├── application/                   # 用例与端口（Repository / ModelClient / ToolExecutorPort）
    │   ├── document/                      # PDF/Office/ODF/图片适配器与容器安全检查
    │   ├── persistence/                   # SQLite + NIO 仓储实现
    │   ├── model/                         # LangChain4jModelClient & FakeModelClient
    │   ├── tools/                         # AgentToolRegistry
    │   ├── ui/                            # MainWindow, Workbench, ChatView, DocumentView
    │   └── bootstrap/                     # SprigContext, SprigLauncher, PreviewLauncher
    ├── main/resources/styles/             # 工作台及 Markdown 双主题
    ├── main/resources/icons/              # Lucide 字体、码位与许可证
    ├── main/resources/reading/            # 受控阅读脚本、highlight.js 及许可证
    └── test/java/com/sprig/               # JUnit 5 单元测试与端到端验收测试
```

**依赖方向约定**：行列方向为“行依赖列”（`✓` 允许，`✗` 禁止，`—` 同模块）。

| 依赖方 \ 被依赖方 | `domain` | `application` | `document` | `persistence` | `model` | `tools` | `ui` | `bootstrap` |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `domain` | — | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ |
| `application` | ✓ | — | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ |
| `document` | ✓ | ✓ | — | ✗ | ✗ | ✗ | ✗ | ✗ |
| `persistence` | ✓ | ✓ | ✗ | — | ✗ | ✗ | ✗ | ✗ |
| `model` | ✓ | ✓ | ✗ | ✗ | — | ✗ | ✗ | ✗ |
| `tools` | ✓ | ✓ | ✗ | ✗ | ✗ | — | ✗ | ✗ |
| `ui` | ✓ | ✓ | ✗ | ✗ | ✗ | ✗ | — | ✗ |
| `bootstrap` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — |

## 核心模块详解

### `application` 与 `domain`
- **工作区与话题树**（[WorkspaceService.java](src/main/java/com/sprig/application/WorkspaceService.java)、[TopicTreeService.java](src/main/java/com/sprig/application/TopicTreeService.java)）：工作区选择器旁可新建、编辑名称或删除当前工作区。重命名保留目录和话题，文件仍在文件面板编辑。删除前须结束进行中的对话并确认，随后级联删除话题、对话和工作区目录。删除最后一个工作区后返回空主页。话题树支持手动建子节点、从历史用户消息改写建枝（仅复制分叉点前历史，保留原对话与父认知）、子树归档/恢复（退出 `listActiveNodes` 与常规检索）及级联删除。
- **对话与请求状态机**（[ChatService.java](src/main/java/com/sprig/application/ChatService.java)）：发送前先落库用户输入与 `PENDING` 占位，按 `(workspaceId, nodeId, requestId)` 绑定后台流式回调，同节点防重入、多节点可并行；支持取消与不重复用户消息的手动重试。
- **共享文件与中文检索**（[WorkspaceFileService.java](src/main/java/com/sprig/application/WorkspaceFileService.java)、[WorkspaceSearchService.java](src/main/java/com/sprig/application/WorkspaceSearchService.java)）：统一处理 `files/` 与 `nodes/<nodeId>/` 下 UTF-8 文本文件（扩展名以 `SUPPORTED_EXTENSIONS` 为准），实施真实路径越界校验、单文件写锁、乐观时间戳冲突检测与 `cognition.md` 删除保护；检索通过 SQLite `instr` 与按需文本扫描匹配中文短词并排除归档节点。
- **引用与上下文构建**（[ReferenceService.java](src/main/java/com/sprig/application/ReferenceService.java)、[ContextAssemblyService.java](src/main/java/com/sprig/application/ContextAssemblyService.java)）：支持话题、文件和单条消息的固定或单次临时引用，按预算（`12000` 字符）与短文件阈值（`2500` 字符）混合加载，执行来源去重并生成 [RequestInspection](src/main/java/com/sprig/domain/RequestInspection.java)。

### `model` 与 `tools`
- **多提供商模型适配与受限工具循环**（[LangChain4jModelClient.java](src/main/java/com/sprig/model/LangChain4jModelClient.java)）：通过 [SettingsService.java](src/main/java/com/sprig/application/SettingsService.java) 管理 SQLite 中的具名配置，旧版单套设置首次加载时迁移为全局默认。每次提交或重试时固定本轮配置，流式回复和工具循环共用该快照。配置包括模型提供商（支持 DeepSeek、OpenAI、通义千问及自定义 OpenAI 兼容端点）、Base URL、模型名与 API Key（留空时回退环境变量），每个模型配置可在设置中调整「工具调用轮数上限」（正整数，默认 `30`，旧配置自动沿用默认值）。一次模型回复中的多个工具调用只计一轮。总超时仍为 `90s`。聊天区会显示截断原因，区分工具轮数用尽和模型输出长度超限。
- **工具集**（[AgentToolRegistry.java](src/main/java/com/sprig/tools/AgentToolRegistry.java)）：提供 `list_workspace_files`、`read_workspace_file`、`write_workspace_file`、`delete_workspace_file`、`search_workspace`、`mutate_workspace_document`、`read_node_messages` 与 `propose_branch`（结果上限 `6000` 字符；文档读取以续读游标替代盲目截断）。常用文件的格式分派、读取/检索/变更协议、安全边界与验证记录见[常用文件支持](docs/common-files.md)。

### `ui`

- **启动与导航**。每次启动进入 [主页](src/main/java/com/sprig/ui/HomeView.java)，浏览和暂存附件不会创建工作区。最近列表按未归档话题的最新用户或助手消息排序，空工作区按创建时间排序。默认显示前五项，可展开全部，点击或按 Enter 恢复工作台。顶栏主页按钮保留工作台现场和后台回复。
- **首次发送**。输入正文，可附多个 UTF-8 文本文件，点击发送或按 Ctrl+Enter。预检通过后自动创建工作区并在根话题引用导入的文件。部分导入失败时检查根草稿并手动发送，打开失败可重新打开同一工作区。主页草稿和待导入路径仅保留至本次退出。
- **模型选择**。主页菜单更改全局默认，工作台菜单固定当前工作区所有话题和分屏的模型。选择具体配置即使与默认相同也会固定，选择“跟随全局默认”解除固定。通过“管理模型…”新增、编辑或删除配置，删除有引用的配置需确认，保存后相关工作区恢复跟随。离线预览始终使用假模型。

输入框下方的[用量状态栏](src/main/java/com/sprig/ui/UsageBar.java)支持悬停查看三个区域。

- **节点与工作区**分别累计输入和输出 Token、模型调用及工具执行次数。缓存命中率按提供明细的输入总量加权。节点浮层还显示最近一轮统计。SQLite 自升级后逐次记录，重试单独计量，归档或删除节点保留工作区消耗，删除工作区时一并清除。
- **上下文窗口**以当前模型容量计算本节点最近一次实测输入的占比，切换模型保留历史用量，工具循环只取最后一次实测值。分项按请求各部分文本长度估算，以 `~` 标识。草稿不参与计算。
- **模型设置**中的上下文窗口可手动填写正整数 Token 数，留空按提供商和模型名识别。未知容量仅显示实测输入，未上报的用量显示 `—`。此设置不改变上下文拼装预算。

- [MainWindow](src/main/java/com/sprig/ui/MainWindow.java) 协调工作区、混合侧栏和导航。[WorkbenchLayout](src/main/java/com/sprig/ui/WorkbenchLayout.java) 保存递归分屏、各组标签与焦点。[Workbench](src/main/java/com/sprig/ui/Workbench.java) 使用 JavaFX TabPane、SplitPane 和拖放事件，避免引入包含浮动窗口的完整停靠框架。
- [ChatView](src/main/java/com/sprig/ui/ChatView.java) 订阅所在话题的请求状态。关闭视图不取消请求。工具记录按消息正文偏移插入，连续调用聚合展示。分支提议可接受或拒绝，处理结果持久化。批量采纳只创建节点。
- [DocumentView](src/main/java/com/sprig/ui/DocumentView.java) 支持 Markdown 阅读和纯文本编辑。修改进入正式标签，保存冲突保留编辑稿。关闭、切换工作区和退出时检查未保存内容。
- [WorkbenchState](src/main/java/com/sprig/ui/WorkbenchState.java) 保存窗口尺寸、上次工作区、侧栏、分屏比例、预览与正式标签、焦点、草稿和临时引用。工作区使用独立的 SQLite 布局与草稿记录。无效对象跳过，损坏布局回退，恢复不会重新请求模型。

### 工作区文件与节点摘要

- 左栏平铺 `files/` 中的共享文件，包含用户上传和 Agent 写入的内容。标题旁的 `＋` 支持上传和粘贴建档。右键可编辑、重命名、移动或删除普通文件。
- 每个对话右上角的「节点摘要」按节点认知、输出内容、来源分组。来源按最近发送顺序去重，未发送草稿不计入。引用文件不可用时保留路径提示。`@` 与快速打开仍可选择其他未归档节点的文件。
- 拖入左栏会上传，拖入输入框会上传并添加一次性引用。回形针与拖放均支持多文件，同名上传自动追加序号。从左栏或摘要拖入输入框只添加引用。
- 普通文件可在全局目录和未归档话题间移动。移动前先处理未保存文档，同名目标不会被覆盖。应用内重命名或移动会同步引用和标签。外部改名后重新打开工作区时，Sprig 尝试按文件系统标识恢复路径，详见 [D02](DECISIONS.md#d02--双轨持久化sqlite-管理状态--真实文件系统存放资源)。

### 常用文件与来源

- 除文本外，支持导入并管理 PDF、DOCX/DOC、XLSX/XLS、PPTX/PPT、ODT/ODS/ODP 与 PNG/JPEG/GIF/BMP/WebP；同名自动编号并保持原件字节一致。新增格式不创建内部阅读标签页，点击左栏、快速打开、`@` 选择或来源用本机默认应用打开原件；无可用关联时提供“复制路径 / 打开所在目录”。
- 输入框与用户消息下方显示文件来源（如 `实验.xlsx · 数据!A1:D11`、`课件.pptx · 第 12 张 · 备注`），悬停可看短摘录；点击默认打开，旁边复制位置。文件内容变化后旧来源标“版本已变化”，文件丢失标“不可用”，移动文件时路径与来源快照一起迁移。
- Agent 通过 `read_workspace_file` 的概览、范围与续读游标获取有界证据，通过 `search_workspace` 定向定位；二进制/常用文件只由 `mutate_workspace_document` 按已验证格式与操作写回，并先核对版本与期望旧值。修改默认不弹窗，按用户要求或操作风险决定备份/另存；成功报告位置、旧值、新值、备份/另存路径与不变量核对。旧版 DOC/XLS/PPT 首期只读，复杂版式或样式在回归前明确拒绝。
- 视觉识别按需调用本轮已配置的视觉模型，取得许可后仅提交必要页或图片；仅作为模型输入，不进入 UI、日志、SQLite 或检索缓存。模型设置可显式声明是否支持图片输入，默认按常见模型名自动判断；PDF 阅读优先使用文字，助手自行选择需要核对的页面，主动上传 PDF 并发送消息即授权当前模型按需阅读该附件。其他 PDF 在同一轮对同一文件版本仅申请一次图片发送许可。无视觉或用户拒绝时使用文字证据并说明影响答案的缺失。
- 完整格式/操作矩阵、定位语法、安全限制与当前验证记录见[常用文件支持](docs/common-files.md)。

### 阅读与导航

标签栏常显关闭按钮，选中标签与内容区同色，四角均为圆角并在标签栏上独立成块，活动分屏的选中图标使用强调色。单击预览，双击或通过菜单转为正式标签。拖动标签可排序、跨组移动或拖至内容区边缘分屏。再次打开对象会定位已有标签。主题、全局缩放和浅／深各自的强调色可即时预览，取消会恢复原设置，保存后记住选择；两个强调色均有默认值和恢复默认，用户覆盖值需通过对比度校验。缩放范围为 80% 至 150%，覆盖工作台控件、聊天和文档。新 100% 采用原 110% 的尺寸基准。首次升级时，原 100% 和 110% 均使用新 100%，其余档位按比例就近换算。界面采用全局圆角体系（Windows 11 原生窗口/弹窗圆角与统一控件圆角）；顶部栏非控件区域支持 Windows 原生窗口手势（拖曳移动、边缘停靠 Aero Snap、最大化下拉还原、双击最大化/还原、右键系统菜单、`Win+方向键` 及悬停最大化按钮弹出 Snap Layouts）。

普通窗口拖到另一台显示器后，Sprig 会将窗口移入目标工作区，仅在放不下时缩小。拖回空间充足的显示器后恢复上次手动设置的尺寸。最大化、贴靠和跨屏自动缩小均不覆盖保存的普通窗口尺寸。

| 操作 | 快捷键 |
| --- | --- |
| 切换侧栏、快速打开 | `Ctrl+B`、`Ctrl+P` |
| 最近标签、关闭当前标签 | `Ctrl+Tab`、`Ctrl+W` |
| 向右分屏、定位标签组 | `Ctrl+\`、`Ctrl+1` 至 `Ctrl+9` |
| Composer 发送、当前内容查找 | `Ctrl+Enter`、`Ctrl+F` |

聊天与文档共用浅色、深色和六级彩虹标题。Windows 检测到 Microsoft YaHei UI 时，原生界面常规文字和阅读区常规中文优先使用该字体，否则使用随包提供的 Noto Sans SC。代码中的拉丁字符优先使用等宽字体，中文沿用阅读区字体。阅读区西文使用 Inter，中文标题使用 Noto Sans SC，一级至三级标题字重 600，四级至六级字重 500。字体授权见 [Inter](src/main/resources/reading/fonts/LICENSE-inter) 和 [Noto Sans SC](src/main/resources/reading/fonts/LICENSE-sc)。CommonMark 扩展支持 GFM 表格、删除线和任务列表，另支持行内高亮、代码块复制和语法高亮。文档图片相对当前文件解析，聊天图片相对工作区根目录解析，访问限制见 [D05](DECISIONS.md#d05--受限局部-webview-排版与原生交互)。支持行内公式 `$…$`、`\\(…\\)` 和独立公式 `$$…$$`、`\\[…\\]`。公式由 [KaTeX 0.19.1](src/main/resources/reading/katex/LICENSE) 离线排版，无法解析时保留源码。聊天与预览使用 [Twemoji 17.0.3](https://github.com/jdecked/twemoji/tree/v17.0.3)（Twitter 及其他贡献者，原始 72px PNG，[CC BY 4.0](src/main/resources/reading/twemoji/LICENSE-GRAPHICS)）。代码和编辑区保留原文。脚注、Obsidian 注释、Callout 专用样式与双列布局暂未实现。

100% 下原生基础字号为 14.3px，阅读正文默认 16.5px；Windows 使用 Microsoft YaHei UI 且系统缩放为 125% 时，正文采用 17.5px，并随窗口切屏更新。正文栏最大宽度为 880px。原生控件随根字号重排，阅读区独立缩放，禁止整棵工作台使用几何变换缩放文字。

## 典型简例：跨节点取材与改写建枝

1. 在话题 A 的消息末尾选择“从此处创建分支”。新话题历史为空，默认固定引用所选消息，不自动发送。解除固定后仍保留来源记录。
2. 将 A 与新话题拖至左右分屏，在 Composer 通过 `@` 添加话题或文件，在消息下引用单条原文。单次引用在发送受理后消耗。
3. 编辑历史提问会新建分支并提交新提问。重新生成成功回复会在新分支提交对应的原提问。两种操作都保留原始对话，只复制分叉提问之前的历史。可重试的请求仍在原位置重试。

## 开发与运行

- **环境要求**：Temurin JDK 21（`JAVA_HOME` 指向 JDK 21）、Maven 3.9.16（仓库内置 `./mvnw.cmd`）。正式模式需为所用配置提供 API Key。默认 DeepSeek 配置可从环境变量 `DEEPSEEK_API_KEY` 读取。
- **运行全部测试**：
  ```powershell
  .\mvnw.cmd test
  ```
- **整窗离线回归**（需图形桌面，使用独立临时目录，两次启动验证现场恢复）：
  ```powershell
  .\mvnw.cmd "-Dtest=ReadingScenario" test
  .\mvnw.cmd "-Dtest=WorkbenchScenario" test
  .\mvnw.cmd "-Dtest=CommonFilesScenario" test
  # 以下场景会自动完成五次拖放。请保持测试窗口位于前台，期间不要手动操作鼠标。
  .\mvnw.cmd "-Dtest=WorkbenchScenario" "-Dsprig.test.drag=true" test
  ```
  三个场景各自调用 `Platform.exit`，须分条命令运行，不要合并在同一个 Surefire JVM 中。
- **常用文件与事务回归**（全量 `.\mvnw.cmd test` 已包含）：
  ```powershell
  .\mvnw.cmd "-Dtest=com.sprig.document.**.*Test,com.sprig.application.DocumentServiceTest,com.sprig.application.BinaryContextAssemblyTest,com.sprig.application.SourceReferenceServiceTest,com.sprig.model.MultimodalToolLoopTest,com.sprig.integration.CommonFilesEndToEndTest,com.sprig.integration.ScannedPdfVisionFlowTest,com.sprig.integration.PdfChapterNavigationTest,com.sprig.integration.SprigContextWiringTest" test
  ```
- **混合 DPI 双屏复测**。在缩放比例不同的 Windows 显示器上打开含消息的对话，按住标题栏快速往返跨屏，分别在两屏松手。拖动中观察文字和控件是否同步缩放，松手后确认消息右侧、输入框和状态栏完整可见。再用最大化窗口通过 `Win+Shift+方向键` 往返验证。
- **启动正式桌面应用**（数据默认持久化于 `%USERPROFILE%\.sprig`）：
  ```powershell
  .\mvnw.cmd javafx:run
  ```
- **启动离线预览入口**（使用临时目录与假模型，无需网络或 API Key）：
  ```powershell
  .\mvnw.cmd javafx:run "-Djavafx.mainClass=com.sprig.bootstrap.PreviewLauncher"
  ```
- **打包与生成 Windows 应用镜像**（每次修改代码或资源后均须执行）：
  ```powershell
  .\mvnw.cmd package -DskipTests
  Copy-Item target\sprig-0.1.0-SNAPSHOT.jar target\jpackage-input\ -Force
  if (Test-Path target\dist\Sprig) { Remove-Item -Recurse -Force target\dist\Sprig }
  & "$env:JAVA_HOME\bin\jpackage.exe" --type app-image --name Sprig --app-version 0.1.0 --input target\jpackage-input --main-jar sprig-0.1.0-SNAPSHOT.jar --main-class com.sprig.bootstrap.SprigLauncher --dest target\dist
  ```

## 其他知识入口

- 关键设计决策：[DECISIONS.md](DECISIONS.md)
- 常用文件支持与验证：[docs/common-files.md](docs/common-files.md)
- 第三方组件与分发声明：[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)
- 运行时依赖清单：[docs/runtime-dependencies.txt](docs/runtime-dependencies.txt)
- 工程开发规范：[AGENTS.md](AGENTS.md)
- UI 设计规范：[sprig-ui-design 项目 Skill](../.agents/skills/sprig-ui-design/SKILL.md)
- 文档管理规范：[sprig-documentation 项目 Skill](../.agents/skills/sprig-documentation/SKILL.md)
- 首版基线需求与技术选型：[Sprig-v0.1-需求与实现计划.md](docs/_working/Sprig-v0.1-需求与实现计划.md)、[Sprig-v0.1-技术选型.md](docs/_working/Sprig-v0.1-技术选型.md)
