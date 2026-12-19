# 第三方组件与分发声明

本文件汇总 Sprig 发行包中直接使用的第三方组件及需要特别关注的分发约束。完整运行时依赖树（含传递依赖与版本）见 [docs/runtime-dependencies.txt](docs/runtime-dependencies.txt)，随包复制的依赖 JAR 保留其原始 `META-INF/LICENSE*`、`META-INF/NOTICE*` 与 `META-INF/DEPENDENCIES` 文件。

核对环境：Temurin JDK 21.0.13.1、Maven 3.9.16、2026-12-19；依赖版本在 [pom.xml](pom.xml) 中锁定。新增常用文件能力仅使用下表的进程内 Java 库，**没有随包安装或下载本地 OCR、视觉权重、语言模型、Office/Python 运行时、后台服务或浏览器内核**。

## 新增的直接依赖

| 组件（Maven 坐标） | 版本 | 用途 | 分发许可 | 备注 |
| --- | --- | --- | --- | --- |
| `org.apache.pdfbox:pdfbox`（含 `pdfbox-io`、`fontbox`） | 3.0.8 | PDF 解析、生成、页面操作、表单与页面栅格化 | Apache License 2.0 | 工作树中实际解析的 PDFBox/JAR 自带 `LICENSE`、`NOTICE`、`DEPENDENCIES`；仅取 `pdfbox` 库，不含 `pdfbox-app`、调试器或示例。 |
| `org.apache.poi:poi-ooxml`、`poi-scratchpad`（及传递 `poi`、`poi-ooxml-lite`） | 5.5.1 | DOCX/XLSX/PPTX 与旧版 DOC/XLS/PPT；OOXML 读取/写入与旧版只读 | Apache License 2.0 | 两个直接 POI 工件同版本；`poi` 由两者共同传递一次。 |
| `org.odftoolkit:odfdom-java` | 0.13.0 | ODT/ODS/ODP 读取、生成与局部修改 | Apache License 2.0 | 仅取 `odfdom-java`，不引入 ODF Toolkit 的其它工具包。 |
| `com.twelvemonkeys.imageio:imageio-webp`（及 `imageio-core`、`imageio-metadata`、`common-*`） | 3.15.3 | 补 JDK ImageIO 的 WebP 读取 SPI | BSD 3-Clause | 只读 WebP；不承诺同格式写回。 |
| `org.apache.logging.log4j:log4j-to-slf4j` | 2.24.3 | 将 POI 使用的 Log4j2 API 路由到已有 SLF4J Simple | Apache License 2.0 | 避免再打包第二套日志实现；`log4j-api` 由 POI 传递。 |

## 新增依赖带来的传递组件（需随发行包保留声明）

| 组件 | 版本 | 许可 | 来源/用途 |
| --- | --- | --- | --- |
| Apache XMLBeans | 5.3.0 | Apache-2.0 | POI OOXML 的 XML 绑定；`META-INF/LICENSE.txt` / `NOTICE.txt` 随 JAR 分发。 |
| Apache Commons Compress / IO / Collections4 / Math3 / Codec / CSV / Lang3 / Validator / BeanUtils / Digester / Collections / Logging | 1.28.0 / 2.21.0 / 4.5.0 / 3.6.1 / 1.20.0 / 1.10.0 / 3.20.0 / 1.10.1 / 1.11.0 / 2.1 / 3.2.2 / 1.4.0 | Apache-2.0 | POI、ODF 与 PDFBox 的传递依赖；见运行时清单。 |
| Apache Jena Core / Base / IRI | 4.10.0 | Apache-2.0 | 随 `odfdom-java` 传递（RDF 元数据支持）；未使用外部模型或远程推理。 |
| Xerces2 Java / Xalan Serializer | 2.12.2 / 2.7.3 | Apache-2.0 | ODFDOM 的 XML 解析/序列化传递依赖；容器入口已先拒绝 `DOCTYPE`/`ENTITY`。 |
| Bouncy Castle Provider (`bcprov-jdk18on`) | 1.83 | Bouncy Castle Licence（MIT 风格） | ODFDOM 的签名/加密校验传递依赖；纯 Java。 |
| Caffeine、RoaringBitmap、java-rdfa、commons-cli、commons-validator、commons-beanutils、commons-digester、commons-collections、commons-lang3、org.json | 见运行时清单 | Apache-2.0 / MIT / BSD / Public Domain 等（按各 JAR 内声明） | ODFDOM/Jena 传递依赖。 |
| SparseBitSet、CurvesAPI、Commons Math3、Log4j API | 1.3 / 1.08 / 3.6.1 / 2.24.3 | Apache-2.0 / BSD / Apache-2.0 | POI 与日志桥接传递依赖。 |

传递依赖的逐项清单与版本以 [docs/runtime-dependencies.txt](docs/runtime-dependencies.txt) 为准；打包后 `target/jpackage-input` 中的 JAR 与清单一致，各 JAR 内原始许可文件不裁剪。

## 既有运行时组件（摘要）

| 组件 | 版本 | 许可 |
| --- | --- | --- |
| LangChain4j（OpenAI 适配、HTTP 客户端、核心） | 1.24.1 | Apache-2.0 |
| Jackson（annotations/core/databind）、JSpecify、jtokkit、Mutiny Zero | 见运行时清单 | Apache-2.0 或 MIT（见各自 JAR） |
| JavaFX（controls/fxml/web/media 与 Windows 本机库） | 21.0.5 | GPL-2.0-with-classpath-exception |
| CommonMark 及 GFM 扩展 | 0.24.0 | BSD-2-Clause |
| sqlite-jdbc（含 SQLite 原生库） | 3.49.1.0 | Apache-2.0 / SQLite Public Domain |
| SLF4J API / Simple | 2.0.16 | MIT |
| JNA / JNA Platform | 5.17.0 | LGPL-2.1-or-later 或 Apache-2.0（双许可） |
| Lucide 图标字体、Highlight.js、KaTeX、Twemoji、Inter、Noto Sans SC（阅读资源） | 见 `src/main/resources` 内许可证 | 各自随包许可证，原文件保留 |

## 原生库与模型核查

- PDFBox、POI、ODFDOM、TwelveMonkeys 与 LangChain4j 为纯 Java 库；未发现随新增依赖引入的 OCR 权重、视觉模型、推理引擎或平台专用可执行文件。
- 发行包中可能存在的原生内容仍来自既有 JavaFX 运行时、`sqlite-jdbc` 的 SQLite 本机库与 JNA；其许可与声明保持在对应工件中。`jpackage` 产物中 JDK 运行时由 Temurin 21 提供，许可文件随运行时镜像保留。
- PDF 生成只嵌入仓库自带 `SprigSC400.ttf` 的子集；该字体为 SIL Open Font License 1.1（见 [LICENSE-sc](src/main/resources/reading/fonts/LICENSE-sc)），已改名 `SprigSC` 且未使用保留字体名；阅读区其余字体与资源许可原样保留。
- 视觉识别仅将经过用户许可的页/图片作为本轮模型消息发送给用户在设置中配置的端点；不下载、不捆绑、不切换模型或 OCR 服务。

## 复核命令

```powershell
.\mvnw.cmd dependency:list "-DincludeScope=runtime" "-DoutputFile=docs/runtime-dependencies.txt"
.\mvnw.cmd package -DskipTests
Get-ChildItem target\jpackage-input\*.jar | Measure-Object Length -Sum
```

若升级任一直接依赖，必须重新生成运行时清单、核对传递依赖的许可/NOTICE、确认没有新增本地 OCR 运行时或模型权重，并重跑 PDF/Office/ODF/图片回归与发行包启动检查。
