# WorkBuddy Relay 开发进展与后续工作

- 更新日期：2026-12-21
- 分支基线：`master`
- 当前阶段：阶段 0 脚手架完成，阶段 1 核心网关与 WP-1 核心运行能力已落地
- 技术栈：Python 3.11+ / FastAPI / Uvicorn / httpx / SQLAlchemy Core / SQLite / PostgreSQL
- 设计总纲：[WORKBUDDY_REWRITE_PLAN.md](../WORKBUDDY_REWRITE_PLAN.md)
- 运行说明：[README.md](README.md)
- WorkBuddy 交接测试清单：[WORKBUDDY_DEV_TEST_CHECKLIST.md](WORKBUDDY_DEV_TEST_CHECKLIST.md)

---

## 1. 当前结论

Python 重写不再是空骨架：目前已能用 `python -m app` 启动真实 Uvicorn 服务，完成注册、API Key 鉴权、模型刷新、中国区过滤、OpenAI Chat 非流式/SSE 流式、失败切换、额度、会话、切换审计、基础管理模型接口，并补齐共享并发槽位、管理审计、会话归档、健康探测与租约互斥后台任务。

本轮目标不是一次性平铺旧 Java 的 32 个 Controller，而是先建立一条可运行、可测试、可继续扩展的核心垂直链路。当前实现可以用于后续协议适配、管理治理、PostgreSQL 集成测试和 WorkBuddy 现场探测，但**尚未达到旧服务完整功能等价，也尚未部署到 WorkBuddy 云端**。

---

## 2. 已完成工作

### 2.1 应用入口与运行

- `app/__main__.py` 读取 `PORT` 并使用 Uvicorn 启动单端口应用。
- `app/main.py` 提供 `create_app()` 工厂，测试和设备依赖可注入替身上游。
- 结构化 JSON 日志：`app/logging_config.py`。
- 优雅停机时取消并等待刷新、健康探测和会话维护任务，关闭 httpx 连接池和数据库连接。
- 工作目录自动创建 `DATA_DIR`，解决首次启动 SQLite 目录不存在的问题。

### 2.2 配置与生产守卫

`app/config.py` 已实现：

- `OPENROUTER_API_KEY`、`OPENROUTER_BASE_URL`
- `PORT`、`DATA_DIR`、`DATABASE_URL`
- `RELAY_ADMIN_USERNAME`
- IP/全局入口限流、上游超时、429 退避
- 匿名 Ollama 回环、未知模型自动路由
- 本地/S3 归档开关
- 会话、额度、模型刷新周期、归档/清理周期和健康探测周期
- 共享上游槽位与协调租约：`RELAY_UPSTREAM_MAX_CONCURRENCY`、`RELAY_UPSTREAM_QUEUE_WAIT_MS`、`RELAY_COORDINATION_LEASE_MS`、`RELAY_UPSTREAM_SLOT_LEASE_MS`
- 后台任务总开关及刷新/健康探测/会话清理独立开关与初始延迟
- `BUSINESS_TIMEZONE`、代理白名单、日志级别

生产模式会拒绝：

- 缺失/占位 `OPENROUTER_API_KEY`
- 缺失/占位管理员用户名
- 未配置 `DATABASE_URL` 且未显式允许 SQLite 生产使用
- 开启匿名回环
- 归档模式为 `none` 或 S3 配置不完整

### 2.3 数据层与迁移

`app/db.py`、`app/migrations.py` 已实现：

- SQLAlchemy Core 表结构，支持 `sqlite:///` 与 `postgresql+psycopg://`。
- `schema_migrations` 版本记录，当前 migration：`0001_initial`、`0002_wp1_indexes`、`0003_wp1_health_probe_timestamp`。
- PostgreSQL 启动时使用 advisory lock 串行执行 migration。
- SQLite 自动启用 WAL、`busy_timeout=5000` 和外键。
- 检测到旧 Java 表但无 `schema_migrations` 时拒绝启动，避免误写旧数据库。

当前已**定义**的表：

- 已实际读写：`users`、`api_keys`、`models`、`sessions`、`archived_sessions`、`api_key_quotas`、`model_switches`、`management_audit`、`relay_locks`、`relay_rate_limit_events`。
- 已为归档清理、管理审计查询和租约过期清理补充索引。
- 尚未迁移：策略、调度规则、日/小时流量、运维事件、运行指标、治理快照/归档对象、校准实验/计划等表。

存储格式约定：

- 时间列当前统一用 `BIGINT` epoch milliseconds，兼容 SQLite 与 PostgreSQL。
- 业务日期用 `YYYY-MM-DD` 字符串，按 `BUSINESS_TIMEZONE` 计算。
- JSON 字段使用 `TEXT` 保存，API 层负责序列化/反序列化。

### 2.4 认证与 API Key

`app/auth.py`、`app/api/auth.py` 已实现：

- `POST /v1/auth/register`
- `POST /v1/auth/login`
- `POST /v1/auth/keys`
- `GET /v1/auth/keys`
- `DELETE /v1/auth/keys/{key_id}`
- BCrypt 密码哈希，兼容旧 `$2a$` 哈希语义。
- `ork_` + 随机 hex 令牌；数据库只存 SHA-256 哈希和 16 位 prefix。
- API Key 启用/停用、过期判断、最后使用时间、单 Key RPM 字段。
- 首个匹配 `RELAY_ADMIN_USERNAME` 的注册用户获得 `ADMIN` 角色。
- 支持 Bearer、`x-api-key`、`api-key`、`x-goog-api-key`、`x-relay-api-key`、查询参数 `key`。
- `RELAY_COMPAT_ANONYMOUS_LOOPBACK=true` 时的 `/api/**` 本机回环兼容令牌逻辑。

### 2.5 模型目录

`app/models/service.py`、`app/api/models.py` 已实现：

- 默认模型目录（当前包含 2 个中国区可用 GLM 模型）。
- OpenRouter `/models` 刷新与解析：导入全部 `:free` 模型（不再按静态黑名单/白名单丢弃）。
- 动态可用性：`china_available` 表示最近一次健康探测是否可用；探测成功置 True、失败置 False；运行时上游失败只降 `health_score`（保留兜底重试），可用性只由探测切换。
- 刷新时保留已有优先级、启停、健康分、探测时间、限流冷却和动态可用性；新导入模型用引导提示作为初始值（未知厂商默认 False），等待探测决定。
- 每日模型检查 `MaintenanceService.daily_model_check`：应用启动先执行一次（保证新进程/新部署有当日名单），此后每天 `BUSINESS_TIMEZONE` 本地 00:00 执行；先刷新全部 `:free` 模型，再对每个启用模型间隔 `RELAY_DAILY_MODEL_CHECK_INTERVAL_SECONDS`（默认 10 秒）询问 `RELAY_DAILY_MODEL_CHECK_ATTEMPTS`（默认 3）次，成功次数达到多数（2/3）才标记当日可用，否则不可用；结果写回 `china_available`、`health_score`（100/0）、`last_probed_at`。
- 全量探测约 14 模型 × 3 = 42 次/天，远低于 OpenRouter 免费额度（20 RPM / 1000 RPD 档，且每日 00:00 执行基本不与对话冲突）；不再运行 5 分钟周期健康探测循环。
- `GET /v1/models`
- `GET /v1/models/status`
- `POST /v1/models/refresh`
- 管理员模型列表、启停、优先级接口：
  - `GET /v1/admin/models`
  - `POST /v1/admin/models/disable`
  - `POST /v1/admin/models/enable`
  - `PUT /v1/admin/models/priority`

### 2.6 OpenAI Chat 与失败切换

`app/provider/openrouter.py`、`app/relay.py` 已实现：

- `POST /v1/chat/completions` 非流式与 `stream=true` SSE。
- 显式模型校验、自动路由、文本/视觉识别、tools/reasoning 能力过滤。
- 上游 429：优先采用响应 `Retry-After`，否则使用配置退避；冷却 + 单次重试 + 后续切换。
- 上游 403 区域限制：记录切换并尝试同池备用模型。
- 上游 4xx 参数/鉴权错误：不重试、不切换。
- 超时、连接失败、5xx：切换候选。
- 首包前流式失败允许切换；首个有效增量后不再切换。
- 响应 JSON 中返回 `x_relay`：会话、模型池、实际模型、上游模型、切换标记、额度和额度上限。
- SSE 增量透传、`x_relay`、usage 归集和 `[DONE]`。
- `GET /v1/switches` 写入并查询切换审计；普通用户只能看到本人记录。
- OpenRouter 客户端已使用异步连接池，并对超时/连接错误做上游错误封装。

### 2.7 会话、额度与限流

- `app/sessions.py` 已实现会话创建、列表、查询、服务端历史合并、用户隔离和助手消息模型溯源。
- 会话透明读取归档记录、续聊自动恢复到主表、过期清理和批量归档；管理员可分页、查看统计、恢复和 dry-run/实际清理归档会话。
- `POST/GET /v1/sessions`、`GET /v1/sessions/{id}`。
- `app/quota.py` 已实现按 Key、业务日期、模型的额度记录和总用量查询。
- 请求前预估 token 额度检查，完成后按 usage 或正文估算记账。
- `app/rate_limit.py` 已实现全局、出口 IP、API Key 三个滑动窗口维度。
- 默认不信任 `X-Forwarded-For`；只有 `TRUST_PROXY=true` 且来源命中 `TRUSTED_PROXY_CIDRS` 才解析。
- 限流事件落库 `relay_rate_limit_events`，并输出 `relay_rate_limited_total`。

### 2.8 观测与健康

- `GET /healthz` → `{"status":"UP"}`
- `GET /actuator/health`
- `GET /actuator/info`（artifact/name/version）
- `GET /actuator/prometheus`
- 已暴露指标：入口请求、聊天结果、限流、上游尝试、模型切换、当前上游活跃 gauge、并发队列拒绝计数、模型健康探测结果。

### 2.9 并发协调与后台任务

- `app/coordination.py` 基于 `relay_locks` 实现跨实例短租约：过期接管、owner 校验、释放、过期清理与异步心跳续期。
- `UpstreamRequestGate` 使用 `upstream:slot:*` 共享槽位约束所有实例合计上游并发；等待超时返回 503 并记录拒绝指标。
- 非流式、流式首包和完整 SSE 生命周期都持有槽位；正常结束、异常、取消和断流均通过响应级 `finally` 幂等释放槽位及上游连接。
- 模型刷新、每日模型检查、会话维护均先获取独立任务租约，避免多实例重复执行。

### 2.10 管理审计与健康探测

- `app/audit.py` 实现管理审计写入、敏感字段脱敏、条件筛选与分页查询。
- 已接入审计：`model.disable`、`model.enable`、`model.priority.update`、`model.refresh`、`api_key.create`、`api_key.revoke`、`session.archive.restore`、`session.archive.cleanup`。
- 新增 `GET /v1/admin/audit`，仅管理员可访问。
- OpenRouter 客户端探针请求（`ping`、`max_tokens=1`）；每日模型检查串行间隔执行 3 次并记录 `relay_model_health_probes_total`，每模型每天 3 次请求。
---

