# 开发日志

## 当前进度总览（截至 2026-12-20）

### 已完成能力

- 统一入口、认证、API Key 鉴权、模型注册与自动路由。
- 文本/视觉能力识别、视觉翻译、优先级/权重/健康分/额度调度。
- 429/403/超时自动切换、冷却、切换审计与上游并发控制。
- SQLite 会话、额度、审计持久化，每日模型刷新与健康探测。
- 非流式与流式 SSE 输出、首字节前切换、流式配额统计。
- 会话冷热归档、归档读取与续聊恢复。
- 跨模型会话上下文续接、完整历史去重、统一消息落库、按模型上下文裁剪和同会话串行保护。
- 多实例状态共享：数据库租约锁、共享会话串行、共享上游并发槽位、共享入口滑动窗口限流、原子额度记账和后台任务单实例执行；提供 PostgreSQL Profile。
- 差异化配额与调度：支持 DEFAULT/TENANT/USER/API_KEY 策略继承、管理员策略接口、API Key 合计日额度与请求窗口、自动路由优先级上限及调度权重乘数。
- 监控告警与多实例看板：补齐 Prometheus Registry 与指标埋点，新增滚动窗口阈值评估、管理员告警接口、Prometheus 告警规则和 12 面板 Grafana Dashboard。
- 归档管理增强：提供管理员分页列表、归档详情、统计、租约安全恢复、dry-run 手动清理和实际清理接口。
- 消息级模型溯源：助手消息记录 `model`（中转实际选用模型）与 `upstream_model`（上游返回模型），覆盖非流式、流式、回退、完整历史重发、归档与恢复链路。
- 认证与配额运维增强：API Key 支持列表、过期校验、吊销/启用、单 Key RPM、用户自助吊销；新增统一管理操作审计与过滤分页查询。
- 调度策略扩展：保留原有 `SchedulerStrategy`，新增上下文感知扩展与可插拔评分规则，支持额度、健康、优先级、上下文贴合度、模型成本和请求类型综合调度。
- 部署与容量治理：新增 Dockerfile/Compose、优雅停机、连接池配置、PostgreSQL/SQLite 备份恢复脚本、容量规划、滚动升级与告警处置 Runbook。
- 管理接口：新增管理员模型禁用/启用、优先级调整/手动降级、手动冷却/清除，以及 API Key 额度调整/当日用量重置接口，并接入管理审计。
- 切换审计增强：切换记录新增调用方、上游状态、错误类型/消息、退避与重试字段；新增分页、多条件过滤和聚合统计接口，普通用户仅可查询本人记录。

### 本次提交范围（承接 9a7466f）

- 本次提交整合自上次提交以来的全部阶段成果：多实例状态共享、差异化配额与调度、监控告警与看板、归档管理、消息级模型溯源、认证与配额运维、调度策略扩展、部署与容量治理、模型与额度管理接口，以及切换审计增强。
- 项目已达到可容器化部署、可观测告警、可备份恢复、可多实例协调和可在线管理运维的阶段；最终全量测试 **170 项，0 失败，0 错误**。

### 当前验证状态

- 全量自动化测试：**170 项，0 失败，0 错误，`BUILD SUCCESS`**。
- 已完成真实在线验证：跨模型会话续接、流式输出、多实例协调、差异化策略与配额、监控告警、归档运维、消息溯源、API Key 运维与审计、调度扩展，模型与额度管理接口，以及本轮切换审计增强。
- 当前定位：**具备容器化、备份恢复、容量治理、模型与额度管理、差异化配额、可插拔调度评分、可观测告警、归档运维、消息级溯源、API Key 运维、切换审计与统计的可用版本**；默认 SQLite 面向单实例，多实例使用 PostgreSQL Profile。

### 后续工作优先级

1. **低优先级：调度规则运维化**——支持规则权重配置、灰度与运行时调度解释。
2. **低优先级：发布自动化**——补充镜像版本标签、发布回滚流水线和自动备份演练。
3. **持续优化：调度与容量优化**——结合真实流量数据继续优化模型权重、并发与上下文成本。
4. **长周期数据治理**——为管理审计、切换审计和归档数据提供保留策略与统计报表。

### 已知边界

- 默认 SQLite 面向单实例部署；多实例必须连接共享 PostgreSQL，并使用 `postgres` Profile。首次使用全新 PostgreSQL 库时建议先启动一个实例完成 Hibernate 建表，再扩容。
- 每个实例的 Micrometer/Prometheus 指标需由抓取端按实例标签聚合；会话、额度、冷却、审计、限流和并发名额已共享。
- 策略在每个实例使用 15 秒本地缓存；某实例更新策略后本机立即失效，其他实例最多 15 秒后生效，可用 `relay.policy.cache-seconds` 调整。
- 应用内 `AlertEvaluator` 按实例统计本地指标并用滚动窗口评估；生产多实例告警以 Prometheus/Alertmanager 聚合规则为准。
- 手动清理仅操作 `archived_sessions` 归档表，必须提供 `archivedBefore` 或 `expiredBefore`；活跃会话过期清理仍由定时维护任务负责。
- 单 Key RPM 为 0 表示不启用该维度限制；过期 Key 在认证阶段返回 401，`last_used_at` 不更新。管理审计当前记录写操作，不记录只读查询，也不包含原始 Key/token。
- 模型成本字段来自 OpenRouter `pricing.prompt/completion`（USD/token）；免费模型通常为 0。当前评分规则以代码/Bean 组合配置，不支持运行时热更新。
- 请求类型目前区分 `TOOL_CALL`、`STREAMING`、`STANDARD`；工具请求会对不支持 `tools` 的模型加惩罚，流式/标准请求主要结合上下文与成本规则综合评分。
- Docker 镜像实际构建需要可用 Docker daemon；PostgreSQL 备份/恢复脚本需要 `pg_dump`/`pg_restore`/`psql` 或容器化 PostgreSQL 客户端，首次上线前应做真实恢复演练。
- 模型禁用会同时阻止自动路由与显式模型调用；手动冷却仅影响自动路由/回退候选，显式指定模型仍可调用（除非同时禁用）。模型优先级修改影响调度与回退顺序。
- 策略中的优先级上限仅约束自动路由及其回退候选，不阻止显式指定模型；请求自带的 `priority` 只能进一步收窄，不能突破策略上限。
- 日额度和请求窗口在入口调度时按 API Key 跨模型合计检查；已并发进入的在途请求可能产生有限超额，单模型账本写入本身保持原子。
- 新产生的助手消息记录 `model` 与 `upstream_model`；历史旧消息缺少该字段时保持为空，读取兼容。
- 切换审计按成功切换请求记录切换前后模型、分类原因、上游原始 HTTP 状态、错误类型/消息、累计退避与重试次数以及调用方用户/API Key；旧记录新增字段为 `null` 或 `0`。普通用户查询仅返回本人记录，管理员可查看全部；旧 `/v1/switches` 仍返回最近 1000 条列表。
- 自动路由流式在首字节前全部候选失败时，HTTP 已进入流式响应，以 SSE error 事件返回。

---

## 2026-12-20：切换审计增强

### 一、阶段判断

- 上一轮管理接口完成后测试为 157 项全绿。
- 开发日志下一项为切换审计增强：原切换记录仅保存时间、会话、前后模型、固定原因和状态，无法查询调用方、上游错误、退避重试细节，也缺少多条件过滤、分页与统计能力。
- 本轮在保持旧 `GET /v1/switches` 列表契约和旧记录写入方法兼容的前提下，补齐切换上下文与审计查询分析能力。

### 二、已实现能力

- `SwitchRecord` / `model_switches` 新增字段：
  - `userId`、`apiKeyId`：调用方用户与 API Key（兼容历史空值）。
  - `upstreamStatus`：上游原始 HTTP 状态；`ApiException` 新增可选上游状态并保留 504 等原始值。
  - `errorType`、`errorMessage`：异常编码与截断后的错误消息（最多 500 字符）。
  - `backoffMillis`、`retryCount`：本次切换累计退避时长与限流重试次数。
  - `id`：数据库主键，便于追踪记录。
