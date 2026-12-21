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
| 第十九阶段：调度规则运维化 | 规则权重持久化、灰度权重/比例、管理员规则接口与运行时解释 | 已完成 | 支持内置评分规则在线灰度与解释 |
| 第二十阶段：发布自动化 | 语义化版本、OCI 镜像标签、多架构发布、审批部署/回滚、自动回退与备份演练 | 已完成 | 支持标签发布与可回滚交付 |
| 第二十一阶段：运维自动化增强 | 生产巡检、安全自愈、Webhook 失败通知、systemd 定时模板与演练失败告警 | 已完成 | 支持受控自愈与自动巡检 |
| 第二十二阶段：真实流量调度与容量优化 | 每日模型流量原子统计、流量性能评分、容量/上下文/权重建议 | 已完成 | 支持真实流量驱动优化 |
| 第二十三阶段：长周期数据治理 | 十类数据保留策略、分批清理、dry-run、自动调度与治理报表 | 已完成 | 支持长期运行数据生命周期管理 |
| 第二十四阶段：生产阈值校准 | 运行指标/事件持久化、校准报告、告警/并发/上下文/保留期建议 | 已完成 | 支持基于真实运维证据的参数校准 |
| 第二十五阶段：细粒度流量与容量预测 | 池/请求类型画像、上下文感知评分、趋势预测与并发风险 | 已完成 | 支持按工作负载画像和未来容量预测 |
| 第二十六阶段：治理报表增强 | 周期趋势对比、容量预测嵌入、保留策略建议与 CSV/JSONL 导出 | 已完成 | 支持治理数据长期趋势分析与安全导出 |
| 第二十七阶段：自动校准实验 | 调度权重小流量 A/B、观察窗口、分组指标、守卫自动回滚、漂移保护与人工采纳 | 已完成 | 支持严格灰度与可回滚的参数实验闭环 |
| 第二十八阶段：小时级流量模型 | 小时级维度原子统计、时间段画像、峰值定位、95% 近似预测区间与治理扩展 | 已完成 | 支持日内流量画像与未来小时容量预测 |
| 第二十九阶段：治理报表运维化 | 定时/手动快照、历史差异、内置 HTML/SVG 可视化、下载与本地/S3 归档 | 已完成 | 支持治理报表周期留存、可视复盘和对象存储归档 |
| 第三十阶段：校准实验计划与复盘 | 持久化定时计划、可配置停止条件、Prometheus 实验指标、历史对比与 HTML/SVG 复盘 | 已完成 | 保持 CANARY/OBSERVATION 与人工采纳边界 |
| 第三十一阶段：小时级 Token 与成本模型 | 小时 token/usage/估算成本原子归集、延迟直方图分位、token/成本预测与经验区间校准 | 已完成 | 兼容既有小时容量接口并保留流式 TTFB 语义 |
| 第三十二阶段：归档对象生命周期治理 | 本地/S3 归档对象索引、SHA-256 校验、定时恢复验证、生命周期到期标记与 S3 规则预览 | 已完成 | 数据库清理与外部对象生命周期独立 |
| 第三十三阶段：多协议开放与本地首次配置 | OpenAI Responses/Legacy/Azure、Anthropic、Gemini、Ollama 协议兼容、用户目录向导与本地数据存储 | 已完成 | 主流产品可直接连接，后续启动自动读取本地配置 |
| 当前状态 | 生产候选版本 | 可上线 | 开发与兼容增强完成，进入上线环境检查与演练阶段 |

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
- 已接入审计的写操作：API Key 创建/吊销/启用/过期/限流修改、策略 upsert/delete、用户租户调整、归档恢复/清理、手动模型刷新、调度规则更新/重置。审计详情不包含 token、原始 Key 或 key hash。
### 3.13 可插拔调度策略

- 保持 `SchedulerStrategy` 原接口不变，新增 `ContextAwareSchedulerStrategy` 扩展接口和 `SchedulingContext`。
- `SchedulingHints` 从 ChatRequest 提取：
  - `TOOL_CALL`：请求提供 tools
  - `STREAMING`：stream=true
  - `STANDARD`：普通非工具请求
- 所需上下文 token = 输入 token 估算 + `max_tokens`；`ContextFitScoreRule` 优先足够且不过度超配的模型，上下文不足时施加惩罚。
- `ModelScoringRule` 返回 0–1 分项得分（越低越优），由权重聚合；`QuotaHealthSchedulerStrategy` 支持传入自定义规则列表。
- `DefaultSchedulingRules`：额度使用（权重 1.0）、健康（2.0）、优先级（0.5）、上下文贴合（1.5）、模型成本（1.5）、流量性能（1.0）、请求类型（1.0）。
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

### 3.17 调度规则运维化

- 新增 `relay_scheduling_rules` 表，保存规则名称、基础权重、灰度权重、灰度比例、启停、描述与时间戳；未配置时继续使用 `DefaultSchedulingRules` 的代码默认值。
- 支持的内置规则：`quota_usage`、`health`、`priority`、`context_fit`、`model_cost`、`traffic_performance`、`request_type`；权重范围 `0–100`，`enabled=false` 时有效权重为 0。
- 灰度采用稳定分桶：以 `API Key + 模型池 + 请求类型` 经 SHA-256 映射到 `0..9999`；`canaryPercent=0` 使用基础权重，`100` 使用灰度权重，中间值按比例命中，多实例结果一致。
- 规则覆写每实例缓存 15 秒，由 `relay.scheduling.rule-cache-seconds` 调整；本实例更新/重置后立即失效，其他实例最多延迟一个缓存周期生效。
- 管理员接口（`ADMIN`）：
  - `GET /v1/admin/scheduling/rules`
  - `GET /v1/admin/scheduling/rules/{name}`
  - `PUT /v1/admin/scheduling/rules/{name}`：`baseWeight`、`canaryWeight`、`canaryPercent`、`enabled`、`description`
  - `DELETE /v1/admin/scheduling/rules/{name}`：删除覆写并恢复默认配置
  - `GET /v1/admin/scheduling/explain`：参数包括 `pool`、`apiKeyId`、`tokenEstimate`、`requestedPriority`、`requestedWeight`、`tools`、`streaming`、`maxOutputTokens`
- `QuotaHealthSchedulerStrategy` 通过 `ExplainableSchedulerStrategy` 让 `choose` 与 `explain` 共用资格过滤、评分和排序逻辑。
- 解释响应包含请求上下文/有效策略、灰度桶、选中模型、候选/可用数量，以及每个候选的判断：`eligible`、`exclusionReason`、`usedToday`、`totalScore`、规则分项 `rawScore`、`clampedScore`、`baseWeight`、`canaryWeight`、`effectiveWeight`、`canaryApplied`、`contribution`。
- 规则更新与重置分别记录 `scheduling_rule.upsert`、`scheduling_rule.reset` 管理审计，目标类型为 `SCHEDULING_RULE`。
- `SchedulerStrategy`、`ModelScoringRule` 与自定义规则列表构造方式保持兼容；规则实现本身仍由代码/Bean 提供。

### 3.18 发布自动化与备份演练

- Maven 使用 CI-friendly `revision`（当前基线 `1.0.0`），标签发布注入 `-Drevision=X.Y.Z`；Spring Boot 生成 `META-INF/build-info.properties`，`/actuator/info` 返回 `build.artifact`、`build.version`、`build.time`。
- Dockerfile 将 `VERSION`、`VCS_REF`、`BUILD_DATE`、`SOURCE_URL` 写入 OCI 标签，并将 `VERSION` 传入 Maven 构建阶段；Compose 支持 `RELAY_IMAGE` 覆盖完整镜像引用。
- 提交 `.mvn/wrapper/maven-wrapper.jar` 并修复 `mvnw`/`mvnw.cmd` 路径；Windows 优先 IntelliJ JDK 21，Linux/CI 使用 `JAVA_HOME` 或 PATH。
- `.github/workflows/ci.yml`：
  - `mvnw clean test`；
  - `ops/tests/release-scripts-sim.sh` 发布/回滚模拟；
  - 无推送 Docker build 及 OCI 版本标签校验；
  - PostgreSQL/SQLite 备份恢复演练。
- `.github/workflows/release.yml`：
  - `vX.Y.Z` 标签校验，使用对应 `revision` 运行测试并打包；
  - 输出 JAR `SHA256SUMS`、多架构 `linux/amd64/arm64` GHCR 镜像；
  - 生成 `X.Y.Z`、`X.Y`、`X`、`sha-*` 标签、SBOM、Provenance、镜像摘要与 GitHub Release；
  - 包发布使用 `release` Environment 审批。
