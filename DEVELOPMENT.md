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
| 当前状态 | 核心开发完成 | 可用版本 | 剩余为长期优化与多实例增强 |

## 三、已实现能力

### 3.1 入口与认证

- `POST /v1/auth/register`：注册用户，自动下发首个可用 API Key。
- `POST /v1/auth/login`：用户登录。
- `POST /v1/auth/keys`：为用户创建或查询可用 API Key。
- 所有 `/v1/**` 接口均要求有效 API Key，未认证请求返回 401。
- `POST /v1/chat/completions`：统一聊天入口，支持 `stream=true` 的 SSE 流式输出。

### 3.2 模型与调度

- `GET /v1/models`：返回当前启用免费模型。
- `GET /v1/models/status`：返回模型健康、优先级、模态等状态。
- `POST /v1/models/refresh`：手动拉取 OpenRouter 模型并刷新本地注册表。
- 每日定时拉取 OpenRouter `/api/v1/models`，过滤 `:free` 模型。
- 自动按 `architecture.input_modalities`、`supported_parameters` 识别能力，不硬编码模型能力。
- 按模型优先级、健康分、按日已用额度、请求 `priority`、请求 `weight` 综合调度。
- 429 冷却中的模型不参与调度，成功调用后清除冷却。
- 每日刷新时保留同名模型的健康和 429 状态。
- 自动路由先尝试调度器选中模型，再按顺序回退同池候选；每个候选按自身 `context_length` 裁剪上下文副本。

### 3.3 切换与审计

- 上游 429、区域 403、超时、模型异常时自动切换到同池备用模型。
- 流式请求在首个增量提交前失败时切换同池备选模型；已开始输出后不切换，避免混入不同模型分片。
- 429 优先使用上游 `Retry-After` 退避，最多进行有限次重试。
- `GET /v1/switches`：查询模型切换审计。
- 切换审计写入 SQLite，服务重启后仍可查询最近 1000 条记录。
- 切换后上下文经过裁剪和摘要处理，尽量避免上下文丢失。

### 3.4 会话管理

- `POST /v1/sessions`：创建会话。
- `GET /v1/sessions`：查询当前用户会话列表。
- `GET /v1/sessions/{session_id}`：查询指定会话上下文。
- 聊天请求传入 `session_id` 时自动加载主表或归档历史，并与本次 `messages` 合并；客户端可只发新消息，也可重发完整历史并自动去重。
- 同一会话使用带公平信号量串行处理；自动路由、指定模型、流式和非流式入口均保存用户消息、助手正文和最终实际模型。
- 非流式回退后 `current_model` 与 `x_relay.model_used` 记录实际成功模型，避免停留在初始调度模型。
- 会话创建、追加消息和读取均写入 SQLite。
- 会话默认保留 30 天；长期未活跃但未过期的会话在 7 天后按批迁入 `archived_sessions` 冷表，定时任务同时清理主表和归档表中的过期会话。
- 归档会话仍可按 ID 读取并返回 `status=archived`；继续聊天时自动恢复到主表并刷新过期时间，活跃会话列表仅扫描主表。
- 流式会话开始时保存用户历史，结束时保存助手正文并更新实际模型；异常、超时或客户端断开时释放会话锁与上游并发许可。

### 3.5 额度与并发控制

- 按 API Key 和模型记录当日 token 用量、每日额度与请求窗口计数。
- 额度账本写入 SQLite，跨实例和重启后继续生效。
- 响应通过 `x_relay` 返回 `quota_used`、`quota_limit`。
- 上游聊天请求使用有界并发闸门，默认最大并发 4，避免多用户同时打满免费 RPM。
- 队列满时返回 503，并记录队列拒绝指标。
- 入口按出口 IP 执行一分钟滑动窗口限流，限流策略可替换。

### 3.6 可观测性

