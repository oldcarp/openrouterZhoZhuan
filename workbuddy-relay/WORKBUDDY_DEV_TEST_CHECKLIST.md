# WorkBuddy 开发测试交接清单

- 适用目录：`workbuddy-relay/`
- 基线日期：2026-12-21
- 当前基线：Python/FastAPI 核心网关，migration `0001_initial` + `0002_wp1_indexes`，自动化测试 `26 passed`
- 目标：由 WorkBuddy 侧完成平台部署探测、功能验收、故障/并发测试、安全检查和上线评估
- 关联文档：[README.md](README.md)、[DEVELOPMENT.md](DEVELOPMENT.md)、[WORKBUDDY\_REWRITE\_PLAN.md](../WORKBUDDY_REWRITE_PLAN.md)

> 本清单中的命令以 Linux 为例，Windows PowerShell 请替换为 `.venv\Scripts\python.exe`。  
> 真实 `OPENROUTER_API_KEY` 只能由 WorkBuddy 平台 Secret/环境变量注入，禁止写入 `.env.example`、测试脚本、日志、截图或工单。

---

## 0. 交接前确认

- [ ] 确认代码来自当前重写基线，发布根目录为 `workbuddy-relay/`，不是仓库根目录。
- [ ] 确认发布目录内没有 `pom.xml`、Gradle Wrapper 或 JVM 启动依赖。
- [ ] 确认目标 Python 版本 ≥ 3.11，并记录实际版本：`python --version`。
- [ ] 获取以下外部输入，但不要在本文件或代码库中记录 Secret 明文：
  - [ ] `OPENROUTER_API_KEY`
  - [ ] `RELAY_ADMIN_USERNAME`
  - [ ] 外部 PostgreSQL `DATABASE_URL`（如采用 PostgreSQL）
  - [ ] 持久化卷目录（如采用单实例 SQLite）
  - [ ] 本地归档目录或 S3 配置（如启用对应归档模式）
  - [ ] WorkBuddy 平台代理来源 CIDR、公网域名和 TLS 信息
- [ ] 确认测试使用独立数据库/独立 `DATA_DIR`，不要连接正式旧 Java 数据库。
- [ ] 准备一个受控的 OpenAI Chat 兼容 mock 上游，用于故障注入和压测；真实 OpenRouter 只做小流量冒烟。
- [ ] 指定测试负责人、平台联系人、上线决策人和回滚联系人。

---

## 1. 本地/CI 基线检查

在 `workbuddy-relay/` 执行并保存输出：

```bash
python3 -m venv .venv
. .venv/bin/activate
python -m pip install -r requirements-dev.txt
python -m ruff check app tests
python -m pytest -q
python -m compileall -q app
python -m pip check
```

验收：

- [ ] `ruff check` 通过。
- [ ] `pytest -q` 为 `26 passed`（若后续代码新增测试，应以新基线为准并更新文档）。
- [ ] `compileall` 通过。
- [ ] `pip check` 输出 `No broken requirements found.`。
- [ ] 记录 Python、pip、SQLAlchemy、FastAPI、Uvicorn、httpx 版本。
- [ ] 检查 `git status`，确认没有测试生成的数据库、日志、真实 `.env` 被提交。

---

## 2. WorkBuddy 平台阶段 0 探测（必须先完成）

### 2.1 构建、启动和进程

- [ ] 项目根目录设置为 `workbuddy-relay/`。
- [ ] 安装命令验证：`python -m pip install --no-cache-dir -r requirements.txt`。
- [ ] 启动命令验证：`python -m app`。
- [ ] 验证平台注入 `PORT` 后服务监听在指定端口；未注入时默认 `8080`。
- [ ] 验证进程在前台/平台管理模式下不会自行退出。
- [ ] 验证平台停止/重启任务时进程能退出；日志中无未关闭任务、数据库连接或崩溃堆栈。
- [ ] 验证应用日志为结构化 JSON，并且不包含完整 API Key、Authorization 头或 Secret。

验收命令（将域名替换为平台地址）：

```bash
curl -fsS https://<workbuddy-host>/healthz
curl -fsS https://<workbuddy-host>/actuator/health
curl -fsS https://<workbuddy-host>/actuator/info
curl -fsS https://<workbuddy-host>/actuator/prometheus | head
```

