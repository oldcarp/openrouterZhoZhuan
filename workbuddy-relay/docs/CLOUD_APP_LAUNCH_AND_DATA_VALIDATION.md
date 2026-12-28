# WorkBuddy 云应用上线条件、准备内容与线上数据卡控校验

> 适用对象：`workbuddy-relay`（OpenRouter 中转）在 WorkBuddy 云应用（`*.app.workbuddy.host`）的发布、验收与线上运行。
> 关联文档：`README.md`、`DEVELOPMENT.md`、`WORKBUDDY_TEST_REPORT_2026-12-21.md`、`docs/CUTOVER_ROLLBACK_RUNBOOK.md`。
> 安全约定：本文所有凭据均以 `<分享码>`、`<Key>` 占位。真实分享码与 Key 只保存在仓库外的 `relay-infra/monitor/share.txt`、`workbuddy_client_creds.json`，不得写入文档、首页、日志或聊天。

## 1. 上线判定（Go / No-Go）

| 判定项 | 通过标准 | 不通过处理 |
|---|---|---|
| 代码与测试 | `ruff check`、`compileall` 通过；全量 `pytest -q` 通过（当前基线 **121 passed**，PG + Java 环境） | 阻断发布 |
| 数据迁移 | 数据库 `schema_migrations` 为最新（当前 `0007_wp5_calibration`），无待执行迁移冲突 | 先迁移并备份 |
| 备份可用 | 已从线上下载一份完整 SQLite 备份到沙箱外，`integrity_check=ok` | 先备份再发布 |
| 回滚路径 | 上一版本代码/发布入口明确；数据变更向后兼容；有回滚演练记录 | 补演练后再发布 |
| 凭据与配置 | 生产环境变量齐全（见 §3.2），`.env`/密钥未进入仓库 | 阻断发布 |
| 平台发布权限 | 能通过 WorkBuddy 发布应用（`appName`、`domainPrefix`、端口 8080） | 无法部署 |
| 发布后验收 | §6 验收清单全部通过（首页、模型列表、聊天、管理端、备份） | 回滚或修复重发 |

## 2. 上线前置条件

### 2.1 平台与账号条件

1. **WorkBuddy 账号与工作区**：具备应用发布权限；可访问「设置—数据管理—应用」管理已发布应用。
2. **应用标识**：应用名（当前「OpenRouter 中转」）与域名前缀（当前 `openrouter-relay`），发布后访问域名为 `https://<domainPrefix>.app.workbuddy.host`。
3. **分享码（sharecode）**：
   - 平台分享域名要求每个请求都带 `sharecode`，缺失直接返回 **403 HTML「链接不完整」**，请求不会到达应用；
   - 对外分享必须发送完整链接 `https://<当前域名>/?sharecode=<分享码>`；
   - curl / SDK / WorkBuddy 自定义模型等 API 请求必须在 URL 上带 `sharecode=<分享码>`（浏览器会话不替代）。
4. **平台网关请求头改写**：WorkBuddy 平台网关会覆盖 `Authorization` 并改写/注入 `X-API-Key`，因此平台域名下统一使用 `x-relay-api-key` 请求头或 `?key=<Key>` 查询参数。
5. **平台边缘 WAF**：请求体命中 WAF 规则（已实测含 `<script>` 等攻击特征）会被平台直接返回 **403 HTML「WAF拦截页面」**，请求不到应用；应用侧无法关闭或绕过。Codex 等每轮重发完整历史的工具，一旦历史中混入敏感片段，该线程后续请求会持续被拦。
6. **实例生命周期**：平台可能重启/重发实例（如 2026-12-23 20:58 重启）。当前免费模型清单由「OpenRouter 模型猎手」定时任务每日 08:00 实测筛选，并通过 `POST /v1/admin/models/import` 在运行中替换（带 S/A/B/C/D 梯队，不重启应用）；内置每日探测默认关闭。若重新启用内置探测，启动后会立即执行一次判定；出站到 OpenRouter 存在瞬时抖动可能，因此依赖 §5.6 的刷新/探测保护，且不能假设进程永久不重启。

### 2.2 运行环境与部署参数

| 项目 | 要求 / 当前值 |
|---|---|
| 部署目录 | `workbuddy-relay/`（Python 应用根目录） |
| 运行时 | Python 3.11（平台提供），Linux，绑定端口 `8080` |
| 安装命令 | `python -m pip install --no-cache-dir -r requirements.txt` |
| 启动命令 | `python -m app` |
| 应用名 / 域名前缀 | `OpenRouter 中转` / `openrouter-relay` |
| 数据存储 | 默认 SQLite（沙箱本地磁盘）。沙箱磁盘不等同持久云盘，必须外部每日备份；也可改 `DATABASE_URL` 接 PostgreSQL（当前云沙箱不可达本机 PG） |
| 出站网络 | 必须能访问 `https://openrouter.ai/api/v1`（拉取模型目录、聊天、探测）；弱网/抖动时依赖 §5.6 保护 |
| 发布方式 | 平台发布工具（`deploy`，`verified=true` 后生效） |

