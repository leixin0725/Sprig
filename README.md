# Sprig v0.1

Sprig 是面向复杂思考的树状 Agent Chat 工作台，以 Java 21 + JavaFX 桌面应用形态运行。它通过**话题树与父子双栏**、**节点认知文件（`cognition.md`）**、**共享工作区文件与跨节点检索**以及**组合式上下文构建**，降低长期多线讨论中的信息组织与重复表达成本。

## 系统总览

```mermaid
flowchart TB
    Bootstrap["bootstrap (装配与双入口)"] --> UI["ui (JavaFX 视图与主题渲染)"]
    Bootstrap --> App["application (用例协调与上下文组装)"]
    Bootstrap --> Persistence["persistence (SQLite + NIO)"]
    Bootstrap --> Model["model (LangChain4j / 假模型)"]
    Bootstrap --> Tools["tools (Agent 工具注册)"]
    UI --> App
    UI --> Domain["domain (纯 Java 领域模型)"]
    App --> Domain
    Persistence --> App
    Persistence --> Domain
    Model --> App
    Model --> Domain
    Tools --> App
    Tools --> Domain
```

| 模块 | 职责概要 | 源码入口 |
| --- | --- | --- |
| `domain` | 工作区、话题节点、消息、请求状态、引用与检查报告等纯 Java 记录与枚举 | [src/main/java/com/sprig/domain](src/main/java/com/sprig/domain) |
| `application` | 工作区管理、对话状态机、话题建枝/改写/归档/删除、共享文件服务、中文检索、引用管理与上下文组装 | [src/main/java/com/sprig/application](src/main/java/com/sprig/application) |
| `persistence` | SQLite 建表与仓储实现、工作区与节点物理目录及 `cognition.md` 初始化 | [src/main/java/com/sprig/persistence](src/main/java/com/sprig/persistence) |
| `model` | LangChain4j 流式适配、受限多轮工具循环、DeepSeek 配置及离线假模型 | [src/main/java/com/sprig/model](src/main/java/com/sprig/model) |
| `tools` | 7 个工作区只读/写入/检索/分支建议工具注册与参数边界校验 | [AgentToolRegistry.java](src/main/java/com/sprig/tools/AgentToolRegistry.java) |
| `ui` | 主窗口、设置弹窗、全窗口深浅主题管理器、话题树、文件浏览编辑面板、可复用对话栏与 Markdown 渲染 | [src/main/java/com/sprig/ui](src/main/java/com/sprig/ui) |
| `bootstrap` | 显式构造器装配与双启动入口（正式入口 / 离线预览入口） | [SprigContext.java](src/main/java/com/sprig/bootstrap/SprigContext.java) |

## 代码结构与依赖约束

```text
Sprig/
├── pom.xml                                # 单工程 Maven 构建（JDK 21 类路径）
├── DECISIONS.md                           # 关键架构决策（D01–D05）
├── AGENTS.md                              # 工程开发约定
├── DOCUMENTATION.md                       # 项目文档管理规范
├── docs/_working/                         # 基线需求、技术选型与阶段计划
└── src/
    ├── main/java/com/sprig/
    │   ├── domain/                        # 无外部框架依赖的领域载体
    │   ├── application/                   # 用例与端口（Repository / ModelClient / ToolExecutorPort）
    │   ├── persistence/                   # SQLite + NIO 仓储实现
    │   ├── model/                         # LangChain4jModelClient & FakeModelClient
    │   ├── tools/                         # AgentToolRegistry
    │   ├── ui/                            # MainWindow, TopicTreePanel, WorkspaceFilesPanel, ChatView
    │   └── bootstrap/                     # SprigContext, SprigLauncher, PreviewLauncher
    ├── main/resources/styles/             # AAEL 浅色与 Nessum 深色主题 CSS
    └── test/java/com/sprig/               # JUnit 5 单元测试与端到端验收测试
```

**依赖方向约定**：行列方向为“行依赖列”（`✓` 允许，`✗` 禁止，`—` 同模块）。

| 依赖方 \ 被依赖方 | `domain` | `application` | `persistence` | `model` | `tools` | `ui` | `bootstrap` |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `domain` | — | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ |
| `application` | ✓ | — | ✗ | ✗ | ✗ | ✗ | ✗ |
| `persistence` | ✓ | ✓ | — | ✗ | ✗ | ✗ | ✗ |
| `model` | ✓ | ✓ | ✗ | — | ✗ | ✗ | ✗ |
| `tools` | ✓ | ✓ | ✗ | ✗ | — | ✗ | ✗ |
| `ui` | ✓ | ✓ | ✗ | ✗ | ✗ | — | ✗ |
| `bootstrap` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — |

## 核心模块详解