- `.github/workflows/deploy.yml`：输入版本/可选摘要/审批原因，`production` Environment 审批后通过 SSH 在目标主机检出脚本并发布；按 `v<version>` 标签推导 revision，校验镜像 OCI 标签与运行版本。
- `.github/workflows/rollback.yml`：`production` Environment 审批，回退到 `previous.env` 或指定版本/摘要；目标版本按对应发布标签计算 revision。
- `release-common.sh`、`deploy-release.sh`、`rollback-release.sh`：
  - 发布锁、状态文件原子替换（`current.env`/`previous.env`）、发布历史；
  - 可选 `PRE_DEPLOY_BACKUP_COMMAND`；
  - 校验 `/healthz`、`/actuator/health`、`/actuator/info` 版本和 `/actuator/prometheus`；
  - 发布失败自动恢复上一成功镜像；回滚需 `--yes` 或 `ROLLBACK_CONFIRM=yes`。
- `drill-backup-postgres.sh`：调用既有备份/恢复脚本，恢复至唯一临时库，比对 public 表列表与逐表行数，退出时清理临时库；支持 `DRILL_CHECK_ROW_COUNTS`、`DRILL_ALLOW_EMPTY_DB`。
- `drill-backup-sqlite.ps1`：在隔离临时目录执行备份/恢复、SHA-256 比对、存在 `sqlite3` 时 `PRAGMA integrity_check`，并校验模型快照。
- `.github/workflows/backup-drill.yml` 每周自动运行 PostgreSQL 与 SQLite 备份演练。
- 完整操作说明见 [发布自动化与回滚](ops/operations/release-automation.md)。

### 3.19 运维自动化与安全自愈

- `inspect-production.sh`：
  - 检查 `/healthz`、`/actuator/health`、`/actuator/info`（可选 `EXPECTED_VERSION`）、`/actuator/prometheus` 基础指标与 `relay_alert_active`。
  - 可选校验 `/v1/admin/alerts`、磁盘使用率和 Docker Compose 服务状态。
  - 输出结构化检查项与汇总，状态码 `0=healthy`、`1=degraded`、`2=failed`。
- `self-heal.sh`：
  - 默认 `HEAL_ENABLE=no`；仅在连续基础健康失败达到 `HEAL_FAILURE_THRESHOLD` 后执行 `RESTART_COMMAND`。
  - 支持 `HEAL_COOLDOWN_SECONDS`、`HEAL_MAX_RESTARTS`、`HEAL_WINDOW_SECONDS`、命令超时、健康等待、文件锁与 `HEAL_STATE_DIR/state.env` 状态持久化。
  - 恢复失败/达到重启上限/禁用保护触发时退出 2；不自动调整并发、模型权重、限流或冷却策略。
- `notify.sh`：通用 Webhook JSON，包含 `text`/`content`/`message` 与事件/状态/主机信息；支持可选 Bearer Token、dry-run、未配置 URL 时安全跳过。
- `run-with-alert.sh`：包装巡检、自愈、备份与恢复演练命令，非 0 退出时发送失败通知并保留原始退出码。
- `ops/systemd/`：巡检（5 分钟）、自愈检查（1 分钟）、PostgreSQL 备份（每日 03:15）、恢复演练（每周日 04:30）的 service/timer 模板；默认使用 `relay-ops` 用户与 `/etc/openrouter-relay/ops.env`。
- GitHub Actions `Backup Drill` 失败步骤调用 `notify.sh`，读取 `OPS_ALERT_WEBHOOK_URL` / `OPS_ALERT_WEBHOOK_TOKEN` Secrets。
- CI 新增 `ops/tests/ops-automation-sim.sh`；完整操作见 [运维自动化与自愈](ops/operations/ops-automation.md) 与 [systemd 模板](ops/systemd/README.md)。

### 3.20 真实流量调度与容量优化

- 新增 `model_traffic_daily` 表，按日期+模型记录 `attempts`、`successes`、`failures`、`rate_limited`、`region_blocked`、`timeouts`、累计/最大延迟和更新时间；确定性主键、数据库原子增量，兼容 SQLite/PostgreSQL 多实例。
- `TrafficRecordingProviderAdapter` 在 `ProviderAdapter` 外层透明记录聊天与流式上游尝试，覆盖自动路由、指定模型、回退和视觉翻译；模型目录/探针不计入用户流量。流式延迟记录到首字节（TTFB）。
- 新增 `ModelTrafficStatsService`：写入失败不影响业务请求；最近 N 天画像使用 Caffeine 缓存，本实例写入后立即失效，多实例最多延迟 `relay.traffic.cache-seconds`。
- `traffic_performance` 成为第七条内置评分规则（默认权重 1.0）：
  - 无样本返回中性分 `0.5`；
  - 根据样本置信度平滑，综合失败率、429、区域限制、超时与平均延迟；
  - 可通过既有规则权重/灰度接口调整影响力，并在调度解释中返回分项。
- 新增管理员容量顾问 `GET /v1/admin/capacity/report?days=7`：
  - 聚合最近 N 天流量与 `api_key_quotas` 的 token/请求数；
  - 返回总体成功率、失败率、429 率、平均延迟、理论 RPM、token 与逐模型画像；
  - 建议 `relay.upstream-concurrency.max-requests`、`relay.context.recent-messages`、`traffic_performance` 权重及原因；
  - 建议仅输出，不自动变更配置。
- 新增配置：`relay.traffic.window-days`、`cache-seconds`、`min-samples`、`latency-target-millis`，`relay.capacity.target-tokens-per-request`、`max-recommended-concurrency`。
- 容量规划 Runbook 增加基于真实流量报告的使用方式和建议规则。

### 3.21 长周期数据治理

- 统一治理十类数据：`management_audit`（默认365天）、`model_switches`（180天）、`model_traffic_daily`（90天）、`model_traffic_breakdown_daily`（90天）、`model_traffic_hourly`（30天）、`api_key_quotas`（180天）、`operational_events`（90天）、`operational_metrics_daily`（365天）、`archived_sessions`（90天）、`governance_report_snapshots`（180天）；`0` 表示永久保留。
- 新增 `DataGovernanceService`：
  - 管理员报表聚合数据集总量/超期量/时间范围、审计动作、切换原因/状态、逐模型流量、额度 token/请求和归档会话模型/消息统计。
  - 清理采用固定白名单表/列、按 `batch-size` 分批删除，受 `max-batches` 保护；达到上限且仍有数据时返回 `truncated`，后续周期继续。
  - `dryRun` 只统计不删除；实际清理成功后由控制器写入 `governance.cleanup` 管理审计。
  - 实际清理/自动清理通过 `data-governance-cleanup` 分布式任务租约执行；手动清理遇到任务占用返回 409。
- 新增管理员接口：
  - `GET /v1/admin/governance/report`
  - `POST /v1/admin/governance/cleanup?dryRun=true|false`（默认 `true`）
- 新增 `DataGovernanceScheduler` 默认每日执行，支持 `relay.governance.*` 配置项和 `enabled` 开关。
- 活跃会话仍由 `SessionRetentionScheduler` 管理；治理清理只删除超过归档保留期的 `archived_sessions`，不清活跃会话。
- 新增 [长周期数据治理](ops/operations/data-governance.md) 文档并更新运维入口与容量规划。

### 3.22 生产阈值校准

- 新增 `operational_metrics_daily` 每日运行指标表，记录入口请求/限流、队列拒绝、聊天请求/失败、上游尝试/失败、切换、429 冷却与退避；`RelayMetrics` 通过 `OperationalMetricsRecorder` 透明持久化，原有构造器兼容，共享并发闸门拒绝也接入。
- 新增运维事件表与服务：
  - `POST /v1/admin/operations/events` 记录 `eventType/status/source/occurredAt/details`；
  - `GET /v1/admin/operations/events/summary?days=7` 返回按类型/状态汇总；
  - 事件类型/状态校验、时间与16KB详情限制。
- 新增 `report-event.sh`，并在 `run-with-alert.sh` 中通过 `OPS_EVENT_URL` / `RELAY_ADMIN_API_KEY` 自动上报巡检、自愈、备份和演练结果；上报失败不掩盖原命令退出码。
- 新增 `ThresholdCalibrationService` 与管理员接口 `GET /v1/admin/calibration/report?days=7`：
  - 聚合每日运行指标、运维事件、容量报告、治理积压和当前告警状态；
  - 输出并发、上下文、流量规则权重、五类告警阈值、最小样本和流量保留期共10类建议；
  - 建议包含当前/建议值、置信度、原因、证据、应用方式和安全说明；
  - 样本不足不调整；观测比率高于当前阈值时禁止放宽；低比率时单次最多收紧50%；不自动应用配置。