- [ ] `/healthz` 返回 `{"status":"UP"}`。
- [ ] `/actuator/health` 返回 `{"status":"UP"}`。
- [ ] `/actuator/info` 返回 artifact/name/version。
- [ ] `/actuator/prometheus` 可访问且包含 `relay_entry_requests_total`。
- [ ] 注意：当前 `/actuator/info` 和 `/actuator/prometheus` 未做业务鉴权；若公网暴露不可接受，由平台网关限制访问，不要误判为程序异常。

### 2.2 持久化与数据库

- [ ] 确认 WorkBuddy 是否存在可持久化磁盘，并记录挂载路径和读写权限。
- [ ] 无持久化磁盘时，必须配置外部 PostgreSQL `DATABASE_URL`；禁止用容器临时 SQLite 作为生产数据。
- [ ] 单实例且使用 SQLite 时，生产模式必须同时配置：
  - `RELAY_ALLOW_SQLITE_PRODUCTION=true`
  - 指向持久化卷的 `DATA_DIR`
- [ ] 启动后注册测试用户、创建会话、重启应用，确认用户/Key/会话仍存在。
- [ ] PostgreSQL 场景确认 migration 自动执行，二次重启不重复执行或报错。
- [ ] 数据库账号仅授予必要权限；备份策略已确认。

### 2.3 SSE 长连接与代理行为

使用受控 mock 上游或可用免费模型验证，不要用真实 Key 做高频长连接压测：

- [ ] `POST /v1/chat/completions` 且 `"stream": true` 能收到首个 SSE 数据事件。
- [ ] 验证代理没有把整个响应缓冲到结束后才返回。
- [ ] 构造 60 秒持续输出 SSE 的 mock 上游，确认连接不会被平台提前断开。
- [ ] 验证 300 秒读超时配置下，平台自身的网关超时是否更短；如更短，记录准确限制。
- [ ] 验证流结束包含 `data: [DONE]` 和 `x_relay` 字段。
- [ ] 验证客户端主动断开后，服务端日志无长时间卡死、进程内存不持续增长。

### 2.4 转发头与客户端 IP

- [ ] 默认保持 `TRUST_PROXY=false`，验证伪造 `X-Forwarded-For` 不会绕过出口 IP 限流。
- [ ] 如 WorkBuddy 边缘代理传递真实客户端 IP，记录头部名称、格式和源地址。
- [ ] 仅在确认代理来源后设置 `TRUST_PROXY=true` 和精确的 `TRUSTED_PROXY_CIDRS`。
- [ ] 验证非可信来源伪造转发头仍被忽略；可信代理场景下限流按真实出口 IP 生效。

---

## 3. 配置与生产守卫验收

### 3.1 关键配置核对

- [ ] `RELAY_RUNTIME_MODE=production`。
- [ ] `OPENROUTER_API_KEY` 由平台 Secret 注入且非占位值。
- [ ] `RELAY_ADMIN_USERNAME` 为正式管理员用户名。
- [ ] 数据库二选一已明确：外部 `DATABASE_URL`，或显式允许持久化 SQLite。
- [ ] `RELAY_COMPAT_ANONYMOUS_LOOPBACK=false`。
- [ ] 归档模式为 `local` 或 `s3`，且相关目录/桶/凭据完整。
- [ ] 上游并发、限流、超时、健康探测和归档周期与平台容量匹配。
- [ ] `RELAY_BACKGROUND_TASKS_ENABLED=true`（如平台明确要求关闭后台任务，需书面记录原因）。

### 3.2 启动失败矩阵

在隔离测试环境逐项构造错误配置，进程应拒绝启动并输出明确错误，不得静默降级：

- [ ] 缺少或占位 `OPENROUTER_API_KEY`。
- [ ] 缺少或占位 `RELAY_ADMIN_USERNAME`。
- [ ] 生产模式既无 `DATABASE_URL` 也未允许 SQLite。
- [ ] 生产模式开启 `RELAY_COMPAT_ANONYMOUS_LOOPBACK=true`。
- [ ] `RELAY_GOVERNANCE_ARCHIVE_MODE=none`。
- [ ] S3 模式缺少 endpoint/bucket/access key/secret key。
- [ ] `RELAY_UPSTREAM_MAX_CONCURRENCY=0`。
- [ ] `RELAY_UPSTREAM_QUEUE_WAIT_MS<0`。
- [ ] `RELAY_SESSION_ARCHIVE_BATCH_SIZE=0`。
- [ ] 端口非法或已被占用。

