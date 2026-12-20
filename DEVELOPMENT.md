# OpenRouter 免费模型 API 中转服务开发文档

## 文档说明

- 文档版本：v1.0
- 编写日期：2026-12-20
- 代码版本：核心功能开发完成，测试全量通过
- 目标平台：基于 Spring Boot 3.2，以 OpenRouter 免费模型为上游
- 定位：统一入口、自动路由、额度调度、无缝切换、会话管理、每日模型刷新与健康探测

## 一、项目目标

构建面向 OpenRouter 免费模型的 API 中转服务，为外部调用方提供统一聊天入口，内部自动路由到 OpenRouter 免费模型，尽量降低付费调用，避免直接暴露上游限流、区域限制与模型切换过程。

核心目标：

1. **零付费调用**：全部请求路由到 OpenRouter `:free` 免费模型。
2. **自动调度**：按模型优先级、健康分、按日额度、请求权重选择可用模型。
3. **免费额度精细化**：限制上游并发，记录并按模型复用额度，避免无意义消耗上游 RPM。
4. **无缝切换**：上游 429、区域 403、超时等异常自动切换到同池备选模型。
5. **可扩展**：上游适配、限流策略、调度策略、路由策略均可通过接口扩展。
6. **可观测**：提供聊天、限流、429 冷却、切换、队列等运行指标。

## 二、开发进度总览

| 阶段 | 目标 | 状态 | 说明 |
|---|---|---|---|
| 第一阶段：MVP | 统一入口、用户注册、API Key 鉴权、基础免费模型调用 | 已完成 | 核心入口和认证链路稳定 |
| 第二阶段：调度与切换 | 额度账本、健康分、无缝切换、会话与上下文 | 已完成 | 支持按模型额度与切换审计 |
| 第三阶段：智能路由 | 文本/视觉识别、能力过滤、视觉翻译 | 已完成 | 能力以上游元数据为准 |
| 第四阶段：每日刷新与限流 | 免费模型快照、健康探测、限流策略 | 已完成 | 支持每日刷新、IP 限流、上游并发控制 |
| 第五阶段：可扩展与持久化 | 策略插拔、SQLite 持久化、指标 | 已完成 | 会话、额度、切换审计均已持久化 |
| 第六阶段：流式输出 | stream=true SSE 增量透传、首字节前切换、流式配额与会话 | 已完成 | 支持指定模型与自动路由流式 |
| 第七阶段：会话归档 | 冷热会话分离、批量归档、透明读取与续聊恢复 | 已完成 | 降低 SQLite 主表扫描压力 |
| 第八阶段：跨模型会话续接 | 服务端历史加载、完整历史去重、统一落库、按模型上下文裁剪 | 已完成 | 支持会话在模型间无缝续接 |
| 第九阶段：多实例状态共享 | 数据库租约锁、共享并发/限流、原子额度、任务单实例执行 | 已完成 | 支持共享 PostgreSQL 多实例部署 |
| 第十阶段：差异化配额与调度 | 多级策略继承、管理员接口、按 Key 合计额度/请求窗口、优先级上限与权重 | 已完成 | 支持租户/用户/API Key 差异化运营 |
| 第十一阶段：监控告警与看板 | Prometheus 指标、滚动窗口阈值告警、告警规则与多实例 Dashboard | 已完成 | 支持多实例聚合监控与管理员告警查询 |
| 第十二阶段：归档管理增强 | 归档分页、详情、统计、租约安全恢复与手动清理 | 已完成 | 支持管理员归档运维 |
| 第十三阶段：消息级模型溯源 | 助手消息记录中转模型与上游模型，兼容历史去重和归档 | 已完成 | 支持会话消息级模型追溯 |
| 第十四阶段：认证与配额运维 | API Key 列表、过期、吊销/启用、单 Key RPM、管理审计 | 已完成 | 支持完整 Key 生命周期与运维追踪 |
| 第十五阶段：调度策略扩展 | 上下文感知接口、可插拔评分规则、成本/上下文/请求类型评分 | 已完成 | 支持更精细的自动路由 |
| 第十六阶段：部署与容量治理 | Docker/Compose、优雅停机、备份恢复、容量规划、告警 Runbook | 已完成 | 支持标准化部署与运维 |
| 第十七阶段：管理接口 | 模型禁用/启用、优先级/降级、冷却、额度调整/重置与审计 | 已完成 | 支持在线模型与额度治理 |
| 第十八阶段：切换审计增强 | 切换上下文字段、多条件过滤、分页、聚合统计与用户范围隔离 | 已完成 | 支持切换审计查询与运营分析 |
| 当前状态 | 完整生产运维版本 | 可用版本 | 剩余为规则运维化、发布自动化与长周期数据治理 |

## 三、已实现能力

### 3.1 入口与认证

