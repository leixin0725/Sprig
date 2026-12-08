# Sprig v0.1 · 技术选型

> 2026-12-08｜架构评审 D01–D08 定稿
>
> 本文取代原《Sprig-v0.1-技术栈调研与选型》的现行技术决策。产品行为、范围及验收以[需求与实现计划](./Sprig-v0.1-需求与实现计划.md)为准。历史调研仍可作为选型依据，但与本轮决策冲突的内容不再执行。

## 1. 技术基线

首版采用单进程 Java 桌面架构、单 Maven 工程、显式构造器装配。Java 掌握产品核心业务、上下文构建、Agent 工具循环及持久化协调，复用成熟的界面、模型协议和存储组件。

| 层次 | 技术选择 | 依据与边界 |
| --- | --- | --- |
| 工程 | Temurin JDK 21、Maven 3.9.16、Maven Wrapper、IntelliJ IDEA | 编译、运行及打包统一使用 JDK 21；先用类路径构建，不提前处理 JPMS 兼容问题。 |
| 桌面 UI | [OpenJFX 21.0.13.1](https://gluonhq.com/products/javafx/openjfx-21-release-notes/)：controls、fxml、web；FXML/CSS、Scene Builder | JavaFX 原生控件承担树、双栏、输入及文件交互；无需独立前端及本机 HTTP 服务。 |
| Markdown | [commonmark-java](https://github.com/commonmark/commonmark-java)、GFM 表格扩展、局部 WebView | 复用成熟解析和网页排版能力，保留 Markdown 原文。 |
| 业务 | Java 21 record、枚举、接口、显式构造器装配 | 直接表达领域规则，不引入 Spring 容器或通用策略平台。 |
| 模型 | [LangChain4j BOM 1.24.1](https://docs.langchain4j.dev/get-started/)、`langchain4j-open-ai`；首接 [DeepSeek Flash](https://api-docs.deepseek.com/zh-cn/quick_start/pricing/) | 低层流式协议适配，Java 自行控制上下文、工具循环及终态；初始模型 ID `deepseek-flash` 集中配置。 |
| 应用持久化 | JDBC、[Xerial sqlite-jdbc 3.54.1.0](https://github.com/xerial/sqlite-jdbc/releases/tag/3.54.1.0) | 单用户本地应用，事务与约束维护应用状态，无独立数据库服务。 |
| 工作区文件 | Java NIO、真实文件系统、UTF-8 文本 | Agent 的文件资源直接落盘，认知暂用 Markdown；不自建数据库虚拟文件系统。 |
| 检索 | SQLite `instr` 子串匹配、真实文本文件按需扫描 | 先支持中文短词与原文定位，不引入向量库或复杂索引。 |
| 日志、验证与交付 | SLF4J 2.0 + 同版本 simple 实现、JUnit Jupiter 5、[jpackage](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jpackage.html) | 完整 IDEA 源码工程，Windows 应用镜像作为试用附加产物。 |

上述版本沿用原调研的依赖基线，并非已经联编成功的锁定版本。阶段 00 通过后以实际 POM 为准。Maven Wrapper 仅固定 Maven 版本，不能替代 JDK 配置；原调研记录 IDEA/Maven 使用 Temurin 21，而终端默认 Java 25，构建前须核对实际环境。

课程正式要求仍见项目内[作业指南](../20261203_Requirements_fin/20261203%20java大作业要求与模板指南.md)及[评分标尺](../20261203_Requirements_fin/20261203%20java工程偏好与评分标尺.md)。Java 承担核心功能，网页 HTML/JS 不计有效 Java 行数；不以无意义代码扩张满足规模要求。

## 2. 代码职责与依赖边界

沿用原选型的按包隔离，不拆分多个服务、独立进程或 Maven 模块。

| 包 | 职责 |
| --- | --- |
| `ui` | JavaFX 控制器、FXML、视图状态、用户操作与展示；只调用应用用例及展示数据。 |
| `application` | 工作区、节点、分支、引用、文件操作、提交及取消用例；协调存储、上下文和 Agent 执行，定义必要的仓储与模型接口。 |
| `domain` | 话题关系、认知文件生命周期、引用作用域、可检索范围、上下文选择与预算等纯 Java 规则。 |
| `persistence` | SQLite 业务数据读写及真实工作区资源的持久化实现；JDBC、路径与文件 I/O 细节不泄漏给 UI。 |
| `model` | LangChain4j 与供应商协议适配；SDK 消息、参数、流式回调、终态及用量转换。 |
| `tools` | 将工作区检索、文件服务及分支建议适配为模型可调用工具，校验参数和执行边界。 |
| `bootstrap` | 配置、显式服务装配、执行器及关闭流程；正式入口与预览入口的装配差异。 |

UI、模型协议、存储细节与核心业务分离。只为现有用例建立必要接口，不提前建设多 Agent 框架、插件系统、通用存储框架或上下文策略平台。具体类划分及文件级计划由各阶段执行计划确定。

## 3. 持久化：真实文件系统 + SQLite

按数据职责而非格式划分存储：

- SQLite 是工作区、节点 ID、话题树关系、原始对话、归档状态、引用关系和请求状态等应用管理数据的权威来源。
- 真实文件系统保存 Agent 工作资源，包括节点认知、导入资料、普通文件及产出。文件内容不维护一份同步的数据库副本。
- 节点拥有基于稳定身份的独立目录，目录结构不映射逻辑话题树；标题变更不要求移动物理目录。工作区另有公共文件空间。

示意目录（实际命名不在本轮冻结）：

```text
Sprig/
├── sprig.db
└── workspaces/
    └── workspace-001/
        ├── files/
        └── nodes/
            ├── node-001/
            │   ├── cognition.md
            │   └── requirements.md
            └── node-002/
                └── cognition.md
```

节点创建同时确保其目录和认知文件可用。认知文件只允许读写，不允许单独删除；其他普通文件可由有效工作区内的 Agent 或用户读写、创建、删除。认知维护的局部责任由提示词引导，而不是跨节点写入权限隔离。

### 3.1 文件服务与边界

- 用户和 Agent 的应用内文件操作复用统一文件服务；使用 Java NIO，校验目标真实路径及归属，防止路径穿越、符号链接等造成越界。不允许借工具操作应用数据库或其他内部数据，也不开放任意本机文件和命令执行。
- 搜索与自动加载排除删除、归档的节点及其资源；普通工作区资源共享，不依据祖先路径设置额外检索限制。
- 对创建节点、保存认知及其他关键写入提供基本的失败反馈与恢复；处理同一文件并发修改的基本串行化及冲突提示。SQLite 事务不覆盖文件系统，不宣称二者具备通用跨存储原子事务。
- 首版不实现文件内容双写、完整版本历史、文件监听、外部编辑实时同步及通用虚拟文件系统。物理目录的开放性不代表首版 Agent 拥有系统级权限；文件服务的路径校验也不是 OS 沙箱。

### 3.2 SQLite 与请求持久化

每条连接在事务前开启[外键检查](https://sqlite.org/foreignkeys.html#fk_enable)，使用 PreparedStatement 绑定参数。考虑 [SQLite 同一时刻仅一个写事务](https://sqlite.org/lang_transaction.html#read_transactions_versus_write_transactions)，使用短事务，网络调用不得占用数据库写事务。

发送前保存原始输入及待处理状态，提交后才访问模型；有效终态时以短事务保存回答与最终状态。落库失败不可在界面伪装完成。取消、断流、重启等情形保留实际状态及已发生的工具效果，不自动重放文件副作用。

## 4. UI 与渲染

- 使用 JavaFX `TreeView`、`SplitPane` 等成熟控件。话题树及节点文件共享侧边导航；父子双栏复用同一 Chat 视图组件，按节点保留草稿、焦点及滚动现场。根节点等不需要父栏的情形按实际 UI 原型处理。
- 每个可见聊天栏使用一个局部 WebView 阅读区，不为每条消息创建浏览器组件。输入、引用、分支等操作使用 JavaFX 原生控件。普通文本与认知文件共用浏览及编辑界面。
- commonmark-java 与 GFM 表格扩展解析 Markdown。流式期间先显示可复制原文，结束后渲染排版；主题切换不改变原文。
- 样式沿用原调研指定的两套本机参考：[AAEL 浅色](file:///D:/ObsidianVaults/Notes/Notes/Website/AAEL/else/Markdown渲染样式总览.md)、[Nessum 深色](file:///D:/ObsidianVaults/Notes/Notes/Website/Nessum/else/Markdown渲染样式总览.md)。提取首版基础元素对应排版与配色，主题 CSS 随应用打包，运行时不依赖 Obsidian 目录。
- WebView 限于阅读展示：转义原始 HTML、限制链接协议、禁用脚本与远程资源自动加载，不暴露 Java 工具入口。参考 [JabRef 渲染选型记录](https://devdocs.jabref.org/decisions/0036-use-markdown-for-chat-content.html)。
- 使用 Scene Builder 调整布局，通过独立 `PreviewLauncher` 与 FXMLLoader 控制器工厂注入示例服务，复用正式视图；预览不依赖网络、真实模型或数据库。

网络、存储和工具调用在有界后台执行器中运行，流式增量合并后通过 `Platform.runLater` 更新界面，不阻塞 FX Application Thread。

## 5. 共享 Agent 执行引擎

不同节点复用同一套 Agent 执行逻辑，不共享可变的请求上下文，不要求常驻实例、独立线程或独立模型实例。一次执行绑定工作区、节点和请求 ID，负责初始化上下文、流式模型调用、工具调用循环、结束及持久化。

```text
用户发送 → 构建初始上下文 → 模型流式调用
                                ↓
                  工具调用 → 执行并回传 → 再调用模型
                                ↓
                    最终回答 / 失败 / 取消 → 持久化
```

LangChain4j 采用 `StreamingChatModel`、`ChatRequest`、`ToolSpecification` 等低层接口。避免使用 AI Services / ChatMemory 维护另一套可能淘汰消息的业务历史；原始历史由 Sprig 自己掌握。模型密钥从环境变量读取，缺失给出明确反馈，预览使用假模型。

### 5.1 工具能力

| 能力 | 职责 |
| --- | --- |
| 搜索信息 | 搜索有效话题、原始对话及文本文件。 |
| 查看节点、读取对话 | 提供节点组织与定位的原始历史。 |
| 文件列表、读取、创建、写入、删除 | 通过工作区文件服务执行；认知维护复用文件写入工具。 |
| 分支建议 | 模型提出结构化候选，由 UI 展示；用户接受后应用用例才创建节点。 |

分支建议作为普通工具能力实现，不依赖从自然语言答案尾部提取特殊 JSON。认知更新与检索同样复用工具循环，不设置专门的额外模型调用或后台运行机制。具体工具名称、参数及交互事件格式在阶段 03、04 冻结。

### 5.2 运行与供应商协议

- 同节点最多一个在途请求，不同节点可并行；增量及终态事件明确携带工作区、节点、请求 ID。换栏不改变写入目标或取消任务。
- 工具调用次数、时间及返回长度有界；校验完整参数，处理整批工具请求，按调用 ID 配对返回结果。重试不自动重放已经发生的文件操作。
- 延续原调研的首接模式：DeepSeek 请求显式设置 `thinking.type=disabled`，通过 LangChain4j `customParameters` 传入；需要阶段 00 验证供应商与适配器实际行为。参考[工具调用](https://api-docs.deepseek.com/zh-cn/guides/tool_calls/)及[思考模式](https://api-docs.deepseek.com/guides/thinking_mode/)。
- 原调研指出供应商可能返回 `aborted`、`insufficient_system_resource`，未知终止原因可能被 SDK 映射为空。只在有效最终回答且正常终止时完成本轮；工具执行终态继续工具循环，截断、未知终态、断流及取消不当作成功。参考[供应商响应协议](https://api-docs.deepseek.com/api/create-chat-completion/)及[原版本映射源码](https://github.com/langchain4j/langchain4j/blob/1.24.1/langchain4j-open-ai/src/main/java/dev/langchain4j/model/openai/internal/OpenAiUtils.java)。

## 6. 上下文与检索实现

### 6.1 组合式上下文

Java 依据当前输入、近期本节点历史、显式引用及推荐认知文件构建初始请求。默认推荐本节点与直接父节点认知；树不决定必须加载的信息，不递归继承历史，不维护祖先快照。分叉锚点用于定位及推荐背景，不用于限制自主检索。

认知采用自由格式 Markdown，每节点独立维护，不由程序解析断言结构。通过提示词引导 Agent 按需更新、区分用户已确认决定与假设、必要时查证原文。允许跨节点修订认知和普通成果。无额外的认知同步或调度机制。

显式引用采用混合加载：短文件在预算内直接注入，长文件提供入口，节点优先使用认知。程序实施简单预算、来源去重与长度约束，Agent 负责判断是否进一步读取。引用默认使用最新内容，不自动展开引用链，不建设完整版本管理。记录基本来源、实际调用及可得用量，提供轻量请求检查，不要求精确重建历史请求。

### 6.2 中文文本检索

- 对话与节点信息：SQLite 字面子串匹配，标题优先、正文补充，返回可定位的原文片段。
- 认知与普通文件：对有效工作区内受支持的文本文件按需扫描，返回匹配片段及读取入口。不维护内容索引副本。
- 原技术调研在 Python 内置 SQLite 3.50.4 中以中文短词进行小实验：`unicode61` 未命中样例中的“课程”及“课程要求”，`trigram` 未命中两字“课程”，`instr` 均命中。该实验支持首版选择字面匹配，但不是目标 JDBC 的性能或兼容性验证。参见 [FTS5 trigram](https://sqlite.org/fts5.html#the_trigram_tokenizer)、[instr](https://sqlite.org/lang_corefunc.html#instr)。
- 字面搜索不能解决同义词召回，按实际任务验证质量。仅在确认检索效果或扫描性能成为瓶颈后再评估其他算法。

## 7. 技术验证与交付门槛

原调研已静态核对课程示例、社区源码并进行 SQLite 小实验；曾遇 Maven Central 直连 TLS 握手失败。依赖联编、真实模型、JavaFX 主题及跨机打包尚未验证。本轮评审没有重新执行这些实验，也不将选型合理性视为兼容性证明。

阶段 00 必须验证：JDK 21 与依赖联编；真实 DeepSeek 流式响应、工具 ID/参数组装及取消；SQLite JDBC 中文子串与事务；Java NIO 文件边界；JavaFX WebView 渲染与线程切换。最终交付前验证完整 IDEA 工程、Windows 应用镜像、重启恢复及并发和异常场景。

如遇技术组合不可用，优先修正环境或局部适配；确需改变已确认技术选择时，应明确问题、影响范围及替代依据。不要在未验证前引入更多框架规避假想问题。
