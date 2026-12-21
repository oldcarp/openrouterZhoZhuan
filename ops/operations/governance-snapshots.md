# 治理报表快照、可视化与归档

## 1. 能力概览

治理报表运维化在现有实时报表、趋势和导出接口之上提供：

- 定时或手动生成不可变治理快照，内容包含十类数据集总览（快照本身为第十类治理数据）、趋势报告和小时容量报告。
- 快照历史列表、详情、两份快照差异比较。
- 无外部依赖的内置 HTML/SVG 可视化报告。
- 原始 JSON 下载。
- 可插拔归档：本地目录或 S3 兼容对象存储；归档失败不丢弃数据库快照，可手动重试。
- 自动任务审计；归档失败或任务异常写入运维事件，供校准/告警链路使用。
- 本地/S3 归档对象索引：记录对象键、桶、SHA-256、大小、校验状态、恢复验证状态和生命周期到期时间。
- 定时归档校验与恢复解析：真实读回本地文件或用 SigV4 GET 读取 S3 对象，校验大小/校验和并解析治理快照结构。
- 生命周期策略联动：按归档前缀和保留天数生成 S3 lifecycle 规则预览，同时在索引中标记 `ACTIVE/EXPIRED/FOREVER`；应用不会自动删除 S3 对象。

## 2. 管理员接口

```text
GET  /v1/admin/governance/snapshots?limit=20
POST /v1/admin/governance/snapshots
GET  /v1/admin/governance/snapshots/{id}
GET  /v1/admin/governance/snapshots/diff?from={id}&to={id}
GET  /v1/admin/governance/snapshots/{id}/visualize
GET  /v1/admin/governance/snapshots/{id}/download
POST /v1/admin/governance/snapshots/{id}/archive

GET  /v1/admin/governance/archive-objects?target=&verificationStatus=&restoreStatus=&lifecycleState=&snapshotId=&limit=
GET  /v1/admin/governance/archive-objects/stats
GET  /v1/admin/governance/archive-objects/lifecycle-policy
GET  /v1/admin/governance/archive-objects/{id}
POST /v1/admin/governance/archive-objects/{id}/verify
POST /v1/admin/governance/archive-objects/{id}/restore-verify
POST /v1/admin/governance/archive-objects/verify-batch?limit=
```

说明：

- `POST` 立即生成 `MANUAL` 快照，返回 summary，不返回大载荷。
- 详情返回完整 JSON `payload`，包含 `generatedAt`、`governanceReport`、`trendReport`、`hourlyCapacity`。
- `diff` 对比数据集总行数/超期行数、保留天数/状态、总趋势 attempts/tokens 和小时 attempts 差异；同时返回两边窗口配置。
- `visualize` 返回 `text/html;charset=UTF-8`，使用内联 CSS/SVG，输出 CSP `default-src 'none'; style-src 'unsafe-inline'; img-src data:` 与 `X-Content-Type-Options: nosniff`。
- `download` 返回原始快照 JSON 文件。
- `archive` 对已存载荷重试当前配置的本地/S3 归档。
- 归档对象列表支持 `target`、`verificationStatus`、`restoreStatus`、`lifecycleState`、`snapshotId` 和 `limit` 过滤；`limit` 上限 100。
- `verify` 真实读回对象并比较大小和 SHA-256；`restore-verify` 在完整性校验后再验证载荷可作为治理快照 JSON 解析。
- `lifecycle-policy` 仅输出与当前归档前缀/保留天数一致的 S3 lifecycle 规则预览和对象数量，不包含任何 S3 凭据，也不会调用对象存储修改桶配置。
- 全部接口仅管理员可访问，普通用户返回 403；校验与批量校验写入管理审计。

## 3. 快照载荷

数据库表 `governance_report_snapshots` 保存：

- 快照 ID、生成时间、触发类型（`SCHEDULED`/`MANUAL`）。
- 趋势窗口天数、预测天数、小时历史天数、小时预测小时数。
- 数据集数量、总行数、超期行数摘要。
- 归档状态、目标、位置、错误。
- 载荷 SHA-256、字节大小、原始 JSON。
- 创建/更新时间。

归档对象索引表 `governance_archive_objects` 保存：

- 确定性的对象 ID（由 snapshot ID、target 和 location 计算 SHA-256）、snapshot ID、target、location、objectKey、bucket。
- 期望 SHA-256、字节大小、归档时间。
- `verificationStatus`：`UNVERIFIED` / `VERIFIED` / `MISSING` / `CORRUPTED` / `FAILED`，以及校验方法、最近校验时间、次数、错误。
- `restoreStatus`：`UNVERIFIED` / `VERIFIED` / `FAILED`，以及最近恢复验证时间与次数。
- `lifecyclePolicy`、`lifecycleRetentionDays`、`lifecycleExpiresAt`。

同一 snapshot/target/location 重试会复用索引行；校验和变化时重置校验/恢复状态。该索引与 `governance_report_snapshots` 相互独立，数据库快照清理不会删除外部对象，也不会删除仍在跟踪外部对象的索引行。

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

