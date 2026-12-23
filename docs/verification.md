# GitHub 项目管家 V1 验收记录

验收于 2026-12-22 至 2026-12-23 在 Windows、Temurin JDK 21.0.13.1、MySQL 8.0.46 和 Chromium 浏览器上执行。AT-01 至 AT-13 全部通过。

- 在项目根目录执行 .\mvnw.cmd -Pmysql-it clean verify，退出码为 0。53 项默认测试和 1 项 MySQL 集成测试通过，失败、错误、跳过均为 0。
- 在隔离的 MySQL 实例上验证 Flyway 首次迁移和重复启动。六个线程同时确认同一建议，数据库只保留一个待办 ID。重启应用后可读回原来的报告和待办。
- DSH 沿用百炼 `deepseek-v4-flash-0731` 完成前端脚本语法检查，复核了完整 Git ref、GitHub 只读请求、待办校验和模型重试。最终复核确认校验器允许单层 JSON 代码围栏，并拒绝附加正文、非法 JSON 和未知证据编号。
- 浏览器实测登记仓库、生成报告、勾选保存、重启读取及切换仓库。390 像素视口无横向溢出，输入框字号 16 像素，页面响应减少动态效果设置。

## 用例对照

| 用例 | 状态 | 核对结果 |
|---|---|---|
| AT-01 启动与迁移 | 通过 | Maven 构建、空 MySQL 库的首次迁移、页面和健康接口通过。 |
| AT-02 仓库登记 | 通过 | 简写和 HTTPS 地址复用同一记录。非法地址触发参数错误，不调用 GitHub。 |
| AT-03 基线选择 | 通过 | 草稿过滤、多页发布、默认预发布及显式标签验证通过。 |
| AT-04 固定 SHA | 通过 | 解析完整的分支和标签引用，保存两端 SHA。旧报告和 README 来源保留原有版本。 |
| AT-05 无发布基线 | 通过 | 无基线与事实摘要可同时显示，无基线时跳过提交对比。 |
| AT-06 对比状态及覆盖范围 | 通过 | 保存并展示一致、落后和分叉。分别记录提交和文件的覆盖状态。 |
| AT-07 证据归因 | 通过 | 夹具和固定 GitHub 证据回放均确认源码、发布说明和实机结果各有不同证据边界。 |
| AT-08 模型失败 | 通过 | 非法 JSON、未知证据和超时均降级。校验允许单层 JSON 代码围栏，拒绝附加正文或围栏内的无效证据。 |
| AT-09 上游错误 | 通过 | 自动测试区分 GitHub 限速、拒绝、超时和服务错误。实测限流另行记录失败状态。 |
| AT-10 待办确认与并发 | 通过 | 只保存所选建议。未知 ID 使整批请求失败，重复和并发保存保持一条。 |
| AT-11 历史隔离与恢复 | 通过 | 浏览器分别打开 UsageTime 和 Hello-World。第二个仓库没有借用第一个仓库的历史，首个仓库的待办在重启后可读。 |
| AT-12 真实仓库与真实模型 | 通过 | 12 月 23 日 13:07（北京时间）完成真实 GitHub 和百炼的直接联调。报告状态为 `COMPLETED`，只读工具轨迹、证据和报告见 UsageTime 样本。 |
| AT-13 本机与数据边界 | 通过 | 实际监听回环地址。GitHub 请求仅使用 GET，证据是固定仓库的 HTTPS 来源，前端以文本渲染外部内容。 |

## UsageTime 样本

基线 tag 为 v0.1.0-beta.1，提交为 `6813d7f5fb9723d6f9d2afeb232e89b00d07a8e2`。目标为 `master` 的 `598b5bca5ef446fd2b0e72424190ab95fbf1bec1`。GitHub 返回领先一个提交、18 个变更文件，提交和文件都排查到完整覆盖。 [提交对比](https://github.com/cbb1255/usagetime/compare/6813d7f5fb9723d6f9d2afeb232e89b00d07a8e2...598b5bca5ef446fd2b0e72424190ab95fbf1bec1)

GitHub 匿名额度恢复后，应用直接请求公开仓库 `cbb1255/usagetime` 并调用百炼 `deepseek-v4-flash-0731`。第 8 次分析记录了 `readReadme` 和 `readReleaseNotes` 的成功调用，生成 5 条已确认变化。通过 API 读回该报告和一条所选待办。

完整 API 回放使用已保存的 GitHub 响应和真实百炼模型 `deepseek-v4-flash-0731`。模型调用 `readReadme` 和 `readReleaseNotes`，返回 5 条通过校验的结论。分析状态为 `COMPLETED`，报告和所选待办均从 MySQL 读回。浏览器显示已完成的报告、固定 SHA 的证据链接和待办已保存状态。

人工核对了“小马盯盯”桌面小组件的结论。目标提交的 README 记载该组件展示今日累计时长和前四个应用的图标与时长。下载包内容和实机测试结果保留为待确认。 [目标提交的 README](https://github.com/cbb1255/usagetime/blob/598b5bca5ef446fd2b0e72424190ab95fbf1bec1/README.md) · [基线发布说明](https://github.com/cbb1255/usagetime/releases/tag/v0.1.0-beta.1) · [脱敏证据记录](usagetime-acceptance.json)
