# AGENTS.md - OpenRouter 中转项目记忆

## 当前有效实现（2026-12-21 收尾）
- **新版本为 Python/FastAPI，发布根目录 `workbuddy-relay/`**；旧 Spring Boot 代码（`src/`、`pom.xml`、`ops/`）仅保留作行为基准与回滚参考，不再作为主要开发目标。
- 新版本已完成 WP-0～WP-7：核心网关、协议兼容层、策略与调度、治理/快照/定时调度、流量/容量/校准、旧数据 ETL、真实冒烟与切换/回滚演练（含真实旧 Java 服务演练）。
- 关键文档：`workbuddy-relay/README.md`、`DEVELOPMENT.md`、`WORKBUDDY_TEST_REPORT_2026-12-21.md`（§22–§25 收尾）、`docs/CUTOVER_ROLLBACK_RUNBOOK.md`、`../WORKBUDDY_REWRITE_PLAN.md`。
- 运行环境：Python 虚拟环境 `workbuddy-relay/.venv/Scripts/python.exe`；本机 PG `127.0.0.1:55432`（`relay-infra/relay-pg.env`）；旧 Java 构建工具 `relay-infra/tools/jdk-17.0.2`、`apache-maven-3.9.11`，产物 `target/openrouter-relay-1.0.0.jar`。
- 线上应用：WorkBuddy `OpenRouter 中转`（`wbapp_cFEbCOxmm5O7ArGVz2Vbdv`），`https://openrouter-relay-54907.app.workbuddy.host/`；平台域名下鉴权用 `x-relay-api-key` 或查询参数 `?key=`，且所有 API 请求必须带 `?sharecode=`；根路径首页已含分享/注册 Key/curl/WorkBuddy 自定义模型 URL 与配置脚本说明。
- 测试基线：配 `TEST_DATABASE_URL` + `RELAY_LEGACY_JAR`/`RELAY_JAVA_BIN` → **113 passed**；仅 PG 112 passed + 1 skipped；无 PG 无 Java 108 passed + 5 skipped；ruff/compileall 通过。
- 客户端接入：多设备运行 `workbuddy-relay/scripts/configure_client_model.py` 写入 `models.json`（URL 含 `key`+`sharecode`、自动备份、不打印密钥）；每日免费模型 00:00 刷新并每模型间隔 3 次探测按 ≥2/3 判定当日可用。
- 备份：`relay-infra/backups/pull_online_backup.py` 每天 00:00（WorkBuddy 定时任务）拉线上 SQLite 备份到本机，保留 30 份；Windows 计划任务 `WorkBuddyRelayDailyBackup` 00:05 以 `--skip-if-today` 做双保险。
- 尚未完成/外部条件：云厂商真实 S3 桶验证（已有 `scripts/verify_s3_archive.py` 和 rclone 实测）、真实旧 Java 生产库切流（rclone/本机演练已完成）；平台侧 WB-04/06/08/09 限制见测试报告。
- **新版本开发约定**：见 `workbuddy-relay/DEVELOPMENT.md` 与 `WORKBUDDY_TEST_REPORT_2026-12-21.md`；迁移/变更需同步更新测试、README、DEVELOPMENT、测试报告章节并重新发布验证。

以下为旧 Spring Boot 版本历史说明：

## 项目目标
基于 Spring Boot 3.2，构建 OpenRouter 免费模型 API 中转服务，统一入口、自动路由、额度调度、无缝切换、会话管理、每日模型刷新与健康探测。

## 构建与运行环境
- 项目要求 Java 17+，但应优先使用 **IntelliJ IDEA 2025.3 捆绑 JDK 21**，无需额外下载 JDK。
- JDK 路径：`D:\Program Files (x86)\idea-2025.3.4.win\jbr\bin\java.exe`
- JAVA_HOME 建议设置为：`D:\Program Files (x86)\idea-2025.3.4.win\jbr`
- 构建命令：`mvnw.cmd clean test` / `mvnw.cmd spring-boot:run`；项目已提供 Maven Wrapper，无需本机预装 Maven。
- 不要为构建下载新的 JDK；优先复用 IntelliJ 捆绑 JDK。

## 架构与已完成进度
- 已完成：MVP 认证、API Key 鉴权、模型注册表、自动路由、按 API Key 额度调度、429/403/超时无缝切换、会话存储、模型状态接口、切换审计、每日模型快照刷新、健康探测、上下文裁剪。
- 已完成：入口限流策略化、按出口 IP 的一分钟滑动窗口限流、自动路由按 `reasoning`/`tools` 能力过滤。
- 已完成：会话归档策略，长期未活跃但未过期会话按批迁入 `archived_sessions`，读取透明兼容，续聊时自动恢复到主表。
- 已完成：跨模型会话续接，按 `session_id` 加载并合并服务端历史，兼容完整历史去重，四类聊天入口统一保存助手正文与实际模型。
- 核心链路：`POST /v1/chat/completions` → `ModelScheduler` → `ModelSwitchOrchestrator` → `ProviderAdapter`。
- 目录职责：`adapter` 上游适配，`api` REST，`auth` 认证，`error` 错误分类，`model` 模型与上下文，`quota` 额度，`refresh` 快照与探针，`scheduler` 调度与切换，`session` 会话，`metrics` 指标。

## 关键约定
- 上游请求失败时，优先切换到同池备用免费模型，避免直接向调用方暴露 429/区域限制。
- 模型能力以 `architecture.input_modalities`、`supported_parameters` 为准，不硬编码模型能力。
- 中文区域不可用模型在每日刷新时直接剔除，不进入启用列表。
- 额度按 API Key 按日记录，响应中通过 `x_relay` 返回 `quota_used` / `quota_limit`。
- 限流策略通过 `RateLimitStrategy` 接入，当前默认按出口 IP 精确计数，避免上游 20 RPM 免费额度触发 429。
