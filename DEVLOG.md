# 开发日志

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