# OpenRouter Free Model API Relay Service

> **2026-12-21 收尾说明：当前有效实现已迁移为 Python/FastAPI 版本，位于 [`workbuddy-relay/`](workbuddy-relay/)，已部署上线并完成 WP-0～WP-7。**
> - 新版本入口：`workbuddy-relay/`（启动：`python -m app`；线上：`https://openrouter-relay-54907.app.workbuddy.host/`，分享码见本机 `relay-infra/monitor/share.txt`）
> - 文档：`workbuddy-relay/README.md`、`workbuddy-relay/DEVELOPMENT.md`、`workbuddy-relay/WORKBUDDY_TEST_REPORT_2026-12-21.md`（§22–§25 为最终收尾记录）、`workbuddy-relay/docs/CUTOVER_ROLLBACK_RUNBOOK.md`
> - 运维脚本：`workbuddy-relay/scripts/legacy_export.py` / `legacy_etl.py`（旧数据导出导入）、`smoke_test.py`（真实冒烟）、`cutover_drill.py`（切换/回滚演练，支持 `--java-jar` 真实旧 Java 服务）、`verify_s3_archive.py`（真实 S3/S3 兼容归档验证）、`configure_client_model.py`（多设备一键写入客户端自定义模型 URL，自动带 `key`+`sharecode` 并备份）
> - 测试基线：`pytest -q` 109 passed（需本机 PG 与旧 Java 演练环境变量；仅 PG 108 passed + 1 skipped；无 PG/无 Java 104 passed + 5 skipped）
> - 分享/接入：分享时必须发送带 `sharecode` 的完整链接；首页 `/` 已给出注册取 Key、带 `sharecode` 的 curl 示例、WorkBuddy 自定义模型 URL（`/v1?key=<Key>&sharecode=<分享码>`）及配置脚本说明；每日免费模型由每日 00:00 调度（每模型间隔 3 次探测、多数判定）动态维护，不再静态白名单。
> - 本机辅助：`D:/WeiXiaoChengXv/relay-infra/`（PG 16.10、JDK 17/Maven、rclone、备份、监控脚本）；线上 SQLite 每天 00:00 由 WorkBuddy 定时任务拉备份到 `relay-infra/backups/`（Windows 计划任务 `WorkBuddyRelayDailyBackup` 00:05 双保险，`--skip-if-today`）。
> - 下方内容为旧 Spring Boot 版本说明，保留作为历史参考；旧 Java 目录按重写计划在最终观察期后归档。

基于 Spring Boot 3.2 的 OpenRouter 免费模型 API 中转服务。核心聊天链路、调度与灰度运维、限流、持久化、会话管理、流式输出、多实例共享协调、差异化配额调度与监控告警均已完成。

## 已实现能力