## 3. 当前验证结果

### 3.1 自动化检查

在 `workbuddy-relay/` 执行：

```powershell
.\.venv\Scripts\python.exe -m ruff check app tests
.\.venv\Scripts\python.exe -m pytest -q
.\.venv\Scripts\python.exe -m compileall -q app
.\.venv\Scripts\python.exe -m pip check
```

结果：

- `ruff check`：通过。
- `pytest`：**84 passed**（含 `TEST_DATABASE_URL` 下的 4 项真实 PostgreSQL 集成测试；未设置时 80 passed + 4 skipped）。新增 `tests/integration/test_acceptance_checklist.py`、`tests/integration/test_postgres.py`、`tests/integration/test_sqlite_backup.py`、`tests/integration/test_wp1_operations_alerts.py`、`tests/integration/test_security_and_backup.py`、`tests/integration/test_wp2_compat_protocols.py`、`tests/integration/test_wp3_policies_scheduling.py`、`tests/integration/test_wp4_governance.py`、`tests/unit/test_logging_config.py` 与启动失败矩阵。
- `compileall`：通过。
- `pip check`：`No broken requirements found.`
- 测试覆盖：生产配置守卫与完整失败矩阵、数据库迁移/旧库保护/0001→0002 升级、鉴权与角色、Key 哈希与吊销、登录错误、模型刷新过滤、显式/未知模型策略、能力过滤、非流式 403/429/5xx/超时切换、400/401/流中段失败处理、全候选失败 503、流式切换、无 usage 流式额度收尾分片、`/v1/models` 标准 OpenAI 信封、`x_relay`、额度递增、会话隔离、切换审计权限、凭证头优先级、伪造转发头与右向左 XFF 链解析、OpenRouter 客户端请求解析、共享租约互斥/过期接管/心跳、上游槽位拒绝与流中断释放、管理审计脱敏、会话归档/恢复/清理边界、健康探测冷却、Prometheus 指标族、`Retry-After` 解析、日志查询 Key/Bearer/Token 脱敏、SQLite 在线备份恢复，以及真实 PostgreSQL 并发迁移、租约接管、共享槽位、额度与限流并发原子性。

### 3.1.2 问题清单第二轮修复（2026-12-21）

- `/v1/models` 改为 OpenAI 标准信封 `{"object":"list","data":[...]}`，OpenAI Python SDK `models.list()` 通过。
- 流式上游无 usage 分片时在 `[DONE]` 前补发携带 `x_relay.quota_used/quota_limit` 的兼容分片，并始终输出 `[DONE]`。
- PostgreSQL 并发额度记账改为原子 UPDATE + 冲突回退插入，修复唯一键冲突与丢更新。
- PostgreSQL 限流按桶加事务级 advisory lock、SQLite 加进程内锁，修复并发超发。
- 访问日志脱敏查询参数 `key`、Bearer 头与 `ork_`/`sk-or-v1-` 令牌，日志不再泄露明文 Key。
- Docker PostgreSQL 16 双实例验证：并发迁移幂等、共享上游并发 ≤2、租约过期接管、槽位无残留。
- 本地压测（SQLite + mock）：10/20/50 并发各 100 请求全部 200；100 条 SSE 流取消一半无泄漏；120 秒 soak 1740 请求全部 200。
- SQLite 在线备份恢复测试通过。详细数据与剩余阻断项见 [WORKBUDDY_TEST_REPORT_2026-12-21.md](WORKBUDDY_TEST_REPORT_2026-12-21.md)。

### 3.1.3 问题清单第三轮修复（2026-12-21）

- 健康探测冷却改按 `models.last_probed_at` 计时（migration `0003_wp1_health_probe_timestamp`），修复启动/刷新后探测被误跳过的问题；平台已开启健康探测并通过 `/actuator/prometheus` 观察到探测指标。
- 部署环境既有 SQLite 数据库原地升级 0003 成功，用户/Key/模型数据保留。
- 端口被独占占用场景验证：进程退出码 3、报地址占用、日志无密钥泄露。
- 新增 `scripts/backup_sqlite.py` 与 `scripts/restore_sqlite.py`（完整性校验、`--yes` 确认、覆盖前自动备份、清理 WAL/SHM），CLI 备份/恢复/登录测试通过。
- 新增 `RELAY_SQLITE_SYNCHRONOUS=FULL|NORMAL`（默认 `FULL`）；50 并发基准 `FULL` 15.1 RPS / P95 3983ms vs `NORMAL` 42.9 RPS / P95 1905ms。
- 平台请求头复核确认无原始 Authorization 透传，`x-relay-api-key` 为平台唯一可用鉴权方式；平台边缘代理 IP 不固定，暂不能启用 `TRUST_PROXY`。

### 3.1.4 问题清单第四轮修复与实测（2026-12-21）

- 中国区可用模型白名单扩充：经本机中国大陆网络实测返回 200 的 `nvidia/nemotron-3.5-lightning:free`、`nvidia/nemotron-3.5-super-vl:free`、`~recursive/flint-latest:free`、`recursive/flint-v1.1:free` 纳入 `CHINA_AVAILABLE_MODEL_IDS/PREFIXES`（仍排除 `google/gemma-*`、降级的 `nvidia/nemotron-3-ultra-*` 等）；平台刷新返回 6 个模型。
- `/actuator/info` 增加 `runtime`（Python 版本/实现、系统、pid、uptimeSeconds、rssMb），平台实测为 Python 3.11.1 CPython / Linux。
- 平台真实上游链路验证通过：真实非流式 200（自动切换到 `nvidia/nemotron-3.5-lightning:free`，`switched=true`、`quota_used=88`）；真实流式 200（`[DONE]`、`x_relay`、额度）；长流实测 66.04 秒、1197 个 SSE 事件、首事件 21.50 秒、6516 字符正文，确认平台不整包缓冲且长连接可保持超过 60 秒。
- 稳定性补充：本地 5 分钟 soak 4456 请求全部 200（14.85 RPS，P95 944ms，槽位锁残留 0，DB 2.25MB）；平台 5 分钟探针 19 次全部 200、同一 PID、RSS 稳定 89.18MB。
- 平台侧限制确认：发布清单与工具参数无环境变量/Secret 或持久化卷配置项，WB-08/WB-09/WB-06 需平台提供对应能力。

### 3.1.5 问题清单第五轮：闲置设备外部资源（2026-12-21 傍晚）

- 在另一台闲置 Windows 设备（仓库外 `D:/WeiXiaoChengXv/relay-infra/`）以免安装便携版方式部署 **PostgreSQL 16.10**（仅回环 `127.0.0.1:55432`，scram-sha-256；`relay_admin` 超级用户仅用于 `TEST_DATABASE_URL`，`relay_app` 为 `relay` 库 owner、无 SUPERUSER/CREATEDB；凭据仅存 `relay-infra/relay-pg.env`）。
- `TEST_DATABASE_URL` 指向该 PG：`pytest -q` → **60 passed**（含 4 项真实 PG 集成测试）；生产模式 + `DATABASE_URL` 指向 PG 启动冒烟通过：health UP、注册/管理接口 200、`schema_migrations` 0001→0003、11 张表，进程重启与 PG 停启后数据保留（迁移幂等）。
- 40 分钟本地长稳 soak（production + SQLite FULL + mock 上游，并发 20、10% SSE）：**93,060 请求全部 200**，38.75 RPS，P50 476ms / P95 868ms / P99 1145ms，进程 RSS 86.89–90.21MB 无增长，结束时 `relay_locks` 槽位残留 0，`relay_upstream_queue_rejected_total`=0；日志无 ERROR。
- 限制：本机无管理员权限、Windows 防火墙默认拦截入站、家宽 NAT 且无账号隧道不可用，PG 仅回环监听，WorkBuddy 云沙箱无法直连；WB-08/WB-06/WB-04 仍需平台能力。详见测试报告 §11。

### 3.1.21 第二十一轮：首页分享/接入说明与文档同步（2026-12-21 晚）

- 首页 `app/api/home.py` 更新：curl 示例补 `?sharecode=<分享码>`；新增「分享与接入须知（必读）」：完整分享链接要求、缺少分享码 403「链接不完整」说明、`/v1/auth/register?sharecode=` 取 Key 示例、WorkBuddy 自定义模型 URL `.../v1?key=<你的Key>&sharecode=<分享码>`、`scripts/configure_client_model.py` 用法、通用 API 客户端要求；仍仅占位符、不展示真实 Key/分享码，CSP 保持 `default-src 'none'`。
- 测试 `test_home_page.py` 更新断言（占位符、注册/客户端说明存在、真实 token 不泄露）；全量 `pytest` **102 passed**（配 PG + Java 演练环境），ruff/compileall 通过。
- 文档同步：`README.md`、仓库根 `README.md`/`AGENTS.md`、测试报告 §29。

### 3.1.20 第二十轮：客户端多设备配置脚本（2026-12-21 晚）

- 背景：平台分享域名无 `sharecode` 直接 403「链接不完整」；此前只手工修了本机 `models.json`，其他设备仍用旧 URL 复现同样错误。
- 新增 `scripts/configure_client_model.py`（仅标准库）：支持 `--monitor-dir` 读取 `share.txt` + `workbuddy_client_creds.json`，或 `--share-link`/环境变量 `RELAY_WORKBUDDY_SHARE_LINK`、`RELAY_WORKBUDDY_CLIENT_KEY`/`--api-key-file`/交互不回显输入 Key；按 id/名称/中转地址匹配已有模型或新增完整 `wb-relay-auto` 条目，URL 写入 `?key=...&sharecode=...`；写前备份到 `backups/models.json.bak-时间戳`，原子替换；输出脱敏 URL，不打印 Key/sharecode；支持 `--dry-run`、`--models-file`。
- 测试：`tests/integration/test_client_config_script.py` 2 项（更新已有条目+备份+脱敏+幂等、从 monitor 目录新增完整条目）；全量 `pytest` **102 passed**（配 PG + Java 演练环境），ruff/compileall 通过。

### 3.1.19 第十九轮：模型可用性动态化（2026-12-21 晚）

- 背景：此前 `CHINA_AVAILABLE_MODEL_IDS/PREFIXES` 静态白名单在刷新时直接丢弃未在名单内的 `:free` 模型，导致上游临时 429/400 的模型永远无法恢复、新可用模型无法加入。
- 改动：刷新改为导入全部 `:free` 模型（移除 `BLOCKED_IDS` 静态过滤）；原静态名单仅作新模型初始引导提示；改为每天本地 00:00（启动先跑一次）执行 `daily_model_check`：刷新目录后每个启用模型间隔 10 秒询问 3 次（`RELAY_DAILY_MODEL_CHECK_*`），≥2 次成功则当日可用（`china_available=true/health_score=100`），否则不可用；状态跨手动刷新保留；原 5 分钟健康探测循环停用（原设计每天约 576–2688 次探测会耗尽 OpenRouter 免费 1000 RPD 额度）。
- 测试：更新刷新/探测用例并新增 `test_daily_model_check_lease_spacing_three_attempts_and_majority`、`test_daily_model_availability_survives_catalog_refresh`、`test_daily_model_check_refreshes_catalog_without_prior_manual_refresh`、`test_seconds_until_next_midnight_is_within_one_day`；全量 `pytest` **100 passed**（配 PG + Java 演练环境），ruff/compileall 通过。