### 2.3 外部依赖与额度

| 依赖 | 要求 / 说明 |
|---|---|
| OpenRouter API Key | 有效、未吊销、有免费模型调用额度；存放在环境变量 `OPENROUTER_API_KEY`（Secret，禁止提交） |
| 免费模型限额 | 免费模型共享 **20 次/分钟**；账号级每日请求上限约 **1000 次/天**（充值不足 $10 的账号为 50 次/天），按 UTC 日重置 |
| 每日判定消耗 | 启动 + 每日本地 00:00 各一轮，每模型 3 次探测：14 个模型约 **42 次/轮**；异常空池时每 30 分钟单次探测（约 14 次/轮，极端全天 ≈ 714 次 < 1000），给正常对话留余量 |
| 平台云服务 | 中转本身不依赖 CloudBase 云服务；若账号另行开启云服务，注意高级版每月 150,000 资源点，耗尽会暂停账号内所有云服务应用 |

### 2.4 配置与凭据（环境变量）

**必须配置：**

| 变量 | 生产建议值 | 说明 |
|---|---|---|
| `RELAY_RUNTIME_MODE` | `production` | 生产守卫生效（别名 `RUNTIME_MODE` 兼容） |
| `OPENROUTER_API_KEY` | `<OpenRouter Key>` | 上游调用凭据，Secret |
| `OPENROUTER_BASE_URL` | `https://openrouter.ai/api/v1` | 上游地址 |
| `RELAY_ALLOW_SQLITE_PRODUCTION` | `true`（仅当生产继续用 SQLite） | 生产允许 SQLite 的显式开关 |
| `DATABASE_URL` | 空（SQLite）或 PG DSN | 外部数据库时改用 PG，当前沙箱不可达本机 PG |
| `RELAY_ADMIN_USERNAME` | `<管理员用户名>` | 首次注册该用户名获得 ADMIN；上线后立即改强口令 |

**当前生产关键参数（`.env` 已配置值 / 配置默认值）：**

| 变量 | 当前值 | 说明 |
|---|---|---|
| `RELAY_RATE_LIMIT_GLOBAL_RPM` | 1000 | 全局每分钟请求上限（默认 500） |
| `RELAY_RATE_LIMIT_IP_RPM` | 60 | 客户端 IP 每分钟上限（默认 20） |
| `RELAY_UPSTREAM_MAX_CONCURRENCY` | 4 | 上游并发槽位数 |
| `RELAY_UPSTREAM_QUEUE_WAIT_MS` | 200 | 槽位排队等待，超时 503 |
| `RELAY_429_BACKOFF_MS` | 默认 30000 | 上游 429 默认冷却（优先采用 `Retry-After`） |
| `RELAY_DAILY_MODEL_CHECK_ENABLED` | true | 每日判定开关 |
| `RELAY_DAILY_MODEL_CHECK_ATTEMPTS` | 3 | 每模型探测次数（≥2 次成功当日可用） |
| `RELAY_DAILY_MODEL_CHECK_INTERVAL_SECONDS` | 10 | 探测间隔（控制免费 RPM） |
| `RELAY_DAILY_MODEL_CHECK_RETRY_SECONDS` | 默认 1800 | 池空/本轮全失败后的单探恢复间隔 |
| `TRUST_PROXY` / `TRUSTED_PROXY_CIDRS` | false / 空 | 仅在可信反代后启用；否则不信任 `X-Forwarded-For` |
| `RELAY_SESSION_RETENTION_DAYS` | 默认 30 | 会话保留天数 |
| `RELAY_SESSION_MAX_MESSAGES` / `MAX_BYTES` | 默认 40 / 262144 | 显式 `session_id` 会话快照上限 |
| `RELAY_SESSION_IMPLICIT_MAX_MESSAGES` / `MAX_BYTES` | 默认 4 / 16384 | 隐式/键派生会话快照上限 |
| `RELAY_SESSION_ARCHIVE_AFTER_DAYS` | 默认 7 | 过期前归档天数 |
| `RELAY_QUOTA_DEFAULT_DAILY_TOKEN_LIMIT` | 默认 1,000,000,000 | 每 API Key 每日默认 token 额度 |

**告警阈值（默认值，可在环境变量覆盖）：** 窗口 300 秒、最小样本 5；队列拒绝率 5%、入口限流率 10%、上游 429 率 5%、切换率 50%、上游错误率 5%。

**凭据管理要求：**

- `.env` 已被 git 忽略，不入库、不随发布包外发；模板只写在 `.env.example`。
- 真实 `sharecode`/Key 仅保存在 `relay-infra/monitor/share.txt`、`workbuddy_client_creds.json`；首页、文档、日志、审计中只允许占位符或 `[REDACTED]`。
- 多设备 WorkBuddy 自定义模型配置用 `scripts/configure_client_model.py`：模型 URL 必须同时带 `key` 与 `sharecode`（`/v1?key=<Key>&sharecode=<分享码>`），脚本自动备份、脱敏输出、不打印密钥；改完需完全退出 WorkBuddy（含托盘）重开。

