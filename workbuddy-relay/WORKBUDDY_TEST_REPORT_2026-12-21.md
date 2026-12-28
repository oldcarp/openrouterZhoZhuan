# WorkBuddy Relay 开发测试执行报告

- 日期：2026-12-21
- 代码目录：`workbuddy-relay/`
- 执行依据：`WORKBUDDY_DEV_TEST_CHECKLIST.md`（§0–§14）
- 关联文档：`README.md`、`DEVELOPMENT.md`、`../WORKBUDDY_REWRITE_PLAN.md`

## 1. 结论与上线建议

**上线建议：CONDITIONAL GO（仅限内部小流量试用）；生产正式放量 NO-GO。**

第二轮问题清单处理后（2026-12-21 下午），新增关闭：PostgreSQL 多实例并发/迁移/租约与额度/限流原子性已验证（Docker PostgreSQL 16），OpenAI SDK 兼容（含 `/v1/models` 标准信封与流式额度分片）、日志敏感信息脱敏、SQLite 在线备份/恢复流程与 CLI 脚本、本地并发/流取消/120 秒稳定性压测均通过；**自动化测试 59 passed（含 4 项真实 PostgreSQL 测试）**。第三轮进一步修复健康探测冷却、验证端口冲突退出，并在平台开启健康探测（详见第 9 节）。

剩余阻断项：

1. 平台网关覆盖客户端 `Authorization` 头；已用 `x-relay-api-key` 兼容头通过 OpenAI SDK 验证（`models.list` 200），标准仅 `Authorization` 的 SDK 在平台域名仍返回 401，需平台确认或客户端改用兼容头（WB-04）。
2. 生产 Secret 仍通过本地 git-ignored `.env` 进入发布目录，发布工具与本地清单无 Secret/环境变量配置项，未接入平台 Secret 注入（WB-08）。
3. SQLite 数据跨多次重发布保留且应用侧已提供备份脚本/自动恢复能力，但平台无持久化卷配置参数、无 SLA 与备份导出接口；沙箱回收/重建可能丢失数据（WB-09）。
4. 平台边缘代理 IP 不固定，缺可信代理 CIDR 或真实客户端 IP 头，暂不能启用 `TRUST_PROXY`（WB-06）。
5. 5 分钟级本地 soak 与平台探针已通过（平台 RSS 稳定、无重启）；30–60 分钟连续观察与平台实例 CPU/内存/磁盘配额仍待确认（WB-11）。

**第四轮已关闭的关键项**：WB-07 真实聊天/流式/平台 >60 秒 SSE（66.04s、1197 个事件、首事件 21.5s）已实测打通；平台 Python 版本确认为 3.11.1；中国区可用免费模型扩充至 6 个（WB-23）。

> 2026-12-21 18:45 补充（第六轮，§12）：修复 `RELAY_RUNTIME_MODE` 被静默忽略导致生产守卫从未生效的缺陷（WB-24）；在本机新建 `.env` 重新发布新实例并完成 40 分钟平台侧观察（WB-11 平台部分关闭）。

## 2. 实际部署信息（脱敏）

| 项 | 值 |
|---|---|
| 平台 | WorkBuddy 云应用（http-service，单端口） |
| 访问链接 | `https://openrouter-relay.app.workbuddy.host/?sharecode=...`（sharecode 不在此记录） |
| 发布根目录 | `workbuddy-relay/`（不含 `pom.xml` / Gradle） |
| 本地 Python | 3.13.14（`.venv`）；平台解释器版本未能从外部读取，待平台侧确认 ≥3.11 |
| 应用版本 | `0.1.0`（`/actuator/info`） |
| 端口 | 平台注入 `PORT`，默认 `8080`；应用 `0.0.0.0:$PORT` |
| 启动/安装命令 | `python -m pip install --no-cache-dir -r requirements.txt` / `python -m app` |
| 数据库 | 单实例 SQLite，`DATA_DIR=./data`，`RELAY_ALLOW_SQLITE_PRODUCTION=true` |
| 归档 | `local`（默认位于 `./data/governance-snapshots`） |
| 运行模式 | 最终部署为 `RELAY_RUNTIME_MODE=production`，生产守卫通过 |
| 持久化观察 | 同一沙箱多次重发布后，既有用户、API Key、刷新后的模型目录仍在（示例：GLM 快照名称保留） |
| 自动化测试 | **47 passed**（基线 26 + 新增 21），ruff 通过，compileall 通过，pip check 无破损依赖；第二轮扩展至 **57 passed**（含 4 项 PostgreSQL 测试，见第 8 节） |

## 3. 环境变量清单（仅名称与敏感标注）

| 变量 | 值/说明 |
|---|---|
| `OPENROUTER_API_KEY` | Secret，已注入（不记录明文；生产需改平台 Secret 注入） |
| `RELAY_ADMIN_USERNAME` | `admin` |
| `RELAY_RUNTIME_MODE` | `production` |
| `DATA_DIR` | `./data` |
| `RELAY_ALLOW_SQLITE_PRODUCTION` | `true`（单实例 SQLite 显式许可） |
| `RELAY_GOVERNANCE_ARCHIVE_MODE` | `local` |
| `RELAY_COMPAT_ANONYMOUS_LOOPBACK` | `false` |
| `RELAY_RATE_LIMIT_IP_RPM` | `60`（测试环境值；正式值需按容量确认） |
| `RELAY_RATE_LIMIT_GLOBAL_RPM` | `1000` |
| `RELAY_UPSTREAM_MAX_CONCURRENCY` | `4` |
| `RELAY_UPSTREAM_QUEUE_WAIT_MS` | `200` |
| `RELAY_BACKGROUND_TASKS_ENABLED` | `true` |
| `RELAY_REFRESH_ENABLED` / 间隔 | `true` / `86400s` |
| `RELAY_HEALTH_PROBE_ENABLED` | `false`（为避免消耗免费 RPM 临时关闭，正式需评估开启） |
| `TRUST_PROXY` | `false`（平台代理来源未确认前保持关闭） |
| `BUSINESS_TIMEZONE` | `Asia/Shanghai` |
| `DATABASE_URL` | 未配置（当前单实例 SQLite） |

## 4. 开发变更（本轮）

1. **凭证提取优先级**：WorkBuddy 网关会向内网注入 `Authorization: Bearer ...`，覆盖客户端原值。改为优先读取 `x-relay-api-key`、`x-api-key`、`api-key`、`x-goog-api-key`、查询参数 `key`，最后才读取 `Authorization`。新增回归测试。
2. **可信代理解析 XFF**：由“取最左值”改为“从右向左跳过可信代理后的首个不可信地址”，防止客户端伪造最左 `X-Forwarded-For` 绕过 IP 限流。新增单元测试。
3. **PostgreSQL 驱动改为可选依赖**：发布预检把 `requirements.txt` 中的 `psycopg`/`psycopg-binary` 判定为需要外部 PostgreSQL 而拒绝发布。已移至 `requirements-postgres.txt`（`-r requirements.txt` + `pip install -r requirements-postgres.txt` 启用 PG），`pyproject.toml` 增加 `postgres` 可选 extra；默认 SQLite 单实例发布不再被阻断。
4. **新增验收测试** `tests/integration/test_acceptance_checklist.py` 及配置失败矩阵测试，覆盖登录/吊销、显式与未知模型、能力过滤、会话隔离、额度递增、切换可见性、Retry-After 退避、5xx/超时/401、全失败 503、流中断槽位释放、归档清理边界、审计脱敏、Prometheus 指标族、全新建库与 0001→0002 升级。

## 5. 清单逐节结果

| 章节 | 结果 | 说明/证据 |
|---|---|---|
| §1 本地/CI 基线 | 通过 | ruff 通过；pytest **47 passed**；compileall 通过；pip check `No broken requirements found.`；版本：FastAPI 0.168.3、Uvicorn 0.58.0、httpx 0.29.0、SQLAlchemy 2.1.10、psycopg 3.3.10、bcrypt 5.1.0 |
| §2.1 构建/启动/进程 | 基本通过 | 发布成功，服务持续存活；`/actuator/health`=`{"status":"UP"}`，`/actuator/info` 返回 artifact/name/version，`/actuator/prometheus` 可访问。`/healthz` 被平台网关拦截，返回平台体 `{"code":200,"msg":"Health Checked","data":"Pod alive"}`，非应用 `{"status":"UP"}` |
| §2.2 持久化与数据库 | 部分通过 | SQLite 数据跨多次重发布保留；生产模式 + `RELAY_ALLOW_SQLITE_PRODUCTION=true` 启动成功；migration 多次重启幂等。平台持久卷 SLA/备份策略未确认；PostgreSQL 未接入 |
| §2.3 SSE 长连接与代理 | 未完成 | 本地受控 mock 端到端 SSE 通过（首包、增量、usage、`x_relay`、`[DONE]`）；平台 60 秒/300 秒及缓冲行为因真实上游 429 未能实测 |
| §2.4 转发头与客户端 IP | 部分通过 | 默认 `TRUST_PROXY=false`，伪造 XFF 不绕过限流（测试通过）。实测网关注入 54 字节 `Authorization`，`X-Forwarded-For` 为“客户端/多层代理/10.137.x 网关”链，`x-real-ip` 为网关地址；`TRUST_PROXY=true` 所需精确 CIDR 待平台提供 |
| §3.1 关键配置 | 通过（当前测试部署） | `RELAY_RUNTIME_MODE=production`、真实 Key、管理员、SQLite 显式许可、匿名回环关闭、归档 `local`、后台任务开启；健康探测已按第三轮开启（初始延迟 10s、间隔 300s、冷却 900s），平台已观测到探测指标 |
| §3.2 启动失败矩阵 | 大部分通过 | 11 类配置错误与非法端口自动化测试全部通过；错误信息不含 Secret。Windows 下“端口被占用”出现双绑定未失败，需在 Linux/平台侧复核；无数据库旧 Java 库拒绝启动测试通过 |
| §4 核心功能矩阵 | 通过（mock/自动化） | AUTH-01/02/03、KEY-01、MODEL-01/02、CHAT-01/02/03/04、SESSION-01/02、QUOTA-01、SWITCH-01、AUDIT-01、ARCHIVE-01/02、SWITCH-API、HEALTH-01 均有测试证据；实际进程 mock 端到端通过 |
| §5 故障注入与边界 | 基本通过 | 429 Retry-After、429 切换冷却、403 region_blocked、400/401 不重试、500/502/504 与超时切换、首包前切换、首包后中断不切换且释放槽位、全候选失败 503、队列满 503/恢复（单测）均通过；未做真实并发压测 |
| §6 数据库/迁移/生命周期 | 部分通过 | 全新库 11 张表、`0001_initial`+`0002_wp1_indexes`、仅 0001 旧库升级不丢数据且幂等、旧 Java 库拒绝、归档字段保留/续聊恢复、清理边界 `<=` 与 limit 上限保护、审计敏感键脱敏均通过；PostgreSQL 多实例 migration 未测 |
| §7 并发与多实例 | 部分通过 | 单实例共享槽位/租约/拒绝/释放有单测与流中断集成测试；真实 PostgreSQL 双实例并发、kill 接管、任务租约独占未执行 |
| §8 安全与权限 | 部分通过 | 匿名回环关闭、普通用户管理接口 403、无/错/吊销/过期 Key 401、审计脱敏、默认不信任 XFF、IP/全局限流与 `Retry-After` 生效、错误响应不泄露堆栈/SQL。缺口：Secret 仍在 `.env`；`/actuator/info`、`/actuator/prometheus` 凭分享链接可访问；Key 轮换流程未演练 |
| §9 可观测性与性能 | 部分通过 | 8 类必需指标均存在且随请求变化（自动化断言通过）；本地日志为结构化 JSON；平台日志不可读取；并发压测与 30–60 分钟稳定性未执行 |
| §10 客户端与真实上游冒烟 | 部分通过 | curl 全流程（注册→刷新→非流式故障切换→SSE→审计→指标）在受控 mock 下通过；`x_relay` 附加字段不影响标准字段解析；错误体状态码/code 稳定。真实上游：`GET /key` 200（剩余约 92.40），`GET /models` 444 个，`/v1/models/refresh` 200 保留 2 个中国区可用免费模型；真实非流式/流式因上游免费池 429（Decart 限流）返回受控 503/未成功，OpenAI SDK 未单独执行 |
| §11 发布观察与回滚 | 未执行 | 仅内部探测发布；未做数据库/归档备份、回滚版本准备、30 分钟观察 |
| §12 交付物 | 本报告 | 部署信息、变量清单、逐节结果、问题单、Go/No-Go 建议见本文 |

## 6. 问题单（建议按顺序处理）

| 编号 | 级别 | 状态 | 标题与说明 | 建议修复 |
|---|---|---|---|---|
| WB-01 | P0 | 已修复 | 网关注入 `Authorization` 导致所有 API Key 鉴权 401 | 已调整凭证优先级；部署验证 `x-relay-api-key` 可用 |
| WB-02 | P0 | 已修复 | 发布预检因 `psycopg` 依赖判定需外部 PostgreSQL 而拒绝发布 | 已拆分为 `requirements-postgres.txt` 可选依赖，默认 SQLite 发布成功 |
| WB-03 | P1 | 已修复 | 可信代理下 XFF 取最左值可被伪造 | 已改为从右往左跳过可信代理解析 |
| WB-04 | P0 | 已缓解（待平台确认） | 平台网关覆盖客户端 `Authorization`，仅用标准 Bearer 的 OpenAI SDK 在 WorkBuddy 域名下无法鉴权 | 客户端配置 `default_headers={"x-relay-api-key": "<key>"}`，已用 OpenAI SDK 在平台验证 `models.list` 200；标准 Authorization 仍 401（需平台确认是否可透传/关闭注入） |
| WB-05 | P1 | 待处理 | 平台网关拦截 `/healthz` 返回平台格式，与文档 `{"status":"UP"}` 不一致 | 监控改用 `/actuator/health` 或同步文档；平台健康检查保持 200 |
| WB-06 | P1 | 待处理 | 客户端真实 IP 未直接透传，`TRUST_PROXY=false` 下所有用户共享网关 IP 限流桶 | 向平台索取精确代理 CIDR/真实 IP 传递规范，再启用 `TRUST_PROXY=true` + `TRUSTED_PROXY_CIDRS` |
| WB-07 | P1 | 阻塞验证 | 真实 OpenRouter 免费池 429，真实聊天/SSE 成功链路及平台长连接行为未验证 | 待上游恢复后小流量复测非流式与流式；必要时用受控 mock 隧道测平台 SSE 60s/300s |
| WB-08 | P0 | 待处理 | 真实 Secret 通过本地 git-ignored `.env` 随源码上传，未使用平台 Secret 注入 | 确认平台环境变量/Secret 注入方式并移除 `.env` 上传；检查发布包与日志无 Secret |
| WB-09 | P0 | 待确认 | SQLite 数据跨重发布保留，但无持久化卷/备份 SLA 证据，沙箱回收可能丢数据 | 平台确认持久盘策略并建立备份；或改用外部托管 PostgreSQL（安装 `requirements-postgres.txt`） |
| WB-10 | P0 | 已验证通过（PG16） | PostgreSQL 并发迁移、双实例共享槽位、租约过期接管、额度与限流并发原子性 | 已用 Docker PostgreSQL 16 验证 4 项集成测试 + 双实例 HTTP 并发测试；发现并修复额度丢更新与限流超发竞态（WB-18/WB-19） |
| WB-11 | P1 | 部分完成 | 10/20/50 并发、100 流取消、120s soak 已完成（本地 mock）；30–60 分钟长稳与平台资源限制未知 | 本地结果见第 8 节；平台侧长稳待执行 |
| WB-12 | P2 | 未执行 | 健康探测在部署环境关闭 | 上游恢复/确认额度后开启并验证冷却与指标 |
| WB-13 | P1 | 部分完成 | SQLite 在线备份与恢复已自动化验证；平台备份、回滚版本、DNS/网关切换与 30 分钟观察未演练 | 按清单 §11 准备平台侧预案并留档 |
| WB-14 | P2 | 已核实 | `/actuator/info`、`/actuator/prometheus` 凭分享链接可访问；无分享 cookie 返回 403，根路径 404 | 当前由平台分享网关限制访问；正式上线确认网关策略或增加鉴权 |
| WB-15 | P3 | 观察 | Windows 下端口被占用未导致启动失败（双绑定），与 Linux 行为可能不同 | 在 Linux/WorkBuddy 复测；必要时启动前显式探测端口占用 |