- 统一入口：`POST /v1/chat/completions`
- 多协议开放入口：同时兼容 OpenAI Chat/Responses/Legacy Completions、Anthropic Messages、Google Gemini v1beta、Ollama `/api/chat|generate|tags` 与 Azure OpenAI 兼容别名，覆盖主流聊天/编码客户端
- 首次运行向导：交互式询问 OpenRouter Key、端口、管理员和本地数据目录，配置保存在 `~/.openrouter-relay/config.properties`，后续启动自动读取；本地 SQLite、模型快照和归档数据默认落在用户目录 `data/`
- 流式输出：OpenAI Chat 支持 `stream=true` 原生 SSE 增量透传与 `[DONE]`，首个增量前失败自动切换；Responses/Anthropic/Gemini/Legacy/Ollama 兼容流式为完整响应后合成，不等同于逐 token 透传
- 用户认证与 API Key 鉴权：`POST /v1/auth/register`、`POST /v1/auth/login`；Key 支持分页列表、创建时设置过期与单 Key RPM、用户自助吊销，以及认证阶段过期/停用校验
- 管理员 Key 运维：`GET /v1/admin/keys`、详情、吊销/启用、过期时间调整、单 Key 限流调整
- 管理员模型与额度治理：模型禁用/启用、优先级调整/手动降级、手动冷却/清除；查看 API Key 当日额度明细、调整日额度/请求窗口并可重置当日用量
- 管理操作审计：记录操作者、Key、动作、目标与 JSON 详情；`GET /v1/admin/audit` 支持按操作者、动作、目标类型分页过滤
- 模型列表与健康状态：`GET /v1/models`、`GET /v1/models/status`
- 会话管理：`POST /v1/sessions`、`GET /v1/sessions`、`GET /v1/sessions/{session_id}`，会话持久化到 SQLite；长期未活跃但未过期会话按批归档到冷表，仍可按 ID 读取，续聊时自动恢复到主表，过期主表与归档记录定时清理
- 归档运维：管理员可分页查询归档列表/详情/统计，使用 `POST /v1/admin/sessions/archived/{id}/restore` 手动恢复，使用 `POST /v1/admin/sessions/archived/cleanup` 以 dry-run 或实际模式按截止时间清理归档会话
- 跨模型会话续接：传入 `session_id` 自动加载并合并主表或归档历史；客户端可只发新消息，也可重发完整历史并自动去重。自动路由、指定模型、流式和非流式入口统一保存用户消息、助手正文与最终实际模型
- 消息级模型溯源：每条新产生的助手消息记录 `model`（中转实际选用模型）与 `upstream_model`（上游返回模型），覆盖非流式、流式、自动路由回退和视觉翻译；客户端重发无溯源完整历史时保留服务端旧溯源
- 模型自动路由：文本/视觉自动识别，并按 `reasoning`、`tools` 与 `architecture.input_modalities` 过滤能力
- 可插拔调度评分：保留原 `SchedulerStrategy` 接口，通过上下文感知评分规则综合额度、健康、优先级、上下文贴合度、模型成本和工具请求类型
- 调度规则运维：七条内置评分规则支持数据库化权重与启停配置、基础/灰度权重与比例分流、管理员 CRUD 和运行时调度解释；更新接入管理审计
- 流量感知调度与容量优化：透明记录每日每模型及池/请求类型维度尝试、成功/失败、429/区域/超时与延迟；`traffic_performance` 优先使用同维度画像并向全局平滑；管理员容量报告与容量预测提供并发、上下文、规则权重和未来请求/token趋势
- 长周期数据治理：管理审计、切换审计、模型流量、额度、运维事件、运行指标和归档会话统一保留策略；支持分批自动清理、dry-run、最大批次保护、多实例任务租约、管理员统计报表、周期趋势对比、容量预测嵌入、保留策略建议及 CSV/JSONL 周期导出
- 生产阈值校准：持久化每日运行指标与巡检/自愈/备份演练事件，结合容量、治理和当前告警生成带证据/置信度/安全边界的阈值建议；禁止在告警压力下自动放宽阈值
- 自动校准实验与复盘：对内置调度评分权重开展 1–25% 稳定分桶 CANARY A/B，或对校准建议开展不改配置的 OBSERVATION 观察；支持持久化定时计划、按实验覆盖最小样本提前结束/告警开关/失败率/429/延迟停止条件，按组原子记录上游尝试并输出 Prometheus 计数与延迟，到期自动恢复基线、守卫自动回滚、规则漂移保护、历史实验对比、JSON 差异和内置 SVG HTML 复盘，安全完成后仅人工显式采纳候选值
- 小时级 Token/成本与延迟模型：按小时+模型+池+请求类型原子记录 attempts、prompt/completion/total tokens、usage 样本、估算 USD 成本与固定延迟直方图，提供连续小时序列、24 小时时间段画像、p50/p90/p95/p99、token/成本预测以及 leave-one-out 残差校准的保守 95% 区间；小时表纳入数据治理
- 治理报表运维化与归档生命周期：支持定时/手动快照、历史差异、内置 SVG HTML、JSON 下载、本地/S3 SigV4 归档；新增归档对象索引、SHA-256/大小校验、定时恢复解析验证、本地/S3 生命周期到期标记与规则预览，数据库清理与外部对象删除保持独立
- 调度上下文：自动路由读取 `tools`、`stream`、`max_tokens` 与 token 估算；模型快照解析 OpenRouter `pricing.prompt/completion` 并在模型接口暴露 `inputCost/outputCost`
- 差异化配额与调度：支持 `DEFAULT → TENANT → USER → API_KEY` 策略继承；可配置 API Key 合计日额度、请求窗口、自动路由优先级上限和调度权重
- 策略管理：仅 `ADMIN` 可访问策略 CRUD、有效策略查询和用户租户分配接口；配置 `RELAY_ADMIN_USERNAME` 后注册指定用户名即可获得管理员角色
- 额度与健康调度：按 API Key 跨模型合计检查日额度和请求窗口，按模型健康分、优先级、模型用量和请求权重选择模型，并排除 429 冷却中的模型
- 无缝切换：上游 429、区域 403、超时等失败自动切换到同池备选模型，429 冷却状态持久化并随每日刷新保留
- 切换审计与统计：`GET /v1/switches` 保留最近 1000 条列表，`GET /v1/switches/page` 支持多条件过滤和分页，`GET /v1/switches/stats` 返回原因/状态/模型/上游状态分布及重试退避汇总；记录调用方、上游错误、原始状态和退避信息，普通用户仅可查询本人记录
- 每日模型刷新：`POST /v1/models/refresh`，并支持定时拉取 OpenRouter 免费模型
- 模型健康探测：定时探测并更新健康状态
- 上下文裁剪：保留最近消息、追加历史摘要，避免切换后上下文丢失
- 多实例协调：数据库租约锁统一协调会话串行、上游总并发和后台任务；同一维护任务仅由一个实例执行，租约支持心跳续期和异常退出后的过期接管
- 入口流量控制：`RateLimitStrategy` 可插拔，默认使用共享数据库的一分钟滑动窗口；先按出口 IP 限流，再按 API Key 独立 RPM 限流，多实例合计生效
- 上游并发控制：聊天请求通过共享并发槽位限制全实例同时访问上游的请求数，默认全实例合计最大并发 4
- 额度原子记账：确定性主键、自然键唯一约束和数据库原子增量更新，避免多实例丢账或生成重复记录
- 健康检查与指标：`GET /healthz`、`/actuator/metrics`、`/actuator/prometheus`，使用 `micrometer-registry-prometheus` 暴露入口、聊天结果、上游尝试、限流、429 冷却、切换原因、共享并发以及校准实验尝试/延迟/转换/计划指标
- 阈值告警：应用内滚动窗口评估队列拒绝率、入口 429 率、上游 429 率、模型切换率和上游错误率，支持最小样本抑制、状态切换日志和 `GET /v1/admin/alerts` 管理员查询
- 多实例监控资产：`ops/monitoring` 提供 Prometheus 抓取配置、8 条告警规则、12 面板 Grafana Dashboard 与部署说明
- 部署与容量治理：多阶段 JDK 21 Dockerfile、Relay + PostgreSQL Compose、优雅停机、连接池配置、PostgreSQL/SQLite 备份恢复脚本、容量规划与告警 Runbook
- 发布自动化：支持语义化版本标签、OCI 镜像标签、多架构 GHCR 发布、SBOM/Provenance、审批部署、自动与手动回滚、JAR 校验和，以及 PostgreSQL/SQLite 定时备份恢复演练
- 运维自动化：提供生产健康/版本/指标/告警巡检、带连续失败阈值/冷却/重启上限的安全自愈、Webhook 失败通知、systemd 定时任务模板与备份演练失败告警