### `application` 与 `domain`
- **工作区与话题树**（[WorkspaceService.java](src/main/java/com/sprig/application/WorkspaceService.java)、[TopicTreeService.java](src/main/java/com/sprig/application/TopicTreeService.java)）：创建工作区及根节点，支持手动建子节点、从历史用户消息改写建枝（仅复制分叉点前历史，保留原对话与父认知）、子树归档/恢复（退出 `listActiveNodes` 与常规检索）及级联删除。
- **对话与请求状态机**（[ChatService.java](src/main/java/com/sprig/application/ChatService.java)）：发送前先落库用户输入与 `PENDING` 占位，按 `(workspaceId, nodeId, requestId)` 绑定后台流式回调，同节点防重入、多节点可并行；支持取消与不重复用户消息的手动重试。
- **共享文件与中文检索**（[WorkspaceFileService.java](src/main/java/com/sprig/application/WorkspaceFileService.java)、[WorkspaceSearchService.java](src/main/java/com/sprig/application/WorkspaceSearchService.java)）：统一处理 `files/` 与 `nodes/<nodeId>/` 下 UTF-8 `.txt`/`.md` 文件，实施真实路径越界校验、单文件写锁、乐观时间戳冲突检测与 `cognition.md` 删除保护；检索通过 SQLite `instr` 与按需文本扫描匹配中文短词并排除归档节点。
- **引用与上下文构建**（[ReferenceService.java](src/main/java/com/sprig/application/ReferenceService.java)、[ContextAssemblyService.java](src/main/java/com/sprig/application/ContextAssemblyService.java)）：支持节点固定引用与单次临时引用，按预算（`12000` 字符）与短文件阈值（`2500` 字符）混合加载，执行来源去重并生成 [RequestInspection](src/main/java/com/sprig/domain/RequestInspection.java)。

### `model` 与 `tools`
- **多提供商模型适配与受限工具循环**（[LangChain4jModelClient.java](src/main/java/com/sprig/model/LangChain4jModelClient.java)）：通过 [SettingsService.java](src/main/java/com/sprig/application/SettingsService.java) 实时读取 SQLite 中保存的模型提供商（支持 DeepSeek、OpenAI、通义千问及自定义 OpenAI 兼容端点）、Base URL、模型名与 API Key（留空时回退环境变量），单轮最多 `6` 次工具迭代、总超时 `90s`。
- **工具集**（[AgentToolRegistry.java](src/main/java/com/sprig/tools/AgentToolRegistry.java)）：提供 `list_workspace_files`、`read_workspace_file`、`write_workspace_file`、`delete_workspace_file`、`search_workspace`、`read_node_messages` 与 `propose_branch`（结果截断上限 `6000` 字符）。

### `ui`
- **工作台与全窗口主题**（[MainWindow.java](src/main/java/com/sprig/ui/MainWindow.java)、[SettingsDialog.java](src/main/java/com/sprig/ui/SettingsDialog.java)、[ThemeManager.java](src/main/java/com/sprig/ui/ThemeManager.java)、[ChatView.java](src/main/java/com/sprig/ui/ChatView.java)）：左侧为话题树与工作区文件垂直分栏，右侧在根节点时显示单栏、在非根节点时并排显示直接父节点与当前节点双栏；顶部设置入口可配置模型提供商、API Key 与 AAEL / Nessum 全窗口深浅主题（覆盖主窗口、全部弹窗与对话内容）。

## 典型简例：跨节点取材与改写建枝

1. 用户在工作区主节点讨论后，点击树上 `+ 分支` 或采纳 Agent 通过 `propose_branch` 提出的建议，生成子节点（自动创建 `nodes/<nodeId>/cognition.md`）。
2. 界面自动切换为父子双栏，用户可在左栏继续完善父节点，同时在右栏通过“引用”固定短文件或父节点认知后提问；`ContextAssemblyService` 将去重组装系统提示、有效引用、父子认知与近期历史。
3. 若想从历史某条用户提问改换思路，点击“改写建枝”并编辑新提问；原节点历史保持不变，新节点仅继承分叉点前的历史并附带分叉意图线索。

## 开发与运行

- **环境要求**：Temurin JDK 21（`JAVA_HOME` 指向 JDK 21）、Maven 3.9.16（仓库内置 `./mvnw.cmd`）。正式模式联网调用模型需设置环境变量 `DEEPSEEK_API_KEY`。
- **运行全部测试**：
  ```powershell
  .\mvnw.cmd test
  ```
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
- 工程开发规范：[AGENTS.md](AGENTS.md)
- 文档管理规范：[DOCUMENTATION.md](DOCUMENTATION.md)
- 首版基线需求与技术选型：[Sprig-v0.1-需求与实现计划.md](docs/_working/Sprig-v0.1-需求与实现计划.md)、[Sprig-v0.1-技术选型.md](docs/_working/Sprig-v0.1-技术选型.md)
