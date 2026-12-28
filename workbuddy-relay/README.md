# WorkBuddy Relay（Python / FastAPI）

这是旧 Spring Boot 中转服务的 Python 重写工程，发布根目录独立于旧 Java 项目，不包含 `pom.xml` 或 Gradle 文件，目标运行环境为 WorkBuddy 云应用（Python + 单 HTTP 端口）。

完整迁移方案与阶段计划见 [WORKBUDDY_REWRITE_PLAN.md](../WORKBUDDY_REWRITE_PLAN.md)。

当前开发进度、已知限制和后续工作包见 [DEVELOPMENT.md](DEVELOPMENT.md)。

WorkBuddy 侧交接开发与测试清单见 [WORKBUDDY_DEV_TEST_CHECKLIST.md](WORKBUDDY_DEV_TEST_CHECKLIST.md)。

## 当前进度

已完成“核心网关垂直切片”：

- FastAPI + Uvicorn 单端口应用，支持 `PORT` 环境变量。
- `/healthz`、`/actuator/health`、`/actuator/info`、`/actuator/prometheus`。
- SQLite/PostgreSQL SQLAlchemy Core 数据层和版本化 migration；检测到旧 Java 数据库且无迁移标记时拒绝直接启动。
- 生产配置守卫：真实上游 Key、管理员、数据库/SQLite 显式许可、匿名回环、归档目标校验。
- 用户注册/登录、BCrypt 密码、`ork_` API Key 签发/吊销、SHA-256 哈希存储。
- 模型默认目录、OpenRouter 每日刷新（导入全部 `:free` 模型）、每日健康判定动态维护可用性（每模型间隔询问 3 次，至少 2 次成功当日可用）。
- 自动路由候选、OpenRouter 非流式聊天、原生 SSE 流式聊天、首包前失败切换。
- 429 冷却、403 区域限制切换、4xx 不重试、超时/5xx 切换、切换审计。
- `x_relay`、按 API Key 日额度和模型用量记账。
- 会话创建/列表/查询、服务端历史合并、模型溯源落库。
- 出口 IP/全局/API Key 限流；默认不信任 `X-Forwarded-For`。
- 共享上游并发闸门：基于 `relay_locks` 的跨实例槽位租约、心跳续期与队列满 503，断流/异常自动释放。
- 管理审计：模型启停/优先级/刷新、API Key 创建/吊销、归档恢复/清理统一写 `management_audit`，提供管理员分页筛选接口。
- 会话归档：透明读取归档会话、续聊自动恢复、后台过期清理与批量归档、归档统计/恢复/清理管理 API。
- 模型清单获取：内置每日探测默认关闭（`RELAY_DAILY_MODEL_CHECK_ENABLED=false`）；改由「OpenRouter 模型猎手」定时任务每日本地 08:00（OpenRouter 免费额度 00:00 UTC 重置后）运行 `scripts/daily_free_model_inject.py`，实测全部 `:free` 模型 3 次并按性能/稳定性分 S/A/B/C/D 梯队，通过 `POST /v1/admin/models/import` 运行中替换清单（不重启应用）；调度按梯队与梯队内优先级顺序调用，健康分降 0 或限流时自动回落下一梯队。
- 后台任务：内置每日模型检查（默认关闭，可重新开启；会话维护、告警/治理调度通过数据库租约互斥）。
- 真实上游兼容：429 优先采用响应 `Retry-After`，再回退配置退避时间。
- WP-2～WP-7 已落地：协议兼容层（Responses/Legacy/Azure/Anthropic/Gemini/Ollama）、多级策略与七条调度规则、治理报表/清理/趋势/导出/快照与 S3 归档、流量画像（日/维度/小时 + token/成本/延迟直方图）与调度 `traffic_performance` 实时评分、容量日报/预测/小时模型（LOO 残差区间校准）、阈值校准报告、CANARY/OBSERVATION 实验与计划（守卫回滚、漂移检测、对比与 HTML 复盘、定时评估）、旧 Java SQLite/PostgreSQL 只读导出与 ETL 导入比对、真实冒烟脚本与切换/回滚自动化演练及操作手册。