## 7. 后续开发优先级（对应清单 §13）

1. WP-0 平台结论回写：已补充授权头、代理头、健康检查、持久化观察；待补平台 Secret、SSE 长连接与持久卷确认。
2. WP-1：启动失败矩阵、PostgreSQL 并发迁移/租约/额度/限流原子性已完成；日/小时流量统计、基础告警评估、运维事件尚未实现。
3. WP-2 协议兼容层（Responses/Anthropic/Gemini/Ollama/Azure）尚未开始。
4. WP-3～WP-5（调度规则与策略继承、治理快照/S3 归档、容量与校准实验）尚未开始。

## 8. 第二轮问题清单处理结果（2026-12-21 下午）

### 8.1 新增/修复问题单

| 编号 | 级别 | 状态 | 标题与处理 |
|---|---|---|---|
| WB-16 | P1 | 已修复 | `/v1/models` 返回裸数组（`[...]`），OpenAI SDK `models.list()` 解析报错 `'list' object has no attribute '_set_private_attributes'`。已改为标准信封 `{"object":"list","data":[...]}`；部署后实测 OpenAI SDK `models.list()` 返回 2 个模型 |
| WB-17 | P1 | 已修复 | 上游流式未返回 usage 分片时，`[DONE]` 前没有携带额度/`x_relay` 的收尾分片。已改为在 `[DONE]` 前补发 `choices: []` 兼容分片（含 `quota_used`/`quota_limit`），并始终输出 `[DONE]`；本地 OpenAI SDK 流式已验证 `quota_used=25` |
| WB-18 | P0 | 已修复 | 真实 PostgreSQL 并发记账出现唯一键冲突（IntegrityError）与丢更新（读改写竞态）。已改为原子 `UPDATE used_tokens = ...` + 冲突时嵌套事务插入回退；60 次并发记账结果精确为 180 tokens / 60 次请求 |
| WB-19 | P0 | 已修复 | 真实 PostgreSQL 并发限流超发（限额 5，20 并发实测放行 9 次）。PostgreSQL 增加按桶 `pg_advisory_xact_lock` 事务锁，SQLite 增加进程内锁串行化；修复后 20 并发精确放行 5 次 |
| WB-20 | P0（安全） | 已修复 | 实测访问日志含客户端 `?key=ork_...` 明文令牌（以及 Bearer/`sk-or-v1-` 模式）。已在 JSON 日志格式化层统一脱敏查询参数 key/token/sharecode、Bearer 与 `ork_`/`sk-or-v1-` 令牌；实测日志 `log_contains_token=False`、`log_contains_upstream_key=False`、`log_contains_query_token=False`，9/9 行为结构化 JSON |
| WB-21 | P2 | 观察 | 单实例 SQLite 本地 mock 压测吞吐约 14–15 RPS，并发从 10 升到 50 时 P95 从 0.88s 升至 4.68s（同步提交串行化影响）；正式容量需评估（可考虑 PostgreSQL、降低 SQLite 同步级别或减少每请求事务数） |

### 8.2 PostgreSQL 多实例验证（Docker PostgreSQL 16，端口 55432，临时库，测后清理）

- 并发迁移：两个进程/线程同时 `migrate()` 无报错，`schema_migrations` 精确为 `0001_initial` + `0002_wp1_indexes`，无重复建表。
- 租约与槽位：实例 A 持有租约时实例 B 获取失败；A 过期后 B 成功接管；双实例共享 `RELAY_UPSTREAM_MAX_CONCURRENCY=2` 时第三个槽位返回 503；槽位释放后可获取；结束后 `relay_locks` 无 `upstream:slot:%` 残留。
- 双实例 HTTP 实测（两个 Uvicorn 共用一个临时库 + 延迟 mock 上游）：注册/刷新后实例 B 立即可见 2 个模型；8 个并发请求分布到两个实例，2 个成功（两个实例各 1 个）、6 个在等待超时后返回 503；mock 记录上游最大在途 `max_active=2`，结束后两实例 `relay_upstream_queue_active=0`、`relay_locks` 槽位残留为 0。
- 测试已固化为 `tests/integration/test_postgres.py`（设置 `TEST_DATABASE_URL` 时运行，否则自动跳过）。

### 8.3 本地负载与稳定性（单实例 SQLite + 受控 mock 上游，测试后清理）

| 场景 | 结果 |
|---|---|
| 10 并发 × 100 请求 | 100/100 成功（200）；P50=605ms，P95=877ms，P99=1165ms；15.6 RPS |
| 20 并发 × 100 请求 | 100/100 成功；P50=1358ms，P95=1968ms，P99=2211ms；14.3 RPS |
| 50 并发 × 100 请求 | 100/100 成功；P50=2901ms，P95=4681ms，P99=5575ms；14.1 RPS |
| 100 条 SSE 流（取消 50 条首包后） | 100/100 HTTP 200；50 条完整流全部收到 `[DONE]`；无错误；`relay_upstream_queue_active=0`，`relay_locks` 槽位残留 0 |
| 120 秒短稳（并发 20 批） | 1740 请求全部 200；P95=1395ms；进程 RSS 4.4→4.4 MB（psutil 读数无增长趋势）；SQLite 文件 1.42 MB，合计会话 2139 条 |

### 8.4 客户端 SDK 与部署复验

- 本地 OpenAI Python SDK（3.74.1）：`models.list()` 成功、`chat.completions.create` 非流式返回 `pong` 且 `x_relay.quota_used=5`、流式返回 `tok0 tok1 tok2` 且 `quota_used=25`。
- WorkBuddy 部署复验（重新发布最新代码后）：`/actuator/health`=`{"status":"UP"}`，旧管理员和已签发 Key 仍有效（数据持久化再次验证），`/v1/models` 返回标准信封；OpenAI SDK 配置 `default_headers={"x-relay-api-key": ...}` + 分享 cookie 后 `models.list()` 返回 2 个模型；仅用标准 `Authorization` 的 SDK 仍返回 `AuthenticationError 401`（WB-04）。
- SQLite 在线备份/恢复：新增 `tests/integration/test_sqlite_backup.py`，使用 `sqlite3.Connection.backup()` 在线备份并 `PRAGMA integrity_check=ok`，恢复到新目录后原用户登录 200。
- 真实上游再次复测：`z-ai/glm-5.3:free` 直连仍为 429（Decart 临时限流），部署网关非流式仍返回受控 503；因此 WB-07、平台 SSE 60–300 秒与真实聊天成功链路仍待上游恢复后复测。
- 测试基线更新：`ruff` 通过、`pytest` **57 passed**（含 `TEST_DATABASE_URL` 下 4 项 PostgreSQL 测试；未设置时 53 passed + 4 skipped）、`compileall` 通过、`pip check` 无破损依赖。

### 8.5 仍未关闭事项

- WB-07 真实上游聊天/流式 200 与平台 SSE 长连接实测（上游 429 阻断）。
- WB-08 平台 Secret 注入与移除 `.env` 上传。
- WB-09 平台持久卷 SLA/备份策略确认。
- WB-06 平台可信代理 CIDR 与真实客户端 IP 透传规范。
- WB-11 剩余：平台侧 30–60 分钟长稳与平台实例资源限制实测。

## 9. 第三轮问题清单处理结果（2026-12-21 下午）

### 9.1 新增/修复与验证

| 编号 | 级别 | 状态 | 标题与处理 |
|---|---|---|---|
| WB-22 | P1 | 已修复 | 健康探测冷却误用 `models.updated_at`（模型刷新/启动也会更新），导致刚刷新或刚启动时探测被误跳过最长 15 分钟。新增 migration `0003_wp1_health_probe_timestamp` 为 `models` 增加 `last_probed_at`，刷新不再重置冷却、仅探测成功后记录探测时间；新增回归测试 `test_health_probe_cooldown_uses_last_probe_time_not_catalog_refresh` |
| WB-15 | P3 | 已验证 | Windows 下以独占方式占用 `0.0.0.0:18084` 后启动应用：进程退出码 3，日志含 `address already in use`/`10048`，错误输出不含测试密钥；端口冲突场景通过 |
| WB-13 | P1 | 进一步完成 | 新增 `scripts/backup_sqlite.py`（在线 `sqlite3.backup()`、`integrity_check`、保留份数轮转）与 `scripts/restore_sqlite.py`（备份完整性校验、无 `--yes` 拒绝覆盖、覆盖前自动保存 `.pre-restore-*.bak`、清理 `-wal/-shm`）；CLI 备份→恢复→登录测试通过 |
| WB-21 | P2 | 已缓解 | 新增 `RELAY_SQLITE_SYNCHRONOUS=FULL|NORMAL`（默认 `FULL` 保持最高持久性）。同环境 50 并发 100 请求基准：`FULL` 15.1 RPS / P95 3983ms，`NORMAL` 42.9 RPS / P95 1905ms（约 2.8 倍吞吐）；部署默认仍为 `FULL`，容量不足时可评估切换 `NORMAL`（WAL 模式下应用崩溃安全，仅极端断电可能丢失最后事务） |
| WB-12 | P2 | 已验证（平台） | 部署环境已开启 `RELAY_HEALTH_PROBE_ENABLED=true`（初始延迟 10s、间隔 300s、冷却 900s）。平台实测首次探测已执行：`relay_model_health_probes_total{model="z-ai/glm-5.3:free",result="false"} 1` 与 `~z-ai/glm-latest:free` 同；因上游 429 健康分降为 0（服务仍可用、候选不按健康分过滤）；重发布后 15 分钟冷却内不再重复探测，冷却跨重启生效 |
| WB-04 | P0 | 诊断闭环（待平台） | 重新检查平台传入的全部请求头：网关仅提供固定注入的 `Authorization`（长度 54、无客户端原值），不存在原始 Authorization 透传头；标准 Authorization SDK 在平台仍 401，`x-relay-api-key` 兼容头方案为当前唯一可行路径 |
| WB-06 | P1 | 诊断补充 | 平台传入链路示例：`X-Forwarded-For: <客户端自填>, 客户端出口IP, 客户端出口IP, <平台边缘代理>, 10.137.x.x`，`X-Real-IP` 为平台网关内网 IP；边缘代理公网 IP 会变化（已观察到 154.8.143.144、82.157.30.58），无法给出稳定 `TRUSTED_PROXY_CIDRS`，继续保持 `TRUST_PROXY=false`，需平台提供可信代理规范后再启用 |
| WB-07 | P1 | 仍阻塞 | 复测直连 `z-ai/glm-5.3:free` 与 `~z-ai/glm-latest:free` 仍为 429（Decart 上游限流），部署网关返回受控 503；真实聊天成功链路与平台 SSE 长连接仍待上游恢复 |

### 9.2 部署复验（第三轮重新发布后）

- WorkBuddy 云应用重新发布成功；`/actuator/health`=`{"status":"UP"}`；旧管理员登录 200、既有 Key 与刷新后的模型目录保留（既有 SQLite 库原地执行 `0003_wp1_health_probe_timestamp` 升级成功）。
- `/v1/models` 返回标准 OpenAI 信封；健康探测指标在平台可观测；测试基线更新为 **59 passed**（`TEST_DATABASE_URL` 下；未配置时 55 passed + 4 skipped），`ruff`、`compileall`、`pip check` 通过。
- 新增/变更文件：`app/migrations.py`、`app/db.py`、`app/models/service.py`、`app/maintenance.py`、`app/config.py`、`app/main.py`、`.env.example`、`scripts/backup_sqlite.py`、`scripts/restore_sqlite.py`、相应测试与文档。

### 9.3 仍待平台/外部条件

1. WB-07：上游 429 恢复后复测真实非流式/流式 200、平台 60/300 秒 SSE 与代理缓冲。
2. WB-08：平台 Secret/环境变量注入机制确认，发布包移除 `.env`。
3. WB-09：平台持久磁盘 SLA 与备份策略确认。
4. WB-06：平台可信代理 CIDR/真实 IP 透传规范。
5. WB-11：平台侧 30–60 分钟长稳与实例资源限制实测；健康探测开启后注意 15 分钟冷却与免费 RPM 预算。

## 10. 第四轮：剩余问题清单处理结果（2026-12-21 15:00–15:15）

### 10.1 可立即处理项已闭环