- `POST /v1/auth/register`：注册用户，自动下发首个可用 API Key。
- `POST /v1/auth/login`：用户登录。
- `POST /v1/auth/keys`：创建新 API Key，支持可选 `expiresAt` 与 `rateLimitRpm`（0–100000），返回真实 `id` 与一次性 `token`。
- `GET /v1/auth/keys`：分页查看当前用户 Key，不返回 token 或 hash。
- `DELETE /v1/auth/keys/{keyId}`：当前用户吊销自己的 Key。
- 注册响应返回 `apiKeyId`，便于后续为具体 API Key 配置策略。
- 配置 `RELAY_ADMIN_USERNAME` 后，使用该用户名注册的用户获得 `ADMIN` 角色。
- 管理员可管理策略、用户租户与 API Key；普通用户访问管理员接口返回 403。
- 管理员 Key 接口：`GET /v1/admin/keys`、`GET /v1/admin/keys/{keyId}`、`POST .../revoke`、`POST .../enable`、`PUT .../expiry`、`PUT .../rate-limit`。
- 认证时校验 `enabled` 与 `expires_at`；过期或停用 Key 返回 401，不刷新 `last_used_at`。
- 所有 `/v1/**` 接口均要求有效 API Key，未认证请求返回 401。
- `POST /v1/chat/completions`：统一聊天入口，支持 `stream=true` 的 SSE 流式输出。

### 3.2 模型与调度

- `GET /v1/models`：返回当前启用免费模型。
- `GET /v1/models/status`：返回模型健康、优先级、模态等状态。
- `POST /v1/models/refresh`：手动拉取 OpenRouter 模型并刷新本地注册表。
- 每日定时拉取 OpenRouter `/api/v1/models`，过滤 `:free` 模型。
- 自动按 `architecture.input_modalities`、`supported_parameters` 识别能力，不硬编码模型能力。
- 按模型优先级、健康分、按日已用额度、请求 `priority`、请求 `weight`、上下文贴合度、模型成本和请求类型综合评分调度。
- 默认评分规则：额度使用、健康分、优先级、上下文贴合度、输入/输出成本、工具请求能力；规则通过 `ModelScoringRule` 可插拔替换。
- 请求上下文包含 `tools/stream/max_tokens` 派生类型与所需上下文 token；显式指定模型不参与自动评分。
- 策略中的 `scheduling_priority_limit` 限制自动路由及回退候选的模型优先级范围；请求自带 `priority` 只能收窄，不能突破策略。
- 策略中的 `scheduling_weight` 作为请求权重乘数，用于调整不同 API Key 在模型间的额度分配节奏。
- 429 冷却中的模型不参与调度，成功调用后清除冷却。
- 每日刷新时保留同名模型的健康和 429 状态。
- 自动路由先尝试调度器选中模型，再按顺序回退同池候选；每个候选按自身 `context_length` 裁剪上下文副本。

### 3.3 切换与审计

- 上游 429、区域 403、超时、模型异常时自动切换到同池备用模型。
- 流式请求在首个增量提交前失败时切换同池备选模型；已开始输出后不切换，避免混入不同模型分片。
- 429 优先使用上游 `Retry-After` 退避，最多进行有限次重试。
- `GET /v1/switches`：兼容旧列表结构，最多返回最近 1000 条；普通用户仅返回本人记录，管理员可查看全部。
- `GET /v1/switches/page`：支持分页和多条件过滤。
- `GET /v1/switches/stats`：返回切换总数、重试/退避汇总及按原因、状态、模型、上游状态分布。
- 切换审计写入共享数据库，记录切换前后模型、原因、上游状态、错误类型/消息、退避重试与调用方用户/API Key。
- 切换后上下文经过裁剪和摘要处理，尽量避免上下文丢失。

### 3.4 会话管理

- `POST /v1/sessions`：创建会话。
- `GET /v1/sessions`：查询当前用户会话列表。
- `GET /v1/sessions/{session_id}`：查询指定会话上下文。
- 聊天请求传入 `session_id` 时自动加载主表或归档历史，并与本次 `messages` 合并；客户端可只发新消息，也可重发完整历史并自动去重。
- 同一会话使用数据库租约锁串行处理，跨实例有效；自动路由、指定模型、流式和非流式入口均保存用户消息、助手正文和最终实际模型。
- 非流式回退后 `current_model` 与 `x_relay.model_used` 记录实际成功模型，避免停留在初始调度模型。
- 每条新产生的助手消息记录 `model`（中转实际选用模型）与 `upstream_model`（上游返回模型）；非流式、流式、自动路由回退和视觉翻译统一填充。
- 模型溯源字段不参与消息语义相等判断；客户端重发不含溯源字段的完整历史时，服务端保留旧消息已有溯源并只追加新增内容。
- 会话创建、追加消息和读取均写入 SQLite。
- 会话默认保留 30 天；长期未活跃但未过期的会话在 7 天后按批迁入 `archived_sessions` 冷表，定时任务同时清理主表和归档表中的过期会话。
- 归档会话仍可按 ID 读取并返回 `status=archived`；继续聊天时自动恢复到主表并刷新过期时间，活跃会话列表仅扫描主表。
- 流式会话开始时保存用户历史，结束时保存助手正文并更新实际模型；异常、超时或客户端断开时释放会话锁与上游并发许可。
- 管理员归档接口：`GET /v1/admin/sessions/archived`、`GET /v1/admin/sessions/archived/{sessionId}`、`GET /v1/admin/sessions/archived/stats`、`POST /v1/admin/sessions/archived/{sessionId}/restore`、`POST /v1/admin/sessions/archived/cleanup`。

### 3.5 额度与并发控制