- 切换原因细分：429 记录 `rate_limit`，区域 403 记录 `region_blocked`，超时记录 `timeout`，其余保持 `upstream_failure`；非流式区域 403 同样进入同池回退。
- 非流式与流式执行器均记录调用方信息、最后失败异常、原始上游状态、累计退避与重试；旧 4 参数 `SwitchRecorder.record(...)` 与 6 参数 `SwitchRecord` 构造器继续兼容。
- 新增 `SwitchAuditService`：
  - 支持 `sessionId`、`fromModel`、`toModel`、`reason`、`status`、`userId`、`apiKeyId`、`upstreamStatus`、`from`、`to` 多条件组合过滤。
  - 分页默认按 `switchTime DESC, id DESC` 排序，`page` 默认 0、`size` 默认 20 且上限 100。
  - 统计返回总数、累计重试、累计/平均退避、首末切换时间，以及按原因、状态、源模型、目标模型、上游状态分组的计数。
- 查询接口：
  - `GET /v1/switches`：保留旧列表返回结构，最多 1000 条；普通用户只看本人记录，管理员可看全部。
  - `GET /v1/switches/page?...`：分页与多条件过滤。
  - `GET /v1/switches/stats?...`：与分页接口相同的过滤条件下返回聚合统计。
  - `from`/`to` 使用 ISO-8601 本地日期时间；格式错误或 `from > to` 返回 400。
- 普通用户即使传入其他 `userId` 也会被强制收窄到本人，管理员可查看全量并按任意用户/API Key 过滤。
- 数据库新增可空列和 `user_id`、`api_key_id`、`reason` 索引，Hibernate `update` 可直接升级旧 SQLite 库；旧记录缺失字段读取为 `null` 或 `0`。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **170 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：切换记录调用方/错误/退避字段落库与截断、失败原因分类与原始上游状态保留、非流式 429 重试与区域 403 回退、流式首数据切换与流式 429 记录。
- 新增覆盖：旧 `/v1/switches` 兼容、普通用户用户范围强制隔离、管理员全量/用户过滤、分页上限、非法时间与倒置时间范围 400。
- 新增真实 SQLite 集成测试：多种切换记录写入后按模型/状态/时间过滤分页，并聚合统计原因、状态、模型与上游状态分布；原有 157 项链路全部继续通过。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar 与模拟 OpenRouter 上游，使用独立 SQLite 和随机端口；不写入上游密钥。
- 通过真实 HTTP `POST /v1/chat/completions` 自动路由触发三种切换：
  - 限流：`z-ai/glm-5.3:free` → `~z-ai/glm-latest:free`，记录 `reason=rate_limit`、`upstreamStatus=429`、`errorType=rate_limited`、`retryCount=1`、`backoffMillis=1000`。
  - 区域限制：`recursive/~flint-latest:free` → `z-ai/glm-5.3:free`，记录 `reason=region_blocked`、`upstreamStatus=403`。
  - 超时：`scaledown/toolcall:free` → `z-ai/glm-5.3:free`，记录 `reason=timeout`、`upstreamStatus=504`、`errorType=upstream_error`。
- 管理员另触发一条限流切换后，在线核对：
  - 管理员分页总数 4，普通用户分页总数 3；普通用户传入管理员 `userId` 仍仅返回 3 条，管理员按普通用户过滤返回 3 条。
  - 按 `reason`、`upstreamStatus` 过滤命中正确；`page=1&size=1` 返回第 2 页 1 条，`size=500` 被限制为 100。
  - 旧 `GET /v1/switches` 返回普通用户 3 条列表；`/v1/switches/stats` 返回总数 3、累计重试 1、累计退避 1000ms、平均 333.33ms，原因分布为 `rate_limit/region_blocked/timeout` 各 1，上游状态为 `429/403/504` 各 1。
  - 非法时间格式和 `from > to` 均返回 400。
- 在线验证使用的临时服务、SQLite 数据库、模拟上游和状态文件均已清理，临时端口已释放。

### 五、后续方向

1. **调度规则运维化**：支持规则权重配置、灰度与运行时调度解释。
2. **发布自动化**：补充镜像版本标签、发布回滚流水线和自动备份演练。
3. **持续优化**：结合真实流量数据继续优化模型权重、并发与上下文成本。
4. **长周期数据治理**：为管理审计、切换审计和归档数据提供保留策略与统计报表。

---

## 2026-12-20：管理接口

### 一、阶段判断

- 上一轮部署与容量治理完成后测试为 145 项全绿。
- 开发日志下一项为管理接口：此前模型只能由每日刷新维护，管理员无法即时禁用、降级或冷却；额度只能通过通用策略接口修改，缺少当日用量查看与重置能力。
- 本轮补齐模型控制与额度运维接口，并统一写入管理审计。

### 二、已实现能力

- 模型管理接口（`ADMIN`）：
  - `GET /v1/admin/models`：返回全部模型，包含禁用模型。
  - `GET /v1/admin/models/detail?modelId=...`
  - `POST /v1/admin/models/disable?modelId=...`、`enable`
  - `PUT /v1/admin/models/priority?modelId=...`：设置 0–99 优先级数值。
  - `POST /v1/admin/models/downgrade?modelId=...`：支持指定目标优先级或默认增加 delta（默认 1）实现手动降级。
  - `POST /v1/admin/models/cooldown?modelId=...`：支持 `until` 或 `durationSeconds`（默认 1800 秒）。
  - `DELETE /v1/admin/models/cooldown?modelId=...`
- 模型管理语义：
  - 禁用模型从 `listEnabled` 排除，自动路由和显式指定模型均拒绝。
  - 手动优先级修改持久化到模型表，参与自动评分与回退候选顺序。
  - 手动冷却设置 `rateLimitedUntil`，自动路由和回退跳过；显式指定模型仍可绕过冷却。
- 额度管理接口（`ADMIN`）：
  - `GET /v1/admin/quotas/{apiKeyId}`：返回有效额度策略、当日总 token/请求数及各模型明细。
  - `PUT /v1/admin/quotas/{apiKeyId}`：调整 API Key 日 token 额度、请求窗口，支持 `resetToday=true` 删除当日额度与请求计数。
- `PolicyService.updateQuotaLimits` 仅更新额度字段，保留调度优先级、调度权重与启用状态，避免覆盖已有调度策略。
- 管理审计新增动作：`model.disable`、`model.enable`、`model.priority.update`、`model.cooldown.set`、`model.cooldown.clear`、`quota.adjust`、`quota.adjust.reset`。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **157 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：模型启用/禁用、优先级上限钳制、全部模型列表、手动降级、冷却设置/清除与审计。
- 新增覆盖：额度快照聚合、额度策略更新保留调度字段、当日用量重置、管理员权限与审计。
- 新增真实 JPA 集成测试：模型禁用/恢复、优先级修改/恢复、冷却设置/清除，以及 API Key 额度调整、记录用量后重置为 0。
- 原有调度、认证、归档、告警、部署和会话测试全部继续通过。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar，配置管理员用户名；无需上游模型即可验证管理链路。
- 管理员模型列表返回 10 个默认模型。
- 禁用 `z-ai/glm-5.3:free` 后公共 `/v1/models` 不再包含该模型，重新启用后恢复。
- 手动降级 delta=2 后优先级由 0 变为 2，再通过优先级接口恢复为 0。
- 手动冷却 60 秒后返回 `rateLimitedUntil`，清除后字段为空。
- 额度调整后有效日额度 12345、请求窗口 7；重置后当日用量为 0，再次读取策略保持一致。
- 普通用户访问管理员模型接口返回 403。
- 管理审计记录 8 条操作，覆盖模型禁用、启用、优先级、冷却设置/清除和额度调整/重置。
- 在线验证使用的临时服务、隔离数据库和用户数据均已清理。

