# 阶段 01 · 基础 Chat Task

> 依据：[Sprig-v0.1-plan.md](./Sprig-v0.1-plan.md) · [Sprig-v0.1-需求与实现计划.md](./Sprig-v0.1-需求与实现计划.md)（FR-01、FR-06）· [Sprig-v0.1-技术选型.md](./Sprig-v0.1-技术选型.md) · [AGENTS.md](../../AGENTS.md)

## 1. 从现状确定边界

### 现状核查
- 阶段 00 已验证 JDK 21 + Maven Wrapper + JavaFX 21.0.5 + commonmark-java 0.24.0 + SQLite JDBC 3.49.1.0 + LangChain4j 1.24.1 联编与基础探针。
- 现有代码仅含 `probe` 探针类与 `MarkdownRenderService`（含 AAEL 浅色 / Nessum 深色 CSS）。
- `DEEPSEEK_API_KEY` 当前未设置，模型层需支持“真实 DeepSeek（有 Key 时）+ 离线可控假模型（预览/测试）”双通道，缺失 Key 时在发起真实请求时给出明确提示，不崩溃。

### 阶段 01 目标与边界
- **交付可日常使用的单节点基础 Chat**，作为阶段 02/03 并行开发的稳定基线。
- **包含**：工作区创建/打开/切换、初始节点自动建目录与 `cognition.md`、对话历史 SQLite 持久化与重启恢复、先落库再后台流式请求、按 `(workspaceId, nodeId, requestId)` 回写终态、同节点防重入、多节点并发、取消与手动重试、多行长文输入、原文复制、Markdown + 表格渲染与深浅主题切换、正式入口 `SprigLauncher` 与离线预览入口 `PreviewLauncher`。
- **不包含**：话题树展开与多节点切换 UI、父子双栏、历史改写建枝、Agent 工具循环、文件管理侧栏与引用系统（留待阶段 02–04）。

## 2. 社区实现与参考

- **LangChain4j 1.24.1 低层接口**：直接构造 `ChatRequest`（`SystemMessage` + `UserMessage` + `AiMessage`），不使用 `AI Services` / `ChatMemory`，由 Sprig 数据库掌握原始历史。
- **SQLite 并发与恢复**：每条连接启用 `PRAGMA foreign_keys = ON` 与 `PRAGMA busy_timeout = 5000`，主库开启 `PRAGMA journal_mode = WAL`；所有 `TEXT PRIMARY KEY` 显式声明 `NOT NULL`；启动时将遗留 `PENDING`/`STREAMING` 请求收敛为 `INTERRUPTED`。

## 3. 复用与取舍

| 能力 | 决策 | 说明 |
| --- | --- | --- |
| Markdown 渲染与双主题 | 直接复用阶段 00 `MarkdownRenderService` 与 CSS | 补全消息气泡/对话流 HTML 拼装，沿用 `escapeHtml(true)` 与 CSP 限制 |
| 模型流式适配 | 将阶段 00 `StreamingProbeService` 演进为正式 `ModelClient` 接口与 `LangChain4jModelClient` | 增加 `FakeModelClient` 供测试与 `PreviewLauncher` 使用 |
| 界面布局 | JavaFX 原生控件 + 局部 `WebView` 阅读区 | `ChatPane` 独立封装，便于阶段 02 父子双栏直接复用两个实例 |

## 4. 类与接口设计

### `com.sprig.domain`（纯 Java 领域模型）
- `Workspace(String id, String name, String rootRelativePath, Instant createdAt, Instant updatedAt)`
- `TopicNode(String id, String workspaceId, String parentId, String title, String dirRelativePath, boolean archived, Instant createdAt, Instant updatedAt)`
- `MessageRole` (`SYSTEM`, `USER`, `ASSISTANT`)
- `RequestStatus` (`PENDING`, `STREAMING`, `COMPLETED`, `CANCELLED`, `TRUNCATED`, `FAILED`, `INTERRUPTED`)
- `ChatMessage(String id, String nodeId, String requestId, MessageRole role, String content, RequestStatus status, String errorMessage, Instant createdAt)`
- `ChatRequestRecord(String id, String workspaceId, String nodeId, String userMessageId, String assistantMessageId, RequestStatus status, String errorMessage, Instant createdAt, Instant updatedAt)`

