# 阶段 03 · Agent 工具 Task

> 依据：[Sprig-v0.1-plan.md](./Sprig-v0.1-plan.md) · [Sprig-v0.1-需求与实现计划.md](./Sprig-v0.1-需求与实现计划.md)（FR-02、FR-03、FR-06）· [Sprig-v0.1-技术选型.md](./Sprig-v0.1-技术选型.md)

## 1. 从现状确定边界

### 现状核查
- 阶段 00 已验证 LangChain4j `ToolExecutionRequest` / `CompleteToolCall` / `FinishReason.TOOL_EXECUTION` 及 `WorkspaceFileProbe` 真实路径边界。
- 阶段 01 已建立 `ModelClient`、`ChatService` 与 `NioWorkspaceStorage`。
- 与阶段 02 共享契约：`NodeRepository.listActiveByWorkspaceId(workspaceId)`、`TopicTreeService.createChildNode(...)` 与 `WorkspaceStorage.resolveWorkspaceRoot(...)`。

### 阶段 03 目标与边界
1. **受限工具循环**：在 `LangChain4jModelClient` 与 `ChatService` 中支持多轮工具调用（最大轮次 `6`、单工具结果最大 `6000` 字符、单次请求总超时 `90s`），按 `ToolExecutionRequest.id()` 配对回传 `ToolExecutionResultMessage`，在界面展示工具调用与未完成状态；取消或失败后不自动重放已执行的写入/删除。
2. **共享文件服务（`WorkspaceFileService`）**：用户侧文件浏览/编辑/导入/粘贴建档与 Agent 文件工具共用同一服务。支持公共目录（`files/`）与节点目录（`nodes/<nodeId>/`）的 UTF-8 `.txt`/`.md`；同文件写入使用基于归一化真实路径的局部锁串行化；禁止删除 `cognition.md`、禁止访问 `sprig.db` 或工作区外路径。
3. **跨节点检索（`WorkspaceSearchService`）**：对有效节点（`archived = 0`）的标题与 `chat_messages` 做 SQLite `instr` 子串匹配，对有效节点目录与公共 `files/` 下的 `.txt`/`.md` 按需扫描，返回可定位片段与读取入口。
4. **结构化分支建议**：`propose_branch` 工具向 UI 发出结构化分支建议（标题、意图、理由）；UI 展示可操作建议卡片，用户点击“采纳建枝”才调用 `TopicTreeService.createChildNode`，忽略则保持树不变。

## 2. 类与接口设计

- `com.sprig.application.WorkspaceFileService`：
  - `listFiles(String workspaceId, String relativeDir)`（过滤内部数据，区分公共与节点文件）
  - `readTextFile(String workspaceId, String relativePath)`
  - `writeTextFile(String workspaceId, String relativePath, String content)`
  - `deleteTextFile(String workspaceId, String relativePath)`（拒绝删除 `cognition.md`）
  - `importFile(String workspaceId, String targetRelativeDir, Path externalSource)`
- `com.sprig.application.WorkspaceSearchService`：
  - `search(String workspaceId, String keyword, int maxHits)`：返回 `SearchHit(HitSourceType, nodeId, relativePath, title, snippet)`
- `com.sprig.tools.AgentToolRegistry`：
  - `list_workspace_files`、`read_workspace_file`、`write_workspace_file`、`delete_workspace_file`
  - `search_workspace`、`read_node_messages`
  - `propose_branch`（收集结构化 `BranchSuggestion` 回调给 UI）
- `com.sprig.application.ModelClient`（扩展）：支持传入 `ToolContext`（工具定义 + 工具执行器 + 工具进度回调），`LangChain4jModelClient` 实现工具循环。
- `com.sprig.ui.WorkspaceFilesPanel`：在左侧导航与树共存，支持浏览、导入、粘贴建档、编辑和删除 `.txt`/`.md`（与 `cognition.md` 共用编辑器）。
- `com.sprig.ui.ChatView`（增强）：展示工具执行摘要与可采纳/忽略的 `BranchSuggestion` 卡片。

## 3. 执行分工与验收提交

待阶段 02 节点范围契约落地后，按依赖推进：
1. **提交 1：`feat(persistence): 实现工作区共享文件服务与跨节点中文检索`**
   - 验收：`WorkspaceFileAndSearchTest` 通过（路径越界、认知文件删除保护、归档节点过滤、中文短词检索）。
2. **提交 2：`feat(tools): 实现受限 Agent 工具循环、文件/检索工具与分支建议工具`**
   - 验收：`AgentToolLoopTest` 通过（整批调用、按 ID 回传、轮次/长度上限、取消不重放副作用、分支建议结构化输出）。
3. **提交 3：`feat(ui): 接入工作区文件浏览编辑面板、工具状态与分支建议交互`**
   - 验收：全套测试通过，`SprigLauncher --smoke-exit` 与 `PreviewLauncher --smoke-exit` 正常启动退出。