## 首次运行与主流客户端连接

首次在交互终端运行会自动进入向导；也可显式执行：

```powershell
java -jar openrouter-relay-*.jar --setup
# Windows 可双击/执行：
.\ops\launchers\openrouter-relay.cmd
```

向导会隐藏输入 OpenRouter API Key，并询问端口、监听地址、管理员用户名、本地数据目录及本机 Ollama 免密钥选项。配置写入：

```text
~/.openrouter-relay/config.properties
```

数据默认写入：

```text
~/.openrouter-relay/data/relay.db
~/.openrouter-relay/data/model-snapshot.json
~/.openrouter-relay/data/governance-snapshots/
```

以后启动自动读取该配置，无需重复输入；可用 `--setup`、`--setup-only`、`--config=<path>`、`--no-setup` 控制，`OPENROUTER_RELAY_HOME` / `OPENROUTER_RELAY_CONFIG` 可覆盖本地路径。向导生成一个 `ork_...` 本地客户端令牌，支持自定义 Key 的客户端直接填写；本机回环 Ollama 客户端可不带 Key，外部请求仍必须通过鉴权。

协议入口：

| 协议 | 地址 | 鉴权 |
|---|---|---|
| OpenAI Chat/Responses/Legacy | `http://localhost:8080/v1` | Bearer / x-api-key / query key |
| Anthropic Messages | `http://localhost:8080/v1/messages` | `x-api-key` / Bearer |
| Gemini v1beta | `http://localhost:8080/v1beta` | `x-goog-api-key` / `?key=` / Bearer |
| Ollama | `http://localhost:8080/api` | 向导配置可启用本机回环免密钥；服务默认及生产环境需 Key |
| Azure OpenAI 别名 | `http://localhost:8080/openai/deployments/{deployment}` | `api-key` / Bearer |

未知模型名默认回退自动路由，因此在 Chatbox、Cherry Studio、Cursor、Cline、Continue、Claude Code、Gemini 风格客户端或 Ollama 客户端中填写 `gpt-*`、`claude-*` 等展示名也可工作。详细配置与兼容边界见 [主流客户端连接与首次运行向导](ops/operations/client-compatibility.md)。

## 策略与配额管理

策略按 `DEFAULT → TENANT → USER → API_KEY` 顺序继承，空字段继续继承，`0` 表示不限制。支持的字段：