### 3.1.18 第十八轮：根路径友好首页（2026-12-21 晚）

- 新增 `app/api/home.py`：`GET /` 返回中文只读导航首页（服务运行中/版本徽标、快速开始按钮 Swagger/OpenAPI/健康状态、鉴权说明 x-relay-api-key 与 Bearer、聊天 curl 示例、12 个常用端点表格、安全提示），纯内联 CSS 无外部资源，响应头 `CSP default-src 'none'; style-src 'unsafe-inline'; img-src data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'` 与 `X-Content-Type-Options: nosniff`；页面不含任何密钥/分享码。
- 测试 `tests/integration/test_home_page.py` 1 项（200 text/html、CSP、无 Secret、/docs 200、鉴权行为不变）；全量 `pytest` **98 passed**（配 PG + Java 演练环境）。
- 重新发布（`verified=true`）并线上确认：`GET /` 200 text/html 6,985 字节（含 WorkBuddy Relay 与 /docs 链接、CSP 生效），`/docs` 200。
- 说明：此前分享链接根路径因未定义 `/` 路由显示 FastAPI 默认 `{"detail":"Not Found"}`；现已由友好首页取代。

### 3.1.17 第十七轮：真实 S3 兼容目标归档验证（2026-12-21 晚）

- 新增 `scripts/verify_s3_archive.py`：给定 endpoint/region/bucket/prefix/AccessKey/SecretKey（可选 session token、path-style 开关），以 production 模式 + `RELAY_GOVERNANCE_ARCHIVE_MODE=s3` 启动临时 relay 实例，创建两份快照并验证：S3 PUT 归档状态/位置、归档对象注册（target S3、bucket、objectKey 前缀、大小）、verify→VERIFIED（checksum/size）、restore-verify→VERIFIED、快照下载哈希一致、verify-batch 全 VERIFIED、stats byTarget/byVerificationStatus、lifecycle-policy（archiveMode=s3、s3LifecycleEnabled=true）；`--storage-dir` 提供本机 S3 数据根目录时额外做篡改/删除/恢复演练（CORRUPTED→VERIFIED→MISSING→RESTORE VERIFIED）；报告不含 Secret。
- 下载 rclone v1.76.1 Windows 版至 `relay-infra/tools/rclone-v1.76.1-windows-amd64/`，用 `rclone serve s3 --auth-key ... --dir-cache-time 1ms --vfs-cache-mode off` 启动强制 AWS SigV4 鉴权的本地 S3 兼容服务端（匿名探测 403），以此完成真实协议层验证：`relay-infra/s3-local/verify-report.json`，**15 项检查全部通过**（`corrupted` 检出 size_mismatch+checksum_mismatch，删除后 MISSING，恢复后 VERIFIED）。
- 说明：未拿到云厂商桶凭据前，真实外部 S3 目标仍未实测；同一脚本可直接对 AWS S3/R2/MinIO 等 S3 兼容目标复测。rclone `serve s3` 默认 VFS 目录缓存会导致外部修改文件后短暂读到旧 Content-Length，需加 `--dir-cache-time 1ms`（脚本本机演练对文件改动已间隔 1.5s）。
- 仅离线脚本与工具，未改动线上服务；全量测试保持 97 passed；代码提交 `203e53b`。

### 3.1.16 第十六轮：WP-4 治理清理/快照/归档校验定时调度循环（2026-12-21 晚）

- 新增 `app/governance_scheduler.py`（`GovernanceScheduler`），并由 `main.py` lifespan 在 `RELAY_BACKGROUND_TASKS_ENABLED=true` 时启动三条独立循环（首跑延迟与间隔均可配置）：
  - 清理：`run_scheduled_cleanup()` 在 `RELAY_GOVERNANCE_ENABLED` 下以 `relay_locks` 锁定 `data-governance-cleanup`，调用 `GovernanceService._execute_cleanup(False)`；锁占用/禁用返回 None；异常记录运维事件 `gov_cleanup_schedule_failed`（failed）。
  - 快照：`run_scheduled_snapshot()` 在 `RELAY_GOVERNANCE_SNAPSHOT_ENABLED` 下锁定 `governance-report-snapshot`，生成 `triggerType=SCHEDULED` 快照并写审计 `governance.snapshot.auto_create`（details triggerType/datasetCount/totalRows/eligibleRows/archiveStatus/archiveTarget/archiveLocation/payloadHash/payloadSizeBytes）；归档状态 FAILED 记 `gov_snapshot_archive_failed`（degraded），创建异常记 `gov_snapshot_create_failed`（failed）。
  - 归档对象校验：`run_scheduled_archive_verification()` 在 `RELAY_GOVERNANCE_VERIFICATION_ENABLED` 下锁定 `governance-archive-verification`，按 `RELAY_GOVERNANCE_VERIFICATION_BATCH_SIZE` 与 `RELAY_GOVERNANCE_RESTORE_VERIFICATION_ENABLED` 调 `verify_batch`；写审计 `governance.archive_objects.verify_batch`（job/processed/healthy/failed/restoreRequested/restoreHealthy）；失败或恢复校验不完整记 `gov_archive_verify_failed`（degraded），任务异常记 `gov_archive_verify_job_failed`（failed）。
  - 运维事件类型统一 ≤32 字符以符合 `operational_events.event_type` 列限制（原 Java 长名在 SQLite 可用但在 PG 会超长）。
- `GovernanceService` 新增 `scheduled_cleanup()`；`SnapshotArchiveService.verify_batch(limit, restore=None)` 支持按配置控制恢复校验，候选排序改为「未校验优先（按 archivedAt 升序）→ 其余按 last_verified_at 升序」，默认批大小取 `RELAY_GOVERNANCE_VERIFICATION_BATCH_SIZE`。
- 配置新增（`.env.example` 已同步）：`RELAY_GOVERNANCE_ENABLED`（已有）、`RELAY_GOVERNANCE_INITIAL_DELAY_SECONDS=120`、`RELAY_GOVERNANCE_CLEANUP_INTERVAL_SECONDS=86400`、`RELAY_GOVERNANCE_SNAPSHOT_ENABLED/INTERVAL_SECONDS/INITIAL_DELAY_SECONDS`（86400/300）、`RELAY_GOVERNANCE_VERIFICATION_ENABLED/INTERVAL_SECONDS/INITIAL_DELAY_SECONDS`（86400/300）、`RELAY_GOVERNANCE_VERIFICATION_BATCH_SIZE=20`、`RELAY_GOVERNANCE_RESTORE_VERIFICATION_ENABLED=true`。
- 测试 `tests/integration/test_wp4_governance_scheduler.py` 3 项：清理（租约占用跳过、旧审计清理 2 行、禁用跳过、失败事件）、快照（租约占用跳过、SCHEDULED 归档与自动审计、payload 含 capacityForecast/hourlyCapacity、禁用跳过、归档失败 degraded、创建失败 failed、管理员列表可见）；归档校验（批大小 2 分两轮、未校验优先、恢复校验、审计、删除归档文件后 MISSING+降级事件、禁用跳过、任务异常 failed、空批次）；lifespan 启用后台任务后自动执行清理/快照/校验并产生 SCHEDULED 快照与两类审计。
- 全量 `pytest` **97 passed**（配 PG + Java 演练环境）/ 96 passed + 1 skipped（仅 PG）/ 92 passed + 5 skipped（无 PG 无 Java）；ruff、compileall 通过；代码提交 `4570649`。
- 重新发布（PID 5711，`verified=true`）并线上检查：`/actuator/health`、`/v1/admin/governance/report`、`/v1/admin/governance/snapshots` 均 200，服务启动正常；定时任务默认首跑延迟为 120s（清理）/300s（快照）/300s（归档校验），线上实际触发效果由离线 lifespan 集成测试覆盖。

### 3.1.15 第十五轮：WP-3 收尾——管理员 Key、配额与租户路由（2026-12-21 晚）

- 新增 `app/api/admin_access.py`（三组管理员路由，全部 `AdminDep` 鉴权）并注册到 `main.py`：
  - `GET /v1/admin/keys?userId=&page=&size=`：分页（size 1..100，按 created_at desc,id desc），响应 `{page,size,totalElements,totalPages,items[ApiKeySummaryResponse]}`；`GET /v1/admin/keys/{keyId}`；`POST /{keyId}/revoke|enable`；`PUT /{keyId}/expiry`（body 可省略/`expiresAt=null` 清除；支持 epoch ms 或 ISO-8601 字符串按 `BUSINESS_TIMEZONE` 解释）；`PUT /{keyId}/rate-limit`（必填 0..100000，拒绝 bool/空）；不存在返回 404「API Key 不存在」。响应字段 `id/userId/prefix/name/enabled/expired/rateLimitRpm/createdAt/expiresAt/lastUsedAt`（不返回 key_hash/apiKey）。审计：`api_key.revoke`/`api_key.enable`（details userId, enabled）、`api_key.expiry.update`（userId, expiresAt）、`api_key.rate_limit.update`（userId, rateLimitRpm）。
  - `GET /v1/admin/quotas/{apiKeyId}`：先校验 Key 存在（404），返回有效策略 `dailyTokenLimit/requestWindowLimit/schedulingPriorityLimit/schedulingWeight`、当日 `totalUsedTokens/totalRequests` 与按模型排序的 `items[modelId,usedTokens,tokenLimit,requestWindowUsed,requestWindowLimit]`。
  - `PUT /v1/admin/quotas/{apiKeyId}`：`dailyTokenLimit`/`requestWindowLimit`（>=0 整数）经 `PolicyService.update_quota_limits` 写 API_KEY 级策略并失效缓存；`resetToday=true` 删除当日 `api_key_quotas` 行；至少调整一项或 resetToday 否则 400；审计 `quota.adjust` / `quota.adjust.reset`（含 totalUsedTokens/totalRequests）。
  - `PUT /v1/admin/users/{userId}/tenant`：体 `{"tenantId": "..."}` 经 `PolicyService.assign_tenant` 校验（非空 <=128 且匹配 `[A-Za-z0-9._:@-]+`）并更新用户；不存在 404；响应 `{"user_id","tenant_id"}`；审计 `user.tenant.update`（USER, user_id, tenantId）。
