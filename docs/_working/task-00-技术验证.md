# 阶段 00 · 技术验证 Task

> 依据：[Sprig-v0.1-plan.md](./Sprig-v0.1-plan.md) · [Sprig-v0.1-技术选型.md](./Sprig-v0.1-技术选型.md) · [AGENTS.md](../../AGENTS.md)

## 1. 从现状确定边界

### 现状核查
- **工程结构**：当前仅含 IDEA 空白模块（`Sprig.iml`、`src/Main.java`、`.idea/misc.xml` 指定 `temurin-21` / `JDK_21`），无 `pom.xml`、无 Maven Wrapper、无 `src/main/java` 与 `src/test/java`。
- **本机环境**：
  - `JAVA_HOME=C:\Users\Administrator\.jdks\temurin-21`，`mvn -version` 实际运行于 Temurin JDK 21.0.13.1 + Maven 3.9.16；终端默认 `java` 为 JDK 25.0.4.1。
  - `DEEPSEEK_API_KEY` 当前未设置；`.m2\repository` 尚未缓存 LangChain4j、OpenJFX、SQLite JDBC、commonmark-java。
- **阶段目标与边界**：只验证选型组合在当前环境的真实可用性、协议差异与安全边界，不提前开发业务持久化、树状 UI 或正式 Chat 流程。

### 验证范围与预期结果
1. **工程联编**：建立单工程 Maven 结构与 Maven Wrapper（`mvnw`/`mvnw.cmd`），使用 JDK 21 类路径编译、运行 JUnit 5 测试、启动 JavaFX 窗口。
2. **模型协议**：假模型覆盖正常流式、长度截断、未知终态、超时与取消；真实 DeepSeek（`DEEPSEEK_API_KEY` 就绪时）验证流式输出、`thinking.type=disabled`、工具调用 ID 与分段参数组装、结果回传及取消中断。
3. **存储边界**：Xerial SQLite JDBC 验证 `PRAGMA foreign_keys = ON`、短事务回滚与中文短词 `instr` 匹配；Java NIO 验证临时工作区读写、路径穿越拦截、符号链接越界拦截及写入失败处理。
4. **阅读与交互**：JavaFX 验证后台线程流式累积并通过 `Platform.runLater` 更新界面、原文复制、结束后 commonmark-java + GFM 表格转 HTML 并在局部 `WebView` 渲染、AAEL 浅色 / Nessum 深色主题切换，以及 WebView 内容限制（HTML 转义、禁用脚本/远程资源、限制链接协议）。

## 2. 社区实现与依赖核查

- **LangChain4j BOM 1.24.1 (`dev.langchain4j:langchain4j-bom:1.24.1`)**：通过 `dependencyManagement` 引入 `langchain4j-open-ai`（低层 `OpenAiStreamingChatModel`、`ChatRequest`、`StreamingChatResponseHandler`、`ToolSpecification`、`ToolExecutionRequest`）。
- **OpenJFX 21 (`org.openjfx:javafx-controls`, `javafx-fxml`, `javafx-web`)**：采用 `21.0.5` 或 `21.0.13.1`（联编时以 Maven Central 实际可用版本为准），类路径运行需提供不继承 `Application` 的 `Launcher` 入口类。
- **SQLite JDBC (`org.xerial:sqlite-jdbc:3.54.1.0`)**：每条连接初始化执行 `PRAGMA foreign_keys = ON;`、`PRAGMA busy_timeout = 5000;`；使用 `PreparedStatement` 绑定参数与 `instr(col, ?)` 中文子串匹配。
- **Markdown (`org.commonmark:commonmark` + `commonmark-ext-gfm-tables`)**：使用 `0.33.0`（或 BOM 兼容版本），开启 `HtmlRenderer.builder().escapeHtml(true)` 防止原始 HTML 注入。
- **日志与测试**：`org.slf4j:slf4j-api` + `slf4j-simple`（2.0.x）、`org.junit.jupiter:junit-jupiter`（5.11.x）。

## 3. 复用与取舍

| 能力 | 方式 | 依据与自行补齐部分 |
| --- | --- | --- |
| 模型流式与工具协议 | 直接依赖 `langchain4j-open-ai` | 复用 SSE 解析与 OpenAI 兼容 DTO；自行补齐终态校验、取消句柄包装及 `thinking.type=disabled` 透传 |
| 桌面容器与网页排版 | 直接依赖 OpenJFX + `WebView` | 复用原生控件与浏览器排版引擎；自行封装线程调度、链接拦截、禁用 JS 与主题 CSS |
| Markdown 解析与表格 | 直接依赖 `commonmark-java` | 复用标准解析与 GFM 表格；自行配置 `escapeHtml(true)` 与 AAEL/Nessum 样式表 |
| 本地存储与文件边界 | 直接依赖 `sqlite-jdbc` + JDK NIO | 自行实现短事务辅助、真实路径归一化及符号链接越界校验 |