后续可选收尾：拿到旧 Java 生产库后在目标环境按手册执行真实切换/回切演练，以及真实 S3 目标 verify。

## 本地启动

Windows PowerShell：

```powershell
cd workbuddy-relay
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements-dev.txt
Copy-Item .env.example .env
# 编辑 .env：填入 OPENROUTER_API_KEY、RELAY_ADMIN_USERNAME、DATA_DIR 或 DATABASE_URL
.\.venv\Scripts\python.exe -m app
```

Linux/macOS：

```bash
cd workbuddy-relay
python3 -m venv .venv
. .venv/bin/activate
python -m pip install -r requirements-dev.txt
cp .env.example .env
# 编辑 .env
python -m app
```

默认监听 `0.0.0.0:8080`，需要保持单实例 SQLite 时使用 `DATA_DIR` 持久化目录；多实例或 WorkBuddy 无持久磁盘时必须配置 `DATABASE_URL`（PostgreSQL 自动使用 `psycopg`，需额外执行 `python -m pip install -r requirements-postgres.txt`，该驱动不包含在默认发布依赖中）。

## WorkBuddy 发布参数

- 项目根目录：`workbuddy-relay/`
- 安装命令：`python -m pip install --no-cache-dir -r requirements.txt`
- 启动命令：`python -m app`
- 健康检查：`/healthz`（WorkBuddy 网关会返回平台探测体 `{"code":200,"msg":"Health Checked","data":"Pod alive"}`；应用自身状态可查 `/actuator/health`）
- 必须注入：`OPENROUTER_API_KEY`、`RELAY_ADMIN_USERNAME`，以及 `DATABASE_URL` 或显式 `RELAY_ALLOW_SQLITE_PRODUCTION=true + 持久 DATA_DIR`
- 生产默认：入口 IP 限流 `20 RPM`、匿名回环关闭、归档 `local`；WorkBuddy 边缘 TLS/转发头需在阶段 0 实测并配置 `TRUST_PROXY`/`TRUSTED_PROXY_CIDRS`。
- **WorkBuddy 平台网关注意**：网关会向内网注入自身的 `Authorization: Bearer ...` 头并覆盖客户端原值；调用 `/v1/**` 时请通过 `x-relay-api-key`（或 `x-api-key` / `api-key` / `x-goog-api-key` / 查询参数 `key`）传入转发密钥，兼容头优先级高于 `Authorization`。本地/其他平台仍可直接使用 `Authorization: Bearer ork_...`。
- 2026-12-21 平台探测与测试结果见 [WORKBUDDY_TEST_REPORT_2026-12-21.md](WORKBUDDY_TEST_REPORT_2026-12-21.md)。

## WorkBuddy 客户端自定义模型（多设备）

平台分享域名要求每个请求带 `sharecode`，否则边缘直接返回 403「链接不完整」；客户端自定义模型 URL 必须同时包含中转 Key 与 `sharecode`（`.../v1?key=<Key>&sharecode=<分享码>`）。使用 `scripts/configure_client_model.py` 一键写入并自动备份 `models.json`（不打印密钥/分享码）：

```bash
# 本机或具备 relay-infra/monitor（share.txt + workbuddy_client_creds.json）的设备
python scripts/configure_client_model.py --monitor-dir D:/WeiXiaoChengXv/relay-infra/monitor

# 其他设备：先把脚本带到本机，再通过环境变量或交互输入提供分享链接与 Key
# Windows PowerShell: $env:RELAY_WORKBUDDY_SHARE_LINK="https://.../?sharecode=..."
#                    $env:RELAY_WORKBUDDY_CLIENT_KEY="ork_..."
# 省略 Key 环境变量时脚本用不回显方式询问
python scripts/configure_client_model.py
```

- 可加 `--models-file <path>` 指定 `models.json`（默认 `~/.workbuddy/models.json`），`--dry-run` 仅预览脱敏结果；
- 已有「中转 · Auto」或中转地址模型会被更新，否则自动新增完整条目；原文件备份到同目录 `backups/models.json.bak-时间戳`；
- 写入后必须**完全退出 WorkBuddy（含托盘）**再重新打开；若某设备仍报 403，检查其 URL 是否同时带 `key` 与 `sharecode`。

分享与外部使用：