- 运维事件和运行指标纳入数据治理（共7类数据集），GitHub 备份演练成功/失败可按可选 Secrets 上报事件。
- 新增 [生产阈值校准](ops/operations/threshold-calibration.md) 文档。

### 3.23 细粒度流量画像与容量预测

- 新增 `model_traffic_breakdown_daily`，按 `date + model + pool + request_type` 原子记录与全局表相同的 attempts/success/failure/429/区域/超时/延迟指标；全局 `model_traffic_daily` 保留兼容。
- `TrafficRecordingProviderAdapter` 从模型 `modality` 与请求 tools/stream 推导 `pool`、请求类型并同时写全局/维度统计。
- `traffic_performance` 评分改为上下文感知：
  - 优先使用同模型、同池、同请求类型画像；
  - 样本不足时按 `specificAttempts / minSamples` 与全局画像平滑融合；
  - 无维度样本时回退全局，均无样本保持0.5。
- 新增容量预测 `GET /v1/admin/capacity/forecast?days=14&horizonDays=7`：
  - 连续日序列补齐0，对每日 attempts/tokens 做线性回归并与历史日均按50/50平滑；
  - 输出未来每日预测、窗口累计预测、增长率和预测并发；
  - 并发风险区分为 `sufficient`、`scale_up_recommended`、`exceeds_configured_advice_limit`；
  - 返回按池/请求类型的 attempts、成功率、429率、平均延迟和占比。
- 新增配置 `relay.capacity.forecast-default-horizon-days=7`、`forecast-max-horizon-days=30`、`relay.governance.traffic-breakdown-retention-days=90`；治理扩展到8类数据。
- 新增 [容量预测与细粒度流量](ops/operations/capacity-forecasting.md) 文档。

### 3.24 治理报表增强

- 新增 `GET /v1/admin/governance/trends?days=14&horizonDays=7`：
  - `days` 支持 1–90，返回当前周期与上一等长周期的连续自然日数据，缺失日期补 0；
  - 每日聚合管理审计、切换、流量 attempts/failures/429/tokens、额度请求、运行指标、运维事件与归档会话共 14 项计数指标；
  - 输出 `audit_rows`、`switch_rows`、`traffic_attempts`、`traffic_tokens`、`operational_requests`、`operational_failures`、`operations_events`、`archived_sessions` 8 项环比，包含 `change_rate` 与 `direction`；
  - 嵌入 `CapacityForecastResponse`，复用容量预测的窗口校验、未来请求/token趋势和并发风险；
  - 为治理数据集生成只读保留建议（当前十类）：永久保留或无超期行时保持；总行数 ≥ 1000 且超期占比 ≥ 25% 时建议缩短 25%（最低 30 天）；其余存在超期行时建议执行 `cleanup_now`。
- 新增 `GET /v1/admin/governance/export`：
  - 参数 `dataset`（十类白名单）、`from`/`to`（ISO 日期，包含首尾，默认最近 30 天）、`limit`（默认 10000、最大 100000）、`format`（`csv`/`jsonl`，默认 `csv`）；
  - 按数据集时间列与 `id` 升序流式输出；CSV 使用 UTF-8 BOM、固定表头、字段转义并对 `= + - @` 开头的字段值加 `'` 公式注入防护；JSONL 每行一个 JSON 对象；
  - 导出列由 `GovernanceDataset.exportColumns()` 固定白名单控制，不接受调用方指定 SQL、列或排序；
  - 仅管理员可访问，非法日期、范围、格式或超限值返回 400，成功导出后写入 `governance.export` 管理审计（包含数据集、日期、格式、limit 与实际导出行数）。
- 修正容量预测正整数化：`nonNegativeRound` 对正小数使用 `Math.ceil`，避免小于 0.5 的稀疏趋势预测被四舍五入为 0。
- 新增 [治理趋势与周期导出](ops/operations/governance-analytics.md) 文档，并更新数据治理、容量预测、运维入口与发布自动化说明。

### 3.25 自动校准实验框架

- 新增 `calibration_experiments` 与 `calibration_experiment_metrics_daily` 两张持久化表；通过唯一 `active_slot` 保证多实例下全局仅有一个 `RUNNING` 实验。
- 支持两种模式：
  - `CANARY`：仅支持 `scheduling.<内置规则>.weight`。启动前保存目标规则的完整快照（覆写状态、基础权重、原灰度权重/比例、启停和描述），随后写入基础权重与 1–25% 候选灰度；复用调度规则稳定分桶，分组字段通过 `@JsonIgnore` 内部字段随上下文裁剪/回退复制，不暴露给上游或客户端。
  - `OBSERVATION`：支持校准报告中的已知参数，不修改任何运行配置；所有自动路由上游尝试记入 `OBSERVATION` 组，用于候选参数上线前的稳定性观察。
- 新增 `CalibrationExperimentObservationService`：按 `experiment_id + variant + date` 原子累加 attempts/successes/failures/429/总延迟，支持多实例共享数据库；记录失败作为旁路忽略，不影响业务请求。
- 新增 `CalibrationExperimentAssignmentService`：`CANARY` 直接以调度规则解析出的 `canaryApplied` 判定 `TREATMENT`/`CONTROL`，确保指标分组与实际灰度一致；`OBSERVATION` 覆盖所有自动路由尝试。
- 新增自动评估：
  - 默认每 60 秒执行，使用 `calibration-experiment-evaluation` 任务租约保证单实例运行；也可手动 `evaluate`。
  - 启动和采纳时拒绝激活告警、已有运行实验、停用规则、已有灰度或相同候选权重。
  - 守卫样本门槛为 `min(minSamples, min-samples-floor)`；激活告警立即终止，失败率/429 率/平均延迟超过相对或绝对阈值时自动 `ROLLED_BACK` 并恢复规则快照。
  - 到期且样本充足：`CANARY` 回退基线并标记 `candidate_eligible_for_review`，`OBSERVATION` 标记 `observation_completed`；样本不足标记 `inconclusive_insufficient_samples`。
  - 恢复前校验基础权重、灰度权重/比例、启停与描述；检测到人工改动时标记 `FAILED/rule_drift_detected`，不覆盖外部规则。
- 新增管理员接口：
  - `GET /v1/admin/calibration/experiments?limit=50`
  - `POST /v1/admin/calibration/experiments`
  - `GET /v1/admin/calibration/experiments/{id}`
  - `POST /v1/admin/calibration/experiments/{id}/evaluate`
  - `POST /v1/admin/calibration/experiments/{id}/stop`
  - `POST /v1/admin/calibration/experiments/{id}/promote`
- `promote` 仅允许已安全完成、候选可复核且当前无激活告警的 `CANARY` 实验，显式将基础权重改为候选值并清除灰度；框架不会自动采纳候选。
- 新增 `calibration_experiment.start/stop/evaluate_transition/promote` 与 `auto_complete/auto_rollback/auto_drift_detected` 管理审计，以及 `relay.calibration.experiment.*` 配置。
- 新增 [自动校准实验框架](ops/operations/calibration-experiments.md) 文档，并更新阈值校准应用流程、运维入口与发布自动化说明。

### 3.26 小时级流量模型

- 新增 `model_traffic_hourly`：按 `hour_start + model + pool + request_type` 唯一，记录 attempts/successes/failures/429/区域限制/超时、累计/最大延迟和更新时间；沿用 JDBC 原子更新与仓库回退路径，兼容多实例并发。
- `ModelTrafficStatsService.recordAttempt` 在原有日汇总、池/请求类型维度之外同步写入小时维度；保留旧构造函数以兼容现有测试和调用方。
- 新增 `hourlyTraffic(days)` 聚合查询，将同一小时不同模型/池/请求类型合并为连续小时序列的数据点。
- 新增 `GET /v1/admin/capacity/hourly?days=7&horizonHours=24`：
  - `days` 默认 7、范围 1–30；`horizonHours` 默认 24、范围 1–168；
  - 返回当前小时在内的连续小时序列、observedHours、总量/成功率/失败率/429率/平均延迟；
  - 返回实际峰值小时与峰值 attempts，以及按已完成小时统计的 24 个时间段画像（样本数、平均 attempts、样本标准差、成功率、429率、平均延迟）；
  - 未来小时按同一 `hourOfDay` 的历史均值预测，方差下限取历史样本方差与泊松均值中的较大值，使用 `mean ± 1.96 * sqrt(variance * (1 + 1/n))` 生成 95% 近似预测区间；
  - 点数向上取整、区间下端向下取整，保持非负；逐小时输出 `low/medium/high` 置信度；
  - 当前未完成小时不进入跨天时间段画像；历史不足 1 天时提示无法构建跨天画像；小时 tokens 暂不预测。
