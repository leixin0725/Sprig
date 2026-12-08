# 阶段 04 · 认知与上下文 Task

> 依据：[Sprig-v0.1-plan.md](./Sprig-v0.1-plan.md) · [Sprig-v0.1-需求与实现计划.md](./Sprig-v0.1-需求与实现计划.md)（FR-04、FR-05、FR-06）· [Sprig-v0.1-技术选型.md](./Sprig-v0.1-技术选型.md)

## 1. 从现状确定边界

### 现状核查
- 阶段 02、03 已完成并汇合：树状工作台（手动建枝、改写建枝、归档/删除、双栏）、`WorkspaceFileService`、`WorkspaceSearchService`、`AgentToolRegistry` 与 `ChatService` 工具循环。
- 当前 `LangChain4jModelClient` 仅使用固定默认 `systemPrompt`，尚未将当前节点与直接父节点的 `cognition.md`、分叉意图、显式引用与预算控制注入初始请求，也未持久化固定引用或提供请求检查视图。

### 阶段 04 目标与边界
1. **认知生命周期与提示词引导**：所有建枝入口确保节点认知文件可用；系统提示词明确引导 Agent 区分“已确认决定”“资料依据”“暂定假设”，按需调用 `write_workspace_file` 维护本节点 `cognition.md`，不机械复制父节点认知。
2. **固定引用与临时引用（`ReferenceService`）**：
   - 新增 SQLite 表 `node_references` 持久化固定引用（`FILE` / `NODE`），临时引用仅作用于单次发送。
   - 严格分支隔离（引用只属于指定 `nodeId`，建枝不复制固定引用）。
3. **确定性组合式上下文（`ContextAssemblyService`）**：
   - 设定明确首版预算：`TOTAL_CONTEXT_CHAR_BUDGET = 12000`、`SHORT_FILE_CHAR_LIMIT = 2500`、`RECENT_HISTORY_MESSAGES = 16`。
   - 混合加载：短文件预算内直注正文；长文件提供路径与读取入口；话题节点优先载入 `cognition.md`；已归档/缺失目标明确反馈不可用。
   - 来源去重：同一文件或节点仅载入一次。
   - 分叉线索：携带 `forkIntent` 与分叉起点提示，明确旧分支后续回答不作为当前分支结论。
4. **轻量请求与用量检查**：
   - 保存最近请求的 `RequestInspectionRecord`（上下文来源清单、预算占用、工具调用摘要、模型调用次数、输入/输出 Token 与延迟）。
   - `ChatView` 提供“引用”与“请求检查”入口。

## 2. 类与接口设计

- `com.sprig.domain`：
  - `ReferenceTargetType` (`FILE`, `NODE`)、`ReferenceScope` (`PINNED`, `TEMPORARY`)
  - `ContextReference(String id, String nodeId, ReferenceTargetType targetType, String targetRef, String displayLabel, ReferenceScope scope, Instant createdAt)`
  - `ContextSourceReport(String label, String sourceKey, String loadMode, int charsUsed, String note)`
  - `RequestInspection(String requestId, String nodeId, int totalChars, int budgetChars, List<ContextSourceReport> sources, List<ToolCallSummary> toolCalls, int modelCalls, int inputTokens, int outputTokens, long latencyMs)`
- `com.sprig.application`：
  - `ReferenceRepository` + `SqliteReferenceRepository`
  - `ReferenceService`：添加/列举/解除固定引用
  - `ContextAssemblyService`：确定性组装 `AssembledContext(String systemPrompt, List<ChatMessage> recentHistory, List<ContextSourceReport> sources, int totalChars, int budgetChars)`
  - `ChatService`（增强）：发送前调用 `ContextAssemblyService` 构建请求，保存并暴露 `getLastInspection(nodeId)`
- `com.sprig.ui.ChatView`（增强）：增加“引用”管理（添加/解除固定引用、勾选本次临时引用）与“请求检查”弹窗

## 3. 验收与原子提交划分

1. **提交 1：`feat(context): 实现节点固定/临时引用持久化与确定性上下文构建`**
   - 验收：`ContextAssemblyAndReferenceTest` 通过（短/长文件混合加载、节点引用优先读认知、来源去重、分支隔离、归档/失效反馈、分叉线索提示）。
2. **提交 2：`feat(ui): 接入上下文组装、引用管理与请求用量检查界面`**
   - 验收：全套测试通过，`SprigLauncher --smoke-exit` 与 `PreviewLauncher --smoke-exit` 正常启动退出。
