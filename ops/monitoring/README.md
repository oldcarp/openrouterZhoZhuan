# 监控告警与多实例看板

## 指标链路

- 服务暴露 `GET /actuator/prometheus`，依赖 `micrometer-registry-prometheus`。
- 每个实例独立暴露指标，Prometheus 抓取多个目标后自动生成 `instance` 标签，使用 `sum(...)` / `sum by (...)` 聚合多实例。
- Grafana Dashboard 使用 PromQL 对全实例聚合，不需要应用侧额外汇总进程。

## 关键指标

| 指标 | 含义 |
|---|---|
| `relay_entry_requests_total` | 进入 `/v1/**` 的请求总数 |
| `relay_chat_requests_total{result="true|false"}` | 聊天成功/失败总数 |
| `relay_rate_limited_total` | 入口 IP 限流 429 总数 |
| `relay_upstream_attempts_total{model,result}` | 上游尝试次数 |
| `relay_upstream_queue_rejected_total` | 并发队列拒绝次数 |
| `relay_upstream_queue_active` | 当前实例占用的上游并发槽位 |
| `relay_model_rate_limit_cooldown_total{model}` | 上游 429 冷却次数 |
| `relay_model_switches_total{from,to}` | 模型切换次数 |
| `relay_alert_rate{alert}` | 应用内告警当前速率 |
| `relay_alert_active{alert}` | 应用内告警是否激活 |
| `relay_calibration_experiment_running` | 当前实例是否持有运行中校准实验（0/1） |
| `relay_calibration_experiment_attempts_total{experiment,variant,result}` | 实验分组上游尝试次数 |
| `relay_calibration_experiment_rate_limited_total{experiment,variant}` | 实验分组 429/限流次数 |
| `relay_calibration_experiment_attempt_latency_seconds{experiment,variant,result}` | 实验上游尝试延迟（流式为 TTFB） |
| `relay_calibration_experiment_transitions_total{experiment,mode,status,outcome,action}` | 实验状态转换次数 |
| `relay_calibration_experiment_plan_events_total{action,status}` | 定时计划管理与启动事件 |

## 启动监控

1. 按实际实例地址修改 `prometheus.yml` 的 `targets`。
2. 将 `prometheus.yml` 和 `alerts.yml` 挂载到 Prometheus 配置目录并启动 Prometheus。
3. 在 Grafana 中添加 Prometheus 数据源，导入 `grafana-dashboard.json`。
4. 按需调整 `alerts.yml` 中的阈值与 `for` 持续时间。

## 应用内阈值配置

应用内 `AlertEvaluator` 默认每 60 秒评估一次、使用 5 分钟滑动窗口，配置位于 `application.properties`：

```properties
relay.alert.enabled=true
relay.alert.evaluation-interval-millis=60000
relay.alert.window-millis=300000
relay.alert.initial-delay-millis=30000
relay.alert.minimum-samples=5
relay.alert.queue-rejection-rate=0.05
relay.alert.entry-rate-limit-rate=0.10
relay.alert.upstream-429-rate=0.05
relay.alert.switch-rate=0.50
relay.alert.upstream-error-rate=0.05
```

管理员可通过 `GET /v1/admin/alerts` 查询本实例最近一次评估的速率、阈值、样本数和激活状态。应用内告警用于单实例自检；生产多实例告警以 Prometheus/Alertmanager 聚合规则为准。
## 相关运维文档

- 告警处置：[Alert Runbook](../operations/alert-runbook.md)
- 部署与滚动升级：[Deployment](../operations/deployment.md)
- 容量规划：[Capacity Planning](../operations/capacity-planning.md)