- `dailyTokenLimit`：API Key 当日跨模型合计 token 上限
- `requestWindowLimit`：API Key 当日跨模型合计请求上限
- `schedulingPriorityLimit`：自动路由与回退候选允许的最大模型优先级数值，默认 `0`
- `schedulingWeight`：调度权重乘数，范围 `0.1` 到 `100.0`
- `enabled`：禁用后忽略该策略并继续继承上层

管理员接口：

- `GET /v1/admin/policies`
- `GET /v1/admin/policies/{scopeType}/{scopeId}`
- `PUT /v1/admin/policies/{scopeType}/{scopeId}`
- `DELETE /v1/admin/policies/{scopeType}/{scopeId}`
- `GET /v1/admin/policies/effective/{apiKeyId}`
- `PUT /v1/admin/users/{userId}/tenant`

`scopeType` 支持 `DEFAULT`、`TENANT`、`USER`、`API_KEY`；`DEFAULT` 的 `scopeId` 会被归一化为 `*`。策略在每个实例缓存 15 秒，本实例更新后立即生效，其他实例最多延迟 15 秒。

## 调度规则运维

内置规则：`quota_usage`（默认 1.0）、`health`（2.0）、`priority`（0.5）、`context_fit`（1.5）、`model_cost`（1.5）、`traffic_performance`（1.0）、`request_type`（1.0）。未创建覆写时使用代码默认权重。

管理员接口：

- `GET /v1/admin/scheduling/rules`：查看全部内置规则与覆写状态
- `GET /v1/admin/scheduling/rules/{name}`：查看单条规则有效配置
- `PUT /v1/admin/scheduling/rules/{name}`：设置 `baseWeight`、`canaryWeight`、`canaryPercent`、`enabled`、`description`
- `DELETE /v1/admin/scheduling/rules/{name}`：删除覆写并恢复默认配置
- `GET /v1/admin/scheduling/explain`：按 `pool`、`apiKeyId`、`tokenEstimate`、`requestedPriority`、`requestedWeight`、`tools`、`streaming`、`maxOutputTokens` 查看运行时解释

灰度以 `API Key + 模型池 + 请求类型` 经 SHA-256 稳定映射到 `0..9999` 桶；`canaryPercent=0` 全部使用基础权重，`100` 全部使用灰度权重，中间值按比例命中。规则覆写每实例缓存 15 秒，由 `relay.scheduling.rule-cache-seconds` 调整。

解释响应返回有效请求上下文、灰度桶、选中模型、候选/可用数量，以及每个候选的 `eligible`、`exclusionReason`、`usedToday`、`totalScore` 和每条规则的 `rawScore`、`clampedScore`、`baseWeight`、`canaryWeight`、`effectiveWeight`、`canaryApplied`、`contribution`。未传 `apiKeyId` 时使用 `preview` 身份复算，不读取真实策略或用量。
## 切换审计查询

- `GET /v1/switches`：兼容旧列表结构，最多返回最近 1000 条；普通用户仅返回本人记录，管理员可查看全部。
- `GET /v1/switches/page`：分页查询，默认 `page=0&size=20`，`size` 上限 100。
- `GET /v1/switches/stats`：按与分页接口相同的过滤条件返回聚合统计。

支持的过滤参数：`sessionId`、`fromModel`、`toModel`、`reason`、`status`、`userId`、`apiKeyId`、`upstreamStatus`、`from`、`to`。`from`/`to` 使用 ISO-8601 本地日期时间（例如 `2026-12-20T10:00:00`），格式错误或 `from > to` 返回 400。

切换记录字段：`id`、`time`、`sessionId`、`fromModel`、`toModel`、`reason`、`status`、`userId`、`apiKeyId`、`upstreamStatus`、`errorType`、`errorMessage`、`backoffMillis`、`retryCount`。统计字段：`total`、`totalRetries`、`totalBackoffMillis`、`averageBackoffMillis`、`firstSwitchAt`、`lastSwitchAt`、`byReason`、`byStatus`、`byFromModel`、`byToModel`、`byUpstreamStatus`。

## 发布自动化

- CI：`.github/workflows/ci.yml` 运行全量测试、发布脚本模拟、镜像构建和 PostgreSQL/SQLite 备份演练。
- 标签发布：推送 `v1.2.3` 后，`.github/workflows/release.yml` 以 `revision=1.2.3` 测试打包，发布 `1.2.3`、`1.2`、`1`、`sha-*` 镜像标签到 GHCR，并生成 SBOM、Provenance、镜像摘要、JAR `SHA256SUMS` 和 GitHub Release。
- 审批部署：`.github/workflows/deploy.yml` 使用 `production` Environment 审批，校验镜像 OCI 版本/提交标签与 `/actuator/info`，健康检查或指标检查失败时自动切回 `backups/releases/previous.env`。
- 审批回滚：`.github/workflows/rollback.yml` 可回退到上一成功版本或指定版本/摘要；本地使用 `ops/scripts/rollback-release.sh --yes` 或 `ROLLBACK_CONFIRM=yes`。
- 自动备份演练：`.github/workflows/backup-drill.yml` 每周执行 PostgreSQL 临时库恢复与逐表行数比对、SQLite 哈希/完整性与模型快照校验。
- 完整 Secrets、主机准备、发布/回滚步骤与限制见 [发布自动化与回滚](ops/operations/release-automation.md)。
## 运维自动化

