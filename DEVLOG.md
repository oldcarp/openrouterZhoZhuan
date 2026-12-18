# 开发日志：并发控制、SQLite 持久化与可观测性收尾

日期：2026-12-18

## 一、阶段判断

- 对照开发规划文档，核心链路、每日刷新、限流策略和模型切换已完成。
- 本轮完成此前列出的四项收尾：请求并发控制、会话与额度持久化、可观测性增强、代码提交。
- 所有实现继续围绕“免费额度精打细算”目标，避免无意义的上游 RPM 消耗。

## 二、上游请求并发控制

- 新增 `UpstreamRequestGate`，以公平信号量限制同时向上游发起的聊天请求数。
- 默认最大并发 4，可通过 `relay.upstream-concurrency.max-requests` 调整。
- 聊天控制器在调用上游适配器前获取许可，请求成功或异常退出时都在 `finally` 中释放。
- 队列满时返回 503，并记录 `relay.upstream.queue.rejected`，同时暴露当前可用许可数。

## 三、会话与额度 SQLite 持久化

- 新增 `SessionRepository` 和 `SqliteSessionStore`，会话创建、追加消息、查询均写入 SQLite。
- `SessionStore` 接口保持不变，`/v1/sessions` 接口行为兼容，服务重启后会话不丢失。
- 新增 `QuotaUsageEntity`、`QuotaUsageRepository` 和 `SqliteQuotaLedger`。
- 按 API Key 和模型保存当日 token 用量、每日上限、请求窗口计数。
- 额度账本接口保持不变，跨实例共享按模型额度，服务重启后额度继续生效。

## 四、可观测性增强

- `RateLimitInterceptor` 记录入口 429 次数。
- 模型切换编排器记录 429 冷却次数、上游退避次数、切换原因和模型切换计数。
- 全局异常处理在异常包含退避时间时返回 `Retry-After` 响应头。
- `/actuator/prometheus` 可查询限流、冷却、退避、切换原因和上游并发队列指标。

## 五、构建与验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 56 项，失败 0，错误 0，`BUILD SUCCESS`。
- 新增测试覆盖 SQLite 会话存储、SQLite 额度账本和上游并发闸门。

## 六、后续方向

1. **调度策略扩展**：支持请求权重、用户优先级、模型成本等维度。
2. **会话生命周期**：按保留天数归档或清理过期会话，避免 SQLite 长期增长。
3. **并发队列监控告警**：对持续排队、上游 429 和模型冷却比例接入告警阈值。