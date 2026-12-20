# systemd 定时任务模板

这些单元以 `/opt/openrouter-relay` 为部署目录、`relay-ops` 为专用运维用户、`/etc/openrouter-relay/ops.env` 为环境文件。部署到其他路径时需同步修改 `WorkingDirectory`、`ExecStart` 和示例环境文件。

## 1. 安装

```bash
sudo useradd --system --create-home --shell /usr/sbin/nologin relay-ops
sudo usermod -aG docker relay-ops
sudo mkdir -p /etc/openrouter-relay /var/backups/openrouter-relay /opt/openrouter-relay/backups/heal
sudo install -m 600 ops/systemd/openrouter-relay.env.example /etc/openrouter-relay/ops.env
sudo chown -R relay-ops:relay-ops /var/backups/openrouter-relay /opt/openrouter-relay/backups
```

编辑 `/etc/openrouter-relay/ops.env`：

1. 配置数据库连接、`BACKUP_DIR` 和 Webhook。
2. 将 `HEAL_ENABLE` 暂时保持为 `no`。
3. 人工执行一次 `RESTART_COMMAND`，确认 `relay-ops` 用户有权重启 Compose 服务后，再将 `HEAL_ENABLE` 改为 `yes`。

安装单元：

```bash
sudo cp ops/systemd/openrouter-relay-*.service ops/systemd/openrouter-relay-*.timer /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now \
  openrouter-relay-inspect.timer \
  openrouter-relay-self-heal.timer \
  openrouter-relay-backup.timer \
  openrouter-relay-backup-drill.timer
```

## 2. 手工验证

```bash
sudo systemctl start openrouter-relay-inspect.service
sudo systemctl start openrouter-relay-backup-drill.service
journalctl -u openrouter-relay-inspect.service -n 100 --no-pager
journalctl -u openrouter-relay-backup-drill.service -n 100 --no-pager
systemctl list-timers 'openrouter-relay-*'
```

所有任务通过 `run-with-alert.sh` 执行：退出码非 0 时调用 `notify.sh`；配置 `OPS_EVENT_URL` 与 `RELAY_ADMIN_API_KEY` 后还会调用 `report-event.sh` 上报运行结果，供生产阈值校准使用。未配置 `ALERT_WEBHOOK_URL` 时安全跳过通知；配置后发送包含 `text`/`content`/`message` 的 JSON，兼容常见 Webhook 接收端。

## 3. 自愈边界

- 自愈只处理基础健康检查连续失败，并在达到阈值、冷却时间和时间窗重启上限后执行配置的 `RESTART_COMMAND`。
- 默认 `HEAL_ENABLE=no`，避免未验证命令自动重启生产服务。
- 上游 429、队列饱和、切换率升高、入口限流等业务告警不会自动调大并发或修改模型权重；这些应遵循 [告警处置 Runbook](../operations/alert-runbook.md) 人工判断。
- 重复重启超过 `HEAL_MAX_RESTARTS` 后脚本退出 2 并触发告警，要求人工介入，避免重启风暴。
- 状态保存在 `HEAL_STATE_DIR/state.env`，文件锁防止定时任务重叠执行。

## 4. Windows 单机任务

Windows 可在任务计划程序中分别按日、按周调用 `backup-sqlite.ps1` 与 `drill-backup-sqlite.ps1`，并将任务历史记录和退出码接入主机监控。生产 Webhook 告警建议由监控代理或企业通知脚本统一处理。
