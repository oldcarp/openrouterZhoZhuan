# 运维文档总览

- [生产上线检查清单](production-readiness.md)
- [部署与滚动升级](deployment.md)
- [WorkBuddy 云应用重写方案](../../WORKBUDDY_REWRITE_PLAN.md)
- [发布自动化与回滚](release-automation.md)
- [运维自动化与自愈](ops-automation.md)
- [长周期数据治理](data-governance.md)
- [治理趋势与周期导出](governance-analytics.md)
- [治理快照、可视化与归档](governance-snapshots.md)
- [主流客户端连接与首次运行向导](client-compatibility.md)
- [生产阈值校准](threshold-calibration.md)
- [自动校准实验框架](calibration-experiments.md)
- [容量预测与细粒度流量](capacity-forecasting.md)
- [容量规划](capacity-planning.md)
- [告警处置 Runbook](alert-runbook.md)
- [监控与 Dashboard](../monitoring/README.md)
- [监控 Compose 栈](../monitoring/docker-compose.yml)
- [Docker 与 Compose](../docker/docker-compose.yml)
- [TLS 反向代理配置](../docker/nginx.conf)
- [目标环境真实冒烟](../scripts/smoke-production.ps1)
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
14. 已确认校准实验定时计划的最大提前量、按次停止条件与守卫覆盖值；Prometheus 已抓取 `relay_calibration_experiment_*` 指标并为高基数 `experiment` 标签设置保留策略，复盘页仅对管理员开放。
15. 已确认小时 token/成本依赖上游 usage、成本为记录时模型价格估算、延迟分位为直方图近似；已为新小时列完成数据库备份与升级验证，并按 `hourly-forecast-calibration-min-samples` / `hourly-forecast-max-z` 评估区间校准可信度。
16. 已配置归档索引验证周期/批次与恢复解析开关，至少执行一次本地或 S3 `verify` 和 `restore-verify`；已将 `lifecycle-policy` 的 prefix/保留天数应用到对象存储生命周期，并确认数据库快照清理、索引和外部对象删除互不混淆。
17. 已按目标使用方式确认首次向导/用户目录配置路径、协议入口和本地兼容令牌；生产反向代理场景已决定是否关闭 Ollama 回环匿名，并验证 OpenAI/Anthropic/Gemini/Ollama/Azure 客户端能完成一次真实请求。