- 生产巡检：`ops/scripts/inspect-production.sh` 检查 `/healthz`、`/actuator/health`、`/actuator/info` 版本、Prometheus 基础指标、应用内告警、可选磁盘与 Compose 状态；退出码 `0=healthy`、`1=degraded`、`2=failed`。
- 安全自愈：`ops/scripts/self-heal.sh` 仅在连续健康失败后执行运维配置的重启命令，支持连续阈值、冷却时间、时间窗最大重启次数、文件锁和状态持久化；默认 `HEAL_ENABLE=no`。
- 失败通知：`ops/scripts/notify.sh` 发送包含 `text/content/message` 的通用 Webhook JSON；`ops/scripts/run-with-alert.sh` 包装备份、巡检和自愈任务并保留失败退出码。
- 定时任务：`ops/systemd/` 提供巡检、自愈、PostgreSQL 备份和恢复演练的 service/timer 模板，默认每 1/5 分钟、每日与每周运行。
- 演练通知：GitHub Actions 备份演练失败时可通过 `OPS_ALERT_WEBHOOK_URL` / `OPS_ALERT_WEBHOOK_TOKEN` Secrets 发送 Webhook。
- 详细操作与自愈边界见 [运维自动化与自愈](ops/operations/ops-automation.md) 和 [systemd 模板](ops/systemd/README.md)。
## 真实流量与容量优化

- 流量采集通过 `ProviderAdapter` 装饰器透明接入所有聊天与流式调用；探针、模型列表不计入用户流量。流式延迟记录为首字节时间（TTFB）。
- `model_traffic_daily` 按日期+模型原子记录 `attempts/successes/failures/rate_limited/region_blocked/timeouts/total_latency_millis/max_latency_millis`，支持 SQLite 与 PostgreSQL，多实例原子累加。
- `traffic_performance` 评分规则根据最近流量窗口计算成功率、429 率、区域限制率、超时率与平均延迟；无样本返回中性分 `0.5`，样本不足时向中性平滑，可通过规则权重/灰度接口动态调整影响力。
- 管理员容量报告：`GET /v1/admin/capacity/report?days=7`。返回总体尝试/成功/失败/限流/延迟、额度 token/请求、当前与建议并发、理论 RPM、建议 `recentMessages`、建议 `traffic_performance` 权重，以及逐模型流量和 token 画像。
- 细粒度画像与预测：`model_traffic_breakdown_daily` 按 `pool + request_type` 统计；`GET /v1/admin/capacity/forecast?days=14&horizonDays=7` 使用线性回归与日均平滑预测未来 requests/tokens、增长率和建议并发，并返回各维度成功率/429率/延迟占比。
- 小时级 Token/成本与延迟：`model_traffic_hourly` 按 `hour_start + model + pool + request_type` 原子统计 attempts、tokens、usage 样本、估算成本和延迟直方图；非流式与流式 usage 均透明归集，流式最终 usage 补记到 attempt 所属小时且不重复，缺失 usage 时保留 attempts/延迟。
- 小时容量接口：`GET /v1/admin/capacity/hourly?days=7&horizonHours=24` 返回连续小时序列、24 小时时间段画像、峰值小时、p50/p90/p95/p99、token/成本汇总与预测，以及 `intervalCalibrations` 的 attempts/tokens/cost 校准 z 值、残差样本和区间乘数；活动小时历史残差不足时保守回退默认 1.96，样本充足时按 95% leave-one-out 残差分位扩宽区间（上限 `hourly-forecast-max-z`）。
- 容量建议不会自动修改运行配置；管理员需结合业务和 [容量规划](ops/operations/capacity-planning.md) 人工应用。
- 配置项：`relay.traffic.window-days`、`cache-seconds`、`min-samples`、`latency-target-millis`，以及 `relay.capacity.target-tokens-per-request`、`max-recommended-concurrency`、`hourly-history-default-days`、`hourly-history-max-days`、`hourly-forecast-default-horizon-hours`、`hourly-forecast-max-horizon-hours`、`hourly-forecast-calibration-min-samples`、`hourly-forecast-max-z`。

## 长周期数据治理