### 2.5 上线准备内容清单

**代码与仓库**

- [ ] 本地 `master` 与 `origin/master` 同步；本次改动已提交并推送。
- [ ] `ruff check app tests scripts/cutover_drill.py scripts/configure_client_model.py` 通过；`python -m compileall -q app scripts` 通过。
- [ ] 全量 `pytest -q` 通过（基线 113 passed；需 `TEST_DATABASE_URL` 与本机 PG、旧 Java 演练环境变量时）；如有 migration，新增/修改测试覆盖。
- [ ] `README.md`、`DEVELOPMENT.md`、`WORKBUDDY_TEST_REPORT_2026-12-21.md` 已同步本次变更与测试计数。

**数据与备份**

- [ ] 发布前拉取一份线上备份：`GET /v1/admin/backup/sqlite?sharecode=...`（仅 ADMIN），校验 `PRAGMA integrity_check=ok` 与关键表行数。
- [ ] 备份存放在沙箱外目录（本机 `relay-infra/backups/`，保留最近 30 份），每日 00:00 定时任务 + 00:05 系统任务双保险。
- [ ] 若跨版本涉及 schema：确认 `schema_migrations` 版本，旧版本可读新库或准备好回滚备份。

**运维与回滚**

- [ ] 明确回滚版本（上一份代码/发布记录），以及回滚后验证步骤（§6）。
- [ ] 演练过切换/回滚：`scripts/cutover_drill.py`（合成旧库与 `--java-jar` 真实旧 Java 服务）通过；runbook 见 `docs/CUTOVER_ROLLBACK_RUNBOOK.md`。
- [ ] 确认监控/备份脚本可运行：`relay-infra/monitor`、`relay-infra/backups/pull_online_backup.py`。
- [ ] 记录本次发布负责人、发布时间、版本号（commit）。

**发布前本地预检**

- [ ] 线上应用变量与本地 `.env` 不矛盾（尤其是生产模式、SQLite 开关、每日判定参数）。
- [ ] 首页/文档均不带真实 Key、分享码；页面不含内联 `<script>`（CSP 兼容）。
- [ ] 客户端模型配置脚本 `--dry-run` 输出同时含 `key=<redacted>&sharecode=<redacted>`。

### 2.6 发布步骤与发布后验证

1. 完成 §2.5 清单并提交推送。
2. 使用平台发布工具发布：目录 `workbuddy-relay`、Python、端口 `8080`、安装/启动命令见 §2.2；确认返回 `verified=true`，记录新 `pid`。
3. 立即做基础验证（§6 核心项）：`/`、`/actuator/health`、`/v1/models`（带 `sharecode` + `key`）、非流式/流式聊天各一次。
4. 等待启动后的每日判定完成（14 模型 × 3 次、间隔 10 秒，通常约 7–11 分钟）：确认 `/v1/admin/models` 可用集合与 `/v1/models` 一致；期间应用沿用现有可用状态，不中断正常请求。
5. 拉取发布后首份备份并记录；观察 15 分钟指标（失败率、429、切换、队列拒绝、告警）。

## 3. 上线后接收数据的卡控校验

> 目标：在数据进入应用、上游、数据库之前完成分层卡控；所有拒绝返回明确状态码/错误码且不泄露凭据。拦截越早成本越低：平台边缘 → 鉴权/限流 → 请求校验 → 调度/上游 → 落库/审计。

### 3.1 卡控分层总览

| 层级 | 校验内容 | 失败表现 | 代码位置 |
|---|---|---|---|
| 平台边缘 | 分享码、WAF 特征 | 403 HTML（「链接不完整」/「WAF拦截页」），请求不到应用 | 平台侧，应用无法控制 |
| 接入鉴权 | API Key 有效/启用/未过期、用户启用、管理员角色 | 401 `unauthorized`；403 `forbidden` | `app/api/dependencies.py`、`app/auth.py` |
| 限流 | 全局 RPM、IP RPM、API Key RPM | 429 `rate_limited` + `Retry-After` | `app/rate_limit.py` |
| 请求校验 | JSON、`messages` 非空、字段白名单、模型存在/能力、内部字段剥离 | 400 `invalid_request`、404、503 | `app/relay.py`、`app/api/chat.py`、`app/api/compat.py` |
| 配额/并发 | 每日 token 额度、请求窗口、上游并发槽位 | 429「API Key 当日额度不足」；503「上游并发队列已满」 | `app/quota.py`、`app/coordination.py` |
| 调度/上游 | 候选过滤（enabled+可用+能力+未冷却）、健康分、失败切换、错误分类 | 503 / 429 / 502 / 504，不会静默误路由 | `app/scheduling.py`、`app/relay.py`、`app/provider/openrouter.py` |
| 会话/落库 | 会话归属、跨用户隔离、快照压缩、额度记账、审计脱敏、迁移/事务 | 404 会话不存在；仅成功请求落会话与扣额 | `app/sessions.py`、`app/audit.py`、`app/db.py` |
| 模型目录 | `:free` 过滤、每日探测、刷新失败保留目录、空池恢复 | 目录不因抖动被清空；池空 503 可自恢复 | `app/models/service.py`、`app/maintenance.py`、`app/main.py` |