- 配置新增 `relay.capacity.hourly-history-default-days`、`hourly-history-max-days`、`hourly-forecast-default-horizon-hours`、`hourly-forecast-max-horizon-hours`。
- 数据治理扩展（当前十类）：`model_traffic_hourly` 默认保留 30 天，支持报表、dry-run、分批清理、趋势保留建议和管理员 CSV/JSONL 导出白名单。
- 新增 [小时级容量画像](ops/operations/capacity-forecasting.md) 说明（与日级预测合并维护），并更新治理、README、运维入口与发布自动化文档。

### 3.27 治理报表运维化

- 新增 `governance_report_snapshots`：保存快照 ID、生成时间、触发类型、趋势/小时窗口、数据集数量/总行数/超期行数、归档状态/目标/位置/错误、SHA-256、载荷大小与完整 JSON。
- 新增 `GovernanceSnapshotPayload`：组合 `GovernanceReport`、`GovernanceTrendReport` 和 `CapacityHourlyReport`，一次快照可复盘十类数据、周期趋势、保留建议、日级/小时级容量预测。
- 新增 `GET/POST /v1/admin/governance/snapshots` 与详情、`diff`、`visualize`、`download`、`archive` 重试：
  - `POST` 生成 `MANUAL` 快照，返回摘要不携带大载荷；
  - `diff` 输出十类数据集总行数/超期/保留天数/状态差异，以及 traffic attempts/tokens、小时 attempts 差值；
  - `visualize` 输出无 JS、无外部资源的 HTML + 内联 SVG 报告，设置 `default-src 'none'` CSP 并转义所有动态文本；
  - `download` 导出原始 JSON，`archive` 可对失败快照重试归档。
- 新增 `GovernanceSnapshotScheduler`：默认每日生成 `SCHEDULED` 快照，通过 `governance-report-snapshot` 任务租约保证多实例单执行；成功后写入 `governance.snapshot.auto_create` 审计，归档失败写入 `governance_snapshot_archive_failed` 运维事件。
- 新增 `GovernanceSnapshotArchiveService`：
  - `mode=none` 仅落库；
  - `mode=local` 写入配置目录并校验路径不越界；
  - `mode=s3` 通过 OkHttp PUT + AWS Signature Version 4 上传 S3 兼容对象，支持路径/虚拟主机风格、region、prefix、超时和可选 session token；
  - 归档失败不删除数据库快照，状态标记 `FAILED`、错误截断保存、可人工重试，凭据不进入结果/审计/日志。
- 数据治理扩展为十类：新增 `governance_snapshot` 数据集，默认保留 180 天；快照导出白名单只导出元数据，排除 `payload_json`。
- 新增 `relay.governance.snapshot-retention-days`、`snapshot.*`、`archive.*` 配置；新增 [治理报表快照、可视化与归档](ops/operations/governance-snapshots.md) 文档并更新治理、趋势、README 与运维入口。

### 3.28 校准实验计划与复盘

- 新增 `calibration_experiment_plans`：保存模式、参数、候选值、灰度比例、时长、最小样本、停止条件、五个守卫覆盖值、`scheduledAt`、启用状态、计划状态、关联实验 ID 与最近错误。
- 新增 `CalibrationExperimentPlanService` 与管理员接口：
  - `GET/POST /v1/admin/calibration/plans`；
  - `GET/PUT/DELETE /v1/admin/calibration/plans/{id}`；
  - `POST /v1/admin/calibration/plans/{id}/run`、`POST .../cancel`。
- `CalibrationExperimentScheduler` 在同一任务租约中先评估当前实验、同步关联计划，再扫描到期 `PENDING` 计划；已有运行中实验时到期计划保持 `PENDING` 下轮重试，其他启动失败进入 `FAILED` 并记录 `lastError`，不绕过全局 `active_slot`。计划为一次性计划，支持管理员提前运行与取消。
- 实验和计划新增按次停止条件：
  - `stopWhenMinSamplesReached`：达到目标样本后提前安全完成并恢复基线；
  - `stopOnActiveAlert`：控制应用内实例级告警是否触发自动回滚；
  - `maxFailureRateIncrease`、`maxRateLimitRateIncrease`、`maxAbsoluteFailureRate`、`maxAbsoluteRateLimitRate`、`maxLatencyIncreaseRatio` 可按实验覆盖，报告和评估使用同一份快照。
- 新增 `CalibrationExperimentReviewService`、`CalibrationExperimentVisualizer` 与复盘接口：
  - `GET /v1/admin/calibration/experiments/compare?from=&to=` 输出双方状态、三组指标差值和 CANARY `TREATMENT - CONTROL` 成功率/失败率/429率/延迟比；
  - `GET /v1/admin/calibration/experiments/{id}/visualize` 与 `GET .../compare/visualize` 输出无 JavaScript、无外部资源的 HTML + 内联 SVG，设置严格 CSP 并转义动态内容；
  - 不同模式或参数标记 `comparable=false`，对比不修改规则且不自动 `promote`。
- `RelayMetrics` 与 `CalibrationExperimentObservationService`/`CalibrationExperimentService` 接入 Prometheus：`relay_calibration_experiment_running`、`attempts`、`rate_limited`、`attempt.latency`、`transitions` 和 `plan.events`。
- 新增 `max-plan-lead-days`、`default-stop-on-active-alert`、`default-stop-when-min-samples-reached` 配置；管理审计增加 `calibration_plan.create/update/cancel/delete/run/auto_start/auto_start_failed`。
- 更新 [自动校准实验框架](ops/operations/calibration-experiments.md)、监控指标文档与 README。

### 3.29 小时级 Token 与成本模型

- 扩展 `model_traffic_hourly`（新增列均可空以兼容旧库升级）：`prompt_tokens`、`completion_tokens`、`total_tokens`、`usage_samples`、`total_cost_usd`，以及 `<=100/250/500/1000/2000/5000/10000/30000/60000ms` 与 `>60000ms` 的 10 个延迟直方图桶。
- 新增 `HourlyLatencyHistogram` 与 `ModelUsageCostCalculator`：固定桶近似 p50/p90/p95/p99，按模型 `inputCost/outputCost` 计算 USD 估算成本，并统一处理缺失/非法 token 与价格。
- 非流式：`TrafficRecordingProviderAdapter` 在响应携带 usage 时使用 `recordAttemptWithUsage` 将 attempts、延迟桶、tokens 与成本写入同一小时原子更新；无 usage 时保持旧记录路径。
- 流式：`StreamModelSwitchOrchestrator` 对 usage 回调增加请求级去重，`ChatController` 在最终 usage 分片按 attempt 所属小时调用 `recordUsage` 补记 tokens/成本，不重复增加 attempts。
- `ModelTrafficStatsService` 扩展 JDBC 原子更新、仓库回退与聚合查询：token/usage/cost 使用 `COALESCE` 累加，延迟按安全列名写入对应桶；同一自然键并发插入仍通过冲突回退和二次更新处理。
- `CapacityHourlyReport/Service/Response` 在保留旧构造器与原字段的基础上新增：
  - hourlySeries、timeOfDayProfile、顶层汇总中的 prompt/completion/total tokens、usage 样本、token 覆盖率、估算总/均成本与 p50/p90/p95/p99；
  - 未来小时 `projectedTokens/lowerTokens/upperTokens`、`projectedCostUsd/lowerCostUsd/upperCostUsd`、`intervalMultiplier`、`intervalMethod`；
  - `intervalCalibrations` 分别输出 attempts/tokens/cost 的 LOO 残差样本、默认/校准 z、是否扩宽及原因。
- 预测区间校准：仅使用有非零历史的活动小时组，按 `hourOfDay` 计算 leave-one-out 标准化残差；残差数达到 `hourly-forecast-calibration-min-samples` 时取 95% 分位并与 1.96 取大值，受 `hourly-forecast-max-z` 限制；样本不足时保守使用 1.96。attempts/tokens 保留泊松方差下限，成本使用样本方差。
- `traffic_hourly` 治理导出白名单新增 token、usage、成本与直方图列；治理快照可视化增加小时 tokens、成本、P95 延迟及 token/成本预测区间展示。
- 新增配置 `relay.capacity.hourly-forecast-calibration-min-samples`（默认 12）与 `relay.capacity.hourly-forecast-max-z`（默认 6.0）。
- 更新 [容量预测与小时级流量画像](ops/operations/capacity-forecasting.md)、数据治理、README 与开发日志。

