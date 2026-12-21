# 生产上线检查清单（Go / No-Go）

## 1. 当前判定

**代码仓库：具备上线候选条件（Release Candidate）。**

第三十二阶段完成后，开发日志中的 32 个开发阶段全部完成，无剩余计划内必做开发项。当前工作区通过全量自动化测试、打包、Compose 配置解析、旧 SQLite 升级副本验证和隔离 Jar 归档生命周期 HTTP 回归。

**生产 Go-Live：需完成本文第 4 节的目标环境检查后放量。**

本地环境无法替代的生产动作包括：使用正式 Secret 启动 PostgreSQL/Docker、真实 GHCR 镜像发布、目标网络 TLS/反向代理、生产 S3 桶权限与生命周期应用、生产备份恢复演练。当前开发机 Docker daemon 未运行，因此真实容器 build/push 留待 CI 或启动 Docker Desktop 后执行。

## 2. 已完成的发布前验证

| 检查项 | 结果 | 证据 |
|---|---|---|
| 全量测试 | 通过 | `mvnw.cmd clean test`，353 项，0 失败，0 错误 |
| 可执行包 | 通过 | `mvnw.cmd -DskipTests package` 生成 `target/openrouter-relay-1.0.0-SNAPSHOT.jar` |
| Compose 配置 | 通过 | `docker compose -f ops/docker/docker-compose.yml --env-file ops/docker/.env.example config --quiet` |
| 旧 SQLite 升级 | 通过 | 复制 `data/relay.db` 启动新 Jar；自动新增归档索引、小时 token/成本/直方图列、实验计划/停止条件列，原有 4 个用户保留 |
| 归档对象 HTTP 回归 | 通过 | 手动快照归档到本地目录，索引记录 SHA-256 与磁盘文件一致、大小 81153 字节；定时校验/恢复解析与手动 `restore-verify` 均为 `VERIFIED`；`local-retain-30d` 策略与统计一致 |
| 隔离实例健康检查 | 通过 | `/healthz` 200、`/actuator/health` 200、`/actuator/prometheus` 可访问 |
| 前序真实 OpenRouter 回归 | 通过 | 真实刷新 10 个免费模型，非流式/流式聊天与 usage 归集、小时 token/成本、实验计划/对比/复盘均已通过隔离 Jar HTTP 回归 |
| 多协议端到端回归 | 通过 | 模拟上游下 OpenAI Responses、Anthropic Messages、Gemini generateContent、Ollama chat、Azure 兼容聊天均返回正确正文；OpenAI 原生 SSE 包含 `[DONE]`；首次向导与重启自动加载通过 |
| Git 安全检查 | 通过 | 工作区无真实 OpenRouter/S3 密钥；`.env`、`data/`、`backups/` 已在 `.gitignore` 排除 |

> 当前开发机 Docker daemon 未运行，未在本机执行真实镜像 build/push。

## 3. 上线拓扑建议

### 3.1 小流量/单实例

- 单实例 + SQLite + 本地归档目录可上线，但必须挂载持久化卷并配置每日备份。
- 本地归档目录必须位于持久化卷或独立备份磁盘，不能被容器重建清除。
- 仅适合单机小流量；无法提供实例高可用。

### 3.2 推荐生产拓扑

- 2 个以上 Relay 实例共享 PostgreSQL 16，启用 `SPRING_PROFILES_ACTIVE=postgres`。
- 前置反向代理/负载均衡终止 TLS，仅代理 `/v1/**`、`/healthz`、`/actuator/prometheus`。
- 管理接口 `/v1/admin/**` 和 `/actuator/**` 仅对可信管理网开放或另行鉴权。
- 治理归档使用 S3 兼容桶，按 `lifecycle-policy` 的 prefix/保留天数在桶侧配置生命周期。
- Prometheus/Alertmanager/Grafana 抓取所有实例，`OPS_EVENT_URL` 采集巡检/备份/归档失败事件。
- 密钥由 Docker Secret/Kubernetes Secret/云 Secret Manager 注入。

## 4. 目标环境 Go-Live 门槛

### 4.1 必须完成（阻塞放量）

1. **密钥与管理员**
   - 设置 `OPENROUTER_API_KEY`、`RELAY_ADMIN_USERNAME`。
   - 生产不要使用示例密码/占位符；注册管理员后确认普通用户访问 `/v1/admin/**` 返回 403。
2. **数据库**
   - 多实例使用 PostgreSQL；首次升级先备份，仅启动一个实例让 Hibernate 完成建表/加列，再扩容。
   - 验证现有用户、会话、额度、策略、审计数据在升级后保留。
   - 至少执行一次 PostgreSQL 备份、校验、临时库恢复和关键表行数比对；SQLite 单实例执行 `backup-sqlite.ps1`/恢复演练。
