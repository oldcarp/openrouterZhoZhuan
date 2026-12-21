# 部署与滚动升级

## 0. 平台兼容性

本项目是 Spring Boot / JVM 应用，目标平台必须提供 JVM 或容器运行时。WorkBuddy 云应用当前只支持 Node.js、Python、Go 和静态站点，不提供 JVM/Maven/Gradle，因此不能直接发布本仓库。推荐使用云主机 + Docker Compose，或选择支持 Docker/JVM 的容器 PaaS；如必须部署到 WorkBuddy，则需要把完整服务重写为受支持语言，而不是调整构建配置。

## 1. 运行模式

| 模式 | 存储 | 适用场景 |
|---|---|---|
| 单实例 SQLite | `data/relay.db` | 本地开发、单机小流量 |
| 多实例 PostgreSQL | 共享 PostgreSQL | 生产、高可用、滚动升级 |

多实例共享会话、额度、策略、冷却、审计、限流事件和协调租约；不要将多个实例分别连接到本地 SQLite 文件。

## 2. Docker Compose 快速启动

```powershell
cd ops/docker
Copy-Item .env.example .env
# 必须修改 .env：真实 OPENROUTER_API_KEY、RELAY_ADMIN_USERNAME、强 POSTGRES_PASSWORD
docker compose up -d --build
docker compose ps
Invoke-RestMethod http://127.0.0.1:8080/healthz
docker compose logs -f relay
```

Compose 启动内容：

- `postgres:16-alpine`：持久化卷 `postgres-data`，带 `pg_isready` 健康检查，不发布数据库端口。
- `openrouter-relay`：由 [Dockerfile](../docker/Dockerfile) 多阶段构建，JDK 21 运行，非 root 用户；宿主端口只绑定 `127.0.0.1`，管理接口需通过 SSH 隧道访问。
- Relay 容器挂载 `relay-data:/app/data`，用于模型快照与治理归档；生产数据库仍位于 PostgreSQL。
- 生产 `postgres` profile 启动时会校验真实 Key、管理员、数据库密码、归档模式和匿名回环设置，缺失或仍为占位符会直接失败。

### 2.1 公网 TLS 与反向代理

将完整证书链和私钥放到 `ops/docker/certs/tls.crt`、`ops/docker/certs/tls.key`（或通过 `RELAY_TLS_CERT_PATH` / `RELAY_TLS_KEY_PATH` 指定），然后启动 `proxy` profile：

```powershell
docker compose --profile proxy up -d --build
docker compose ps
```

反向代理行为：

- `80` 仅保留健康检查并重定向到 HTTPS，`443` 终止 TLS。
- 公网只转发 `/v1/**`（排除 `/v1/admin/**`）、`/healthz` 和 `/actuator/prometheus`，其余返回 404。
- Nginx 使用 `$remote_addr` 覆盖 `X-Forwarded-For`，客户端提交的伪造转发头不会进入应用；后端 `server.forward-headers-strategy=native` 仅信任可信代理地址。
- 管理接口仅可通过宿主机回环端口访问，例如 `ssh -L 8080:127.0.0.1:8080 <host>` 后访问 `http://127.0.0.1:8080/v1/admin/**`。
- 如果云负载均衡器已终止 TLS，可不启用内置 proxy profile，但必须把源站防火墙限制到负载均衡器，并确保负载均衡器覆盖来源转发头。

停止服务：

```powershell
docker compose down
```

停止并删除数据卷前必须确认已备份：

```powershell
docker compose down
# 只有确认数据可丢弃时才执行：docker compose down -v
```

## 3. 环境变量

