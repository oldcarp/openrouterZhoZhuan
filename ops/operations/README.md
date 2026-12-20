# 运维文档总览

- [部署与滚动升级](deployment.md)
- [发布自动化与回滚](release-automation.md)
- [运维自动化与自愈](ops-automation.md)
- [长周期数据治理](data-governance.md)
- [治理趋势与周期导出](governance-analytics.md)
- [治理快照、可视化与归档](governance-snapshots.md)
- [生产阈值校准](threshold-calibration.md)
- [自动校准实验框架](calibration-experiments.md)
- [容量预测与细粒度流量](capacity-forecasting.md)
- [容量规划](capacity-planning.md)
- [告警处置 Runbook](alert-runbook.md)
- [监控与 Dashboard](../monitoring/README.md)
- [Docker 与 Compose](../docker/docker-compose.yml)
- [PostgreSQL 备份/恢复脚本](../scripts/backup-postgres.sh)
- [SQLite 备份脚本](../scripts/backup-sqlite.ps1)
- [PostgreSQL 备份演练](../scripts/drill-backup-postgres.sh)
- [SQLite 备份演练](../scripts/drill-backup-sqlite.ps1)
- [发布脚本模拟测试](../tests/release-scripts-sim.sh)
- [运维自动化模拟测试](../tests/ops-automation-sim.sh)
- [systemd 定时任务模板](../systemd/README.md)

生产部署前至少确认：

1. `OPENROUTER_API_KEY` 通过 Secret Manager 或运行时环境注入，不写入镜像和 Git。
2. 多实例连接同一 PostgreSQL，并先由单实例完成首次建表。
3. 已配置 `/healthz`、`/actuator/prometheus` 和 Prometheus 告警规则。
4. 已验证 PostgreSQL 定时备份、校验与恢复演练。
5. 反向代理启用 TLS，管理接口和 Actuator 仅对可信网络开放。

6. GitHub release / production Environment 已配置审批与部署 Secrets，目标主机已登录 GHCR 并可直接执行发布/回滚脚本。
7. 已启用 Backup Drill 定时工作流，并在生产主机配置独立的备份演练定时任务与失败告警。
8. 已按目标主机路径调整 systemd 模板并启用巡检/自愈/备份/演练 timer，已验证自愈重启命令和 Webhook 通知。
9. 已核定管理审计、切换审计、日/维度/小时流量、额度、运维事件、运行指标、归档会话与治理快照十类数据保留策略，先执行 dry-run 并完成备份后再启用实际清理；已按采样窗口设置小时流量与快照保留期。
10. 已配置 OPS_EVENT_URL/RELAY_ADMIN_API_KEY 采集巡检、自愈、备份与演练事件，并定期查看 GET /v1/admin/calibration/report 后再人工应用阈值建议。
11. 已限制治理趋势与导出接口仅管理员访问，并规定含审计详情或会话消息的导出文件保存、传输与清理周期；大批量导出按日期分段。
12. 已确认校准实验比例上限、最长时间、守卫阈值和评估周期；告警期间禁止启动/采纳，实验前备份调度规则，并验证自动回滚与人工采纳流程。
13. 已配置治理快照周期、保留期与归档模式；启用 S3 时凭据由 Secret Manager/环境变量注入，外部对象生命周期与数据库快照清理策略已分别确认。
