# Sprig v0.1 技术栈调研与选型

> 2026-12-08 ｜ 技术选型定稿 ｜ 依据 [项目宪章](./Sprig-项目宪章.md)、[首版需求](./Sprig-v0.1-产品需求文档.md) 和 [工程约定](../AGENTS.md)

**首版采用单进程 Java 桌面架构。** JavaFX 管理双栏交互，局部 WebView 展示 Markdown，纯 Java 服务维护话题、引用和请求状态。Agent 负责回答、提出分支和按需使用基础工具。分支归属与引用继承由用户操作决定，不增加逐轮意图分类或后台规划。

产品规则和验收场景以[首版需求](./Sprig-v0.1-产品需求文档.md)为准。本文只记录技术选择、依据及会影响架构的约束。

## 1. 技术栈与课程约束

| 层次 | 首版采用 | 选择依据与边界 |
| --- | --- | --- |
| 工程 | Temurin JDK 21、Maven 3.9.16、Maven Wrapper、IntelliJ IDEA | 一个 Maven 工程，编译目标 21，按包隔离职责。首轮使用类路径构建，避免把 JPMS 与第三方模块兼容问题放在试用前面。 |
| 桌面与阅读 | [OpenJFX 21.0.13.1](https://gluonhq.com/products/javafx/openjfx-21-release-notes/) 的 controls、fxml、web，配合 Scene Builder 和 [commonmark-java](https://github.com/commonmark/commonmark-java) | 原生控件承担交互，聊天正文独立渲染。正式界面与预览复用同一套视图。 |
| 业务 | Java 21 的 record、枚举、接口、显式构造器装配 | 自有代码掌握话题关系、引用、检索范围与请求生命周期。无需 Spring 容器和本机 HTTP 服务。 |
| 模型 | [LangChain4j BOM 1.24.1](https://docs.langchain4j.dev/get-started/) 管理 `langchain4j-open-ai`，首接 [DeepSeek Flash](https://api-docs.deepseek.com/zh-cn/quick_start/pricing/) | 低层流式接口处理协议，Java 显式控制工具调用与终止条件。初始模型 ID 用 `deepseek-flash`，在适配器配置中集中维护。 |
| 持久化与检索 | JDBC、[Xerial sqlite-jdbc 3.54.1.0](https://github.com/xerial/sqlite-jdbc/releases/tag/3.54.1.0)、SQLite 子串匹配 | 单人本地文件，无需安装数据库服务。先保证中文短词、原文定位和话题归属。 |
| 验证与交付 | JUnit Jupiter 5、SLF4J 2.0 + 同版本 simple 实现、[jpackage](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jpackage.html) | 完整 IDEA 源码工程必交，Windows 应用镜像作为方便试用的附加产物。 |

**构建基线。** 当前 IDEA 与 Maven 使用 Temurin 21，终端默认 Java 25。[Maven Wrapper](https://maven.apache.org/tools/mavenwrapper.html) 只固定 Maven 版本，编译与打包统一使用 JDK 21。上表为首版依赖基线，具体补丁版本以联编通过后的 POM 为准。

**课程依据。** Java 承担核心功能，网页 HTML/JS 不计有效 Java 行数。开发模式、规模门槛与本人撰写课程报告的要求见[作业指南](../20261203_Requirements_fin/20261203%20java大作业要求与模板指南.md)，编码和交付偏好见[评分标尺](../20261203_Requirements_fin/20261203%20java工程偏好与评分标尺.md)。

## 2. UI 与 Markdown

### 2.1 界面选型

| 方案 | 最直接的收益 | 对 Sprig 的代价与结论 |
| --- | --- | --- |
| **JavaFX + FXML/CSS** | [TreeView](https://openjfx.io/javadoc/21/javafx.controls/javafx/scene/control/TreeView.html) 表达层级，[SplitPane](https://openjfx.io/javadoc/21/javafx.controls/javafx/scene/control/SplitPane.html) 调整双栏宽度。 | 选作主界面。两栏复用同一聊天视图，草稿、焦点和滚动位置按节点保存。 |
| **局部 WebView** | 可用网页 CSS 还原已有的两套排版，保留正文选取和表格滚动。 | 每个可见聊天栏各用一个阅读区。输入、分支、引用操作留在原生控件，避免每条消息创建浏览器组件。 |
| 浏览器 + React / TypeScript + Vite | [Fast Refresh](https://vite.dev/guide/features.html) 适合频繁改版，网页组件丰富。 | 正式采用需要第二套构建、本机接口、流式取消协议及访问保护。若将来要求浏览器直接使用，可沿用 Java 用例边界，增加传输适配器。 |
| Electron + Web UI + Java | 可固定 Chromium 渲染环境，复用网页组件及桌面集成。 | [主进程、渲染进程](https://www.electronjs.org/docs/latest/tutorial/process-model)之外还要管理 Java 进程、通信和退出。首版没有必须依赖 Chromium 的需求。 |
| React Flow 等画布组件 | 擅长拖拽节点、连线和缩放，可配合 [Dagre 或 ELK](https://reactflow.dev/learn/layouting/layouting) 排图。 | FR-02 要求树导航和相邻对话。引入可编辑图会让用户维护额外结构，首版排除。 |

### 2.2 基础 Markdown 与主题

采用 [commonmark-java](https://github.com/commonmark/commonmark-java) 和 GFM 表格扩展，将 Markdown 原文转换为 HTML。基础语法范围见需求 FR-01。流式输出期间先显示可复制的原文，完成后渲染排版。切换主题只替换样式，原文和历史不变。

**样式以现有两份总览为准**，分别见 [AAEL 浅色](file:///D:/ObsidianVaults/Notes/Notes/Website/AAEL/else/Markdown渲染样式总览.md) 和 [Nessum 深色](file:///D:/ObsidianVaults/Notes/Notes/Website/Nessum/else/Markdown渲染样式总览.md)。只提取基础元素对应的排版与配色，不引入公式、Callout、脚注或语法高亮。两份总览是本机设计参考，应用随包加载主题 CSS，运行时无需访问 Obsidian 目录。

[JabRef 的渲染选型记录](https://devdocs.jabref.org/decisions/0036-use-markdown-for-chat-content.html)指出了逐条 WebView 的开销和整栏同步成本。Sprig 将 [WebEngine](https://openjfx.io/javadoc/21/javafx.web/javafx/scene/web/WebEngine.html) 限于展示，转义原始 HTML、限制链接协议、禁用脚本和远程资源自动加载，不向页面暴露 Java 工具入口。

### 2.3 独立速览

[Scene Builder](https://docs.gluonhq.com/index.html) 用于调整 FXML 布局。真实排版和交互由独立的 `PreviewLauncher` 预览，通过 [FXMLLoader 控制器工厂](https://openjfx.io/javadoc/21/javafx.fxml/javafx/fxml/FXMLLoader.html) 注入示例服务。这样无需模型、网络或数据库，就能用同一段对话对比深浅主题与双栏效果。

## 3. Java 核心与扩展边界

| 包 | 负责 | 依赖边界 |
| --- | --- | --- |
| `ui` | FXML、控制器、视图状态、快捷操作 | 只依赖用例接口和展示数据。监听器转发到具名控制方法。 |
| `application` | 打开工作区、创建分支、提交与取消、协调存储和模型调用 | 定义仓储与模型接口，向 UI 返回普通 Java 记录和事件。 |
| `domain` | 分叉边界、引用作用域、来源筛选与预算 | 使用纯 Java，根据明确的操作类型应用 FR-03～06 的规则。 |
| `persistence`、`model` | 分别实现 SQLite 读写与供应商协议转换 | 只在适配器内使用 ResultSet、SDK 消息和供应商参数。 |
| `tools` | 将文件、进程操作适配为模型可调用的工具 | 应用层限定可用工具、参数和调用次数，控制器不接触命令或路径解析。 |
| `bootstrap` | 读取配置、装配服务、管理执行器和关闭流程 | 正式入口和预览入口在这里体现装配差异。 |

**保留现有职责的替换点。** 视图面向用例，业务面向模型、仓储和工具接口。上下文选择、分支建议分别由独立方法处理。今后若需引入模型排序或更智能的建议，可以替换相应实现。首版不建插件系统、策略平台或多 Agent 调度器。

以发送为例，UI 只提交工作区、节点、原文及本次选定的来源。服务取得节点当前状态、冻结本轮引用版本、创建请求，再返回带 `workspaceId / nodeId / requestId` 的增量、完成或失败事件。左右栏可并行，同一节点一次只接受一个在途请求。换栏不取消后台任务，也不改变写入目标。

网络、存储和本机工具都在有界后台执行器中运行。界面合并流式增量后通过 [Platform.runLater](https://openjfx.io/javadoc/21/javafx.graphics/javafx/application/Platform.html) 更新。只有用户确认分支后才写入树结构，工具执行与分支确认使用各自的流程。

## 4. 历史、引用与检索

### 4.1 社区源码的取舍

沿用[竞品报告](./个人思考管理Agent-竞品调研报告.md)的候选，按首版需求核对实际实现。下表是静态源码观察，只借鉴机制，不引入整套上游应用。

| 证据 | 已观察到的行为 | 对 Sprig 的决定 |
| --- | --- | --- |
| [CaudalFlow · getBranchParentMessages](https://github.com/caudal-labs/caudalflow/blob/aceea357be98c5fb37f49ab147e578bd9af03430/src/utils/branching.ts#L9-L23) | 构建分支提示时包含锚点，锚点失效会退回所有父消息。 | 普通续接可以包含最后一轮。编辑历史问题必须排除原问题本身，失锚时提示重新定位，严禁退回全量。 |
| [LibreChat · fork](https://github.com/LibreChat-AI/LibreChat/blob/7b580c48848bfefd26d5777eb8cd1ca87f8ac9d9/api/server/utils/import/fork.js#L135-L156) | 先确定复制范围，再复制相应消息。 | 先定义路径边界。原文保留在父节点，子节点记录截止位置和自己的新增内容，减少重复。 |
| [ThoughtDAG · graph.ts](https://github.com/chenxiachan/thoughtdag/blob/8f0576bc84d1c0721d1559911bb82b76bed07151/src/lib/graph.ts#L87-L123) | 主线、资料与引用分开，过滤已在主线中出现的来源以及重复引用。 | 复用来源分类和去重思路，导航树不自动决定输入。引用不沿引用链递归展开。 |
| [Knowledge Canvas · SourceAnchor](https://github.com/LaplaceYoung/knowledge-canvas/blob/e59b61c66ad43258d8c55b64a945eaf0db7f1267/app/src/types/canvas.ts#L16-L25) | 来源节点、消息定位、引文和可选的冻结上下文分别表达。 | 分开记录“指向哪里”和“本轮读到哪一版”，允许回看原文。 |

**分叉示例。** 父话题已有“问一、答一、问二、答二、问三、答三”。改写问二时，新节点可继承的范围截至答一，新正文从问二的改写版开始。若改的是第一问，允许继承的本节点历史为空。父栏之后继续写入，也不能移动已记录的边界。

**同一边界用于历史选择与应用内检索。** 按来源、版本和片段范围去重，保留实际出处。自动检索排除旧路径后文，显式引用旧回答时将其标为对照资料。固定关联与单次请求使用的版本分开保存，具体更新与继承规则见 FR-05、FR-08。

### 4.2 SQLite 与中文检索

**选择 SQLite + JDBC。** 单个 JSON 文件便于查看，但同时维护两个请求、固定引用和分叉一致性时，需要自行解决原子更新与检索。[H2](https://github.com/h2database/h2database) 是纯 Java 嵌入式备选，适合受限机器无法加载原生库时复评。SQLite 与课堂示例一致，单机事务、约束与文本查询已满足本轮需求。

每条连接在事务开始前开启 [外键检查](https://sqlite.org/foreignkeys.html#fk_enable)，用 PreparedStatement 绑定值。SQLite [同一时刻只有一个写事务](https://sqlite.org/lang_transaction.html#read_transactions_versus_write_transactions)，因此发送前用短事务保存原文和待处理状态，提交后才访问网络。收到有效终态，再以短事务同时提交回答和完成状态。落库失败回滚，不能先在界面显示已完成。

在 Python 内置 SQLite 3.50.4 的内存库中，只写入一条“首版必须满足课程要求并使用Java开发”。分别建 `unicode61` 和 `trigram` 两个 FTS5 表，用 `MATCH ?` 查询，再以 `instr(body, ?) > 0` 对照。下表为命中行数。

| 查询 | unicode61 | trigram | instr |
| --- | ---: | ---: | ---: |
| 课程 | 0 | 0 | 1 |
| 课程要求 | 0 | 1 | 1 |
| 作业 | 0 | 0 | 0 |

[FTS5 文档](https://sqlite.org/fts5.html#the_trigram_tokenizer)明确说明，trigram 全文查询不足三个 Unicode 字符时没有命中。[instr](https://sqlite.org/lang_corefunc.html#instr) 可以直接匹配字面子串，但无法解决同义词，也可能扫描大量正文。这个样例只说明匹配差异，未测性能，尚需在目标 JDBC 驱动复测。

首版按标题优先、正文补充的顺序检索，命中后取邻近段落。只在扫描成为实际瓶颈后评估 trigram 索引，保留短词路径。暂不引入向量库。

## 5. 模型与基础工具

### 5.1 为什么复用低层模型接口

课堂[第 11 部分源码包](../20261203_JavaCourse/1103之后的课件（新）/第11部分%20LangChain4j基础.zip)有三个直接相关的例子。第 09 讲 `AskDeepSeek` 的 `LLMFactory.java` 与 `MainController.java` 示范流式模型和 FX 线程切换。其 `SqliteChatMemoryStore.updateMessages` 将当前窗口整行覆盖，适合保存窗口状态。第 11 讲 `ManualToolLoopDemo_2.java` 明确演示模型提出调用、程序执行、带结果续答的顺序。

| 候选 | 能省下的工作 | 首版取舍 |
| --- | --- | --- |
| **LangChain4j 低层模型接口** | [流式响应与取消](https://docs.langchain4j.dev/tutorials/response-streaming/)、[工具定义和消息](https://docs.langchain4j.dev/tutorials/tools/)、用量映射 | 选用 `StreamingChatModel`、`ChatRequest`、`ToolSpecification`。沿用课程的调用顺序，扩展为处理完整一批工具请求。 |
| LangChain4j AI Services 与 ChatMemory | 高层代理减少普通连续对话的装配代码 | [记忆窗口可能淘汰消息](https://docs.langchain4j.dev/tutorials/chat-memory/)。历史、局部继承和引用已有业务规则，避免让框架再维护一份会话状态。 |
| [AgentScope Java Session Chat](https://github.com/agentscope-ai/agentscope-java/blob/main/agentscope-examples/agents/agentscope-chat/README_zh.md) | 离线模型、事件展示、断线重连、持久任务恢复 | 学习慢响应和切会话测试。首版只需恢复记录，任务重启接管、租约和暂停恢复会增加状态。 |
| [Spring AI](https://docs.spring.io/spring-ai/reference/api/tools.html) 或 [JDK HttpClient](https://docs.oracle.com/en/java/javase/21/docs/api/java.net.http/java/net/http/HttpResponse.BodyHandlers.html) | 前者有工具执行机制，后者能直接控制 HTTP 字段 | 当前没有 Spring 容器。手写 HTTP 还要自行处理 SSE、工具参数分片和中断。仅在适配器无法表达必要字段时考虑局部替换。 |

选 DeepSeek 的依据是课程已有对应示例、提供兼容接口并支持工具调用。首版不做多供应商平台，也不预判它在真实任务中成本最低。启用真实服务时从环境变量读取密钥，缺失立即提示。预览入口只装配假模型。

### 5.2 减少额外模型判断

**普通聊天直接回答。** Java 先放入当前输入、明确引用和预算内的近期原文。节点历史可以持续增长，单次请求仍有预算。必要时按来源补读，超出预算的显式资料要提示。首版不为每轮单独调用模型做分类、摘要或检查是否应续接。

分支建议可随回答附带，程序只消费通过校验的结构化候选。建议缺失或无效时保留正常回答。应用内检索沿用 FR-07 的当前工作区范围，支持查找和读取原文，不要求 Agent 维护引用图。

### 5.3 本机工具的实际权限

按需求 FR-10，文件操作使用 Java NIO，命令执行使用 [ProcessBuilder](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/ProcessBuilder.html)。工作区仅组织对话和资料。**本机工具没有独立沙箱或逐次审批，命令能够访问应用账户有权访问的文件和系统资源。** 模型误操作或资料中的恶意指令可能导致文件被覆盖或内容外发，不能把应用内的检索过滤当作系统权限隔离。

Java 校验工具参数、限制调用次数、执行时间和返回长度。子进程只传必要环境变量，避免默认继承模型密钥。写入和命令可能已经生效，遇到超时、断流或重启时标记实际状态，不自动重放。具体交互与异常场景留给执行计划。

### 5.4 供应商协议边界

- **显式选择模式。** [DeepSeek 工具文档](https://api-docs.deepseek.com/zh-cn/guides/tool_calls/)要求按调用 ID 配对工具结果。[思考模式](https://api-docs.deepseek.com/guides/thinking_mode/)还涉及推理内容回传。首版在请求体显式设置 `thinking.type=disabled`，通过 [OpenAiStreamingChatModel](https://github.com/langchain4j/langchain4j/blob/1.24.1/langchain4j-open-ai/src/main/java/dev/langchain4j/model/openai/OpenAiStreamingChatModel.java) 的 `customParameters` 传入。只关闭界面的思考显示无法改变服务端模式。
- **流结束不一定成功。** [供应商终止原因](https://api-docs.deepseek.com/api/create-chat-completion/)包括 `aborted`、`insufficient_system_resource`。[1.24.1 的 finishReasonFrom](https://github.com/langchain4j/langchain4j/blob/1.24.1/langchain4j-open-ai/src/main/java/dev/langchain4j/model/openai/internal/OpenAiUtils.java) 将未知值映射为空。只在 `STOP` 且正文有效时完成本轮。`TOOL_EXECUTION` 要等全部参数收齐、校验后逐项返回结果。截断、空原因、断流和取消都保留未完成状态。

**证据范围。** 已静态核对课件与社区源码，并完成第 4 节的小实验。Maven Central 直连时 TLS 握手失败，依赖联编、真实模型、JavaFX 主题效果和跨机打包尚未验证。
