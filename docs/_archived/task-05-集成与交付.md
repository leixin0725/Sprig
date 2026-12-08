# 阶段 05 · 集成、试用与工程交付 Task

> 依据：[Sprig-v0.1-plan.md](./Sprig-v0.1-plan.md) · [Sprig-v0.1-需求与实现计划.md](./Sprig-v0.1-需求与实现计划.md)（FR-01 至 FR-06、第 6 节）· [Sprig-v0.1-技术选型.md](./Sprig-v0.1-技术选型.md)

## 1. 从现状确定边界

- 阶段 00–04 已全部落地并完成单模块测试与双入口冒烟启动。
- 尚待完成：系统级故障回归（迟到回调、落库失败、重启恢复、并发文件冲突）、第 6 节八步端到端场景自动化验收（含真实 DeepSeek 联调验证）以及脱离 IDE 的 `jpackage` Windows 应用镜像打包验证。

## 2. 验证与交付设计

1. **故障与可靠性回归（`EndToEndReliabilityTest`）**：
   - 覆盖取消后迟到回调不污染当前状态、落库失败触发 `onPersistenceFailure`、重启恢复 `INTERRUPTED`、文件并发修改冲突、写入后中断不重放副作用。
2. **八步端到端场景验收（`EndToEndScenarioTest`）**：
   - 以“Java 大作业需求分析与架构评审”为样例，完整走通建工作区 → 建议建枝 → 双栏探讨 → 认知更新与用户修订 → 跨节点自主检索 → 短/长/节点引用与去重 → 历史改写与归档过滤 → 跨节点文件产物与认知保护 → `RequestInspection` 检查。
   - 条件化运行真实 DeepSeek 端到端工具与认知更新集成测试（`DEEPSEEK_API_KEY` 就绪时执行）。
3. **独立打包交付（`pom.xml` + `jpackage`）**：
   - 在 `pom.xml` 中配置 `maven-jar-plugin` 与 `maven-dependency-plugin`（将依赖复制到 `target/libs`），使用 Temurin JDK 21 的 `jpackage --type app-image` 生成独立 Windows 应用镜像并验证运行。

## 3. 验收与原子提交

1. **提交 1：`test(integration): 补充关键故障回归与八步端到端场景验收测试`**
   - 验收：`EndToEndReliabilityTest`、`EndToEndScenarioTest` 与真实 DeepSeek 端到端验证全部通过。
2. **提交 2：`build(package): 配置依赖打包与 jpackage Windows 应用镜像生成验证`**
   - 验收：`./mvnw.cmd package` 与 `jpackage --type app-image` 成功生成可执行镜像并完成冒烟验证。