- 统一治理 `management_audit`、`model_switches`、`model_traffic_daily`、`model_traffic_breakdown_daily`、`model_traffic_hourly`、`api_key_quotas`、`operational_events`、`operational_metrics_daily`、`archived_sessions`、`governance_report_snapshots` 十类数据；保留天数设为 `0` 表示永久保留，小时流量默认保留 30 天，定时快照默认保留 180 天。
- 管理员报表：`GET /v1/admin/governance/report`，返回十类数据集总量/超期量/时间范围、审计动作分布、切换原因/状态、逐模型流量、额度 token/请求和归档会话统计。
- 趋势与容量联动：`GET /v1/admin/governance/trends?days=14&horizonDays=7`，返回当前周期与上一等长周期逐日指标、8 项环比、嵌入式容量预测及十类数据集的保留策略建议。
- 周期导出：`GET /v1/admin/governance/export?dataset=traffic&from=2026-12-01&to=2026-12-20&format=jsonl&limit=10000`，支持 CSV/JSONL，默认导出最近 30 天、上限 100000 行；仅导出固定白名单列，CSV 带 UTF-8 BOM、字段转义与公式注入防护，成功后写入 `governance.export` 管理审计。
- 快照与可视化：`POST /v1/admin/governance/snapshots` 手动生成，`GET` 列表/详情/`diff`，`GET /{id}/visualize` 输出内置 SVG HTML，`GET /{id}/download` 下载原始 JSON，归档失败可用 `POST /{id}/archive` 重试。
- 归档对象治理：`GET /v1/admin/governance/archive-objects` 查询索引，`GET .../stats` 查看校验/恢复/生命周期统计，`GET .../lifecycle-policy` 获取与 S3 prefix/保留期一致的规则预览，`POST .../{id}/verify` 和 `restore-verify` 手动校验，`POST .../verify-batch` 批量校验；定时调度器按租约自动验证并写审计/运维事件。
- 安全清理：`POST /v1/admin/governance/cleanup?dryRun=true|false`，默认 dry-run；实际清理按批执行、受最大批次数保护，达到上限返回 `truncated` 并等待下一周期，成功后写入 `governance.cleanup` 管理审计；已归档的本地/S3 文件不由数据库清理删除。
- 自动调度：`DataGovernanceScheduler` 默认每日执行，多实例通过 `data-governance-cleanup` 任务租约保证单实例执行；`GovernanceSnapshotScheduler` 定时生成快照并通过 `governance-report-snapshot` 租约保证单实例执行；归档目标支持 `none`、`local` 与 S3 兼容 SigV4 PUT。
- 配置项：`relay.governance.enabled`、`cleanup-interval-millis`、`initial-delay-millis`、`audit-retention-days`、`switch-retention-days`、`traffic-retention-days`、`traffic-breakdown-retention-days`、`traffic-hourly-retention-days`、`quota-retention-days`、`operation-event-retention-days`、`operation-metrics-retention-days`、`archived-session-retention-days`、`snapshot-retention-days`、`snapshot.*`、`archive.*`、`batch-size`、`max-batches`。
- 详细保留策略与安全边界见 [长周期数据治理](ops/operations/data-governance.md)，趋势、保留建议与导出规则见 [治理趋势与周期导出](ops/operations/governance-analytics.md)，快照、HTML 可视化和本地/S3 归档见 [治理报表快照、可视化与归档](ops/operations/governance-snapshots.md)。

## 生产阈值校准

- 运行指标持久化：`operational_metrics_daily` 按日记录入口请求/限流、队列拒绝、聊天请求/失败、上游尝试/失败、切换、冷却与退避；`RelayMetrics` 和共享并发闸门透明接入，原有构造函数和测试保持兼容。
- 运维事件采集：`POST /v1/admin/operations/events`、`GET /v1/admin/operations/events/summary?days=7`，记录巡检、自愈、备份与恢复演练状态；`report-event.sh` 与 `run-with-alert.sh` 支持通过 `OPS_EVENT_URL` / `RELAY_ADMIN_API_KEY` 自动上报。
- 校准报告：`GET /v1/admin/calibration/report?days=7`，聚合运行指标、事件、容量、治理积压和当前告警，输出并发、上下文、流量规则权重、五类告警阈值、最小样本与保留期建议。
- 安全规则：样本不足不调整；观测比率高于当前阈值时禁止放宽；低比率时单次最多收紧 50%；输出置信度、证据、应用方式和安全说明，建议不会自动应用。
- 自动校准实验：`POST /v1/admin/calibration/experiments` 启动 `CANARY`/`OBSERVATION`，支持列表、详情、手动评估、停止与 `promote`；实验前保存调度规则快照，支持 `stopWhenMinSamplesReached`、`stopOnActiveAlert` 和五个守卫阈值按实验覆盖，到期或守卫触发自动恢复基线，`PROMOTED` 仅由管理员显式触发。
- 计划与复盘：`/v1/admin/calibration/plans` 支持计划创建、更新、取消、删除、手动运行和到期自动启动；`GET /v1/admin/calibration/experiments/compare?from=&to=` 返回历史差异，`GET .../{id}/visualize` 与 `GET .../compare/visualize` 返回无 JavaScript 的 SVG HTML 复盘；Prometheus 输出 `relay_calibration_experiment_*` 指标。
- 实验配置：`relay.calibration.experiment.default-canary-percent`（默认 10）、`max-canary-percent`（默认 25）、`max-plan-lead-days`、`default-duration-minutes`、`max-duration-minutes`、`evaluation-interval-millis`、`default-stop-on-active-alert`、`default-stop-when-min-samples-reached` 及失败率/429/延迟守卫阈值。
- 详细使用方式见 [生产阈值校准](ops/operations/threshold-calibration.md)，实验流程、状态机与回滚边界见 [自动校准实验框架](ops/operations/calibration-experiments.md)。

