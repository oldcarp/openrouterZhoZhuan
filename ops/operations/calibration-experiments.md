# 自动校准实验框架

## 1. 目标与模式

框架用于把生产校准建议从“人工直接改配置”升级为“小流量验证、自动回退、人工采纳”的闭环，默认只运行一个实验，不自动采纳候选值。支持立即实验、持久化定时计划、实验内停止条件、Prometheus 指标、历史实验对比和无 JavaScript 的 HTML/SVG 复盘。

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

# 历史对比与可视化复盘
GET  /v1/admin/calibration/experiments/compare?from={id}&to={id}
GET  /v1/admin/calibration/experiments/compare/visualize?from={id}&to={id}
GET  /v1/admin/calibration/experiments/{id}/visualize

# 定时计划
GET    /v1/admin/calibration/plans?limit=50
POST   /v1/admin/calibration/plans
GET    /v1/admin/calibration/plans/{id}
PUT    /v1/admin/calibration/plans/{id}
DELETE /v1/admin/calibration/plans/{id}
POST   /v1/admin/calibration/plans/{id}/run
POST   /v1/admin/calibration/plans/{id}/cancel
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
| `stopWhenMinSamplesReached` | 可选，达到目标样本后立即结束实验；默认 `false`，仍保留固定时长窗口 |
| `stopOnActiveAlert` | 可选，当前评估实例存在激活告警时是否自动回滚；默认 `true` |
| `maxFailureRateIncrease` | 可选，覆盖全局失败率相对增幅守卫，范围 `0`–`1` |
| `maxRateLimitRateIncrease` | 可选，覆盖全局 429 率相对增幅守卫，范围 `0`–`1` |
| `maxAbsoluteFailureRate` | 可选，覆盖失败率绝对上限守卫，范围 `0`–`1` |
| `maxAbsoluteRateLimitRate` | 可选，覆盖 429 率绝对上限守卫，范围 `0`–`1` |
| `maxLatencyIncreaseRatio` | 可选，覆盖 TREATMENT/CONTROL 延迟比守卫，范围 `0.1`–`1000` |

定时计划请求额外要求 `scheduledAt`（ISO-8601 本地日期时间），必须不早于当前时间且不超过 `max-plan-lead-days`，并提供与实验相同的模式、参数和停止条件字段。停止请求可选传入 `{"reason":"operator reason"}`。

## 3. 定时计划与停止条件

定时计划持久化在 `calibration_experiment_plans`，保存模式、参数、候选值、灰度比例、时长、最小样本、停止条件、守卫覆盖值、`scheduledAt`、状态、关联实验 ID 和最近一次启动错误。

计划状态：

| 状态 | 含义 |
|---|---|
| `PENDING` | 已启用并等待到期；可修改或取消 |
| `RUNNING` | 已创建并关联实验，实验仍在运行 |
| `COMPLETED` / `ROLLED_BACK` / `FAILED` / `CANCELLED` / `PROMOTED` | 与关联实验结果同步 |
| `FAILED`（无实验） | 到期启动被安全闸门拒绝，`lastError` 记录原因，可手动 `run` 重试 |

调度规则：

- `CalibrationExperimentScheduler` 继续使用 `calibration-experiment-evaluation` 分布式任务租约，同一周期先评估当前实验，再同步关联计划状态，最后扫描 `enabled=true AND status=PENDING AND scheduledAt<=now` 的到期计划。
- 全局已有运行中实验时，到期计划保持 `PENDING` 并在下一周期重试，不标记失败，也不绕过唯一 `active_slot`。
- 计划启动仍复用实验启动安全闸门；目标规则停用、已有灰度、候选值冲突或激活告警会写入 `FAILED` 与 `lastError`。
- `POST .../plans/{id}/run` 可提前运行 `PENDING` 或 `FAILED` 计划；仍不接受绕过全局单实验和启动安全闸门。
- 计划为一次性计划，不提供 cron 循环；`PUT` 仅允许修改 `PENDING` 计划，`DELETE` 仅允许删除未运行或未产生成功实验结果的计划。

停止条件按实验快照保存，避免运行期间全局配置变化导致守卫漂移：

- `durationMinutes` 与 `minSamples` 是基础窗口；开启 `stopWhenMinSamplesReached` 后，达到目标样本即可提前安全结束并恢复基线。
- `stopOnActiveAlert=false` 仅关闭本实例应用内告警触发的自动回滚，不会关闭失败率、429、延迟守卫，也不会关闭 Prometheus/Alertmanager 外部告警。
- 五个守卫阈值可按实验/计划覆盖；未提供字段继续使用全局 `relay.calibration.experiment.*` 默认值。