- 按 API Key 和模型记录当日 token 用量；有效日额度和请求窗口按 API Key 跨模型合计检查，避免切换模型绕过限制。
- 支持 `DEFAULT → TENANT → USER → API_KEY` 四级策略继承；空字段继续继承，`0` 表示不限制。
- 额度账本写入共享数据库，使用确定性主键、自然键唯一约束和原子增量更新，重启与多实例环境下不丢账。
- 响应通过 `x_relay` 返回该 API Key 当日跨模型合计 `quota_used` 与有效策略 `quota_limit`。
- 上游聊天请求使用数据库共享的有界并发槽位，默认全实例合计最大并发 4，避免多实例放大免费 RPM 消耗。
- 队列满时返回 503，并记录队列拒绝指标。
- 入口按出口 IP 执行共享数据库的一分钟滑动窗口限流；在认证后额外按 API Key 的 `rate_limit_rpm` 执行同一共享窗口，0 表示关闭 Key 维度限制。
- IP 与 API Key 两个维度都使用哈希 bucket 与共享租约，多实例合计一致，触发均计入入口 429 指标。

### 3.6 可观测性

- `GET /healthz`：基础健康检查。
- `/actuator/metrics`、`/actuator/prometheus`：运行指标；已引入 `micrometer-registry-prometheus`，真实进程暴露 4 个 Actuator 端点。
- 指标覆盖入口请求、聊天成功/失败、上游尝试成功/失败、模型切换、限流、429 冷却、上游退避、切换原因和上游并发活跃/可用槽位。
- `AlertEvaluator` 使用可配置滚动窗口（默认 5 分钟）评估 5 类阈值：队列拒绝率、入口 429 率、上游 429 冷却率、模型切换率、上游错误率；支持最小样本数抑制和状态切换日志。
- 应用内告警通过 `relay.alert.rate{alert}`、`relay.alert.active{alert}` 指标输出，管理员可通过 `GET /v1/admin/alerts` 查询最近评估结果。
- `ops/monitoring` 提供 Prometheus 抓取配置、8 条告警规则、12 面板 Grafana Dashboard 和运维说明。

### 3.7 响应契约

聊天响应兼容 OpenRouter 风格，并附加中转信息：

```json
{
  "id": "cmpl-xxx",
  "object": "chat.completion",
  "model": "z-ai/glm-5.3:free",
  "choices": [
    {
      "index": 0,
      "message": {
        "role": "assistant",
        "content": "...",
        "model": "z-ai/glm-5.3:free",
        "upstream_model": "~z-ai/glm-latest:free"
      },
      "finish_reason": "stop"
    }
  ],
  "usage": {
    "prompt_tokens": 37,
    "completion_tokens": 522,
    "total_tokens": 559
  },
  "x_relay": {
    "session_id": "s-xxx",
    "model_pool": "text",
    "model_used": "z-ai/glm-5.3:free",
    "upstream_model": "~z-ai/glm-latest:free",
    "switched": false,
    "quota_used": 559,
    "quota_limit": 1000000000
  }
}
```

非流式响应的助手消息体附加 `model` 与 `upstream_model`；流式响应继续通过每个分片的 `x_relay.model_used/upstream_model` 提供模型信息，并在会话完成时将两个字段写入助手消息。`model` 与 `upstream_model` 仅用于中转追踪，不会回传给上游模型。`stream=true` 时返回 `text/event-stream`，每个模型分片保持 OpenRouter 字段并附加 `x_relay`，最终 usage 分片带 `quota_used`/`quota_limit`，以 `data:[DONE]` 结束。上游 `: OPENROUTER PROCESSING` 注释按标准 SSE 注释转发，不伪造成 `data:` 事件。
### 3.8 多实例部署与协调

- 默认配置继续使用 SQLite，适合单实例运行。
- 多实例使用 `postgres` Profile 连接同一个 PostgreSQL 数据库；会话、额度、429 冷却、切换审计、限流事件和协调锁全部共享。
- `relay_locks` 表保存租约锁，租约默认 30 秒并自动心跳续期；实例异常退出后，过期租约可由其他实例接管。
- 同一会话通过 `session:<id>` 锁跨实例串行；上游并发通过 `upstream:slot:*` 共享槽位限制全实例总并发；同一入口 IP 通过短租约串行执行滑动窗口计数。
- 模型刷新、健康探测和会话归档通过任务租约保证同一时刻仅一个实例执行；手动刷新与正在执行的刷新冲突时返回 409。
- `CoordinationCleanupScheduler` 定时清理过期租约与限流事件。
- 监控部署与看板导入参见 `ops/monitoring/README.md`。
- 首次连接全新 PostgreSQL 库时，建议先启动一个实例完成 Hibernate 建表，再启动其余实例。

### 3.9 差异化配额与策略管理

- `relay_policies` 表保存作用域策略，支持 `DEFAULT`、`TENANT`、`USER`、`API_KEY`，`(scope_type, scope_id)` 唯一。
- 解析顺序为 `DEFAULT → TENANT → USER → API_KEY`，窄作用域覆盖宽作用域；禁用策略忽略，空字段继承。
- 策略字段：`daily_token_limit`、`request_window_limit`、`scheduling_priority_limit`、`scheduling_weight`、`enabled`。
- 策略服务使用 15 秒 Caffeine 缓存；策略写入、删除和租户调整会使本实例缓存立即失效，其他实例最多 15 秒后生效。
- 用户通过 `UserEntity.tenant_id` 归属租户，默认 `default`；管理员接口：`PUT /v1/admin/users/{userId}/tenant`。
- 策略管理接口：`GET /v1/admin/policies`、`GET /v1/admin/policies/{scopeType}/{scopeId}`、`PUT /v1/admin/policies/{scopeType}/{scopeId}`、`DELETE /v1/admin/policies/{scopeType}/{scopeId}`、`GET /v1/admin/policies/effective/{apiKeyId}`。
- 显式指定模型的请求不应用自动路由优先级上限，但仍受策略日额度与请求窗口约束。