| 编号 | 状态 | 结果与证据 |
|---|---|---|
| WB-07 | **已关闭（真实上游成功）** | 扩大中国区可用免费模型白名单后，平台刷新返回 6 个模型：`z-ai/glm-5.3:free`、`nvidia/nemotron-3.5-super-vl:free`、`nvidia/nemotron-3.5-lightning:free`、`~z-ai/glm-latest:free`、`~recursive/flint-latest:free`、`recursive/flint-v1.1:free`。真实非流式：HTTP 200，20.15s，自动切换至 `nvidia/nemotron-3.5-lightning:free`，`switched=true`、`quota_used=88`。真实流式短请求：200 `text/event-stream`，27 事件、`[DONE]`、`x_relay`、额度 176。真实长流 1：42.0s、648 事件、`[DONE]`、正文 2688 字符；真实长流 2：**66.04s、1197 个 SSE 事件、首事件 21.50s、正文 6516 字符、`[DONE]`、`quota_used=4354`**，证明平台未整包缓冲、长连接可保持 >60 秒 |
| WB-23 | **已修复** | 中国区可用规则原仅含 `z-ai/`、`~z-ai/`，误排除实测在本网络返回 200 的 NVIDIA Nemotron 3.5（lightning / super-vl）与 Recursive Flint；已新增 `CHINA_AVAILABLE_MODEL_IDS` / `CHINA_AVAILABLE_PREFIXES` 白名单并补测试；`google/gemma-*`（429）与降级的 `nvidia/nemotron-3-ultra-*`（400）仍排除 |
| 平台信息补全 | 已读取 | `/actuator/info` 新增 `runtime` 字段；平台实测 `python=3.11.1`、`implementation=CPython`、`system=Linux`、`pid=10856`、`rssMb=83.73`（首次读取） |
| WB-11（部分/已扩展） | 已完成 5 分钟级验证 | 本地 5 分钟 soak：**4456 请求全部 200**，14.85 RPS，P50=644ms / P95=944ms / P99=1437ms，`relay_locks` 槽位残留 0，会话 4456 条，SQLite 2.25MB，RSS 4.4→4.5MB 无增长；平台侧 5 分钟探针（19 次采样）：`/actuator/health`、`/actuator/info` 全部 200，PID 保持 10856，uptime 327.8→615.2s，RSS 稳定 89.18MB，外部往返延迟 533–1849ms。30–60 分钟连续观察与平台实例 CPU/内存/磁盘配额仍需平台侧配合或预约更长观察窗口 |

### 10.2 不能仅靠应用侧立即关闭的项（需平台能力或外部资源）

> 2026-12-21 下午补充（第五轮）：WB-09 已在本机闲置设备配置外部 PostgreSQL 16.10 并完成真实 PG 验证（§11.1）；WB-11 已完成 40 分钟本地长稳（§11.2）。两者剩余的“云沙箱公网可达 / 平台侧观察”仍需平台能力，逐项状态见 §11.3。

| 编号 | 卡点结论（已核查） | 需要的帮助/可执行下一步 |
|---|---|---|
| WB-08 | 本地发布清单（`.workbuddy/applications.yaml`、`.genie` 标记）与发布工具参数均只有应用标识/名称/启动命令等，没有环境变量或 Secret 配置项；上传源码时 `.env` 只能随发布包进入沙箱。已确认 `.env` 被 `.gitignore` 忽略、未进入 Git/日志/报告/测试 | 需要 WorkBuddy 提供“发布应用 Secret/环境变量”配置入口（或运行时可挂载的 Secret 文件）；平台提供后即可删除 `.env` 并轮换密钥。当前替代：保持 `.env` 仅存在于本机、权限收紧、定期轮换密钥，不作为正式生产方案 |
| WB-09 | 发布工具没有持久化卷/挂载参数；本沙箱多次重发布数据仍在，但第三方部署经验与平台定位均为试用环境、不承诺常驻 SLA，沙箱回收/重建可能丢失数据；应用内 `scripts/backup_sqlite.py` 备份仍在同一沙箱磁盘，无法防沙箱级丢失 | 需要平台确认/提供持久化磁盘 SLA 与备份导出接口，或提供可访问的外部托管 PostgreSQL（应用已支持 PostgreSQL，但默认包因平台预检未包含 `psycopg`，需平台允许安装 `requirements-postgres.txt` 或提供数据库连接注入）；在此之前只能按内部试用环境定位并定期导出备份到沙箱外 |
| WB-06 | 平台边缘代理公网 IP 会变化（已见 `154.8.143.144`、`82.157.30.58`），无客户端真实 IP 专用头；`X-Forwarded-For` 最左值可被客户端伪造，不能直接信任 | 需要平台提供可信代理 CIDR 列表或经校验的真实客户端 IP 头（并说明优先级/跳数）；拿到后配置 `TRUST_PROXY=true` + `TRUSTED_PROXY_CIDRS` 即可生效，目前保持 `false` 避免伪造绕过 |
| WB-11（剩余） | 30–60 分钟连续观察需真实时间跨度；平台实例 CPU/内存/磁盘限额无法从应用外部读取，只能读应用进程 RSS | 可预约/安排 30–60 分钟 monitoring（平台探针 + 本地 soak 均可加长），并向平台确认实例资源配额；如需我可继续后台启动 30–60 分钟观察任务 |
| WB-04（补充） | 再次确认网关仅注入固定 `Authorization`，无原始值透传 | 需要平台允许透传/关闭 Authorization 注入，或接受客户端使用 `x-relay-api-key` 兼容头 |

### 10.3 本轮新增/变更与当前基线

- 代码：`app/models/service.py` 扩充中国区可用模型白名单；`app/api/health.py` 增加 `runtime` 运行信息；新增/更新测试。
- 测试：`ruff`、`compileall`、`pip check` 通过；`pytest` **60 passed**（含真实 PostgreSQL 4 项；未设置 `TEST_DATABASE_URL` 时 56 passed + 4 skipped）。
- 部署：最新代码已发布，旧用户/Key/模型数据保留；`/actuator/info` 可读平台 Python 3.11.1；真实非流式/流式/长流均返回 200。
- 上线建议更新：真实聊天、流式与平台超 60 秒 SSE 已打通，应用侧功能基本就绪；**正式生产仍为 NO-GO**，仅余平台级 Secret 注入、持久化/备份 SLA、代理真实 IP、30–60 分钟长稳与配额确认。完成平台侧对接后可升级为正式 GO。

## 11. 第五轮：闲置设备外部资源（本机外部 PostgreSQL + 40 分钟长稳）

- 执行时间：2026-12-21 16:30–17:25
- 执行机：另一台闲置 Windows 设备（Python 3.13.14，16 逻辑核；非 WorkBuddy 云沙箱）
- 代码目录：`D:/WeiXiaoChengXv/中转/openrouterZhoZhuan/workbuddy-relay`（未改动代码）
- 外部资源目录：`D:/WeiXiaoChengXv/relay-infra/`（在 Git 仓库之外，不随源码提交）

### 11.1 已配置的外部资源：便携版 PostgreSQL 16.10（WB-09 应用侧已验证，公网可达仍待平台）

| 项 | 值 |
|---|---|
| 版本/形态 | PostgreSQL 16.10（EDB Windows x64 便携 zip，免安装、免管理员） |
| 位置 | `D:/WeiXiaoChengXv/relay-infra/postgresql/`（`pgsql/` 二进制、`pgdata/` 数据、`pg.log`、`initdb.log`） |
| 监听 | 仅回环：`127.0.0.1:55432` / `[::1]:55432` |
| 认证/编码 | `scram-sha-256`、UTF8、`--locale=C`、`max_connections=100` |
| 角色 | `relay_admin`（超级用户，仅用于 `TEST_DATABASE_URL` 建/删临时测试库）；`relay_app`（仅 LOGIN、`relay` 库 owner、无 SUPERUSER/CREATEDB，应用 `DATABASE_URL` 使用） |
| 凭据 | 仅存 `D:/WeiXiaoChengXv/relay-infra/relay-pg.env`（本机、仓库外；未写入代码、报告、日志） |
| 运维 | `pg_ctl -D <pgdata> start|status|stop -m fast`；说明见 `D:/WeiXiaoChengXv/relay-infra/README.md` |

验证结果（本机真实 PostgreSQL 16.10）：

- 基线复核（无 PG）：`ruff` 通过、`compileall` 通过、`pip check` 无破损依赖、`pytest` 56 passed + 4 skipped。
- `TEST_DATABASE_URL` 指向本机 PG：`pytest` **60 passed / 18.09s**（`tests/integration/test_postgres.py` 4 项真实 PG 并发迁移、租约接管、共享槽位、额度/限流原子性全部通过）。
- 生产模式 + `DATABASE_URL=postgresql+psycopg://relay_app:***@127.0.0.1:55432/relay` 冒烟：`/actuator/health`=`{"status":"UP"}`、注册管理员 200、`/v1/admin/models` 200、`/v1/models` 2 个；`schema_migrations` = `0001_initial`/`0002_wp1_indexes`/`0003_wp1_health_probe_timestamp`，11 张表、1 用户、2 模型；进程重启后再次启动成功、管理员登录 200（迁移幂等、数据保留）；PG `stop -m fast` → `start` 后数据保留（同上 3 条 migration、1 用户）。

**未关闭部分（需平台能力/网络条件）**：本机为家庭宽带（内网 IPv4 `192.168.0.100` + 全局 IPv6 `2408:824e:...`），当前用户**无管理员权限**，Windows 防火墙三个配置文件均启用且默认拦截入站（Public 还有 Python 入站 Block 规则），路由器侧不可控；免费无账号 TCP 隧道（serveo）实测远程端口转发被拒（`remote port forwarding failed`）。因此该 PG 目前**只监听回环**，WorkBuddy 云沙箱无法直连；且发布预检仍拒绝 `requirements.txt` 含 `psycopg`。云应用要真正切到外部 PG，需要其一：① 公网可达的托管 PostgreSQL（如腾讯云 PostgreSQL/Supabase）+ 平台可注入 `DATABASE_URL`（WB-08）；② 平台允许发布时额外安装 `requirements-postgres.txt`（未验证）+ 本机取得管理员权限做防火墙放行/路由映射或稳定隧道（且云沙箱需具备 IPv6 出口，未验证）。

### 11.2 40 分钟长稳 soak（WB-11 本地部分已关闭）

- 脚本：`D:/WeiXiaoChengXv/relay-infra/soak/soak.py`（受控 mock 上游 `127.0.0.1:19090`，不消耗真实 OpenRouter 额度）
- 配置对齐平台部署：`RELAY_RUNTIME_MODE=production`、单实例 SQLite、`RELAY_SQLITE_SYNCHRONOUS=FULL`、`RELAY_ALLOW_SQLITE_PRODUCTION=true`、本地归档；并发 20、约 10% SSE 流式（每 10 个请求 1 个 stream）、`model=auto`
- 结果文件：`D:/WeiXiaoChengXv/relay-infra/soak/results/soak-20261221-164247.json`

| 指标 | 结果 |
|---|---|
| 时长 | 2401.3 秒（40 分 01 秒），20 次 2 分钟采样 |
| 请求 | **93,060 全部 200**；`relay_entry_requests_total`=93060、`relay_chat_requests_total{result="true"}`=93060、`relay_upstream_attempts_total{model="z-ai/glm-5.3:free",result="true"}`=93060 |
| 吞吐 | 38.75 RPS |
| 延迟 | P50=476.0ms、P95=868.2ms、P99=1144.7ms、Mean=515.8ms、Max=2356.4ms |
| 错误/限流 | HTTP 非 200=0，异常=0；`relay_rate_limited_total`=0、`relay_upstream_queue_rejected_total`=0；relay 日志 0 字节（LOG_LEVEL=WARNING，无 ERROR/Traceback） |
| 槽位 | 运行中 `relay_locks` 槽位锁 9–16 个（并发在途），结束时 `upstream:slot:%` 残留 **0**、`relay_locks` 总行数 0 |
| 内存 | 实际 relay 进程 RSS 86.89–90.21MB（首采 88.05 → 末采 89.44），无单调增长 |
| 数据 | 会话 93,060 条；SQLite 主库 40.26MB + WAL 4.09MB；归档表 0 |

**未关闭部分**：平台侧 30–60 分钟连续观察仍缺部署分享链接（本机无发布记录/分享码，无法连平台实例采样）；平台实例 CPU/内存/磁盘配额仍只能由平台确认。

### 11.3 §10.2 各项当前状态（第五轮后）

| 编号 | 第五轮前 | 第五轮后 | 说明 |
|---|---|---|---|
| WB-08 | 待平台 | 待平台（已核对工具 schema） | `workbuddy_sites_deploy` 参数只有 directory/language/port/installCmd/startCmd/entryHtml/appName/domainPrefix/appId/userAskedToPublish，无任何 env/secret 字段；仅平台托管环境变量/Secret 入口可解。另见第三方 WorkBuddy 部署文档提到“托管服务环境变量由平台提供”，需在 WorkBuddy 应用面板/平台侧确认入口 |
| WB-09 | 待平台 | **部分关闭** | 外部 PostgreSQL 16.10 已在本机配好并通过 60 项测试 + 生产模式启动/重启冒烟（§11.1）；公网可达性受本机无管理员权限/防火墙/家宽 NAT 限制，云沙箱直连仍需托管云库或平台放行 |
| WB-06 | 待平台 | 待平台 | 仍缺平台可信代理 CIDR/真实客户端 IP 规范，`TRUST_PROXY=false` 保持不变 |
| WB-11 | 部分完成 | **本地部分关闭** | 40 分钟 soak 93,060 请求全部 200、RSS 稳定、槽位残留 0（§11.2）；平台侧 30–60 分钟观察待提供分享链接/平台监控 |
| WB-04 | 待平台 | 待平台 | 平台网关注入 `Authorization` 不变，兼容头 `x-relay-api-key` 继续有效 |

第五轮未改动仓库代码；本机 `.venv` 与 `relay-infra/` 均在 Git 仓库外。

## 12. 第六轮：配置守卫修复 + 重新发布 + 平台侧 40 分钟连续观察（2026-12-21 18:00–18:45）

### 12.1 新发现问题并修复：`RELAY_RUNTIME_MODE` 被静默忽略（WB-24，P0 配置守卫）

- 现象：`Settings.runtime_mode` 字段没有别名，pydantic-settings 只匹配字段名派生的 `RUNTIME_MODE`；文档、`.env.example` 与历史部署使用的 `RELAY_RUNTIME_MODE` 被 `extra="ignore"` 丢弃。实测 `RELAY_RUNTIME_MODE=production` 时 `Settings().runtime_mode == "development"`，`validate_production()` 直接 return——**此前所有“生产模式”部署实际上都在 development 模式运行，生产守卫从未生效**（单元测试都用 `Settings(runtime_mode="production")` 关键字参数构造，因此没有暴露）。
- 修复：`app/config.py` 给 `runtime_mode` 增加 `validation_alias=AliasChoices("RELAY_RUNTIME_MODE", "RUNTIME_MODE")` 且 `validate_by_name=True`（两种写法与关键字参数都生效）；`tests/unit/test_config.py` 增加回归测试 `test_relay_runtime_mode_env_activates_production_guard`。
- 验证：`ruff` 通过、`compileall` 通过、`pip check` 无破损依赖；配本机 PG `TEST_DATABASE_URL` 后 `pytest` **61 passed / 20.98s**（未配 PG 为 57 passed + 4 skipped / 14.65s）；`Settings()` 读取 `.env` 得 `runtime_mode=production`，`validate_production()` 通过。