### 3.30 归档对象生命周期治理

- 新增 `governance_archive_objects` 表：保存 snapshot ID、target、location/objectKey/bucket、期望 SHA-256/大小、校验状态/方法/时间/次数/错误、恢复状态/时间/次数、生命周期策略/保留天数/到期时间及归档/创建/更新时间。
- `GovernanceSnapshotService` 在本地/S3 归档成功后自动登记索引；同一 snapshot/target/location 重试复用索引行，校验和变化时重置校验/恢复状态。索引不依赖数据库快照清理，数据库快照删除后仍保留外部对象跟踪信息。
- `GovernanceSnapshotArchiveService` 扩展：
  - 归档结果返回 `objectKey`、`bucket`、SHA-256 和字节数；
  - 本地读取时校验目标仍在当前 `local-directory` 内，防止索引路径越界；
  - S3 读取使用 AWS Signature Version 4 GET，404 标记缺失，非 2xx 抛出读取失败；凭据不进入响应/日志。
- 新增 `GovernanceArchiveObjectService`：
  - 管理员列表支持 `target/verificationStatus/restoreStatus/lifecycleState/snapshotId/limit` 过滤；
  - 校验 `verify` 比较对象字节大小与 SHA-256；`restoreVerify` 额外解析 JSON 并确认包含 `governanceReport/trendReport/hourlyCapacity`；
  - 状态区分 `VERIFIED`、`MISSING`、`CORRUPTED`、`FAILED`；恢复状态区分 `UNVERIFIED/VERIFIED/FAILED`；
  - 统计返回对象数/大小、按 target/校验/恢复/生命周期分布和失败对象数；
  - 批量校验优先 `UNVERIFIED`，随后按 `lastVerifiedAt` 最旧对象补足；自动校验按 `restore-verification-enabled` 同步执行恢复解析。
- 生命周期联动：
  - 归档时按 `lifecycle-retention-days` 计算 `lifecycleExpiresAt`，派生 `ACTIVE/EXPIRED/FOREVER`；
  - `lifecycle-policy` 输出与归档模式、S3 bucket/prefix、`s3-lifecycle-rule-id` 和保留天数一致的 S3 规则预览；
  - 应用不自动删除本地或 S3 对象，也不修改桶 lifecycle；数据库快照清理、归档索引和外部对象生命周期分层独立。
- 新增 `GovernanceArchiveVerificationScheduler`：默认每日执行，使用 `governance-archive-verification` 分布式租约；批量写 `governance.archive_objects.verify_batch` 审计，存在损坏/缺失/失败或恢复失败时写 `governance_archive_verification_failed` 运维事件。
- 新增管理员接口 `/v1/admin/governance/archive-objects`：列表、统计、生命周期策略预览、详情、单对象校验、恢复验证和批量校验；写操作写管理审计。
- 新增配置 `lifecycle-retention-days`、`s3-lifecycle-rule-id`、`verification-enabled`、`verification-interval-millis`、`verification-initial-delay-millis`、`verification-batch-size`、`restore-verification-enabled`；Docker Compose 与 `.env.example` 增加对应环境变量。
- 新增 [生产上线检查清单](ops/operations/production-readiness.md)，并更新快照归档、数据治理、README 与开发日志。

### 3.31 多协议开放与本地首次配置

- 新增 `bootstrap` 包：
  - `LocalConfigStore` 将配置保存到 `~/.openrouter-relay/config.properties`，数据默认位于同目录 `data/`；采用标准 Unicode 转义、原子替换和 POSIX 0600 权限。
  - `SetupWizard` 交互询问 OpenRouter Key（隐藏输入）、端口、监听地址、管理员用户名、数据目录和本机 Ollama 选项，生成 `ork_...` 本地客户端令牌，并打印各协议入口。
  - `LocalBootstrap` 在 `--setup`/首次交互终端缺少配置时运行向导；后续启动通过 `spring.config.additional-location` 自动读取配置，支持 `--setup-only`、`--config=`、`--no-setup` 和环境变量覆盖。
  - `CompatibilityIdentityBootstrap` 按配置中的本地令牌建立普通 USER 兼容 Key；`LocalStartupReporter` 启动后输出协议入口但不回显令牌。
- 新增 `ops/launchers/openrouter-relay.ps1`、`.cmd`、`.sh` 启动脚本，首次无配置自动进入向导。
- 新增协议兼容控制器：
  - OpenAI Responses `/v1/responses`：支持 instructions/input/text/function_call/tools 转换、Responses 对象与事件流；
  - OpenAI Legacy `/v1/completions` 与 Azure `/openai/deployments/{deployment}/chat/completions|responses|completions`；
  - Anthropic `/v1/messages`：支持 system、文本、图片、tool_use、tool_result、tools 与 Anthropic 事件流；
  - Gemini `/v1beta/models`、`generateContent`、`streamGenerateContent`：支持 contents/systemInstruction/generationConfig/functionDeclarations/inlineData；
  - Ollama `/api/tags|version|ps|show|chat|generate`：支持 images/options/tool_calls 与 NDJSON 流。
- 鉴权兼容 `Authorization: Bearer`、`x-api-key`、`api-key`、`x-goog-api-key`、`?key=`；本机直连回环 Ollama 可在配置本地令牌时匿名，检测 `X-Forwarded-For/Forwarded` 防止反代外网客户端伪装本地。
- `ProtocolChatBridge` 统一调用现有 ChatController/ModelScheduler/会话/额度链路；未知展示模型名默认回退自动路由（`relay.compat.auto-route-unknown-models`）。
- 新增 `relay.storage.data-directory`，模型快照路径改由该目录决定；向导配置 SQLite 与治理归档本地目录，满足用户目录本地数据存储要求。
- 兼容流式边界：OpenAI `/v1/chat/completions` 保持原生 SSE；Responses/Anthropic/Gemini/Legacy/Ollama 兼容流先完成内部非流式响应再合成目标协议事件，首字延迟等同完整响应时间。
- 新增 [主流客户端连接与首次运行向导](ops/operations/client-compatibility.md)，更新 README、部署与上线检查文档。

## 四、验证结果

### 4.1 单元与集成测试