### 3.10 归档管理增强

- `archived_sessions.archived_at` 增加索引，支持按归档时间分页、候选清理和范围统计。
- `GET /v1/admin/sessions/archived`：按 `archived_at` 倒序分页返回归档元数据，支持 `userId` 过滤，页大小限制 1–100。
- `GET /v1/admin/sessions/archived/{sessionId}`：返回归档会话完整消息和状态。
- `GET /v1/admin/sessions/archived/stats`：返回活跃/归档数量、过期数量、归档消息总量、归档/过期时间范围及归档/保留配置。
- `POST /v1/admin/sessions/archived/{sessionId}/restore`：通过共享 `session:<id>` 租约串行执行，迁回主表并删除冷表记录，刷新 `updated_at` 与 `expires_at`；若主表已有同 ID 会话返回 409。
- `POST /v1/admin/sessions/archived/cleanup`：支持 `archivedBefore`、`expiredBefore`、`limit`、`dryRun`；至少指定一个截止时间，默认 limit 为归档批大小、上限 1000。实际清理逐条获取会话租约并在事务内重新校验，锁占用或数据变化则跳过。
- 手动清理仅处理归档表；活跃会话的过期清理仍由定时维护任务负责。
- 所有归档管理接口要求 `ADMIN` 角色，普通用户返回 403。
### 3.11 消息级模型溯源

- `Message` 增加 `model` 与 `upstream_model`：
  - `model` 对应 `x_relay.model_used`，表示中转实际选用模型。
  - `upstream_model` 对应 `x_relay.upstream_model`，表示上游响应返回模型。
- 非流式入口在返回响应前更新 `choices[0].message` 并同步写入会话；自动路由回退记录最终成功模型。
- 流式编排器完成回调传递 `upstreamModel`，会话结束时将实际中转模型和上游模型写入助手消息。
- 模型溯源字段使用 `@EqualsAndHashCode.Exclude` 不参与消息相等判断，避免客户端历史缺少溯源字段时去重失败。
- `SessionConversationManager` 在完整历史公共前缀匹配时保留服务端旧消息对象和溯源，只追加客户端新增部分。
- `Message` 的 Jackson 构造器兼容旧消息，缺少两个字段时保持 `null`。
- `OpenRouterAdapter` 向上游发送消息时过滤溯源字段，仅发送标准 `role/content/tool_calls/tool_call_id`。
- 归档与恢复通过消息 JSON 原样保留溯源字段。
### 3.12 认证与配额运维、管理审计

- API Key 字段：`enabled`、`expires_at`、`rate_limit_rpm`、`last_used_at`；旧库 `rate_limit_rpm` 为空时按 0 处理。
- 创建 Key 校验过期时间晚于当前时间、RPM 在 0–100000；管理员可将过期时间设置为过去立即失效，或传 `null/{ }` 清除过期时间。
- 用户与管理员 Key 列表均返回 `ApiKeySummaryResponse`，包含 `enabled`、`expired`、`rateLimitRpm`、`createdAt/expiresAt/lastUsedAt`，不返回 key hash 或明文 token。
- 管理员操作接口：
  - `GET /v1/admin/keys?userId=&page=&size=`
  - `GET /v1/admin/keys/{keyId}`
  - `POST /v1/admin/keys/{keyId}/revoke`
  - `POST /v1/admin/keys/{keyId}/enable`
  - `PUT /v1/admin/keys/{keyId}/expiry`
  - `PUT /v1/admin/keys/{keyId}/rate-limit`
- 新增 `management_audit` 表与 `ManagementAuditService`，记录操作者 user/API Key、动作、目标类型/ID、JSON 详情和时间。
- `GET /v1/admin/audit` 支持 `actorUserId`、`action`、`targetType` 分页过滤；管理员权限校验。
- 已接入审计的写操作：API Key 创建/吊销/启用/过期/限流修改、策略 upsert/delete、用户租户调整、归档恢复/清理、手动模型刷新。审计详情不包含 token、原始 Key 或 key hash。
### 3.13 可插拔调度策略

- 保持 `SchedulerStrategy` 原接口不变，新增 `ContextAwareSchedulerStrategy` 扩展接口和 `SchedulingContext`。
- `SchedulingHints` 从 ChatRequest 提取：
  - `TOOL_CALL`：请求提供 tools
  - `STREAMING`：stream=true
  - `STANDARD`：普通非工具请求
- 所需上下文 token = 输入 token 估算 + `max_tokens`；`ContextFitScoreRule` 优先足够且不过度超配的模型，上下文不足时施加惩罚。
- `ModelScoringRule` 返回 0–1 分项得分（越低越优），由权重聚合；`QuotaHealthSchedulerStrategy` 支持传入自定义规则列表。
- `DefaultSchedulingRules`：额度使用（权重 1.0）、健康（2.0）、优先级（0.5）、上下文贴合（1.5）、模型成本（1.5）、请求类型（1.0）。
- 模型新增 `inputCost`、`outputCost`（USD/token），每日刷新解析 OpenRouter `pricing.prompt/completion`，并在模型表、`ModelInfo` 和 `/v1/models` 中暴露。
- `ModelScheduler` 对旧 `SchedulerStrategy` 实现继续走旧调用路径，对上下文感知策略传递完整 `SchedulingContext`。
### 3.14 部署与容量治理