| 变量 | 说明 | 默认 |
|---|---|---|
| `OPENROUTER_API_KEY` | 上游 OpenRouter Key，必须保密 | 无 |
| `RELAY_ADMIN_USERNAME` | 首次注册授予 ADMIN 的用户名 | 空 |
| `POSTGRES_DB` / `POSTGRES_USER` / `POSTGRES_PASSWORD` | Compose PostgreSQL 配置 | `openrouter_relay` / `openrouter` / 必填 |
| `RELAY_DATABASE_URL` | JDBC PostgreSQL URL | `jdbc:postgresql://postgres:5432/openrouter_relay` |
| `RELAY_DATABASE_USERNAME` / `RELAY_DATABASE_PASSWORD` | 应用数据库凭据 | 由 Compose 注入 |
| `RELAY_DB_POOL_SIZE` | 每实例 Hikari 最大连接数 | `10` |
| `RELAY_PORT` | Compose 宿主机回环管理端口 | `8080` |
| `RELAY_IMAGE` | Compose 使用的完整镜像引用，发布时由流水线覆盖 | `openrouter-relay:local` |
| `RELAY_VERSION` / `RELAY_VCS_REF` / `RELAY_BUILD_DATE` | 本地构建镜像时传入的 OCI 标签 | `1.0.0` / `local` / `unknown` |
| `RELAY_RATE_LIMIT_IP_RPM` | 全实例共享的出口 IP 一分钟窗口 | `20` |
| `RELAY_COMPAT_ANONYMOUS_LOOPBACK` | 是否允许回环 Ollama 匿名使用本地令牌；生产必须为 `false` | `false` |
| `RELAY_GOVERNANCE_ARCHIVE_MODE` | 治理快照归档目标；生产必须为 `local` 或 `s3` | `local` |
| `RELAY_HTTP_PORT` / `RELAY_HTTPS_PORT` | `proxy` profile 对外端口 | `80` / `443` |
| `RELAY_TLS_CERT_PATH` / `RELAY_TLS_KEY_PATH` | `proxy` profile 证书与私钥路径 | `./certs/tls.crt` / `./certs/tls.key` |
| `JAVA_OPTS` | JVM 参数 | `-XX:MaxRAMPercentage=75 -XX:+UseG1GC` |

生产环境不要使用 `.env` 明文文件提交到 Git；使用 Kubernetes Secret、Docker Secret 或云 Secret Manager 注入。

## 4. 多实例部署

1. 准备共享 PostgreSQL，确保备份、监控与磁盘容量已就绪。
2. **先启动一个 Relay 实例**，让 Hibernate `ddl-auto=update` 完成首次建表。
3. 再启动其余 Relay 实例，所有实例使用相同 `RELAY_DATABASE_URL` 和 `SPRING_PROFILES_ACTIVE=postgres`。
4. 前置负载均衡器或反向代理，将 `/v1/**`、`/healthz`、`/actuator/prometheus` 转发到实例。
5. 每个实例使用独立本地模型快照目录，不要共享 `/app/data` 文件；模型注册表以共享数据库为准。
6. 检查 `relay_locks` 可跨实例协调；不要手工删除有效锁行，过期锁由系统或清理任务回收。

健康检查：

```text
GET /healthz            -> 200 {"status":"UP"}
GET /actuator/prometheus -> 200 指标
```

## 5. 滚动升级与回滚

上线前逐项执行 [生产上线检查清单](production-readiness.md)。标准化发布、审批、自动回退与备份演练参见 [发布自动化与回滚](release-automation.md)。发布脚本通过镜像 OCI 标签、`/actuator/info` 版本、健康检查和 Prometheus 端点共同验证实例，并在失败时使用 `previous.env` 自动回退。

多实例手工滚动流程：

1. 在负载均衡器摘除实例 A。
2. 发送 `SIGTERM` / `docker stop`，等待优雅停机（应用 30 秒，Compose 45 秒）。
3. 拉取或构建新镜像并启动实例 A。
4. 等待 `/healthz` 与 `/actuator/prometheus` 返回 200，再重新接入流量。
5. 依次处理其余实例。

自动回滚：

```bash
RELAY_IMAGE=ghcr.io/example/openrouter-relay:1.2.3 \\
  EXPECTED_VERSION=1.2.3 EXPECTED_REVISION=<release-sha> \\
  bash ops/scripts/deploy-release.sh
```