- 分享给他人必须发送完整分享链接（`https://<应用域名>/?sharecode=<分享码>`），不要只发域名；否则平台边缘直接返回 403「链接不完整」。
- 浏览器打开完整链接后根路径首页已内置操作说明：如何注册获取 API Key、curl 调用示例（均带 `?sharecode=<分享码>`）、WorkBuddy 自定义模型 URL（`/v1?key=<Key>&sharecode=<分享码>`）、本配置脚本用法；页面只显示占位符，不含任何真实 Key/分享码。
- curl、SDK、脚本等非浏览器调用每次都要在接口 URL 带 `?sharecode=<分享码>`（浏览器可通过分享链接获得的平台 Cookie，命令行不行）；Key 用 `x-relay-api-key` 头或 `?key=`。

## 已实现入口

- `GET /`（根路径友好导航首页：服务状态、Swagger/OpenAPI、鉴权说明、分享/接入须知、注册取 Key 示例、带 `sharecode` 的 curl 与 WorkBuddy 自定义模型 URL 说明、常用端点，CSP `default-src 'none'`）
- `GET /healthz`
- `GET /actuator/health|info|prometheus`
- `POST /v1/auth/register|login|password`
- `POST/GET/DELETE /v1/auth/keys`
- `GET /v1/models`、`GET /v1/models/status`、`POST /v1/models/refresh`
- `POST /v1/chat/completions`（非流式/SSE）
- `POST/GET /v1/sessions`、`GET /v1/sessions/{id}`
- `GET /v1/switches`
- `GET /v1/admin/models`、enable/disable/priority、`POST /v1/admin/models/import`（运行中导入梯队化免费模型清单，不重启应用）
- `GET /v1/admin/audit`
- `GET /v1/admin/sessions/archived`、`/stats`、`/{id}`、`/{id}/restore`、`/cleanup`
- `GET /v1/admin/alerts`
- `POST /v1/admin/operations/events`、`GET /v1/admin/operations/events/summary`、`GET /v1/admin/operations/metrics`、`GET /v1/admin/failures`（最近聊天/流式失败错误码与摘要）
- `GET /v1/admin/backup/sqlite`（管理员在线备份下载）
- WP-3 策略与调度（管理员）：
  - `GET /v1/admin/policies`、`GET /v1/admin/policies/effective/{apiKeyId}`、`GET|PUT|DELETE /v1/admin/policies/{scopeType}/{scopeId}`（DEFAULT→TENANT→USER→API_KEY 继承，TTL `RELAY_POLICY_CACHE_SECONDS`）
  - `GET /v1/admin/scheduling/rules`、`GET|PUT|DELETE /v1/admin/scheduling/rules/{name}`（七条内置规则、基础/灰度权重与 `canaryPercent` 稳定分桶）
  - `GET /v1/admin/scheduling/explain`（`pool`/`apiKeyId`/`tokenEstimate`/`requestedPriority`/`requestedWeight`/`tools`/`streaming`/`maxOutputTokens`，返回 `selectedModel`、`canaryBucket` 与各候选规则级评分）
  - `GET /v1/admin/keys`（`userId`/`page`/`size` 分页）、`GET /v1/admin/keys/{keyId}`、`POST /v1/admin/keys/{keyId}/revoke|enable`、`PUT /v1/admin/keys/{keyId}/expiry`（`expiresAt` 可空，支持 epoch ms 或 ISO-8601）、`PUT /v1/admin/keys/{keyId}/rate-limit`（0..100000）；审计 `api_key.revoke/enable/expiry.update/rate_limit.update`
  - `GET /v1/admin/quotas/{apiKeyId}`、`PUT /v1/admin/quotas/{apiKeyId}`（`dailyTokenLimit`/`requestWindowLimit`/`resetToday`，写 API_KEY 级策略并清理当日用量；审计 `quota.adjust` / `quota.adjust.reset`）
  - `PUT /v1/admin/users/{userId}/tenant`（校验 tenantId 格式并更新用户租户；审计 `user.tenant.update`）
  - 说明：`RELAY_POLICY_DEFAULT_SCHEDULING_PRIORITY` 默认 99（旧 Java 默认 0，Python 版保留多模型故障切换）；额度与请求窗口按有效策略执行
