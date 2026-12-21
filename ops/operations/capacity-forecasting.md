# 容量预测与小时级流量画像

## 1. 流量画像数据

### 日级全局与维度

`model_traffic_daily` 按日期+模型记录 attempts、successes、failures、429、区域限制、超时、累计/最大延迟和更新时间；`model_traffic_breakdown_daily` 再按模型池与请求类型拆分。

维度规范：

- `pool`：来自模型 `modality`，如 `text`、`vision`，默认 `unknown`。
- `request_type`：`TOOL_CALL`（请求包含 tools）、`STREAMING`（stream=true）、`STANDARD`，默认 `STANDARD`。
- 原有 `model_traffic_daily` 继续保存全局汇总，兼容已有容量/校准查询。

### 小时级维度

`model_traffic_hourly` 按 `hour_start + model_id + pool + request_type` 唯一，原子记录 attempts、successes、failures、429、区域限制、超时、累计/最大延迟、更新时间，以及：

- `prompt_tokens`、`completion_tokens`、`total_tokens`、`usage_samples`：按小时汇总真实上游 usage；非流式在响应返回时与 attempt 同次原子更新，流式在最终 usage 分片时补记到 attempt 所属小时，并通过请求级标记避免重复计数。
- `total_cost_usd`：记录当时模型 `inputCost/outputCost` 与 prompt/completion tokens 计算出的估算 USD 成本；免费模型通常为 0，价格变化不回溯历史。
- 固定延迟直方图桶：`<=100/250/500/1000/2000/5000/10000/30000/60000ms` 与 `>60000ms`，用于近似 p50/p90/p95/p99，流式仍为 TTFB 语义。

同一上游尝试同时更新日汇总、维度日汇总和小时维度；单表写入失败不会阻断业务请求。新增列均为可空字段，Hibernate `update` 可平滑升级已有 SQLite/PostgreSQL 表。

## 2. 上下文感知流量评分

`traffic_performance` 规则评分时先读取同模型、同池、同请求类型的维度画像：

1. 维度样本为0时使用全局画像。
2. 维度样本达到 `relay.traffic.min-samples` 时完全使用维度评分。
3. 样本不足时按 `specificAttempts / minSamples` 权重与全局评分平滑融合。
4. 全局和维度均无样本时保持中性0.5。

因此模型可以提供同池/工具请求下的真实429、失败与延迟证据，避免仅凭全局混合流量误判。流式延迟仍记录首字节时间（TTFB）。

## 3. 日级容量预测接口

```text
GET /v1/admin/capacity/forecast?days=14&horizonDays=7
```

参数：

- `days`：历史窗口 1–90，默认14。
- `horizonDays`：预测未来天数，默认 `relay.capacity.forecast-default-horizon-days`（7），上限 `relay.capacity.forecast-max-horizon-days`（30）。

报告字段：

- 历史 attempts/tokens、日均值、线性回归日斜率。
- 未来每天预测 attempts/tokens，以及窗口累计预测和预计增长率。
- 当前并发、容量报告建议并发、按预测增长推算的 `projectedConcurrency`。
- 并发风险：`sufficient`、`scale_up_recommended`、`exceeds_configured_advice_limit`。
- 按 `pool/request_type` 的 attempts、成功率、429率、平均延迟和历史占比。
- `confidence` 与 `notes`，标注样本不足或每日聚合无法预测日内峰值。

算法：

- 将历史窗口按自然日补齐为连续序列，缺失日期按0处理。
- 对 daily attempts 与 daily tokens 分别做最小二乘线性回归。
- 未来每天预测值 = 50% 回归预测 + 50% 历史日均值，负值截断为0；正小数预测向上取整，避免稀疏流量预测被四舍五入为0。
- 按预测日均相对历史日均的增长比例推算并发，比例限制在0.5–2.0倍，避免单点异常导致极端并发建议。
- 日级预测只读，不自动修改并发、上下文或调度配置。

## 4. 小时级流量模型接口

```text
GET /v1/admin/capacity/hourly?days=7&horizonHours=24
```

参数：

- `days`：历史窗口 1–30，默认 7。
- `horizonHours`：未来预测小时数，默认 24，上限 `relay.capacity.hourly-forecast-max-horizon-hours`（168）。
- 校准参数：`relay.capacity.hourly-forecast-calibration-min-samples` 默认 `12`，`relay.capacity.hourly-forecast-max-z` 默认 `6.0`。