### 12.2 重新发布（本机新建应用实例）

- 密钥来源：从资料库 `APIKEY.xlsx`（drive 节点 `IRYoQYrUd0eqglsIvzMmeR`）读取真实 `OPENROUTER_API_KEY`（长度 73），只写入本机 git-ignored 的 `workbuddy-relay/.env`，未回显/未入库；`GET https://openrouter.ai/api/v1/key` 校验 200（`limit_remaining=92.401466071`）。
- 发布参数：目录 `workbuddy-relay/`（python，port 8080，`python -m pip install --no-cache-dir -r requirements.txt` / `python -m app`）；新应用域名 `https://openrouter-relay-54907.app.workbuddy.host/`（sharecode 按惯例不记录，存本机 `relay-infra/monitor/share.txt`）；`verified=true`，http-service；本机无旧发布记录，因此是**新应用**（旧应用 `openrouter-relay.app.workbuddy.host` 未受影响）。
- 部署后冒烟（经分享 cookie）：
  - `/actuator/health` 200 `{"status":"UP"}`；`/actuator/info`：Python 3.11.1 / Linux / pid 4152 / rssMb 85.28。
  - 注册管理员 200；`POST /v1/models/refresh` 200（1.3s）返回 **6 个**中国区可用免费模型（`z-ai/glm-5.3:free`、`nvidia/nemotron-3.5-super-vl:free`、`nvidia/nemotron-3.5-lightning:free`、`~z-ai/glm-latest:free`、`~recursive/flint-latest:free`、`recursive/flint-v1.1:free`）；`/v1/models`、`/v1/admin/models` 200。
  - 真实非流式 `model=auto`：200，17.5s，自动切换至 `nvidia/nemotron-3.5-lightning:free`（`switched=true`、`quota_used=56`）；Prometheus：`relay_entry_requests_total=1`、`relay_chat_requests_total{result="true"}=1`，上游尝试 glm-5.3 / ~glm-latest 各 2 次 false、nemotron-lightning 1 次 true；健康探测首轮 glm 两模型 false。

### 12.3 平台侧 40 分钟连续观察（WB-11 平台部分关闭）

- 方式：`relay-infra/monitor/monitor.py`，经分享 cookie 每 30 秒轮询 `/actuator/health`、`/actuator/info`、`/actuator/prometheus`，共 40 分钟（2400s，77 次采样）；结果 `relay-infra/monitor/results/monitor-20261221-180211.jsonl` / `-summary.json`。

| 指标 | 结果 |
|---|---|
| 可用性 | health 200 **77/77**、info 200 **77/77**，异常 0 |
| 进程 | 单一 PID **4152** 全程未变（无重启）；uptime 62.4s → 2443.7s（连续增长，与 40 分钟观察窗吻合） |
| 内存 | RSS **89.79MB**（77 次采样 min=max=mean=89.79，零增长） |
| 响应延迟 | health：P50 409.7ms / P95 1420.2ms / Max 16454.4ms（仅 1 次 >2s 的瞬时网络抖动，仍返回 200；同轮 info 180.7ms）；info：P50 279.7ms / P95 316.3ms / Max 351.6ms |
| 后台探测 | 40 分钟内 6 个模型各完成 3 轮健康探测：`z-ai/glm-5.3:free`、`~z-ai/glm-latest:free` false×3（429 限流）；nemotron-3.5-super-vl / lightning、~recursive/flint-latest、recursive/flint-v1.1 true×3，冷却与周期正常 |
| 业务计数 | `relay_entry_requests_total=1`、`relay_chat_requests_total{result="true"}=1`、`relay_upstream_queue_active=0`、`relay_upstream_queue_rejected_total=0`、`relay_rate_limited_total=0` |
| 平台信息 | Python 3.11.1 / Linux（`/actuator/info`） |

### 12.4 CloudBase / 免费数据库替代核查（对应“PG 的作用与替代”）

- CloudBase 连接器当前**已登录**（账号级，`ap-shanghai`），但账号下**尚无任何 CloudBase 环境**（`env_status=NONE`，`DescribeEnvs` 返回 `user not exist`；需在控制台开通免费体验环境/服务授权，工具无法代开）。
- 即使开通：CloudBase PG 的共享型（SHARED）只支持 SDK/HTTP 网关访问、不暴露 psycopg 直连端口；独享型（DEDICATED）才有 TCP 端点但是 VPC 私网 host（给同 VPC 云托管/云函数用）。因此 CloudBase PG 不能直接当 `DATABASE_URL` 给本应用的 SQLAlchemy+psycopg 使用。
- PostgreSQL 在本项目承担：11 张业务表持久化 + 跨实例协调（`pg_advisory_xact_lock` 限流桶事务锁、原子额度记账、`relay_locks` 共享槽位/后台任务租约）。代码仅支持 SQLite 与 PostgreSQL 两种方言，其他数据库（MySQL/MongoDB/Redis/CloudBase 文档库等）不可零改动替换；可零改动的免费替代仅限“PostgreSQL 兼容托管库”（Supabase/Neon/Aiven 免费套餐等），还需沙箱可公网直连 + 允许安装 `requirements-postgres.txt`（未验证）+ 连接串注入（WB-08）。单实例试用继续用 SQLite 即可。

### 12.5 当前状态小结（第六轮后）

- 测试基线：**61 passed**（配 PG）/ 57 passed + 4 skipped（无 PG）；ruff / compileall / pip check 通过。
- WB-24 已修复（配置守卫生效）；WB-11 平台侧 40 分钟观察已完成（新实例）；WB-09 仍为部分关闭（本机 PG 已验证但公网不可达 / CloudBase 无环境且形态不匹配）；WB-08 / WB-06 / WB-04 仍待平台能力。
- 仓库改动：`app/config.py`、`tests/unit/test_config.py`、`README.md`、`DEVELOPMENT.md`、`WORKBUDDY_TEST_REPORT_2026-12-21.md`；本机新增 `workbuddy-relay/.env`（git-ignored）与 `relay-infra/monitor/`。

## 13. 第七轮：新实例收尾演练 + WP-1 收尾开发与重新发布（2026-12-21 18:50–19:15）

### 13.1 新实例收尾演练（全部通过）

| 项 | 结果 |
|---|---|
| 真实 SSE 流式 | HTTP 200 `text/event-stream`，9.86s，首事件 9.16s，26 个事件，`[DONE]`，`x_relay.switched=true`（切到 `nvidia/nemotron-3.5-lightning:free`），`quota_used=144`；reasoning 模型小 `max_tokens` 正文 0 字符属正常 |
| API Key 轮换 | 创建 `rotation-drill` 新 Key 200 → 新 Key 调 `/v1/models` 200 → 吊销旧 Key 200 → 旧 Key 401、新 Key 200；凭据已轮换保存，旧凭据备份于本机 `relay-infra/monitor/admin_creds.revoked-old.json` |
| SQLite 备份/恢复 CLI | 对 40 分钟 soak 库演练：`backup_sqlite.py` ok（40.26MB）→ `restore_sqlite.py --yes` ok；源库/恢复库 `sessions` 均 93,060、migrations=3、`integrity_check=ok` |

### 13.2 WP-1 收尾开发（应用内告警 / 运维事件 / 运营日指标）

- migration **0004_wp1_operations_metrics**：新增 `operational_events`、`operational_metrics_daily` 两张表及索引；旧库（0001/0003）原地升级与全链路升级测试通过。
- 应用内告警 `app/alerts.py`：默认 60s 周期 / 30s 初始延迟 / 300s 滑动窗口 / 最小样本 5；5 条告警 `queue_rejection_rate`、`entry_rate_limit_rate`、`upstream_429_rate`、`model_switch_rate`、`upstream_error_rate`，阈值 `RELAY_ALERT_*` 可配；`GET /v1/admin/alerts` 返回 `last_evaluated_at` + 5 条状态；新增 Prometheus 指标 `relay_alert_active{alert}`、`relay_alert_rate{alert}`、`relay_model_rate_limit_cooldown_total`（与 `ops/monitoring/alerts.yml` 的 `RelayApplicationAlertActive` 等规则对齐）。
- 运维事件：`POST /v1/admin/operations/events`、`GET /v1/admin/operations/events/summary?days=`（eventType/status 小写 token 校验、status ∈ success/degraded/warning/failed、occurredAt 不晚于当前 5 分钟、details ≤ 16KB、按类型/状态汇总 + failureRate）。
- 运营日指标：10 项计数（entry_requests / rate_limited / queue_rejected / chat_requests / chat_failures / upstream_attempts / upstream_failures / switches / cooldowns / backoffs）进程内累加，后台每 15s 批量落库（退出兜底 flush），`GET /v1/admin/operations/metrics?days=` 汇总并计算 6 项比率；已接入 chat 入口、限流器、队列闸门、relay 上游尝试/切换与 429 冷却/退避路径。
- 测试：**65 passed**（配本机 PostgreSQL，含 4 项 PG 集成测试与新 `test_wp1_operations_alerts.py` 4 项）/ 61 passed + 4 skipped（无 PG）；ruff、compileall、pip check 通过。

### 13.3 重新发布与线上验证（同一应用/同一分享链接）

- 重新发布成功（`verified=true`）；重启后数据保留：6 个模型目录仍在、管理员登录 200（SQLite 原地执行 0004 成功）。
- `GET /v1/admin/alerts` 200：`last_evaluated_at=1797850563402`，5 条告警均已评估（`evaluatedAtEpochMilli>0`），无激活告警。
- `POST /v1/admin/operations/events` 200（`deploy.verify` success，id=1）；`events/summary?days=7` 返回 `total=1`、`byType={"deploy.verify":1}`；`operations/metrics?days=1` 正常返回字段与比率。
- `/actuator/prometheus` 已包含 `relay_alert_active`、`relay_alert_rate`、`relay_model_rate_limit_cooldown_total` 等全部新旧指标；Python 3.11.1 / Linux / 新 PID 15623。

### 13.4 剩余待办（第七轮后）

- 平台能力项不变：WB-08（Secret 注入）、WB-06（可信代理/真实 IP）、WB-04（Authorization 透传）、WB-09 的云沙箱可达托管 PG。
- 路线图剩余：WP-2 协议兼容层、WP-3 调度策略与治理、WP-4 数据治理/快照/S3 归档、WP-5 容量与校准、WP-6 旧数据 ETL、WP-7 正式切换演练（WP-1 收尾项已在本轮补齐）。

## 14. 第八轮：遗留问题整改 + 开启云服务（2026-12-21 19:05–19:15）

### 14.1 已完成的问题整改

| 问题 | 处理 |
|---|---|
| 新实例管理员使用注册脚本里的测试口令 | 新增 `POST /v1/auth/password`（登录用户凭旧密码改密，新密码 ≥8 位且 ≤72 字节，写 `user.password.change` 审计）；线上改密完成：旧口令登录 **401**、新口令登录 **200**，新口令只存本机 `relay-infra/monitor/admin_creds.json`（不写入报告/仓库/日志） |
| 平台 SQLite 备份留在同一沙箱磁盘，无法防沙箱级丢失（WB-09 风险） | 新增 `GET /v1/admin/backup/sqlite`（仅管理员；`sqlite3.Connection.backup()` 在线快照 + `integrity_check` + `backup.download` 审计；外部数据库模式返回 400）；线上已拉取首份沙箱外备份 `relay-infra/backups/relay-20261221-190914.db`（integrity=ok；users=1、api_keys=2、models=6、sessions=2、management_audit=4、operational_events=1、migrations=0001→0004） |
| WB-05 文档不一致 / 官方资料核对 | 官网《云服务》确认高级版=50 个可开应用、150,000 资源点/月；云服务数据库经前端 SDK/HTTP API + RLS 访问、按资源点计费，不是 psycopg 直连的 PostgreSQL；官方《部署》给出 CloudBase、腾讯云 Lighthouse 等可自管环境变量/数据库/代理的生产级部署方式（轻量发布沙箱不提供这些） |
| 测试与基线 | `pytest` **67 passed**（配本机 PG）/ 63 passed + 4 skipped（无 PG）；ruff、compileall、pip check 通过；重新发布后 `/actuator/info` pid 3640、新接口线上验证通过 |

### 14.2 云服务开启结果（应用：OpenRouter 中转 / `wbapp_cFEbCOxmm5O7ArGVz2Vbdv`）

- `workbuddy_cloud_service activate`（reuse 该应用）：`activated=true`、`lifecycleState=active`、`billingStatus=normal`、`provisionStatus=assigned`；`reusedExisting=true`。
- `publicConfig`：`resourceId=wbcs_S9bT5svjiTfVR3KtR5TGZF`、`endpoint=https://openrouter-relay-54907.app.workbuddy.host`、`oauthRelayBaseUrl=https://www.workbuddy.cn/v2/as/genie-baas/oauth`（`publishableKey` 为公开值，不写入报告）。
- inspect 显示云服务 LLM 亦为启用状态（`accessMode=anonymous`，`followMode=authenticated`，默认模型 19 个，未授权额外模型）；当前应用未编写任何云服务 SDK 调用，云数据库为空，不消耗资源点。
- 说明：云服务是「应用级」托管后端（数据库/认证/存储/LLM），与中转服务自身 SQLite/PG 数据层相互独立；开启不影响现有 `/v1/**` 与 SQLite 数据。

## 15. 第九轮：WP-2 协议兼容层实现与上线（2026-12-21 晚）

### 15.1 实现内容

- 新增 `app/compat.py`（协议转换、响应/事件合成）、`app/api/compat.py`（路由、鉴权与协议级错误包装），对齐旧 Java `OpenAiCompatibilityController` / `AnthropicCompatibilityController` / `GeminiCompatibilityController` / `OllamaCompatibilityController` / `ProtocolChatBridge`：

