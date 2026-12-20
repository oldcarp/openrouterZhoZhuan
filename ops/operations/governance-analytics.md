# 治理趋势与周期导出

## 1. 趋势分析接口

```text
GET /v1/admin/governance/trends?days=14&horizonDays=7
```

参数：

- `days`：趋势窗口，范围 1–90，默认 14。当前周期为包含今天在内的最近 `days` 天，上一周期为紧邻的等长窗口。
- `horizonDays`：可选，嵌入容量预测的未来天数；默认值和上限沿用 `relay.capacity.forecast-default-horizon-days`（默认 7）与 `relay.capacity.forecast-max-horizon-days`（默认 30）。
- 仅 `ADMIN` 可访问；普通用户返回 403，非法窗口返回 400。

响应结构：

- `currentPeriodStart` / `currentPeriodEnd`：当前周期起止日期。
- `currentPeriod` / `previousPeriod`：连续自然日数组，缺失日期补 0。
- `comparisons`：8 项周期环比。
- `retentionRecommendations`：十类数据集的只读保留建议。
- `capacityForecast`：复用 `/v1/admin/capacity/forecast` 的请求/token 趋势、并发风险与池/请求类型画像。

每日数据点包含 14 项计数指标：

```text
auditCount, switchCount,
trafficAttempts, trafficFailures, trafficRateLimited, trafficTokens, quotaRequests,
operationalRequests, operationalFailures, operationalQueueRejected, operationalSwitches,
eventTotal, eventFailed, archivedCount
```

其中 `eventFailed` 按运维事件 `status=failed`（忽略大小写）统计，`archivedCount` 按 `archived_at` 归日。

### 周期环比

`comparisons` 固定输出以下指标：`audit_rows`、`switch_rows`、`traffic_attempts`、`traffic_tokens`、`operational_requests`、`operational_failures`、`operations_events`、`archived_sessions`。

计算规则：

- 上一周期为 0、当前周期也为 0：`changeRate=0`，`direction=flat`。
- 上一周期为 0、当前周期大于 0：`changeRate=1.0`，`direction=up`。
- 其他情况：`(当前值 - 上一周期值) / 上一周期值`，保留 4 位小数；方向为 `up` / `down` / `flat`。

趋势只反映按日聚合变化，不能替代单请求追踪、告警根因分析或全局多实例监控。

## 2. 保留策略建议

每个数据集返回当前保留期、建议保留期、总行数、超期行数、超期占比、动作、原因和安全说明。规则如下：

| 条件 | `action` | `reason` | `recommendedRetentionDays` |
|---|---|---|---|
| 当前保留期为 0 | `keep` | `permanent_retention` | 0 |
| 总行数为 0 或超期行数为 0 | `keep` | `no_expired_rows` | 当前值 |
| 总行数 ≥ 1000 且超期占比 ≥ 25% | 可缩减时为 `reduce`，否则为 `cleanup_now` | `high_expired_share` / `minimum_retention_floor` | `max(30, floor(当前值 × 0.75))` |
| 其余存在超期行的情况 | `cleanup_now` | `eligible_rows_present` | 当前值 |

建议不会自动修改 `relay.governance.*`。缩减前必须确认审计、容量分析、阈值校准等仍需要的历史窗口，并先备份和执行 `cleanup?dryRun=true`。

## 3. 周期导出接口

```text
GET /v1/admin/governance/export?dataset=traffic&from=2026-12-01&to=2026-12-20&limit=10000&format=csv
```

参数：

- `dataset`：必填，支持 `audit`、`switch`、`traffic`、`traffic_breakdown`、`traffic_hourly`、`quota`、`operations_event`、`operations_metrics`、`archived_session`、`governance_snapshot`。快照数据集仅导出元数据，不包含 `payload_json`。
- `from` / `to`：ISO-8601 日期，范围包含首尾两天；`to` 默认今天，`from` 默认 `to - 29 天`。`from > to` 或非法日期返回 400。
- `limit`：未传或 ≤ 0 时默认 10000；大于 100000 返回 400。
- `format`：`csv`（默认）或 `jsonl`，其他值返回 400。

行为与格式：

- 查询按数据集时间字段和 `id` 升序，`< to + 1 天` 作为上界，兼容 `DATE` 与时间戳字段。
- 导出列由 `GovernanceDataset.exportColumns()` 固定白名单决定，不接受调用方指定 SQL、列或排序。
- CSV：`text/csv;charset=UTF-8`，带 UTF-8 BOM 与表头，字段使用双引号包裹并转义；以 `=`、`+`、`-`、`@` 开头的字段值前缀 `'` 以防止表格公式注入。
- JSONL：`application/x-ndjson;charset=UTF-8`，每行一个 JSON 对象，不做 CSV 公式前缀改写。
- 响应带 `Content-Disposition: attachment`，文件名只保留安全字符。
- 导出成功后写入 `governance.export` 管理审计，详情包含 `dataset`、`from`、`to`、`format`、`limit` 和 `exportedRows`。

## 4. 安全边界

1. 趋势与导出接口仅管理员可访问，不应直接暴露到公网；管理 Key 需按最小权限和轮换要求管理。
2. `management_audit` / `operational_events` 的详情列及 `archived_sessions.messages_json` 可能包含敏感业务数据；导出文件应与数据库同级保护，并设置保存期限。
3. CSV 公式防护仅针对字段值首字符，不能替代导出文件的访问控制；JSONL 保留原始字段，消费端必须按不可信数据处理。
4. 单个请求最多导出 100000 行，超出时应按日期分段导出；导出过程不落服务端文件、不修改业务数据。
5. 保留建议是人工决策辅助，不会自动缩减保留期或触发清理；执行实际清理前仍需备份并核对 `dry-run` 结果。
6. 趋势按实例本地自然日聚合，不保存单请求明细或耗时分布；小时级序列、峰值和置信区间由小时容量接口提供，容量预测嵌入值仍是趋势估计，不是容量承诺。

## 5. 运维检查

1. 每周检查趋势中的流量、失败、429、切换、运维事件和归档变化，结合容量预测安排压测或扩容。
2. 定期核对十类数据集超期占比；出现 `reduce` 建议时先确认合规和审计窗口，再调整保留配置并走发布流程。
3. 抽查 `governance.export` 管理审计，确认导出人、时间、数据集、范围和文件使用符合内部规范。
4. 对大批量历史数据先按季度/月分段导出并校验行数，避免在业务高峰占用数据库连接与磁盘空间。
5. 定时快照、HTML 可视化和本地/S3 归档使用方式见 [治理快照、可视化与归档](governance-snapshots.md)。