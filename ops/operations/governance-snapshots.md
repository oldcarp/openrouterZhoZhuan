# 治理报表快照、可视化与归档

## 1. 能力概览

治理报表运维化在现有实时报表、趋势和导出接口之上提供：

- 定时或手动生成不可变治理快照，内容包含十类数据集总览（快照本身为第十类治理数据）、趋势报告和小时容量报告。
- 快照历史列表、详情、两份快照差异比较。
- 无外部依赖的内置 HTML/SVG 可视化报告。
- 原始 JSON 下载。
- 可插拔归档：本地目录或 S3 兼容对象存储；归档失败不丢弃数据库快照，可手动重试。
- 自动任务审计；归档失败或任务异常写入运维事件，供校准/告警链路使用。

## 2. 管理员接口

```text
GET  /v1/admin/governance/snapshots?limit=20
POST /v1/admin/governance/snapshots
GET  /v1/admin/governance/snapshots/{id}
GET  /v1/admin/governance/snapshots/diff?from={id}&to={id}
GET  /v1/admin/governance/snapshots/{id}/visualize
GET  /v1/admin/governance/snapshots/{id}/download
POST /v1/admin/governance/snapshots/{id}/archive
```

说明：

- `POST` 立即生成 `MANUAL` 快照，返回 summary，不返回大载荷。
- 详情返回完整 JSON `payload`，包含 `generatedAt`、`governanceReport`、`trendReport`、`hourlyCapacity`。
- `diff` 对比数据集总行数/超期行数、保留天数/状态、总趋势 attempts/tokens 和小时 attempts 差异；同时返回两边窗口配置。
- `visualize` 返回 `text/html;charset=UTF-8`，使用内联 CSS/SVG，输出 CSP `default-src 'none'; style-src 'unsafe-inline'; img-src data:` 与 `X-Content-Type-Options: nosniff`。
- `download` 返回原始快照 JSON 文件。
- `archive` 对已存载荷重试当前配置的本地/S3 归档。
- 全部接口仅管理员可访问，普通用户返回 403。

## 3. 快照载荷

数据库表 `governance_report_snapshots` 保存：

- 快照 ID、生成时间、触发类型（`SCHEDULED`/`MANUAL`）。
- 趋势窗口天数、预测天数、小时历史天数、小时预测小时数。
- 数据集数量、总行数、超期行数摘要。
- 归档状态、目标、位置、错误。
- 载荷 SHA-256、字节大小、原始 JSON。
- 创建/更新时间。

载荷结构：

```text
GovernanceSnapshotPayload
  generatedAt
  governanceReport   # 十类数据集、审计/切换/流量/额度/归档聚合
  trendReport        # 当前/上一周期、8 项环比、容量预测、保留建议
  hourlyCapacity     # 连续小时序列、24 小时画像、峰值、置信区间预测
```

快照只保存聚合结果，不包含原始请求明细、API Key 或 Secret。`governance_report_snapshots` 自身作为第十类数据治理对象，默认保留 180 天；CSV/JSONL 导出白名单不包含大字段 `payload_json`。

## 4. 定时任务

`GovernanceSnapshotScheduler` 默认按 `relay.governance.snapshot.interval-millis=86400000` 执行，初始延迟 5 分钟。

- `enabled=false` 时跳过。
- 多实例通过 `DistributedJobGuard` 的任务租约 `governance-report-snapshot` 保证同一周期仅一个实例生成。
- 创建成功后写 `governance.snapshot.auto_create` 管理审计。
- 归档状态为 `FAILED` 时写入 `governance_snapshot_archive_failed` 的 `degraded` 运维事件；任务异常写入 `failed` 事件。
- 定时任务失败不会影响实时聊天或清理任务。

## 5. 归档模式

### 本地目录

```properties
relay.governance.archive.mode=local
relay.governance.archive.local-directory=data/governance-snapshots
```

文件名格式：`governance-snapshot-yyyyMMdd-HHmmss-<id>.json`（时间按 UTC 格式化）。写入前规范化目录并校验目标路径仍在配置目录内；状态为 `ARCHIVED/LOCAL`，位置为绝对路径。

### S3 兼容对象存储

