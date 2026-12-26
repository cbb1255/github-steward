# GitHub 项目管家

登记公开 GitHub 仓库，选择两个发布版本或比较发布与默认分支。核对变更证据、工作流状态和风险，生成发布说明与 PR 描述草稿，再把选中的建议保存为个人待办。

## 本机运行

需要 JDK 21 和 MySQL 8.0。项目使用 Spring Boot 3.5.16、Spring AI 1.1.8 和 Maven Wrapper。先在本机 MySQL 准备一个空库，并使用只在这个库内有权限的应用账号。以下 SQL 由 MySQL 管理员在 MySQL 客户端执行，账号密码换成本机密码。

~~~sql
CREATE DATABASE github_steward CHARACTER SET utf8mb4;
CREATE USER 'github_steward'@'127.0.0.1' IDENTIFIED BY '填写本机密码';
GRANT ALL PRIVILEGES ON github_steward.* TO 'github_steward'@'127.0.0.1';
~~~

在项目根目录打开 PowerShell。

~~~powershell
$env:SPRING_DATASOURCE_URL = 'jdbc:mysql://127.0.0.1:3306/github_steward?connectionTimeZone=UTC'
$env:SPRING_DATASOURCE_USERNAME = 'github_steward'
$secure = Read-Host '输入应用账号的 MySQL 密码' -AsSecureString
$env:SPRING_DATASOURCE_PASSWORD = [System.Net.NetworkCredential]::new('', $secure).Password
.\mvnw.cmd spring-boot:run
~~~

打开 [本机页面](http://127.0.0.1:8080/)，首次使用请注册。默认开启多人模式，各账号的仓库、报告、待办和订阅独立保存。用户名为 3 至 48 个文字、数字、点、短横线或下划线，密码长度为 10 至 128 个字符。登录会话有效期为 12 小时，可以主动退出。

**从 V1 升级前请备份数据库。** Flyway 在启动时自动迁移数据表，原有记录留在单机工作区，不自动分配给新账号。若需临时访问旧记录，在仅限本机的环境设置 `$env:STEWARD_MULTI_USER = 'false'` 并重启。移除此变量后重启即可恢复多人模式。旧数据迁移到具体账号需另行安排。

服务默认只监听 127.0.0.1，用户账号与 GitHub 账号相互独立。公开部署前应配置 HTTPS、访问限流和注册控制。管理员可设置 `GITHUB_READ_TOKEN` 用于提高公开 API 读取配额，建议仅赋予公开仓库只读权限。无令牌时仍支持匿名读取。

## 使用流程

1. 登记公开仓库并选择基线、目标。自动基线按生成时的发布列表确定。确认生成后可切换仓库或刷新页面，再回到同一仓库查看结果。
2. 检查实际提交 SHA、覆盖范围、证据原文和待确认项。修改了分析配置或需要读取最新工作流时，勾选「忽略已有报告，重新分析」。
3. 可选择保存建议、完成、撤销或归档待办。草稿仅在页面生成。将待办转为公开 Issue 前须核对仓库、标题和正文，再确认发布。也可前往 GitHub 手动创建后关联编号。
4. 定时检查默认关闭。按仓库勾选后，服务每小时读取默认分支并提示待确认的更新，用户点击生成时才执行分析。可通过 `STEWARD_WATCH_INTERVAL` 设置周期，例如 `PT2H`。

详见[账号、任务与协作](docs/application.md)及[证据与发布判断](docs/evidence.md)。

## 启用百炼模型

在同一个 PowerShell 中设置 AI profile。以下是兼容 OpenAI 的模型配置，模型名和端点按已有订阅填写。示例中的 Base URL 截至 /compatible-mode，Spring AI 会追加 /v1/chat/completions。

~~~powershell
$env:SPRING_PROFILES_ACTIVE = 'ai'
$env:SPRING_AI_OPENAI_BASE_URL = 'https://maas.qianwenaiapi.com/compatible-mode'
$env:SPRING_AI_OPENAI_CHAT_OPTIONS_MODEL = 'deepseek-v4-flash-0731'
$env:STEWARD_AI_ENABLE_THINKING = 'false'
$secure = Read-Host '输入该端点的百炼 API Key' -AsSecureString
$env:SPRING_AI_OPENAI_API_KEY = [System.Net.NetworkCredential]::new('', $secure).Password
.\mvnw.cmd spring-boot:run
~~~

启用后，模型会收到本次公开仓库的提交标题、文件变更样本、证据和按需补读的原文。服务端核对来源类型与原文，引文无法支撑的推断会进入待确认项。模型失败、超时或关闭时保留 GitHub 事实。无差异时直接给出比较结果并跳过模型。

## 验证

~~~powershell
.\mvnw.cmd clean verify
~~~

默认测试使用内存数据库、模拟 GitHub 响应和本地模型 HTTP 测试服务，不需要网络凭据。另用一个空的 MySQL 测试库跑数据库迁移、重启后的读取和并发待办保存。

~~~powershell
$env:STEWARD_IT_JDBC_URL = 'jdbc:mysql://127.0.0.1:3306/github_steward_it?connectionTimeZone=UTC'
$env:STEWARD_IT_DB_USER = 'github_steward_it'
$secure = Read-Host '输入测试库账号的密码' -AsSecureString
$env:STEWARD_IT_DB_PASSWORD = [System.Net.NetworkCredential]::new('', $secure).Password
.\mvnw.cmd -Pmysql-it verify
~~~

浏览器测试使用 Node.js 24、Playwright 和隔离的 Chromium，页面请求由合成数据应答。可在空的临时依赖目录安装 Playwright 后将 `NODE_PATH` 指向该目录的 `node_modules`。已安装兼容浏览器时也可设置 `STEWARD_CHROMIUM` 指向其可执行文件。

~~~powershell
node --test src/test/browser/app.test.cjs
~~~

在线演示可登记 cbb1255/usagetime，选择自动基线并生成报告。记录基线和目标 SHA，沿证据链接核对结论，再选择一条建议保存。重启应用后可打开同一份历史报告查看已保存待办。

旧版本的本地构建、浏览器验收与真实模型核对结果见 [V1 验收记录](docs/verification.md)。本分支的回归范围见[测试说明](docs/application.md#回归检查)。

比较有分页上限。到达上限或 GitHub 只返回部分提交、文件时，查看报告的覆盖状态。匿名 API 达到 GitHub 限速时，页面会保留上游错误状态。
