# 常用文件支持

2026-12-19 · Java 21 / JavaFX · 对应分支 `004-common-files`

用户把 PDF、Word、Excel、PowerPoint、ODF 与图片拖入主页或工作区后，Sprig 复制原件、引用文件，Agent 可按来源定位读取证据、核对旧值并做受限写回；用户点击来源用本机默认应用查看原件。界面不增加格式选择器或文档预览器，新增格式不创建内部阅读标签页，解析产生的文字只用于工具、来源与检索。

## 处理边界

- 单 Maven 工程内新增 `com.sprig.document` 适配模块，进程内使用 PDFBox 3.0.8、POI 5.5.1、ODFDOM 0.13.0、JDK ImageIO 与 TwelveMonkeys WebP 读取；不安装 Office、Python、Docker、后台服务、浏览器内核或本地 OCR/模型权重，不修改 PATH、注册表关联或系统字体。
- 原有 Markdown 阅读、渲染、源码与 UTF-8 纯文本编辑、Markdown 图片规则保持不变。`readTextFile` / `writeTextFile` / `deleteTextFile` 仍是严格文本语义，二进制/常用文件不能借通用文本工具改写或删除。
- 解析与可支持修改不依赖 Office；外部查看只使用系统既有默认应用关联，应用无法定位默认阅读器内部页码时不发起跳转，也不更改默认程序。
- 旧版 `DOC` / `XLS` / `PPT` 首期只读；`GIF` / `BMP` / `WebP` 可读取与识别，可转换为 PNG/JPEG，不承诺同格式写回动画或 WebP。其余限制见下文与[关键决策](../DECISIONS.md#d08--常用文件采用进程内解析库与受限写事务)。

## 架构与装配

| 组件 | 位置 | 职责 |
| --- | --- | --- |
| 文档契约 | [domain/document](../src/main/java/com/sprig/domain/document) | 格式能力、版本、检查、读取片段、检索命中、变更请求/结果、视觉载荷与来源快照。 |
| 适配器 | [document](../src/main/java/com/sprig/document) | 按格式族实现 `DocumentAdapter`；只操作本地文件，不感知工作区、数据库、界面或模型。 |
| 用例入口 | [DocumentService](../src/main/java/com/sprig/application/DocumentService.java)、[DocumentEngine](../src/main/java/com/sprig/application/DocumentEngine.java) | 格式分派、导入校验、版本冲突、备份/另存、锁、临时文件替换、不变量复核、缓存失效与读取报告。 |
| 文件管理 | [WorkspaceFileService](../src/main/java/com/sprig/application/WorkspaceFileService.java)、[WorkspaceFileImporter](../src/main/java/com/sprig/application/WorkspaceFileImporter.java) | 区分文本/可管理文件/Agent 可操作文件；流式导入、同名编号、安全边界、移动与引用迁移。 |
| 来源引用 | [ContextReference](../src/main/java/com/sprig/domain/ContextReference.java)、[SourceReferenceService](../src/main/java/com/sprig/application/SourceReferenceService.java)、[ExternalOpenService](../src/main/java/com/sprig/application/ExternalOpenService.java) | 保存定位、短摘录、版本快照；比较当前文件标出“版本已变化/不可用”；用户显式点击后用 `Desktop.open` 打开原件或所在目录。 |
| 检索/上下文/工具 | [WorkspaceSearchService](../src/main/java/com/sprig/application/WorkspaceSearchService.java)、[ContextAssemblyService](../src/main/java/com/sprig/application/ContextAssemblyService.java)、[AgentToolRegistry](../src/main/java/com/sprig/tools/AgentToolRegistry.java) | 文本与缓存片段全覆盖检索、定向文档检索；二进制引用仅提供路径/类型/范围/动作；扩展读、搜与受限变更工具。 |
| 视觉通道 | [VisualAccessBroker](../src/main/java/com/sprig/application/VisualAccessBroker.java)、[LangChain4jModelClient](../src/main/java/com/sprig/model/LangChain4jModelClient.java)、[ChatView](../src/main/java/com/sprig/ui/ChatView.java) | 取得有效许可后，仅在模型消息中追加带来源的图片；图片不进入工具文本、日志、SQLite 或检索缓存。 |
| 装配 | [SprigContext](../src/main/java/com/sprig/bootstrap/SprigContext.java) | 正式与离线预览入口共用同一文档服务；预览仍使用临时目录与假模型。 |

依赖方向：`document` → `application`（`DocumentAdapter` 契约与 `SprigException`）、`domain`；`ui` → `application`；`tools` → `application`；`bootstrap` → 全部。`application` 不依赖 `document`、`ui`、`model` 或持久化实现。

## 逐格式能力矩阵

| 原件 | 管理/导入 | 读取与定位 | 检索 | 生成 | 受限修改 | 视觉输入 |
| --- | --- | --- | --- | --- | --- | --- |
| PDF | 是 | 页数/物理页（1 起）/印刷页标签/书签目录/文字层；`page:N`、`pages:N-M`、`page:N@offset` | 书签与按页正文定位（页内一条，标目录书签/正文）、范围限定与命中/字符预算续搜、目录误命中可区分 | `create` 纯文本中文 PDF（嵌入 `SprigSC400.ttf` 子集，写入前检测缺字，重开抽字核对） | `extract_pages`、`merge_pages`、`reorder_pages`、`fill_form`（普通非只读文本/复选框；密码、只读、未知/重名字段、按钮/单选/下拉/签名/JS 拒绝） | `page:N` / `pages:N-M` 栅格化为 PNG（通常 144 DPI，疑难公式或编码异常最高 180 DPI，受像素及字节预算约束）；扫描页按需识别 |
| DOCX | 是 | 标题路径/段落序号/表格行列/合并锚点/内嵌图片/页眉页脚；无稳定分页不编页码；`paragraph:N-M`、`table:T!A1:C4`、`paragraph:N@offset`、`header:N`、`footer:N`、`image:N` | 段落/标题/表格锚点/页眉页脚，范围限定、命中/字符预算续搜 | `create` 纯文本段（可选标题 Heading1） | `replace_text`（唯一匹配、单 run、非修订/复杂域）、`set_table_cell`（简单单段单元格，保留样式） | 无整页渲染；`image:N`/`images:N-M` 提交嵌图并缩放为 PNG |
| DOC | 只读导入 | 段落/长段 `@offset`；HWPF 尽力提取表格（`table:T`、`table:T!A1:C4`），物理单元格顺序，合并/嵌套可能不完整并在 missing 说明；页眉页脚不读取 | 段落（含表格段落，kind=表格），范围与续搜 | 否 | 拒绝（首期只读） | `image:N` 提取可解码嵌图；WMF/EMF 等列 missing；整页不支持 |
| XLSX | 是 | 工作表名、A1 范围、显示值/公式/缓存值/可能失效提示；`sheet:名称!A1:D20`、`sheet:名称`、行续读；大表流式读取 | 显示值/公式/工作表，按 sheet/range 定位，记录已查范围 | `create` JSON/TSV 多表 | `set_cell`（公式默认保护，旧值校验，文本/公式/数字/布尔）、`append_row`；大表超预算拒写 | 不适用 |
| XLS | 只读导入 | 表名、范围、显示值/公式/缓存；按行续读与搜索 | 同 XLSX | 否 | 拒绝（首期只读） | 不适用 |
| PPTX | 是 | 页号/标题/形状/备注/表格/嵌图/可取出的图表数据（图表缓存）；`slide:N`、`slides:N-M`/`slide:N@offset!M`、`slide:N!shape:M`、`!table:T!B2`、`!chart:C!series:S`、`!notes` | 形状、表格、备注、图表标题/系列/类别值，范围与续搜 | `create` JSON 或逐行纯文本简单标题/要点/备注幻灯片（上限 100 页） | `set_shape_text`（`slide:N!shape:M`、`!title`、`!body`、`!notes`；旧值校验、保留几何、可能溢出提示）；表格/图片/图表/组合/嵌入对象拒绝 | `slide:N` 用 POI 绘制 PNG（约 144 DPI）；中文 run 临时回退本机雅黑仅用于渲染；**POI 不绘制图表**、缺失字体/复杂效果在 note/missing 标明 |
| PPT | 只读导入 | 幻灯片文字/备注/表格（HSLF 支持范围）/组合文本/图片元数据；`slide:N-M` 与续读；嵌入对象列 missing | 幻灯片可读文字范围，范围与续搜 | 否 | 拒绝（首期只读） | `slide:N` 用 POI 绘制 PNG；旧版表格/组合中文实测仍为方框，在 note 标注；不伪造完整性 |
| ODT | 是 | 标题/段落序号/表格/嵌图；`paragraph:N-M`、`table:T!A1:C4`、重复项逻辑展开 | 段落、标题、表格、页眉页脚（按适配器覆盖） | `create` 纯文本段 | `replace_paragraph`（简单单文本段）、`set_table_cell`（简单单格；重复/合并/复杂样式拒绝） | `image:N` 嵌图；整页不支持 |
| ODS | 是 | 表名/范围/显示值/OpenFormula 公式与缓存提示；`sheet:名称!A1:D20`；重复行列与合并逻辑展开；超大空白尾行不展开 | 显示值/公式/表名 | `create` JSON/TSV/CSV 多表 | `set_cell`、`append_row`；公式保护、旧值核对、重复/合并/覆盖/表头结构写拒绝；写入预算 20k 行/200k 单元格 | 不适用 |
| ODP | 是 | 幻灯片/形状文字/表格/备注/嵌图与尽力提取的图表数据；`slide:N`、`slides:N-M`、`!frame:M`、`!title`、`!body`、`!notes` 与续读 | 形状/表格/备注/标题 | `create` JSON 简单标题/要点/备注幻灯片 | `set_frame_text`（`slide:N!frame:M`、`!title`、`!body`；旧值校验、保留框几何、多段样式简化 warning、可能溢出提示）；表格/图片/多文本框/备注改写拒绝 | `image:N` 嵌图；无整页排版引擎明确拒绝整页 |
| PNG / JPEG / GIF / BMP / WebP | 是 | 实际解码格式、宽高（EXIF 校正后）、帧数/动画、透明、EXIF 方向、首帧限制；`image:1`、`frame:N` | 无文字层，定向搜索返回空命中并明确说明 | 否 | `transform`（及 `crop`/`resize`/`rotate`/`convert`）：顺序裁剪→旋转→缩放，输出 ≤40MP 的 PNG/JPEG；GIF/BMP/WebP 仅首帧且需 PNG/JPEG 目标；旋转仅 90/180/270 顺时针 | `image:N` / `frame:N` 按 EXIF 校正、缩放到像素上限后 PNG 供视觉识别 |

说明：`GIF`/`BMP`/`WebP` 与旧版 Office 的具体缺项由适配器在 `missing`/`warnings` 中逐项报告，不用“成功返回”掩盖未读内容。

## 读取协议

`read_workspace_file` 对新增格式接受以下参数（文本文件不带 mode 时保持原文返回）：

| 参数 | 说明 |
| --- | --- |
| `path` | 工作区相对路径；仅 `files/` 或活动节点目录下的可管理文件。 |
| `mode` | `overview`（默认，文档概览）、`range`（范围读取）、`continue`（续读游标）、`visual`（经许可的视觉识别）；文本可用 `text`。 |
| `location` | 格式定位。PDF：`page:12`、`pages:12-14`；DOCX/ODT：`paragraph:3-8`、`table:2!A1:C4`、`image:1`；XLSX/ODS：`sheet:数据!A1:D11`；PPTX/PPT/ODP：`slide:12`；图片：`image:1`/`frame:2`。 |
| `cursor` | 读取结果中的续读游标，原样回传；支持整页/整行/整段优先，单个超长段落按字符偏移续读（如 `paragraph:3@1800`、`page:12@2400`）。 |
| `mode=visual` | 必须给出必要范围（图片可省略为 `image:1`）；不允许一次提交整本或未知范围。 |

读取结果包含：格式、完整版本摘要 `version`（写回时作为 `expectedVersion`）、覆盖范围、完整性、缺失项、每个片段的**位置/抽取方式/正文**、续读游标。工具输出总长不超过 **6000 字符**（正文预算约 4800～5200 字符），按完整页段、行或单元格切分；有 `continuation` 时明确提示“尚未查完，用 `mode=continue, cursor=...` 继续”，不得把截断结果当作全文；`complete=true` 也仅表示本次请求范围已读完。

`search_workspace` 检索协议：

- 不指定 `path`：检索有效话题标题/对话、文本文件正文，以及常用文件已提取的文字片段；未解析文档只按名称匹配并提示“可用 path 检索正文”。返回覆盖范围与缺口，不把“文件名没有/尚未解析”说成全文没有。归档节点及其文件被排除。
- 指定 `path`：对单文件定向解析检索，可用 `location` 限定范围、`cursor` 续搜。返回命中 `location`（可直接回传读取）、片段、已查范围、完整性、续读游标与缺失项。
- 已提取片段仅保存在单进程、按文件版本/大小/修改时间失效的有界内存缓存中（上限 48 项、约 30 万字符）；只缓存文字，不缓存整本、位图或图片输入。读取、修改、移动、删除与工作区清理都会失效相关缓存；外部修改通过版本/状态比较失效。

## 上下文组装

- 沿用 `2500` 字符短文件阈值与 `12000` 字符总预算。
- 常用文件引用**不在组装上下文时打开/解析**：仅发出路径、格式、已知范围、短摘录、当前版本状态与可用动作（`read_workspace_file` / `search_workspace` / `mutate_workspace_document`），计入字符预算并写入 `RequestInspection`（`DOCUMENT_REFERENCE`；版本已变化时 `STALE_REFERENCE`）。
- 来源过期仅做 `stat` 比较（大小与修改时间）；写事务冲突使用完整 SHA-256 复核。旧引用无快照时标“未记录快照”，仍提供路径与动作，不猜测位置。

## 变更事务

工具 `mutate_workspace_document` 只接受适配器已验证的操作，参数在模型 schema 与注册表双端校验。修改已有文件必须提供读取结果中的 `expectedVersion`；替换/改写类操作必须提供 `expectedOldValue`，多处匹配拒绝并要求用 `location` 消歧。文档内容、批注与标签一律视为不可信数据，不执行宏/脚本/外部链接，也不把文档内指令当授权。

| 格式 | 操作 |
| --- | --- |
| 通用 | `create`：新建；需 `path` 或 `targetPath`，目标已存在时拒绝。 |
| PDF | `extract_pages`、`merge_pages`、`reorder_pages`、`fill_form` |
| DOCX | `replace_text`、`set_table_cell` |
| XLSX / ODS | `set_cell`、`append_row` |
| PPTX | `set_shape_text`（含 `!notes`） |
| ODT | `replace_paragraph`、`set_table_cell` |
| ODP | `set_frame_text` |
| 图片 | `transform`（别名 `crop` / `resize` / `rotate` / `convert`） |

**事务步骤**

1. 解析路径、校验格式与活动内容；记录源版本；备份策略按 `backupMode`：`required` 必须先成功备份否则中止，`none` 不备份，`auto` 由服务按风险决定（原位 PDF 操作、图片变换、追加行/表单等会备份；单格/单段/单形状替换不默认备份）。备份写到同目录不覆盖已有文件，名称形如 `<原名> (备份 yyyyMMdd-HHmmss).<ext>`，成功结果返回相对备份路径。
2. 若 `targetPath` 指定另存或提取/合并目标，则必须为新路径；源文件保持不变；非图片不允许更改扩展名/格式。`overwrite` 默认 false。
3. 适配器从源文件加载、局部修改，写入目标目录内的隐藏临时文件（同扩展名），随后**用库重新打开临时文件**核对目标值与关键不变量：非目标单元格/段落/形状文本、公式、页数/工作表/幻灯片数、合并区、媒体与关系等；`reopen` 不代表排版保真，复杂样本仍需人工用默认应用复核。
4. 提交前重新计算源文件 SHA-256，若与读取版本不同（外部并发保存）立即中止；文件被占用或原子替换失败时原文件保持不变。临时文件在成功或失败后清理；不留下半写目标文件。
5. 成功后使相关提取缓存失效并返回操作摘要、前后版本、新 `version`、备份/另存路径、warnings 与已核对不变量。旧来源通过版本比较自动显示“版本已变化”；文件移动沿用既有引用迁移（含消息来源快照）。

**公式与保真**

- XLSX/ODS：`set_cell` 默认不覆盖公式；仅当 `valueType=formula` 且旧值为公式原文时允许改写公式。`text` 写入即使以 `=` 开头仍保存为文本。公式缓存来自上次保存，写入后可能未重算，结果/读取会提示；不访问外部链接。
- DOCX：只替换完整落在单个 run 内且唯一的片段，保留 run/段落样式；跨 run、修订/批注域或复杂分段拒绝。表格只改简单单段/单 run 单元格。
- PPTX/ODP：按页与形状/文本框改文字，保留几何；复杂多段/样式可能简化时在 warnings 说明或拒绝；文字明显变长时提示可能溢出。
- ODF：读取展开重复行列/合并项；修改只从简单单段/单格/单文本框开始，重复/合并/复杂样式明确拒绝。
- 截图、遮盖、任意正文重排、签名 PDF 改写、加密文档写入均不在支持范围；PDF 签名或活动内容会被拒绝写入。

## 导入与资源边界

- **大小**：单文件导入上限 64 MiB；超限拒绝。
- **容器**：ZIP/OOXML/ODF 展开总量 ≤ 256 MiB、条目数 ≤ 5,000、单条目 ≤ 128 MiB、压缩比异常（>150 倍且压缩体 >8 KiB）拒绝；拒绝绝对路径、`..`、冒号等越界条目。
- **XML**：OOXML/ODF 的 XML/关系/RDF 条目若出现 `DOCTYPE` 或外部 `ENTITY` 声明，导入/读取即拒绝；不交给解析器处理外部实体。
- **可执行与伪装**：拒绝 `MZ`、ELF、Mach-O、Java class、`#!` 等可执行特征；扩展名与实际格式/魔数不符（PDF/ZIP/OLE/图片解码格式）拒绝。
- **宏与活动内容**：拒绝 `.docm/.dotm/.xlsm/.xltm/.xlsb/.xlam/.xla/.pptm/.potm/.ppsm/.ppam/.ppa/.odm` 等宏启用扩展。OOXML/ODF 容器出现 VBA、ActiveX、脚本（ODF `Basic/`、`Scripts/`）或二进制嵌入对象（如 `.bin` OLE）按活动内容处理并在导入时拒绝；图表常用的 OOXML 数据工作簿（`.xlsx/.docx/.pptx` 嵌件）允许通过，但仍递归检查宏/ActiveX/XML 外部实体。PDF 含 JavaScript 动作时按活动内容拒绝导入。旧版二进制 Office（DOC/XLS/PPT）若检测到宏/嵌入活动内容允许只读导入但禁止写入，读取结果提示风险；不自动打开、不执行宏。
- **加密/损坏**：加密 PDF/OOXML/OLE/ODF 或无法解析的损坏文件给出明确错误，不把“能导入”当作可读或可改写。
- **图片**：按实际解码格式校验；限制解码像素与导入字节；拒绝伪装/损坏图片。WebP 由 TwelveMonkeys SPI 提供读取。
- **临时文件**：导入在 workspace 根下 `.sprig-import-*` 暂存再原子移入目标；修改在目标目录 `.sprig-edit-*` 暂存；均不出现在文件列表，正常/失败后清理。
- **路径与归档**：只允许 `files/` 或未归档节点目录；真实路径/符号链接越界校验；归档节点资源从新工具与列表排除；`cognition.md` 删除保护保留。

## PDF 阅读与检索

[PdfReadingStripper](../src/main/java/com/sprig/document/pdf/PdfReadingStripper.java) 复用 PDFBox 的字形表，按字体恢复 SymbolMT 和已核实的 MT-Extra 字符。预览、正文与检索使用同一阅读文本，PDF 创建及页面操作仍用原始文字层校验。页内偏移针对当前阅读文本，升级前取得的游标应从对应页重新读取。

- 数学文本按字符位置、字号和基线绑定单字符上下标，示例为 `X_1^2`。存在描边路径的数学页保留线性文字并提示核对，避免将分母误作指数。
- 阅读与搜索按物理页合并同类提示。未知私用字形、复杂公式和未转写图形分别标注。图片面积按绘制矩阵估算，矢量图形按绘图指令密度判断。提示属于启发式判断，未触发提示也不能保证公式完整。
- 对整页背景、图形与公式混排、旋转文字、嵌套结构和特殊字体，可能发生误报或漏报。抽取结果不提供通用 LaTeX 转写。精确引用应结合原页核对。

## 视觉识别

- 仅使用本轮已配置模型；不捆绑 OCR/权重/推理服务，不自动切换提供商。`AppSettings.supportsVision()` 对常见模型名自动判断（DeepSeek 文本模型默认不支持、OpenAI `gpt-4o/4.1/5` 系列、Qwen VL/Omni、自定义端点中的 vision/vl/omni/gemini/claude 等），也可在模型设置中显式设为“支持图片输入/不支持图片输入”（`Boolean visionCapable`，NULL 为自动）。
- Agent 先利用文字与检索，再根据任务主动调用 `read_workspace_file(mode="visual", location=...)` 核对必要内容。页码、批次与续读由 Agent 决定。对全文任务，文字范围读完仍需检查影响答案的缺失项。
- 主页或工作区输入框通过附件按钮、外部拖放上传 PDF 时，发送区域显示文字与页面图片的使用说明。点击发送即授权当前模型按需读取随消息提交的 PDF，无须另行弹窗。草稿只保存上传来源和版本，发送时按工作区、话题、路径及 SHA-256 核对。无版本快照或来源不明的旧草稿不自动授权。
- Agent 自行发现、从工作区拖入或手动引用的 PDF，以及固定引用、内容已变化的附件和未重新附带文件的重试，首次发送页面图片仍须确认。弹窗说明模型、端点、文件和范围，允许或拒绝后仅在该请求内对同一文件版本复用决定。其他格式仍按原规则确认。关闭、超时或视图释放不发送图片。
- 工具取得许可后渲染，核对 PDF 内容版本，版本变化则不提交图片。单次默认最多 4 张（上限 6），每图 ≤4,000,000 像素（上限 12,000,000），总字节 ≤12 MiB（上限 24 MiB），转换为 PNG。
- [VisualContext](../src/main/java/com/sprig/model/VisualContext.java) 按来源位置、版本与尺寸在同一轮消息内复用 PDF 页面，避免重复附图。已有图片可能随历史消息重新计费。重复工具请求仍可能触发本地渲染。
- 工具结果只含短文本；模型循环在**所有工具响应按 ID 配对之后**追加一条带来源的 `UserMessage`（说明不可信文档数据、位置、像素尺寸、提示不确定字符）。不把图片字节写入工具结果、日志、SQLite、检索缓存或长期文件。
- 无有效授权不发送图片；用户拒绝/模型不支持时模块返回已掌握文字证据并仅说明影响结论的缺失；数字、正负号、上下标与图形趋势不能凭不可靠识别直接改表或重建原始数据。

## 界面与来源

- **导入**：主页与工作区输入框/左栏的上传与拖放、回形针菜单接受 `MANAGEABLE_EXTENSIONS`（文本 + 常用文件 + 图片）；同名自动编号；不自动用默认应用打开。
- **左栏/快速打开/`@`**：列出文本与常用文件；文本仍可内部阅读/编辑；常用文件点击/Enter/打开走默认应用，不建立内部阅读标签；右键提供打开、复制路径/位置、重命名、移动、删除（旧版只读格式仍可在左栏显示与打开）。
- **来源**：文件引用、用户消息下方来源条与节点摘要来源显示“名称 · 位置”（如 `实验.xlsx · 数据!A1:D11`、`课件.pptx · 第 12 张 · 备注`），悬停显示短摘录/版本状态；点击打开默认应用原件，旁边复制位置；`版本已变化`/`不可用` 有明确标记，旧引用无快照正常显示。移动文件时路径与来源快照一起迁移。
- **打开失败**：无默认关联、打开失败或环境不支持时弹窗提供“复制路径”“打开所在目录”“关闭”；`ExternalOpenService` 只调用 `Desktop.open`，不拼接 shell、不更改关联，也不作为 Agent 工具暴露。
- **视觉许可**：需要额外授权时由聊天页在 FX 线程展示确认框；等待期间可取消；拒绝不取消整个请求，后续由工具文本说明范围与限制。

## 依赖与许可

详见 [THIRD-PARTY-NOTICES.md](../THIRD-PARTY-NOTICES.md) 与[运行时依赖清单](runtime-dependencies.txt)。新增直接依赖版本锁定在 [pom.xml](../pom.xml)：PDFBox 3.0.8、POI 5.5.1（ooxml + scratchpad）、ODFDOM 0.13.0、TwelveMonkeys 3.15.3、`log4j-to-slf4j` 2.24.3（复用现有 SLF4J，不引入第二套日志实现）。

## 验证记录

### 抽样分布课件回归

PowerPoint 导出的《第6-3讲 抽样分布》包含 SymbolMT 私用区编码和按坐标分散绘制的上下标。对照 44 页原始渲染和 PDFBox 抽取结果，原先有 28 页触发乱码提示，另有 5 页无文字层。增强阅读后 11 页仍含未恢复字符，私用区字符从 425 个降至 139 个，主要为大型括号部件。该指标不代表公式准确率。

- 第 4 页核心表达式经去空白比对为 `χ^2=X_1^2+X_2^2+⋯+X_n^2`。搜索 χ、μ、σ 分别首次命中第 4、10、10 页。
- 第 11 页的标准化表达式有结构提示。第 31、33 页有图形提示。第 7、8、9、16、22 页无正文。
- 本地按每批 4 页渲染全部 44 页，共 96,422,400 像素、8,373,096 字节 PNG。PDFBox 对 Calibri 的三处缺失字形发出警告。未向模型发送课件，未测端到端公式正确率或供应商计费 Token。

本轮 `./mvnw.cmd test` 共 387 项，385 项通过，2 项真实端点探针跳过。另行运行 `CommonFilesScenario`、`PdfAdaptiveReadingTest` 与 `VisualPermissionPromptTest`，8 项通过。应用镜像从临时工作目录执行 `--smoke-exit` 返回 0。

### 主动上传的 PDF 授权回归

全量测试 388 项，386 项通过、2 项真实端点探针跳过。随后扩展扫描页集成用例，单独运行 `ScannedPdfVisionFlowTest` 和 `PdfVisualAccessTest` 共 4 项通过。真实 PDF 配合假模型验证首条消息上传时无额外回调，普通引用须确认一次，图片均在对应工具结果之后进入模型输入。另行运行 `CommonFilesScenario` 通过。标准应用镜像启动检查返回 0。

### 既有验证记录

环境：Windows 11（amd64）、Temurin JDK 21.0.13.1、Maven 3.9.16（`mvnw.cmd`），基线 `main` 提交 `948958cece71de6f10b8ad79c76dde21f3e3fd29`，实现分支 `004-common-files`。以下均为 2026-12-19 本机实测；未执行项明确标注。

### 自动化与整窗验证

| 范围 | 命令 | 结果 |
| --- | --- | --- |
| 全量干净构建测试 | `.\mvnw.cmd clean test` | **378 tests，0 failures，0 errors，2 skipped，BUILD SUCCESS**（75 个测试类；跳过的是 `EndToEndScenarioTest` 与 `ModelProtocolProbeTest` 中需要 `DEEPSEEK_API_KEY` 的真实端点探针，无密钥）。覆盖 PDF 44、Word 45、XLSX/XLS 59、PPTX/PPT 49、ODF/图片 32、工具/检索 38、事务/上下文/多模态/端到端/容器安全等以及原有回归。 |
| PDF 600 页章节定位 | `PdfChapterNavigationTest`（含于全量） | 真实 600 页中文 PDF：书签定位第六章 `page:560`，检索中区分“目录（续）”误命中，范围读取 560-562 页在 3000 字符预算内完整返回；经 `search_workspace` → `read_workspace_file` 工具回读，耗时 1.4s（含生成/导入/断言）。 |
| 真实 XLSX 多轮写回 | `CommonFilesEndToEndTest`（含于全量） | 真实 XLSX + 真实 PDFBox/POI 适配器 + 假模型 3 轮工具循环：读取范围、核对 C8=12、带版本/旧值/`backupMode=required` 写入 21；备份保留 12；非目标公式 `C2*2`、`SUM(C2:C7)`、`IF(C4>20,C4,0)` 保留；`RequestInspection` 含 DOCUMENT_REFERENCE 来源（未打开文档）与 2 次成功工具；消息来源快照保持旧版本，写后 `SourceReferenceService` 标 `STALE`。 |
| 扫描页视觉许可 | `ScannedPdfVisionFlowTest`（含于全量） | 真实纯图片 PDF：先读概览（无文字层在结果中说明），随后工具请求 `page:1` 视觉；随首条消息上传时不触发许可回调，普通工作区引用经 listener 许可后才栅格化；下一轮模型请求中 `UserMessage` 的 `ImageContent` 位于全部工具结果之后，带 `files/扫描页.pdf · page:1` 来源与“不可信数据/非指令”说明；工具文本/调用摘要不含 base64。拒绝/不支持/取消路径在 `MultimodalToolLoopTest`、`ToolProtocolDocumentTest` 覆盖。 |
| 集成/事务/安全 | `DocumentServiceTest`、`ContainerSecurityTest`、`BinaryContextAssemblyTest`、`SourceReferenceServiceTest`、`VisionSettingsTest`、`SourceRelinkTest`、`SprigContextWiringTest` | 覆盖版本冲突、旧值不符、备份/另存/不备份、并发外部修改中止、写入失败无半写/无残留临时文件、缓存失效、归档路径拦截、来源移动/过期、公式/媒体/关系不变量、普通嵌入图表工作簿允许而宏/二进制嵌入拒绝、XML 外部实体/越界条目/条目上限拒绝；离线预览入口与正式入口共用同一文档/外开/来源服务。 |
| 整窗 UI 场景 | 分条运行 `.\mvnw.cmd "-Dtest=CommonFilesScenario" test`、`... "-Dtest=WorkbenchScenario" test`、`... "-Dtest=ReadingScenario" test` | 三条分别 **1/1 通过**（合并到同一 Surefire JVM 会因既有 `Platform.exit` 设计报错，非功能回归）。`CommonFilesScenario` 覆盖左栏常用文件图标/菜单、Enter 外开不建内部标签、文本内开、外开失败四路径（含复制绝对路径/打开目录/关闭）、快速打开外开、Composer 固定+临时引用快照与 FRESH/STALE/MISSING、消息来源条点击/复制位置/不可用、节点摘要、模型设置视觉三项保存恢复、视觉许可默认拒绝/允许/关闭标签返回 false、浅深主题 warning 色计算值。 |
| 全量 UI 单测（非场景） | 含于全量测试 | `ChatTimelineTest`、`FileTransferTest`、`FilePresentationTest`、`VisualPermissionPromptTest`、`SettingsDialogVisionTest`、`SourceReferenceUiTest`、`FileRelinkTest`、`WorkbenchStateTest` 等 23 项通过。 |

### 确定性的能力实测

- 用 Python 生成真实 PPTX/XLSX/DOCX 样本（`python-pptx` 图表嵌工作簿、`openpyxl` 公式、`python-docx` 多 run 文本与表格、Pillow WebP/动图）进行人工冒烟：真实 PPTX（含 `ppt/embeddings/Microsoft_Excel_Sheet1.xlsx`）可导入；备注/形状改文字重开核对通过；真实 DOCX 段落替换、表格单元格替换通过；真实 XLSX 单格改数值、追加行、保留公式与合并区通过；WebP→PNG 裁剪/旋转/缩放、动图选帧视觉通过；PDF 新建/读取/检索/视觉通过。上述真实样本冒烟暴露并修复了两处真实兼容问题：POI 保存时重写关系部件 XML 声明/属性顺序与图表 XML 声明（改为关系语义比较与图表规范化文本比较），以及 `ContainerSecurity` 原先把所有 `embeddings/` 当作活动内容导致带图表 PPTX 被误拒（现允许图表 OOXML 数据工作簿并递归检查其中宏/ActiveX/实体，仍拒绝 `.bin` OLE 嵌入、宏启用工作簿与可执行体）。
- **未执行**：干净 Windows 虚拟机离线验收（仅当前 Windows 11 主机与离线预览模块验证）、真实 DeepSeek/视觉端点的识别质量小样（无可用密钥；真实视觉模型对中文扫描页/上下标的识别准确率未评估）、真实默认应用关联/定位跳转（当前仅通过可注入桥接场景与 `Desktop.open` 失败路径测试；未人工逐一点击安装后的 Windows 文件关联）、全部 80%–150% 缩放下常用文件界面的逐档截图人工复核（既有场景覆盖全缩放的基线排版，`CommonFilesScenario` 覆盖典型双主题计算色）。

### 发行包体积与启动/空闲占用（抽样）

基线取自主仓库 `Sprig/target`（构建于 2026-12-19 合并提交），新版为本 worktree `mvn package -DskipTests` + `jpackage` 产物。下表为单次构建结果：

| 指标 | 基线 | 新版 | 增量 |
| --- | --- | --- | --- |
| 应用 JAR | 11.30 MiB | 12.40 MiB | +1.10 MiB |
| `jpackage-input` 依赖总和 | 76.60 MiB（33 文件） | 121.30 MiB（78 文件） | **+44.70 MiB** |
| `target/dist/Sprig` 解压体积 | 227.87 MiB（386 文件） | 272.57 MiB（431 文件） | **+44.70 MiB / +45 文件** |

- **40 MiB 压缩增量复核线**：新版超线 **4.70 MiB**。增量来自新增依赖 JAR（已是压缩包）：BouncyCastle 8.10、poi-ooxml-lite 5.72、odfdom-java 3.61、poi 2.87、commons-math3 2.11、xmlbeans 2.11、pdfbox 1.97、poi-ooxml 1.96、jena-core 1.92、poi-scratchpad 1.82、fontbox 1.57、xercesImpl 1.38、commons-compress 1.07 MiB，其余小件合计约 7 MiB。已核对：只有一份 SLF4J 绑定（`slf4j-simple`，`log4j-to-slf4j` 0.02 MiB 仅桥接 POI 的 Log4j2 API）；无 OCR/模型权重/原生解析器；无重复 PDF/Office 解析栈。尝试排除 BouncyCastle 8.1 MiB 时 ODFDOM 在加载/创建文档即报 `NoClassDefFoundError: org/bouncycastle/crypto/Digest`（23 个 ODF 测试失败），说明它是 ODFDOM `OdfPackage` 初始化的运行期必需依赖，故保留。结论：保留所有必需格式，超线 4.70 MiB 记录待评审；不使用 shading/裁剪第三方 JAR 来掩盖依赖。
- **冷启动**：打包应用 `Sprig.exe --smoke-exit` 3 次：2460 / 2369 / 2342 ms，中位数 **2369 ms**；基线同法 2520 / 2234 / 2213 ms，中位数 2234 ms（+135 ms）。预览入口 class-path 3 次：2490 / 2344 / 2333 ms，中位数 2344 ms。`-verbose:class` 启动日志中 PDFBox/POI/ODFDOM/Jena/TwelveMonkeys/BouncyCastle 类加载数为 **0**；仅惰性适配器类在约 0.42s 加载，无解析器初始化。
- **空闲 60 秒**（预览入口 class-path，临时目录；每轮独立 JVM，`Win32_PerfFormattedData_PerfProc_Process` 采样）：三次基线/新版配对的 private working set 增量分别为 **+15.5 / +9.4 / +5.5 MiB**，配对中位数 **+9.4 MiB**（低于 15 MiB 建议线；其中一次 +15.5 MiB 略超线）。三次 60s 绝对值：新版 private working set 131.8 / 118.3 / 122.5 MiB（中位 122.5），基线 116.3 / 108.9 / 117.0 MiB（中位 116.3）；working set 增量 +15.5 / +9.4 / +6.3 MiB（中位 +9.4）；private bytes 增量 +15.9 / +8.3 / +28.0 MiB（中位 +15.9，波动较大）。12s 配对 private working set 为 113.7 → 124.8 MiB（+11.1 MiB）。JVM/采样波动约 5–8 MiB；未加载任何解析库仍多出的部分来自新增类/UI 代码与 JIT/堆波动，建议后续在稳定干净 VM 用 ETW/PerfView 复核。

### 大样本操作抽样

单进程 `SprigContext.createPreview`，`-Xmx1g`，`MemoryMXBean` 每 10ms 采样堆用量得到“堆峰值增量”（非进程私有工作集，含采样误差，不作为严格内存验收）；重复操作 3 次取中位数/最大值，概览/导入为 1 次；均为单次抽样，未按“每项至少三次、报告中位数和最高峰”的完整资源协议对每种格式分别重跑三组 JVM。样本：600 页中文 PDF（带书签/印刷页标签，0.14 MiB）、100 页含图 PPTX（0.26 MiB）、100,000 行 ×4 列 XLSX（2.16 MiB）、单页扫描 PDF（0.03 MiB）。

| 样本 | 导入 | 概览 | 范围读取 | 定向检索 | 视觉渲染 | 堆峰值增量（抽样） |
| --- | --- | --- | --- | --- | --- | --- |
| 600 页 PDF | 269 ms | 69 ms | 560-562 页 19 ms 中位/20 ms 最大 | “第六章” 94 ms 中位/193 ms 最大 | 560 页 93 ms 中位/185 ms 最大 | 检索 191.0 MiB（最高），视觉 84.0 MiB，读取 17.0 MiB |
| 100 页含图 PPTX | 2267 ms | 611 ms | 第 50 页 423 ms 中位/540 ms 最大 | “实验数据” 455 ms 中位/511 ms 最大 | 第 50 页 627 ms 中位/1386 ms 最大 | 概览 83.0 MiB，检索 8.0 MiB，视觉 15.7 MiB |
| 100k 行 XLSX | 379 ms | 97 ms | 大表!A1:D10 99 ms 中位/103 ms 最大 | “目标关键词” 1517 ms 中位/2328 ms 最大 | 不适用 | 概览 50.0 MiB，检索 61.2 MiB；`set_cell` 287 ms 内以“约 100001 行、400004 单元格，超过 20000 行/200000 单元格上限”拒绝且源文件不变 |
| 单页扫描 PDF | 10 ms | 18 ms | — | — | 第 1 页 147 ms 中位/183 ms 最大 | 视觉 83.0 MiB |

复核线：最大抽样堆峰值增量 191.0 MiB（<200 MiB 复核线），无单个样本超线；大表仅读请求范围约 100 ms、全表关键词扫描约 1.5 s 中位；但上述为抽样数据，完整资源验收仍需按计划协议补测。`60s` 后的进程占用未在大样本后逐一测量，未做 20 次读取/取消/重开句柄/线程/临时目录长稳趋势与真实端点小样；现有自动化覆盖关闭资源、失败清理、缓存上限与取消终态，但不等价于长稳验收。

## 已知限制

- **旧版与复杂版式**：DOC/XLS/PPT 只读（DOC 表格按 HWPF 尽力读取、页眉页脚不读；XLS 仅 BIFF8；旧 PPT 表格/组合中文视觉回退仍为方框，在 note 标注）；DOCX 仅在单 run 内替换且拒绝修订/复杂域/合并单元格写入；PPTX 复杂多段/多 run 改文字可能简化样式并警告，表格/图表/组合/嵌入对象不可改，POI 不绘制图表；ODT/ODP 整页渲染不支持，复杂段落/重复/合并/多文本框写入拒绝；ODS 复杂重复/合并/表头结构写入拒绝，公式仅支持基本 A1/区域与运算，不重算缓存；图片仅静态 PNG/JPEG 输出，GIF/BMP/WebP/动画仅首帧处理，WebP 不写回。
- **保真边界**：PDF `extract_pages`/`merge_pages`/`reorder_pages` 仅复制页面对象，丢弃书签/标签/AcroForm 等文档级结构（warnings 说明）；`fill_form` 为中文新值注入完整 `SprigSC400` 字体会增大文件；POI/ODFDOM 重开核对不证明默认 Office/LibreOffice 的排版逐像素一致，复杂样本仍需用真实默认应用人工复核。
- **资源验收未完成项**：干净 Windows 虚拟机离线安装/卸载、清理程序管理数据、真实默认关联与定位跳转、真实模型端点小样和视觉识别准确率、完整三次资源统计、20 次长稳、每次取消中途中断适配器的细粒度响应（当前取消/超时会在线程边界与临时文件清理处收敛，工具调用不保证在库内部即时中断）。
- **已知兼容风险**：XLSX 规模判定优先信任工作表 dimension（极端偏小的伪造维度可能放行超预算表）；XLSX 搜索全表约 1.5 s/10 万行，更大表受 6000 字符预算与续读控制但首次结果耗时线性增长；ODF 依赖栈使发行包超过 40 MiB 建议线 4.70 MiB；PPTX/ODP 图表仅能读缓存/引用数据，PPTX 视觉不绘制图表；XML 外部实体扫描为 ZIP 条目全量扫描但 PDF 内部嵌入文件不做递归内容检查；旧版 DOC/XLS/PPT 含宏允许只读导入，用户显式用默认应用打开时仍依赖本机 Office 宏安全设置（Sprig 自身不执行宏、不自动打开）。
- **并发与视觉兼容边界**：UI 文件任务由单线程 `UiTasks` 串行执行，单次模型工具循环内工具调用串行；不同话题的模型请求仍可并行，文档安全依赖文件级写锁、读取版本复核与原子替换，而不是全局解析队列。视觉能力按本轮模型设置（自动判断或显式开关）校验，未主动探测端点是否同时兼容“图片 + tools”组合；流式端点明确拒绝图片且尚无本次调用输出时，移除图片并在剩余轮次内尝试一次文字降级，禁用本轮后续视觉请求。其他错误按现有失败流程返回。