- `ops/docker/Dockerfile`：多阶段构建（Maven/JDK 21 -> JRE 21），非 root 用户，curl 健康检查。
- `ops/docker/docker-compose.yml`：Relay + PostgreSQL 16，健康检查、持久化卷、环境变量与 45 秒停止宽限。
- `.dockerignore` 排除 Git、IDE、target、data、日志与临时文件；`.env` 与 `backups/` 加入 `.gitignore`。
- `server.shutdown=graceful` 与 30 秒停机阶段，支持滚动升级；PostgreSQL Profile 支持 `RELAY_DB_POOL_SIZE`。
- PostgreSQL 备份/恢复脚本支持 custom 格式、列表校验、SHA-256、保留期和显式恢复确认。
- SQLite PowerShell 脚本支持 `sqlite3 .backup` 或停机复制、校验、快照和 WAL 安全处理。
- `ops/operations/deployment.md`、`capacity-planning.md`、`alert-runbook.md`、`README.md` 覆盖部署、容量与告警处置。
### 3.15 模型与额度管理接口

- 模型管理（`ADMIN`）：
  - `GET /v1/admin/models`：返回包含禁用模型的全部模型。
  - `GET /v1/admin/models/detail?modelId=...`
  - `POST /v1/admin/models/disable?modelId=...`、`enable`
  - `PUT /v1/admin/models/priority?modelId=...`
  - `POST /v1/admin/models/downgrade?modelId=...`（支持目标优先级或 delta，默认 +1）
  - `POST /v1/admin/models/cooldown?modelId=...`（`until` 或 `durationSeconds`，默认 1800 秒）
  - `DELETE /v1/admin/models/cooldown?modelId=...`
- 禁用模型同时阻止自动路由和显式模型调用；优先级修改影响自动评分与回退顺序；手动冷却只影响自动路由/回退，显式模型仍可调用（除非禁用）。
- 额度管理（`ADMIN`）：
  - `GET /v1/admin/quotas/{apiKeyId}`：有效策略、当日合计 token/请求数和各模型明细。
  - `PUT /v1/admin/quotas/{apiKeyId}`：调整日 token 上限和请求窗口，可设置 `resetToday=true` 清除当日用量。
- 额度调整仅修改 API Key 策略的日额度/请求窗口，保留调度优先级与权重。
- 管理审计覆盖 `model.disable/enable/priority.update/cooldown.set/cooldown.clear`、`quota.adjust`、`quota.adjust.reset`。

### 3.16 切换审计增强

- 切换记录新增 `id`、`userId`、`apiKeyId`、`upstreamStatus`、`errorType`、`errorMessage`、`backoffMillis`、`retryCount`，旧记录缺失字段读取为 `null`/`0`。
- 切换原因细分为 `rate_limit`、`region_blocked`、`timeout` 与通用 `upstream_failure`；`upstreamStatus` 保留上游原始 HTTP 状态（例如 429、403、504）。
- 切换执行器记录最后失败异常、累计退避时长、累计重试次数与调用方用户/API Key；`ApiException` 支持保留原始上游状态。
- `SwitchAuditService` 支持 `sessionId`、`fromModel`、`toModel`、`reason`、`status`、`userId`、`apiKeyId`、`upstreamStatus`、`from`、`to` 组合过滤。
- `GET /v1/switches/page` 默认按时间和主键倒序，`page` 默认 0、`size` 默认 20、上限 100。
- `GET /v1/switches/stats` 返回 total、totalRetries、totalBackoffMillis、averageBackoffMillis、firstSwitchAt、lastSwitchAt，以及 byReason/byStatus/byFromModel/byToModel/byUpstreamStatus。
- 普通用户的列表、分页和统计接口均强制限定本人 `userId`；管理员可查看全量并按任意用户或 API Key 过滤。
- `from`/`to` 使用 ISO-8601 本地日期时间，格式错误或 `from > to` 返回 400；旧 `GET /v1/switches` 列表结构保持兼容。
- `model_switches` 新增可空列与 `user_id`、`api_key_id`、`reason` 索引，支持旧 SQLite 库自动升级。
## 四、验证结果

### 4.1 单元与集成测试

- 构建命令：`mvnw.cmd clean test`
- 运行环境：IntelliJ IDEA 2025.3 捆绑 JDK 21
- 测试结果：**170 项测试，0 失败，0 错误**
- 部署资产验证：Compose config 通过；PowerShell 备份/恢复脚本通过语法解析；SQLite 备份恢复后哈希一致
- 部署限制：当前环境 Docker daemon/WSL 未运行，镜像 build 与 PostgreSQL 脚本真实恢复需在目标环境演练
- 模型管理/额度调整/当日重置/权限隔离/管理审计与真实 JPA 持久化
- 切换审计字段落库、原因与原始状态分类、过滤分页、聚合统计、用户范围隔离与真实 SQLite 查询
- 构建结果：**BUILD SUCCESS**

重点覆盖：