- 兼容协议（WP-2，鉴权与 `/v1/**` 共用凭据头/查询参数；流式为首版合成——先完整读取上游响应再合成目标协议事件，首字延迟≈完整响应时长）：
  - `POST /v1/responses`、`POST /v1/completions`
  - `POST /openai/deployments/{deployment}/chat/completions`、`/completions`、`/responses`（Azure 别名，deployment 可作模型名）
  - `POST /v1/messages`（Anthropic Messages，`x-api-key`/Bearer，`previous_response_id` 会话见 Responses）
  - `GET /v1beta/models`、`POST /v1beta/models/{model}:generateContent`、`POST /v1beta/models/{model}:streamGenerateContent`（`?alt=sse`，`x-goog-api-key`/`?key=`/Bearer）
  - `GET /api/tags|version|ps`、`POST /api/show|chat|generate`（Ollama NDJSON，匿名回环仅 `RELAY_COMPAT_ANONYMOUS_LOOPBACK=true` 时允许）
- WP-4 数据治理（管理员）：`GET /v1/admin/governance/report`、`POST /cleanup?dryRun=`、`GET /trends`、`GET /export`；`/snapshots` 创建/列表/详情/diff/visualize/download/archive 与 `/archive-objects` verify/restore-verify/verify-batch/stats/lifecycle-policy（详见测试报告 §17，趋势已接入容量预测、快照已写入小时容量）。
- WP-4 治理定时任务（随服务启动，`relay_locks` 租约互斥，配置见 `.env.example`）：
  - 清理：`RELAY_GOVERNANCE_ENABLED`、`RELAY_GOVERNANCE_INITIAL_DELAY_SECONDS`（默认 120）、`RELAY_GOVERNANCE_CLEANUP_INTERVAL_SECONDS`（默认 86400），失败写运维事件 `gov_cleanup_schedule_failed`。
  - 快照：`RELAY_GOVERNANCE_SNAPSHOT_ENABLED/INTERVAL_SECONDS/INITIAL_DELAY_SECONDS`（默认 300s 首跑 + 86400s），生成 `SCHEDULED` 快照并审计 `governance.snapshot.auto_create`，归档失败/创建失败写 `gov_snapshot_archive_failed`（degraded）/`gov_snapshot_create_failed`（failed）。
  - 归档对象校验：`RELAY_GOVERNANCE_VERIFICATION_ENABLED/INTERVAL_SECONDS/INITIAL_DELAY_SECONDS`、`RELAY_GOVERNANCE_VERIFICATION_BATCH_SIZE`（默认 20，优先未校验后再按最久未校验排序）、`RELAY_GOVERNANCE_RESTORE_VERIFICATION_ENABLED`；写审计 `governance.archive_objects.verify_batch`，失败/恢复校验不完整写 `gov_archive_verify_failed`（degraded）或 `gov_archive_verify_job_failed`（failed）。
- 真实 S3/S3 兼容目标验证脚本：
  ```bash
  python scripts/verify_s3_archive.py --endpoint <S3 endpoint> --region <region> --bucket <bucket> --prefix governance/snapshots \
    --access-key <key> --secret-key <secret> [--session-token <token>] [--storage-dir <本机S3数据根目录>] [--output report.json]
  ```
  以 production + `RELAY_GOVERNANCE_ARCHIVE_MODE=s3` 启动临时实例，验证快照 PUT 归档、归档对象注册、verify / restore-verify、下载哈希、批量 verify-batch、stats、lifecycle-policy；提供 `--storage-dir` 时额外验证篡改（CORRUPTED）→恢复（VERIFIED）→删除（MISSING）→恢复（VERIFIED）。已用真实 S3 兼容服务端 rclone `serve s3`（强制 AWS SigV4 鉴权）实测 15 项检查全过；云厂商桶仍可用同一脚本直接复测。