| 协议 | 路由 | 关键行为 |
|---|---|---|
| OpenAI Responses | `POST /v1/responses` | `instructions`/`input`（字符串或块数组）、`function_call`/`function_call_output`、`tools`、`previous_response_id`（`resp_<session_id>` 续接会话）、`max_output_tokens`；事件流 `response.created/in_progress/output_item.*/content_part.*/output_text.*/completed`；输出 `object=response`、`output_text`、`usage`、`x_relay` |
| OpenAI Legacy | `POST /v1/completions` | `prompt`（字符串/数组）、`text_completion` 响应；`stream=true` 单 chunk + `data: [DONE]` |
| Azure 别名 | `/openai/deployments/{deployment}/chat/completions\|completions\|responses` | deployment 作为默认模型名；chat 走原生增量 SSE |
| Anthropic Messages | `POST /v1/messages` | `x-api-key`/Bearer 等统一鉴权；system 文本/块、text/image/tool_use/tool_result、`input_schema` 工具；`stop_reason`（`max_tokens`/`tool_use`/`end_turn`）；事件流 `message_start/content_block_start/delta/stop/message_delta/message_stop` |
| Gemini v1beta | `GET /v1beta/models`、`POST /v1beta/models/{model}:generateContent`、`:streamGenerateContent?alt=sse` | `x-goog-api-key`/`?key=`/Bearer；`systemInstruction`/`contents`（text/inlineData/functionCall/functionResponse）/`generationConfig`/`functionDeclarations`；`candidates[].content.parts`、`usageMetadata`、`modelVersion`；`alt=sse` 为 SSE 否则 JSON 数组 |
| Ollama | `GET /api/tags\|version\|ps`、`POST /api/show\|chat\|generate` | NDJSON 两行合成流；`images`→data URL；`options.num_predict/temperature`；`show` 未知模型 404；`/api/**` 回环匿名仅 `RELAY_COMPAT_ANONYMOUS_LOOPBACK=true` 时允许 |

- 鉴权：兼容入口统一复用 `credential_from_request`；错误按协议包装：OpenAI `{"error":{"message","type","code"}}`、Anthropic `{"type":"error","error":{"type","message"}}`（401→authentication_error、403→permission_error、404→not_found_error、429→rate_limit_error、5xx→api_error、其余→invalid_request_error）、Gemini `{"error":{"code","message","status"}}`、Ollama `{"error": message}`。
- 流式语义（与旧系统一致，文档已注明首字延迟限制）：Responses/Anthropic/Gemini/Legacy/Ollama 先完整读取上游非流式响应，再合成目标协议事件，首字延迟≈完整响应时间；OpenAI Chat 与 Azure chat 保持原生增量透传。
- 测试：新增 `tests/integration/test_wp2_compat_protocols.py` 7 项（Responses 非流式/流式/`previous_response_id` 续会话、Legacy 非流式/流式、Azure 别名、Anthropic 工具与事件流与错误包装、Gemini 列表/生成/SSE/错误包装、Ollama 标签/版本/ps/show/chat NDJSON/generate/图片与选项、回环匿名开关、各协议 401/503 错误包装）；全量 **74 passed**（配本机 PG）/ 70 passed + 4 skipped（无 PG）；ruff、compileall、pip check 通过。

### 15.2 重新发布与线上验证（同一应用/分享链接）

- 重新发布成功（`verified=true`），新 PID 5730；线上只读接口：`/api/version` 200、`/api/tags` 200（6 个模型）、`/v1beta/models` 200（6 个模型，`models/...` 前缀）、`/api/show` 200。
- 真实上游调用：`POST /v1/responses`（`x-relay-api-key`）**200 / 10.0s**，`object=response`、`model=nvidia/nemotron-3.5-lightning:free`（`switched=true`）、`usage.total_tokens=56`；`POST /v1/messages` **200 / 1.6s**，`type=message`、`stop_reason=max_tokens`、`usage={input_tokens:24, output_tokens:32}`、`blocks=['text']`。
- 线上新发现（并入 WB-04 结论）：WorkBuddy 网关除覆盖 `Authorization` 外，`x-api-key` 也会被网关替换/注入（匿名请求到应用侧显示“API Key 无效”而非“缺少 API Key”），因此在平台域名下兼容协议同样应使用 `x-relay-api-key` 头；本地/自托管环境 `x-api-key`/`x-goog-api-key`/`?key=` 正常。
- 剩余：WP-3 调度策略与治理、WP-4 数据治理/快照/S3 归档、WP-5 容量与校准、WP-6 旧数据 ETL、WP-7 正式切换演练；平台项 WB-08/WB-06/WB-04 不变。

## 16. 第十轮：WP-3 策略继承与七条规则调度（2026-12-21 晚）

### 16.1 实现内容

- 迁移 `0005_wp3_policies_scheduling`：`relay_policies`（`scope_type+scope_id` 唯一）、`relay_scheduling_rules`（`name` 主键）。
- `app/policy.py`（对应旧 `PolicyService`）：`DEFAULT(*) → TENANT → USER → API_KEY` 继承；有效值来自 Settings 默认（`RELAY_QUOTA_DEFAULT_DAILY_TOKEN_LIMIT`、`RELAY_QUOTA_DEFAULT_REQUEST_WINDOW_LIMIT`、`RELAY_POLICY_DEFAULT_SCHEDULING_PRIORITY`、`RELAY_POLICY_DEFAULT_SCHEDULING_WEIGHT`）与启用中的覆盖行（禁用行跳过、空字段回落、范围裁剪）；TTL 缓存 `RELAY_POLICY_CACHE_SECONDS`（默认 15s，写操作失效）；服务层能力含 `update_quota_limits`、`assign_tenant`。
- `app/scheduling.py`（对应旧 `DefaultSchedulingRules` / `QuotaHealthSchedulerStrategy` / `SchedulingRuleService` / `CanaryBuckets`）：
  - 七条规则与默认权重：`quota_usage 1.0`、`health 2.0`、`priority 0.5`、`context_fit 1.5`、`model_cost 1.5`、`traffic_performance 1.0`（WP-5 接入前固定 0.5，等同旧 `ModelTrafficProfileProvider.NONE`）、`request_type 1.0`。
  - 稳定灰度桶：`sha256("scheduling-rule-v1|apiKeyId|pool|requestType") % 10000`；规则覆盖支持 `baseWeight`/`canaryWeight`/`canaryPercent`/`enabled`/`description`，命中 `bucket < canaryPercent*100` 时用 `canaryWeight`。
  - 解释：排除原因顺序 `unhealthy → rate_limited → priority_exceeded → quota_exhausted`；候选排序 `eligible → totalScore → healthScore 降序 → priority`；`totalScore = Σ effectiveWeight × clampedScore`；响应字段与旧 DTO 对齐：`pool`、`apiKeyId`、`tokenEstimate`、`priorityLimit`、`requestWeight`、`requiredContextTokens`、`requestType`、`canaryBucket`、`selectedModel`、`candidateCount`、`eligibleCount`、`candidates[{modelId,eligible,exclusionReason,usedToday,totalScore,healthScore,priority,contextLength,tools,rules[]}]`，`rules[]={name,enabled,rawScore,clampedScore,baseWeight,canaryWeight,effectiveWeight,canaryApplied,contribution}`。
- 管理接口：`GET /v1/admin/policies`、`GET /v1/admin/policies/effective/{apiKeyId}`、`GET|PUT|DELETE /v1/admin/policies/{scopeType}/{scopeId}`；`GET /v1/admin/scheduling/rules`、`GET|PUT|DELETE /v1/admin/scheduling/rules/{name}`；`GET /v1/admin/scheduling/explain`；审计 `policy.upsert`、`policy.delete`、`scheduling_rule.upsert`、`scheduling_rule.reset`。
- 运行时接入：`RelayService._prepare` 先按有效策略执行额度/请求窗口校验（超限 429），`_resolve_candidates` 调用调度器选主模型，并按有效优先级上限构造故障切换候选（主模型优先 + 同池健康且 `priority <= limit` 的模型）；请求内 `priority`/`weight` 进入调度上下文；`quota.py` 的日额度、请求窗口与按模型用量全部由有效策略驱动。
- 差异说明：`RELAY_POLICY_DEFAULT_SCHEDULING_PRIORITY` 默认 99（旧 Java 为 0），避免默认配置把 `priority=1` 的备用模型排除出故障切换；可用策略收紧到 0..99。

### 16.2 测试与线上验证

- 新增 `tests/integration/test_wp3_policies_scheduling.py` 5 项：策略 CRUD/继承/禁用回落/校验/审计/权限边界；日额度与请求窗口限制在聊天链路真实生效；调度规则 CRUD、校验、灰度桶与 `resolve` 命中/未命中/禁用；explain 字段集合、七条规则顺序、`priority_exceeded` 排除、`canaryWeight` 贡献放大、空池与参数校验；运行时负载均衡（`glm-5.3 → glm-latest → glm-5.3`）与策略 `schedulingPriorityLimit=0` 时候选收紧（失败仅 1 次上游尝试即 503）。
- 全量 `pytest` **79 passed**（配本机 PG）/ 75 passed + 4 skipped（无 PG）；ruff、compileall、pip check 通过；既有测试中因调度引入 `quota_usage` 负载均衡而调整 1 处未知模型自动路由断言（仍断言 200 且落到有效模型）。
- 重新发布并线上验证（PID 3652）：`/v1/admin/scheduling/rules` 返回 7 条规则与默认权重；`/v1/admin/scheduling/explain`（pool=text, tools=true）200：5 个候选全部 eligible、`canaryBucket=3286`、`priorityLimit=99`、`requestType=TOOL_CALL`、首候选 rules 为七条规则顺序；临时 `USER:__wp3_smoke__` 策略 PUT/列表/DELETE 200 且审计 `policy.upsert`/`policy.delete` 各 1 条；无效 Key 401。
- 未在本轮迁移的管理接口：`/v1/admin/keys/**`、`/v1/admin/quotas/**`、`/v1/admin/users/{id}/tenant` 的路由层（服务层 `update_quota_limits`/`assign_tenant` 已就绪）；WP-4/WP-5/WP-6/WP-7 仍待推进。

## 17. 第十一轮：WP-4 数据治理、快照与归档（2026-12-21 晚）

### 17.1 实现内容

- 迁移 `0006_wp4_governance`：`model_traffic_daily`、`model_traffic_breakdown_daily`、`model_traffic_hourly`（空表骨架，WP-5 写入）、`governance_report_snapshots`、`governance_archive_objects` 及索引。
- `app/governance.py`（`GovernanceService` + `SnapshotArchiveService`）与 `app/api/admin_governance.py`：
  - 十类数据集（audit/switch/traffic/traffic_breakdown/traffic_hourly/quota/operations_event/operations_metrics/archived_session/governance_snapshot）保留天数由 `RELAY_GOVERNANCE_*_RETENTION_DAYS` 配置；`GET /report` 返回数据集快照与审计/切换/流量/配额/归档汇总。
  - `POST /cleanup?dryRun=`：dry-run 只读；非 dry-run 用 `relay_locks` 租约互斥（冲突 409），按 `BATCH_SIZE`/`MAX_BATCHES` 分批删除并标记 `truncated`，写 `governance.cleanup` 审计。
  - `GET /trends?days=&horizonDays=`：当前/上一周期按日聚合 + 9 项指标对比（changeRate/direction）+ 保留建议占位（`capacityForecast` 为 null，待 WP-5）。
  - `GET /export?dataset=&from=&to=&limit=&format=csv|jsonl`：默认近 30 天、默认 10,000 行、上限 100,000；时间列按日期字符串或 epoch ms 边界过滤；写 `governance.export` 审计。
  - 快照：`POST /snapshots`（payload = governanceReport + trendReport + hourlyCapacity:null，SHA-256 + 大小落库并自动归档）、列表、详情、`/diff`、`/visualize`（HTML，CSP `default-src 'none'` + nosniff）、`/download`（JSON 附件）、`/{id}/archive`；审计 `governance.snapshot.create`/`archive`。
  - 归档：模式 `local`（写本地目录）或 `s3`（自实现 AWS SigV4 PUT/GET，支持 path-style、session token）；归档对象记录 SHA-256/大小/生命周期（`local-retain-Nd`/`local-forever`/`s3-lifecycle:<rule>`/`s3-external-no-expiry`，状态 ACTIVE/EXPIRED/FOREVER）；`verify`/`restore-verify` 校验校验和与大小并判定 VERIFIED/CORRUPTED/MISSING/FAILED，恢复验证额外确认 payload 可解析为治理快照；`verify-batch`（默认 20、上限 100）、`stats`、`lifecycle-policy`；审计 `governance.archive_object.verify`/`restore_verify`/`verify_batch`。

### 17.2 测试与线上验证

- 新增 `tests/integration/test_wp4_governance.py` 5 项：报表/清理 dry-run→截断批处理→完成与审计；趋势与 CSV/JSONL 导出及参数校验；快照-差异-HTML-下载-本地归档-归档对象（VERIFIED→篡改 CORRUPTED→删除 MISSING→verify-batch）与审计；S3 兼容归档 mock 服务（校验 SigV4 Authorization/SignedHeaders/x-amz-content-sha256、PUT/GET/篡改/还原/缺失/目标不可达 FAILED）；聊天主链路回归。
- 全量 `pytest` **84 passed**（配本机 PG）/ 80 passed + 4 skipped（无 PG）；ruff、compileall、pip check 通过；提交 `77c68c4`。
- 重新发布线上验证（PID 5879）：`/v1/admin/governance/report` 200（10 数据集、totalRows=14）；`cleanup` dry-run 200（全部 dry_run）；`trends?days=7` 200（7 点、9 项对比）；`export?dataset=audit&format=csv` 200 text/csv 1424 字节；`POST /snapshots` 200（datasetCount=10、totalRows=15、ARCHIVED/LOCAL、payloadHash 64 位、15246 字节）；`visualize` 200 text/html 带 CSP；`download` 15246 字节与 payloadSizeBytes 一致；`diff` 200（10 个数据集）；归档对象 verify → VERIFIED（checksum/size 均匹配）；restore-verify → VERIFIED、restoreVerified=true；stats objects=1、VERIFIED；审计 `governance.snapshot.create`=1。
- 未完成/说明：① `s3` 真实目标环境 verify 未执行（本机无真实 S3 凭据，仅完成 mock S3 验证）；② 快照定时自动生成与清理调度循环（旧 `GovernanceSnapshotScheduler`/`DataGovernanceScheduler`）、`capacityForecast` 与保留建议自动算法需随 WP-5 落地；③ 趋势/快照中的 `hourlyCapacity` 当前为 null。

## 18. 第十二轮：WP-5 流量画像、容量预测与校准实验/计划（2026-12-21 晚）

### 18.1 实现内容