### 3.2 请求数据入口校验（`/v1/chat/completions` 与兼容协议）

1. **请求体格式**：必须为 JSON 对象（`Body(...)` / 兼容层 `_read_json` 对非法 JSON 返回 400 `invalid_request`「请求体不是合法 JSON」）。
2. **`messages` 校验**：
   - 必须是非空 list，否则 400 `invalid_request`「messages 不能为空」；
   - 非 `dict` 元素被过滤；进入上游前逐条只保留白名单字段：`role`、`content`、`name`、`tool_calls`、`tool_call_id`、`function_call`；
   - 其余字段丢弃，避免未知字段透传到上游。
3. **内部字段剥离**：`session_id`、`sessionId`、`modality`、`priority`、`weight`、`metadata` 不转发上游（`INTERNAL_FIELDS`）。其中 `metadata.reasoning` 仅用于调度能力过滤，不向上游泄漏会话/内部信息。
4. **模型解析**：
   - 显式 `model`（非 `auto`）：必须存在、已启用且当前可用，否则在关闭自动兜底时返回 404「指定模型不存在或未启用」；默认 `RELAY_COMPAT_AUTO_ROUTE_UNKNOWN_MODELS=true` 会回退自动路由；
   - `auto`：按 `modality`（由消息/顶层字段推断 text/vision）+ 工具能力（`tools`）+ 推理能力 + 未冷却过滤候选，无候选返回 503「暂无符合请求能力的可用免费模型」；
   - 每个候选能力来自模型目录的 `modality/tools/reasoning`，不满足能力的模型不进入调度。
5. **上下文与 token 估算**：按每条消息文本 `len(text)//4 + 8` 粗估（仅文本部分，list 内容汇总 `text` 部分），用于配额预估与调度 `context_fit`；应用层不设硬性上下限拒绝，超长由调度选适配模型，最终仍可能被上游以 400 `invalid_request` 拒绝并将详情（截断 280 字符）返回客户端。
6. **并发准入**：上游并发上限 4（可配）；请求在 200ms 内轮询空槽位，超时返回 503「上游并发队列已满，请稍后重试」，同时计入 `upstream_queue_rejected_total` 与运维事件。
7. **协议兼容入口**：`/v1/responses`、`/v1/completions`、`/v1/messages`（Anthropic）、`/v1beta/models/{model}:generateContent|streamGenerateContent`（Gemini）、`/api/chat`、`/api/generate`、`/api/tags`、`/api/show`、`/api/version`、`/api/ps`、`/openai/deployments/{deployment}/...` 等统一转换到内部 Chat 格式；错误按各自协议格式包装（Anthropic `authentication_error`/`invalid_request_error` 等，429 带 `Retry-After`）。
8. **流式请求**：`stream=true` 返回 SSE（`text/event-stream`，`Cache-Control: no-cache`、`X-Accel-Buffering: no`）；首包前上游失败可自动切换候选，流中异常映射为 504/502 并结束流。

### 3.3 身份鉴权与权限校验

- **凭据提取顺序**（平台网关会改写 `Authorization`/`X-API-Key`，越靠前越可靠）：
  1. `x-relay-api-key` / `x-goog-api-key`
  2. `?key=<Key>` 查询参数
  3. `x-api-key` / `api-key`
  4. `Authorization: Bearer <Key>`
- **校验规则**：Key 仅存哈希（`SHA-256`）匹配；需 `api_key.enabled=true`、未过期（`expires_at`）、所属 `user.enabled=true`；失败返回 401 `unauthorized`（缺少/无效/已停用/已过期/用户已停用，各自明确消息）；管理端还要求 `role=ADMIN`，否则 403 `forbidden`「需要管理员权限」。
- **公开入口**：`/`、`/docs`、`/openapi.json`、`/actuator/health`、`/actuator/info`、`/actuator/prometheus`、`/v1/auth/register`、`/v1/auth/login` 无需业务 Key（平台域名下公开入口同样受 `sharecode` 校验）；`/v1/auth/password`、`/v1/auth/keys` 与全部 `/v1/admin/**` 需鉴权（管理端还需 ADMIN）。
- **账号数据**：用户名/邮箱唯一（重复 409 `conflict`）；密码 bcrypt 存储、上限 72 字节；修改密码要求新密码 ≥8 位；管理员初始口令上线后立即更换。

### 3.4 入口限流校验