- 构建命令：`mvnw.cmd clean test`
- 运行环境：IntelliJ IDEA 2025.3 捆绑 JDK 21
- 测试结果：**353 项测试，0 失败，0 错误**
- 部署资产验证：Compose config、全部 Shell/PowerShell 语法、GitHub Actions YAML/内嵌 Bash、systemd 单元结构解析通过；SQLite 备份演练真实通过；PostgreSQL 演练通过桩命令验证，CI 使用真实 PostgreSQL 服务；`-Drevision=2.4.0` JAR 实测 `/actuator/info` 返回 2.4.0
- 发布限制：当前环境 Docker daemon/WSL 未运行，真实镜像 build/push、GHCR 发布与 SSH 部署需在 GitHub/目标主机环境执行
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
- 调度规则默认值/覆写/缓存失效/重置、灰度边界与稳定分桶、禁用零权重和参数校验
- 规则权重改变模型选择、调度选择与解释结果一致、灰度分桶/贡献值和资格排除原因
- 管理员调度接口权限、规则参数映射、审计、解释响应映射与真实 SQLite 持久化
- `/actuator/info` 构建版本暴露、Maven `revision` 版本注入与 `build-info` 生成
- 发布脚本首次发布/升级/失败自动回退/上一版本回滚/显式回滚/确认保护模拟
- SQLite 备份恢复演练、PostgreSQL 演练桩验证与 GitHub Actions/Compose YAML 解析
- 生产巡检/管理员告警失败、自愈阈值/恢复/冷却/上限/禁用、Webhook JSON 与失败退出码透传模拟
- 流量装饰器成功/失败记录、每日统计聚合与缓存失效、真实流量评分改变模型选择
- 容量顾问健康扩容/上游压力/样本不足场景、模型 token 画像与管理员权限隔离
- 治理八表 SQLite 报表聚合、dry-run、按批删除、截断判断、0 保留、任务租约冲突与管理员清理审计
- 每日运行指标记录/汇总、RelayMetrics 持久化转发、运维事件校验与汇总、事件上报脚本
- 阈值校准容量/上下文/规则权重/五类告警阈值/最小样本/保留期建议、告警压力下禁止放宽和非法窗口
- 池/请求类型维度写入与上下文评分、容量趋势回归/平滑/预测并发风险、预测控制器与治理数据集
- 治理当前/上一周期聚合、8项环比、容量预测嵌入与保留建议规则、CSV/JSONL 导出、日期范围/limit/格式校验、CSV 公式注入防护、导出审计与管理员权限、预测正小数向上取整
- 自动校准实验稳定分组与原子指标聚合、CANARY 规则快照/守卫回滚/到期恢复/漂移保护/人工停止/显式采纳、OBSERVATION 守卫、定时自动审计、管理员权限、请求链路分组传递与真实 SQLite 生命周期
- 小时维度原子写入与跨维度聚合、连续小时补零、24 小时画像/峰值、同小时均值与方差区间预测、单日/无数据/参数边界、十类治理清理导出与真实 SQLite/JPA 小时链路
- 治理快照序列化/哈希/持久化/摘要/差异、本地归档、S3 SigV4 PUT、归档失败重试、内置 SVG HTML 转义、定时任务审计与降级事件、管理员权限与十类治理导出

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
- 调度规则运维回归：刷新 12 个免费模型，`model_cost` 更新为基础权重 0、灰度权重 10、灰度比例 100% 后解释桶为 1254 且命中灰度；真实自动路由实际模型与解释一致（`~z-ai/glm-latest:free`、`quota_used=85`）；普通用户 403；重启后配置仍持久化；0% 灰度关闭、删除覆写恢复默认 1.5，管理审计包含 upsert/reset。
- 发布版本实测：`revision=2.4.0` 生成 `openrouter-relay-2.4.0.jar`，隔离启动后 `/actuator/info` 返回 version=2.4.0、artifact=openrouter-relay，`/actuator/health=UP`，Prometheus 200。
- 发布/回滚模拟：1.0.0 首次发布、2.0.0 升级、3.0.0 失败自动回退 2.0.0、回退上一版本 1.0.0、显式回滚 2.5.0 均成功；未确认回滚退出码 2。
- 备份演练：SQLite 真实备份 86016 字节、恢复哈希与模型快照一致；PostgreSQL 演练桩验证 dump→恢复→行数比对→临时库清理。
- 运维自动化回归：`ops-automation-sim.sh` 全场景通过；真实运行 Jar 执行 `inspect-production.sh`，healthz、actuator health、版本 info、Prometheus、告警指标和管理员告警接口 6 项全部 ok，退出码 0。
- 真实流量优化回归：刷新 12 个模型（7 条规则）后完成 2 次自动路由聊天，记录 attempts=2、successes=2、tokens=146、quotaRequests=2；观察模型 `~z-ai/glm-latest:free` 流量评分 0.1211；容量报告建议并发 4→5（capacity_headroom）、recentMessages 10→12（increase_context_capacity）；普通用户 403；重启后 attempts=2 保持持久化。
- 数据治理回归：隔离 Jar 中管理员生成审计后查询七类治理报表；dry-run 与 actual cleanup 各返回 7 个数据集，actual 状态均为 completed；清理操作写入 `governance.cleanup` 管理审计；普通用户 403。
- 阈值校准回归：真实聊天记录8个入口请求、1次上游尝试、1次聊天；上报巡检 success 与演练 failed 事件；校准报告识别2个事件/1失败、7类治理数据、生成10条建议，入口限流告警阈值建议从0.10收紧到0.05，并发建议4→5；普通用户403。
- 细粒度预测回归：标准请求成功、工具请求产生 TOOL_CALL 上游尝试；容量预测历史 attempts=2、tokens=65，未来3天预计 attempts=3、tokens=80，增长率2.5，识别 `text/STANDARD` 与 `text/TOOL_CALL` 两个维度，治理数据集8类；普通用户403。
- 治理报表增强回归：隔离 Jar 刷新 12 个模型并完成一次真实聊天后，`GET /v1/admin/governance/trends?days=7&horizonDays=3` 返回当前/上一周期各 7 天、8 项环比、8 项保留建议与 3 天容量预测；今日 `trafficAttempts=1`，`traffic_attempts` 为 current=1、previous=0、change_rate=1.0；导出 `traffic_breakdown` JSONL 返回 HTTP 200、`application/x-ndjson;charset=UTF-8` 且 1 行；管理审计存在 `governance.export` 记录；普通用户访问趋势接口返回 403。预测正小数向上取整修正已由自动化测试覆盖。
- 自动校准实验隔离 Jar HTTP 回归（不调用上游）：管理员启动 CANARY 后 `traffic_performance` 实际应用候选灰度 1.25、比例 10%，列表与详情为 `RUNNING`，未到期手评估保持 `RUNNING`；手动停止后为 `CANCELLED/manual_cancelled`，调度规则恢复 `canaryPercent=0` 且无覆写；普通用户启动返回 403；OBSERVATION 可启动并停止；`calibration_experiment.start` 管理审计记录 2 条，临时服务、SQLite 与脚本已清理。
- 小时级流量模型隔离 Jar HTTP 回归：将上游指向本机不可达端口并执行 2 次显式模型聊天，应用真实记录 2 次失败小时尝试；`GET /v1/admin/capacity/hourly?days=1&horizonHours=3` 返回 1 个小时序列、24 小时画像、3 小时预测且区间顺序合法；治理报表返回十类数据，`traffic_hourly` 导出 HTTP 200/1 行；普通用户访问小时接口返回 403，临时服务和数据已清理。
- 小时级 Token/成本模型隔离 Jar 真实 HTTP 回归：刷新 10 个免费模型，非流式聊天写入 32 tokens（prompt 16/completion 16、usageSamples 1），随后流式请求完成后小时总计 66 tokens、usageSamples 2、attempts 2；成本估算、p50/p95、3 项区间校准、token/成本预测字段均正常返回，临时服务与文件已清理。
- 归档对象生命周期隔离 Jar HTTP 回归：手动创建治理快照并写入本地归档，索引记录 SHA-256 与磁盘一致、大小 81153 字节；定时任务自动完成校验和恢复解析，手动 `restore-verify` 再次通过，统计与 `local-retain-30d` 生命周期策略一致，临时服务和文件已清理。
- 旧 SQLite 数据库副本升级验证：Hibernate 自动新增 `governance_archive_objects`、小时 token/成本/直方图列、实验计划/停止条件列，原有 4 个用户数据保留。
- 多协议隔离 Jar 端到端回归：本机模拟 OpenRouter 上游，OpenAI Responses、Anthropic Messages、Gemini generateContent、Ollama chat、Azure 兼容聊天均返回正确正文，OpenAI 原生 SSE 包含 `[DONE]`；首次向导真实写入 Unicode 转义配置并在重启后自动加载端口/数据目录，本机 Ollama 匿名 200、Gemini 无 Key 401/带令牌 200。
- 治理报表运维化隔离 Jar HTTP 回归：配置本地归档和 1 秒初始延迟，定时任务自动生成 `SCHEDULED` 快照并落盘；详情载荷包含十类治理、14 天趋势、24 小时预测，HTML 可视化返回 200 `text/html;charset=UTF-8` 且含 SVG，JSON 下载成功；手动快照与差异接口正常，自动创建审计 1 条，归档目录生成 2 个 JSON 文件，普通用户返回 403。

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
- `traffic`：每日与小时级模型/池/请求类型流量统计、缓存和评分画像
- `capacity`：日级容量建议、小时级时间段画像、峰值与置信区间预测
- `governance`：长周期数据保留、批量清理、趋势分析、周期导出、定时快照、HTML 可视化与本地/S3 归档
- `operations`：每日运行指标聚合与运维事件采集
- `calibration`：生产阈值与容量参数校准、小流量 A/B/观察实验与自动回滚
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
relay.rate-limit.ip-rpm=${RELAY_RATE_LIMIT_IP_RPM:20}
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
relay.scheduling.rule-cache-seconds=15
relay.traffic.window-days=7
relay.traffic.cache-seconds=30
relay.traffic.min-samples=20
relay.traffic.latency-target-millis=5000
relay.capacity.target-tokens-per-request=8000
relay.capacity.max-recommended-concurrency=8
relay.capacity.forecast-default-horizon-days=7
relay.capacity.forecast-max-horizon-days=30
relay.capacity.hourly-history-default-days=7
relay.capacity.hourly-history-max-days=30
relay.capacity.hourly-forecast-default-horizon-hours=24
relay.capacity.hourly-forecast-max-horizon-hours=168
relay.governance.enabled=true
relay.governance.cleanup-interval-millis=86400000
relay.governance.initial-delay-millis=120000
relay.governance.audit-retention-days=365
relay.governance.switch-retention-days=180
relay.governance.traffic-retention-days=90
relay.governance.traffic-breakdown-retention-days=90
relay.governance.traffic-hourly-retention-days=30
relay.governance.quota-retention-days=180
relay.governance.operation-event-retention-days=90
relay.governance.operation-metrics-retention-days=365
relay.governance.archived-session-retention-days=90
relay.governance.snapshot-retention-days=180
relay.governance.batch-size=500
relay.governance.max-batches=1000
relay.governance.snapshot.enabled=true
relay.governance.snapshot.interval-millis=86400000
relay.governance.snapshot.initial-delay-millis=300000
relay.governance.snapshot.window-days=14
relay.governance.snapshot.horizon-days=7
relay.governance.snapshot.hourly-days=7
relay.governance.snapshot.hourly-horizon-hours=24
relay.governance.archive.mode=${RELAY_GOVERNANCE_ARCHIVE_MODE:local}
relay.governance.archive.local-directory=data/governance-snapshots
relay.governance.archive.s3-endpoint=
relay.governance.archive.s3-region=us-east-1
relay.governance.archive.s3-bucket=
relay.governance.archive.s3-prefix=governance/snapshots
relay.governance.archive.s3-access-key=${GOVERNANCE_S3_ACCESS_KEY:}
relay.governance.archive.s3-secret-key=${GOVERNANCE_S3_SECRET_KEY:}
relay.governance.archive.s3-session-token=${GOVERNANCE_S3_SESSION_TOKEN:}
relay.governance.archive.s3-path-style=true
relay.governance.archive.timeout-millis=10000
relay.calibration.experiment.enabled=true
relay.calibration.experiment.evaluation-interval-millis=60000
relay.calibration.experiment.initial-delay-millis=30000
relay.calibration.experiment.default-duration-minutes=60
relay.calibration.experiment.max-duration-minutes=1440
relay.calibration.experiment.default-canary-percent=10
relay.calibration.experiment.max-canary-percent=25
relay.calibration.experiment.default-min-samples=100
relay.calibration.experiment.min-samples-floor=5
relay.calibration.experiment.max-failure-rate-increase=0.05
relay.calibration.experiment.max-rate-limit-rate-increase=0.03
relay.calibration.experiment.max-absolute-failure-rate=0.20
relay.calibration.experiment.max-absolute-rate-limit-rate=0.10
relay.calibration.experiment.max-latency-increase-ratio=1.50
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
   - 调度规则覆写每实例缓存 15 秒，由 `relay.scheduling.rule-cache-seconds` 调整；其他实例变更最多延迟一个缓存周期。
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
   - 评分规则实现仍由代码/Bean 组合，运维接口可运行时配置内置规则的启停、基础权重、灰度权重和灰度比例，但不支持在线替换或新增规则实现。
   - 灰度键为 API Key、模型池和请求类型，比例表示稳定分组的覆盖范围，不是逐请求独立随机抽样。
   - 解释接口按传入参数复算一次调度；未传 `apiKeyId` 时使用 `preview` 身份，不读取真实策略或用量。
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
13. **发布自动化边界**
   - 部署/回滚脚本管理单主机 Docker Compose 服务，自动回退仅切换应用镜像；多实例集群需由外部编排器逐节点滚动。
   - 数据库不兼容升级必须先执行备份并按恢复流程处理，不能仅依赖应用镜像回滚。
   - GitHub Actions 实际发布依赖 GHCR 权限、`release`/`production` Environment 审批、部署 SSH Secrets、目标主机 Docker 权限及仓库克隆；无 Docker daemon/远端主机时仅验证 Compose、脚本模拟与版本化 JAR。
   - PostgreSQL 备份演练需要 `createdb`/`dropdb` 权限；业务写入期间逐表行数可能变化，应在低峰/写暂停窗口执行，或设置 `DRILL_CHECK_ROW_COUNTS=0`。