验收：所有失败场景都不会创建对外可用服务，也不会把 Secret 写入错误日志。

---

## 4. 核心功能验收矩阵

测试环境建议：`RELAY_RUNTIME_MODE=development` 或 `test`，独立数据库；真实上游只做少量冒烟。

| 编号         | 场景           | 操作要点                                                          | 预期结果                                                       | 结果/证据 |
| ---------- | ------------ | ------------------------------------------------------------- | ---------------------------------------------------------- | ----- |
| AUTH-01    | 管理员注册        | 使用 `RELAY_ADMIN_USERNAME` 对应用户名注册                             | 注册 200，签发 `ork_` Key；`/v1/admin/models` 可访问                | [ ]   |
| AUTH-02    | 普通用户权限       | 注册非管理员用户                                                      | `/v1/admin/**` 返回 403，普通 `/v1/**` 可访问                      | [ ]   |
| AUTH-03    | 登录           | 正确密码/错误密码登录                                                   | 正确 200；错误 401；响应不泄露哈希                                      | [ ]   |
| KEY-01     | API Key 生命周期 | 创建、列表、吊销 Key，再用被吊销 Key 请求                                     | 创建/列表正常；吊销后请求 401；数据库仅存 SHA-256 哈希和 prefix                 | [ ]   |
| MODEL-01   | 模型刷新与过滤      | 调用 `POST /v1/models/refresh`                                  | 仅保留符合 `:free`、黑名单、中国区规则的模型；返回数量合理                          | [ ]   |
| MODEL-02   | 管理模型         | 管理员 disable/enable/priority                                   | 状态立即生效；普通用户 403                                            | [ ]   |
| CHAT-01    | 非流式自动路由      | `model=auto`，普通文本消息                                           | 200；返回 `x_relay`、实际模型、额度和 session_id                       | [ ]   |
| CHAT-02    | SSE 流式       | 同一请求 `stream=true`                                            | 返回 `text/event-stream`；有增量、`x_relay`、usage/额度、`[DONE]`     | [ ]   |
| CHAT-03    | 显式模型         | 指定已启用模型                                                       | 使用显式模型；未知模型按 `RELAY_COMPAT_AUTO_ROUTE_UNKNOWN_MODELS` 行为执行 | [ ]   |
| CHAT-04    | 能力过滤         | 带 `tools` 或 reasoning 元数据请求                                   | 只选择具备对应能力的启用模型；无候选时返回明确 503                                | [ ]   |
| SESSION-01 | 多轮会话         | 首次请求记录 session_id，再携同一 ID 续聊                                  | 服务端历史合并，助手消息带实际模型和 upstream_model                          | [ ]   |
| SESSION-02 | 用户隔离         | 用户 A 的 session_id 由用户 B 查询/续聊                                 | 返回 404，不泄露 A 的内容                                           | [ ]   |
| QUOTA-01   | 额度记账         | 连续两次请求，读取 `x_relay.quota_used/quota_limit`                    | 用量递增，未超过配置上限；额度按 Key/日期/模型记录                               | [ ]   |
| SWITCH-01  | 故障切换         | 用受控上游先返回 403 region，再返回成功                                     | 自动切换备用模型；`switched=true`；`/v1/switches` 有审计                | [ ]   |
| AUDIT-01   | 管理审计         | 执行模型启停、Key 吊销、归档操作后查询 `/v1/admin/audit`                       | 记录操作者、action、target、details；普通用户 403；敏感字段脱敏                | [ ]   |
| ARCHIVE-01 | 归档恢复         | 在隔离测试库构造旧会话，触发维护后查询/续聊                                        | 会话从 `sessions` 转 `archived_sessions`；GET/续聊透明兼容并恢复主表       | [ ]   |
| ARCHIVE-02 | 归档清理         | 调 `/v1/admin/sessions/archived/cleanup`，先 `dryRun=true` 再实际执行 | dry-run 不删除；实际执行按条件删除；返回 matched/deleted 统计                | [ ]   |
| SWITCH-API | 切换记录权限       | 普通用户和管理员分别查询 `/v1/switches`                                   | 普通用户只见本人；管理员可见全部                                           | [ ]   |
| HEALTH-01  | 健康探针         | 隔离环境设置短探测周期，观察模型状态与指标                                         | 冷却逻辑生效；health_score 更新；有 `relay_model_health_probes_total` | [ ]   |