- 服务层：`AuthService` 增加 `key_summary`/`list_keys_page`/`find_key`/`set_key_enabled`/`update_key_expiry`/`update_key_rate_limit`；`QuotaService` 增加 `admin_snapshot`/`admin_reset_today`/`admin_quota_adjust`。
- 测试 `tests/integration/test_wp3_admin_access.py` 2 项：Key 管理员分页/过滤/详情/过期（ms、ISO、过去、清除）/限流边界/吊销后鉴权 401 与启用恢复/审计 details/权限 401/403/404；配额快照/调整后策略生效/重置当日/参数校验/审计、租户分配后 TENANT 策略继承/API_KEY 优先级/非法 tenant/缺用户/审计/普通用户 403。
- 全量 `pytest` **94 passed**（配 PG + Java 演练环境）/ 93 passed + 1 skipped（仅 PG）/ 89 passed + 5 skipped（无 PG 无 Java）；ruff、compileall 通过；代码提交 `0f87097`。

### 3.1.14 第十四轮：WP-7 真实冒烟与切换/回滚演练（2026-12-21 晚）

- 新增 `scripts/smoke_test.py`：可复用真实冒烟（`--share-url` 取平台 cookie 或 `--base-url`，Key 默认读环境变量 `RELAY_SMOKE_API_KEY` 不落报告）。覆盖 `/actuator/health`/`/actuator/info` 版本、未认证 401、模型列表与刷新、非流式正文+`x_relay.quota_used`、SSE 增量+`[DONE]`、`session_id` 续聊与历史消息数、`GET /v1/admin/backup/sqlite` 下载+`PRAGMA integrity_check`+迁移版本数（可选保存备份）、Prometheus 关键指标族；输出 JSON 报告与失败码。
- 新增 `scripts/cutover_drill.py`：隔离目录自动切换/回滚演练。生成旧 Java 结构 SQLite 样本库→WP-6 导出/ETL 导入与登录/Key 校验→以 production 模式（独立端口、模拟上游）启动新实例→健康/版本/401/旧口令登录/旧 Key 鉴权/模型刷新→模型优先级设置后 403 region + 429×2 切换到备用模型成功→非流式/SSE/续接/归档会话恢复/在线 SQLite 备份/治理快照→观察窗口混合请求统计延迟、失败、`pid`、`rssMb`、Prometheus、`relay_locks` 残留→优雅停服并保存新版增量备份→校验旧库 SHA-256/行数/完整性未变且副本恢复哈希一致；输出 `<dir>/report.json`，失败返回非零。支持 `--java-jar/--java-bin` 切换为真实旧 Java 服务演练（见下）。
- `app/api/health.py` 的 `_process_rss_mb` 增加 Windows `GetProcessMemoryInfo` 实现（Linux `/proc/self/statm` 保留），使本地 Windows 演练也能记录真实 RSS；`/actuator/info` 返回字段不变。
- 新增 `docs/CUTOVER_ROLLBACK_RUNBOOK.md`：角色记录表、切换前 9 项检查、切换步骤与观察窗口指标/阈值、回滚触发条件、回滚步骤（RTO < 5 分钟、旧库只读保留、新版增量只备份不覆盖旧库）、演练方法与本次记录；手册中明确本机无 JDK 无法真正启动旧 Java 进程，生产切换前需在旧服务环境实际回切一次。
- 测试 `tests/integration/test_wp7_cutover.py` 2 项：合成旧库演练 + 可选真实旧 Java 服务演练（设置 `RELAY_LEGACY_JAR`/`RELAY_JAVA_BIN` 时启用，否则跳过）；全量 `pytest` **92 passed**（配 PG + Java 演练环境）/ 91 passed + 1 skipped（仅 PG）/ 87 passed + 5 skipped（无 PG 无 Java）；ruff、compileall 通过。
- 真实旧 Java 演练模式（`scripts/cutover_drill.py --java-jar <jar> --java-bin <java>`）：实际启动旧 Spring Boot 服务（独立端口 + 模拟上游）→ 注册管理员/刷新/建 Key/非流式/流式生成真实旧库 → 停服一致性备份并注入同结构归档会话 → 真实旧库 WP-6 导出/ETL 导入（20 表 17 行通过）→ production 模式新 Python 服务冒烟（旧口令/旧 Key/403+429 切换/流式/续接/归档恢复/备份/快照/观察窗）→ 停新服务保存增量并校验旧库哈希/行数未变 → 从旧库备份副本重启旧 Java 服务并验证登录/Key/非流式/流式成功（回滚总耗时约 13s）。
- 本机工具（仓库外）：OpenJDK 17.0.2、Maven 3.9.11 位于 `D:/WeiXiaoChengXv/relay-infra/tools/`（另含 settings.xml 与 m2 缓存）；旧 Java jar 构建：`JAVA_HOME=.../jdk-17.0.2 PATH=$JAVA_HOME/bin:$PATH mvn -s .../tools/maven-settings.xml -Dmaven.repo.local=.../tools/m2 -DskipTests package` 生成 `target/openrouter-relay-1.0.0.jar`；产物在 `relay-infra/java-cutover-drill/report.json`。
- 真实上游与演练结果见 `WORKBUDDY_TEST_REPORT_2026-12-21.md` §20；演练产物 `relay-infra/cutover-drill/report.json`，线上真实冒烟 `relay-infra/monitor/results/wp7_real_smoke.json`。
- 说明：本轮仅 `health.py` 跨平台 RSS 辅助变化（Linux 线上行为一致），未重新发布线上实例；未改动线上 API。

### 3.1.13 第十三轮：WP-6 旧 Java 数据 ETL（2026-12-21 晚）

- 新增 `app/legacy_etl.py`：20 张旧表只读导出、字段规范化与目标导入、双遍校验报告。
  - 导出：SQLite 用 `file:...?mode=ro` 只读 URI；PostgreSQL 在只读事务（`SET TRANSACTION READ ONLY`）中读取，连接串密码在清单中脱敏；每表输出 `data/<table>.jsonl`、`rowCount`、`fileSha256`、`rawSha256`、`normalizedSha256`，缺失表标记 `present=false`，临时表/未知表记入 `ignoredSourceTables`。
  - 规范化：旧 Java `LocalDateTime`（文本/ISO/时区/epoch 秒或毫秒）按 `businessTimezone`（默认 `Asia/Shanghai`）转 epoch ms；`LocalDate` 转 `YYYY-MM-DD`；布尔 `0/1` 与字符串布尔归一；旧可空列（流量 token/cost 等）补目标非空默认值；支持 camelCase 兼容列名。
  - 导入：目标为空库时自动执行 0001→0007 迁移；非空目标默认拒绝覆盖（`--replace-existing` 才逐表清空目标后重导）；按依赖顺序批量插入（500/批），保留原 ID、Key/密码哈希、messages_json 与 JSON 文本；PostgreSQL 导入后同步 `management_audit/model_switches/operational_events` 的 serial 序列。
  - 报告：逐表 sourceRows/targetRows/rowsMatch/hashMatch；登录校验（`--check-login USER:PASSWORD` 真实 BCrypt，缺省校验哈希保留且 BCrypt 格式有效）；API Key 校验（`--check-api-key` SHA-256 查找且启用，缺省校验哈希保留）；归档会话可读性与可恢复性（无同名活跃会话冲突）；审计/切换记录总数与分页样本；当日额度行/ token 汇总；本地归档文件可选复制（`--snapshot-files-source/target`，校验 SHA-256/大小后重写 location 并再次核对）；报告不包含口令与明文 Key。
- 新增 CLI：`scripts/legacy_export.py`、`scripts/legacy_etl.py`（`--dry-run`、`--replace-existing`、`--report`、失败退出码 1）。
- 测试 `tests/integration/test_wp6_legacy_etl.py` 3 项：全 20 表 SQLite 导出→dry-run→导入→报告→SessionService 归档恢复→非空拒绝/幂等重导；缺失旧表 + CLI 子进程（登录/Key 检查、错误口令、覆盖保护）；PostgreSQL 源库（TIMESTAMP/DATE/BOOLEAN/BIGSERIAL）导出与 PostgreSQL 目标导入（epoch ms、日期、序列同步）。
- 真实数据演练：用 `relay-infra/backups/relay-20261221-190914.db`（WP-4 阶段真实备份，仅 10 张业务表）导出导入 `relay-infra/etl-drill/`：19 行、10 表 imported、10 表 absent_in_source，`passed=true`。
- 全量 `pytest` **90 passed**（配 PG）/ 86 passed + 4 skipped（无 PG）；ruff、compileall 通过。
- 说明：旧 Java 生产库本体不在本机，真实导出/切换演练将在拿到生产旧库文件后按同脚本执行；治理快照文件搬迁为可选参数，真实环境需指定旧/新归档目录；未改动线上 API，无需重新发布。

### 3.1.12 第十二轮：WP-5 流量画像、容量预测与校准实验/计划（2026-12-21 晚）

- 迁移 `0007_wp5_calibration`：新增 `calibration_experiments`（active_slot 唯一保证单活实验、规则前后值与漂移校验）、`calibration_experiment_metrics_daily`（experiment/variant/date 唯一）、`calibration_experiment_plans`（status/enabled/scheduled_at 索引）。
- `app/traffic.py`（对应旧 `ModelTrafficStatsService`）：`record_attempt` 原子 upsert `model_traffic_daily` / `model_traffic_breakdown_daily`(pool,request_type) / `model_traffic_hourly`（含 token/cost/usageSamples/10 档延迟直方图）；`record_usage` 流式补记 token/成本；成功/失败/429/403 区域/超时判定；`score` 加权失败率+延迟惩罚并按 minSamples 置信度平滑（无样本 0.5）；`profiles`/`breakdown_profiles` 30s 缓存；`daily_traffic`/`hourly_traffic`/`breakdown_summaries`。
- `app/relay.py` 接入：非流式按上游尝试记录成功（伴随 usage/成本）与失败（429 重试逐次记录）；流式在首包记录 attempt，usage 分片到达时 `record_usage`；`scheduling.rule_score("traffic_performance")` 改用 `traffic_score_for(model, pool, request_type)`（上下文画像按 minSamples 与全局画像融合），`/v1/admin/scheduling/explain` 同步。
- `app/capacity.py`（对应旧 `CapacityAdvisorService`/`CapacityForecastService`/`CapacityHourlyService`）：容量日报（模型画像、并发/上下文/流量权重建议、理论 RPM）；日预测（线性回归+均值混合 0.5、增长率、并发风险、维度占比）；小时模型（24 时分画像、P50/P90/P95/P99 固定桶近似、token/成本预测、LOO 残差经验 Z 校准、泊松方差下限、时段置信度）。
- `app/calibration.py`：
  - `ThresholdCalibrationService.report(days)`：10 项校准建议（并发、上下文、流量权重、五类告警阈值、最小样本、流量保留期）+ 活跃告警/失败事件/治理可清理告警。
  - `CalibrationService`：实验 normalize/start（单活、活跃告警禁启、CANARY 改写目标规则灰度权重并记录前后值）/evaluate（守卫：失败率增量与绝对值、429 率增量与绝对值、延迟放大；最小样本早停；到时完成；规则漂移检测）/stop（保持外部规则变更并标记漂移）/promote（写回基础权重）；OBSERVATION 旁路与 CANARY 稳定桶分流记账；计划 CRUD/cancel/runNow/runDue（到期启动、已有实验时 DEFERRED、失败记录 lastError）/reconcile；compare 差异与处置效果；HTML 复盘/对比（全部字段转义、SVG 图、CSP `default-src 'none'`）。
  - 后台 `_calibration_loop` 通过 `relay_locks` 租约互斥执行评估/同步/到期启动并写 `calibration_experiment.auto_*`、`calibration_plan.auto_start*` 审计。