14. **运维自动化边界**
   - 自愈仅执行运维配置的实例重启命令，不自动修改上游并发、限流、模型权重或冷却参数；默认 `HEAL_ENABLE=no`，达到时间窗重启上限后升级告警。
   - 自愈状态与锁保存在 `HEAL_STATE_DIR`；异常强制终止后需确认无残留进程再人工清理锁目录。
   - systemd 模板需在目标 Linux 主机按实际安装目录、用户和 Docker 路径调整并手工验证；Windows 开发环境不能验证真实 timer 调度。
   - Webhook 未配置时通知安全跳过；公网接收端可用性由生产监控体系负责，通知失败不会掩盖原任务退出码。
   - 生产巡检默认只访问本机 HTTP 端点；Compose、磁盘和少量依赖检查为可选，数据库深度一致性仍以备份演练和监控系统为准。
15. **真实流量与容量优化边界**
   - 流量按自然日+模型聚合，跨多实例写入原子但画像缓存最多延迟 `relay.traffic.cache-seconds`；历史明细不保留单次请求原始记录。
   - 流式尝试延迟为上游首字节时间（TTFB），不表示完整流式响应耗时；流开始后的断流不计入该次尝试失败统计。
   - `traffic_performance` 在无样本时为中性 0.5，样本低于 `min-samples` 时向中性平滑，避免少量异常样本过度影响调度。
   - 容量报告的理论 RPM 基于并发/平均延迟估算，不替代上游 RPM、入口限流、数据库连接和宿主机资源约束；建议不会自动应用。
   - 上下文建议使用 `api_key_quotas` 的 token/请求聚合，重置当日用量或策略继承变化会影响窗口内平均值。
16. **长周期数据治理边界**
   - 治理清理只删除超过保留期且早于截断时间的数据；`retention-days=0` 表示永久保留，不做清理。
   - 活跃会话由 `SessionRetentionScheduler` 管理，治理服务只清理 `archived_sessions`；归档会话也可能先因会话过期被删除。
   - 实际清理不可恢复，启用前应先备份并使用 dry-run 核对；手动清理成功记录 `governance.cleanup` 管理审计。
   - 单次清理受 `max-batches` 限制，截断状态需等待后续周期或再次手动执行；大库清理建议低峰执行并观察锁和磁盘。
   - `management_audit`、`model_switches`、`model_traffic_daily`、`api_key_quotas` 的历史删除会缩短对应报表/容量分析可查询窗口。
17. **生产阈值校准边界**
   - 每日运行指标只保存聚合计数，不保存单请求原始序列，不能生成 p95/分位阈值。
   - `AlertEvaluator` 激活状态仅代表当前实例；多实例全局阈值仍以 Prometheus/Alertmanager 聚合指标为准。
   - 校准算法保守单步调整；观测压力高于阈值时禁止放宽，低比率时最多收紧50%，所有配置建议均需人工应用并观察误报。
   - 运维事件属于外部自报数据，需限制管理员 Key 和管理接口暴露范围；事件详情最大16KB。
   - `operational_metrics_daily` 与 `operational_events` 受数据治理保留策略约束；清理历史会缩短校准窗口。
18. **细粒度流量与容量预测边界**
   - 流量维度只区分模型池与 `TOOL_CALL/STREAMING/STANDARD`，不保存单请求或小时级峰值。
   - 流式维度延迟仍为 TTFB，不等同于完整流式响应耗时。
   - 容量预测基于每日 attempts/tokens 的线性回归与日均平滑；稀疏日期按0处理，不能替代压测、小时级监控或上游 RPM 限制。
   - `projectedConcurrency` 只按预测流量增速在当前建议并发上缩放，比例限制0.5–2.0，不自动修改配置。
   - 维度表写入与全局表分别原子更新，极端数据库故障下可能只成功一侧；旁路失败不会阻断业务请求。
19. **治理报表增强边界**
   - 趋势按实例本地自然日聚合，周期为最近 `days` 天与紧邻的上一等长周期；缺失日期补 0，上一周期为 0 时当前为 0 记 0、否则记 1。
   - 趋势只展示按日聚合计数，不包含单请求明细、请求耗时分位数或跨实例告警全局状态；事件失败按 `status=failed`（忽略大小写）统计。
   - 保留建议是只读建议，不会自动修改 `relay.governance.*`；超期占比达到阈值时仍需先备份、核对审计/校准窗口并执行 `cleanup?dryRun=true` 后再实际清理。
   - 导出只允许十类固定数据集与白名单列，不接受任意 SQL；`archived_sessions.messages_json` 及审计/事件 `details_json` 可能包含敏感业务信息，导出文件需按内部数据管理要求保护。
   - CSV 公式注入防护针对 `= + - @` 开头的字段值；JSONL 保持原始字段值，消费端仍应按不可信内容处理。单次导出上限 100000 行，更大范围需按日期分段导出。
   - 趋势与导出接口只读取业务数据；导出成功后才写入 `governance.export` 管理审计，导出文件内容本身不落服务端。
   - 容量预测 `nonNegativeRound` 对正小数向上取整用于避免稀疏流量预测归零，结果仍是趋势估计而非容量保证。
