# 告警处置 Runbook

指标与看板见 [监控说明](../monitoring/README.md)。先确认告警区间与实例，再执行对应处置。所有命令示例中的实例/容器名称按实际环境替换。

## 通用排查命令

```bash
# 最近日志
docker compose logs --since 15m relay

# 健康检查
curl -fsS http://relay-1:8080/healthz

# 主要指标
curl -fsS http://relay-1:8080/actuator/prometheus | grep '^relay_'
```

Prometheus 常用查询：

```promql
sum(rate(relay_entry_requests_total[5m]))
sum(rate(relay_rate_limited_total[5m])) / clamp_min(sum(rate(relay_entry_requests_total[5m])), 1e-9)
sum(rate(relay_upstream_queue_rejected_total[5m])) / clamp_min(sum(rate(relay_upstream_attempts_total[5m])) + sum(rate(relay_upstream_queue_rejected_total[5m])), 1e-9)
sum(rate(relay_upstream_attempts_total{result="false"}[5m])) / clamp_min(sum(rate(relay_upstream_attempts_total[5m])), 1e-9)
```

## 1. RelayUpstreamQueueRejectionRateHigh

**含义**：全实例共享上游并发槽位不足，队列在等待窗口内拿不到许可，返回 503。

**优先动作**：

1. 查看 `relay_upstream_queue_active` 是否持续等于 `relay.upstream-concurrency.max-requests`。
2. 查看上游 429/错误率与平均延迟；若上游延迟升高，先处理上游，不要盲目提高并发。
3. 确认无客户端重试风暴和单 Key 突增。
4. 确有容量余量时，逐步提高 `relay.upstream-concurrency.max-requests`（每次 1–2），观察 5–10 分钟；否则等待在途请求结束或水平扩容 Relay 实例增强入口处理。

**恢复确认**：队列拒绝率 5–10 分钟回落到 5% 以下，503 日志停止增长。

## 2. RelayEntryRateLimitRateHigh

**含义**：入口 IP 限流一分钟窗口命中率超过 10%。

**优先动作**：

1. 查看 `relay_rate_limited_total` 按实例和上游出口 IP 分布。
2. 检查是否有异常扫描/重试或单个出口 IP 超限；可临时降低客户端重试或分摊出口。
3. 如为正常业务增长，评估提高 `relay.rate-limit.ip-rpm`；提高前确认单 Key RPM、上游并发和模型额度能够承受。
4. 检查代理是否正确传递 `X-Forwarded-For`，避免所有请求被归并到同一 IP。

**恢复确认**：入口 429 比例 < 10%，无持续重试增长。

## 3. RelayUpstream429RateHigh

**含义**：上游 429 冷却次数占上游尝试超过 5%。

**优先动作**：

1. 查看 `relay_model_rate_limit_cooldown_total` 与 `model` 标签，定位被限流模型。
2. 检查是否超过 OpenRouter 免费 RPM、出口 IP 是否被共享、是否多实例误放大并发。
3. 降低 `relay.upstream-concurrency.max-requests`，暂缓该模型优先级或切换备用模型。
4. 若为单 IP 额度，考虑更换合规出口；不要用伪造 `X-Forwarded-For` 绕过上游限流。
5. 确认每日刷新后模型列表与区域可用性。

**恢复确认**：上游 429 冷却率 < 5%，429 分片消失，模型健康分恢复。

## 4. RelayModelSwitchRateHigh

**含义**：模型切换次数相对最终聊天请求超过 50%。

**优先动作**：

1. 查看 `relay_model_switch_reason_total` 和 `relay_model_switches_total{from,to}`。
2. 结合 `relay_model_rate_limit_cooldown_total` 与健康分判断是 429、403、超时还是模型不可用。
3. 检查 `/v1/models/status` 与每日刷新快照，禁用长期不可用模型或调整优先级。
4. 检查上游延迟和出口网络；必要时增加健康探测频率。

**恢复确认**：切换率稳定低于 50%，切换原因不再集中增长。

## 5. RelayUpstreamErrorRateHigh

**含义**：上游尝试失败率超过 5%，严重级别 critical。

**优先动作**：

1. 查看 `relay_upstream_attempts_total{result="false"}` 与日志中的上游状态码/错误分类。
2. 检查 OpenRouter 状态页、DNS、TLS、出口网络、防火墙和 `OPENROUTER_API_KEY` 是否有效。
3. 判断是否影响全部模型还是单模型；全模型异常优先排查网络和上游服务。
4. 若持续不可用，暂停非关键流量并将状态同步给调用方。

**恢复确认**：错误率连续 10 分钟 < 5%，聊天成功响应恢复。

## 6. RelayUpstreamQueueSaturated

**含义**：全实例活跃并发槽位持续达到默认上限 4。

**优先动作**：

1. 对应队列拒绝率与在途请求数，确认是短时突发还是持续满载。
2. 检查上游延迟；持续高延迟会放大并发占用。
3. 评估提高并发上限或优化模型选择；不要超过测试过的上游安全 RPM。

**恢复确认**：`sum(relay_upstream_queue_active)` 长时间低于上限。

## 7. RelayInstanceDown

**含义**：Prometheus 连续 2 分钟无法抓取实例指标，严重级别 critical。

**优先动作**：

1. 确认容器/进程状态、重启次数和宿主机资源。
2. 检查 `/healthz`、端口、网络策略和数据库连通性。
3. 查看实例日志是否有 OOM、SQLite/PostgreSQL 连接失败或启动异常。
4. 重启故障实例；若滚动升级中触发，检查新版本健康检查和数据库兼容性。
5. 多实例环境下先摘除故障实例，避免继续分流。

**恢复确认**：`up{job="openrouter-relay"}` 恢复 1，`/healthz` 200，流量恢复。

## 8. RelayApplicationAlertActive

**含义**：实例内 `AlertEvaluator` 报告某类阈值告警激活。

**优先动作**：

1. 调用管理员接口查看具体详情：`GET /v1/admin/alerts`。
2. 根据 `alert` 名称跳转到本 Runbook 对应的 1–5 项。
3. 确认是有真实流量异常而非测试流量；应用内告警只反映当前实例，结合 Prometheus 聚合判断全局状态。

**恢复确认**：`relay_alert_active{alert="..."}` 回到 0，管理员接口 `active=false`。

## 升级与回滚原则

- 告警处置无法在 15 分钟内恢复时，先降级到上一个稳定模型/实例版本。
- 恢复数据库前停止全部实例，并按 [部署文档](deployment.md) 的备份恢复步骤执行。
- 每次故障后记录根因、处理动作和阈值/容量调整建议。