- WP-5 容量与校准（管理员）：
  - `GET /v1/admin/capacity/report?days=`（模型容量画像、并发/上下文/流量权重建议）
  - `GET /v1/admin/capacity/forecast?days=&horizonDays=`（日预测、增长率、并发风险、维度拆分）
  - `GET /v1/admin/capacity/hourly?days=&horizonHours=`（小时序列、24 时分画像、LOO 残差 95% 区间校准、P50/P90/P95/P99、token/成本预测）
  - `GET /v1/admin/calibration/report?days=`（10 项阈值/参数校准建议 + 告警/失败事件/治理告警）
  - `GET|POST /v1/admin/calibration/experiments`、`GET|POST /{id}/evaluate|stop|promote*`（CANARY/OBSERVATION 状态机、守卫回滚、规则漂移检测；`GET /compare`、`/compare/visualize`、`/{id}/visualize`）
  - `GET|POST /v1/admin/calibration/plans`、`GET|PUT|DELETE /plans/{id}`、`POST /plans/{id}/cancel|run`（定时计划由后台租约任务评估/启动）
- WP-6 旧数据迁移（离线脚本，不新增在线 API）：
  - `python scripts/legacy_export.py --source <旧 relay.db 或 postgresql://...> --output <导出目录>`：SQLite 以 `mode=ro` 只读打开，PostgreSQL 使用只读事务；输出 `manifest.json`（源类型已脱敏、各表行数/列/fileSha256/rawSha256/normalizedSha256）与 `data/<table>.jsonl`。
  - `python scripts/legacy_etl.py --input <导出目录> --target <新库路径或 postgresql://...> [--dry-run] [--replace-existing] [--check-login USER:PASSWORD] [--check-api-key RAWKEY] [--snapshot-files-source 旧目录 --snapshot-files-target 新目录] [--report report.json]`：自动迁移目标空库 schema（0001→0007）、保留用户/Key 哈希/会话/额度/审计/实验等原 ID 与值、旧 LocalDateTime/LocalDate 按 `Asia/Shanghai` 转为 epoch ms 与 `YYYY-MM-DD`；拒绝覆盖非空目标（除非显式 `--replace-existing`）；报告含逐表行数与规范化哈希、登录 BCrypt 校验、API Key 鉴权校验、归档会话可读与可恢复性、审计/切换分页样本、当日额度、本地归档文件复制校验；不输出密码/明文 Key；PostgreSQL 目标导入后自动同步 serial 序列。
- WP-7 真实冒烟与切换/回滚：
  - `RELAY_SMOKE_API_KEY=<管理员 Key> python scripts/smoke_test.py --share-url <分享链接或 --base-url http://...> [--backup-out backup.db] --output smoke.json`：健康/版本/未认证 401/模型列表与刷新/非流式正文与 `x_relay`/SSE 增量与 `[DONE]`/会话续接/在线 SQLite 备份完整性/Prometheus 指标。
  - `python scripts/cutover_drill.py --output <目录> --requests 12 --interval-ms 30 [--java-jar <旧 Java jar> --java-bin <java.exe>]`：隔离目录演练旧库 ETL→生产模式新实例→403/429 切换到备用模型→非流式/SSE/续接/归档恢复/备份/快照→观察窗口延迟/RSS/PID/锁→停服备份新版增量→校验旧库未变并可从副本恢复；提供 `--java-jar` 时驱动真实旧 Java 服务并验证用旧库备份副本重启旧服务回切。
  - 操作手册见 [docs/CUTOVER_ROLLBACK_RUNBOOK.md](docs/CUTOVER_ROLLBACK_RUNBOOK.md)（切换前检查、切换步骤、回滚触发与步骤、演练与记录）。

## 测试与检查

```powershell
.\.venv\Scripts\python.exe -m pytest -q
.\.venv\Scripts\python.exe -m ruff check app tests
.\.venv\Scripts\python.exe -m compileall -q app
```