| 桶 | 作用域 | 当前生产值 | 超限行为 |
|---|---|---|---|
| global | 全实例合计 | 1000 RPM | 429「全局请求频率超过限制」 |
| IP | 客户端 IP（`TRUST_PROXY=false` 时取 TCP 源 IP，不信任 `X-Forwarded-For`） | 60 RPM | 429「出口 IP 请求频率超过限制」 |
| API Key | 单个 Key（`rateLimitRpm`，0=不限） | 按 Key 配置（管理端可设 0–100000） | 429「API Key 请求频率超过限制」 |

- 固定 60 秒窗口、数据库计数（PostgreSQL 用 advisory lock，多实例一致；SQLite 进程内锁+事务）。
- 所有 429 带 `Retry-After`，调用方应退避；指标 `relay_rate_limited_total` 与运维事件 `rate_limited`。

### 3.5 配额与额度校验

- **每日 token 额度**：按「API Key + 自然日（`Asia/Shanghai`）+ 跨模型合计」记录；发送上游前先按估算 token `require_quota` 校验，不足 429「API Key 当日额度不足」；默认 1,000,000,000/天，可用管理端调整。
- **请求窗口额度**：`request_window_limit`（默认 0=不限），每个 API Key 可设；用于限制高频窗口内请求数。
- **记账时机**：非流式成功完成后按 `usage.total_tokens` 记账（缺失时以估算 token 兜底）；流式在收到 usage 或 `[DONE]` 收尾时记账（无 usage 时用估算兜底，并在结束前补一条带额度信息的兼容分片）；没有形成有效完成结果的失败尝试不扣用户额度；响应 `x_relay` 回带 `quota_used/quota_limit`。
- **审计**：额度调整/重置走管理端接口并写管理审计（`quota.adjust` / `quota.adjust.reset`）。

### 3.6 会话数据校验与隔离

| 校验点 | 规则 |
|---|---|
| 显式 `session_id` 归属 | 查到会话/归档会话后比较 `user_id`；不属于当前用户统一返回 404「会话不存在」，不泄露是否存在 |
| 隐式会话归属 | 未带 `session_id` 时按 `conversation_id`/`thread_id`/`prompt_cache_key` + 用户生成 `uuid5` 稳定会话 ID，天然按用户隔离；无任何提示则每次新建随机 `s-uuid4` |
| 历史合并 | 与已存消息按公共前缀合并去重，避免重复堆积 |
| 快照压缩（2026-12-22） | 不影响本次已发给上游的上下文；隐式/键派生会话快照上限 4 条/16KB，显式会话上限 40 条/256KB；超出先丢最旧消息，再截断超大消息并移除 `tool_calls/function_call`，仍超出退化为最小占位；`messageCount` 为压缩后条数 |
| 生命周期 | 默认 30 天过期、满 7 天归档（`archived_sessions`）；会话清理任务默认每小时执行，租约互斥；归档会话可由管理端查看/恢复 |

### 3.7 上游请求、错误分类与响应校验

**候选过滤**：仅 `enabled=true` 且 `china_available=true`（当日探测判定）、能力匹配、且不在 429 冷却期的模型进入候选；调度按优先级/健康分/上下文 fit/流量/配额等规则打分，`/v1/admin/scheduling/explain` 可回放解释；优先级分层：`glm/flint=0`、`nemotron=20`、其他=50、`liquid=99`。

**上游错误处理矩阵（非流式/流式首包前）：**

| 上游结果 | 处理 | 用户可见 |
|---|---|---|
| 429 限流 | 标记模型冷却至 `Retry-After`（缺省 30 秒），同模型退避重试 1 次后切换下一候选 | 全部候选失败则 429/503；单次成功则正常 200 |
| 400 + `Provider returned error`/metadata | 判定 `upstream_provider_error`，健康分置 0 并自动切换 | 不再直接抛 400 |
| 400 参数错误 | 不重试不切换，保留上游详情（截断 280 字符）并记 warning 日志 | 400 `invalid_request`「上游请求无效: ...」 |
| 401 上游鉴权 | 不切换，直接失败 | 401 `unauthorized` |
| 403 非区域限制 | 不切换，直接失败（按上游通用错误映射） | 502 `upstream_error` |
| 403 区域限制 | 判定 `region_blocked`，健康分 0 并切换 | 由下一候选服务 |
| 408/504/超时、5xx、连接失败 | 健康分置 0 并切换下一候选（最多 `MAX_ATTEMPTS=5` 个候选） | 全部失败 503「全部候选免费模型均不可用」 |
| 流中中断/超时 | 关闭流并按 504/502 结束；已发送内容不回滚但失败不扣额 | 流错误事件 |

**响应校验与落库**：