---

## 5. 故障注入与边界测试

必须使用 mock/受控上游完成以下测试，禁止为了触发 429/403 反复打真实 OpenRouter Key：

- [ ] 上游 429 返回 `Retry-After: 5`：验证优先按 5 秒退避，缺失该头时才使用 `RELAY_429_BACKOFF_MS`。
- [ ] 上游 429 单次重试后仍失败：验证切换备用模型，并记录 `rate_limited` 切换与冷却时间。
- [ ] 上游 403 区域限制：验证记录 `region_blocked` 并切换。
- [ ] 上游 400/401：验证不重试、不切换，错误映射正确。
- [ ] 上游 500/502/504：验证更新健康分并切换候选。
- [ ] 上游连接超时/连接拒绝：验证返回受控错误并切换候选。
- [ ] 流式首包前失败：允许切换，最终客户端拿到备用模型流。
- [ ] 流式首包后中断：不再切换；确保上游连接关闭、槽位释放、`[DONE]` 行为符合预期。
- [ ] 全部候选失败：返回 503 `service_unavailable`，不泄露上游 Key 或内部堆栈。
- [ ] 并发队列满：用延迟 mock 上游占用全部槽位，第二个请求在等待超时后返回 503。
- [ ] 队列恢复：槽位释放后的下一请求可成功；`relay_upstream_queue_active` 回落到 0。
- [ ] 客户端取消流：取消多个流式连接后，确认没有 `relay_locks` 残留、无连接泄漏、指标 active 回到 0。

---

## 6. 数据库、迁移与数据生命周期

- [ ] 全新 SQLite 数据库启动后包含 `schema_migrations`、`users`、`api_keys`、`models`、`sessions`、`archived_sessions`、`api_key_quotas`、`model_switches`、`management_audit`、`relay_locks`、`relay_rate_limit_events`。
- [ ] 全新数据库 `schema_migrations` 记录 `0001_initial`、`0002_wp1_indexes`。
- [ ] 仅有 `0001_initial` 的旧重写库升级后只补 `0002_wp1_indexes`，不丢数据。
- [ ] 存在旧 Java 表但没有 `schema_migrations` 的库启动时被拒绝，避免误写旧库。
- [ ] PostgreSQL 环境验证 migration 串行执行（多实例同时启动不应重复建表/报错）。
- [ ] 验证 `sessions` → `archived_sessions` 转换不丢 ID、messages_json、message_count、model 溯源和 expires_at。
- [ ] 验证续聊恢复后不产生重复会话，归档表对应记录被清除。
- [ ] 验证清理接口的 `archivedBefore`/`expiredBefore` 边界为“小于等于”，且 `limit` 有上限保护。
- [ ] 验证审计记录中 `apiKey`、`token`、`password`、`secret` 等敏感键不会以明文出现在 details。
- [ ] 所有破坏性清理测试只在隔离测试库执行，并在执行前完成备份。

---

## 7. 并发与多实例协调

### 7.1 单实例

- [ ] 设置 `RELAY_UPSTREAM_MAX_CONCURRENCY=1` 和短 `RELAY_UPSTREAM_QUEUE_WAIT_MS`，用延迟 mock 上游验证队列拒绝。
- [ ] 并发结束后检查 `relay_locks` 中无 `upstream:slot:*` 残留。
- [ ] 检查 `relay_upstream_queue_active` 最终为 0，拒绝计数递增。
- [ ] 同时触发模型刷新、健康探测和会话维护，确认任务租约避免本实例重复执行。

### 7.2 多实例 PostgreSQL

仅在有真实 PostgreSQL 的测试环境执行：

- [ ] 启动两个实例，共享同一个 `DATABASE_URL`，设置 `RELAY_UPSTREAM_MAX_CONCURRENCY=2`。
- [ ] 用延迟 mock 上游发起多条并发请求，记录上游最大在途数，应不超过两个实例合计 2。
- [ ] 强制 kill 一个持有租约的实例，确认租约到期后另一实例可接管。
- [ ] 两个实例同时到达后台任务触发时间，确认只有一个实例获得任务租约。
- [ ] 检查过期租约清理后不误删未过期槽位。
- [ ] 记录未验证或失败的 PostgreSQL 竞态场景，作为阻断上线的问题单。

---

## 8. 安全与权限检查