- `GET /healthz`：基础健康检查。
- `/actuator/metrics`、`/actuator/prometheus`：运行指标。
- 指标覆盖聊天请求、模型切换、限流、429 冷却、上游退避、切换原因和上游并发队列。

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
      "message": { "role": "assistant", "content": "..." },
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

当 `stream=true` 时返回 `text/event-stream`，每个模型分片保持 OpenRouter 字段并附加 `x_relay`，最终 usage 分片带 `quota_used`/`quota_limit`，以 `data:[DONE]` 结束。上游 `: OPENROUTER PROCESSING` 注释按标准 SSE 注释转发，不伪造成 `data:` 事件。
## 四、验证结果

### 4.1 单元与集成测试

- 构建命令：`mvnw.cmd clean test`
- 运行环境：IntelliJ IDEA 2025.3 捆绑 JDK 21
- 测试结果：**82 项测试，0 失败，0 错误**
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
- `metrics`：运行指标

## 六、运行方式

1. 配置 OpenRouter 上游 Key：

```powershell
$env:OPENROUTER_API_KEY="your-openrouter-key"
```

2. 使用项目 Wrapper 启动：

```powershell
.\mvnw.cmd spring-boot:run
```

默认监听 `8080`，SQLite 数据文件位于 `data/relay.db`，模型快照位于 `data/model-snapshot.json`。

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
relay.quota.default-daily-token-limit=1000000000
```

## 八、已知限制

1. **单实例 SQLite 定位**
   - 会话、额度、切换审计使用 SQLite，适合单机部署。
   - 多实例部署时需要替换为 Redis 或独立数据库，避免状态不一致。

2. **自动路由流式错误状态**
   - 自动路由流式请求在首个增量前全部候选失败时，HTTP 已进入流式响应，以 SSE error 事件返回。
   - 指定模型流式在首字节前失败时仍返回对应 HTTP 错误码。

3. **差异配额未实现**
   - 当前额度按 API Key 和模型记录，未按用户、租户、API Key 配置差异化额度与权重。

4. **告警体系未接入**
   - 已有 Prometheus 指标，但队列拒绝率、429 比例、模型切换率等尚未配置告警阈值。

5. **消息级模型溯源未实现**
   - 会话记录最终 `current_model` 和切换审计，但每条助手消息尚未单独保存实际模型字段。

6. **上游模型数据时效性**
   - 模型清单以每日刷新为准，平台新增或下架免费模型时依赖刷新任务生效。
## 九、后续开发方向

### 9.1 高优先级

1. **多实例状态共享**
   - 将会话串行锁、会话、额度、429 冷却、切换审计迁移到 Redis 或独立数据库，保证多实例串行与状态一致。
   - 支持多实例同时运行且状态一致。

2. **差异配额与调度**
   - 按用户、租户或 API Key 配置差异化日额度、请求窗口和调度权重。
   - 支持付费用户优先、低优先级用户排队等策略。

### 9.2 中优先级

3. **监控告警**
   - 对上游并发队列拒绝率、入口 429、模型 429 比例、切换率、上游错误率配置告警。
   - 提供调度效果看板。

4. **调度策略扩展**
   - 增加基于模型成本、上下文长度、用户优先级、请求类型的策略。
   - 保留策略可插拔，不改变核心调度接口。

### 9.3 低优先级

5. **认证增强**
   - 支持 Token 认证、API Key 权限分级、单 Key 限流、吊销与过期。

6. **管理接口**
   - 提供模型禁用、手动降级、手动冷却、额度调整等管理接口。

7. **审计与追溯**
   - 扩展切换审计字段，记录切换原因、上游错误、退避时长和调用方信息。
   - 为每条助手消息记录实际响应模型，形成消息级模型溯源。
## 十、当前结论

项目核心开发已经完成，核心链路、调度、限流、持久化、会话归档、跨模型会话续接、流式输出和可观测性均已完成并通过测试，核心聊天链路已完成真实在线验证，可以作为单实例可用版本运行。

后续开发方向集中在多实例部署、差异配额、告警体系和长期运行优化。