3. **归档与生命周期**
   - 明确 `RELAY_GOVERNANCE_ARCHIVE_MODE=none|local|s3`；生产建议 S3 或持久化本地卷。
   - S3 模式由 Secret Manager 注入 `GOVERNANCE_S3_ACCESS_KEY/SECRET_KEY`，检查桶权限仅允许需要的 PUT/GET 前缀。
   - 调用 `GET /v1/admin/governance/archive-objects/lifecycle-policy` 核对 prefix 与 retention days，并由基础设施自动化应用到桶生命周期；不要让应用与桶生命周期互相假设自动删除。
   - 确认 `verification-enabled=true`、`restore-verification-enabled=true`，至少手动执行一次 `verify` 与 `restore-verify`。
4. **容器与发布**
   - 推送 `vX.Y.Z` 标签，走 `release.yml` 构建带 OCI 版本/提交标签的镜像和 SBOM/Provenance。
   - 生产镜像版本不能是 `1.0.0-SNAPSHOT`；部署审批确认 `/actuator/info` 版本与镜像标签一致。
   - 本地 Docker daemon 可运行时执行 `docker compose config` 后实际 `docker compose build`；生产建议由 CI/GHCR 完成。
5. **网络与安全**
   - 反向代理启用 TLS；限制管理接口和 Actuator；不将数据库、Redis（当前未使用）、S3 凭据暴露到公网。
   - 限制入口 IP/API Key 限流、上游并发和日额度，确认与容量规划一致。
6. **客户端接入与首次配置**
   - 明确用户实际使用本地 Jar（`--setup`/launcher）还是容器/服务环境变量模式；本地模式确认 `~/.openrouter-relay` 的权限与备份。
   - 按 [主流客户端连接与首次运行向导](client-compatibility.md) 在目标客户端实际填写 Base URL/API Key/模型名，至少各验证 OpenAI 兼容、Anthropic、Gemini、Ollama 中会用到的协议。
   - 反向代理部署时设置 `relay.compat.anonymous-loopback=false` 或保证 `X-Forwarded-For` 不被客户端伪造，避免远端误用本机 Ollama 匿名能力。
7. **监控与告警**
   - Prometheus 抓取全部实例 `/actuator/prometheus`，加载 `ops/monitoring/alerts.yml`。
   - 导入 Grafana Dashboard，配置 Alertmanager 接收人；验证 `/v1/admin/alerts`、巡检脚本和 Webhook。
   - 将 `governance_archive_verification_failed` 运维事件纳入巡检/告警。

### 4.2 上线前冒烟

- `GET /healthz` 返回 200，`/actuator/health` 为 `UP`，`/actuator/info` 返回预期 artifact/version。
- `GET /actuator/prometheus` 包含入口、上游尝试、队列、告警、校准实验与小时模型指标。
- 管理员登录、创建/查询 API Key、注册普通用户并验证 403 边界。
- 刷新模型并确认免费模型列表非空；用真实 Key 发送 1 次非流式、1 次流式聊天，检查 `x_relay`、额度、SSE `[DONE]`。
- 手动创建治理快照，确认归档状态、对象索引、SHA-256、`verify`、`restore-verify` 与统计接口。
- 触发一次受控上游失败（测试模型或不可达地址）确认 429/403/超时切换与审计写入。

### 4.3 回滚与故障处理

- 发布失败由 `deploy.yml` 自动切回上一镜像；手工回滚使用 `rollback-release.sh`。
- 数据库不兼容变更必须先停实例、恢复发布前备份，再启动旧镜像；不要只回退应用镜像而保留不兼容 schema。
- 归档对象索引与外部对象独立：数据库快照清理不删除对象；若外部对象被桶生命周期清理，索引会标记 `MISSING`，需按运维流程确认而非重新写入快照。
- 生产默认保留 `mode=none` 不会上传对象；上线前必须显式配置并验证归档目标。

## 5. No-Go 条件

出现任一情况应停止放量：

- 未完成数据库备份或恢复演练。
- 生产仍使用占位密钥、`1.0.0-SNAPSHOT` 镜像或未审批版本。
- 管理接口/Actuator 暴露公网且无额外鉴权。
- S3 凭据缺失、桶权限不正确、生命周期 prefix/保留天数未确认。
- 归档验证出现 `CORRUPTED/MISSING/FAILED` 且未完成调查。
- 监控告警无接收人、无回滚镜像或无目标主机 SSH/Docker 权限。
- 真实聊天冒烟失败或 429/区域限制回退链无法按预期工作。

## 6. 结论

代码与自动化测试已具备上线条件；完成第 4 节环境门槛后可进入生产试运行并按观察期逐步放量。当前不需要继续开发新功能，优先完成生产环境配置、备份恢复演练、镜像发布和监控/生命周期落地。