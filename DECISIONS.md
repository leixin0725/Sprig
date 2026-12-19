# Sprig 关键设计决策（DECISIONS）

本文记录在 Sprig v0.1 开发与验证中已确立、具有长期约束价值的架构决策。未经过明确评审，后续迭代不得擅自推翻。

通用 UI 设计原则、主题与验收约束见项目 Skill [sprig-ui-design](../.agents/skills/sprig-ui-design/SKILL.md)；本文只保留需要保护的重大工程决策，不重复其正文。

## D01 · 单进程 Java 桌面架构与显式装配
- **决策**：采用单 Maven 工程、Temurin JDK 21（类路径构建）、JavaFX 21、显式构造器装配（[SprigContext.java](src/main/java/com/sprig/bootstrap/SprigContext.java)），不引入 Spring 容器、本地 HTTP 服务或独立前端。
- **依据**：降低桌面端打包、调试与课程交付复杂度，核心业务逻辑完全由 Java 掌握。

## D02 · 双轨持久化：SQLite 管理状态 + 真实文件系统存放资源
- **决策**：工作区、话题树关系、对话消息、请求状态、固定引用、工具事件、提议决议与工作现场由 SQLite 承担（[DatabaseManager.java](src/main/java/com/sprig/persistence/DatabaseManager.java)）；节点认知（`cognition.md`）与普通 UTF-8 文本 资料直接落盘于真实目录（[NioWorkspaceStorage.java](src/main/java/com/sprig/persistence/NioWorkspaceStorage.java)），不维护文件内容数据库副本。
- 文件来源随用户消息写入 `message_files`，仅保存显式临时与固定文件引用。旧消息没有保存的临时引用无法追溯。工作区打开时用 `file_identities` 的文件系统标识识别唯一的同卷路径变化。应用内移动明确提供新旧路径，在同一 SQLite 事务内同步固定引用、消息来源、草稿与布局，事务失败时尝试移回原位。
- **工程约束**：
  - 每条连接强制开启 `PRAGMA foreign_keys = ON` 与 `busy_timeout = 5000`，主库开启 `WAL`。
  - 所有 `TEXT PRIMARY KEY` 显式声明 `NOT NULL`（规避 SQLite 默认允许文本主键为 `NULL` 的特性）。
  - 网络调用不得占用数据库写事务；重启时自动将遗留 `PENDING`/`STREAMING` 请求收敛为 `INTERRUPTED`。

## D03 · 组合优于继承的树状上下文模型
- **决策**：话题树只表达信息关系，工作台独立维护标签和分屏，不强制递归继承祖先历史，也不在建枝时复制父节点认知或固定引用。普通消息建枝只为所选消息建立可解除的固定引用（[TopicTreeService.java](src/main/java/com/sprig/application/TopicTreeService.java)、[ContextAssemblyService.java](src/main/java/com/sprig/application/ContextAssemblyService.java)）。
- **边界**：初始上下文由 Java 确定性组装（系统规范 + 分叉线索 + 显式引用 + 本节点与直接父节点认知 + 近期本节点对话），其余工作区资料由 Agent 按需检索获取；`cognition.md` 采用自由格式 Markdown 且不可单独删除。

## D04 · 低层模型协议与受限自控工具循环
- **决策**：直接调用 LangChain4j `StreamingChatModel`、`ChatRequest` 与 `ToolSpecification`（[LangChain4jModelClient.java](src/main/java/com/sprig/model/LangChain4jModelClient.java)），不使用 `AI Services` / `ChatMemory`。
- **工程约束**：
  - 默认透传 `thinking.type=disabled`，仅在 `FinishReason.STOP` 视为正常完成，显式区分 `LENGTH`、`CANCELLED`、未知终态与失败。
  - 单次请求限制最多 `6` 轮工具调用、总超时 `90s`、单工具结果截断 `6000` 字符；`propose_branch` 仅输出结构化建议，须用户确认后才建枝；取消或重试不自动重放既有文件副作用。