归档默认 `mode=local`，快照写入持久化数据目录 `data/governance-snapshots`；`mode=none` 仅供显式关闭归档的开发环境使用。生产使用本地卷时须至少手动执行一次 `verify` 与 `restore-verify`；切换 S3 前还须确认桶权限、生命周期和网络连通性。

## 6. 归档对象校验与生命周期

### 6.1 定时校验与恢复验证

`GovernanceArchiveVerificationScheduler` 默认每日执行，使用分布式任务租约 `governance-archive-verification` 保证多实例单实例执行。

- 优先选择从未校验的 `UNVERIFIED` 对象，再按 `lastVerifiedAt` 最旧对象补足批次。
- 本地对象：规范化路径后确认仍在 `local-directory` 内，再读取文件计算 SHA-256。
- S3 对象：使用 SigV4 GET 读取对象；404 标记 `MISSING`，非 2xx 标记 `FAILED`。
- 大小或 SHA-256 不一致标记 `CORRUPTED`；一致标记 `VERIFIED`。
- 开启 `restore-verification-enabled` 时，再解析 JSON 并确认包含 `governanceReport/trendReport/hourlyCapacity`，成功时 `restoreStatus=VERIFIED`。
- 每批写入 `governance.archive_objects.verify_batch` 审计；存在损坏/缺失/失败或恢复失败时写入 `governance_archive_verification_failed` 运维事件。
- 手动接口可立即执行单对象校验、恢复验证或按 limit 执行批次。

### 6.2 生命周期策略联动

- 归档时按 `lifecycle-retention-days` 计算 `lifecycleExpiresAt`：`0` 表示永久保留（`FOREVER`），未到期为 `ACTIVE`，到期后为 `EXPIRED`。
- `lifecycle-policy` 返回同一保留天数、S3 bucket/prefix 和 `s3-lifecycle-rule-id` 生成的规则预览。生产环境应由基础设施自动化把该规则应用到目标桶；本应用不自行修改桶生命周期。
- 本地对象同样在索引中标记到期状态，便于运维巡检；应用不会自动删除本地或 S3 对象。
- 数据库快照清理、归档索引和外部对象生命周期是三个独立层次：清理 `governance_snapshot` 只删数据库快照；索引继续跟踪外部对象及校验状态；外部对象删除由本地运维或 S3 lifecycle 独立执行。

## 7. 可视化

HTML 报告由 `GovernanceSnapshotVisualizer` 服务端生成，包含：

- 数据集数量、总行数、超期行数、小时尝试、峰值和容量风险摘要卡片。
- 数据集表及保留建议。
- 当前周期日流量 SVG 柱状图与周期环比表。
- 最近 48 小时流量 SVG 柱状图、时间段画像峰值和小时预测区间表。
- 流量模型 Top 10。
- 归档状态、位置、SHA-256 与载荷大小。

所有动态文本经过 HTML 转义；页面不含 JavaScript 或外部资源引用。

## 8. 配置

```properties
relay.governance.snapshot-retention-days=180
relay.governance.snapshot.enabled=true
relay.governance.snapshot.interval-millis=86400000
relay.governance.snapshot.initial-delay-millis=300000
relay.governance.snapshot.window-days=14
relay.governance.snapshot.horizon-days=7
relay.governance.snapshot.hourly-days=7
relay.governance.snapshot.hourly-horizon-hours=24
relay.governance.archive.mode=local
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
relay.governance.archive.lifecycle-retention-days=365
relay.governance.archive.s3-lifecycle-rule-id=openrouter-relay-archive-lifecycle
relay.governance.archive.verification-enabled=true
relay.governance.archive.verification-interval-millis=86400000
relay.governance.archive.verification-initial-delay-millis=300000
relay.governance.archive.verification-batch-size=20
relay.governance.archive.restore-verification-enabled=true
```

## 9. 边界与运维要求

- 快照包含聚合数据但仍可能包含模型 ID、流量结构和内部运维信息；数据库、本地归档与对象存储都应按内部数据保护。
- 数据治理清理只删除数据库中的过期快照元数据与载荷，不会删除本地或 S3 中已归档文件，也不会删除归档对象索引；外部对象生命周期需单独配置。
- 修改 `local-directory` 后，旧路径不在当前配置目录内会被校验拒绝并标记 `FAILED`；升级前应先确认目录不变或保留原路径。
- 生命周期策略接口只生成预览，不调用 S3 PutBucketLifecycleConfiguration；需要由 IaC/云控制台按同一 prefix 和 retention days 应用并审计。
- 归档失败不会回滚已创建的快照；可修复目标后调用 `archive` 重试，或下载 JSON 人工归档。
- S3 归档为单次 PUT，不支持分片上传；超大快照或慢网络需调高 `timeout-millis`。
- 归档默认写入本地持久化目录；生产 PostgreSQL profile 禁止 `mode=none`。启用 S3 时必须通过 Secret Manager/环境变量提供凭据，不写入配置文件或镜像。
- 手动快照与定时任务使用独立唯一 ID，不抢同一租约；定时任务只在多实例间互斥。
- 快照差异反映两次生成时的聚合值和窗口配置，不用作严格时间序列回归或审计凭证。