- 非流响应解析 `choices/content/tool_calls/usage`；缺失 usage 时用估算 token 记账；`model` 覆写为实际选中模型，并附 `x_relay`（`session_id/model_used/switched/quota_used/quota_limit` 等）；
- 仅成功完成请求写会话快照与扣额；失败尝试只记流量、健康分与切换审计（`model_switches`：from/to、reason、status、upstream_status、error_type、error_message、retry_count）。
- 输出退化保护（2026-12-25 初版，2026-12-28 增强）：检测文本尾部（含 `content/reasoning_content/reasoning`）的严格周期重复（如 `5. 5. 5.…`）以及变体复读（同一句/短语在尾部反复出现：单句 ≥6 次，或 ≥4 次且重复字符占比 ≥15%，或长文本 ≥2 个重复句且占比 ≥10%）。非流式命中时抛 `degenerate_output` 并自动切换下一候选；流式每累计约 200 字符检查，命中即停发后续分片、输出 `{"error":{"code":"degenerate_output"}}` 事件结束、不写会话/不扣额并降模型健康分 0。
- 流式总时长上限（2026-12-28）：`RELAY_STREAM_TIMEOUT_MS`（默认 300000ms，0 为不限）真正生效，每次读取下一分片用剩余时间做 `wait_for`；超时输出 SSE `stream_timeout` 错误事件并结束、不写会话/不扣额、健康分 0。
- 视觉空回复保护（2026-12-28）：`modality=vision` 且无正文、无 tool_calls 的响应视为 `empty_response`（非流式自动切换下一视觉候选；流式在流尾判定并用 SSE `empty_response` 中止，健康分 0）。
- 失败请求留痕（2026-12-28）：聊天/流式每次上游失败、请求级 ApiError、流式退化/超时/空回复/取消/异常都会追加写入 `data_dir/chat_failures.jsonl`（time/stage/errorCode/message/modelId/upstreamStatus/modality/sessionId；超过 2MB 仅保留最近 500 条）；管理员可用 `GET /v1/admin/failures?limit=50` 查询最近失败原因。

### 3.8 模型目录与每日判定卡控（防池空）

1. **导入过滤**：刷新只保留 OpenRouter 模型 id 含 `:free` 的免费模型；刷新时保留已有模型的 `enabled/priority/health/rate_limit/china_available` 动态状态，不被静态规则覆盖。
2. **首次/新模型可用性引导**：仅静态已实测 ID/前缀（`nvidia/nemotron-3.5-lightning:free`、`nvidia/nemotron-3.5-super-vl:free` 及 `z-ai/`、`~z-ai/`、`recursive/`、`~recursive/`）初始为可用，其余等探测决定。
3. **每日判定**：启动时先执行一次，此后每天本地 00:00：
   - 刷新目录 → 每个启用模型间隔 10 秒探测 3 次（`max_tokens=1` ping）→ 成功 ≥2 次判定当日可用（`china_available=true, health=100`），否则不可用（`false, 0`）；
   - 正常一轮 14 模型 = 42 次探测（约 7–11 分钟），10 秒间隔避免触发免费 20 RPM。
4. **2026-12-23 加固**：
   - 目录拉取失败或返回 0 个免费模型：保留现有模型目录，仅空库才落默认 2 个 GLM；
   - 本轮全部探测失败：**不应用全 false**，保留上一轮 `china_available/health_score`，标记 `retryNeeded`；
   - 池内无可用模型（含运行时失败清空）时按 `RELAY_DAILY_MODEL_CHECK_RETRY_SECONDS=1800` 每 30 分钟单次探测（每模型 1 次）恢复；恢复任一可用模型后回到每日节奏；
   - 保留 `health_score=0` 不被 100 覆盖（修复刷新把不可用模型重置健康分的问题）。

### 3.9 日志、审计与脱敏

- 管理审计 `management_audit` 记录操作人/动作/目标/详情；敏感键（`access_key`、`apikey`、`api_key`、`authorization`、`password`、`secret`、`secret_key`、`session_token`、`token` 等，大小写/下划线归一化匹配）的值递归替换为 `[REDACTED]`。
- 首页 `/` 只展示占位符（`<YOUR_API_KEY>`、`<分享码>`），不输出真实分享码/Key，也不含内联 `<script>`；CSP 为 `default-src 'none'`。
- 通知/日志不打印完整 Key、密码、上游 Authorization；上游错误消息截断到 280 字符。
- 管理接口全部需 ADMIN；SQLite 备份下载需 ADMIN 并先在线 `backup` + `integrity_check=ok` 后返回文件。

### 3.10 数据存储完整性与保护

- **迁移**：`schema_migrations` 记录 `0001_initial` 至 `0007_wp5_calibration`；启动自动迁移，需保证目标库权限与磁盘；迁移失败启动即失败（快速失败）。
- **事务与并发**：SQLite 写事务/锁 + 租约表（`relay_locks`）保证多任务互斥；PostgreSQL 使用原生原子更新与 advisory lock（配额、限流、租约、ETL 序列）。
- **时间**：业务日期按 `Asia/Shanghai`，时间戳统一 epoch 毫秒；Hibernate 旧库 timestamp 列兼容 epoch ms。
- **备份**：`GET /v1/admin/backup/sqlite` 在线快照并校验；`relay-infra/backups/pull_online_backup.py` 每日 00:00 拉取到沙箱外，保留最近 30 份并记录日志。
- **治理与保留**：管理审计 365 天、切换 180 天、流量 90/90/30 天、归档会话 90 天、快照 180 天等默认策略由治理任务清理（可配 0 为永久）；治理快照/归档校验自动执行并记录审计/运维事件。