20. **自动校准实验边界**
   - 仅调度规则权重支持 `CANARY` 自动在线应用；其他校准参数仅支持 `OBSERVATION` 或人工重启应用，观察模式不隔离候选值。
   - 稳定分桶以 API Key、模型池和请求类型为键而非逐请求随机抽样，少数调用方或单一请求类型可能造成组间样本不均衡；全局同时仅允许一个运行中实验。
   - 守卫在每次自动评估时生效（默认间隔 60 秒），不是毫秒级熔断；激活告警使用当前评估实例的 `AlertEvaluator`，失败率/429/延迟守卫使用共享数据库分组指标。
   - 实验指标按上游尝试统计，回退链每次尝试都会计入，流式延迟为 TTFB，不等同于最终请求质量或完整流式耗时。
   - 实验到期或回滚后恢复实验前规则快照；其他实例受调度规则 15 秒本地缓存影响，恢复传播最多延迟一个缓存周期。
   - 框架不会自动推广候选值；`PROMOTED` 必须由管理员显式调用。实验及指标表当前未纳入十类数据治理自动清理策略。
21. **小时级流量模型边界**
   - 小时统计按实例本地自然日/小时分桶，不跨时区转换；日汇总、维度日汇总和小时汇总分别独立写入，极端故障下可能只成功部分表。
   - 当前未完成小时计入小时序列、总量和实际峰值，但不进入跨天时间段画像；历史窗口仅 1 天时无法构建跨天同小时画像。
   - 预测基于同小时历史均值与方差，方差下限为泊松均值，95% 区间为近似正态预测而非严格保证；稀疏样本或短历史会降低置信度。
   - 小时延迟仍为上游尝试延迟，流式为 TTFB；分位值由固定直方图桶近似，旧数据无桶计数时显示 0，但累计/最大延迟继续保留。
   - `model_traffic_hourly` 默认保留 30 天，缩短窗口会影响小时画像与预测历史；查询过大的 `days`/`horizonHours` 会返回 400。
22. **治理报表运维化边界**
   - 快照载荷为聚合结果，不包含原始请求明细、API Key 或 Secret，但仍包含模型 ID、流量结构和运维统计，数据库与归档文件需按内部数据保护。
   - `governance_snapshot` 数据清理只删除数据库记录与载荷，不删除本地目录或 S3 已归档对象；外部对象生命周期必须单独管理。
   - 归档默认 `mode=none`；S3 使用单次 SigV4 PUT，不支持分片，超时或非 2xx 会标记 `FAILED` 并可由 `archive` 接口重试，凭据不进入审计/日志。
   - HTML 可视化只读取快照并使用内联 CSS/SVG、无 JavaScript/外部资源，动态内容均做 HTML 转义；通过管理员权限与 CSP 限制访问。
   - 手动快照与定时任务不共享租约，仅定时任务在多实例间互斥；差异比较使用快照内窗口配置，不应当视为严格时间序列回归或审计凭证。

23. **校准实验计划与复盘边界**
   - 计划为一次性 `scheduledAt` 调度，不支持 cron 循环；到期遇到已有运行中实验保持 `PENDING` 重试，其他启动失败进入 `FAILED` 后需人工处理并手动 `run`。
   - `stopOnActiveAlert=false` 只关闭实例级应用告警守卫，失败率/429/延迟守卫与 Prometheus/Alertmanager 外部告警仍独立生效。
   - Prometheus `experiment` 标签随历史实验增长，需要结合抓取保留周期控制卡片基数；运行 Gauge 为实例级，多实例按 `sum` 聚合。
   - 历史对比只基于聚合计数和平均延迟，不提供统计显著性检验；不同模式或参数会标记不可直接比较。
   - 实验、指标和计划表仍未纳入十类数据治理自动清理；可视化复盘页面为只读且不自动推广候选值。

24. **小时级 Token 与成本模型边界**
   - tokens/成本依赖上游返回 usage；缺失 usage 的请求只增加 attempts/延迟，`usageSamples` 与 `tokenCoverageRate` 用于判断预测覆盖质量。
   - 成本按记录时模型 `inputCost/outputCost` 估算，不回溯历史价格变化，也不等同于 OpenRouter 最终账单；免费模型估算成本通常为 0，非零价格仍建议人工核对。
   - 延迟百分位是固定桶近似而非原始样本精确分位；`>60000ms` 桶使用该行观测最大延迟作为上界。旧行没有直方图计数时不会补写历史桶。
   - 预测区间校准使用有限历史的 leave-one-out 残差 95% 分位，样本不足时回退 1.96，充足时只保守扩宽不回缩低于默认值，并受 `hourly-forecast-max-z` 限制；不构成严格覆盖率或 SLA 保证。
   - token/成本预测按同一小时历史均值与方差生成，usage 缺失或上游价格变化会降低可信度；预测结果仍为趋势参考且不会自动修改配置。

25. **归档对象生命周期治理边界**
   - 归档对象索引保存对象位置、校验和与生命周期到期时间，S3 lifecycle 接口只生成规则预览，不会调用对象存储修改桶策略或自动删除对象。
   - 本地校验要求对象低于当前 `local-directory`；变更目录后旧对象校验会失败并需人工确认路径迁移。
   - 定时验证优先未校验对象，再按最近校验时间轮转；每个周期受 `verification-batch-size` 限制，大对象会占用读回流量和内存。
   - `governance_snapshot` 数据库清理不删除索引或外部对象，索引记录当前也没有自动清理；运维应单独确认索引保留、外部对象生命周期和数据库快照策略。
   - 恢复验证解析治理快照结构并校验内容完整性，不等同于把历史快照重新写回业务数据库；实际恢复仍需备份/发布流程审批。

26. **多协议与本地首次配置边界**
   - 本地配置文件包含 OpenRouter Key 和本地客户端令牌，必须按用户隐私数据保护；POSIX 设置 0600，Windows 依赖用户账户目录权限。
   - 本机 Ollama 匿名仅限直连回环且转发头也指向回环；反向代理部署时应设置 `relay.compat.anonymous-loopback=false` 或确保可信代理清理转发头。
   - 除 OpenAI Chat Completions 外，其余兼容流式接口采用完整响应后合成事件/NDJSON，首字延迟等同完整响应时间，不适用于必须低延迟逐 token 的极端长回答。
   - 协议转换覆盖主流文本、工具、工具结果和基础图片场景；供应商私有扩展字段、完整推理链/缓存计费字段会被忽略。
   - 未知模型名默认自动路由，可能掩盖客户端拼写错误；需要严格模型校验的生产部署可关闭 `relay.compat.auto-route-unknown-models`。

## 九、后续开发方向

### 9.1 路线图状态

- 截至第三十二阶段，开发日志中的 32 个开发阶段全部完成，无剩余必做或计划内开发项。
- 上线前请按 [生产上线检查清单](ops/operations/production-readiness.md) 完成目标环境相关的密钥、数据库备份/迁移、容器构建、TLS/网络、Prometheus、S3 lifecycle 和恢复演练。
- 后续仅保留基于真实生产流量的非阻塞优化与运维演练，不再默认修改 API 或调度安全边界。

## 十、当前结论

项目多协议兼容入口（OpenAI/Anthropic/Gemini/Ollama/Azure）、用户目录首次向导与本地数据存储、核心聊天链路、细粒度日级与小时级流量/token/成本画像、时间段峰值、延迟分位与校准置信区间预测、归档对象索引/校验/恢复验证/生命周期策略、可灰度调度、容量预测、生产阈值校准、十类长周期数据治理、治理趋势/快照/可视化/本地与 S3 归档、自动校准实验计划/停止条件/历史对比/复盘与自动回滚、运行时调度解释、限流、持久化、会话归档与运维、跨模型会话续接、流式输出、多实例共享协调、差异化配额、监控告警、消息级模型溯源、API Key 运维、管理审计、模型与额度管理接口、切换审计增强、发布自动化、生产巡检、安全自愈、失败通知和备份演练均已具备并通过 353 项自动化测试；同时提供 Docker/Compose、CI/标签发布、审批部署与回滚、systemd 定时模板、优雅停机、备份恢复、容量规划和告警 Runbook，可作为单实例或共享 PostgreSQL 多实例版本交付。

原 32 阶段路线图及后续多协议开放与本地首次配置增强全部完成；上线前剩余工作集中在目标环境配置、备份恢复演练、容器构建和监控/生命周期策略落地。