- 治理回填：`GET /v1/admin/governance/trends` 返回真实 `capacityForecast` 与按 Java 规则生成的保留建议；快照 payload 写入 `hourlyCapacity`（小时容量报告）；快照 diff 计算 `hourlyAttemptsDelta`。
- 路由：`app/api/admin_capacity.py`、`app/api/admin_calibration.py`（全部管理员鉴权，实验/计划写审计 `calibration_experiment.*`/`calibration_plan.*`）。
- 测试 `tests/integration/test_wp5_capacity_calibration.py` 3 项；迁移版本断言同步追加 `0007_wp5_calibration`；更新 WP-4 占位断言为真实容量预测/小时容量。全量 `pytest` **87 passed**（配 PG）/ 83 passed + 4 skipped（无 PG）；ruff、compileall 通过。
- 说明：真实 S3 校验、治理清理/快照定时调度循环、`traffic` 三表跨实例原子 upsert 的 PG 并发专项压测未在本轮新增（表与写入已兼容 PG，等待后续轮次）。

### 3.1.11 第十轮：WP-4 数据治理、快照与归档（2026-12-21 晚）

- 迁移 `0006_wp4_governance`：新增 `model_traffic_daily`、`model_traffic_breakdown_daily`、`model_traffic_hourly`（空表骨架，WP-5 写入）与 `governance_report_snapshots`、`governance_archive_objects` 及索引。
- `app/governance.py`：
  - 十类数据集（audit/switch/traffic/traffic_breakdown/traffic_hourly/quota/operations_event/operations_metrics/archived_session/governance_snapshot）保留策略来自 `RELAY_GOVERNANCE_*_RETENTION_DAYS`；`report()` 输出数据集快照（totalRows/eligibleRows/cutoff/oldest/newest/status）+ 审计动作分布、切换原因/状态、模型流量聚合、配额汇总、归档会话汇总。
  - `cleanup(dryRun)`：只读 dry-run；非 dry-run 通过 `relay_locks` 租约互斥（冲突 409）；按 `RELAY_GOVERNANCE_BATCH_SIZE` / `MAX_BATCHES` 分批 `DELETE ... WHERE id IN (SELECT id ... LIMIT n)`，超出批次上限标记 `truncated`，写 `governance.cleanup` 审计（按数据集删除行数）。
  - `trend(days, horizonDays)`：当前/上一周期按日聚合（audit/switch/traffic/quota/operations/events/archived）+ 指标对比 changeRate/direction + 保留建议占位；`capacityForecast` 为 null（WP-5 接入）。
  - `export(dataset, from, to, limit, format)`：csv/jsonl，默认近 30 天、默认 10000 行、上限 100000，时间列按日期或 epoch ms 边界过滤，写 `governance.export` 审计。
  - 快照：`POST /snapshots` 生成 payload（governanceReport + trendReport + hourlyCapacity:null）并 SHA-256 哈希落库，按归档模式自动归档（local 写文件；s3 用自实现 AWS SigV4 PUT）；`/snapshots` 列表、`/{id}` 详情、`/diff` 差异、`/visualize` HTML（CSP `default-src 'none'` + nosniff）、`/download` JSON 附件、`/{id}/archive` 重新归档。
  - 归档对象：`governance_archive_objects` 记录 target/location/objectKey/bucket/checksum/size/生命周期（`local-retain-Nd`/`local-forever`/`s3-lifecycle:<rule>`/`s3-external-no-expiry`，状态 ACTIVE/EXPIRED/FOREVER）；`verify`/`restore-verify` 读取本地或 S3 对象校验 SHA-256 与大小（VERIFIED/CORRUPTED/MISSING/FAILED，恢复验证额外校验 payload 可解析为治理快照）；`verify-batch` 按最久未校验优先批量（默认 20，上限 100）；`stats`/`lifecycle-policy` 汇总。
- 路由集中在 `app/api/admin_governance.py`，全部管理员鉴权 + 审计（snapshot.create/archive、archive_object.verify/restore_verify/verify_batch）。
- 测试 `tests/integration/test_wp4_governance.py` 5 项：报表/清理 dry-run→截断批处理→完成与审计、趋势对比与 CSV/JSONL 导出/参数校验、快照-差异-HTML-下载-本地归档-归档对象校验（VERIFIED→篡改 CORRUPTED→删除 MISSING→verify-batch）、S3 兼容归档（本地 mock S3 校验 SigV4 头/内容哈希/verify/restore-verify/缺失与失败路径）、聊天主链路回归。
- 全量 `pytest` **84 passed**（配 PG）/ 80 passed + 4 skipped（无 PG）；ruff、compileall、pip check 通过。
- 说明与未完成项：趋势 `capacityForecast` 与 `retentionRecommendations` 自动建议、S3 真实目标环境 verify、`governance_snapshot` 调度自动生成（定时器）未在本轮落地，需要 WP-5 / 真实 S3 凭据；已用本地 mock S3 完成 S3 模拟服务测试。

### 3.1.10 第九轮：WP-3 调度策略与治理（2026-12-21 晚）

- 迁移 `0005_wp3_policies_scheduling`：新增 `relay_policies`（scope_type/scope_id 唯一）与 `relay_scheduling_rules`（name 主键）两张表。
- 策略 `app/policy.py`（对应旧 `PolicyService`）：`DEFAULT(*) → TENANT → USER → API_KEY` 继承，默认值来自 Settings（`RELAY_QUOTA_DEFAULT_DAILY_TOKEN_LIMIT` / `RELAY_QUOTA_DEFAULT_REQUEST_WINDOW_LIMIT` / `RELAY_POLICY_DEFAULT_SCHEDULING_PRIORITY` / `RELAY_POLICY_DEFAULT_SCHEDULING_WEIGHT`，TTL `RELAY_POLICY_CACHE_SECONDS`，写操作失效缓存）；接口 `/v1/admin/policies` CRUD、`/effective/{apiKeyId}`，写 `policy.upsert` / `policy.delete` 审计；`updateQuotaLimits` / `assignTenant` 能力已内置服务层。
- 调度 `app/scheduling.py`（对应旧 `QuotaHealthSchedulerStrategy` / `DefaultSchedulingRules` / `SchedulingRuleService` / `CanaryBuckets`）：七条规则及默认权重 `quota_usage 1.0`、`health 2.0`、`priority 0.5`、`context_fit 1.5`、`model_cost 1.5`、`traffic_performance 1.0`（WP-5 前固定 0.5）、`request_type 1.0`；稳定灰度桶 `sha256("scheduling-rule-v1|apiKeyId|pool|requestType") % 10000`；规则覆盖表 + 基础/灰度权重（`canaryPercent` 0..100，命中 `bucket < percent*100` 用 `canaryWeight`）；排除原因顺序 `unhealthy → rate_limited → priority_exceeded → quota_exhausted`；排序 `eligible→totalScore→healthScore→priority`；解释响应字段与旧 DTO 对齐（`pool/apiKeyId/tokenEstimate/priorityLimit/requestWeight/requiredContextTokens/requestType/canaryBucket/selectedModel/candidateCount/eligibleCount/candidates[].rules[]`）。
- 管理接口：`GET /v1/admin/scheduling/rules`、`GET|PUT|DELETE /v1/admin/scheduling/rules/{name}`（审计 `scheduling_rule.upsert` / `scheduling_rule.reset`）、`GET /v1/admin/scheduling/explain`。
- 运行时接入：`RelayService._prepare` 先按有效策略检查额度/请求窗口（429），`_resolve_candidates` 调调度器选主模型并按优先级上限过滤候选排序（主模型优先 + 同池健康且 `priority <= limit` 的模型作为故障切换候选）；`request.priority`/`request.weight` 传入上下文；`quota.py` 的日额度/请求窗口/模型用量改由有效策略驱动。
- 差异说明：`RELAY_POLICY_DEFAULT_SCHEDULING_PRIORITY` 默认 99（旧 Java 为 0），以保留默认双模型故障切换；可用策略把上限收紧到 0..99。
- 测试：`tests/integration/test_wp3_policies_scheduling.py` 5 项（策略 CRUD/继承/缓存/审计/权限校验、策略日额度与请求窗口在聊天链路生效、调度规则 CRUD/灰度解析、explain 字段与排除原因/灰度贡献、运行时负载均衡与优先级收紧）；全量 `pytest` **79 passed**（配 PG）/ 75 passed + 4 skipped（无 PG）；ruff、compileall、pip check 通过。

### 3.1.9 第八轮：WP-2 协议兼容层（2026-12-21 晚）

- 新增 `app/compat.py`（协议转换与响应/事件合成）与 `app/api/compat.py`（路由与协议级错误包装），对齐旧 Java `OpenAiCompatibilityController` / `AnthropicCompatibilityController` / `GeminiCompatibilityController` / `OllamaCompatibilityController` / `ProtocolChatBridge`：
  - OpenAI Responses：`POST /v1/responses`（`instructions`/`input` 文本与块、`function_call`/`function_call_output`、`tools`、`previous_response_id`（`resp_<session_id>`）会话续接、合成事件 `response.created/in_progress/output_item.*/output_text.*/completed`）。
  - OpenAI Legacy：`POST /v1/completions`（非流式 `text_completion`；流式单 chunk + `data: [DONE]`）。
  - Azure 别名：`/openai/deployments/{deployment}/chat/completions|completions|responses`，deployment 作为默认模型名。
  - Anthropic Messages：`POST /v1/messages`（system 文本/块、text/image/tool_use/tool_result、`input_schema` 工具、`message_start/content_block_*/message_delta/message_stop` 事件、`max_tokens`/`max_tool` stop_reason 映射）。
  - Gemini v1beta：`GET /v1beta/models`、`POST /v1beta/models/{model}:generateContent`、`:streamGenerateContent`（`?alt=sse` 为 SSE，否则 JSON 数组）；`systemInstruction`/`contents`/`inlineData`/`functionCall`/`functionResponse`/`generationConfig`/`functionDeclarations`。
  - Ollama：`GET /api/tags|version|ps`、`POST /api/show|chat|generate`（NDJSON 两行合成流、`images`→data URL、`options.num_predict/temperature`、模型不存在 404）。
