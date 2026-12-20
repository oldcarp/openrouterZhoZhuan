# 运维文档总览

- [部署与滚动升级](deployment.md)
- [容量规划](capacity-planning.md)
- [告警处置 Runbook](alert-runbook.md)
- [监控与 Dashboard](../monitoring/README.md)
- [Docker 与 Compose](../docker/docker-compose.yml)
- [PostgreSQL 备份/恢复脚本](../scripts/backup-postgres.sh)
- [SQLite 备份脚本](../scripts/backup-sqlite.ps1)

生产部署前至少确认：

1. `OPENROUTER_API_KEY` 通过 Secret Manager 或运行时环境注入，不写入镜像和 Git。
2. 多实例连接同一 PostgreSQL，并先由单实例完成首次建表。
3. 已配置 `/healthz`、`/actuator/prometheus` 和 Prometheus 告警规则。
4. 已验证 PostgreSQL 定时备份、校验与恢复演练。
5. 反向代理启用 TLS，管理接口和 Actuator 仅对可信网络开放。