当前 124 项测试通过（配置本机 PostgreSQL `TEST_DATABASE_URL` 与旧 Java 演练环境变量 `RELAY_LEGACY_JAR`/`RELAY_JAVA_BIN` 时；仅配 PG 时 123 passed + 1 skipped，无 PG 无 Java 环境时 118 passed + 6 skipped），覆盖生产配置与启动失败矩阵、运行模式环境变量别名（`RELAY_RUNTIME_MODE`/`RUNTIME_MODE`）、数据库迁移冲突与 0001→0007 升级、修改密码与审计、管理员 SQLite 在线备份下载、应用内告警评估（滑动窗口/最小样本/阈值/恢复）、运维事件校验与汇总、运营日指标缓冲落库与聊天记账、Responses/Legacy/Azure/Anthropic/Gemini/Ollama 兼容入口与协议错误包装（含 `previous_response_id` 会话续接与 Ollama 回环匿名）、多级策略继承与审计、七条调度规则灰度权重与解释接口、策略额度/请求窗口/优先级在运行时的生效、管理员 Key 分页/详情/吊销/启用/过期/限流与审计、管理员配额快照/调整/重置当日与审计、用户租户分配与审计、治理报表/趋势/导出/分批清理与租约、治理定时清理/调度快照/归档对象批量校验（租约互斥、自动审计、失败/降级运维事件、应用 lifespan 接入）、快照差异/HTML 可视化/下载、本地与 S3(模拟) 归档的 SHA-256 校验/恢复验证/生命周期/审计、流量记录（日/维度/小时/token/成本/延迟分桶）与调度 `traffic_performance` 实时评分、容量日报/预测/小时模型与残差区间校准、阈值校准报告、CANARY/OBSERVATION 实验（守卫回滚/规则漂移/采纳）、定时计划启动与对比/复盘 HTML 转义、旧库只读导出/ETL 导入（SQLite 与 PostgreSQL 源/目标、缺失旧表跳过、时区转换、哈希核对、登录/Key/归档恢复/分页/当日额度检查、归档文件复制校验、非空目标保护与幂等重导）、切换/回滚自动化演练（合成旧库与真实旧 Java 服务两种模式，生产模式 + 模拟上游 + 403/429 切换 + SSE/续接/归档恢复/备份/观察窗/旧库只读未污染/回滚重启旧服务校验）、鉴权/角色/Key 哈希与吊销、凭证头优先级、模型刷新导入全部 `:free` 模型与每日健康判定动态可用性（00:00 调度、每模型间隔 3 次探测、>=2 次成功当日可用、刷新保留动态状态）、显式/未知模型策略、能力过滤、非流式与流式失败切换（429/403/4xx/5xx/超时/流中断）、额度与会话隔离、流式无 usage 时的额度收尾分片、切换审计权限、IP 转发头左右链解析、OpenRouter 客户端解析、共享租约/槽位互斥与心跳、管理审计脱敏、会话归档/恢复/清理边界、会话快照压缩（隐式会话 4 条/16KB、显式会话 40 条/256KB、conversation_id/prompt_cache_key 复用会话且按用户隔离）、每日模型检查（00:00 调度、3 次间隔探测、多数判定、租约互斥；目录刷新失败保留现有模型；全探测失败保留上一轮可用名单并按 30 分钟单次探测恢复）、模型输出退化重复检测（严格周期 + 变体复读；非流式自动切换下一候选，流式中止并标记健康分 0）、流式总时长上限（RELAY_STREAM_TIMEOUT_MS）、视觉空回复自动切换/中止、失败详情落库（data_dir/chat_failures.jsonl 与 GET /v1/admin/failures）、上游 400 错误细节保留与 Provider 错误自动切换、上下文富余不再重罚（避免长上下文工具请求路由到弱模型）、模型优先级分层（flint/glm=0、nemotron=20、其它=50、liquid=99，兼容 Windows 工具链）、客户端多设备 `models.json` 配置脚本（sharecode+key URL、自动备份、密钥不落日志）、Retry-After 解析、Prometheus 指标族、`/actuator/info` 运行时信息、日志敏感信息脱敏、SQLite 在线备份/恢复 CLI 与真实 PostgreSQL 并发迁移/租约/额度/限流原子性/ETL 序列同步。

SQLite 容量相关：默认 `RELAY_SQLITE_SYNCHRONOUS=FULL`；高并发场景可设为 `NORMAL`（WAL 模式下实测吞吐约提升 2.8 倍，极端断电可能丢失最后事务）。备份恢复脚本：`python scripts/backup_sqlite.py --source data/relay.db --output-dir backups`，恢复前须停止服务并追加 `--yes`：`python scripts/restore_sqlite.py --backup <file> --target data/relay.db --yes`。

