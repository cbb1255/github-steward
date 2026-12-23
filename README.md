# GitHub 项目管家 V1

给本机的公开 GitHub 仓库做发布检查。添加仓库后，选择一个发布作为基线，核对默认分支的变更和证据，再把选中的建议保存为本地待办。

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

打开 [本机页面](http://127.0.0.1:8080/)。Flyway 在首次启动时创建仓库、报告和待办表。GitHub API 采用匿名公开读取，模型关闭时生成「仅事实摘要」。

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

每次分析最多补查 4 次，工具可读取本次目标 SHA 的 README 和已选基线的发布说明。服务端核对输出格式和证据编号，模型失败或超时后保留 GitHub 事实。报告中的安装包内容和运行测试结果需要实机确认。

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

在线演示可登记 cbb1255/usagetime，选择自动基线并生成报告。记录基线和目标 SHA，沿证据链接核对结论，再选择一条建议保存。重启应用后可打开同一份历史报告查看已保存待办。

本地构建、浏览器验收与真实模型的核对结果见 [V1 验收记录](docs/verification.md)。

比较有分页上限。到达上限或 GitHub 只返回部分提交、文件时，查看报告的覆盖状态。匿名 API 达到 GitHub 限速时，页面会保留上游错误状态。