## 部署与运维

- 平台要求：本项目需要 JVM 或容器运行时；WorkBuddy 云应用仅支持 Node.js/Python/Go/静态站点，不能直接发布 Spring Boot 项目。推荐使用云主机 + Docker Compose 或容器 PaaS。
- WorkBuddy 重写：已确定改用 Python + FastAPI 独立实现，执行方案见 [WORKBUDDY_REWRITE_PLAN.md](WORKBUDDY_REWRITE_PLAN.md)；首个 Python 核心切片见 [workbuddy-relay/README.md](workbuddy-relay/README.md)。
- Docker/Compose：`ops/docker/Dockerfile`、`docker-compose.yml`、`nginx.conf`、`.env.example`；生产默认使用版本 `1.0.0`、归档模式 `local`、IP 限流 `20 RPM`、匿名回环关闭。
- TLS/管理面隔离：设置证书后执行 `docker compose --profile proxy up -d --build`，公网仅开放 `/v1/**`（排除 `/v1/admin/**`）、`/healthz`、`/actuator/prometheus`；管理端口只绑定 `127.0.0.1`。
- 运维入口：`ops/operations/README.md`。
- 部署与滚动升级：`ops/operations/deployment.md`。
- 容量规划：`ops/operations/capacity-planning.md`。
- 告警处置：`ops/operations/alert-runbook.md`。
- 备份恢复：`ops/scripts/backup-postgres.sh`、`restore-postgres.sh`；本地 SQLite 使用 `backup-sqlite.ps1`、`restore-sqlite.ps1`。

Compose 快速启动：

```powershell
cd ops/docker
Copy-Item .env.example .env
# 编辑 .env：真实 OPENROUTER_API_KEY、RELAY_ADMIN_USERNAME、强 POSTGRES_PASSWORD
docker compose up -d --build
Invoke-RestMethod http://127.0.0.1:8080/healthz

# 公网 TLS 入口：先把证书放入 ops/docker/certs，再执行
docker compose --profile proxy up -d --build
```
## 监控告警与多实例看板

- Prometheus 抓取：`ops/monitoring/prometheus.yml`，抓取各实例 `/actuator/prometheus`，自动保留 `instance` 标签供聚合。
- 告警规则：`ops/monitoring/alerts.yml`，覆盖队列拒绝率、入口 429 率、上游 429 冷却率、模型切换率、上游错误率、队列饱和、实例不可抓取和应用内告警激活。
- Grafana Dashboard：`ops/monitoring/grafana-dashboard.json`，共 12 个面板，按实例、模型和切换原因聚合多实例指标。
- 应用内告警通过 `relay.alert.rate{alert}`、`relay.alert.active{alert}` 输出；默认使用 5 分钟滚动窗口、60 秒评估周期和最少 5 个样本。
- Docker Compose 监控栈：`ops/monitoring/docker-compose.yml` 可启动 Prometheus、Alertmanager、Grafana，并自动配置数据源与 Dashboard；`ALERT_WEBHOOK_URL` 必须替换为真实接收地址。
- 详细部署步骤与阈值配置参见 `ops/monitoring/README.md`。
## 运行

### 单实例（默认 SQLite）

推荐首次使用者先执行 `java -jar openrouter-relay-*.jar --setup` 或 `ops/launchers/openrouter-relay.cmd`，让向导生成用户目录配置。也可以使用传统环境变量方式：

1. 配置 OpenRouter 上游 Key，可选配置管理员用户名：

```powershell
$env:OPENROUTER_API_KEY="your-openrouter-key"
$env:RELAY_ADMIN_USERNAME="admin"
```

2. 使用项目 Wrapper 启动服务：