- 迁移 `0007_wp5_calibration`：`calibration_experiments`（含 `active_slot` 唯一约束、规则前后值）、`calibration_experiment_metrics_daily`（experiment/variant/date 唯一）、`calibration_experiment_plans` 及索引；迁移版本断言 0001→0007。
- `app/traffic.py`：`record_attempt` 写入 `model_traffic_daily` / `model_traffic_breakdown_daily`(pool,request_type) / `model_traffic_hourly`（token、成本、usageSamples、10 档延迟直方图；429/403 region/408/504 超时分类）；`record_usage` 流式 usage 补记；`score` 与上下文画像融合按 `RELAY_TRAFFIC_MIN_SAMPLES` 平滑（无样本 0.5）；profiles/breakdown 30 秒缓存；日/小时/维度查询。
- 运行时接入（`app/relay.py`、`app/scheduling.py`）：非流式成功/失败与流式首包按上游尝试记账（429 重试逐次记录），流式 usage 分片补记 token/成本；调度 `traffic_performance` 改用真实画像，`/v1/admin/scheduling/explain` 同步。
- `app/capacity.py`：容量日报（模型画像、并发/上下文/流量权重建议、理论 RPM）；日预测（回归+均值混合、增长率、并发风险、维度占比）；小时模型（24 时分画像、P50/P90/P95/P99、token/成本预测、LOO 残差经验 Z 95% 区间校准、泊松方差下限、置信度与 notes）。
- `app/calibration.py`：
  - 阈值校准报告：10 项建议（并发、上下文、流量权重、五类告警阈值、最小样本、流量保留期）+ 活跃告警/失败事件/治理可清理告警。
  - 校准实验：CANARY/OBSERVATION 参数校验与规范化；单活实验、活跃告警禁启；CANARY 改写目标规则灰度权重并记录前后值；评估时守卫（失败率/429 率增量与绝对值、延迟放大）、最小样本早停、到期完成、规则漂移检测；stop 保持外部规则变更并标记漂移；promote 写回基础权重；按稳定桶分组旁路记账；对比差异与处置效果；HTML 复盘/对比（转义 + SVG + CSP）。
  - 校准计划：创建/更新/取消/删除/立即运行/到期扫描启动（已有实验时 DEFERRED、失败写 lastError）、运行中计划与实验状态对账；后台 `_calibration_loop` 通过 `relay_locks` 租约互斥执行并写自动转换/自动启动审计。
- 治理回填：`GET /v1/admin/governance/trends` 返回真实 `capacityForecast` 与按旧 Java 规则计算的保留建议；快照 payload 写入 `hourlyCapacity`；快照 diff 计算 `hourlyAttemptsDelta`。
- 路由：`app/api/admin_capacity.py`、`app/api/admin_calibration.py`（管理员鉴权、实验/计划审计）。
- 测试 `tests/integration/test_wp5_capacity_calibration.py` 3 项；全量 `pytest` **87 passed**（配本机 PG）/ 83 passed + 4 skipped（无 PG）；ruff、compileall 通过；提交 `eea4315`。

### 18.2 线上验证（重新发布，PID 3255，`verified=true`）

- 真实聊天 2 次（`~recursive/flint-latest:free` / `recursive/flint-v1.1:free`，均 200）后：`/v1/admin/capacity/report?days=7` 200（attempts=2、success=2、models=3、quota tokens=284（含此前轮次累计）、recommendedConcurrency=4、insufficient_traffic_samples）；`/capacity/forecast?days=7&horizonDays=3` 200（dailyForecast=3、projectedAttempts=3、confidence=low、risk=scale_up_recommended）；`/capacity/hourly?days=7&horizonHours=4` 200（attempts=2、hourly tokens=28、series=165、hourlyForecast=4、intervalCalibrations=3、P95=5000ms）。
- `/v1/admin/scheduling/explain?pool=text` 200：traffic_performance rawScore 出现非 0.5 值（0.4794/0.4821，说明流量画像已生效）。
- `/v1/admin/calibration/report?days=7` 200（recommendations=10、activeAlerts=0、datasets=10、warnings=0）。
- 实验：`POST /experiments`（OBSERVATION）200 RUNNING、guardrailMinSamples=5；evaluate 200 RUNNING；visualize 200 text/html + CSP + `<svg>`；stop 200 CANCELLED / manual_cancelled；审计 `calibration_experiment.start` totalElements=1。
- 计划：create 200 PENDING；update 200（notes 已更新）；cancel 200 CANCELLED；delete 200。
- 治理：`/trends?days=7` 200 且 `capacityForecast` 非空（7 天预测）；`POST /snapshots` 200（ARCHIVED、86459 字节）；download 解析确认 `hourlyCapacity` 非空（hourlyAttempts=2、24 小时预测）且 `trendReport.capacityForecast` 非空。
- 备注：平台边缘 WAF 会拦截请求正文含 `<script>` 的请求（返回 403 WAF 页面，非应用行为）；线上验证改用普通备注，HTML 转义由离线集成测试覆盖。

### 18.3 未完成/说明

- 仍待后续：WP-6 旧 Java 数据 ETL/核对、WP-7 切换与回滚演练；WP-3 的 `keys/quotas/tenant` 路由尾巴；WP-4 治理清理/快照定时调度循环；真实 S3 目标 verify；WP-5 流量三表 PG 并发专项压测。

## 19. 第十三轮：WP-6 旧 Java 数据只读导出与 ETL 导入核对（2026-12-21 晚）

### 19.1 实现内容

- `app/legacy_etl.py` + `scripts/legacy_export.py` + `scripts/legacy_etl.py`（commit `1edeac1`）：
  - 导出：SQLite `mode=ro` 只读 URI；PostgreSQL 只读事务 + 连接串脱敏；20 张约定旧表逐表输出 `manifest.json` + `data/<table>.jsonl`，含 `rowCount`/`fileSha256`/`rawSha256`/`normalizedSha256`；缺失表 `present=false`；`relay_locks`/`relay_rate_limit_events`/未知表记入 `ignoredSourceTables`。
  - 规范化：旧 Java `LocalDateTime`（文本/ISO/偏移/epoch 秒或毫秒）按 `businessTimezone` 转 epoch ms；`LocalDate` 转 `YYYY-MM-DD`；布尔/int/float/JSON 兼容；旧可空列补目标非空默认；兼容 camelCase 列名。
  - 导入：目标空库自动迁移 0001→0007；非空目标默认拒绝覆盖（`--replace-existing` 可清空目标相关表后重导）；按依赖顺序 500/批插入；保留原 ID/哈希/messages_json；PostgreSQL 导入后同步 serial 序列；支持 `--dry-run`。
  - 校验报告：逐表行数与规范化哈希、登录 BCrypt 校验（可选真实口令 `--check-login`，否则哈希保留+BCrypt 格式检查）、API Key 鉴权（可选真实明文 `--check-api-key`，否则哈希保留）、归档会话可读与可恢复性、审计/切换总数与分页样本、当日额度行/ token 汇总、本地归档文件复制校验并重写 location；报告不含口令/明文 Key。
- 测试 `tests/integration/test_wp6_legacy_etl.py` 3 项：SQLite 全 20 表导出→dry-run→导入→报告→SessionService 归档恢复→覆盖保护与幂等重导；缺失旧表与 CLI 子进程（正确/错误口令、覆盖保护、退出码）；PostgreSQL 源/目标（TIMESTAMP/DATE/BOOLEAN/BIGSERIAL、密码脱敏、epoch ms/日期转换、导入后 serial 序列同步）。
- 全量 `pytest` **90 passed**（配本机 PG）/ 86 passed + 4 skipped（无 PG）；ruff、compileall 通过。

### 19.2 真实备份演练（非生产旧库）

- 旧 Java 生产数据库文件不在本机；使用 `D:/WeiXiaoChengXv/relay-infra/backups/relay-20261221-190914.db`（WP-4 阶段真实备份）执行 `legacy_export.py` → `legacy_etl.py` 到 `relay-infra/etl-drill/`：导出 10 张存在表、10 张缺失表、19 行；导入报告 `passed=true`，全部 10 表 `imported` 且行数/哈希一致，登录（哈希保留+BCrypt 格式）与 API Key（哈希保留）检查通过；缺失的流量/治理/校准表按 `absent_in_source` 跳过。
- 本次为离线脚本与库变更，不改变线上 API，未重新发布线上实例。

### 19.3 未完成/说明

- 拿到旧 Java 生产库（SQLite 文件或 PostgreSQL 只读连接）后，用同一脚本做真实导出/导入/登录+Key+归档会话核对，并按 §16 执行切换与回滚演练（WP-7）。
- 治理快照文件搬迁需显式提供 `--snapshot-files-source` 与 `--snapshot-files-target`；本次真实备份演练未包含归档文件目录。

## 20. 第十四轮：WP-7 真实冒烟与切换/回滚演练（2026-12-21 晚）

### 20.1 实现内容

- `scripts/smoke_test.py`：可复用真实冒烟客户端（`--share-url`/`--base-url`，`RELAY_SMOKE_API_KEY` 或 `--api-key`，报告不含 Secret），检查健康/版本/未认证 401/模型列表与刷新/非流式正文+`x_relay`/SSE 增量与 `[DONE]`/会话续接/在线 SQLite 备份完整性（`PRAGMA integrity_check`、表数、迁移数）/Prometheus 指标；可选 `--backup-out` 保存备份。
- `scripts/cutover_drill.py`：隔离目录完整切换→观察→回滚演练（旧 Java SQLite 样本→WP-6 ETL→production 模式新实例 + 模拟上游→403/429 切换→冒烟→观察窗延迟/RSS/PID/Prometheus/locks→停服保存新版增量→校验旧库未变/副本可恢复），输出 `report.json`。
- `app/api/health.py`：`_process_rss_mb` 增加 Windows 实现（Linux `/proc` 保留），`/actuator/info` 字段不变。
- `docs/CUTOVER_ROLLBACK_RUNBOOK.md`：切换前检查、切换步骤、回滚触发/步骤（RTO<5 分钟、旧库只读保留、新版增量不覆盖旧库）、记录模板、演练说明与局限。
- 测试 `tests/integration/test_wp7_cutover.py` 1 项；全量 `pytest` **91 passed**（配本机 PG）/ 87 passed + 4 skipped（无 PG）；ruff、compileall 通过；提交 `684efd3`（代码）。

### 20.2 本地切换/回滚演练结果（`relay-infra/cutover-drill/report.json`）

- `passed=true`，`failedChecks=[]`，总耗时 3.29s。
- 16 项检查全通过：health_up、build_version、unauthenticated_rejected、legacy_password_login、legacy_api_key_auth、models_refresh、switch_403_429_to_success（模型 a 403 region + b 429×2 后切换到 c 成功且 `/v1/switches` 有记录）、non_stream_chat、stream_sse_done、session_continuation（历史消息 4 条）、archived_session_restore、online_backup_integrity（`integrity=ok`）、governance_snapshot（ARCHIVED）、observation_zero_failures（同 PID）、observation_memory_bounded、observation_locks_clean（`relay_locks`=0）。
- ETL：8 张旧表全部 imported，源/目标行数与规范化哈希一致。
- 观察窗口 12 次混合请求（含 1/3 流式）：0 失败，平均延迟 29.15ms，P95 38.83ms，最大 43.32ms；`rssMb` 86.14→86.32 MB（Δ+0.18 MB）；单 PID；Prometheus 含 chat/upstream 指标。
- 回滚：停新实例耗时 0.0s（优雅退出）；新版增量备份 `rollback/new-data-after-switch.db` `integrity=ok`；旧库 SHA-256/行数/完整性检查均未变化，副本恢复哈希与基线一致；`rollbackReadySeconds=0.0`。
- 说明：演练环境无 JDK，未真正启动旧 Java 进程，验证项为旧库未被新版写入、备份可校验与原样恢复。

### 20.3 线上真实上游冒烟（`relay-infra/monitor/results/wp7_real_smoke.json`）

- 线上实例（`openrouter-relay-54907`，PID 3272，版本 0.1.0）+ 真实 OpenRouter 上游：`passed=true`，`failedChecks=[]`。
- 结果：health UP；未认证 `/v1/models` 401；模型列表 6 个，刷新 200（1.79s，6 个模型）；非流式 200（model `nvidia/nemotron-3.5-lightning:free`，正文 `pong`，`x_relay.quota_used=418`、`session_id` 存在、`switched=true`（真实上游触发切换））；流式 200 `text/event-stream`、26 个内容增量、27 个 data 事件、含 `[DONE]`；会话续接 200 同 session、历史消息 4 条；在线备份 200，712,704 字节，`PRAGMA integrity_check=ok`，23 张表，迁移数 7（0001→0007），已保存到 `relay-infra/backups/wp7-pre-rollback.db`（SHA-256 `a9f1e021...`）；Prometheus 200 含 chat/upstream/switch/alert 指标族；`/actuator/info` `rssMb=97.5`。
- 首轮冒烟暴露并修正脚本自身问题：备份请求未带 Key 导致 401（已改为携带 `x-relay-api-key`）；32 tokens 对推理模型不足以产出正文（改为 128/64 并重跑通过）。线上脚本修正后复测通过。
- 本轮仅有 `health.py` 跨平台 RSS 辅助与离线脚本变化，线上行为一致，未重新部署；待后续有新线上变更时一并发布。

### 20.4 剩余 / 未完成

- 拿到旧 Java 生产库与旧服务运行环境后，按 `docs/CUTOVER_ROLLBACK_RUNBOOK.md` 做一次真实切流与真实回切（本机无 JDK）。
- 可选收尾：WP-3 `keys/quotas/tenant` 路由尾巴、WP-4 治理清理/快照定时调度循环、真实 S3 verify。

## 21. 补录：真实旧 Java 服务切换/回滚演练（2026-12-21 20:35–20:45）

### 21.1 环境补齐

- 用户授权下载 JDK；Adoptium API 直连不可达（TLS 超时），改用国内可达镜像：
  - OpenJDK 17.0.2（Huawei mirror，178MB）→ `D:/WeiXiaoChengXv/relay-infra/tools/jdk-17.0.2`；
  - Apache Maven 3.9.11（Maven Central，8.9MB）→ `relay-infra/tools/apache-maven-3.9.11`；配置 Aliyun 镜像 `tools/maven-settings.xml` + 独立仓库 `tools/m2`；
  - `mvn -DskipTests package` 成功构建旧 Java 服务 `target/openrouter-relay-1.0.0.jar`（67MB）。
- 旧 Java 服务可正常以 `java -jar ... --no-setup --spring.datasource.url=jdbc:sqlite:<db>` 启动；SQLite 中 `timestamp` 列由 Hibernate 实际存为 epoch ms 整数（WP-6 ETL 已兼容），schema 含 20 张业务表 + `relay_locks`/`relay_rate_limit_events`。