- 模型能力路由与优先级/权重调度
- SQLite 会话存储与保存
- SQLite 按模型额度账本
- 429 冷却调度过滤
- 429 切换退避与审计
- 上游并发闸门
- 聊天响应字段契约
- 请求 `session_id` 反序列化与透传
- 流式编排器首字节前切换与切换审计
- 流式首字节提交后不切换
- 上游并发闸门幂等释放
- ASYNC 分派跳过认证与限流
- 会话批量归档、过期清理与归档会话续聊恢复
- 跨模型会话历史追加、完整历史去重与归档历史恢复
- 自动路由、指定模型、流式和非流式统一保存助手正文与实际模型
- 同会话并发串行化、跨用户会话隔离
- 上下文硬上限、完整被裁剪历史摘要与按模型上下文裁剪
- 数据库租约互斥、心跳续期、过期接管、任务租约与过期清理
- 跨实例会话串行、上游全局并发、共享滑动窗口限流与并发放大验证
- 24 并发额度原子记账无丢失、自然键仅生成一行
- 四级策略继承、禁用策略忽略、缓存失效与租户迁移
- 告警阈值触发/恢复、滚动窗口过期、最小样本抑制、管理员告警查询
- 真实随机端口 Prometheus 端点与新增指标导出
- 归档分页/详情/统计、租约恢复、dry-run、锁跳过与条件清理
- 管理员归档权限与真实 SQLite 归档→恢复→再归档→清理集成链路
- 模型溯源字段序列化、相等性忽略、完整历史保留旧溯源、非流式/流式/回退落库
- 上游适配器不回传 `model/upstream_model` 的协议隔离
- API Key 列表/所有权隔离/吊销/启用/过期/清除过期/RPM 校验与单 Key 跨实例限流
- 管理审计记录、分页过滤、管理员权限与真实 JPA Key 生命周期落库
- 低成本/上下文贴合/工具请求评分、自定义规则插拔和上下文参数传递
- OpenRouter pricing.prompt/completion 成本字段解析
- 管理员策略权限隔离、策略参数映射、管理员引导角色
- 策略优先级/权重调度、策略日额度与请求窗口、跨模型合计额度
- 切换记录调用方/错误/退避字段、非流式 429/403 切换、流式 429 退避、旧列表兼容与统计聚合

### 4.2 真实在线回归

使用有效 OpenRouter API Key完成以下验证：

- 上游模型接口可用，免费模型可正常拉取。
- 用户注册后可获得 `ork_` 前缀中转 API Key。
- 模型刷新、模型列表、模型健康状态接口正常。
- 真实聊天请求返回 `HTTP 200`。
- 请求中指定 `session_id` 被正确沿用。
- 指定会话可读取到消息、消息数量和当前模型。
- `usage`、`x_relay.model_used`、`x_relay.quota_used/quota_limit` 正常。
- 请求携带 `priority=1`、`weight=2.0` 时，调度链路正常选择免费文本模型。
- `stream=true` 指定模型返回 `HTTP 200`、`text/event-stream`，curl 正常退出 0。
- 流式响应包含模型增量、`x_relay` 与 `quota_used/quota_limit`，并以 `data:[DONE]` 结束。
- 自动路由流式正常选择免费模型并透传增量；流式会话可读取到用户与助手实际内容。
- 会话归档在线回归：隔离 SQLite 中过期前的长期不活跃会话被迁入归档表，按 ID 读取返回 `status=archived`，活跃列表不再返回该会话。
- 归档会话使用同一 `session_id` 发起流式续聊后自动恢复到主表，消息数由 1 增至 3，SSE 正常结束。
- 跨模型非流式续接：`recursive/flint-v1.1:free` → `nvidia/nemotron-3.5-lightning:free`，第二轮只发新问题仍正确回答 `PINE-7391`，会话共 4 条消息。
- 自动路由跨模型续接：两轮分别调度到 `~z-ai/glm-latest:free` 与 `z-ai/glm-5.3:free`，第二轮正确回答 `CEDAR-4826`。
- 流式跨模型续接：模型 B 收到服务端补全的历史并正确回答 `ELM-9137`，SSE 正常结束，会话最终模型更新为 B。
- 客户端重发完整历史时模型 B 正确回答 `MAPLE-4421`，会话仍为 4 条消息，无重复落库。
- 多实例改造后隔离环境回归：刷新启用 12 个免费模型；自动路由两轮由 `~z-ai/glm-latest:free` 切到 `z-ai/glm-5.3:free`，正确回忆 `ORBIT-4821`；流式返回 `HTTP 200`、`text/event-stream`、`[DONE]` 与额度字段。
- 在线回归结束后 `relay_locks` 归零，限流事件和额度记录正常落库；临时数据库、快照与用户均已清理，上游 Key 未落盘。
- 差异化策略回归：管理员注册获得 `ADMIN`；普通用户访问策略接口返回 403；租户策略与 API Key 策略继承结果为日额度 500000、请求窗口 1、优先级上限 2、权重 1.5。
- 普通用户首轮自动路由成功且 `quota_limit=500000`；第二轮因请求窗口返回 503；管理员将窗口放宽到 2 后第三轮恢复，隔离库中两模型合计使用 353 tokens。
- 旧库升级回归：复制工作区现有含 4 个用户的 SQLite 数据库后启动新版本，Hibernate 自动添加 `users.tenant_id` 可空列并与新策略表共存，既有用户未丢失。
- 监控告警回归：刷新 12 个模型并聊天成功后，同一 IP 第 5 个入口请求返回 429；`GET /v1/admin/alerts` 返回入口告警 `active=true`、`rate=0.2`、`samples=5`；`/actuator/prometheus` 中 `relay_alert_active` 为 1。
- 归档管理回归：真实聊天生成 2 条消息会话，老化后自动归档；管理员列表/详情/统计正确，普通用户 403；手动恢复为 active 且保留 2 条消息；再次归档后 dry-run 命中 1 条删除 0 条，实际清理删除 1 条，归档列表归零。
- 模型溯源回归：非流式助手消息记录 `model=~z-ai/glm-latest:free`、`upstream_model=z-ai/glm-5.3:free`；客户端重发无溯源完整历史后旧字段保留；流式会话助手消息记录相同双字段。
- Key 运维回归：受限 Key RPM=1 首次 200、第二次 429；管理员调至 100 后恢复 200；过期后 401、清空过期恢复 200；吊销后 401、启用后 200；用户自助吊销后 401；管理员 Key 列表对普通用户返回 403；审计记录 5 条 Key 运维操作。
- 调度策略回归：刷新 12 个免费模型后全部包含成本字段；带 tools 与 max_tokens=64 的自动路由请求选中 `~z-ai/glm-latest:free`，该模型 `tools=true`，上下文 1M，成本 0，响应正常。
- 管理接口回归：模型禁用后公共列表移除、启用恢复；优先级 0→2→0；冷却设置/清除；额度调整为 12345/7 并重置当日用量；普通用户 403；审计记录 8 条管理操作。
- 切换审计增强回归：隔离服务通过模拟上游真实 HTTP 触发 429/403/504 三次自动切换，记录分别包含原始上游状态、错误类型、重试/退避与调用方；管理员 4 条、普通用户 3 条，分页/过滤/统计/用户隔离/旧列表兼容及非法时间 400 全部通过。