报告字段：

- `hourlySeries`：从窗口日 00:00 到当前小时的连续序列（缺失小时补 0），包含 attempts、成功率、429率、平均延迟、prompt/completion/total tokens、usageSamples、costUsd 以及 p50/p90/p95/p99 延迟。
- `timeOfDayProfile`：固定 24 项，按 `hourOfDay` 统计已完成小时的样本数、attempts 均值/标准差、成功率、429率、平均延迟、token 累计/均值/标准差、成本累计/均值/标准差、token 覆盖率及延迟分位。
- `peakHourStart` / `peakHourlyAttempts`：实际观测到的最高单小时 attempts；`peakHourOfDay`：跨天时间段画像中的平均峰值小时。
- 顶层 token/成本/延迟字段：`totalPromptTokens`、`totalCompletionTokens`、`totalTokens`、`usageSamples`、`totalCostUsd`、`averageCostPerRequestUsd`、`tokenCoverageRate`、`latencyP50Millis`、`latencyP90Millis`、`latencyP95Millis`、`latencyP99Millis`。
- `hourlyForecast`：未来每小时的 `hourStart`、样本数、预测 attempts/tokens/成本及各自 95% 区间、`intervalMultiplier`、`intervalMethod` 和逐点置信度。
- `intervalCalibrations`：分别给出 attempts/tokens/cost 的默认 z、校准后 z、残差样本数、是否完成经验校准、是否扩宽区间及原因。
- `confidence`、`notes`：标注样本不足、当前小时未完成、单日历史无法构建跨天画像、token usage 不完整、经验校准是否生效等。

小时预测与校准算法：

1. 对每个未来小时，分别使用同一 `hourOfDay` 的已完成历史样本均值作为 attempts、tokens、成本的预测中心，并保留样本标准差。
2. attempts 与 tokens 方差若小于均值，则使用泊松均值作为方差下限；成本使用样本方差，不施加泊松下限。
3. 区间校准对每个指标仅使用有非零历史的活动小时组，按 `hourOfDay` 做 leave-one-out 残差：`z = |actual - looMean| / sqrt(looVariance × (1 + 1/(n-1)))`。
4. 当残差样本数达到 `hourly-forecast-calibration-min-samples` 时，取残差 95% 分位并与默认 1.96 取较大值，且不超过 `hourly-forecast-max-z`，即 `calibratedZ = min(maxZ, max(1.96, q95))`；样本不足则保守沿用 1.96。
5. attempts/tokens 区间使用对应指标的 `calibratedZ × sqrt(variance × (1 + 1/n))`，成本区间使用成本样本方差与成本校准 z；attempts 预测点向上取整，成本保留 8 位小数，所有下界非负并保证 `lower <= projected <= upper`。
6. 逐点置信度：样本少于2为 `low`，少于5或小时总 attempts 低于 `relay.traffic.min-samples` 为 `medium`，否则为 `high`。
7. 当前未完成小时计入序列、总量和实际峰值，但不进入跨天时间段画像；tokens/成本仅在没有 usage 的上游响应中缺失，`usageSamples` 与 `tokenCoverageRate` 用于判断预测覆盖质量。

## 5. 边界

- 日级预测基于每日聚合，不包含小时峰值；日内峰值和时间段画像以小时接口为准。
- 小时数据按实例本地小时分桶，不跨时区转换；当前小时可能未完成，单日窗口无法形成完整跨天同小时画像。
- 小时预测为近似正态区间；经验校准使用有限历史残差的 95% 分位并只在样本充足时扩宽区间，不能视为严格覆盖率保证，也不能替代压测或上游 RPM 约束。
- tokens/成本依赖上游返回 usage；缺失 usage 的请求只计入 attempts 和延迟。成本按记录时模型价格估算，不回溯历史价格，也不等于上游账单。
- 延迟分位由固定直方图桶近似，老数据没有桶计数时分位值为0，但累计/最大延迟仍保留；大额区间外延迟会落入 `>60000ms` 桶。
- `projectedConcurrency` 是容量趋势参考，不替代上游模型 RPM、入口 IP/Key 限制和数据库连接预算。
- 日/维度/小时统计分别原子更新，极端写入故障下可能只成功部分表；旁路失败不会阻断业务请求。
- `model_traffic_breakdown_daily` 默认保留90天；`model_traffic_hourly` 默认保留30天，缩短会减少小时画像和预测历史。