### 五、后续方向

1. **切换审计增强**：为切换审计增加多条件过滤、分页和统计能力。
2. **调度规则运维化**：支持规则权重配置、灰度与运行时查看调度解释。
3. **发布自动化**：补充镜像版本标签、发布回滚流水线和自动备份演练。
4. **持续优化**：结合真实流量数据优化模型权重、并发与上下文成本。

---
## 2026-12-20：部署与容量治理

### 一、阶段判断

- 上一轮调度策略扩展完成后测试为 145 项全绿。
- 开发日志下一项为部署与容量治理：项目已有监控告警，但缺少标准容器镜像、生产 Compose、优雅停机、备份恢复脚本、容量模型与告警处置手册。
- 本轮以“可部署、可备份、可恢复、可扩容、可处置告警”为目标补齐运维交付物。

### 二、已实现能力

- 容器化：
  - `ops/docker/Dockerfile` 多阶段构建，Maven + JDK 21 编译，JRE 21 运行，非 root 用户 `relay`，内置 curl 健康检查。
  - `.dockerignore` 排除 Git、IDE、构建产物、本地数据库与临时文件。
  - `ops/docker/docker-compose.yml` 启动 Relay + PostgreSQL 16，包含健康检查、持久化卷、环境变量注入和 45 秒停止宽限。
  - `ops/docker/.env.example` 提供本地启动模板，`.env`、`ops/docker/.env` 与 `backups/` 已加入 `.gitignore`。
- 运行时支持：
  - `server.shutdown=graceful`、`spring.lifecycle.timeout-per-shutdown-phase=30s`，支持滚动升级优雅摘流。
  - PostgreSQL Profile 支持 `RELAY_DB_POOL_SIZE` 配置 Hikari 最大连接数。
- 备份恢复：
  - `ops/scripts/backup-postgres.sh`：自定义格式 `pg_dump`、`pg_restore --list` 校验、SHA-256、可选模型快照备份和保留天数清理。
  - `ops/scripts/restore-postgres.sh`：要求停止实例并显式确认，支持校验文件和 `--single-transaction --clean --if-exists` 恢复及快照恢复。
  - `ops/scripts/backup-sqlite.ps1`、`restore-sqlite.ps1`：优先使用 `sqlite3 .backup`，无 sqlite3 时要求停机确认后复制；包含 SHA-256 校验、模型快照和 WAL 安全处理。
- 运维文档：
  - `ops/operations/deployment.md`：单机/多实例、环境变量、首次建表、滚动升级、回滚、备份恢复和安全基线。
  - `ops/operations/capacity-planning.md`：上游 RPM/共享并发/数据库连接公式、实例与连接预算、存储增长、扩容触发条件和压测清单。
  - `ops/operations/alert-runbook.md`：覆盖 8 条 Prometheus 告警及 `relay_alert_active` 的排查、缓解和恢复确认。
  - `ops/operations/README.md` 汇总运维入口。