- 鉴权：全部兼容入口复用 `credential_from_request`（`x-relay-api-key`/`x-api-key`/`api-key`/`x-goog-api-key`/`query key`/`Authorization`，`/api/**` 匿名回环仅 `RELAY_COMPAT_ANONYMOUS_LOOPBACK=true` 时允许）；错误按协议包装为 OpenAI / Anthropic / Gemini / Ollama 格式。
- 首字延迟限制（与旧系统一致）：Responses/Anthropic/Gemini/Legacy/Ollama 先完整读取上游非流式响应再合成目标协议事件，首字延迟≈完整响应时长；OpenAI Chat（含 Azure chat）保持原生增量透传。
- 测试：`tests/integration/test_wp2_compat_protocols.py` 7 项通过；全量 `pytest` **74 passed**（配本机 PG）/ 70 passed + 4 skipped（无 PG）；ruff、compileall、pip check 通过。

### 3.1.8 第七轮补充：修改密码与在线备份下载（2026-12-21 晚）

- 新增 `POST /v1/auth/password`（登录用户凭旧密码修改，≥8 位且 ≤72 字节，写 `user.password.change` 审计）；用于替换线上实例的测试口令。
- 新增 `GET /v1/admin/backup/sqlite`（仅管理员）：用 `sqlite3.Connection.backup()` 在线生成一致性快照并做 `integrity_check`，以附件返回并写 `backup.download` 审计；外部数据库模式返回 400，提示使用数据库自带备份工具。
- 测试：`pytest` **67 passed**（配 PG）/ 63 passed + 4 skipped；ruff、compileall 通过。

### 3.1.7 第七轮：WP-1 收尾（应用内告警 / 运维事件 / 运营日指标，2026-12-21 晚）

- migration `0004_wp1_operations_metrics`：新增 `operational_events`、`operational_metrics_daily` 两张表及索引（旧库原地升级、0001→0004 全链路升级测试通过）。
- 应用内告警评估器 `app/alerts.py`（对应旧 `AlertEvaluator`）：默认 60s 周期 / 30s 初始延迟 / 300s 滑动窗口 / 最小样本 5；5 条告警 `queue_rejection_rate`、`entry_rate_limit_rate`、`upstream_429_rate`、`model_switch_rate`、`upstream_error_rate`，阈值由 `RELAY_ALERT_*` 配置；`GET /v1/admin/alerts` 返回 `last_evaluated_at` 与 5 条状态；新增 Prometheus 指标 `relay_alert_active{alert}`、`relay_alert_rate{alert}` 与 `relay_model_rate_limit_cooldown_total`，与 `ops/monitoring/alerts.yml` 规则对齐。
- 运维事件：`POST /v1/admin/operations/events`、`GET /v1/admin/operations/events/summary?days=`（eventType/status 小写 token 校验、status ∈ success/degraded/warning/failed、occurredAt 不晚于当前 5 分钟、details ≤ 16KB、按类型/状态汇总与 failureRate）。
- 运营日指标：入口请求、限流、队列拒绝、聊天成功/失败、上游尝试/失败、切换、冷却、退避共 10 项计数在进程内累加，后台每 15s 批量落库 `operational_metrics_daily`（退出兜底 flush），`GET /v1/admin/operations/metrics?days=` 汇总并计算 6 项比率；已接入 chat 入口、限流器、队列闸门、relay 上游尝试/切换、429 冷却与退避路径。
- 测试：`pytest` **65 passed**（配本机 PG）/ 61 passed + 4 skipped（无 PG）；ruff、compileall、pip check 通过。
- 已重新发布（同一分享链接）：旧库原地升级 0004，登录/模型数据保留；线上验证 `/v1/admin/alerts`（5 条已评估）、`POST /v1/admin/operations/events` + summary、`/v1/admin/operations/metrics` 与新增 Prometheus 指标均正常；此外完成新实例真实 SSE 冒烟（26 事件/`[DONE]`）、API Key 轮换（旧 Key 吊销后 401）与 SQLite 备份恢复 CLI 演练。

### 3.1.6 第六轮：配置守卫修复 + 重新发布 + 平台 40 分钟观察（2026-12-21 傍晚）

- 修复 WB-24：`Settings.runtime_mode` 之前只匹配 `RUNTIME_MODE`，文档使用的 `RELAY_RUNTIME_MODE` 被忽略，导致生产配置守卫从未生效；现以 `AliasChoices("RELAY_RUNTIME_MODE","RUNTIME_MODE")` + `validate_by_name=True` 兼容，并补回归测试（`pytest` **61 passed** / 无 PG 57 passed + 4 skipped）。
- 以资料库 `APIKEY.xlsx` 的真实 Key 生成 git-ignored `.env`，在 WorkBuddy 重新发布新实例（`https://openrouter-relay-54907.app.workbuddy.host/`，本机无旧发布记录故为新应用）：注册 200、模型刷新 200 返回 6 个模型、真实非流式 200（17.5s，切换到 nemotron-3.5-lightning，quota_used=56）。
- 平台侧 40 分钟连续观察（77 次采样）：health/info 全部 200、单一 PID 4152 无重启、RSS 稳定 89.79MB、6 模型各完成 3 轮健康探测（glm 两模型 false×3，其余 true×3）。
- CloudBase 已登录但账号无环境（`env_status=NONE`）；CloudBase PG 共享型仅 SDK/网关、独享型为 VPC 私网 TCP，不能直接作为 `DATABASE_URL`。详见测试报告 §12。

### 3.1.1 WorkBuddy 平台探测（2026-12-21）

- 已发布 `workbuddy-relay/` 为 WorkBuddy 云应用（http-service），分享链接可用；生产模式守卫通过（SQLite 显式许可 + 本地归档 + 真实 Key）。
- 发布预检曾因 `requirements.txt` 中的 `psycopg` 判定需要 PostgreSQL 拒绝发布；已将 PostgreSQL 驱动移至 `requirements-postgres.txt` 可选依赖。
- 网关实测：WorkBuddy 网关会注入并覆盖 `Authorization` 头；服务端已改为兼容头/查询参数优先，平台侧调用使用 `x-relay-api-key`。
- `/healthz` 由平台网关返回平台探测体，`/actuator/health|info|prometheus` 正常。
- 多次重发布后 SQLite 数据保留；平台持久卷 SLA、Secret 注入方式、SSE 长连接与真实上游 200 冒烟仍待确认。
- 完整逐项结果、问题单与 Go/No-Go 建议见 [WORKBUDDY_TEST_REPORT_2026-12-21.md](WORKBUDDY_TEST_REPORT_2026-12-21.md)。

### 3.2 实际进程端到端验证

已执行 `python -m app` 实际启动 Uvicorn，并使用模拟 OpenRouter 服务验证：

- `/healthz` 200。
- 注册用户并签发 `ork_` 令牌。
- `/v1/models/refresh` 返回 2 个模型。
- 非流式聊天首次上游 403 后自动切换到备用模型，返回 `failover-ok`、`switched=true`、`quota_used=7`。
- SSE 流式返回 `stream-ok`、`x_relay`、额度字段和 `[DONE]`。
- 会话保存 2 条消息。
- `/v1/switches` 写入 `region_blocked`、HTTP 403 的切换审计。
- `/actuator/prometheus` 可访问并包含 `relay_entry_requests_total`。

以上验证使用模拟上游，**不等同于真实 OpenRouter Key 验证**。

### 3.3 真实 OpenRouter 冒烟（2026-12-21）

使用临时进程环境注入真实 Key，未写入仓库文件：

- `GET /key`：200；Key 有效，探测时 `limit_remaining=92.401466071`。
- `GET /models`：200；共 444 个模型，其中 14 个 `:free`，中国区过滤后保留 `z-ai/glm-5.3:free` 与 `~z-ai/glm-latest:free`。
- 新版应用真实注册与 `/v1/models/refresh`：200。
- 冒烟期间发现并修复：网关原先忽略 `Retry-After`、固定退避 30 秒；现按响应头 5 秒退避，缺失时才使用配置默认值。
- 修复后真实非流式冒烟：`model=auto` 返回 200，耗时 9.59 秒，自动切换到 `~z-ai/glm-latest:free`，`switched=true`、`quota_used=49`；因 `max_tokens=32` 被 reasoning token 占满，正文为空但包含 reasoning。
- 真实流式冒烟：返回 503，耗时 18.2 秒；直接请求上游流式端点同样返回 429（`provider_error_code=overloaded`、`Retry-After: 5`），确认是 Decart 共享池波动而非 SSE 实现问题。

---

## 4. 当前已知限制

以下内容尚未实现或仅完成表结构，不能误认为已经等价旧 Java 服务：

1. 未在 WorkBuddy 实际发布，Node/Python 运行版本、SSE 60–300 秒长连接、持久化卷、平台转发头仍未现场确认。
2. 仅 OpenAI Chat 协议原生可用；Responses、Anthropic Messages、Gemini、Ollama、Legacy/Azure 兼容路由尚未迁移。
3. 协议流式合成、工具调用/图片/system 兼容夹具尚未完整迁移。
4. 调度目前只有优先级/健康/成本/能力过滤，尚未迁移七条可配置评分规则、灰度桶、解释接口。
5. 尚未实现 `DEFAULT → TENANT → USER → API_KEY` 策略继承。
6. `relay_locks` 已用于共享上游槽位和后台任务租约，但真实 PostgreSQL 多实例并发竞态仍缺集成测试证明。
7. 当前已迁移的模型、API Key、归档操作已写 `management_audit`；尚未迁移的管理接口仍需在迁移时补齐审计。
8. 会话归档、透明读取、续聊恢复、定时归档/过期清理和管理接口已实现，但旧库历史数据 ETL 尚未执行。
9. 模型刷新、健康探测和会话维护后台循环已实现并带任务租约；治理、告警、校准等后续后台任务尚未迁移。
10. 日/小时流量、token/cost/latency 画像、容量报告/预测尚未迁移。
11. 治理报表、清理、趋势、导出、快照、本地/S3 归档、verify/restore-verify、生命周期策略尚未迁移。
12. 应用内告警评估、运维事件和阈值校准/实验/计划尚未迁移。
13. SQLite 限流/额度热点路径当前无数据库租约串行化，多实例 PostgreSQL 高并发原子性仍需集成测试和优化。
14. 尚无 PostgreSQL 真实服务集成测试和旧 SQLite/PostgreSQL 数据 ETL 脚本。
15. 真实 OpenRouter Key、模型刷新和真实非流式自动切换已通过；上游免费共享池在流式复测时仍返回 429，真实流式成功链路需待上游恢复后复测，真实超时/连接故障和负载测试也尚未执行。

---

## 5. 后续工作包

### WP-0：完成 WorkBuddy 平台探测

目标：验证“能否稳定部署”，先于继续扩展协议。

工作项：

