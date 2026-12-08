# 阶段 02 · 树状工作台 Task

> 依据：[Sprig-v0.1-plan.md](./Sprig-v0.1-plan.md) · [Sprig-v0.1-需求与实现计划.md](./Sprig-v0.1-需求与实现计划.md)（FR-01、FR-02、FR-03）· [Sprig-v0.1-技术选型.md](./Sprig-v0.1-技术选型.md)

## 1. 从现状确定边界

### 现状核查
- 阶段 01 已交付单节点基础 Chat（`WorkspaceService`、`ChatService`、`ChatView`、`MainWindow`、`SqliteNodeRepository`、`SqliteMessageRepository`）。
- `TopicNode` 与 `nodes` 表已预留 `parent_id`、`fork_source_message_id`、`fork_intent`、`archived` 字段。
- `ChatView` 已按单节点独立封装消息加载、草稿缓存与 `(workspaceId, nodeId, requestId)` 流式隔离，可直接被父子双栏复用。

### 阶段 02 目标与边界
- **展开话题**：支持手动创建子节点，以及从历史用户 Prompt 改写建枝（保留分叉源消息 ID 与意图，原节点对话与后续回答完整保留，新节点历史仅包含分叉点之前的历史 + 新 Prompt，并自动创建独立目录与 `cognition.md`，父节点认知不变）。
- **父子双栏与树导航**：左侧 `TreeView<TopicNode>` 展示层级、标题与在途/归档标识；选择根节点时单栏显示，选择非根节点 C（父节点为 B）时双栏并排显示 B 与 C，两栏各自保留草稿、焦点与在途请求。
- **节点生命周期（归档与删除）**：
  - **归档**：将目标节点及其未归档子孙节点标记 `archived = 1`，保留物理目录、认知文件与原始对话，但退出常规检索与自动上下文选择（提供 `listActiveNodes(workspaceId)` 契约供阶段 03/04 使用）；若有在途请求则先取消。支持取消归档。
  - **删除**：禁止删除工作区唯一根节点；删除非根节点时取消其（及子孙节点）在途请求，级联删除 DB 记录与物理目录（`nodes/<nodeId>`）。

## 2. 类与接口设计

- `com.sprig.application.NodeRepository`（扩展）：
  - `listActiveByWorkspaceId(String workspaceId)`：仅返回 `archived = 0` 的有效节点
  - `setArchived(List<String> nodeIds, boolean archived)`
  - `deleteByIds(List<String> nodeIds)`
  - `copyMessagesToFork(String sourceNodeId, String newNodeId, String upToBeforeMessageId)` 或由 `TopicTreeService` 协调 `MessageRepository` 复制分叉前历史
- `com.sprig.application.TopicTreeService`：
  - `createChildNode(String workspaceId, String parentNodeId, String title)`
  - `forkFromUserMessage(String workspaceId, String sourceNodeId, String sourceUserMessageId, String newTitle, String newPrompt, String intent)`：校验源消息属于 `USER`、复制分叉点前的历史到新节点（不含被改写的旧 Prompt 及其后续回答）、创建独立目录与 `cognition.md`、返回新节点及是否需要立即发送 `newPrompt`
  - `archiveSubtree(String workspaceId, String nodeId)` / `unarchiveNode(String workspaceId, String nodeId)`
  - `deleteSubtree(String workspaceId, String nodeId)`
  - `listActiveNodes(String workspaceId)` / `listAllNodes(String workspaceId)`
- `com.sprig.ui.TopicTreePanel`：封装工作区 `TreeView<TopicNode>` 与新建子节点/归档/删除操作
- `com.sprig.ui.ChatView`（增强）：增加“从某条用户消息改写建枝”入口，支持单栏/双栏并存
- `com.sprig.ui.MainWindow`（增强）：左侧 `TopicTreePanel`，右侧按当前节点动态切换单栏或父子双栏 `SplitPane`

## 3. 执行分工与验收提交

由主代理先完成 `TopicTreeService` 与持久化扩展（提交 1），再完成 `TopicTreePanel` 与父子双栏 UI 集成（提交 2）。
1. **提交 1：`feat(application): 实现话题建枝、历史改写分叉与节点归档删除用例`**
   - 验收：`TopicTreeServiceTest` 通过（手动建子节点、历史改写不破坏原对话、父节点认知不变、归档子树退出有效范围、删除清理目录与 DB）。
2. **提交 2：`feat(ui): 接入话题树导航、父子双栏并行讨论与改写建枝交互`**
   - 验收：全套测试通过，`SprigLauncher --smoke-exit` 与 `PreviewLauncher --smoke-exit` 正常启动退出。