- [ ] 生产环境关闭匿名 Ollama 回环兼容：`RELAY_COMPAT_ANONYMOUS_LOOPBACK=false`。
- [ ] 普通用户无法访问 `/v1/admin/models`、`/v1/admin/audit`、`/v1/admin/sessions/archived/**`。
- [ ] 无 Key、错误 Key、已吊销 Key、过期 Key 均返回 401。
- [ ] 查询参数 `key` 和兼容头可被平台按需要禁用/限制；日志中不记录查询字符串中的 Key。
- [ ] 默认不信任任意公网来源的 `X-Forwarded-For`。
- [ ] IP 限流、全局限流、单 Key RPM 生效；触发后返回 429 和合理的 `Retry-After`。
- [ ] 测试错误请求不会返回数据库 SQL、文件路径、上游 Authorization 或完整上游响应体。
- [ ] 确认 `/actuator/info`、`/actuator/prometheus` 的暴露范围符合平台安全要求；如需限制，由平台侧网关完成。
- [ ] 确认 Secret 不出现在平台日志、构建日志、崩溃报告、监控标签和工单截图中。
- [ ] 验证 Key 轮换流程：更新平台 Secret → 重启/重载 → 旧 Key 不再使用且服务正常。

---

## 9. 可观测性与性能建议

### 9.1 指标核对

验收 `/actuator/prometheus` 中至少出现以下指标，并观察请求前后变化：

- [ ] `relay_entry_requests_total`  
  |  |  |  
  | --- | --- |
- [ ] `relay_chat_requests_total{result="true|false"}`
- [ ] `relay_rate_limited_total`
- [ ] `relay_upstream_attempts_total{model,result}`
- [ ] `relay_model_switches_total{from_model,to_model}`
- [ ] `relay_upstream_queue_active`
- [ ] `relay_upstream_queue_rejected_total`
- [ ] `relay_model_health_probes_total{model,result}`

日志核对：

- [ ] 请求失败可定位到时间、模型、上游状态、切换原因；不包含 Secret 和完整客户端请求密钥。
- [ ] 后台任务异常有明确日志，且不会导致整个进程退出。
- [ ] 优雅停机后没有持续写入数据库或悬挂后台任务。

### 9.2 压测边界

压测必须指向受控 mock 上游，避免消耗 OpenRouter 免费 RPM 或触发真实受限：

- [ ] 10/20/50 并发短请求，记录成功率、P95/P99 延迟、错误码分布。
- [ ] 100 条流式连接，持续输出并主动取消一半，检查连接池/内存/租约清理。
- [ ] 运行 30–60 分钟后比较 RSS、SQLite/PostgreSQL 连接数和 `relay_locks` 行数。
- [ ] 记录平台实例 CPU、内存、磁盘和网络限制；若平台会自动扩缩容，验证多实例下的 PostgreSQL/租约行为。
- [ ] 若指标异常，附上压测命令、并发数、持续时间、指标快照和日志片段。

---

## 10. 客户端与真实上游冒烟

### 10.1 客户端兼容

- [ ] 使用 `curl` 完成注册、模型刷新、非流式聊天、SSE 流式聊天。
- [ ] 使用 OpenAI 兼容 SDK（Python/Node 任一）设置 `base_url=https://<host>/v1` 和 API Key，完成非流式和流式请求。
- [ ] 验证响应中的 `x_relay` 字段可被客户端忽略而不影响兼容性。
- [ ] 验证错误响应可被客户端解析，状态码与 code 稳定。


### 10.2 真实 OpenRouter 小流量冒烟

- [ ] 先调用 `GET https://openrouter.ai/api/v1/key` 确认 Key 有效（不要在日志打印 Key）。
- [ ] 调用新版 `/v1/models/refresh`，记录中国区可用模型数量。
- [ ] 用 `model=auto` 发送一次短非流式请求，确认返回 200 或得到明确上游 429 错误。
- [ ] 用 `stream=true` 再发一次短请求，确认流式状态和 `[DONE]`；若真实上游返回 429，同时用受控 mock 验证网关 SSE 路径。
- [ ] 记录模型切换、`x_relay`、额度、切换审计和耗时。
- [ ] 不在真实 Key 上执行并发、压测、故障注入或长时间流式压测。

---

## 11. 发布、观察与回滚

