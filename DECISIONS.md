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

## D08 · 常用文件采用进程内解析库与受限写事务
- **决策**：PDF、Office、ODF 与图片通过独立适配模块 `com.sprig.document` 调用 PDFBox、POI、ODFDOM、JDK ImageIO 与 TwelveMonkeys，由 [DocumentService](src/main/java/com/sprig/application/DocumentService.java) 统一编排；不引入 Office/Python/Docker/后台服务/浏览器内核，不捆绑本地 OCR 或视觉权重，不改系统关联或 PATH。
- **边界与约束**：
  - 导入保留原件字节：流式复制到受控临时文件，经后缀、魔数、容器解析、宏/活动内容与体积限制后原子提交；必须区分可编辑文本、可管理文件与 Agent 可操作文件，二进制不得借通用文本写入/删除工具绕过保护。
  - 新增格式不在 UI 建立内部阅读标签或文档预览器；用户显式点击来源才用系统默认应用打开原件，Agent 不自动启动外部程序、不访问外部链接或执行文档内脚本/宏。
  - 写入必须携带读取时版本与期望旧值，只允许格式适配器验证过的局部操作；先写同目录临时文件，关闭后用库重开核对目标值与非目标关键不变量，再复核源文件版本并原子替换。并发修改、文件占用、签名/加密/活动内容或无法安全替换时停止写入，不留下半写目标。
  - 备份/另存服从用户要求：明确要求备份但备份失败时必须中止；不要求备份时不强制创建；单格/单段等低风险原位修改与结构性操作采用不同默认备份策略，结果必须报告实际路径。
  - 来源引用保存定位、短摘录与版本快照；上下文组装只注入路径、类型、已知范围、短摘录与可用动作，不因组装而打开文档；内容变化用版本比较标为“版本已变化”，移动沿用引用迁移。
  - PDF 阅读优先使用 PDFBox 原生文字、字体映射与局部坐标。由 Agent 按任务核对影响答案的图文缺失，避免默认逐页发送或捆绑独立推理环境。保留原始抽取用于写回验证。
  - 视觉识别仅按轮次、按用户许可提交必要页或图片给本轮配置的模型。用户主动上传并随消息发送的 PDF 已授权本轮模型读取该附件版本。Agent 自行发现的工作区文件及普通引用仍需确认，PDF 按本轮文件版本复用决定，页面范围由 Agent 选择。图片字节不进入工具文本、日志、SQLite 或检索缓存；模型循环须在匹配完工具响应后追加带来源图片消息。
- **依据**：课程交付与离线可用要求排除重运行时；常用文件必须真实可读、可定位、可验证写回，不能以“能导入”或“重开成功”代替保真与权限边界。旧版 DOC/XLS/PPT 首期只读，复杂版式/样式在真实样本回归前明确拒绝。

## 已迁移 · D07 工作台排版与对齐
原 D07 的排版、交互状态与验收约束已由项目 Skill [sprig-ui-design](../.agents/skills/sprig-ui-design/SKILL.md) 接管，现行规则以该 Skill 为准。本条目仅保留追溯入口，不再在此维护规则正文。
