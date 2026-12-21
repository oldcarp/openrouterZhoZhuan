# 发布自动化与回滚

## 1. 自动化资产

| 资产 | 作用 |
|---|---|
| `.github/workflows/ci.yml` | 运行 278 项 Maven 测试、发布/回滚与运维自动化脚本模拟、无推送镜像构建和 PostgreSQL/SQLite 备份演练 |
| `.github/workflows/release.yml` | 标签发布：测试、版本化 JAR、多架构镜像、OCI 标签、SBOM/Provenance、GitHub Release |
| `.github/workflows/deploy.yml` | 人工审批部署：校验版本与提交标签，远端执行发布并在失败时自动回退 |
| `.github/workflows/rollback.yml` | 人工审批回滚：回退到 `previous.env` 或指定版本/摘要 |
| `.github/workflows/backup-drill.yml` | 每周自动执行 PostgreSQL 与 SQLite 备份恢复演练 |
| `ops/scripts/deploy-release.sh` | 镜像拉取、标签校验、可选预发布备份、启动、健康/版本/指标验证、失败自动回退 |
| `ops/scripts/rollback-release.sh` | 回退到上一版本或指定镜像，成功后原子更新发布状态 |
| `ops/scripts/drill-backup-postgres.sh` | 真实 dump、临时库恢复、表结构/逐表行数比对、临时库清理 |
| `ops/scripts/drill-backup-sqlite.ps1` | 隔离目录执行 SQLite 备份、恢复、校验和/完整性与快照比对 |

## 2. 版本与镜像标签

- 项目使用 Maven CI-friendly `revision`，当前基线为 `1.0.0`；标签 `vX.Y.Z` 发布时注入 `-Drevision=X.Y.Z`。发布、部署与回滚脚本会拒绝 `SNAPSHOT` 版本。
- JAR 文件名、Spring Boot `build-info`、`/actuator/info`、镜像 OCI 标签均使用同一版本。
- 推送 `vX.Y.Z` 标签后，发布工作流写入：
  - `ghcr.io/<owner>/openrouter-relay:X.Y.Z`
  - `ghcr.io/<owner>/openrouter-relay:X.Y`
  - `ghcr.io/<owner>/openrouter-relay:X`
  - `ghcr.io/<owner>/openrouter-relay:sha-<commit>`
- 镜像标签包含 `org.opencontainers.image.version`、`revision`、`created`、`source`。发布同时生成 SBOM、构建来源证明、镜像摘要和 JAR `SHA256SUMS`。
- 生产部署可使用不可变摘要：`ghcr.io/<owner>/openrouter-relay:1.2.3@sha256:...`。

## 3. GitHub 审批与环境

在仓库 Settings → Environments 创建：

- `release`：发布镜像与 GitHub Release 前的人工审批（可选但推荐）。
- `production`：部署与回滚前的人工审批，建议配置 Required reviewers 并限制分支为 `master`。

部署/回滚工作流输入 `reason` 作为变更或事故审批引用，并写入 GitHub Step Summary。工作流本身不会把审批原因当作安全凭证。

## 4. 部署主机准备

目标主机需要：

1. Docker Engine 与 Docker Compose v2。
2. 可执行 `git fetch` 的目标仓库克隆，路径配置为 `DEPLOY_PATH`。
3. SSH 用户对仓库目录、`backups/releases` 与 Docker 有权限。
4. `curl` 用于校验 `/healthz`、`/actuator/health`、`/actuator/info`、`/actuator/prometheus`。
5. 已准备好的 `ops/docker/.env`，其中数据库、上游 Key 和端口配置不在 Git 中。
6. 若 GHCR 镜像为私有，目标主机需提前执行 `docker login ghcr.io`；目标主机应能拉取工作流发布的镜像。
7. 首次使用全新 PostgreSQL 时，先完成首个实例建表后再启用自动发布。

GitHub 仓库 Secrets：

| Secret | 必填 | 说明 |
|---|---|---|
| `DEPLOY_HOST` | 是 | 部署主机地址 |
| `DEPLOY_USER` | 是 | SSH 用户 |
| `DEPLOY_PATH` | 是 | 目标主机仓库绝对路径 |
| `DEPLOY_SSH_KEY` | 是 | 部署私钥 |
| `DEPLOY_KNOWN_HOSTS` | 是 | 预校验的 SSH known_hosts |
| `DEPLOY_PORT` | 否 | SSH 端口，默认 22 |
| `DEPLOY_PRE_BACKUP_COMMAND` | 否 | 发布前在目标主机执行的备份命令 |

`DEPLOY_PRE_BACKUP_COMMAND` 示例（数据库凭据由主机环境提供，不要把密码写入命令）：

```bash
PGDATABASE=openrouter_relay PGUSER=openrouter bash ops/scripts/backup-postgres.sh
```

该命令失败时发布会中止，不切换镜像。生产环境建议同时结合 `drill-backup-postgres.sh` 验证备份可恢复。

## 5. 发布流程

1. 在 `master` 完成测试并创建语义化标签：

```bash
git tag v1.2.3
git push origin v1.2.3
```