## 4. 启动安全闸门

启动前必须同时满足：

1. 调用方为管理员 Key。
2. 当前实例没有激活告警。
3. 全局没有其他 `RUNNING` 实验；数据库通过唯一 `active_slot` 防止多实例并发启动。
4. `CANARY` 的目标规则已启用、尚无既有灰度（`canaryPercent > 0`），且候选值与当前基础权重不同。
5. 参数、候选值、比例、时长和样本数均在边界内。

启动 `CANARY` 前会保存目标规则的完整快照：是否已有覆写、基础权重、原灰度权重/比例、启停状态和描述；随后写入基础权重 + 候选灰度权重 + 实验比例。`OBSERVATION` 不访问或修改调度规则。

## 5. 分组与指标

- 只有自动路由请求参与实验；显式指定模型的请求不分组。
- `CANARY` 分组复用调度规则稳定分桶（API Key + 模型池 + 请求类型 + SHA-256），并直接以规则解析出的 `canaryApplied` 结果作为 `TREATMENT` / `CONTROL`，与实际调度一致。
- 上下文裁剪和模型回退会复制分组字段，分组字段标记为内部 `@JsonIgnore`，不会发给上游或客户端。
- `TrafficRecordingProviderAdapter` 按上游尝试记录实验组 attempts、successes、failures、429 和总延迟；一次回退链中的每次上游尝试都会计入对应组。
- 指标按 `experiment_id + variant + date` 原子累加，多实例共享数据库合计；记录失败仅旁路忽略，不影响业务请求。
- 报告返回三组 `attempts/successes/failures/rateLimited/totalLatency/successRate/failureRate/rateLimitRate/averageLatency`。
- 每次上游尝试同步更新 Prometheus 计数器与延迟 Timer；实验启动、结束、回滚、漂移和人工采纳计入转换计数器。

指标分组反映上游尝试稳定性，不等同于最终 HTTP 请求成功率；流式尝试延迟沿用首字节时间（TTFB）语义。

## 6. 自动评估与回滚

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

## 7. 历史对比、可视化复盘与 Prometheus 指标

### 7.1 历史实验对比

`GET /v1/admin/calibration/experiments/compare?from={id}&to={id}` 对两次历史实验输出：

- 双方模式、参数、状态、结论、灰度比例、目标样本和总样本；
- `CONTROL` / `TREATMENT` / `OBSERVATION` 三组 `attempts/successes/failures/rateLimited` 以及成功率、失败率、429率、平均延迟的差值（对比实验 - 基准实验）；
- 每个 CANARY 实验的 `TREATMENT - CONTROL` 成功率/失败率/429率差值与延迟比，以及是否达到目标样本；
- `comparable`：仅当模式与参数完全相同时为 `true`；不同口径仍可查看，但只作历史参考，不应当作同实验结论。

对比是只读计算，不改变实验、规则或候选值，也不自动执行 `promote`。

### 7.2 HTML/SVG 复盘

- `GET /v1/admin/calibration/experiments/{id}/visualize`：单实验复盘，展示状态、时间线、三组指标、成功率/失败率/429率 SVG、平均延迟 SVG 和停止条件/守卫判定。
- `GET /v1/admin/calibration/experiments/compare/visualize?from={id}&to={id}`：双实验对比，增加历史差异表、CANARY 处置效果表及两次实验的完整分组视图。
- 响应为 `text/html;charset=UTF-8`，设置 `Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; img-src data:` 和 `X-Content-Type-Options: nosniff`；无 JavaScript、无外部资源，所有动态文本均 HTML 转义。

### 7.3 Prometheus 指标

| 指标 | 含义 |
|---|---|
| `relay_calibration_experiment_running` | 当前实例是否持有运行中实验（0/1 Gauge） |
| `relay_calibration_experiment_attempts_total{experiment,variant,result}` | 实验上游尝试计数，`result=success/failure` |
| `relay_calibration_experiment_rate_limited_total{experiment,variant}` | 实验分组中 429/限流尝试计数 |
| `relay_calibration_experiment_attempt_latency_seconds{experiment,variant,result}` | 上游尝试延迟 Timer（stream 为 TTFB） |
| `relay_calibration_experiment_transitions_total{experiment,mode,status,outcome,action}` | 启动、完成、回滚、漂移、取消和人工采纳转换计数 |
| `relay_calibration_experiment_plan_events_total{action,status}` | 计划创建、更新、取消、到期启动和启动失败计数 |

`experiment` 标签按实验 ID 增长，长期运行时需结合 Prometheus 保留周期控制卡片基数；运行 Gauge 为实例级，多实例部署按 `sum` 聚合。