### 21.2 真实 Java 切换/回滚演练（`relay-infra/java-cutover-drill/report.json`）

- `scripts/cutover_drill.py --java-jar target/openrouter-relay-1.0.0.jar --java-bin .../java.exe`：`mode=legacy-java`，`passed=true`，`failedChecks=[]`，总耗时 29.18s。
- 旧 Java 阶段（真实进程）：启动健康；注册管理员（admin/随机口令）200；模型刷新 200；创建第二 Key 200（写审计）；显式模型非流式 200；流式 200 且含 `[DONE]`。停服 0.0s，checkpoint 后注入同结构归档会话 `s-java-archived-1`，生成旧库基线（SHA-256 `b08cb108…`）与切换前备份 `backups/old-pre-cutover.db`；旧库统计 users=1、api_keys=2、sessions=2、archived_sessions=1、api_key_quotas=1、management_audit=2、model_switches=0。
- ETL：真实旧 Java SQLite 导出 20 张表（含空表）、共 17 行有效数据；导入新库并校验 `rowCountsMatch/rowHashesMatch=true`、旧口令登录与旧 Key 校验通过。
- 新 Python 服务（production 模式 + 模拟上游）：健康/版本/未认证 401/旧口令登录/旧 Key 管理员鉴权/模型刷新/设置优先级均通过；切换冒烟 a(403 region)→b(429×2)→c 成功，`x_relay.switched=true` 且 `/v1/switches` 记录 1 条；非流式 `pong`；流式 5 个 data 事件含 `[DONE]`；会话续接消息数 4；归档会话 `s-java-archived-1` 恢复 200 且可读；在线备份 `integrity=ok`；治理快照 ARCHIVED。观察窗口 8 次混合请求 0 失败，平均延迟 30.48ms，P95 37.08ms，RSS 86.26→86.36MB（Δ+0.10MB），单 PID，`relay_locks` 残留 0。
- 回滚：新服务停服 0.0s 并保存 `rollback/new-data-after-switch.db`（`integrity=ok`）；旧库 SHA-256 与行数/完整性与基线完全一致（未被新版写入）。从 `backups/old-pre-cutover.db` 复制为 `rollback/old-restored.db`（哈希一致）并**真实重启旧 Java 服务**：健康检查通过、旧口令登录 200、旧 Key 管理员鉴权 200、显式模型非流式 200、流式 200 含 `[DONE]`；回滚从停新到旧服务重新可用总耗时 **12.97s**。
- 新增/更新测试：`test_wp7_cutover.py` 增加可选真实 Java 演练用例（需 `RELAY_LEGACY_JAR`/`RELAY_JAVA_BIN`）；全量 `pytest` **92 passed**（配 PG + Java 演练环境，耗时 75.55s）；ruff、compileall 通过；代码提交 `80e14a7`。

### 21.3 说明

- 旧 Java 服务在演练中加载的是自身默认模型目录（2 个 glm 模型），新 Python 服务刷新模拟上游 3 个模型后完成切换验证；旧库数据仍为真实 Java 生成（用户/Key/会话/额度/审计结构与时区/epoch ms 真实落库）。
- 本次仅补齐演练工具（仓库外 JDK/Maven 与构建产物 `target/openrouter-relay-1.0.0.jar`）与演练脚本能力，未改动线上服务、未重新部署。

## 22. 第十五轮：WP-3 收尾——管理员 Key、配额与租户路由（2026-12-21 晚）

### 22.1 实现内容

- `app/api/admin_access.py` 新增 3 组管理员路由（`main.py` 注册）：
  - `/v1/admin/keys`：分页列表（`userId` 过滤、`page`/`size` 1..100）、详情、`revoke`/`enable`、`expiry`（可清除，支持 epoch ms 或 ISO-8601，按 `BUSINESS_TIMEZONE`）、`rate-limit`（0..100000）；响应 `ApiKeySummaryResponse`（含 `expired`，不泄露 key_hash/apiKey）；审计 `api_key.revoke/enable/expiry.update/rate_limit.update`。
  - `/v1/admin/quotas/{apiKeyId}`：GET 有效策略+当日用量+按模型 items；PUT 经 `PolicyService.update_quota_limits` 写 API_KEY 级策略并支持 `resetToday` 清理当日 `api_key_quotas`；审计 `quota.adjust`/`quota.adjust.reset`。
  - `/v1/admin/users/{userId}/tenant`：调用 `PolicyService.assign_tenant`，返回 `{user_id,tenant_id}`，审计 `user.tenant.update`。
- 服务层 `AuthService` 增加 Key 管理方法，`QuotaService` 增加快照/调整/当日重置方法；缓存失效沿用策略服务。
- 测试 `tests/integration/test_wp3_admin_access.py` 2 项；全量 `pytest` **94 passed**（配 PG + Java 演练环境，耗时 82.07s）/ 93 passed + 1 skipped（仅 PG）/ 89 passed + 5 skipped（无 PG 无 Java）；ruff、compileall 通过；代码提交 `0f87097`。

### 22.2 说明

- 管理员 Key 过期时间沿用 Python 现有 API 的 epoch ms 表示，同时兼容旧 Java 的 ISO-8601 字符串输入；响应 createdAt/expiresAt/lastUsedAt 为 epoch ms。
- 本轮新路由需重新发布后在线上生效（发布前另行确认）；未改变既有 WP-3 策略/调度行为。

### 22.3 线上验证（重新发布，PID 3796，`verified=true`）

- 复现脚本 `relay-infra/monitor/verify_wp3tail_deploy.py`（不打印 Secret）：
  - `GET /v1/admin/keys?size=5` 200（totalElements=2，字段 createdAt/enabled/expired/expiresAt/id/lastUsedAt/name/prefix/rateLimitRpm/userId）；详情 200；`userId` 过滤+分页 200。
  - 临时 Key：创建 200 → expiry 设置 200（expiresAt=1893456000000、expired=false）→ 清除 200（null）→ rate-limit 12（200）→ 100001 拒绝 400；quota GET 200 → PUT（daily=2000000、window=50）200 → effective 策略一致 → resetToday 200（used=0、requests=0）→ 空 body 400；revoke 后旧 Key 鉴权 401、enable 后恢复 200、最终清理吊销与删除临时策略 200。
  - 租户：`PUT /v1/admin/users/{userId}/tenant` 200 返回 `{user_id,tenant_id}`，非法格式 400。
  - 审计计数：api_key.revoke=3、api_key.enable=1、api_key.expiry.update=2、api_key.rate_limit.update=1、quota.adjust=1、quota.adjust.reset=1、user.tenant.update=1；未认证访问 `/v1/admin/keys` 401。

## 23. 第十六轮：WP-4 治理清理/快照/归档校验定时调度循环（2026-12-21 晚）

### 23.1 实现内容

- 新增 `app/governance_scheduler.py`：`GovernanceScheduler` 三个任务方法（清理/快照/归档对象校验），`main.py` lifespan 在后台任务开启时启动三条独立循环，租约锁分别 `data-governance-cleanup`、`governance-report-snapshot`、`governance-archive-verification`（`relay_locks`）。
- 清理：`RELAY_GOVERNANCE_ENABLED` + 首跑/间隔配置；执行非 dry-run 分批清理；失败写事件 `gov_cleanup_schedule_failed`（failed）。
- 快照：`SCHEDULED` 触发、自动归档、自动审计 `governance.snapshot.auto_create`；归档 FAILED 写 `gov_snapshot_archive_failed`（degraded），创建异常写 `gov_snapshot_create_failed`（failed）。
- 归档校验：批量按配置大小与恢复校验开关执行，优先未校验对象；审计 `governance.archive_objects.verify_batch`；异常/缺失对象写 `gov_archive_verify_failed`（degraded）或 `gov_archive_verify_job_failed`（failed）。
- 运维事件类型压缩到 ≤32 字符以适配 `operational_events.event_type` 列（`gov_*`）。
- `GovernanceService.scheduled_cleanup()`、`SnapshotArchiveService.verify_batch(limit, restore=None)` 及候选排序/默认批大小调整；`.env.example`/`README`/`DEVELOPMENT` 同步配置。
- 测试 `tests/integration/test_wp4_governance_scheduler.py` 3 项；全量 `pytest` **97 passed**（配 PG + Java 演练环境，86.02s）/ 96 passed + 1 skipped（仅 PG）/ 92 passed + 5 skipped（无 PG 无 Java）；ruff、compileall 通过；代码提交 `4570649`。

### 23.2 线上验证（重新发布，PID 5711，`verified=true`）

- 发布成功；`/actuator/health`、`/v1/admin/governance/report`（10 数据集）、`/v1/admin/governance/snapshots` 均 200；新进程启动正常（RSS≈89.4MB），无启动错误。
- 新定时循环默认首跑延迟：清理 120s、快照 300s、归档校验 300s（对应旧 Java 默认值）；线上启动后短时内不会立即产生定时快照，自动执行行为由离线集成测试（真实 lifespan 启动后台任务并在 1s 内完成 SCHEDULED 快照 + 校验审计）覆盖。

### 23.3 剩余

- 真实 S3 目标环境 verify（需真实 S3 凭据）；拿到真实旧 Java 生产库后按 `docs/CUTOVER_ROLLBACK_RUNBOOK.md` 执行真实切流/回切。

## 24. 第十七轮：真实 S3 兼容目标归档验证（2026-12-21 晚）

### 24.1 实现

- 新增 `scripts/verify_s3_archive.py`：可对任意 S3 兼容目标执行 production 模式归档全链路验证（快照创建→S3 PUT 归档→归档对象注册→verify→restore-verify→下载哈希→批量 verify-batch→stats→lifecycle-policy；`--storage-dir` 时附篡改/删除/恢复演练），报告不含 Secret。
- 工具：`relay-infra/tools/rclone-v1.76.1-windows-amd64/rclone.exe`；本地 S3 兼容服务端以 `rclone serve s3 <data> --addr 127.0.0.1:19000 --auth-key <ak>,<sk> --dir-cache-time 1ms --vfs-cache-mode off` 启动，强制 AWS SigV4 鉴权（匿名访问返回 403）。

### 24.2 实测结果（`relay-infra/s3-local/verify-report.json`）

- `passed=true`，15 项检查全过：`service_started_production_s3_mode`、`snapshot_archived_to_s3`、`archive_object_registered`、`s3_verify_verified`、`s3_restore_verify_verified`、`snapshot_download_hash_matches`、`second_snapshot_archived`、`s3_verify_batch_all_verified`、`s3_stats_consistent`、`s3_lifecycle_policy`、`local_s3_object_created`、`s3_tamper_detected_corrupted`、`s3_tamper_restore_verified`、`s3_missing_detected`、`s3_final_restore_verify`。
- 具体：`archiveLocation=s3://relay-governance/governance/snapshots/governance-snapshot-<id>.json`，payload 85,567 字节、SHA-256 一致；对象 target=S3、objectKey 前缀正确；verify/restore-verify 均 VERIFIED；stats totalObjects=2、byTarget.S3=2、byVerificationStatus.VERIFIED=2；lifecycle archiveMode=s3、s3LifecycleEnabled=true、retentionDays=365；篡改后 `CORRUPTED`（size_mismatch+checksum_mismatch，实际 85,576 vs 预期 85,567），恢复后 `VERIFIED`，删除后 `MISSING`，再次恢复后 `VERIFIED`。
- 说明：rclone `serve s3` 默认 VFS 目录缓存会对外部直接改文件产生一次旧 Content-Length 读取（初次脚本实测 afterRestore 报 peer closed/大小不符）；加 `--dir-cache-time 1ms --vfs-cache-mode off` 后结果全部正确，属测试服务端缓存行为而非应用缺陷。
- 全量测试保持 **97 passed**；ruff/compileall 通过；代码提交 `203e53b`；仅离线脚本/工具，未改动线上服务。

### 24.3 仍待（外部凭据）

- 云厂商实际桶（AWS S3/R2/MinIO/兼容服务）验证：拿到 endpoint/bucket/access key/secret 后可直接执行 `scripts/verify_s3_archive.py` 复测；当前无云凭据，未访问真实外部桶。
- 真实旧 Java 生产库切流/回切。

## 25. 收尾总结（2026-12-21 21:50）

### 25.1 交付状态

- **WP-0～WP-7 全部完成**：核心网关、协议兼容、策略/调度、治理/快照/S3 归档与定时调度、流量/容量/校准实验、旧 Java 数据 ETL、真实冒烟与切换/回滚演练（含真实旧 Java 服务）、管理员 keys/quotas/tenant 路由全部落地并线上验证。
- 线上应用 `OpenRouter 中转`（`wbapp_cFEbCOxmm5O7ArGVz2Vbdv`）运行中，最近验证 PID 5711，后续一次重启 PID 3183 期间数据保持完整；线上治理定时任务已在 21:12:01 自动生成 `SCHEDULED` 快照（此前 §23 未等待，现已确认生效）。
- 真实 S3 兼容目标归档验证：rclone `serve s3`（强制 AWS SigV4）15 项检查全过（§24）；云厂商外部桶仍待凭据。
- 本机备份：`relay-infra/backups/pull_online_backup.py` 手动验证成功（905,216 字节、`integrity=ok`、7 个迁移）；已创建 WorkBuddy 每日 00:00 定时任务（id `8356f6d8-02f9-4320-b6af-f04f5839d4b9`）并注册 Windows 计划任务 `WorkBuddyRelayDailyBackup`（每天 00:05，`--skip-if-today` 双保险），保留最近 30 份并写 `backups/backup.log`。
- 根目录 `README.md`、`AGENTS.md`、`WORKBUDDY_REWRITE_PLAN.md` 已更新指向 Python 新版与收尾状态；旧 Java 代码保留作只读参考，未删除/归档。
- 自动化检查基线：`pytest -q` **97 passed**（配 PG + Java 演练环境）/ 96 passed + 1 skipped（仅 PG）/ 92 passed + 5 skipped（无 PG 无 Java）；ruff、compileall 通过；工作区干净。

### 25.2 仅剩的外部/平台事项

1. 云厂商真实 S3 桶凭据（写入 `relay-infra/relay-s3.env` 后可运行 `scripts/verify_s3_archive.py` 复测）。
2. 真实旧 Java 生产库与旧服务环境（按 `docs/CUTOVER_ROLLBACK_RUNBOOK.md` 做一次真实切流/回切）。
3. 平台能力：WB-08 Secret 注入、WB-06 可信代理真实 IP、WB-04 `Authorization` 透传、WB-09 云沙箱直连外置 PG/高可用（当前 SQLite + 每日备份已满足单实例使用与容灾）。