## 五、核心架构

```text
调用方
  ↓
POST /v1/chat/completions
  ↓
API Key 鉴权
  ↓
入口限流：按出口 IP 一分钟滑动窗口
  ↓
请求解析与模态识别：文本 / 视觉
  ↓
模型调度：优先级、健康分、额度、429 冷却、请求权重
  ↓
上游并发闸门：限制同时访问上游请求数
  ↓
ProviderAdapter：OpenRouter 免费模型调用
  ↓
成功：返回响应并记录额度
  ↓
失败：429 / 区域限制 / 超时等自动切换备选模型
```

目录职责：

- `adapter`：OpenRouter 上游适配
- `api`：REST 接口、DTO、限流拦截器与限流策略
- `auth`：用户、API Key 注册与校验
- `config`：配置属性与 Spring Bean 装配
- `error`：上游错误分类
- `model`：模型注册表、模型元数据、能力检测、上下文裁剪
- `quota`：按 API Key 与模型的额度账本
- `refresh`：每日快照、健康探测与调度
- `router`：自动路由策略
- `scheduler`：调度策略、上游并发闸门与模型切换编排
- `session`：会话存储与生命周期
- `coordination`：数据库租约锁、任务租约与协调记录清理
- `policy`：多级配额与调度策略、管理员策略解析和缓存
- `metrics`：运行指标

## 六、运行方式

1. 配置 OpenRouter 上游 Key：

```powershell
$env:OPENROUTER_API_KEY="your-openrouter-key"
# 可选：首次注册该用户名时授予 ADMIN 角色
$env:RELAY_ADMIN_USERNAME="admin"
```

2. 使用项目 Wrapper 启动：

```powershell
.\mvnw.cmd spring-boot:run
```

默认监听 `8080`，SQLite 数据文件位于 `data/relay.db`，模型快照位于 `data/model-snapshot.json`。

多实例部署（共享 PostgreSQL）：

```powershell
$env:SPRING_PROFILES_ACTIVE="postgres"
$env:RELAY_DATABASE_URL="jdbc:postgresql://db-host:5432/openrouter_relay"
$env:RELAY_DATABASE_USERNAME="openrouter"
$env:RELAY_DATABASE_PASSWORD="your-password"
.\mvnw.cmd spring-boot:run
```

所有实例必须指向同一个 PostgreSQL 数据库；首次使用全新库时先启动一个实例完成建表，再扩容。

## 七、关键配置

```properties
relay.upstream.base-url=https://openrouter.ai/api/v1
relay.upstream.api-key=${OPENROUTER_API_KEY:}
relay.rate-limit.ip-rpm=5
relay.upstream-concurrency.max-requests=4
relay.stream.timeout-millis=300000
relay.session.max-messages=40
relay.session.retention-days=30
relay.session.archive-after-days=7
relay.session.archive-batch-size=200
relay.session.cleanup-interval-millis=3600000
relay.coordination.lease-millis=30000
relay.coordination.session-wait-millis=120000
relay.coordination.rate-limit-wait-millis=1000
relay.coordination.upstream-wait-millis=200
relay.quota.default-daily-token-limit=1000000000
relay.auth.admin-username=${RELAY_ADMIN_USERNAME:}
relay.policy.cache-seconds=15
relay.policy.default-scheduling-priority=0
relay.policy.default-scheduling-weight=1.0
relay.alert.enabled=true
relay.alert.evaluation-interval-millis=60000
relay.alert.window-millis=300000
relay.alert.minimum-samples=5
relay.alert.queue-rejection-rate=0.05
relay.alert.entry-rate-limit-rate=0.10
relay.alert.upstream-429-rate=0.05
relay.alert.switch-rate=0.50
relay.alert.upstream-error-rate=0.05
server.shutdown=graceful
spring.lifecycle.timeout-per-shutdown-phase=30s
# PostgreSQL Profile: spring.datasource.hikari.maximum-pool-size=${RELAY_DB_POOL_SIZE:10}
```