## D05 · 受限局部 WebView 排版与原生交互
- **决策**：导航、标签、分屏、Composer 和文件编辑使用 JavaFX 原生控件。聊天与 Markdown 文档共用 [MarkdownRenderService](src/main/java/com/sprig/ui/MarkdownRenderService.java) 和 [ReadingView](src/main/java/com/sprig/ui/ReadingView.java)。每个阅读区使用一个局部 WebView，消息交互由 Java 校验并派发。
- **文字渲染**：2026-12-12 在 Windows 125% 缩放、JavaFX 21.0.5 下对照，WebView 的 LCD 模式产生彩色笔画边缘，改用与原生界面一致的灰度抗锯齿。原生小字换用微软雅黑 UI 后横画更均匀。将字号取整到物理像素未稳定改善观感，保留原缩放逻辑。字体微调指令缺失的独立影响尚未证实。
- **脚本边界**：为支持局部更新、原位编辑、代码高亮、公式排版、精确选区、查找和滚动，阅读页通过 CSP 的 SHA-256 白名单只允许运行随包提供的固定脚本。保留 HTML 转义和 URL 清洗，禁止内容脚本、远程加载、外部导航及通用 Java 桥。
- **图片边界**：Java 校验工作区内相对路径、真实文件位置和位图内容后才内嵌 PNG、JPEG 或 GIF。随包 Emoji 位图仅来自静态资源。图片读取仅供阅读区使用，不扩大文本文件工具权限。

## D06 · 统一使用 Lucide 图标
- **决策**：本项目内的图标统一采用 Lucide。
- **约束**：界面新增或调整图标时统一使用 Lucide 图标，避免混用其他图标集以保持视觉风格一致。

## 已迁移 · D07 工作台排版与对齐
原 D07 的排版、交互状态与验收约束已由项目 Skill [sprig-ui-design](../.agents/skills/sprig-ui-design/SKILL.md) 接管，现行规则以该 Skill 为准。本条目仅保留追溯入口，不再在此维护规则正文。

## D08 · 自包含分发与用户环境隔离
- **决策**：以独立、自包含、可完整移除的桌面应用交付，遵循**开箱即用、卸载即净、环境隔离**。用户无须开发环境或额外系统配置即可使用核心功能。
- **工程约束**：
  - **运行与安装**：随包提供必要的 Java 运行时及原生依赖，优先支持解压即用，普通用户权限即可运行。不修改系统或用户环境变量、注册表、文件关联、开机启动项等系统配置，也不要求用户手动配置环境变量。
  - **进程与依赖**：不安装系统服务，退出后不遗留后台进程。本地功能可离线运行，网络功能保持明确调用边界。核心功能不得依赖外部运行时、数据库或第三方软件，仅按需调用用户已有的系统能力或可选外部集成。
  - **数据与清理**：配置、缓存、日志与临时文件集中管理，持久化位置边界明确且可列举；应用自身的非用户数据可被完整清理，用户工作区与创作成果默认保留。
- **选型优先级**（功能满足前提下）：JDK 标准库及已有依赖 > 成熟轻量的 Maven Java 库 > 随包独立原生组件 > 用户已有系统能力 > 可选外部服务或第三方软件。需要额外安装 Python、Node.js、Docker、独立数据库或常驻服务的方案不作为核心基础设施。

## D09 · 资源节制与按需运行
- **决策**：将内存占用、发行体积、启动耗时和后台开销视为核心质量属性；未使用的功能原则上不应持续消耗显著的运行时资源。决策优先级为：**功能正确性与数据安全 > 用户环境隔离 > 运行时资源效率 > 发行体积 > 实现便利性**。
- **工程约束**：
  - **按需与有界**：非启动必需组件延迟初始化；仅加载当前任务所需数据，已持久化数据不长期全量驻留内存；大文件优先流式、分页或分块处理；缓存设容量上限与淘汰策略；重型任务限制并发，后台优先事件驱动而非无意义的轮询或预计算。
  - **生命周期与释放**：重型界面与运行时组件区分状态与实例生命周期，明确创建、复用与释放机制，避免随历史数据量无限增长；文件句柄、数据库连接、线程、监听器与原生资源及时释放。
  - **依赖引入**：引入有明显资源成本的新依赖前，须评估现有依赖能否替代、传递依赖与发行体积增量、启动及空闲内存影响，以及能否按需初始化和释放；避免功能重叠或仅使用极少能力的重型框架。
- **验证基准**：以操作系统观测的进程实际内存为主要指标（辅以 JVM 堆/非堆与原生内存分析），覆盖冷启动、空主页、常规与大型工作区、长对话、多标签分屏、大文件处理、反复开关、长时运行及发行包体积。暂不预设硬性 MB 阈值；基于实测基线对比重大功能合并前后的变化，显著退化须说明原因与必要性。