## 26. 根路径友好首页（2026-12-21 晚）

- 背景：分享链接根路径 `/` 未定义路由，浏览器打开显示 FastAPI `{"detail":"Not Found"}`；新增 `app/api/home.py` 后 `GET /` 返回中文导航首页。
- 首页内容：运行状态/版本徽标、Swagger `/docs` 与 OpenAPI 按钮、鉴权说明（平台域名用 `x-relay-api-key`，本地可用 Bearer）、非流式/流式 curl 示例、常用端点表格（含 `/v1/models`、`/v1/chat/completions`、`/v1/responses`、`/v1/messages`、`/v1beta/...`、`/api/tags`、`/v1/sessions` 等），标注管理接口需管理员 Key 且页面不含任何凭据；响应带 CSP 与 nosniff。
- 测试 `tests/integration/test_home_page.py` 1 项；全量 `pytest` **98 passed**（配 PG + Java 演练环境）；ruff/compileall 通过；代码提交 `ffc125d`。
- 重新发布线上验证：`GET /` 200 `text/html; charset=utf-8`（6,985 字节，包含 WorkBuddy Relay 与 `/docs` 链接，CSP 生效），`/docs` 200。

## 27. 模型可用性动态化与每日判定（2026-12-21 晚）

- 问题：`CHINA_AVAILABLE_MODEL_IDS/PREFIXES` 静态白名单在刷新阶段直接过滤 `:free` 模型，当前失败（429/400）或新出现的模型永远不会被探测，无法恢复或加入。
- 改动：`app/models/service.py` 刷新导入全部 `:free` 模型，移除 `BLOCKED_IDS` 过滤；`china_available` 改为动态可用性（状态跨刷新保留），静态名单仅作新模型初始引导提示。`app/maintenance.py` 改为 `daily_model_check`：刷新全部 `:free` 模型后，每个启用模型间隔 `RELAY_DAILY_MODEL_CHECK_INTERVAL_SECONDS`（默认 10 秒）询问 `RELAY_DAILY_MODEL_CHECK_ATTEMPTS`（默认 3）次，≥2 次成功判定当日可用，否则不可用；探测串行间隔执行避免撞免费 RPM 限制。`app/main.py` 启动先执行一次，此后每天 `BUSINESS_TIMEZONE` 本地 00:00 执行；停用原 5 分钟健康探测循环（原方案每天数百至两千余次探测会消耗 OpenRouter 免费 1000 RPD 额度）。
- 测试：更新刷新/探测用例，新增 `test_daily_model_check_lease_spacing_three_attempts_and_majority`、`test_daily_model_availability_survives_catalog_refresh`、`test_daily_model_check_refreshes_catalog_without_prior_manual_refresh`、`test_seconds_until_next_midnight_is_within_one_day`；全量 `pytest` **100 passed**（配 PG + Java 演练环境），ruff/compileall 通过。

## 28. 客户端多设备配置脚本（2026-12-21 晚）

- 背景：平台分享域名缺少 `sharecode` 时边缘直接 403「链接不完整」，且该 gate 无法由应用代码绕过；此前仅修复了本机 `models.json`，其他设备使用旧 URL 会复现相同错误。
- 方案一落地：新增 `scripts/configure_client_model.py`（仅 Python 标准库），将 `key` 与 `sharecode` 同时写入自定义模型 URL；支持 `--monitor-dir` 读取 `share.txt`/`workbuddy_client_creds.json`，或 `--share-link` + 环境变量/文件/交互不回显方式提供 Key；自动匹配/新增模型条目（默认 `wb-relay-auto` / 「中转 · Auto」），写前备份至 `backups/models.json.bak-时间戳`，原子替换，输出脱敏 URL 且不打印 Key/sharecode；支持 `--dry-run`。
- 测试：`tests/integration/test_client_config_script.py` 2 项；全量 `pytest` **102 passed**（配 PG + Java 演练环境），ruff/compileall 通过。

## 29. 首页分享/接入说明与文档同步（2026-12-21 晚）

- 背景：分享链接被他人打开后，首页原有 curl 示例缺少 `sharecode`，API 请求会被平台边缘 403「链接不完整」；且未说明如何获取 Key、WorkBuddy 自定义模型 URL 需同时带 `key` 与 `sharecode`。
- 改动：`app/api/home.py` 的 curl 示例统一追加 `?sharecode=<分享码>`；新增「分享与接入须知（必读）」区块（完整分享链接、403 原因、`/v1/auth/register?sharecode=` 取 Key、WorkBuddy 模型 URL `.../v1?key=<你的Key>&sharecode=<分享码>`、配置脚本、其他 API 客户端说明）；页面仍仅占位符、无真实凭据，CSP 不变。
- 测试：`test_home_page.py` 更新断言；全量 `pytest` **102 passed**（配 PG + Java 演练环境），ruff/compileall 通过；文档同步更新 `README.md`、仓库根 `README.md`/`AGENTS.md` 及本报告。

## 30. 上游 400「上游请求无效」排查与修复（2026-12-22 下午）

- 线上证据：15:13:17 `~recursive/flint-latest:free` 出现 1 次非限流/非超时失败；当日 `recursive/flint-v1.1:free` 00:11 也有 2 次同类失败。DB 仅记录失败计数，旧代码 `classify_upstream` 丢弃了 HTTP 400 响应体，未能保留具体上游原因。
- 根因：旧逻辑把所有 HTTP 400 当作客户端 `invalid_request` 并立即抛错不切换；OpenRouter 会把上游模型服务异常包装为 HTTP 400（`Provider returned error` + metadata），本应作为可切换的上游故障处理。
- 修复与测试：`app/provider/openrouter.py` 提取并附带 400 错误详情、区分 `upstream_provider_error`；`app/relay.py` 非流式/流式自动切换该错误并降健康分；`tests/unit/test_provider.py` + `test_api_core.py` 覆盖；全量 `pytest` **103 passed**，ruff/compileall 通过。

## 31. 会话存储膨胀优化（2026-12-22 下午，本地未发布）

- 背景：排查线上 DB 达 ~61MB，248 个会话占 ~52MB；Codex 类客户端不带 `session_id`，每次携带完整历史（~460KB/457 条），每请求新建一行导致 O(N²) 存储增长。
- 实现：`app/sessions.py` 增加会话快照压缩：隐式/派生会话最多 4 条、16KB；显式 `session_id` 会话最多 40 条、256KB；超长内容截断/最小占位，不改变本次发往上游的上下文。`app/relay.py` 支持 `conversation_id/thread_id/prompt_cache_key` 按用户派生稳定会话 ID 复用，且跨用户隔离。
- 测试：`tests/integration/test_session_storage.py` 3 项；全量 `pytest` **106 passed**（PG + Java），ruff/compileall 通过；仅本地修改，未推送、未上线。

## 32. 长上下文工具请求调度修复（2026-12-22 下午）

- 现象：Codex 每轮携带 ~120-170K tokens 历史，在 flint Provider 400 降健康后，`context_fit` 规则重罚 1M 上下文模型，使请求持续命中 262K 的 `liquid/lfm-3-1.7b:free`（1.7B 弱模型），出现空正文 + 重复失败工具调用循环；已临时禁用 liquid 缓解。
- 修复：`app/scheduling.py` context_fit 在 `available >= required` 时返回 0，不再按富余比例罚分；不足时保持原阶梯罚分。
- 测试：`tests/unit/test_scheduling.py` 1 项 + `test_wp3_policies_scheduling.py` 2 项；全量 `pytest` **109 passed**（PG + Java），ruff/compileall 通过。

## 33. 模型优先级分层与 Windows 工具兼容（2026-12-22 下午）

- 现象：16:05 发布后 Codex 长工具请求被调度到 nemotron lightning；该模型在 Windows PS shell 下反复生成 bash/cmd 语法（`chcp ... >nul`、bash heredoc、`cat > /tmp`）导致空转；flint 历史会话明显更兼容该环境。
- 修复：`app/models/service.py` `model_priority_tier()` 分层（flint/glm=0、nemotron=20、其他=50、liquid=99），线上已有模型通过管理员接口同步为相同优先级；补充优先级单元测试、更新 WP3 长上下文工具请求选 flint 回归测试、修复 WP5 校准灰度测试偶发样本分组为空的问题。
- 结果：全量 `pytest` **110 passed**（PG + Java），ruff/compileall 通过；发布后线上调度应优先 flint，nemotron 作为次选，liquid 兜底。

## 34. 首页信息核对修正（2026-12-22 晚，本地待发布）

- 核对线上首页：`/docs`、`/openapi.json`、`/actuator/health|info|prometheus`、`/v1/models`、`/api/tags`、`/v1/sessions` 状态与说明一致；鉴权与分享占位符正确。
- 修正两处：①「所有接口需要 API Key」改为区分业务接口与公开入口，并补充注册端点；②补充平台 WAF 对含攻击特征请求体返回 403「WAF拦截页面」的说明。`test_home_page.py` 已更新，110 项全量基线不变。


## 35. 模型池全空 503 排查与刷新/重试保护（2026-12-23 晚）

- 线上现象：12-23 21:1x 用户请求 503；线上进程 PID 3186（20:58 重启），启动每日检查把模型目录刷新失败回退为 2 个默认 GLM（`z-ai/glm-5.3:free`、`~z-ai/glm-latest:free`），随后 2 个 GLM 各 3 次探测全部失败被置 `china_available=false`；`/v1/models` 返回空、explain `candidateCount=0`，进程启动后 15 次聊天请求全部失败（15 次 503）。21:20 手动刷新仍返回 2 个（再次瞬时失败），21:22 刷新成功恢复 14 个模型与 4 个可用（2 个 flint + 2 个 nemotron），服务恢复。
- 根因：①`ModelService.refresh()` 拉取异常时清空原模型目录并回退默认 2 个 GLM；②`daily_model_check` 探测全部失败时直接应用全 false，无恢复机制，导致到次日 00:00 前所有请求 503；③进程启动时立即刷新，对瞬时网络/上游抖动敏感。
- 修复：刷新失败或 0 免费模型时保留现有目录（仅空库回退默认）；`_insert_model` 保留 health_score=0；每日检查先收集探测结果再应用，启用模型全失败时保留上一轮可用名单并标记 `retryNeeded`；`_daily_model_check_loop` 增加模型池为空检测与重试（单次探测，默认间隔 1800 秒，由 `RELAY_DAILY_MODEL_CHECK_RETRY_SECONDS` 配置），恢复后回到 00:00 每日判定。
- 测试：新增 `tests/integration/test_model_catalog_resilience.py` 3 项；全量 `pytest -q` **113 passed**（PG + Java），ruff/compileall 通过。


## 36. 模型输出退化重复检测与中止（2026-12-25 下午）

- 现象：用户看到会话中出现 `I need to stop this loop. Final: output the block. 5 calls. 5. Write now. 5. 5. 5.…`；线上定位为 12-24 03:24:16 `recursive/flint-v1.1:free`（Codex，输入约 98K tokens）创建 L26 关卡约束推理尾部陷入 `5. 5. 5.…` 重复；该小时 flint-v1.1 5 次请求全成功但 completion 合计 33,878 tokens（同小时 flint-latest 5 次仅 3,933），非中转故障。
- 修复：新增 `app/output_guard.py` 周期重复检测（周期 1~256、分级长度阈值）；非流式命中抛 `degenerate_output` 并自动切换下一候选（健康分 0、切换审计），全部退化 503；流式每 200 字符检测，命中即中止、SSE 输出 `degenerate_output` 错误并结束（不发 [DONE]、不写会话、不扣额、健康分 0）。
- 测试：新增 2 项单元 + 3 项集成测试；全量 `pytest -q` **118 passed**（PG + Java），ruff/compileall 通过；文档同步（README/DEVELOPMENT §3.1.28/本报告 §36/上线与卡控文档）。


## 37. 12-27 使用问题复盘与防护增强（2026-12-28 凌晨）

- 12-27 记录：117 entry / 116 chat、111 成功 5 失败；8 个会话出现 flint 兄弟模型复读（“好的。我输出…我结束。”等变体）；最大延迟 19 分钟（`RELAY_STREAM_TIMEOUT_MS` 未生效）；14:32–14:36 文本请求 4 模型快速失败、super-vl 视觉失败、nano-omni 视觉 3 次空正文（最长 182s/累计 546s）。原 exact-period guard 只捕获 11:07:14 一次。
- 增强：`output_guard` 增加变体复读（句子重复频率与占比）；`stream_events` 落地流式总超时 `RELAY_STREAM_TIMEOUT_MS`（默认 300s）；非流式/流式视觉空正文判定 `empty_response`；所有失败（上游/请求/流式退化/超时/空回复/取消/异常）写入 `data_dir/chat_failures.jsonl` 并开放 `GET /v1/admin/failures`（ADMIN）。
- 测试：`tests/unit/test_output_guard.py` +1、`tests/integration/test_output_guard_relay.py` +2；无 PG 环境 `115 passed + 6 skipped`；PG 环境 5 项测试因本机应用控制策略拦截 psycopg DLL 未执行（环境原因），Java 演练项同。ruff/compileall 通过。


## 38. 免费模型改由 OpenRouter 模型猎手定时筛选并运行中注入（2026-12-28 下午）

- 背景：内置每日探测只判断 3 次 ping 成功与否，无法排序性能/稳定性也未排除 1.7B 弱模型；改由定时任务调用「OpenRouter 模型猎手」专家筛选并注入应用。
- 时间：查询 OpenRouter 文档/状态确认模型目录持续更新、免费额度每日 00:00 UTC 重置（北京时间 08:00）；新自动化每日 08:00 运行，备份自动化改为 08:10、Windows 兜底任务改为 08:15。
- 实现：`POST /v1/admin/models/import` + `ModelService.import_catalog`（仅 `:free`、梯队写入、事务替换、审计）；`app/scheduling.py` 对 tier 模型按梯队/优先级顺序调度并支持健康回落；`scripts/daily_free_model_inject.py` 负责实测 3 次、分梯队、排除弱模型与运行中注入；内置每日探测默认关闭。
- 线上验证：首次注入修复重叠 ID 唯一约束问题后重跑成功；最终 5 个模型（S: `recursive/flint-v1.1`、`~recursive/flint-latest`；A: `nemotron-3.5-super-vl`、`nano-omni-30b-a3b-reasoning`、`nemotron-3.5-lightning`），线上 PID 不变、`/v1/models` 200、调度命中 `recursive/flint-v1.1`、聊天 200；无 PG 测试 `118 passed + 6 skipped`。