## 8. 人工采纳

仅 `CANARY`、`COMPLETED`、`candidate_eligible_for_review` 且当前无激活告警的实验允许 `promote`：

1. 将目标规则基础权重设为 `candidateValue`。
2. 清除灰度权重（`canaryWeight=null`）和灰度比例（`0`）。
3. 实验状态改为 `PROMOTED`，保留历史指标与决策原因。

采纳是显式管理员动作，框架不会在实验完成后自动推广候选值。

## 9. 配置

```properties
relay.calibration.experiment.enabled=true
relay.calibration.experiment.evaluation-interval-millis=60000
relay.calibration.experiment.initial-delay-millis=30000
relay.calibration.experiment.default-duration-minutes=60
relay.calibration.experiment.max-duration-minutes=1440
relay.calibration.experiment.default-canary-percent=10
relay.calibration.experiment.max-canary-percent=25
relay.calibration.experiment.max-plan-lead-days=30
relay.calibration.experiment.default-min-samples=100
relay.calibration.experiment.min-samples-floor=5
relay.calibration.experiment.default-stop-on-active-alert=true
relay.calibration.experiment.default-stop-when-min-samples-reached=false
relay.calibration.experiment.max-failure-rate-increase=0.05
relay.calibration.experiment.max-rate-limit-rate-increase=0.03
relay.calibration.experiment.max-absolute-failure-rate=0.20
relay.calibration.experiment.max-absolute-rate-limit-rate=0.10
relay.calibration.experiment.max-latency-increase-ratio=1.50
```

## 10. 审计

管理审计动作：

- `calibration_experiment.start`
- `calibration_experiment.stop`
- `calibration_experiment.evaluate_transition`
- `calibration_experiment.promote`
- `calibration_experiment.auto_complete`
- `calibration_experiment.auto_rollback`
- `calibration_experiment.auto_drift_detected`
- `calibration_plan.create` / `update` / `cancel` / `delete` / `run`
- `calibration_plan.auto_start` / `auto_start_failed`

定时任务自动转换时请求上下文为空，审计详情记录模式、参数、状态、结果、原因、比例以及三组尝试数；计划审计额外记录 `scheduledAt`、计划状态、关联实验 ID 和最近错误。

## 11. 推荐流程

1. 调用 `GET /v1/admin/calibration/report?days=7`，检查告警、失败事件与推荐证据。
2. 对 `scheduling.traffic_performance.weight` 启动 `CANARY`，比例建议 5%–10%，覆盖多个 API Key 和请求类型，避免稳定分桶只落入单组。
3. 跟踪实验详情中的样本和失败率/429/延迟，不要在中途手工修改目标规则。
4. 到期自动恢复基线后，仅对 `candidate_eligible_for_review` 显式 `promote`。
5. 对其他需要重启的参数，可先启动 `OBSERVATION` 做稳定性观察，再按发布流程修改配置。

## 12. 边界

- 仅调度规则权重支持自动在线应用；其他校准参数只支持观察或人工重启应用。
- 稳定分桶按 API Key/模型池/请求类型而非逐请求随机抽样，少数 Key 或单一请求类型可能导致两组样本不均衡。
- 多实例调度规则缓存默认 15 秒；实验结束后的规则恢复在其他实例可能最多延迟一个缓存周期生效，而实验分组从 `active_slot` 清除时立即停止计数。
- `AlertEvaluator` 是实例级告警；多实例主动回滚仍应结合 Prometheus/Alertmanager。失败率、429 和延迟守卫使用共享数据库分组指标，可跨实例合计。
- 实验、指标和计划表保存操作历史，当前未纳入十类数据治理自动清理策略，需随运维周期人工归档。
- 定时计划是一次性计划；到期时若已有运行中实验会保留 `PENDING` 等下一评估周期；其他启动失败进入 `FAILED`，不会自动重试，需管理员处理后手动 `run`。
- `stopOnActiveAlert=false` 只影响应用内实例级告警守卫；失败率、429、延迟阈值与外部 Prometheus/Alertmanager 告警仍独立生效。
- 历史对比只基于聚合计数和平均延迟，不提供显著性检验，也不把上游尝试成功率等同于最终业务质量；不同模式或参数会标记为不可直接比较。
- 可视化页面只读、无脚本且经过 HTML 转义；Prometheus `experiment` 标签会随历史实验增长，需要按保留策略控制卡片基数。
- 本框架不保证候选权重一定优于基线，只确保小流量、守卫、自动回退和人工采纳边界；结果仍需结合真实业务质量、成本与历史复盘评估。