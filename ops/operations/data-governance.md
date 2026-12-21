# 长周期数据治理

## 1. 治理数据集

| 数据集 | 表 | 时间字段 | 默认保留 |
|---|---|---|---|
| `audit` | `management_audit` | `created_at` | 365 天 |
| `switch` | `model_switches` | `switch_time` | 180 天 |
| `traffic` | `model_traffic_daily` | `date` | 90 天 |
| `traffic_breakdown` | `model_traffic_breakdown_daily` | `date` | 90 天 |
| `traffic_hourly` | `model_traffic_hourly` | `hour_start` | 30 天 |
| `quota` | `api_key_quotas` | `date` | 180 天 |
| `operations_event` | `operational_events` | `occurred_at` | 90 天 |
| `operations_metrics` | `operational_metrics_daily` | `date` | 365 天 |
| `archived_session` | `archived_sessions` | `archived_at` | 90 天 |
| `governance_snapshot` | `governance_report_snapshots` | `generated_at` | 180 天 |

保留天数设为 `0` 表示该数据集永久保留、不参与清理。配置项：

```properties
relay.governance.enabled=true
relay.governance.cleanup-interval-millis=86400000
relay.governance.initial-delay-millis=120000
relay.governance.audit-retention-days=365
relay.governance.switch-retention-days=180
relay.governance.traffic-retention-days=90
relay.governance.traffic-breakdown-retention-days=90
relay.governance.traffic-hourly-retention-days=30
relay.governance.quota-retention-days=180
relay.governance.operation-event-retention-days=90
relay.governance.operation-metrics-retention-days=365
relay.governance.archived-session-retention-days=90
relay.governance.snapshot-retention-days=180
relay.governance.batch-size=500
relay.governance.max-batches=1000
```

## 2. 管理员接口

```text
GET  /v1/admin/governance/report
GET  /v1/admin/governance/trends?days=14&horizonDays=7
GET  /v1/admin/governance/export?dataset=traffic&from=2026-12-01&to=2026-12-20&format=csv&limit=10000
POST /v1/admin/governance/cleanup?dryRun=true
POST /v1/admin/governance/cleanup?dryRun=false
```

- `report` 返回十类数据集的总行数、超过保留期行数、截止时间、最早/最新时间，以及审计动作分布、切换原因/状态分布、逐模型流量、额度 token/请求、归档会话消息与模型分布。
- `trends` 返回当前与上一等长周期逐日指标、8 项环比、容量预测嵌入和十类数据集保留建议，详见 [治理趋势与周期导出](governance-analytics.md)。
- `export` 按日期范围导出十类白名单数据集，支持 CSV/JSONL、最多 100000 行；`governance_snapshot` 仅导出元数据，不导出 `payload_json`；成功后写入 `governance.export` 管理审计。
- `cleanup` 的 `dryRun` 默认 `true`；只读预览不会删除数据。实际清理必须显式传 `dryRun=false`。
- 实际清理成功后写入 `governance.cleanup` 管理审计，详情为各数据集删除行数。
- `cleanup` 按 `batch-size` 分批执行，单次最多 `max-batches` 批；达到上限且仍有旧数据时状态为 `truncated`，下一周期继续。

## 3. 自动调度与多实例

`DataGovernanceScheduler` 按 `relay.governance.cleanup-interval-millis` 定时执行。多实例通过 `DistributedJobGuard` 任务租约 `data-governance-cleanup` 保证同一周期仅一个实例清理；其他实例跳过。手动实际清理遇到任务占用返回 `409`。

## 4. 安全边界

1. 清理只删除超过保留期且早于截断时间的行，不删除新写入数据。
2. 活跃 `sessions` 不在此服务清理范围；会话过期/归档由 `SessionRetentionScheduler` 负责，本服务只清理 `archived_sessions` 中超过归档保留期的冷数据。
3. 实际清理前应先备份，尤其是缩短保留期或首次启用新策略时。
4. 数据治理报表、趋势与导出接口只读取数据，不修改保留配置；保留策略变更通过配置文件/环境变量重启生效，导出成功仅追加 `governance.export` 管理审计。
5. 数据库事务/批处理行为兼容 SQLite 与 PostgreSQL；执行大批清理建议在低峰期并观察数据库锁与磁盘空间。
6. 额度与流量历史删除会缩短容量报告可查询窗口；容量报告最长支持 90 天，默认额度/流量保留期均覆盖该窗口。
7. 数据删除不可恢复，`dryRun` 输出应与业务归档/审计要求核对后再执行实际清理。
8. 导出的审计详情、事件详情和归档会话消息可能包含敏感业务信息，应仅由管理员下载并按组织数据安全要求保存和销毁。
9. `model_traffic_hourly` 默认保留 30 天，缩短会减少小时画像、token/成本预测与经验区间校准可用历史；小时统计按实例本地小时分桶，不跨时区转换。`traffic_hourly` 导出白名单包含 prompt/completion/total tokens、usage 样本、估算成本与延迟直方图桶列。
10. `governance_snapshot` 清理只删除数据库快照记录与载荷，不删除本地目录或 S3 中已归档文件，也不删除 `governance_archive_objects` 索引；归档索引、数据库快照清理和外部对象生命周期分别管理，避免误删仍由对象存储生命周期跟踪的归档。
