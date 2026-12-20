# 自动校准实验框架

## 1. 目标与模式

框架用于把生产校准建议从“人工直接改配置”升级为“小流量验证、自动回退、人工采纳”的闭环，默认只运行一个实验，不自动采纳候选值。

| 模式 | 是否修改运行配置 | 支持参数 | 指标分组 |
|---|---|---|---|
| `CANARY` | 是，仅修改内置调度规则权重 | `scheduling.<rule>.weight`，常用 `scheduling.traffic_performance.weight` | `CONTROL` / `TREATMENT` |
| `OBSERVATION` | 否 | 校准报告中的 10 类已知参数，或 `scheduling.<rule>.weight` | `OBSERVATION` |

`OBSERVATION` 是候选参数尚未上线时的稳定性观察窗口，不隔离候选值；它用于确认当前环境在计划窗口内没有明显失败、429 或告警压力。`CANARY` 才进行真实 A/B 分组。

## 2. 管理员接口

```text
GET  /v1/admin/calibration/experiments?limit=50
POST /v1/admin/calibration/experiments
GET  /v1/admin/calibration/experiments/{id}
POST /v1/admin/calibration/experiments/{id}/evaluate
POST /v1/admin/calibration/experiments/{id}/stop
POST /v1/admin/calibration/experiments/{id}/promote
```

启动请求字段：

| 字段 | 说明 |
|---|---|
| `mode` | `CANARY`（默认）或 `OBSERVATION` |
| `parameter` | `CANARY` 必须为 `scheduling.<内置规则名>.weight`；`OBSERVATION` 必须为已知校准参数 |
| `candidateValue` | 候选数值，必须为非负有限数；`CANARY` 还必须是 0–100 且不同于当前基础权重 |
| `canaryPercent` | 仅 `CANARY` 使用，1–`max-canary-percent`，默认 10，默认上限 25 |
| `durationMinutes` | 1–`max-duration-minutes`，默认 60，默认上限 1440 |
| `minSamples` | 最小统计样本，默认 100，下限 5 |
| `notes` | 可选，最长 512 字符 |

停止请求可选传入 `{"reason":"operator reason"}`。

## 3. 启动安全闸门

启动前必须同时满足：

1. 调用方为管理员 Key。
2. 当前实例没有激活告警。
3. 全局没有其他 `RUNNING` 实验；数据库通过唯一 `active_slot` 防止多实例并发启动。
4. `CANARY` 的目标规则已启用、尚无既有灰度（`canaryPercent > 0`），且候选值与当前基础权重不同。
5. 参数、候选值、比例、时长和样本数均在边界内。

启动 `CANARY` 前会保存目标规则的完整快照：是否已有覆写、基础权重、原灰度权重/比例、启停状态和描述；随后写入基础权重 + 候选灰度权重 + 实验比例。`OBSERVATION` 不访问或修改调度规则。

## 4. 分组与指标

- 只有自动路由请求参与实验；显式指定模型的请求不分组。
- `CANARY` 分组复用调度规则稳定分桶（API Key + 模型池 + 请求类型 + SHA-256），并直接以规则解析出的 `canaryApplied` 结果作为 `TREATMENT` / `CONTROL`，与实际调度一致。
- 上下文裁剪和模型回退会复制分组字段，分组字段标记为内部 `@JsonIgnore`，不会发给上游或客户端。
- `TrafficRecordingProviderAdapter` 按上游尝试记录实验组 attempts、successes、failures、429 和总延迟；一次回退链中的每次上游尝试都会计入对应组。
- 指标按 `experiment_id + variant + date` 原子累加，多实例共享数据库合计；记录失败仅旁路忽略，不影响业务请求。
- 报告返回三组 `attempts/successes/failures/rateLimited/totalLatency/successRate/failureRate/rateLimitRate/averageLatency`。

指标分组反映上游尝试稳定性，不等同于最终 HTTP 请求成功率；流式尝试延迟沿用首字节时间（TTFB）语义。

## 5. 自动评估与回滚

`CalibrationExperimentScheduler` 默认每 60 秒评估一次，多实例通过 `calibration-experiment-evaluation` 任务租约保证单实例执行；也可调用 `POST .../{id}/evaluate` 手动触发。

守卫样本门槛为 `min(minSamples, min-samples-floor)`，默认下限 5；统计完成仍要求每组达到 `minSamples`。

