# 生产阈值校准

## 1. 数据来源

阈值校准聚合以下真实数据，不自动应用生产配置：

- `operational_metrics_daily`：入口请求/限流、队列拒绝、聊天失败、上游尝试/失败、切换、429 冷却和退避。
- `operational_events`：巡检、自愈、备份和恢复演练的成功/降级/失败事件。
- 容量报告：真实模型尝试、延迟、429、token 和并发/上下文建议。
- 治理报告：十类数据集总量、超期量与存储积压。
- 当前实例 `AlertEvaluator` 激活告警状态。

## 2. 运维事件上报

管理员接口：

```text
POST /v1/admin/operations/events
GET  /v1/admin/operations/events/summary?days=7
```

请求字段：`eventType`（最长32，匹配 `[a-z0-9._-]+`）、`status`（`success/degraded/warning/failed`）、`source`、可选 `occurredAt` 和 `details`（JSON，最多16KB）。

脚本：

```bash
OPS_EVENT_URL=http://127.0.0.1:8080/v1/admin/operations/events \
RELAY_ADMIN_API_KEY=<admin-key> \
bash ops/scripts/report-event.sh backup-drill failed 'restore verification failed'
```

`run-with-alert.sh` 会在 `OPS_EVENT_URL` 与 `RELAY_ADMIN_API_KEY` 已配置时自动上报被包装命令状态：退出0→success、退出1→degraded、其他→failed。事件上报失败不会掩盖原命令退出码。systemd 示例环境文件已配置这两个变量。

## 3. 校准报告

管理员接口：

```text
GET /v1/admin/calibration/report?days=7
```

报告包含：

- 运行指标汇总与派生比率。
- 运维事件按状态/类型汇总及失败数。
- 当前实例激活告警数。
- 治理数据集总量、总行数和超期行数。
- 10 类参数建议：并发、上下文窗口、流量规则权重、五类告警阈值、最小样本数和流量保留期。

每条建议包含当前值、建议值、单位、是否建议变更、置信度、原因、证据、应用方式与安全说明。

## 4. 校准安全规则

- 样本低于 `relay.alert.minimum-samples` 时只返回低置信度“样本不足”，不调整。
- 观测比率高于当前告警阈值时绝不自动放宽阈值，原因标记 `observed_above_threshold_keep_strict`。
- 低观测比率时单次最多收紧当前阈值的 50%，且不低于0.01。
- 容量、上下文与规则权重建议复用容量报告；并发/上下文变更需重启，规则权重可通过自动校准实验进行小流量 A/B，也可继续使用调度规则 API 手工灰度。
- 运维事件存在失败、当前实例告警激活或治理存在超期积压时，报告写入警告，提示先处理故障/积压。
- 保留期不得短于校准窗口；调整前先备份并执行治理 dry-run。

## 5. 应用建议

校准报告只提供建议，不自动修改配置：

1. 先检查 `warnings`、运维事件失败和当前激活告警；存在激活告警时禁止启动或采纳校准实验。
2. 将建议 `relay.alert.*`、`relay.upstream-concurrency.*`、`relay.context.*`、`relay.governance.*` 写入部署配置并安排滚动重启；可先用 `OBSERVATION` 实验观察当前环境稳定性。
3. `scheduling.traffic_performance.weight` 通过 `POST /v1/admin/calibration/experiments` 启动 `CANARY` 小流量 A/B；到期自动恢复基线后，仅对 `candidate_eligible_for_review` 显式调用 `POST /v1/admin/calibration/experiments/{id}/promote` 采纳。
4. 应用后继续观察校准报告、Prometheus 告警和巡检事件，避免频繁调整。
5. 实验接口、守卫阈值、状态机与回滚边界见 [自动校准实验框架](calibration-experiments.md)。

## 6. 边界

- 运行指标为按日聚合计数，不保存单请求原始序列；无法计算 p95 延迟或精确分位阈值。
- `AlertEvaluator` 告警状态仅代表当前实例；多实例全局告警仍以 Prometheus/Alertmanager 为准。
- 运维事件为自报数据，应按可信网络和管理员 Key 限制访问。
- 校准算法偏保守，主要提供单步变化；生产阈值仍需结合压测、容量规划和 Runbook 人工确认。