手动回滚：

```bash
ROLLBACK_CONFIRM=yes bash ops/scripts/rollback-release.sh --yes
ROLLBACK_CONFIRM=yes bash ops/scripts/rollback-release.sh --image ghcr.io/example/openrouter-relay:1.2.2@sha256:... --yes
```

- 应用镜像可直接切回上一版本；数据库升级若包含不向后兼容变更，必须使用发布前备份恢复。
- 恢复前停止所有 Relay 实例，避免恢复期间还有写入。
- 配置与策略使用数据库共享，回滚时确认新旧版本字段兼容。

## 6. 备份与恢复

PostgreSQL 生产备份：

```bash
export PGHOST=db-host PGPORT=5432 PGDATABASE=openrouter_relay PGUSER=openrouter PGPASSWORD='***'
export BACKUP_DIR=/var/backups/openrouter-relay
export MODEL_SNAPSHOT_FILE=/app/data/model-snapshot.json
bash ops/scripts/backup-postgres.sh
```

恢复前停止所有实例并确认：

```bash
export CONFIRM_RESTORE=yes
export MODEL_SNAPSHOT_TARGET=/app/data/model-snapshot.json
bash ops/scripts/restore-postgres.sh /var/backups/openrouter-relay/relay-openrouter_relay-xxx.dump --yes
```

SQLite 单机备份（PowerShell）：

```powershell
.\ops\scripts\backup-sqlite.ps1
.\ops\scripts\restore-sqlite.ps1 -Backup backups\relay-sqlite-xxx.db -Force
```

SQLite 恢复前必须停止服务；若存在非空 `relay.db-wal`，优先使用 `sqlite3 .backup` 或按脚本提示确认停机后复制。备份文件包含敏感会话/审计数据，应存放在加密磁盘并限制权限。

自动恢复演练：

```bash
bash ops/scripts/drill-backup-postgres.sh
```

```powershell
.\\ops\\scripts\\drill-backup-sqlite.ps1
```

PostgreSQL 演练会恢复至临时库并比对逐表行数；SQLite 演练会校验哈希/完整性与模型快照。GitHub Actions 每周自动执行，失败可作为备份链路告警。

## 7. 运维自动化

生产巡检、受保护自愈、Webhook 失败通知和 systemd 定时任务见 [运维自动化与自愈](ops-automation.md) 与 [systemd 模板](../systemd/README.md)。

## 7.1 目标环境真实冒烟

启动并完成模型刷新后，使用管理员或普通 API Key 执行：

```powershell
$env:RELAY_SMOKE_API_KEY = "<relay-api-key>"
.\ops\scripts\smoke-production.ps1 -BaseUrl "https://relay.example.com"
```

脚本会检查运行版本非 SNAPSHOT、模型刷新非空、启用模型均标记 `china_available=true`、非流式正文与 `x_relay` 额度、流式增量与 `[DONE]`。它需要目标环境已注入真实 `OPENROUTER_API_KEY`，且脚本不会输出 Key 原文。

## 8. 安全基线

- Compose 默认只把 Relay 发布到 `127.0.0.1`；公网 TLS 使用内置 `proxy` profile 或受限源站的云负载均衡器。
- 反向代理终止 TLS，仅暴露 `/v1/**`（排除管理接口）、`/healthz`、`/actuator/prometheus`；限制 `/actuator/**` 和管理接口来源。
- 应用限流不直接采信客户端提交的 `X-Forwarded-For`；代理必须覆盖该头，Tomcat 只信任受控内网代理。
- PostgreSQL 使用独立最小权限账号、TLS 和网络白名单。
- 不在日志中输出 `OPENROUTER_API_KEY`、API Key token 或密码。
- 管理审计只记录目标 ID 与必要详情，不保存密钥原文。
- 备份目录权限设为仅运维账号可读，并定期执行恢复演练。