2. `Release` 工作流执行：
   - 校验标签格式；
   - 以 `revision=1.2.3` 运行全量测试与打包；
   - 生成 JAR 校验和、构建多架构镜像并推送 GHCR；
   - 输出镜像摘要和 SBOM/Provenance；
   - 创建 GitHub Release。
3. 进入 Actions → Deploy Release，填写版本、可选摘要与审批原因，触发 `production` 环境审批。
4. 远端脚本执行：
   - `git fetch` 并检出工作流提交以取得发布脚本；
   - 按 `v<version>` 标签推导期望提交；
   - 校验镜像 `version` 与 `revision` OCI 标签；
   - 执行可选预发布备份；
   - `docker compose pull` 与 `docker compose up -d --no-build relay`；
   - 验证 `/healthz`、`/actuator/health`、`/actuator/info` 版本、`/actuator/prometheus`；
   - 成功后原子写入 `backups/releases/current.env`，旧版本写入 `previous.env`。
5. 若启动或验证失败，脚本自动恢复上一版本并再次验证；恢复失败会以非零状态退出并保留失败记录。

本地直接执行发布：

```bash
export RELAY_IMAGE=ghcr.io/example/openrouter-relay:1.2.3
export EXPECTED_VERSION=1.2.3
export EXPECTED_REVISION=<release-commit-sha>
bash ops/scripts/deploy-release.sh
```

未设置 `EXPECTED_REVISION` 时仍校验运行版本/健康/指标，但生产流水线会强制校验镜像标签与发布标签提交一致。

## 6. 回滚流程

- 自动回滚：发布失败时，`deploy-release.sh` 使用 `previous.env` 的镜像恢复。
- 手动回滚到上一成功版本：Actions → Rollback Release，`target_version` 留空，填写原因并完成 `production` 审批。
- 回滚到指定版本：填写 `target_version` 与可选 `target_digest`；工作流会按 `v<target_version>` 推导并校验提交标签。
- 本地回滚：

```bash
# 回到 previous.env
ROLLBACK_CONFIRM=yes bash ops/scripts/rollback-release.sh

# 指定镜像
ROLLBACK_CONFIRM=yes bash ops/scripts/rollback-release.sh \
  --image ghcr.io/example/openrouter-relay:1.2.2@sha256:...
```

发布状态仅保存镜像引用、版本、revision 与时间，不保存数据库密码或上游 Key。状态文件与历史日志位于 `backups/releases/`（已被 `.gitignore` 忽略）。

## 7. 自动备份演练

### PostgreSQL

`drill-backup-postgres.sh` 使用现有 `backup-postgres.sh` 和 `restore-postgres.sh`，创建独立临时数据库，恢复后比对表列表和逐表行数，最后删除临时库。

```bash
export PGHOST=db-host PGPORT=5432 PGDATABASE=openrouter_relay PGUSER=openrouter PGPASSWORD='***'
bash ops/scripts/drill-backup-postgres.sh
```

- 需要 `pg_dump`、`pg_restore`、`psql`、`createdb`、`dropdb` 和创建数据库权限。
- 业务写入期间源库行数可能变化；正式周期演练建议在低峰/写暂停窗口执行，或设置 `DRILL_CHECK_ROW_COUNTS=0` 仅校验恢复结构。
- 空库默认视为失败；确需空库演练时设置 `DRILL_ALLOW_EMPTY_DB=1`。

### SQLite

```powershell
.\ops\scripts\drill-backup-sqlite.ps1
```

脚本在系统临时目录创建工作副本，调用现有备份/恢复脚本，校验备份与恢复文件哈希；存在 `sqlite3` 时执行 `PRAGMA integrity_check`，并比对模型快照。默认不保留临时文件；调试时可加 `-KeepArtifacts`。

### 自动调度

- GitHub Actions `Backup Drill` 每周日 03:00 UTC 自动执行 PostgreSQL 与 SQLite 演练，也可手动触发。 演练失败时工作流读取仓库 Secrets OPS_ALERT_WEBHOOK_URL / OPS_ALERT_WEBHOOK_TOKEN，通过 ops/scripts/notify.sh 发送失败通知；未配置时安全跳过。
- 生产服务器可使用 cron/systemd timer 调用 `drill-backup-postgres.sh`；失败应接入告警。示例：

```cron
0 3 * * 0 /opt/openrouter-relay/ops/scripts/drill-backup-postgres.sh >> /var/log/openrouter-relay-backup-drill.log 2>&1
```

## 8. 本地验证与限制

已提供：

```bash
bash ops/tests/release-scripts-sim.sh
```

脚本使用伪 `docker`/`curl` 验证首次发布、升级、升级失败自动回退、回退到上一版本、显式回滚和未确认回滚拒绝。CI 会在每次提交运行该模拟，并执行真实 PostgreSQL/SQLite 备份恢复演练。

限制：

- 发布脚本管理单主机 Docker Compose；多实例集群仍需外部编排器逐个节点滚动，或逐台执行脚本。
- GitHub Actions 实际推送 GHCR 和远端 SSH 部署需要仓库 Secrets、Environment 审批与目标主机，本地无 Docker daemon 时只能验证 Compose 配置和脚本模拟。
- 数据库不兼容变更不能只依赖应用回滚；必须结合发布前备份与显式数据库恢复演练。