- 发布最小单端口应用到 WorkBuddy。
- 记录 Python 版本、`PORT`、健康检查、日志查看和进程退出行为。
- 验证 60 秒 SSE 长连接、300 秒读超时和平台代理是否缓冲。
- 验证环境变量注入、外部 PostgreSQL 连通性、是否存在持久化卷。
- 记录平台传入的 `X-Forwarded-*` 与源地址。

验收：

- WorkBuddy 上 `/healthz` 可访问。
- SSE 探测通过或得到明确平台限制。
- 确定生产使用 PostgreSQL 还是持久化卷 + SQLite。
- 结果回写 `WORKBUDDY_REWRITE_PLAN.md` 和本文。

### WP-1：补齐阶段 1 核心网关

本轮已完成：

- 用 `relay_locks` 实现上游共享并发槽位、心跳续期、过期接管和任务租约。
- 当前已迁移的管理操作统一写入 `management_audit`，并提供管理员筛选接口。
- 实现模型健康探针、会话过期清理、会话归档/恢复和每日刷新后台租约。
- 补齐 429/403/timeout/4xx 自动化测试，并修复真实上游 `Retry-After` 解析。
- 补充资源配置边界测试，防止并发数、队列等待和归档批次出现非法值。

仍需继续：

- 日级/小时级流量统计、基础应用内告警评估和运维事件。
- PostgreSQL 真实服务下多实例租约、额度与限流并发原子性测试。
- 完整启动失败矩阵（端口、超时、租约、归档和数据库组合）。

验收进展：

- 429/403/timeout/连接失败已有自动化覆盖。
- 普通用户/管理员权限矩阵已覆盖模型管理、审计和归档接口。
- 多实例租约互斥、过期接管、心跳保活和共享槽位拒绝测试已通过。

### WP-2：协议兼容层

工作项：

- OpenAI Responses、Legacy Completions、Azure 兼容别名。
- Anthropic Messages。
- Gemini v1beta。
- Ollama `/api/tags|version|ps|show|chat|generate`。
- 建立旧 Java 服务黄金夹具，保留各协议错误包装和流式语义。
- 第一版按旧行为实现兼容流式合成，文档标注首字延迟限制。

验收：

- 每个协议至少成功/错误/流式与非流式夹具。
- 客户端 Base URL、鉴权头、模型名解析与旧服务一致。

### WP-3：调度策略与管理治理

工作项：

- 七条调度规则、基础/灰度权重、稳定分桶、解释接口。
- 策略继承与管理员 CRUD。
- 管理 Key、模型、配额、调度规则、审计、会话归档完整接口。
- 访问权限和审计详情脱敏。

验收：

- 调度解释字段与旧服务对齐。
- 策略继承、灰度权重、审计写入和权限边界测试通过。

### WP-4：数据治理、快照与归档

工作项：

- 十类数据集的保留策略、分批清理、dry-run、最大批次保护。
- 治理报表、趋势、CSV/JSONL 导出。
- 治理快照、差异、HTML 可视化、JSON 下载。
- 本地文件归档和 S3 兼容归档（Signer/客户端）。
- SHA-256 校验、verify、restore-verify、生命周期状态和批次审计。

验收：

- 本地归档 SHA/大小/恢复验证通过。
- S3 模拟服务测试和真实目标环境 verify 通过。
- 数据库清理与外部对象删除互不混淆。

### WP-5：流量、容量与校准

工作项：

- 日/小时、池/请求类型流量画像。
- token/cost/latency 直方图和容量预测。
- 运维事件、每日运行指标、阈值校准。
- CANARY/OBSERVATION 实验、计划、停止守卫、对比与 SVG 复盘。

验收：

- 与旧 Java 性能/容量算法测试矩阵对齐。
- 多实例后台任务租约、自动回滚和守卫逻辑测试通过。

### WP-6：PostgreSQL、迁移与负载测试

工作项：

- 使用真实 PostgreSQL 运行迁移、额度、限流、会话、切换审计集成测试。
- 编写旧 SQLite/PostgreSQL 只读导出和 ETL 导入工具。
- 对比表行数、用户/Key 哈希、会话 JSON、额度、审计总数。
- 50 并发、1000 次短请求、100 条流式连接的内存/连接/取消清理测试。

验收：

- 旧数据导入报告完整。
- PostgreSQL 测试通过。
- 无连接、槽位、定时器、流读取泄漏。

### WP-7：真实冒烟与切换

工作项：

- 注入真实 `OPENROUTER_API_KEY`、管理员和目标数据库。
- 真实模型刷新、非流式、流式 `[DONE]`、`x_relay` 额度。
- 真实 429/403/timeout 切换和审计。
- WorkBuddy 域名 TLS、代理转发头、日志、告警接收人。
- 切换、观察、回滚演练。

验收：满足 `WORKBUDDY_REWRITE_PLAN.md` 第 18 节 Definition of Done 后才允许切换正式流量。

---

## 6. 开发约定

- 新代码只放在 `workbuddy-relay/`，不要在 Python 发布根目录放 Maven/Gradle 文件。
- 旧 Java 服务是行为基准；新功能先补契约测试，再实现。
- 路由层不写 SQL；数据库操作放 service/repository。
- 新表必须走编号 migration，不启用自动建表推断。
- Secret 只能经环境变量注入；日志/错误/审计不得输出 Key 原文。
- 新增依赖锁定到 `requirements.txt` / `requirements-dev.txt`。
- 每个工作包完成后更新本文的“当前进度”“验证结果”“已知限制”和根目录重写方案。
### 3.1.22 第二十二轮：上游 400 错误细分与 Provider 错误自动切换（2026-12-22 下午）

- 线上排查：2026-12-22 15:13:17 出现一次「上游请求无效」，DB 流量记录显示 `~recursive/flint-latest:free` 当日 67 attempts / 1 失败（非 429/403/超时，15:13:17 发生）；`recursive/flint-v1.1:free` 当日另有 2 次同类失败（00:11）。客户端请求上下文约 460KB（约 12-15 万 tokens，低于模型 262K 上下文上限），属于 OpenRouter/Provider 返回 HTTP 400 被旧逻辑统一当成客户端参数错误并直接终止。
- 修复：`app/provider/openrouter.py` 解析上游 400 错误体（message/provider_name/raw detail，截断 280 字符）并写入错误消息；识别 OpenRouter 包装的 provider 错误（`Provider returned error` / metadata.provider_name/raw）为 `upstream_provider_error`，其余仍为 `invalid_request`；`app/relay.py` 非流式/流式遇到 `upstream_provider_error` 降健康分并自动切换下一候选，不再直接抛 400；真正的 `invalid_request/unauthorized` 仍直接返回并在日志记录模型与细节。
- 测试：`tests/unit/test_provider.py` 补充 400 分类断言；`tests/integration/test_api_core.py` 新增 `test_provider_side_400_switches_instead_of_failing`；全量 `pytest -q` **103 passed**（PG + Java），ruff/compileall 通过。

### 3.1.23 第二十三轮：会话快照压缩与隐式会话去重（2026-12-22 下午，未发布）

- 背景：线上 SQLite 约 61MB，248 个会话占约 52MB；Codex 类客户端无 `session_id` 且每次请求重复发送完整历史（约 460KB / 457 条），旧逻辑每次新建会话并完整复制，呈 O(N²) 膨胀。
- 改动：`app/sessions.py` 会话快照按保留策略压缩（不影响本次上游请求上下文）：无 `session_id` 的隐式/键派生会话保留最近 `RELAY_SESSION_IMPLICIT_MAX_MESSAGES`（默认 4）条且 ≤ `RELAY_SESSION_IMPLICIT_MAX_BYTES`（默认 16KB）；显式 `session_id` 会话保留最近 `RELAY_SESSION_MAX_MESSAGES`（默认 40）条且 ≤ `RELAY_SESSION_MAX_BYTES`（默认 256KB）；超大单条消息截断内容、必要时退化为最小占位；`message_count` 记录实际保留条数。
- 额外：`app/relay.py` 在无显式 `session_id` 时识别 `conversation_id/conversationId/thread_id/threadId/prompt_cache_key`，按用户派生稳定 `s-<uuid5>` 会话 ID 复用同一行，并跨用户隔离；隐式/键派生会话均使用紧凑快照。
- 配置：`.env.example` 新增 `RELAY_SESSION_MAX_BYTES`、`RELAY_SESSION_IMPLICIT_MAX_MESSAGES`、`RELAY_SESSION_IMPLICIT_MAX_BYTES`（默认 262144/4/16384）。
- 测试：新增 `tests/integration/test_session_storage.py` 3 项（隐式快照压缩且上游历史完整、conversation hint 复用与跨用户隔离、显式会话保留上限）；全量 `pytest -q` **106 passed**（PG + Java），ruff/compileall 通过。按要求本次仅本地处理，未推送/未重新发布。

### 3.1.24 第二十四轮：长上下文工具请求调度修复（2026-12-22 下午）

- 背景：Codex 客户端历史约 120-170K tokens 的工具调用请求，在 flint 上游 400 被降健康后，调度 `context_fit` 对 1M 上下文模型（nemotron lightning/ultra）按富余倍数罚分 1.5，而 262K 模型仅罚 0.36，导致请求被持续路由到 1.7B 的 `liquid/lfm-3-1.7b:free`，产生空正文/重复失败工具调用循环。
- 修复：`app/scheduling.py` 的 `context_fit` 在模型上下文足够（`available >= required`）时不再按富余倍数惩罚，返回 0；仅在不足时保留阶梯罚分。上下文富余的模型重新按健康/优先级/流量/配额自然排序，nemotron（priority=1）优先于 liquid（priority=9）。
- 测试：新增 `tests/unit/test_scheduling.py`（context_fit 足够=0、不足>0.5、未知=1）；`test_wp3_policies_scheduling.py` 新增 2 项（1M+262K 工具长上下文选闪电；liquid 手动置可用仍不选弱模型）；全量 `pytest` **109 passed**（PG + Java），ruff/compileall 通过。

### 3.1.25 第二十五轮：模型优先级分层与 Codex/Windows 工具兼容（2026-12-22 下午）

- 现象：修复 context_fit 后长工具请求优先走 nemotron（priority=1），但 nemotron lightning/ultra 在 Codex 的 Windows PS shell 环境中反复输出 cmd/bash 语法（`chcp 65001 >nul`、`python3 << 'PYEND'`、`cat > /tmp`），导致空正文/坏命令循环；线上统计 lightning 59 会话仅 6 个有正文、27 个坏语法，而 flint 120 个旧会话全部有正文且仅 1 个坏语法。
- 修复：`app/models/service.py` 新增 `model_priority_tier()`：`recursive/flint` 与 `glm` 优先级 0，`nemotron` 优先级 20，其他 50，`liquid`（1.7B）99；`parse_openrouter_model` 使用该分层，管理员仍可覆盖（刷新保留）。线上既有模型按同策略通过管理员优先级接口同步。
- 测试：`test_scheduling.py` 新增优先级分层断言；WP3 集成测试更新为长上下文工具请求选 flint；顺带修复 `test_wp5_capacity_calibration.py` 灰度桶分配偶发全落同一组导致的 flaky；全量 `pytest` **110 passed**（PG + Java），ruff/compileall 通过。