```properties
relay.governance.archive.mode=s3
relay.governance.archive.s3-endpoint=https://s3.example.com
relay.governance.archive.s3-region=us-east-1
relay.governance.archive.s3-bucket=governance-archive
relay.governance.archive.s3-prefix=governance/snapshots
relay.governance.archive.s3-path-style=true
relay.governance.archive.s3-access-key=${GOVERNANCE_S3_ACCESS_KEY:}
relay.governance.archive.s3-secret-key=${GOVERNANCE_S3_SECRET_KEY:}
relay.governance.archive.s3-session-token=${GOVERNANCE_S3_SESSION_TOKEN:}
relay.governance.archive.timeout-millis=10000
```

实现使用 OkHttp PUT + AWS Signature Version 4，支持：

- 路径风格 `endpoint/bucket/key` 与虚拟主机风格 `bucket.endpoint/key`。
- 可配置 region、prefix、超时与可选临时会话令牌。
- `x-amz-content-sha256`、`x-amz-date`、`Host`、`Content-Type` 参与签名。
- 成功后状态为 `ARCHIVED/S3`，位置为 `s3://bucket/key`。
- 凭据缺失、认证失败、网络错误或非 2xx 响应时状态为 `FAILED`，错误最多保存 512 字符；凭据不写入快照、审计或日志。

归档默认 `mode=none`，此时快照仍完整落库，状态为 `DISABLED/NONE`。生产启用前应确认目标桶权限、生命周期和网络连通性。

## 6. 可视化

HTML 报告由 `GovernanceSnapshotVisualizer` 服务端生成，包含：

- 数据集数量、总行数、超期行数、小时尝试、峰值和容量风险摘要卡片。
- 数据集表及保留建议。
- 当前周期日流量 SVG 柱状图与周期环比表。
- 最近 48 小时流量 SVG 柱状图、时间段画像峰值和小时预测区间表。
- 流量模型 Top 10。
- 归档状态、位置、SHA-256 与载荷大小。

所有动态文本经过 HTML 转义；页面不含 JavaScript 或外部资源引用。

## 7. 配置

```properties
relay.governance.snapshot-retention-days=180
relay.governance.snapshot.enabled=true
relay.governance.snapshot.interval-millis=86400000
relay.governance.snapshot.initial-delay-millis=300000
relay.governance.snapshot.window-days=14
relay.governance.snapshot.horizon-days=7
relay.governance.snapshot.hourly-days=7
relay.governance.snapshot.hourly-horizon-hours=24
relay.governance.archive.mode=none
relay.governance.archive.local-directory=data/governance-snapshots
relay.governance.archive.s3-endpoint=
relay.governance.archive.s3-region=us-east-1
relay.governance.archive.s3-bucket=
relay.governance.archive.s3-prefix=governance/snapshots
relay.governance.archive.s3-access-key=${GOVERNANCE_S3_ACCESS_KEY:}
relay.governance.archive.s3-secret-key=${GOVERNANCE_S3_SECRET_KEY:}
relay.governance.archive.s3-session-token=${GOVERNANCE_S3_SESSION_TOKEN:}
relay.governance.archive.s3-path-style=true
relay.governance.archive.timeout-millis=10000
```

## 8. 边界与运维要求

- 快照包含聚合数据但仍可能包含模型 ID、流量结构和内部运维信息；数据库、本地归档与对象存储都应按内部数据保护。
- 数据治理清理只删除数据库中的过期快照元数据与载荷，不会删除本地或 S3 中已归档文件；外部对象生命周期需单独配置。
- 归档失败不会回滚已创建的快照；可修复目标后调用 `archive` 重试，或下载 JSON 人工归档。
- S3 归档为单次 PUT，不支持分片上传；超大快照或慢网络需调高 `timeout-millis`。
- 归档默认关闭（`mode=none`）；启用 S3 时必须通过 Secret Manager/环境变量提供凭据，不写入配置文件或镜像。
- 手动快照与定时任务使用独立唯一 ID，不抢同一租约；定时任务只在多实例间互斥。
- 快照差异反映两次生成时的聚合值和窗口配置，不用作严格时间序列回归或审计凭证。