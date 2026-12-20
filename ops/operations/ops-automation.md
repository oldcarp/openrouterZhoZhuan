# 运维自动化与自愈

## 1. 自动化资产

| 资产 | 作用 |
|---|---|
| `ops/scripts/inspect-production.sh` | 检查健康、版本、Prometheus 基础指标、应用内告警、可选磁盘与 Compose |
| `ops/scripts/self-heal.sh` | 连续健康失败阈值、冷却、重启上限与状态锁保护的安全自愈 |
| `ops/scripts/notify.sh` | 通用 Webhook 通知，兼容 `text`/`content`/`message` 字段 |
| `ops/scripts/report-event.sh` | 将巡检/自愈/备份/演练结果上报到管理员运维事件接口 |
| `ops/scripts/run-with-alert.sh` | 包装任意运维命令，退出码非 0 时发送失败通知并保留原退出码 |
| `ops/systemd/` | 巡检、自愈、PostgreSQL 备份和恢复演练的 service/timer 模板 |
| `ops/tests/ops-automation-sim.sh` | 巡检、自愈状态机、通知与失败退出码端到端模拟 |
| `.github/workflows/backup-drill.yml` | 定时备份演练失败时按 Secret 配置发送 Webhook 通知 |

## 2. 生产巡检

```bash
export APP_BASE_URL=http://127.0.0.1:8080
export EXPECTED_VERSION=1.2.3
export RELAY_ADMIN_API_KEY=<admin-api-key>
export DISK_PATH=/var/backups/openrouter-relay
bash ops/scripts/inspect-production.sh
```

检查项：

- `/healthz` 与 `/actuator/health` 返回 `UP`。
- `/actuator/info` 可访问；设置 `EXPECTED_VERSION` 时额外校验运行版本。
- `/actuator/prometheus` 包含 `relay_upstream_queue_active` 与 `relay_alert_active`，且没有激活的应用内告警指标。
- 设置 `RELAY_ADMIN_API_KEY` 时校验 `GET /v1/admin/alerts` 无 `active=true`。
- 设置 `DISK_PATH` 时检查磁盘使用率；默认 85% 降级、90% 失败。
- `INSPECT_COMPOSE=1` 时检查目标 Compose 服务处于 running。

退出码：

| 退出码 | 状态 | 含义 |
|---|---|---|
| `0` | `healthy` | 所有检查通过 |
| `1` | `degraded` | 无失败项，但有磁盘等警告 |
| `2` | `failed` | 健康、版本、告警或关键依赖失败 |

输出为 `check.<name>=ok|warning|failed` 与 `inspection_status`、`checks_passed/warned/failed`，适合 journald、日志采集与告警包装。

## 3. 安全自愈

`self-heal.sh` 只在基础健康检查连续失败时执行配置的重启命令，不自动调整上游并发、限流阈值、模型优先级或冷却策略。

```bash
export APP_BASE_URL=http://127.0.0.1:8080
export HEAL_ENABLE=yes
export RESTART_COMMAND='/usr/bin/docker compose --env-file /opt/openrouter-relay/ops/docker/.env -f /opt/openrouter-relay/ops/docker/docker-compose.yml restart relay'
export HEAL_FAILURE_THRESHOLD=2
export HEAL_COOLDOWN_SECONDS=300
export HEAL_MAX_RESTARTS=3
export HEAL_WINDOW_SECONDS=3600
bash ops/scripts/self-heal.sh
```

状态机：

1. 健康时输出 `noop`；此前有连续失败则输出 `recovered` 并清零连续失败计数。
2. 失败次数低于阈值输出 `wait`，不重启。
3. `HEAL_ENABLE` 非 `yes` 时输出 `disabled` 并退出 2，避免未验证配置误操作。
4. 冷却期输出 `cooldown`；时间窗重启次数达到上限输出 `escalate` 并退出 2。
5. 执行 `RESTART_COMMAND`，等待健康恢复：成功输出 `recovered`；仍不健康输出 `still_unhealthy` 并退出 2，触发通知。

状态保存在 `HEAL_STATE_DIR/state.env`，锁目录防止任务重叠。若进程被强制终止留下 `lock`，需确认无运行中的自愈进程后人工移除。建议默认保持 `HEAL_ENABLE=no`，人工验证 `RESTART_COMMAND` 可用并确认告警通知链路后再启用。

## 4. 通知与失败告警

所有脚本使用通用 Webhook：

```bash
export ALERT_WEBHOOK_URL='https://hooks.example.test/relay'
export ALERT_WEBHOOK_TOKEN='optional-bearer-token'
bash ops/scripts/notify.sh backup-drill failed 'PostgreSQL restore comparison failed'
```

- 未设置 `ALERT_WEBHOOK_URL` 时安全跳过并输出 `notification_skipped`。
- `NOTIFY_DRY_RUN=1` 只打印 JSON，不发送网络请求，可用于验证格式。
- JSON 同时包含 `text`、`content`、`message`，便于 Slack/Discord 或企业自动化接收。
- 通知内容不包含数据库密码、API Key 或 Webhook Token。

包装命令：

```bash
bash ops/scripts/run-with-alert.sh postgres-backup -- bash ops/scripts/backup-postgres.sh
```

被包装命令失败时发送通知并保留原退出码。systemd 单元全部通过该包装器执行；GitHub Actions 备份演练失败时读取 `OPS_ALERT_WEBHOOK_URL` 与 `OPS_ALERT_WEBHOOK_TOKEN` Secrets 调用同一通知脚本。

## 5. systemd 定时任务

模板与安装步骤见 `ops/systemd/README.md`。四个定时任务默认周期：

- 生产巡检：每 5 分钟
- 安全自愈检查：每 1 分钟
- PostgreSQL 备份：每日 03:15
- PostgreSQL 恢复演练：每周日 04:30

## 6. 自动验证

```bash
bash ops/tests/ops-automation-sim.sh
```

测试覆盖：健康巡检、管理员告警失败、连续失败阈值、自愈恢复、冷却、重启上限、禁用保护、通知 JSON 转义和失败退出码透传。CI 每次提交都会运行该模拟。

## 7. 边界

- 自愈是“故障实例重启”而非业务参数自动调优；上游 429、队列饱和、入口限流、切换率等告警必须按 [告警处置 Runbook](alert-runbook.md) 处理。
- systemd 模板以 `/opt/openrouter-relay` 和 `relay-ops` 为默认假设，部署路径不同时需调整。
- 本地无法验证 systemd 实际调度，需在目标 Linux 主机执行 `systemctl daemon-reload`、手工启动并观察 journal；模板本身已做配置结构校验。
- Webhook 可用性依赖外部接收端；未配置或接收端故障不会掩盖被包装命令的原始退出码。