## 4. 平台限制与已知风险

| 风险/限制 | 影响 | 规避/处置 |
|---|---|---|
| 平台分享域名关闭时缺 `sharecode` | 全部请求 403 HTML | 所有 URL 带 `sharecode`；分享完整链接 |
| 平台边缘 WAF | 请求体含 `<script>` 等触发 403，请求不进应用、指标/日志不可见 | 避免把敏感 HTML/JS/SQL 原文放进上下文（摘要/转义/落文件）；Codex 类工具新开会话；彻底规避需部署到自有域名/云主机 |
| 平台网关改写头 | `Authorization`/`X-API-Key` 被覆盖 | 用 `x-relay-api-key` 或 `?key=`；多设备配置脚本写对 URL |
| 平台实例重启/出站抖动 | 重启即触发每日检查；上游目录瞬时失败 | 2026-12-23 已加固：刷新失败保留目录、全失败保留名单、30 分钟单探重试；发布后需确认可用模型 |
| 沙箱本地 SQLite | 实例丢失/重置可能导致数据丢失 | 每日外部备份 + 管理员可手动下载；重要数据可评估迁移 PG/云数据库 |
| 平台 Secret 注入/可信代理缺失 | 配置依赖平台环境变量；`TRUST_PROXY` 默认 false 无法取真实客户端 IP | 环境变量只放必要配置并限制访问；真实 IP 需求需自建反代并配置 `TRUSTED_PROXY_CIDRS` |
| OpenRouter 免费额度（20 RPM / 1000 RPD） | 探测或对话过密会 429 | 每日 42 次常规探测；池空重试 30 分钟/单探；对话 429 按 `Retry-After` 退避 |

## 5. 监控、告警与常见故障

### 5.1 核心指标（`GET /actuator/prometheus`）

| 指标 | 关注点 |
|---|---|
| `relay_entry_requests_total` | 入站请求量（不含被平台边缘拦掉的请求） |
| `relay_chat_requests_total{result="true/false"}` | 聊天成功/失败量，失败率 |
| `relay_rate_limited_total` | 入口限流次数（与 `relay_alert_entry_rate_limit_rate` 对比） |
| `relay_upstream_attempts_total` / `relay_model_switches_total` | 上游尝试与模型切换频率 |
| `relay_upstream_queue_active` / `relay_upstream_queue_rejected_total` | 并发占用与排队拒绝 |
| `relay_model_health_probes_total{model,result}` | 每日/重试探测结果 |
| `relay_model_rate_limit_cooldown_total` | 上游 429 冷却写入 |
| `relay_alert_active` / `relay_alert_rate` | 应用内告警状态 |

### 5.2 应用内告警与巡检

- 告警评估器每 60 秒窗口 300 秒、最小样本 5 评估 5 类阈值（队列拒绝、入口限流、上游 429、切换率、上游错误率）；结果见 `GET /v1/admin/alerts`、`relay_alert_active/rate` 及运维事件。
- 每日巡检：`/actuator/info`（pid/uptime/rssMb）、`/v1/admin/models` 可用模型数、前一日备份文件与 `integrity_check`、`/v1/admin/governance` 快照/归档校验状态、当日 429/切换记录。

### 5.3 常见故障速查