| 守卫 | 条件（达到守卫样本后） |
|---|---|
| 激活告警 | 当前评估实例存在激活告警，立即回滚，不等样本 |
| 对照组失败率 | `TREATMENT` 失败率 > `CONTROL` 失败率 + 0.05，或 > 0.20 |
| 对照组 429 率 | `TREATMENT` 429 率 > `CONTROL` 429 率 + 0.03，或 > 0.10 |
| 对照组延迟 | `CONTROL` 平均延迟 > 0 且 `TREATMENT` > `CONTROL` × 1.5 |
| 观察失败/429 | `OBSERVATION` 失败率 > 0.20 或 429 率 > 0.10 |

状态与结果：

| 状态 | `outcome` | 规则处理 |
|---|---|---|
| `RUNNING` | 空 | `CANARY` 实验灰度生效 |
| `COMPLETED` | `candidate_eligible_for_review` | 到期且样本充足、守卫通过；已恢复实验前规则，等待人工采纳 |
| `COMPLETED` | `observation_completed` | 观察窗口完成且守卫通过；无配置改动 |
| `COMPLETED` | `inconclusive_insufficient_samples` | 到期但样本不足；已恢复实验前规则，结论不足以采纳 |
| `ROLLED_BACK` | `guardrail_breach` | 触发告警或守卫；已恢复实验前规则 |
| `CANCELLED` | `manual_cancelled` | 人工停止；`CANARY` 已恢复实验前规则 |
| `FAILED` | `rule_drift_detected` | 实验期间规则被外部改动；不覆盖人工变更 |
| `PROMOTED` | `candidate_promoted` | 人工采纳候选值，基础权重更新为候选值且清除灰度 |

规则漂移检测同时校验基础权重、灰度权重、灰度比例、启停状态和实验描述；检测到外部修改时仅结束实验，不执行快照恢复。

## 6. 人工采纳

仅 `CANARY`、`COMPLETED`、`candidate_eligible_for_review` 且当前无激活告警的实验允许 `promote`：

1. 将目标规则基础权重设为 `candidateValue`。
2. 清除灰度权重（`canaryWeight=null`）和灰度比例（`0`）。
3. 实验状态改为 `PROMOTED`，保留历史指标与决策原因。

采纳是显式管理员动作，框架不会在实验完成后自动推广候选值。

## 7. 配置

```properties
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
```

## 8. 审计

管理审计动作：

- `calibration_experiment.start`
- `calibration_experiment.stop`
- `calibration_experiment.evaluate_transition`
- `calibration_experiment.promote`
- `calibration_experiment.auto_complete`
- `calibration_experiment.auto_rollback`
- `calibration_experiment.auto_drift_detected`

定时任务自动转换时请求上下文为空，审计详情记录模式、参数、状态、结果、原因、比例以及三组尝试数。

## 9. 推荐流程

1. 调用 `GET /v1/admin/calibration/report?days=7`，检查告警、失败事件与推荐证据。
2. 对 `scheduling.traffic_performance.weight` 启动 `CANARY`，比例建议 5%–10%，覆盖多个 API Key 和请求类型，避免稳定分桶只落入单组。
3. 跟踪实验详情中的样本和失败率/429/延迟，不要在中途手工修改目标规则。
4. 到期自动恢复基线后，仅对 `candidate_eligible_for_review` 显式 `promote`。
5. 对其他需要重启的参数，可先启动 `OBSERVATION` 做稳定性观察，再按发布流程修改配置。

## 10. 边界

- 仅调度规则权重支持自动在线应用；其他校准参数只支持观察或人工重启应用。
- 稳定分桶按 API Key/模型池/请求类型而非逐请求随机抽样，少数 Key 或单一请求类型可能导致两组样本不均衡。
- 多实例调度规则缓存默认 15 秒；实验结束后的规则恢复在其他实例可能最多延迟一个缓存周期生效，而实验分组从 `active_slot` 清除时立即停止计数。
- `AlertEvaluator` 是实例级告警；多实例主动回滚仍应结合 Prometheus/Alertmanager。失败率、429 和延迟守卫使用共享数据库分组指标，可跨实例合计。
- 实验和指标表保存操作历史，当前未纳入十类数据治理自动清理策略，需随运维周期人工归档。
- 本框架不保证候选权重一定优于基线，只确保小流量、守卫、自动回退和人工采纳边界；结果仍需结合真实业务质量与成本评估。