## 八、已知限制

1. **SQLite 单实例 / PostgreSQL 多实例定位**
   - 默认 SQLite 配置仍面向单机部署。
   - 多实例必须使用 `postgres` Profile 连接共享 PostgreSQL，不能各自使用本地 SQLite 文件。
   - 全新 PostgreSQL 库建议先由单实例初始化表结构后再扩容。

2. **自动路由流式错误状态**
   - 自动路由流式请求在首个增量前全部候选失败时，HTTP 已进入流式响应，以 SSE error 事件返回。
   - 指定模型流式在首字节前失败时仍返回对应 HTTP 错误码。

3. **策略传播与额度并发边界**
   - 策略使用每个实例 15 秒本地缓存；其他实例的策略变更最多延迟 15 秒生效。
   - 自动路由优先级上限不阻止显式指定模型；请求 `priority` 只能进一步收窄策略上限。
   - 日额度与请求窗口在请求进入时按 API Key 合计检查，已并发进入的在途请求可能产生有限超额；单模型账本记录仍为原子写入。

4. **告警与监控边界**
   - 应用内 `AlertEvaluator` 仅评估本实例本地指标；多实例聚合告警以 Prometheus/Alertmanager 规则为准。
   - 仓库提供 Prometheus 与 Grafana 配置资产，但不负责部署或托管监控组件。

5. **手动清理边界**
   - 手动清理只处理 `archived_sessions`，且必须显式提供归档时间或过期时间截止值；不支持通过该接口清理活跃会话。

6. **历史消息溯源兼容**
   - 升级后新增的助手消息保存 `model/upstream_model`；升级前旧消息保持空值，不做历史回填。
   - 消息字段与切换审计通过 `session_id` 关联；切换审计另记录调用方、错误、上游状态、重试与退避。

7. **上游模型数据时效性**
   - 模型清单以每日刷新为准，平台新增或下架免费模型时依赖刷新任务生效。

8. **运维审计与过期 Key 边界**
   - 管理审计记录写操作，不记录只读查询；详情不保存 token、原始 Key 或 key hash。
   - API Key 过期在认证阶段实时校验，不依赖后台清理任务；过期/吊销记录保留供审计与列表查询。

9. **调度评分边界**
   - 默认规则以代码/Bean 组合配置，不支持运行时热更新。
   - 免费模型成本通常为 0，成本规则对免费池影响有限；当前主要区分工具请求并综合上下文、健康、优先级与额度。
   - 请求类型目前区分工具、流式与普通请求；流式/普通请求共用上下文与成本规则。

10. **部署资产验证边界**
   - Docker 镜像实际构建、Compose 启动依赖可用 Docker daemon；PostgreSQL 备份恢复脚本依赖 `pg_dump/pg_restore/psql`。
   - 上线前必须在目标环境执行一次真实镜像构建、双实例并发验证和数据库恢复演练。

11. **管理接口边界**
   - 模型禁用影响自动与显式调用；手动冷却只约束自动路由与回退，显式指定模型仍可调用。
   - `resetToday` 仅删除 API Key 当日额度/请求计数行，不删除会话、切换审计或管理审计。

12. **切换审计查询与保留边界**
   - 切换审计记录成功切换请求的最终前后模型与失败上下文，不记录未发生切换的单模型成功请求。
   - 普通用户查询强制按本人 `userId` 过滤；升级前缺少调用方字段的旧记录仅管理员可见。
   - 旧 `/v1/switches` 列表最多返回 1000 条，分页接口 `size` 上限 100；当前未自动清理历史切换审计，长期保留策略由后续数据治理能力提供。

## 九、后续开发方向

### 9.1 下一步优先

1. **调度规则运维化**
   - 支持规则权重配置、灰度与运行时查看调度解释。

### 9.2 中优先级

2. **发布自动化**
   - 增加镜像版本标签、变更审批和发布回滚流水线。

3. **运维自动化**
   - 补充自动备份、恢复演练、告警自愈和巡检脚本。

### 9.3 持续优化

4. **调度与容量优化**
   - 结合真实流量数据优化模型权重、并发与上下文成本。

5. **长周期数据治理**
   - 为管理审计、切换审计和归档数据提供长期保留策略与统计报表。

## 十、当前结论

项目核心链路、可插拔调度、限流、持久化、会话归档与运维、跨模型会话续接、流式输出、多实例共享协调、差异化配额、监控告警、消息级模型溯源、API Key 运维、管理审计、模型与额度管理接口、切换审计增强均已具备并通过 170 项自动化测试；同时提供 Docker/Compose、优雅停机、备份恢复脚本、容量规划和告警 Runbook，可作为单实例或共享 PostgreSQL 多实例版本交付。

后续开发方向集中在调度规则运维化、发布自动化、运维自动化和长周期数据治理。