### 3.1.26 第二十六轮：首页信息核对修正（2026-12-22 晚）

- 核对线上首页：端点、鉴权、注册示例、分享/客户端接入说明均可用；发现「所有接口都需要 API Key」表述不准确（首页、`/docs`、`/openapi.json`、健康/指标、注册接口为公开入口），且未说明平台 WAF 可能拦截含攻击特征请求体。
- 修正：`app/api/home.py` 明确业务接口与公开入口边界；端点表补充 `POST /v1/auth/register`；补充 WAF 拦截 403 说明（应用不可关闭，需清理上下文或换非平台域名）；强调 `?key=` 优先级高于被网关改写的头。
- 测试 `test_home_page.py` 更新并通过；全量测试基线保持 110 项；本地待发布。


### 3.1.27 第二十七轮：刷新失败保护与模型池全空自动恢复（2026-12-23 晚）

- 现象：12-23 20:58 线上进程重启后初始化每日检查时，`provider.fetch_models()` 瞬时失败（`UpstreamError`）；旧 `refresh()` 捕获后回退为 `DEFAULT_MODELS`（2 个 GLM）并清空原 14 个免费模型目录，随后 2 个 GLM 各 3 次探测全部失败 → `china_available` 全为 false，`/v1/models` 返回空，期间 15 次请求全部 503（`relay_chat_requests_total{result="false"}=15`）；手动调用刷新时 21:20 仍瞬时失败返回 2 个，21:22 成功恢复 14 个（4 个可用），证实上游目录接口/网络瞬时抖动而非 Key 或配置错误。
- 修复 1：`app/models/service.py` `refresh()` 拉取失败（捕获任意异常）或无免费模型时，若库中已有模型则保留现有目录直接返回，不再删除重建/回退默认；只有空库才使用 `DEFAULT_MODELS`；`_insert_model` 保留 `health_score=0.0`（此前用 `or 100.0` 会把不可用模型重置为 100）。
- 修复 2：`app/maintenance.py` `daily_model_check(provider, retry=False)` 先收集全部探测结果再统一写库；当启用模型非空但本轮全部探测失败时，保留上一轮 `china_available/health_score` 并返回 `retryNeeded=True`；`retry=True` 时每模型只探 1 次（省免费额度）。
- 修复 3：`app/main.py` `_daily_model_check_loop` 启动先完整判定一次、此后本地 00:00；若 `retryNeeded` 或检测到模型池为空（含运行时失败清空），按新配置 `RELAY_DAILY_MODEL_CHECK_RETRY_SECONDS`（默认 1800 秒，单探 14 个模型一轮 + 刷新 1 次 ≈ 15 次请求；极端全天全空也控制在日免费额度内）重试，恢复任一可用模型即回到每日判定节奏。
- 测试：新增 `tests/integration/test_model_catalog_resilience.py` 3 项（刷新失败保留目录与动态可用性且 health=0 不丢、全探测失败保留上一轮名单并进入单探重试、空库刷新失败才回退默认）；全量 `pytest -q` **113 passed**（PG + Java），ruff/compileall 通过。


### 3.1.28 第二十八轮：模型输出退化重复检测与中止（2026-12-25 下午）

- 背景：12-24 03:24:16 `recursive/flint-v1.1:free`（Codex 请求，约 98K 输入 tokens）在生成 L26 关卡约束推理时尾部进入 `5. 5. 5.…` 无限重复；该小时 5 次请求全部成功但 completion 合计 33,878 tokens（同小时 `~recursive/flint-latest` 仅 3,933），属模型自身生成退化，中转原样转发导致客户端收到整段退化文本并消耗约 3 万 token。
- 新增 `app/output_guard.py`：`is_degenerate_repetition(text)` 检测尾部 4096 字符内是否存在周期 1~256 的精确周期重复；阈值按周期分级（≤4 需 600 字符、≤16 需 900、≤64 需 1500、其余 2400），避免对正常短重复/代码误判。
- 接入 `app/relay.py`：
  - 非流式：`_extract_response_text()` 合并 `content/reasoning_content/reasoning`；命中即抛 `UpstreamError(502, "degenerate_output", "上游模型输出重复退化")`，走既有失败切换流程（健康分 0、自动切下一候选、切换审计 `errorType=degenerate_output`）；全部候选退化返回 503。
  - 流式：`stream_events` 逐分片累积尾部（含推理字段），每增长 200 字符检测一次；命中即停止转发后续分片，降模型健康分 0、记 `chat_requests{result=false}`，输出 SSE `{"error":{"code":"degenerate_output",...}}` 并结束（不发 `[DONE]`、不写会话、不扣额）。
  - `_stream_delta_parts` 抽取 delta 文本供转发与非流式检测共用；`_capture_stream_content` 语义保持不变（上限 20 万字符）。
- 测试：新增 `tests/unit/test_output_guard.py` 2 项（token/短语循环识别、正常/短重复不误判）与 `tests/integration/test_output_guard_relay.py` 3 项（非流式退化自动切换、全部退化 503、流式约 600 字符处中止并降健康分）；全量 `pytest -q` **118 passed**（PG + Java），ruff/compileall 通过。


### 3.1.29 第二十九轮：变体复读检测、流式总超时、视觉空回复与失败留痕（2026-12-28 凌晨）

- 排查（12-27）：10:07–14:36 共 117 entry / 116 chat，111 成功、5 失败；8 个会话出现复读（“好的。我输出…我结束。”/“确认没有抓取.原因：代理未生效.下一步：管理员设置代理并重启 exe…”）由 `flint-v1.1`/`flint-latest` 产生；12-25 的 exact-period guard 只抓到 1 次（11:07:14 切换 flint-latest→flint-v1.1）。单次最大耗时 19 分钟（`flint-latest` 1,139,790ms）/17.2 分钟（`flint-v1.1`）；12 点 `flint-v1.1` completion 50,155 tokens。14:32–14:36：文本请求在 lightning/flint-latest/flint-v1.1/liquid 快速失败（0.5–1.1s、0 token），视觉 super-vl 失败，3 次视觉（one word+1x1 PNG）走 nano-omni 返回空正文且累计耗时 546 秒。
- 改动：
  - `app/output_guard.py`：新增 `_has_sentence_loop`（按 `[。.!?！？\n]+` 切句、归一化空白/小写；同句 ≥6 次，或 ≥4 次且重复字符占比 ≥15%，或样本 ≥300 字符且 ≥2 个重复句占比 ≥10%），与原有周期检测组合；用 12-24~12-27 会话样本校验（8/8 复读命中、正常与代码 0 误报）。
  - `app/failure_log.py`：`record_chat_failure` 追加写入 `data_dir/chat_failures.jsonl`（time/stage/errorCode/message/modelId/upstreamStatus/modality/sessionId，超过 2MB 保留最近 500 条）；`read_chat_failures` 供查询。
  - `app/api/admin_operations.py`：新增 `GET /v1/admin/failures?limit=1..500`（ADMIN）。
  - `app/relay.py`：非流式/流式上游失败、请求级 ApiError、流式退化/取消/异常均写失败记录；`stream_events` 启用 `RELAY_STREAM_TIMEOUT_MS` 总时长上限（默认 300s，读下一分片用剩余时间 `asyncio.wait_for`），超时/退化/视觉空正文统一中止为 SSE `{"error":{"code":...}}`（不发 `[DONE]`、不写会话/不扣额、健康分 0）；非流式视觉空正文（无 content 且无 tool_calls）抛 `empty_response` 自动切换下一候选。
  - `.env.example` 为 `RELAY_STREAM_TIMEOUT_MS` 补充注释；文档同步 README/DEVELOPMENT/报告/上线与卡控文档。
- 测试：新增 1 项单测（变体中文复读）与 2 项集成测试（流式总超时中止+失败记录、视觉空回复切换+失败记录），更新原退化测试为变体复读文本；无 PG 环境 `115 passed + 6 skipped`；有 PG + Java 全量基线 121 项（本次本机应用控制策略拦截 psycopg DLL，5 项 PG 专用测试与 Java 项未能在本机执行，非代码失败；此前 118 项基线在 PG 上已通过）。ruff/compileall 通过。


### 3.1.30 第三十轮：免费模型改由 OpenRouter 模型猎手定时筛选并运行中注入（2026-12-28 下午）

- 背景：OpenRouter 目录/免费额度状态每日变化，内置探测只按 3 次 ping 判可用、缺乏性能/稳定性梯队与弱模型排除；改为定时任务调用本地「OpenRouter 模型猎手」专家（`openrouter-model-scout`）筛选后注入应用。
- 时间依据：OpenRouter 模型目录接口持续更新（边缘缓存 120s），每日免费模型额度在 00:00 UTC 重置（北京时间 08:00）；定时任务安排每日 08:00（北京时间），备份任务跟随至 08:10（WorkBuddy 自动化）/08:15（Windows 计划任务兜底）。
- 应用改动：`ModelService.import_catalog`（只接受 `:free`，按 S/A/B/C/D 梯队与顺序写入优先级 `0..`、置 `china_available=true/health_score=100`，单事务替换目录，不重启进程）；`POST /v1/admin/models/import`（管理员 + 审计 `model.catalog.import`）；`app/scheduling.py` 对带 `tier` 的模型按 梯队→梯队内优先级→评分 排序，健康分 0 自动回落下一梯队；未分级旧目录保持原七规则评分排序；`RELAY_DAILY_MODEL_CHECK_ENABLED` 默认改为 `false`（`.env` 同步关闭），避免内置探测覆盖精选清单。
- 筛选脚本：`scripts/daily_free_model_inject.py` 拉取 OpenRouter 全部 `:free` 模型，每模型最多 3 次、间隔 4s、单次超时 15s 探测；按成功率/延迟/能力与兼容性先验计分并分 S/A/B/C/D 梯队，排除探测不通过、不支持 tools、参数 <7B（如 liquid 1.7B）模型；`--apply` 调用管理员导入接口，报告写入 `D:/WeiXiaoChengXv/relay-infra/daily-models/`。
- 定时任务：新建「每日免费模型筛选与注入（OpenRouter 模型猎手）」自动化（每天 08:00，绑定 expertId `openrouter-model-scout`）；现有备份自动化与 Windows 计划任务跟随到 08:10 / 08:15。
- 测试：新增 `tests/integration/test_curated_models.py` 3 项（运行中导入与梯队调度/健康回落、拒绝非免费或非法梯队、重叠 ID 干净替换）；无 PG 环境 `118 passed + 6 skipped`，ruff/compileall 通过；线上注入验证 PID 不变、说明接口返回 5 个模型（S：2 个 flint；A：3 个 nemotron）、文本工具请求命中 `recursive/flint-v1.1:free`、聊天 200。