### `com.sprig.application`（用例与契约）
- 仓储与客户端端口：
  - `WorkspaceRepository`：工作区与初始节点事务创建、列表、按 ID 查询
  - `NodeRepository`：节点查询、标题更新
  - `MessageRepository`：按节点查询消息、原子创建用户消息+占位助手消息+请求记录、更新助手消息内容与终态、重启恢复未完请求
  - `WorkspaceStorage`：确保工作区与节点目录及 `cognition.md` 存在、失败清理
  - `ModelClient`：`ModelExecution streamChat(List<ChatMessage> history, Consumer<String> onDelta, Consumer<ModelTerminal> onComplete)`
  - `ModelTerminal`（`record`）：终态类型、最终文本、token 用量（可空）、原始 finishReason、异常信息
- 应用服务：
  - `WorkspaceService`：`createWorkspace(name)`（协调目录/认知文件与 DB 事务，部分失败回滚并清理）、`listWorkspaces()`、`openOrCreateDefaultWorkspace()`、`ensureNodeResources(workspace, node)`
  - `ChatService`：
    - `loadMessages(nodeId)`
    - `sendMessage(workspaceId, nodeId, content, listener)`：校验非空与同节点无在途请求 → 先落库（用户消息 + 占位助手消息 + `PENDING` 请求）→ 派发后台执行 → 按 `(workspaceId, nodeId, requestId)` 回调增量与终态落库
    - `cancelRequest(nodeId)`
    - `retryRequest(workspaceId, nodeId, failedRequestId, listener)`：复用原用户消息重新发起请求，不重复插入用户消息
    - `isNodeBusy(nodeId)`

### `com.sprig.persistence`（SQLite + NIO 实现）
- `DatabaseManager`：建表迁移（`workspaces`, `nodes`, `chat_messages`, `chat_requests`），统一开启 `foreign_keys=ON`、`busy_timeout=5000`、`journal_mode=WAL`
- `SqliteWorkspaceRepository`、`SqliteNodeRepository`、`SqliteMessageRepository`
- `NioWorkspaceStorage`：在 `baseDataDir/workspaces/<workspaceId>/` 下创建 `files/` 与 `nodes/<nodeId>/cognition.md`

### `com.sprig.model`（模型适配）
- `LangChain4jModelClient`：读取 `DEEPSEEK_API_KEY`（缺省或为空时返回明确错误而非崩溃），配置 `thinking.type=disabled`
- `FakeModelClient`：用于离线测试与 `PreviewLauncher` 的流式假模型

### `com.sprig.ui` 与 `com.sprig.bootstrap`
- `ChatView`（可复用 JavaFX 面板，阶段 02 双栏直接复用）：顶部节点标题/状态、局部 `WebView` 对话阅读区（支持原文复制与主题切换）、多行 `TextArea`（`Ctrl+Enter` 发送、`Enter` 换行）、发送/取消/重试按钮
- `MainWindow`：顶部工作区切换与新建、主题切换、内嵌 `ChatView`
- `SprigApp`、`SprigLauncher`（正式入口，默认数据目录 `./sprig-data` 或系统应用数据目录）、`PreviewLauncher`（离线示例入口，内存假模型与临时目录）

## 5. 执行分工

- 本阶段由**主代理串行推进**（共享领域模型与 SQLite 表结构紧密耦合）：
  1. 领域模型 + SQLite Schema + 仓储与 NIO 目录初始化 + 单元测试（提交 1）。
  2. `ChatService` 请求状态机、防重入、并发隔离、取消与重试 + 假模型测试（提交 2）。
  3. JavaFX `ChatView` + `MainWindow` + `SprigLauncher` + `PreviewLauncher` + 冒烟启动验证（提交 3）。

## 6. 验收与原子提交划分

1. **提交 1：`feat(persistence): 实现工作区、节点与对话历史的 SQLite 与目录持久化`**
   - 验收：`WorkspaceStorageAndRepositoryTest` 通过（创建/打开/切换、初始化部分失败恢复、重启恢复中断请求）。
2. **提交 2：`feat(application): 实现基础 Chat 用例、请求状态机与并发/取消/重试控制`**
   - 验收：`ChatServiceTest` 通过（先落库后调用、同节点防重入、多节点并发不串线、取消/截断/失败/落库失败处理、手动重试不重复用户消息）。
3. **提交 3：`feat(ui): 实现单节点基础 Chat 界面、正式入口与离线预览入口`**
   - 验收：全套测试通过，`SprigLauncher --smoke-exit` 与 `PreviewLauncher --smoke-exit` 均正常启动退出。
