# Sprig 关键设计决策（DECISIONS）

本文记录在 Sprig v0.1 开发与验证中已确立、具有长期约束价值的架构决策。未经过明确评审，后续迭代不得擅自推翻。

## D01 · 单进程 Java 桌面架构与显式装配
- **决策**：采用单 Maven 工程、Temurin JDK 21（类路径构建）、JavaFX 21、显式构造器装配（[SprigContext.java](src/main/java/com/sprig/bootstrap/SprigContext.java)），不引入 Spring 容器、本地 HTTP 服务或独立前端。
- **依据**：降低桌面端打包、调试与课程交付复杂度，核心业务逻辑完全由 Java 掌握。

## D02 · 双轨持久化：SQLite 管理状态 + 真实文件系统存放资源
- **决策**：工作区、话题树关系、对话消息、请求状态与固定引用由 SQLite 承担（[DatabaseManager.java](src/main/java/com/sprig/persistence/DatabaseManager.java)）；节点认知（`cognition.md`）与普通 `.txt`/`.md` 资料直接落盘于真实目录（[NioWorkspaceStorage.java](src/main/java/com/sprig/persistence/NioWorkspaceStorage.java)），不维护文件内容数据库副本。
- **工程约束**：
  - 每条连接强制开启 `PRAGMA foreign_keys = ON` 与 `busy_timeout = 5000`，主库开启 `WAL`。
  - 所有 `TEXT PRIMARY KEY` 显式声明 `NOT NULL`（规避 SQLite 默认允许文本主键为 `NULL` 的特性）。
  - 网络调用不得占用数据库写事务；重启时自动将遗留 `PENDING`/`STREAMING` 请求收敛为 `INTERRUPTED`。

## D03 · 组合优于继承的树状上下文模型
- **决策**：话题树用于组织导航与父子双栏展示，不强制递归继承祖先历史，也不在建枝时复制父节点认知或固定引用（[TopicTreeService.java](src/main/java/com/sprig/application/TopicTreeService.java)、[ContextAssemblyService.java](src/main/java/com/sprig/application/ContextAssemblyService.java)）。
- **边界**：初始上下文由 Java 确定性组装（系统规范 + 分叉线索 + 显式引用 + 本节点与直接父节点认知 + 近期本节点对话），其余工作区资料由 Agent 按需检索获取；`cognition.md` 采用自由格式 Markdown 且不可单独删除。

## D04 · 低层模型协议与受限自控工具循环
- **决策**：直接调用 LangChain4j `StreamingChatModel`、`ChatRequest` 与 `ToolSpecification`（[LangChain4jModelClient.java](src/main/java/com/sprig/model/LangChain4jModelClient.java)），不使用 `AI Services` / `ChatMemory`。
- **工程约束**：
  - 默认透传 `thinking.type=disabled`，仅在 `FinishReason.STOP` 视为正常完成，显式区分 `LENGTH`、`CANCELLED`、未知终态与失败。
  - 单次请求限制最多 `6` 轮工具调用、总超时 `90s`、单工具结果截断 `6000` 字符；`propose_branch` 仅输出结构化建议，须用户确认后才建枝；取消或重试不自动重放既有文件副作用。

## D05 · 受限局部 WebView 排版与原生交互
- **决策**：树导航、双栏输入、引用与文件编辑使用 JavaFX 原生控件；对话排版复用 `commonmark-java`（GFM 表格）+ 局部 `WebView`（[MarkdownRenderService.java](src/main/java/com/sprig/ui/MarkdownRenderService.java)），内置 AAEL 浅色与 Nessum 深色 CSS。
- **安全约束**：开启 `escapeHtml(true)` 与 `sanitizeUrls(true)`，禁用 WebView JavaScript、限制外部导航与远程资源加载。

## D06 · 统一使用 Lucide 图标
- **决策**：本项目内的图标统一采用 Lucide。
- **约束**：界面新增或调整图标时统一使用 Lucide 图标，避免混用其他图标集以保持视觉风格一致。
