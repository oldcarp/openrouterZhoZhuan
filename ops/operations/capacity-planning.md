# 容量规划

## 1. 关键约束

1. **上游免费额度**：OpenRouter 免费模型受出口 IP、模型和每日额度限制。增加 Relay 实例不会增加上游额度。
2. **共享并发槽位**：`relay.upstream-concurrency.max-requests` 是全实例共享总并发，默认 4。
3. **入口 IP 限流**：`relay.rate-limit.ip-rpm` 是全实例共享一分钟窗口，默认 20 RPM/出口 IP；多用户共出口 IP 时按容量规划和监控拒绝率调整，`0` 表示关闭。
4. **单 Key RPM**：`ApiKey.rateLimitRpm` 是单 Key 独立一分钟窗口，0 表示关闭。
5. **数据库连接**：每个 Relay 实例拥有独立 Hikari 连接池，默认最大 10。

## 2. 吞吐估算

运行实例的有效请求速率受四者共同约束：

```text
effective_rps = min(
  客户端入口允许速率,
  上游模型 RPM 总和 / 60,
  relay.upstream-concurrency.max-requests / 平均上游延迟秒数,
  实例处理能力
)
```

示例：

- 平均上游延迟 8 秒、全局并发 4：上限约 `4 / 8 = 0.5 req/s = 30 req/min`。
- 若 1 个免费模型提供 20 RPM，则 `20 / 60 = 0.33 req/s`，实际约 20 req/min。
- 若 3 个健康免费模型各有独立模型 RPM，可提升到并发上限允许的约 30 req/min，但仍受总并发限制。
- 提高 `max-requests` 前必须确认模型 RPM、出口 IP、网关和数据库不会过载，否则队列拒绝和 429 会上升。

## 3. 实例与数据库连接

PostgreSQL 安全连接预算：

```text
instances * RELAY_DB_POOL_SIZE + 运维预留 <= max_connections * 0.8
```

示例：`max_connections=100`，预留 20 个连接，安全可用 80 个；每实例池大小 10 时，最多 8 个 Relay 实例。建议生产常驻 2–4 个实例并在负载均衡器后运行。

- 不要把 `RELAY_DB_POOL_SIZE` 设得大于数据库实际承载能力。
- 4 个 Relay 实例推荐 JVM 容器内存至少 1–2 GiB，CPU 2 核起。
- 水平扩容主要提升入口处理、故障隔离与连接吞吐，不提升免费上游 RPM 上限。
- 扩容后观察 `relay.upstream.queue.rejected`、`relay.model.rate_limit_cooldown` 与数据库连接数再决定继续扩容。

## 4. 存储增长估算

| 数据 | 增长因素 | 建议 |
|---|---|---|
| `sessions` / `archived_sessions` | 会话数 × 消息 JSON 大小 | 保留 30 天，7 天归档；大消息较多时缩短保留期 |
| `management_audit` | 管理写操作次数 | 定期评估表大小，长期保留需归档/清理策略 |
| `model_switches` | 自动切换次数 | 高频切换时检查模型健康与上游额度 |
| `api_key_quotas` | API Key 数 × 模型数 × 日期 | 每日每组合一行，按活跃 Key/模型估算 |
| `model_traffic_daily` | 模型数 × 日期 | 每日每模型一行，记录尝试/错误/延迟累计 |
| `relay_rate_limit_events` | 活跃客户端 IP/Key × 每分钟请求量 | 系统每小时清理过期事件 |
| `relay_locks` | 活跃租约数 | 正常应接近 0，过期租约由清理任务删除 |

经验值：每条约 1 KiB 的审计记录，100 万条约 1 GiB；会话消息按实际 JSON 大小估算。数据库磁盘保留至少 2 倍当前数据量，备份目录保留与保留天数匹配的空间。

## 5. 告警阈值与扩容触发

- 队列拒绝率连续 5 分钟 > 5%：先看上游 429/延迟与并发，再考虑提高并发或增加模型池。
- 入口 429 比例 > 10%：检查客户端突增和 IP/Key RPM，避免只扩容 Relay 而放大上游 429。
- 上游 429 冷却率 > 5%：降低并发、切换出口 IP、调整模型优先级或冷却策略。
- 模型切换率 > 50%：检查主选模型健康和区域可用性。
- 上游错误率 > 5%：确认网络、上游状态和出口合规。
- 实例 CPU > 70%、容器内存使用率 > 75%、DB 连接池使用率 > 70% 持续 15 分钟：触发纵向/横向评估。
- 数据库连接已超安全预算时，优先降低单实例池大小或增加 PostgreSQL 连接上限，不能盲目增加实例。

## 6. 压测与容量复核

发布前至少验证：

1. 入口 IP/单 Key 限流返回 429，且不会误触发上游。
2. 上游并发满时队列拒绝指标增长，恢复后归零。
3. 达到目标并发时 `/actuator/prometheus` 的延迟、错误、切换和 DB 连接指标。
4. 双实例并发访问同一 session 不丢消息。
5. 备份、恢复、归档清理在整个容量周期内可完成。
## 7. 基于真实流量的容量报告

管理员可查询：

```text
GET /v1/admin/capacity/report?days=7
```

报告基于 `model_traffic_daily` 真实上游尝试与 `api_key_quotas` token/请求数据，返回：

- 总体 attempts/successes/failures、成功率、失败率、429 率、平均延迟和理论吞吐 RPM。
- 当前与建议 `relay.upstream-concurrency.max-requests` 及原因（`capacity_headroom`、`upstream_pressure`、`stable`、`insufficient_traffic_samples`）。
- 当前与建议 `relay.context.recent-messages` 及原因（`increase_context_capacity`、`reduce_context_cost`、`stable`、`insufficient_token_samples`）。
- 当前与建议 `traffic_performance` 规则权重及原因。
- 逐模型 attempts、429/区域/超时、延迟、流量评分、token 与平均每请求 token。

建议规则：

- 样本数低于 `relay.traffic.min-samples` 时不做调整建议。
- 429 率 >=5% 或失败率 >=20% 时建议并发减 1，并提高流量性能规则权重。
- 429 率 <=1%、失败率 <=5%、平均延迟 <=目标延迟 80% 时建议增加 1 并发（不超过推荐上限）。
- 平均 token/请求 > 目标值 120% 时建议 `recent-messages` 减 2；低于目标值 50% 时增加 2。

报告仅提供建议，不会自动改配置。应用前应结合告警、Prometheus 聚合指标、负载测试和 [自愈边界](ops-automation.md)。流式尝试延迟记录为首字节时间（TTFB），不是完整流式响应时长。

历史流量/额度/审计数据的保留与批量清理见 [长周期数据治理](data-governance.md)。

结合运维事件与运行指标的生产阈值校准见 [生产阈值校准](threshold-calibration.md)。

细粒度池/请求类型画像与未来容量预测见 [容量预测与细粒度流量](capacity-forecasting.md)。