| 现象 | 可能原因 | 排查 / 处置 |
|---|---|---|
| 403 HTML「链接不完整」 | URL 缺 `sharecode`（API/curl/客户端） | URL 补 `sharecode=<分享码>`；检查客户端 `models.json` 的 `key` 与 `sharecode` 是否都在 |
| 403 HTML「WAF拦截页面」 | 平台 WAF 命中请求体特征 | 清理会话上下文/新开会话；不把敏感原文入上下文；无法应用层关闭 |
| 401「API Key 无效/缺少/已停用/已过期」 | Key 错误、被停用/过期、未带 Key | 核对 `x-relay-api-key`/`?key=` 与 `apiKey`；管理端检查 Key 状态；修改后彻底重启客户端 |
| 404「会话不存在」 | `session_id` 过期/归档丢失或跨用户 | 去掉已失效 `session_id` 或新建会话；跨用户属预期隔离 |
| 429「API Key 当日额度不足」 | 日 token 配额用尽 | 管理端查看/调整 `PUT /v1/admin/quotas/{apiKeyId}` 或次日重置；核对 `quota_used/quota_limit` |
| 429「请求频率超过限制」（全局/IP/Key） | 触发 RPM 限流 | 按 `Retry-After` 退避；调整 Key 的 `rateLimitRpm` 或全局参数 |
| 429「上游限流」 | 上游免费模型 20 RPM/429 | 自动冷却并切换；若全候选限流稍后重试；观察 `upstream_429` 告警 |
| 503「暂无符合请求能力的可用免费模型」 | 候选为空（能力不匹配/无可用模型/冷却） | 查 `/v1/admin/models` `chinaAvailable/enabled/tools/reasoning`；检查 `tools/reasoning` 请求条件；等待每日/重试恢复或手动 `POST /v1/models/refresh` |
| 接口报错原因不明 / 模型反复复读 / 响应超时 | 需要定位具体错误码或退化/超时/空回复记录 | 查 `GET /v1/admin/failures?limit=50`：`degenerate_output`（复读中止）、`stream_timeout`（超过 `RELAY_STREAM_TIMEOUT_MS`）、`empty_response`（视觉空回复）、`chat_attempt`（上游错误码与状态）；对应模型健康分已置 0 |
| 503「全部候选免费模型均不可用」 | 候选尝试全部失败 | 查 `model_switches`、`/actuator/prometheus` 失败计数、上游错误；通常为上游临时故障，自动冷却切换 |
| 503「上游并发队列已满」 | 并发槽位（4）满，等待 200ms 超时 | 降低并发/错峰；观察 `relay_upstream_queue_rejected_total` |
| 400 `invalid_request`「上游请求无效」 | 请求参数/上下文超长/协议不兼容 | 看 message 中上游详情（截断 280 字符）；缩短上下文或调整参数 |
| 502/504 `upstream_error/timeout` | 上游连接失败/超时 | 自动切换与健康降分；若持续，检查出网和 OpenRouter 状态 |
| `/v1/models` 为空或只剩 2 个 GLM | 目录刷新失败（旧版本缺陷）或池全不可用 | 确认发布版本 ≥ `9621e69`；手动 `POST /v1/models/refresh`（需权限）；看 `/v1/admin/models` 与探测指标；新版失败会保留目录并 30 分钟重试 |
| 备份缺失 | 定时任务失败/磁盘问题 | 查 `relay-infra/backups/backup.log`；管理员手动下载 `/v1/admin/backup/sqlite` 并 `integrity_check` |

### 5.4 应急恢复动作

- **池空/全不可用**：优先等待 30 分钟重试；紧急时 `POST /v1/models/refresh`（管理员/有效 Key）→ 若仍无可用，检查上游 OpenRouter 状态；必要时通过 `POST /v1/admin/models/enable|disable`、`PUT /v1/admin/models/priority` 临时调整（写审计），事后恢复。
- **误配置**：回滚对应环境变量并重新发布；管理员禁用异常 Key（`/v1/admin/keys`）。
- **数据损坏**：停止写入 → 从最近沙箱外备份恢复（参考 runbook）→ 校验迁移版本/表计数后恢复服务。
- **整体回滚**：按 `docs/CUTOVER_ROLLBACK_RUNBOOK.md` 与 `scripts/cutover_drill.py` 演练流程回滚代码/模型配置并验证 §6 核心项。

## 6. 上线验收清单（发布后执行）

| 序号 | 检查项 | 方法 | 期望 |
|---|---|---|---|
| 1 | 运行时存活 | `GET /actuator/info?sharecode=...` | 200，新 pid，uptime 正常 |
| 2 | 健康检查 | `GET /actuator/health?sharecode=...` | 200 |
| 3 | 首页与文档 | `GET /?sharecode=...`、`/docs`、`/openapi.json` | 200；首页无真实 Key/分享码、无 `<script>` |
| 4 | 模型目录接口 | `GET /v1/models?sharecode=...&key=<Key>` | 200，返回非空可用模型 |
| 5 | 无鉴权拒绝 | 同上不带 `key` | 401 `unauthorized` |
| 6 | 缺分享码拒绝 | 不带 `sharecode` | 平台 403 HTML「链接不完整」 |
| 7 | 非流式聊天 | `POST /v1/chat/completions?sharecode=...&key=<Key>` | 200，`x_relay.model_used` 合理 |
| 8 | 流式聊天 | 同上 `stream=true` | 200 SSE 正常结束 |
| 9 | 兼容协议 | `/v1/responses`、`/v1/messages` 任一可用入口 | 200 或明确协议错误，不 500 |
| 10 | 管理端 | `GET /v1/admin/models`（ADMIN） | 200；当日可用集合与 `/v1/models` 一致 |
| 11 | 调度解释 | `GET /v1/admin/scheduling/explain` | 200，candidate 数 ≥1，selectedModel 非空 |
| 12 | 备份 | `GET /v1/admin/backup/sqlite` | 200 文件，`integrity_check=ok` |
| 13 | 每日探测 | `/actuator/prometheus` 探测计数增量 | 约 42 次后名单稳定，无全池清空 |
| 14 | 凭据不泄漏 | 首页/日志/审计抽查 | 无明文 Key、sharecode、密码 |

## 7. 变更记录

| 日期 | 变更 |
|---|---|
| 2026-12-23 | 初版：汇总上线条件、准备清单、发布验证、线上数据分层卡控（鉴权/限流/请求/会话/配额/调度/上游/落库/模型目录）、监控告警与故障速查；纳入 2026-12-23 模型池 503 加固（`9621e69`）。 |