## 4. 类与接口设计（阶段 00 实验载体）

包前缀 `com.sprig`：
- **构建与入口**：
  - `pom.xml`、`mvnw` / `mvnw.cmd`、`.mvn/wrapper/*`
  - `com.sprig.bootstrap.ProbeLauncher`：不继承 `Application` 的独立启动类，拉起 `ProbeApp`
  - `com.sprig.ui.ProbeApp`：最小 JavaFX 窗口，验证流式文本、原文复制、Markdown + 表格渲染、AAEL/Nessum 主题切换与 WebView 限制
- **模型协议实验**（`com.sprig.model.probe`）：
  - `StreamingProbeService`：封装 `StreamingChatModel` 调用、超时/取消控制及终态分类（`COMPLETE`、`TRUNCATED`、`UNKNOWN_FINISH`、`CANCELLED`、`FAILED`）
  - `DeepSeekProbeRunner`：条件化集成验证（读取 `DEEPSEEK_API_KEY`，未设置时跳过并明确标注）
- **存储与边界实验**（`com.sprig.persistence.probe`）：
  - `SqliteProbe`：建表、外键约束验证、事务回滚验证、中文短词 `instr` 检索验证
  - `WorkspaceFileProbe`：Nio 读写、路径穿越（`..`）与符号链接越界（`toRealPath()`）拦截、只读/失败场景处理
- **测试入口**（`src/test/java/com/sprig/...`）：
  - `ModelProtocolProbeTest`：假模型覆盖正常、截断、未知终态、超时、取消
  - `StorageBoundaryProbeTest`：SQLite 外键/回滚/中文 `instr` + NIO 路径越界/符号链接测试
  - `MarkdownRenderProbeTest`：HTML 转义、GFM 表格渲染、主题 CSS 资源加载验证

## 5. 执行分工

- 本阶段结构紧凑、依赖强耦合，由**主代理串行完成**：
  1. 建立 Maven 工程、Wrapper 与 POM 联编，验证编译与空测试通过。
  2. 完成存储与文件边界实验及 JUnit 5 自动化测试（原子提交 1）。
  3. 完成模型协议假模型测试及 DeepSeek 探针（原子提交 2）。
  4. 完成 commonmark-java + JavaFX WebView 阅读与双主题交互实验及实机运行验证（原子提交 3）。

## 6. 验收与原子提交划分

1. **提交 1：`build(sprig): 初始化 Maven 工程与基础依赖联编`**
   - 验收：`./mvnw test-compile` 在 Temurin JDK 21 下通过；生成 `.mvn/wrapper`。
2. **提交 2：`test(persistence): 验证 SQLite 外键、事务回滚、中文 instr 与 NIO 路径边界`**
   - 验收：`StorageBoundaryProbeTest` 全部通过。
3. **提交 3：`test(model): 验证流式终态处理、超时取消与工具调用组装`**
   - 验收：`ModelProtocolProbeTest` 全部通过；若 `DEEPSEEK_API_KEY` 可用则运行 `DeepSeekProbeRunner` 实测并记录，不可用则明确标记为待补测项。
4. **提交 4：`feat(ui): 验证 JavaFX 流式更新、commonmark WebView 渲染与双主题限制`**
   - 验收：`MarkdownRenderProbeTest` 通过，且实际启动 `ProbeLauncher` 验证窗口渲染、主题切换、原文复制及流式更新正常。

## 7. 阶段 00 实测记录
- **联编环境**：Temurin JDK 21.0.13.1 + Maven 3.9.16（Wrapper 下载源切换为 `maven.aliyun.com/repository/public` 解决直连超时）。
- **锁定依赖**：`langchain4j-bom:1.24.1`（`langchain4j-open-ai`）、`openjfx:21.0.5`（`controls`/`fxml`/`web`）、`commonmark:0.24.0` + `commonmark-ext-gfm-tables`、`sqlite-jdbc:3.49.1.0`、`slf4j:2.0.16`、`junit-jupiter:5.11.4`。
- **SQLite 关键发现**：`TEXT PRIMARY KEY` 在 SQLite 中默认允许 `NULL`，建表时必须显式声明 `NOT NULL`；通过 `SQLiteConfig.enforceForeignKeys(true)` 确保外键生效。
- **未验证项**：`DEEPSEEK_API_KEY` 当前未配置，真实 DeepSeek 联网探针在 `ModelProtocolProbeTest` 中被条件跳过，待环境变量就绪后补测。