- [ ] 发布前备份数据库和归档目录；确认回滚版本、旧 Java 服务入口和 DNS/网关切换方式。
- [ ] 先以内部/小流量发布，不直接切入正式全量流量。
- [ ] 发布后 5 分钟内检查 `/healthz`、非流式聊天、流式聊天、管理员接口、错误日志和指标。
- [ ] 观察 30 分钟内 429/403/5xx、切换次数、队列拒绝、数据库错误、内存增长。
- [ ] 验证平台重启一次后数据和后台任务正常恢复。
- [ ] 若出现持续 5xx、数据库连接失败、SSE 持续缓冲、Key 泄露或严重权限越权，立即停止放量并按预案回滚。
- [ ] 新旧服务不要同时写入同一个旧 Java 数据库；如需迁移旧数据，先执行离线 ETL 和行数/哈希核对。

---

## 12. 需要提交给开发侧的交付物

WorkBuddy 侧完成测试后，至少提交以下内容：

- [ ] 实际部署信息：平台区域、Python 版本、实例数、端口、公网域名、持久化方案（不包含 Secret）。
- [ ] 环境变量清单：仅列变量名和非敏感值；Secret 标注“平台 Secret 已注入”。
- [ ] 第 2–9 节逐项勾选结果；失败项填写问题单编号。
- [ ] 平台 SSE/代理超时探测结果：首个 chunk 延迟、60 秒长连接结果、代理是否缓冲。
- [ ] PostgreSQL 或 SQLite 的 migration、重启、备份恢复结果。
- [ ] 单实例/多实例并发结果、租约清理结果、压测指标。
- [ ] 真实 OpenRouter 冒烟结果（请求模型、状态码、是否切换、`x_relay`、耗时；不得包含 Key）。
- [ ] 日志和 Prometheus 关键指标截图/摘录（脱敏）。
- [ ] 未解决问题、影响范围、阻断级别和建议处理顺序。
- [ ] 上线建议：`GO` / `NO-GO` / `CONDITIONAL GO`，附理由和负责人签字。

建议问题单模板：

```text
标题：
环境：WorkBuddy / 本地 / 测试库
代码版本：
复现步骤：
请求路径与方法：
请求体摘要（脱敏）：
预期结果：
实际结果：
HTTP 状态码 / code / x_relay：
时间窗口与 request/trace 线索：
日志摘录（脱敏）：
是否可稳定复现：
影响范围与建议优先级：
```

---

## 13. 交接后的开发优先级

WorkBuddy 平台探测和上线验收完成后，建议按以下顺序继续开发：

- [ ] 先完成 WP-0 平台结论回写，确认 SQLite/PostgreSQL、SSE、代理头和持久化方案。
- [ ] 完成 WP-1 剩余项：日/小时流量统计、基础告警评估、运维事件、完整 PostgreSQL 并发测试、启动失败矩阵。
- [ ] 再开展 WP-2 协议兼容层：OpenAI Responses、Anthropic Messages、Gemini v1beta、Ollama、Legacy/Azure，并为每个协议建立成功/错误/流式黄金夹具。
- [ ] 然后推进 WP-3 调度评分与策略继承、WP-4 治理快照/S3 归档与清理、WP-5 容量与校准实验。
- [ ] 每个工作包完成后更新 [DEVELOPMENT.md](DEVELOPMENT.md) 和 [WORKBUDDY\_REWRITE\_PLAN.md](../WORKBUDDY_REWRITE_PLAN.md)，并补充自动化测试。

---

## 14. 上线 Go/No-Go 快速门槛

以下任一项未通过，应判定为 `NO-GO` 或 `CONDITIONAL GO`：

- [ ] 平台 `/healthz` 不可访问或启动后崩溃。
- [ ] 生产 Secret 缺失、写入代码库或出现在日志中。
- [ ] 生产使用临时 SQLite、数据库不可持久化或多实例共享 SQLite。
- [ ] 无有效 API Key 鉴权或普通用户可访问管理接口。
- [ ] 非流式或受控 mock 流式聊天无法完成；真实 SSE 只在平台限制有明确记录时可带条件放行。
- [ ] 429/403/5xx/超时没有受控错误处理或出现槽位泄漏。
- [ ] 数据库 migration 不能在目标 PostgreSQL/持久化 SQLite 上重复启动。
- [ ] 未完成备份和回滚方案。
- [ ] 仍有未关闭的高危安全问题或数据损坏风险。