```powershell
.\mvnw.cmd spring-boot:run
```

默认监听 `8080`，SQLite 数据文件位于 `data/relay.db`。Wrapper 会固定使用 IntelliJ 捆绑 JDK 21，无需本机额外安装 Maven。管理员用户名仅在使用该用户名注册时授予 `ADMIN` 角色。

### 多实例（共享 PostgreSQL）

```powershell
$env:OPENROUTER_API_KEY="your-openrouter-key"
$env:SPRING_PROFILES_ACTIVE="postgres"
$env:RELAY_DATABASE_URL="jdbc:postgresql://db-host:5432/openrouter_relay"
$env:RELAY_DATABASE_USERNAME="openrouter"
$env:RELAY_DATABASE_PASSWORD="your-password"
.\mvnw.cmd spring-boot:run
```

所有实例必须连接同一个 PostgreSQL 数据库。首次使用全新库时，建议先启动一个实例完成 Hibernate 建表，再启动其余实例。会话、额度、策略、调度规则、429 冷却、切换审计、限流事件和协调租约均由共享数据库维护。

## 测试

```powershell
.\mvnw.cmd clean test
```

当前自动化测试 **362 项，0 失败，0 错误**，覆盖跨实例租约互斥与续期、会话串行、上游共享并发、共享 IP/Key 限流、任务单实例执行、并发额度原子记账、策略继承/失效、管理员鉴权、可插拔调度评分、规则权重/灰度/解释、细粒度真实流量画像与日级容量预测、小时级序列/时间段画像/峰值/延迟分位/token 成本预测与校准区间、十类长周期数据治理、治理趋势对比/保留建议与 CSV/JSONL 导出、定时/手动治理快照/差异/HTML 可视化/本地与 S3 归档/对象索引与恢复校验/生命周期策略、生产阈值校准、自动校准实验分组/守卫/覆盖停止条件/定时计划/回滚/漂移保护/采纳/历史对比/HTML 复盘/Prometheus 指标与审计、发布版本信息、发布/回滚与运维自动化脚本模拟、备份演练、上下文/成本/工具类型评分、策略化额度窗口、滚动窗口告警、Prometheus 端点、生产配置启动守卫、中国区不可用模型过滤、伪造转发头防护、SNAPSHOT 发布拒绝、多协议 OpenAI/Anthropic/Gemini/Ollama/Azure 转换、本地向导与用户目录配置、归档列表/恢复/清理、消息级模型溯源、API Key 生命周期、管理审计、模型控制、额度调整和切换审计过滤分页统计链路。

## 目录结构

- `adapter`：OpenRouter 上游适配层
- `bootstrap`：首次运行向导、用户目录配置加载、本地兼容令牌与启动提示
- `api/controller/compat`：OpenAI Responses/Legacy/Azure、Anthropic、Gemini、Ollama 协议兼容转换
- `api`：统一 REST 接口、DTO、限流拦截器与管理接口
- `auth`：用户与 API Key 注册、校验、过期、吊销与 Key 管理
- `audit`：管理操作审计落库与过滤查询
- `coordination`：数据库租约锁、任务租约与协调记录清理
- `config`：配置属性与 Spring Bean 装配
- `error`：上游错误分类
- `model`：模型注册表、模型元数据、默认目录、能力检测、上下文裁剪
- `policy`：多级配额与调度策略、策略解析和缓存
- `quota`：按 API Key 的额度账本
- `traffic`：模型日级/小时级与池、请求类型流量统计、缓存和上下文评分画像
- `capacity`：日级容量建议、未来请求/token趋势、并发预测、小时级时间段画像与置信区间预测
- `governance`：十类长周期数据保留、批量清理、趋势分析、周期导出、定时快照、可视化与归档
- `operations`：每日运行指标聚合与运维事件采集
- `calibration`：生产阈值与容量参数校准建议、可回滚的小流量 A/B/观察实验
- `refresh`：每日快照、健康探测与调度
- `router`：自动路由策略
- `scheduler`：调度策略、规则配置与解释、上游并发闸门与模型切换编排
- `session`：会话存储与生命周期
- `metrics`：调用指标、滚动窗口告警评估与告警状态
- `ops/monitoring`：Prometheus 配置、告警规则与 Grafana 多实例 Dashboard
- `ops/docker`：Dockerfile、Compose 与环境变量模板
- `ops/scripts`：PostgreSQL/SQLite 备份恢复脚本
- `ops/operations`：部署、容量规划、告警处置与发布自动化 Runbook
- `.github/workflows`：CI、标签发布、审批部署/回滚与定时备份演练
- `ops/systemd`：巡检、自愈、备份与恢复演练 systemd service/timer 模板
- `ops/tests`：发布与回滚脚本端到端模拟测试