### 三、验证结果

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd test`。
- Java 自动化测试保持 **145 项，失败 0，错误 0，`BUILD SUCCESS`**（本轮未新增 Java 单元测试）。
- `docker compose -f ops/docker/docker-compose.yml config` 校验通过，Compose 变量、服务依赖、环境变量与卷映射正确。
- `backup-sqlite.ps1`、`restore-sqlite.ps1` 通过 PowerShell 语法解析。
- 使用隔离目录实际执行 SQLite 备份与恢复：备份文件、SHA-256、模型快照均生成；恢复数据库哈希与原始库完全一致，快照恢复成功。
- 当前环境 Docker daemon 与 WSL 未运行，因此未实际执行镜像 build、Compose 启动和 PostgreSQL 备份脚本真实数据库恢复；文档已明确上线前需在目标环境完成恢复演练。

### 四、真实运行说明

- 本轮未发起新的上游聊天请求；验证聚焦部署配置和本地备份恢复脚本。
- 生产上线前建议按 `deployment.md` 执行：Compose 构建、首次建表、双实例并发会话验证、PostgreSQL 备份恢复演练和 Prometheus 告警演练。

### 五、后续方向

1. **管理接口**：提供模型禁用、手动降级、手动冷却和额度调整等管理接口。
2. **切换审计增强**：为切换审计增加多条件过滤、分页和统计能力。
3. **调度规则运维化**：支持规则权重配置、灰度与运行时查看调度解释。
4. **持续优化**：结合真实流量数据继续优化模型权重、并发与上下文成本。

---
## 2026-12-20：调度策略扩展

### 一、阶段判断

- 上一轮认证与配额运维完成后测试为 139 项全绿。
- 开发日志下一项为调度策略扩展：原 `QuotaHealthSchedulerStrategy` 仅按已用额度、健康分和优先级排序，无法感知请求上下文需求、工具请求类型与模型成本。
- 本轮保持 `SchedulerStrategy` 原接口不变，新增上下文感知扩展和可插拔评分规则组合。

### 二、已实现能力

- 新增 `ContextAwareSchedulerStrategy extends SchedulerStrategy`，在不破坏既有调度接口和调用方的情况下接收 `SchedulingContext`。
- 新增 `SchedulingHints`、`RequestType`：
  - `TOOL_CALL`：请求带 `tools`
  - `STREAMING`：`stream=true`
  - `STANDARD`：普通请求
- `SchedulingContext` 携带池、API Key、token 估算、策略优先级、请求权重、所需上下文 token 和请求类型；所需上下文为输入估算与 `max_tokens` 之和。
- 新增 `ModelScoringRule` 可插拔评分接口，返回 0–1 分项得分（越低越优），由权重聚合；`QuotaHealthSchedulerStrategy` 支持传入自定义规则列表。
- 默认 `DefaultSchedulingRules` 包含：
  - `QuotaUsageScoreRule`：已用额度 × 请求权重
  - `HealthScoreRule`：模型健康分
  - `PriorityScoreRule`：模型优先级
  - `ContextFitScoreRule`：优先足够且不过度超配的上下文，上下文不足时施加惩罚
  - `ModelCostScoreRule`：优先低成本模型
  - `RequestTypeScoreRule`：工具请求优先支持 `tools` 的模型
- 模型数据增加 `inputCost`、`outputCost`（USD/token）：
  - 每日快照从 OpenRouter `pricing.prompt`、`pricing.completion` 解析。
  - `models` 表、`ModelInfo`、默认目录和 `/v1/models` 响应均包含成本字段。
- `ModelScheduler` 对上下文感知策略传递请求 hints；对旧 `SchedulerStrategy` 实现保持原有调用路径，兼容现有测试与扩展。
- ChatController 自动路由非流式与流式请求均传入 tools、stream、max_tokens 信息；显式指定模型仍跳过调度评分。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **145 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：低成本模型优先、上下文贴合优先、工具请求优先 tools 模型、自定义规则替换默认规则。
- 新增覆盖：请求类型和 `tokenEstimate + max_tokens` 上下文需求传入上下文策略、OpenRouter pricing 成本解析。
- 原有额度/健康/优先级/冷却调度测试、会话入口测试、模型溯源与多实例测试全部继续通过。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar，配置默认调度优先级 9 以允许全部免费模型参与评分；上游 OpenRouter Key 仅通过进程环境注入。
- 刷新启用 12 个免费模型；`GET /v1/models` 中 12 个模型均包含 `inputCost` 与 `outputCost`，本次免费模型成本均为 `0.0`。
- 发送带 `tools` 和 `max_tokens=64` 的自动路由请求：选中 `~z-ai/glm-latest:free`，该模型 `tools=true`、`contextLength=1048576`，请求正常返回。
- 在线验证使用的临时服务、隔离数据库、模型快照和用户数据均已清理，上游密钥未落盘。

### 五、后续方向

1. **部署与容量治理**：补充容器化、备份恢复、容量规划和告警处置手册。
2. **管理接口**：提供模型禁用、手动降级、手动冷却和额度调整等管理接口。
3. **切换审计增强**：为切换审计增加多条件过滤、分页和统计能力。
4. **持续优化**：结合真实流量数据继续优化模型权重、并发与上下文成本。

---
## 2026-12-20：认证与配额运维增强

### 一、阶段判断

- 上一轮消息级模型溯源完成后测试为 123 项全绿。
- 开发日志下一项为认证与配额运维：此前 API Key 只能创建和鉴权，缺少列表、吊销、过期校验、单 Key 限流、管理员运维与统一管理审计。
- 本轮在保持现有 `ork_` 鉴权协议兼容的前提下补齐完整 Key 生命周期与管理操作追踪。

### 二、已实现能力

- `ApiKeyEntity` 新增 `rate_limit_rpm`（可空兼容旧库，缺省按 0 处理）；认证阶段校验 `expires_at`，过期 Key 返回 401 且不更新 `last_used_at`。
- 创建 Key 请求支持可选 `expiresAt` 与 `rateLimitRpm`；创建时校验过期时间必须晚于当前时间，RPM 范围 0–100000。
- 用户自助接口：
  - `GET /v1/auth/keys`：分页查看自己的 Key（不返回 token/key hash）。
  - `POST /v1/auth/keys`：创建 Key，返回一次性 token 与新字段。
  - `DELETE /v1/auth/keys/{keyId}`：吊销自己的 Key。
- 管理员 Key 运维接口：
  - `GET /v1/admin/keys`、`GET /v1/admin/keys/{keyId}`
  - `POST /v1/admin/keys/{keyId}/revoke`、`POST /v1/admin/keys/{keyId}/enable`
  - `PUT /v1/admin/keys/{keyId}/expiry`（`null` 或 `{}` 清除过期时间）
  - `PUT /v1/admin/keys/{keyId}/rate-limit`
- 单 Key 限流接入共享 `JdbcSlidingWindowRateLimitStrategy`：入口先执行 IP 限流，再按 `relay.apiKey` 执行 Key 维度一分钟滑动窗口，两个维度共享租约与事件表，触发均统计为入口 429。
- 新增 `management_audit` 表与管理操作审计：
  - 字段：操作者用户/Key、动作、目标类型/ID、JSON 详情、时间。
  - `GET /v1/admin/audit` 支持按 `actorUserId`、`action`、`targetType` 分页过滤。
  - 已接入 Key 创建/吊销/启用/过期/限流修改、策略新增/删除、用户租户调整、归档恢复/清理、手动模型刷新。
  - 审计详情不记录原始 API Key、token 或 key hash。
- 所有管理员接口要求 `ADMIN`，普通用户返回 403。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **139 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：Key 列表分页上限、所有权隔离、吊销/启用、过期设置/清除、RPM 校验、过期认证拒绝、创建带过期/RPM Key。
- 新增覆盖：IP + 单 Key 双层限流、跨实例 Key 限流、限流拦截器调用顺序、管理员 Key 权限与审计写入。
- 新增覆盖：审计记录 actor/target/JSON 详情、分页过滤、管理员审计查询权限，以及真实 JPA API Key 生命周期与审计落库。
- 原有会话、归档、策略、监控告警、模型溯源与多实例测试全部继续通过。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar，配置管理员用户名；无需访问上游模型即可完成运维链路验证。
- 普通用户创建 Key：返回 `rateLimitRpm=1`、未来过期时间；用户 Key 列表返回 2 个 Key 且不暴露 token。
- 使用受限 Key 首次访问 `GET /v1/models` 返回 200，同一分钟第二次返回 429（单 Key RPM=1）。
- 管理员将 RPM 调整为 100 后，同一 Key 立即恢复 200。
- 管理员设置过去过期时间后：Key 列表 `expired=true`，认证返回 401；清空过期时间后恢复 200。
- 管理员吊销后认证返回 401，重新启用后恢复 200；普通用户也成功吊销自己的第二个 Key，后续认证返回 401。
- 普通用户访问管理员 Key 列表返回 403。
- 管理员查询审计：记录 5 条 Key 运维审计，动作包含 `api_key.rate_limit.update`、`api_key.expiry.update`、`api_key.revoke`、`api_key.enable`。
- 在线验证使用的临时服务、隔离数据库和用户数据均已清理。

### 五、后续方向

1. **调度策略扩展**：增加基于模型成本、上下文长度、请求类型等可插拔策略。
2. **部署与容量治理**：补充容器化、备份恢复、容量规划和告警处置手册。
3. **管理接口**：提供模型禁用、手动降级、手动冷却和额度调整等管理接口。
4. **持续优化**：结合真实流量数据继续优化模型权重、并发与上下文成本。

---
## 2026-12-20：消息级模型溯源

### 一、阶段判断

- 上一轮归档管理完成后测试为 118 项全绿。
- 开发日志下一项为消息级模型溯源：此前仅在会话级 `current_model` 和切换审计记录模型，无法直接判断某一条助手消息由哪个模型生成。
- 本轮在 `Message` 上记录中转实际模型与上游返回模型，并兼容无溯源字段的客户端历史重发。

### 二、已实现能力

- `Message` 新增：
  - `model`：中转实际选用并落库的模型 ID，对应 `x_relay.model_used`。
  - `upstream_model`：上游响应返回的真实模型 ID，对应 `x_relay.upstream_model`。
- `model` 与 `upstream_model` 使用 `@EqualsAndHashCode.Exclude` 不参与消息相等判断，保证客户端重发不含溯源字段的完整历史时仍可识别公共前缀。
- `SessionConversationManager` 合并完整历史时保留服务端已存储的前缀对象和模型溯源，只追加客户端新增消息，避免客户端重发历史覆盖旧溯源。
- 非流式入口在返回响应前为 `choices[0].message` 填充 `model/upstream_model`，并同步落库；自动路由回退记录最终成功模型。
- 流式编排器的完成回调新增 `upstreamModel` 参数，流式会话结束时把实际中转模型和上游模型写入助手消息。
- 指定模型、自动路由、回退、视觉翻译最终回答均统一使用最终响应的 `x_relay` 模型信息。
- 归档会话通过原消息 JSON 完整保留溯源字段，恢复后不丢失。
- `OpenRouterAdapter` 序列化请求时仍只发送标准 `role/content/tool_calls/tool_call_id` 字段，不把溯源字段回传给上游模型。
- `Message` 自定义 Jackson 构造器支持读取新旧两种 JSON；旧会话中无 `model/upstream_model` 的消息保持 `null`。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **123 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：`model`/`upstream_model` 序列化与反序列化、模型字段不参与相等与哈希、完整历史重发保留旧溯源、非流式响应与落库、中转模型与上游模型不同值的独立记录、流式会话落库、自动路由回退实际模型。
- 新增适配器协议测试，确认溯源字段不会进入上游请求体。
- 原有会话、归档、策略、监控告警与多实例测试全部继续通过。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar；上游 OpenRouter Key 仅通过进程环境注入。
- 刷新启用 12 个免费模型。
- 非流式自动路由返回 `~z-ai/glm-latest:free`，上游实际模型为 `z-ai/glm-5.3:free`；响应消息和会话助手消息均记录 `model=~z-ai/glm-latest:free`、`upstream_model=z-ai/glm-5.3:free`。
- 客户端重发不含溯源字段的完整历史并追加新问题：会话消息数由 2 增至 4，旧助手消息的 `model/upstream_model` 完整保留，新助手消息记录最新模型。
- 自动路由流式请求返回 `HTTP 200` 和 `[DONE]`；流式会话助手消息记录 `model=~z-ai/glm-latest:free`、`upstream_model=z-ai/glm-5.3:free`。
- 在线验证使用的临时服务、隔离数据库、模型快照和用户数据均已清理，上游密钥未落盘。

### 五、后续方向

1. **认证与配额运维增强**：补充 API Key 列表、吊销、过期、单 Key 限流和管理操作审计。
2. **部署与容量治理**：补充容器化、备份恢复、容量规划和告警处置手册。
3. **审计查询增强**：为切换审计增加多条件过滤、分页和统计能力。
4. **调度与容量优化**：结合真实流量数据优化模型权重、并发与上下文成本。

---

## 2026-12-20：归档管理增强

### 一、阶段判断

- 上一轮监控告警完成后测试为 108 项全绿。
- 开发日志下一优先项为归档管理：此前冷表只能由定时任务迁移和通过 `GET /v1/sessions/{id}` 透明读取，缺少管理员分页查询、详情、统计、手动恢复和安全清理。
- 本轮复用共享 `session:<id>` 租约，保证管理员恢复/清理与会话续聊、其他实例操作互斥。

### 二、已实现能力

- `archived_sessions` 增加 `archived_at` 索引，提升按归档时间查询和清理效率。
- `ArchivedSessionRepository` 增加分页查询、按用户过滤、清理候选查询、过期计数、消息总数和归档/过期时间范围统计查询。
- 新增 `SessionArchiveService`：
  - 分页列表：默认按 `archived_at` 倒序，支持 `userId` 过滤，页大小限制 1–100。
  - 归档详情：返回完整消息列表和归档元数据。
  - 手动恢复：先获取 `session:<id>` 共享租约，再在独立事务中迁回 `sessions` 主表、删除冷表记录、刷新 `updated_at` 与 `expires_at`；若主表已存在同 ID 会话返回 409。
  - 手动清理：必须指定 `archivedBefore` 或 `expiredBefore` 至少一个；支持 `limit`（默认归档批大小，最大 1000）与 `dryRun`；每条候选都先获取会话租约，锁不可用或数据已变化则跳过，删除前在事务内重新校验条件。
  - 统计：返回活跃会话数、活跃过期数、归档数、归档过期数、归档消息总数、归档/过期时间范围和当前归档/保留天数配置。
- 新增管理员接口：
  - `GET /v1/admin/sessions/archived?userId=&page=0&size=20`
  - `GET /v1/admin/sessions/archived/stats`
  - `GET /v1/admin/sessions/archived/{sessionId}`
  - `POST /v1/admin/sessions/archived/{sessionId}/restore`
  - `POST /v1/admin/sessions/archived/cleanup`
- 所有归档管理接口校验 `ADMIN` 角色，普通用户返回 403。
- 清理与恢复与在线续聊共用同一会话锁，避免跨实例覆盖；手动恢复不会修改既有消息内容和 `created_at`。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **118 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：分页与页大小上限、用户过滤、归档详情消息、恢复后主表/冷表变化与过期刷新、dry-run 不删除、锁占用跳过、实际删除、清理条件校验和统计聚合。
- 新增管理员控制器测试：非管理员 403、列表映射、恢复响应和 dry-run 清理响应。
- 新增真实 SQLite 集成测试：会话归档 → 管理员列表/详情/统计 → 手动恢复 → 再次归档 → 手动清理，全链路通过。
- 原有归档续聊透明恢复、会话续接、策略、监控告警与多实例测试全部继续通过。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar，配置管理员用户名与 3 秒会话维护周期；上游 OpenRouter Key 仅通过进程环境注入。
- 刷新启用 12 个免费模型，自动路由聊天成功返回 `~z-ai/glm-latest:free`，生成含 2 条消息的指定会话。
- 将隔离库中的会话更新时间老化到 10 天前，定时维护任务自动归档该会话。
- 普通用户访问归档管理接口返回 403。
- 管理员归档列表成功找到该会话；详情返回 `status=archived`、`messageCount=2`；统计返回归档会话 1、归档消息 2。
- 手动恢复成功：返回 `status=active`、`messageCount=2`，主表恢复且冷表记录删除；再次老化后重新归档。
- 手动清理 `dryRun=true` 命中 1 条但删除 0 条；`dryRun=false` 实际删除 1 条，归档列表随后为 0。
- 在线验证使用的临时服务、隔离数据库、模型快照和用户数据均已清理，上游密钥未落盘。

### 五、后续方向

1. **消息级模型溯源**：在助手消息中保存实际响应模型，与切换审计形成完整追溯。
2. **认证与配额运维增强**：补充 API Key 列表、吊销、过期、单 Key 限流和管理操作审计。
3. **部署与容量治理**：补充容器化、备份恢复、容量规划和告警处置手册。
4. **审计查询增强**：为切换审计增加多条件过滤、分页和统计能力。

---

## 2026-12-20：监控告警与多实例看板

### 一、阶段判断

- 上一轮差异化配额与调度完成后测试为 102 项全绿。
- 开发日志下一优先项为监控告警：已有基础计数器，但缺少 Prometheus Registry 依赖、完整失败分母、统一阈值评估和多实例聚合看板。
- 本轮同时补齐应用内自检告警与生产级 Prometheus/Alertmanager/Grafana 资产。

### 二、已实现能力

- 新增 `micrometer-registry-prometheus` 依赖，真实进程 `/actuator/prometheus` 正常暴露 4 个 Actuator 端点。
- 补齐指标埋点：
  - `relay.entry.requests`：所有入口请求计数，作为入口 429 与队列拒绝率分母。
  - `relay.upstream.attempts{model,result}`：每次上游尝试的成功/失败计数，作为上游错误率与 429 冷却率分母。
  - `relay.chat.requests{result}`：补齐非流式/流式同步失败与流式兜底失败计数。
  - `relay.upstream.queue.active`：当前实例占用的共享上游并发槽位。
- 新增 `AlertEvaluator`：
  - 默认每 60 秒评估、5 分钟滚动窗口、最少 5 个样本。
  - 监控 5 个阈值：队列拒绝率 5%、入口 429 率 10%、上游 429 冷却率 5%、模型切换率 50%、上游错误率 5%。
  - 输出 `relay.alert.rate{alert}` 与 `relay.alert.active{alert}` 指标，仅在状态切换时输出告警/恢复日志。
  - 窗口按时间裁剪历史样本，避免单个采样周期无新事件时告警瞬间消失。
- 新增管理员接口 `GET /v1/admin/alerts`，返回最近评估时间及每个告警的速率、阈值、分子、分母、样本数和激活状态。
- 新增 `ops/monitoring` 运维资产：
  - `prometheus.yml`：多实例 `/actuator/prometheus` 抓取配置。
  - `alerts.yml`：5 个比率告警、队列饱和、实例不可抓取、应用内告警激活，共 8 条规则。
  - `grafana-dashboard.json`：12 个面板，按 `instance`、`model`、`reason` 等维度聚合多实例指标。
  - `README.md`：指标口径、启动步骤与应用内阈值配置说明。
- 新增配置：`relay.alert.enabled`、`evaluation-interval-millis`、`window-millis`、`initial-delay-millis`、`minimum-samples` 及 5 个阈值。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **108 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：5 类阈值同时触发、流量恢复后自动解除、滚动窗口过期解除、最小样本抑制、管理员告警权限与响应。
- 新增真实随机端口集成测试，确认 `/actuator/prometheus` 返回 `HTTP 200` 且包含入口指标、上游尝试指标和应用内告警指标。
- 监控 YAML 使用 PyYAML 解析校验，Grafana Dashboard 使用 JSON 解析校验，共 12 个面板；所有告警表达式指标名与实现一致。
- 原有会话、流式、多实例协调、策略调度与并发额度测试全部继续通过。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar，配置入口限流 4 RPM、告警评估周期 3 秒、60 秒窗口、最小样本 1；上游 OpenRouter Key 仅通过进程环境注入。
- 刷新启用 12 个免费模型，自动路由聊天成功返回 `~z-ai/glm-latest:free`。
- 同一出口 IP 在窗口内第 5 个入口请求返回 `HTTP 429`。
- 告警评估器输出：`entry_rate_limit_rate` 速率 `0.2000`、阈值 `0.1000`、样本 `5`，状态激活。
- `GET /v1/admin/alerts` 返回 `active=true`、`rate=0.2`、`samples=5`。
- `/actuator/prometheus` 返回入口请求、入口 429、上游尝试、聊天结果等指标；`relay_alert_active{alert="entry_rate_limit_rate"}` 为 `1.0`。
- 在线验证使用的临时服务、隔离数据库、模型快照和用户数据均已清理，上游密钥未落盘。

### 五、后续方向

1. **归档管理增强**：提供归档列表、手动恢复、手动清理和统计接口。
2. **消息级模型溯源**：在助手消息中保存实际响应模型，与切换审计形成完整追溯。
3. **认证与配额运维增强**：补充 API Key 列表、吊销、过期、单 Key 限流和管理操作审计。
4. **部署与容量治理**：补充容器化、备份恢复、容量规划和告警处置手册。

---

## 2026-12-20：差异化配额与调度

### 一、阶段判断

- 上一轮多实例状态共享完成后测试为 92 项全绿。
- 开发日志下一高优先级为差异化配额与调度：所有 API Key 原先共用同一日额度、请求窗口和调度参数，无法区分租户、用户或单个 Key。
- 本轮采用 `DEFAULT → TENANT → USER → API_KEY` 四层策略继承，窄范围覆盖宽范围；未配置字段继续继承，禁用策略自动忽略。

### 二、已实现能力

- 新增 `relay_policies` 表与 `RelayPolicyEntity`，支持 `DEFAULT`、`TENANT`、`USER`、`API_KEY` 四类作用域，`(scope_type, scope_id)` 唯一。
- 策略字段包括：`daily_token_limit`、`request_window_limit`、`scheduling_priority_limit`、`scheduling_weight` 与 `enabled`；数值字段为空表示继承，限额为 0 表示不限制。
- 新增 `PolicyService`：按 DEFAULT → TENANT → USER → API_KEY 顺序解析有效策略；使用 15 秒 Caffeine 缓存，策略写入、删除或用户租户变更时立即清空本实例缓存。
- `UserEntity` 增加 `tenant_id`（默认 `default`）；为兼容旧 SQLite 库，数据库列允许为空，服务层统一回退到 `default`。
- 新增管理员引导：配置 `RELAY_ADMIN_USERNAME` 后，使用该用户名注册的首个用户获得 `ADMIN` 角色。
- 新增管理员接口：
  - `GET /v1/admin/policies`、`GET /v1/admin/policies/{scopeType}/{scopeId}`
  - `PUT /v1/admin/policies/{scopeType}/{scopeId}`、`DELETE /v1/admin/policies/{scopeType}/{scopeId}`
  - `GET /v1/admin/policies/effective/{apiKeyId}`
  - `PUT /v1/admin/users/{userId}/tenant`
- 所有管理员接口校验 `ADMIN` 角色；普通用户访问返回 403。
- 注册响应新增 `apiKeyId`；`POST /v1/auth/keys` 修正为返回真实 key ID 与新密钥 token。
- 额度账本接入有效策略：日额度与请求窗口按 **API Key 跨模型合计**检查，避免切换模型绕过限制；原子更新同步写入策略限额。
- `x_relay.quota_used` 改为该 API Key 当日跨模型合计用量，`x_relay.quota_limit` 返回有效策略日额度；单模型用量仍用于调度器负载均衡排序。
- `ModelScheduler` 接入策略：请求自带 `priority` 只能收窄策略上限，不能突破；`scheduling_weight` 作为请求权重乘数；自动路由回退候选同样遵守优先级上限。
- 显式指定模型的调用不受自动路由优先级上限影响，但仍受策略额度与请求窗口约束。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **102 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：四层策略继承与禁用策略忽略、策略缓存失效、租户迁移后策略切换、管理员/普通用户权限隔离、策略 CRUD 参数映射。
- 新增覆盖：策略优先级只能被请求收窄、调度权重乘数、策略化日额度与请求窗口、跨模型合计额度检查、管理员引导角色与默认租户。
- 原有会话、流式、多实例协调、共享限流和额度并发测试全部继续通过。
- 使用工作区现有 4 用户旧版 SQLite 数据库副本启动新 Jar，Hibernate 自动增加 `users.tenant_id` 与 `relay_policies` 表，既有用户数据完整保留。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar，配置 `RELAY_ADMIN_USERNAME=policyadmin`；上游 OpenRouter Key 仅通过进程环境注入。
- 管理员注册成功并获得可用 `apiKeyId`；普通用户尝试调用策略管理接口返回 `403`。
- 管理员将普通用户分配到 `tenant-gold-*` 租户，并配置租户策略：日额度 `500000`、请求窗口 `2`、优先级上限 `1`、权重 `1.5`。
- 再配置 API Key 策略：请求窗口 `1`、优先级上限 `2`，其余字段留空继承租户。
- 查询有效策略得到：日额度 `500000`、请求窗口 `1`、优先级上限 `2`、权重 `1.5`，证明 API Key → 用户 → 租户继承正确。
- 刷新启用 12 个免费模型后，普通用户第一轮自动路由成功，返回 `~z-ai/glm-latest:free`，`quota_used=97`、`quota_limit=500000`。
- 同一普通用户第二轮请求被请求窗口拦截，返回 `HTTP 503`。
- 管理员将 API Key 请求窗口动态放宽到 `2` 后，第三轮恢复成功并切换到 `z-ai/glm-5.3:free`。
- 隔离库核对：租户策略与 API Key 策略均正确落库；额度记录显示 `~z-ai/glm-latest:free` 使用 97、`z-ai/glm-5.3:free` 使用 256，合计 353；用户角色与租户分配正确。
- 在线验证使用的临时服务、隔离数据库、模型快照和用户数据均已清理，上游密钥未落盘。

### 五、后续方向

1. **监控告警**：为队列拒绝率、入口 429、上游 429、切换率和错误率增加阈值告警与多实例看板。
2. **归档管理增强**：提供归档列表、手动恢复、手动清理和统计接口。
3. **消息级模型溯源**：在助手消息中保存实际响应模型，与切换审计形成完整追溯。
4. **认证与配额运维增强**：补充 API Key 列表、吊销、过期、单 Key 限流和管理操作审计。

---

## 2026-12-20：多实例状态共享

### 一、阶段判断

- 上一轮已完成跨模型会话上下文续接并保持 82 项测试全绿。
- 开发日志最高优先级为多实例状态共享：会话串行、额度记账、上游并发和入口限流原先依赖 JVM 内状态，多实例会放大上游 RPM、出现同会话消息覆盖和额度丢更新。
- 本轮选择“共享数据库 + 租约锁”方案，不引入 Redis；默认 SQLite 单机模式保持兼容，多实例使用 PostgreSQL Profile。

### 二、已实现能力

- 新增 `LeaseLockManager`、`AbstractLeaseLockManager`、`JdbcLeaseLockManager` 与 `InMemoryLeaseLockManager`，统一提供租约获取、心跳续期、失锁检测、幂等释放和过期接管。
- 新增协调表 `relay_locks`；超长 key 使用 SHA-256 摘要，避免自定义会话 ID 超出数据库列长度。
- `SessionConversationManager` 去除 128 条带哈希信号量，改用 `session:<session_id>` 租约锁；同一会话跨实例严格串行，输出过程中持续续租并在落库前检查租约仍有效。
- `UpstreamRequestGate` 改为共享槽位 `upstream:slot:*`，所有实例共享 `relay.upstream-concurrency.max-requests` 总并发预算。
- 入口限流新增 `JdbcSlidingWindowRateLimitStrategy`：基于 `relay_rate_limit_events` 表实现精确一分钟滑动窗口，同 IP 检查通过短租约串行；IP 以 SHA-256 摘要存储，不落原始地址。
- 额度账本新增数据库原子增量路径：使用确定性主键和 `(api_key_id, model_id, date)` 唯一约束防重复行，更新语句原子累加 token 并封顶日额度，避免多实例读改写丢账。
- 模型刷新、健康探测和会话归档统一使用 `DistributedJobGuard` 任务租约；同一维护任务在多实例中仅由一个实例执行。手动刷新遇到正在执行的刷新返回 409。
- 会话归档任务将任务租约放在数据库事务之外，避免锁记录随事务未提交而不可见。
- 修复健康探测线程池首次执行后永久关闭的问题，改为每次探测创建并回收独立线程池。
- 新增 `CoordinationCleanupScheduler`，定时清理过期租约与过期限流事件。
- 新增 PostgreSQL 运行时驱动与 `application-postgres.properties`，通过 `RELAY_DATABASE_URL`、`RELAY_DATABASE_USERNAME`、`RELAY_DATABASE_PASSWORD` 配置共享数据库。
- 新增协调配置：`relay.coordination.lease-millis`、`session-wait-millis`、`rate-limit-wait-millis`、`upstream-wait-millis`。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **92 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：两个独立 JDBC 锁管理器互斥与释放接管、租约心跳续期、崩溃实例过期租约接管、超长 key 摘要、任务租约互斥、过期锁清理。
- 新增覆盖：两个应用实例共享数据库时同会话并发串行、上游全局并发上限、入口滑动窗口限流、24 并发额度记账无丢失且只生成一行。
- 全量启动测试确认新增协调表、限流事件表和额度唯一约束在 SQLite `create-drop` 库上正常创建。

### 四、真实在线回归

- 在系统临时目录使用打包 Jar、隔离 SQLite 数据库和隔离模型快照启动服务，OpenRouter Key 仅通过进程环境注入，未写入项目配置。
- `POST /v1/models/refresh` 成功拉取并启用 12 个免费模型。
- 自动路由非流式两轮会话续接：第一轮 `~z-ai/glm-latest:free`，第二轮切换为 `z-ai/glm-5.3:free`，第二轮仅发送新问题仍正确回答第一轮代号 `ORBIT-4821`，会话共 4 条消息且最终模型为 `z-ai/glm-5.3:free`。
- 自动路由流式请求返回 `HTTP 200`、`text/event-stream`，包含 `[DONE]` 与 `quota_used/quota_limit`，流式会话共 2 条消息且最终模型正确落库。
- 非流式首轮返回 `quota_used=132`、`quota_limit=1000000000`。
- 在线结束后检查隔离库：`relay_locks` 为 0，说明租约均已正常释放；`relay_rate_limit_events` 与 `api_key_quotas` 均正常写入。
- 在线验证使用的临时服务、隔离数据库、模型快照和用户数据均已清理，上游密钥未落盘。

### 五、后续方向

1. **差异配额与调度**：按用户、租户或 API Key 配置差异化日额度、请求窗口、权重和优先级。
2. **监控告警**：为队列拒绝率、入口 429、上游 429、切换率和错误率增加阈值告警与多实例看板。
3. **归档管理增强**：提供归档列表、手动恢复、手动清理和统计接口。
4. **消息级模型溯源**：在助手消息中保存实际响应模型，与切换审计形成完整追溯。

---

## 2026-12-20：跨模型会话上下文续接

### 一、阶段判断

- 在线诊断确认：此前只有客户端重发完整历史时才能跨模型续接；仅传 `session_id` 时服务端不会把历史送入模型。
- 指定模型非流式不落消息，自动路由非流式不落助手正文，非流式回退后的 `current_model` 也可能停留在调度模型。
- 本轮统一改造会话上下文加载、合并去重、落库、模型切换元数据和上下文裁剪。

### 二、已实现修复

- 新增 `SessionConversationManager`：按 `session_id` 加载主表或归档表历史，将服务端历史与本次 `messages` 合并后交给模型。
- 兼容两种调用方式：客户端只发本轮新消息时自动拼接历史；客户端重发完整历史时识别公共前缀，不重复落库。
- 拒绝访问其他用户的同名会话，避免自定义 `session_id` 覆盖他人会话。
- 采用 128 条带公平信号量做会话级串行保护，同一会话的并发或长流式请求不会互相覆盖消息。
- 自动路由非流式、指定模型非流式、自动路由流式和指定模型流式统一落库用户消息、助手正文和最终实际模型。
- 自动路由先尝试调度器选中的模型，再按顺序回退同池模型；回退后 `x_relay.model_used`、`current_model` 和会话正文均记录实际模型。
- 流式请求在开始前保存用户历史，完成时保存助手正文；失败、超时或客户端断开时释放会话锁和上游并发许可。
- `ContextTrimmer` 将 `max_messages` 作为包含摘要在内的硬上限，摘要覆盖全部被裁剪历史并受总字符预算限制。
- 非流式与流式切换编排器均按当前尝试模型的 `context_length` 分别裁剪请求副本，避免回退到较小上下文模型时超限。

### 三、自动化验证

- 新增会话管理器测试：服务端历史追加、完整历史去重、跨用户隔离、同会话并发串行化。
- 新增控制器测试：非流式 A→B、完整历史去重、流式 A→B、自动路由回退后实际模型与助手正文落库。
- 新增归档续接集成测试：归档会话携带原历史恢复到主表并由模型 B 继续。
- 新增上下文裁剪测试：硬上限、摘要覆盖范围、单条消息上限及非流式/流式按模型裁剪。
- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **82 项，失败 0，错误 0，`BUILD SUCCESS`**。

### 四、真实在线回归

- 指定模型非流式 `recursive/flint-v1.1:free` → `nvidia/nemotron-3.5-lightning:free`：第二轮只发送新问题，模型 B 正确回答第一轮代号 `PINE-7391`，会话共 4 条消息且最终模型为 B。
- 客户端重发完整历史：模型 B 正确回答 `MAPLE-4421`，会话仍为 4 条消息，没有重复保存历史。
- 自动路由非流式：第一轮使用 `~z-ai/glm-latest:free`，第二轮调度到 `z-ai/glm-5.3:free`，模型 B 正确回答 `CEDAR-4826`，会话共 4 条消息。
- 指定模型流式 A→B：模型 B 收到服务端补全的历史并正确回答 `ELM-9137`，SSE 正常结束，会话共 4 条消息且 `current_model` 为模型 B。
- 在线回归使用的临时中转 Key、隔离数据库、日志和快照备份均已清理，原模型快照已恢复。

### 五、后续方向

1. **多实例状态共享**：会话串行锁、会话、额度、切换审计迁移到 Redis 或独立数据库。
2. **差异配额与调度**：支持按用户、租户或 API Key 配置差异化权重与额度。
3. **队列监控告警**：对上游并发队列拒绝率、429 冷却比例和模型切换率接入告警阈值。
4. **归档管理增强**：提供归档列表查询、恢复与手动清理接口。
5. **消息级模型溯源**：在助手消息中记录实际模型，与切换审计形成完整追溯链路。

---

## 2026-12-20：会话归档策略

### 一、阶段判断

- 上一轮已完成流式输出、会话透传、优先级/权重调度与 SQLite 持久化。
- 本轮按后续方向优先补齐会话归档：将长期未活跃但尚未到期的会话迁入冷表，降低 `sessions` 主表扫描与索引体积。
- 改动限定在会话生命周期和持久化层，不改变聊天、调度与上游请求协议。

### 二、归档链路实现

- 新增 `archived_sessions` 表与 `ArchivedSessionEntity`，保留会话正文、模型、消息数、创建/更新/过期时间，并记录 `archived_at`。
- `sessions` 主表增加用户+更新时间、状态+更新时间、过期时间索引；归档表增加用户+更新时间和过期时间索引。
- 新增配置 `relay.session.archive-after-days`（默认 7 天，设为 0 可关闭）与 `relay.session.archive-batch-size`（默认 200）。
- `SessionRetentionScheduler` 改为维护任务：先清理主表和归档表中的过期会话，再按批将超过归档天数且未过期的活跃会话迁入归档表；单批处理避免长时间占用 SQLite 写锁。
- `SqliteSessionStore.find` 支持回退读取归档会话，返回 `status=archived`；`GET /v1/sessions` 仍只扫描活跃主表。
- 归档删除前校验会话状态与 `updated_at` 未变化；若会话刚刚续聊更新，则跳过该条，避免归档任务覆盖新消息。
- 归档会话继续聊天时会自动恢复到主表、追加新消息并刷新过期时间；归档记录同时删除，避免重复数据。
- `SessionController` 返回真实会话状态与 `expires_at`，不再将状态硬编码为 `active`。

### 三、验证结果

- 新增单元测试覆盖：过期主表/归档表清理、批量归档复制、关闭归档开关、归档会话读取与续聊恢复。
- 新增真实 SQLite 集成测试覆盖：JPA 归档查询、迁出主表、冷表读取、续聊恢复及归档记录删除。
- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **69 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 在线回归：使用有效 OpenRouter Key 自动路由聊天成功，返回模型 `z-ai/glm-5.3:free`，会话消息与额度正常落库。
- 在隔离 SQLite 测试库中将会话更新时间和过期时间调整到归档区间并重启服务，归档任务成功迁移会话；`GET /v1/sessions/{session_id}` 返回 `status=archived`，活跃列表不再包含该会话。
- 使用同一 `session_id` 发起 `stream=true` 续聊后会话自动恢复为 `active`，消息数由 1 增至 3，SSE 返回 17 个数据分片并以 `[DONE]` 正常结束。
- 在线回归使用的临时中转 Key、隔离数据库与日志文件均已清理，未写入项目配置。

### 四、后续方向

1. **差异配额与调度**：支持按用户、租户或 API Key 配置差异化权重与额度。
2. **队列监控告警**：对上游并发队列拒绝率、429 冷却比例和模型切换率接入告警阈值。
3. **多实例状态共享**：将会话、额度、切换审计迁移到 Redis 或独立数据库。
4. **归档管理增强**：提供归档列表查询、恢复与手动清理接口。

---

## 2026-12-20：流式输出完整支持

### 一、阶段判断

- 上一轮已完成会话透传、优先级/权重调度、SQLite 持久化与在线回归。
- 本轮补齐此前最高优先级缺口：OpenRouter `stream=true` 的 SSE 增量透传、首字节前切换、流式配额统计与会话落库。
- 非流式链路保持不变，流式链路使用独立编排器，避免影响现有调用方。

### 二、流式链路实现

- `POST /v1/chat/completions` 在 `stream=true` 时返回 `text/event-stream`。
- 新增 `StreamModelSwitchOrchestrator`，自动路由流式请求在首字节前失败时可切换同池备选模型；首字节已提交后不再切换，避免客户端收到混合模型输出。
- 上游响应先同步读取首个 `data:` 事件，确保上游 429/403/超时等错误可进入切换路径；拿到首个增量后转后台持续读取并即时透传。
- SSE 的 `: OPENROUTER PROCESSING` 等注释按标准 SSE 注释转发，不再伪造成 `data:` JSON。
- 每个模型增量附带 `x_relay`：`session_id`、`model_pool`、`model_used`、`upstream_model`、`switched`、`translated`。
- 解析最终 usage 分片时记录额度，并把 `quota_used`、`quota_limit` 写入该分片的 `x_relay`。
- 流式结束时会话落库同时记录用户消息和实际助手正文；仅输出 reasoning 时以 reasoning 文本兜底。
- 指定模型流式入口支持自定义 `session_id`，与自动路由流式共享额度、会话、指标与切换审计。

### 三、流式稳定性修复

- 上游并发闸门句柄改为幂等关闭，避免流式完成回调与客户端断开回调重复释放许可。
- 认证与入口限流拦截器跳过 ASYNC 二次分派，避免流式结束后重复认证、重复计数和 SQLite 写入冲突。
- SQLite 启用 `WAL` 与 `busy_timeout=5000`，关闭 JPA Open-Session-In-View，消除流式完成时的 `SQLITE_BUSY`。
- 异常处理器显式返回 `application/json`，避免流式响应预设 `text/event-stream` 时 JSON 错误无法写出。
- 适配器后台读取失败时返回标准 SSE error 事件并完成流，避免连接悬空。

### 四、在线回归验证

- 指定模型流式请求 `stream=true` 返回 `HTTP 200`、`text/event-stream`，curl 正常退出 0。
- SSE 包含多个模型 JSON 增量分片、`data:[DONE]`，无伪装的 `data:OPENROUTER PROCESSING`。
- 最终分片 `x_relay` 返回 `model_used`、`upstream_model`、`quota_used`、`quota_limit`。
- 自动路由流式请求返回 14 个 JSON 增量分片，`model_used=~z-ai/glm-latest:free`、`upstream_model=z-ai/glm-5.3:free`，`quota_used=54`。
- 指定会话与自动路由会话均可通过 `GET /v1/sessions/{session_id}` 读取到用户消息和实际助手内容。
- 流式完成后服务日志无 `SQLITE_BUSY`、无重复认证异常、无连接提前关闭错误。

### 五、构建与验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **65 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增测试覆盖：流式首字节前切换与审计、首字节提交后不切换、并发许可幂等释放、ASYNC 分派跳过认证与限流、流式编排器基本路径。

### 六、后续方向

1. **会话归档策略**：将长期未活跃但未到期的会话转入归档表，降低主表扫描压力。
2. **差异配额与调度**：支持按用户、租户或 API Key 配置差异化权重与额度。
3. **队列监控告警**：对上游并发队列拒绝率、429 冷却比例和模型切换率接入告警阈值。
4. **多实例状态共享**：将会话、额度、切换审计迁移到 Redis 或独立数据库。

---

## 2026-12-19：会话透传、权重调度与在线回归收尾

### 一、阶段判断

- 上游并发控制、SQLite 会话与额度持久化、可观测性已完成并提交。
- 本轮补齐调度权重、会话保留清理、会话透传修复与有效 OpenRouter Key 在线回归。
- 当前目标仍是免费额度精打细算：优先复用已有会话，按请求权重分配模型额度，避免上游 RPM 被无效请求打满。

### 二、调度策略扩展

- `SchedulerStrategy` 增加优先级与请求权重参数，默认值保持原有行为。
- `ModelScheduler` 支持模型优先级过滤，并按 `used * weight` 排序候选模型。
- `ChatRequest` 支持 `priority`、`weight`，聊天入口按请求参数参与调度，不改变未传参请求的默认排序。

### 三、会话生命周期

- `SqliteSessionStore` 创建和追加消息时写入过期时间，默认保留 30 天。
- 新增 `SessionRetentionScheduler`，按小时清理超过保留天数的会话。
- `SessionStore` 新增 `save` 方法，支持按调用方指定会话 ID 创建或恢复会话。
- 修复 `ChatRequest.session_id` JSON 映射，聊天请求可显式沿用指定会话。

### 四、在线回归验证

- 使用有效 OpenRouter Key，指定自定义会话 ID 发起真实聊天。
- 响应 `HTTP 200`，`x_relay.session_id` 与请求中的 `session_id` 一致。
- `GET /v1/sessions/{session_id}` 能读取到会话消息、消息数量和当前模型。
- `usage`、`x_relay.model_used`、`x_relay.quota_used/quota_limit` 按实际模型返回。
- 请求携带 `priority=1`、`weight=2.0`，调度链路正常选择免费文本模型。

### 五、构建与验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 59 项，失败 0，错误 0，`BUILD SUCCESS`。
- 新增测试覆盖会话 ID 反序列化、指定模型会话透传、优先级与权重调度。

### 六、后续方向

1. **会话归档策略**：将长期未活跃但未到期的会话转入归档表，降低主表扫描压力。
2. **调度策略扩展**：支持按用户、租户或 API Key 配置差异化权重与额度。
3. **队列监控告警**：对上游并发队列拒绝率、429 冷却比例和模型切换率接入告警阈值。
