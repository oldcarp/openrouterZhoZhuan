# WorkBuddy Relay 切换与回滚操作手册（WP-7）

适用版本：Python `workbuddy-relay`（当前 0007 迁移，SQLite 单实例生产模式或 PostgreSQL）替换旧 Java `openrouter-relay`。
目标：把旧库只读保留、经 WP-6 ETL 导入新库后切换流量；任何阶段可按本手册回切旧服务，且旧库不被污染。

> 约束：记录中禁止写入 `OPENROUTER_API_KEY`、管理员口令、API Key 明文、分享码；备份/导出/报告文件只保存在受控目录。

## 1. 角色与记录

| 项 | 值（切换时填写） |
|---|---|
| 变更窗口 / 负责人 | |
| 旧服务地址与版本 | |
| 新服务地址、应用 ID、部署版本 | |
| 旧库路径 / 备份路径 / SHA-256 | |
| 新库路径 / 导入前基线备份 / SHA-256 | |
| ETL 导出目录 / 报告路径 / `passed` | |
| 切换开始/完成时间（UTC+8） | |
| 观察窗口起止时间 | |
| 回滚地址（旧服务） | |
| 回滚决策/执行时间与 RTO | |

## 2. 切换前检查（全部打勾才可切换）

1. **公告与冻结**：通知维护窗口；停止旧服务写入（停旧进程或旧入口摘流），确认旧库文件不再变化（记录 mtime 与 SHA-256）。
2. **旧库备份**：停止写入后复制旧库或用 `scripts/backup_sqlite.py --source <旧 relay.db> --output-dir <备份目录> --keep 5`；记录备份路径与 SHA-256；将备份复制到沙箱外/另一目录保存。
3. **导出与预检**：
   ```bash
   python scripts/legacy_export.py --source <旧 relay.db 或 postgresql://只读账号@host/db> --output <export_dir>
   python scripts/legacy_etl.py --input <export_dir> --target <新库路径或 postgresql://...> --dry-run --report <report.json>
   ```
   检查 `manifest.json` 的 `presentTables`/`ignoredSourceTables` 与 `export_dir/data/*.jsonl` 的 `fileSha256`。
4. **导入新库并核对**：
   ```bash
   python scripts/legacy_etl.py --input <export_dir> --target <新库路径或 postgresql://...> \
     --check-login <验证账号:口令> --check-api-key <验证用 API Key> \
     --snapshot-files-source <旧归档目录> --snapshot-files-target <新归档目录> \
     --report <etl-report.json>
   ```
   要求报告 `passed=true`：逐表源/目标行数与规范化哈希一致、登录 BCrypt 成功、API Key 鉴权成功、归档会话可读且可恢复、审计/切换分页样本一致、当日额度一致、归档文件校验 `failed=0`；缺失的新表按 `absent_in_source` 记录并在预期差异说明中列出。若目标非空，先确认是否为正确新库，再用 `--replace-existing`（仅清目标库，绝不改旧库）。
5. **新库基线备份**：导入后立即复制一份新库基线备份并记录 SHA-256（用于对比切换后增量）。
6. **配置核对**（不把 Secret 写入记录）：
   - `RELAY_RUNTIME_MODE=production`、真实 `OPENROUTER_API_KEY`、`RELAY_ADMIN_USERNAME`；
   - SQLite：`RELAY_ALLOW_SQLITE_PRODUCTION=true` + 持久 `DATA_DIR`；或 `DATABASE_URL` 指向新 PostgreSQL；
   - `RELAY_GOVERNANCE_ARCHIVE_MODE=local` 且本地归档目录可写/已迁移，或 S3 配置完成；
   - 后台任务按需开启（刷新/健康探测/会话清理/告警/运营指标/校准评估）。
7. **预发布冒烟（只连模拟上游或新实例内网，不切真实流量）**：
   ```bash
   python scripts/cutover_drill.py --output <演练目录> --requests 12 --interval-ms 30
   ```
   演练通过（`passed=true`）才继续；记录 `report.json`。
8. **新实例启动**：启动新服务，确认 `/actuator/health` 返回 `UP`、`/actuator/info` 版本正确、无未认证访问（`/v1/models` 未带凭据返回 401）。
9. **只读检查旧库**：确认旧库 SHA-256 与第 1 步一致、`PRAGMA integrity_check=ok`（SQLite）。

## 3. 切换步骤

1. 摘除旧入口流量（或把 WorkBuddy 分享链接/网关指向新实例）；记录切换时间点。
2. 首次真实请求验证（使用测试 Key，不打印明文）：
   - 旧用户口令登录 `POST /v1/auth/login` 成功；
   - 旧 API Key（平台域名用 `x-relay-api-key`）可访问 `/v1/models` 与管理员接口；
   - 非流式聊天 200，返回正文与 `x_relay.quota_used`；
   - 流式聊天 200、`text/event-stream`、逐增量与 `[DONE]`；
   - 带 `session_id` 续聊成功且历史消息数增加；
   - 归档会话可读取并恢复；
   - 真实上游冒烟：
     ```bash
     export RELAY_SMOKE_API_KEY="<管理员 Key>"
     python scripts/smoke_test.py --share-url "<分享链接>" --output <smoke-report.json> --backup-out <备份路径>
     ```
     要求报告 `passed=true`（健康/版本/401/模型列表与刷新/非流式/流式/续接/在线备份完整性/Prometheus 指标）。
3. **观察窗口（建议 ≥ 30 分钟）**，至少每 5 分钟记录：
   - `/actuator/health`、`/actuator/info`（`pid` 是否变化、`uptimeSeconds` 是否持续增长、`rssMb` 是否稳定，目标 ≤ 200 MiB 且无持续上涨）；
   - `/actuator/prometheus`：`relay_chat_requests_total{result="true|false"}`、`relay_upstream_attempts_total`、`relay_model_switches_total`、`relay_alert_active`；
   - 429 率/切换率/延迟分位（`relay_alert_rate`、发布平台日志或客户端统计）；
   - 数据库文件大小与 `relay_locks` 残留（应趋于 0）、归档快照/备份是否正常；
   - 抽检 1 次在线备份 `GET /v1/admin/backup/sqlite` 完整性并可被本地 `restore_sqlite.py` 验证。
4. **观察通过**：保留旧服务与旧库只读观察（建议 ≥ 7 天，期间不删旧项目、不向旧库双写），后续再按流程下线归档。

## 4. 回滚触发条件

出现任一条立即回滚：

- 新实例启动失败/反复退出、`/actuator/health` 不可用；
- 切流后 5 分钟内 5xx 或客户端失败率 > 5%，且无法快速恢复；
- 登录/API Key 鉴权普遍失败、会话或额度错乱、数据丢失迹象；
- 上游 429/切换/队列拒绝持续触发活跃告警（`relay_alert_active=1`）；
- 数据库损坏/锁死、归档或备份不可用；
- 业务方要求回退。

## 5. 回滚步骤（目标 RTO < 5 分钟）

1. **停止新流量**：把入口/分享链接切回旧服务（回滚地址见第 1 节）；无法摘流时立即 `SIGTERM` 停止新实例（优雅停服，等待在途最多 30 秒；超时再强制结束）。
2. **保存新版增量数据（不覆盖旧库）**：
   - 在线：`GET /v1/admin/backup/sqlite` 下载备份；
   - 已停机：用 `scripts/backup_sqlite.py --source <新 relay.db> --output-dir <回滚备份目录>` 或直接复制新库；
   - 记录备份路径与 SHA-256；新版期间产生的新数据仅作后续人工对账，**禁止直接导入或覆盖旧库**。
3. **旧库完整性与恢复**：
   - 校验旧库/旧库备份 SHA-256 与切换前记录一致；SQLite 执行 `PRAGMA integrity_check`；
   - 若旧库文件损坏或需要从备份恢复（先另存损坏文件）：
     ```bash
     python scripts/restore_sqlite.py --backup <旧库备份> --target <旧 relay.db> --yes
     ```
     （恢复前确保旧服务已停止；恢复后重新校验 SHA-256。）
4. **启动旧服务**：用原配置与旧库（或旧库备份恢复出的库）启动旧 Java 服务；检查旧服务健康、非流式/流式冒烟、测试账号登录与测试 Key 鉴权。
5. **记录与复盘**：填写第 1 节回滚时间、RTO、触发原因、新版备份路径、旧库校验结果；评估是否需要用新版增量数据人工对账后重试切换。

## 6. 自动化演练

```bash
python scripts/cutover_drill.py --output <演练目录> --requests 12 --interval-ms 30
```

演练在隔离目录执行（不触碰线上）：
- 构造旧 Java SQLite 样本库 → WP-6 只读导出 → ETL 导入新库并核对登录/Key 哈希、归档会话；
- 以 **production 模式** 启动新实例（独立端口 + 本地模拟上游）→ 健康/版本/401/旧口令登录/旧 Key 鉴权/模型刷新 → 403 region + 429 两次 → 备用模型成功的切换冒烟 → 非流式/SSE `[DONE]`/会话续接/归档恢复/在线 SQLite 备份完整性/治理快照；
- 观察窗口发送混合请求，记录平均/P95 延迟、失败数、`/actuator/info` 的 `rssMb` 变化、`pid` 是否变化、Prometheus 指标与 `relay_locks` 残留；
- 模拟回滚：停止新实例（记录停服耗时）→ 保存新版增量备份 → 校验旧库 SHA-256/行数/完整性未变 → 从旧库副本恢复并核对哈希；
- 输出 `<演练目录>/report.json`，失败项列入 `failedChecks` 并返回非零退出码。

局限：本机无 JDK，脚本不能真正启动旧 Java 进程；真实生产切换前需在具备旧服务运行环境的目标机器上按第 5 节做一次实际回切演练。

### 6.1 真实旧 Java 服务演练模式

在具备 JDK 17 与旧服务构建产物后，可直接用同一脚本驱动真实旧 Java 进程完成切换与回滚（不需要旧服务提前在线）：

```bash
python scripts/cutover_drill.py --output <演练目录> --requests 8 --interval-ms 20 \
  --java-jar <openrouter-relay-1.0.0.jar> --java-bin <java.exe>
```

流程：启动旧 Java 服务（独立端口 + 本地模拟上游）→ 注册管理员/刷新模型/创建 Key/非流式/流式产生真实旧库数据 → 停旧服务并一致性备份 → 注入同结构旧归档会话 → WP-6 真实旧库导出与 ETL 导入新区 → production 模式启动新 Python 服务（旧口令登录、旧 Key 鉴权、403+429 切换到备用模型、非流式/SSE/续接/归档恢复/备份/快照、观察窗口）→ 停新服务保存增量备份 → 校验旧库未变 → 用旧库备份副本重新启动旧 Java 服务并验证登录/Key/非流式/流式。报告 `report.json` 的 `mode=legacy-java`，`rollback.oldDatabase.restartChecks` 记录回切旧服务结果。

本机工具位置（仓库外）：JDK 17.0.2 与 Maven 3.9.11 在 `D:/WeiXiaoChengXv/relay-infra/tools/`，旧 Java jar 由 `mvn -DskipTests package` 生成在仓库 `target/openrouter-relay-1.0.0.jar`。

## 7. 本次（2026-12-21）演练与冒烟记录

- 本地切换/回滚演练：`relay-infra/cutover-drill/report.json`，`passed=true`（16 项检查全通过；12 次观察请求 0 失败，P95 ≈ 38.8 ms，RSS 86.14→86.32 MB，单 PID，`relay_locks` 残留 0；旧库哈希/行数未变且副本恢复一致；新版增量备份 `integrity=ok`）。
- 线上真实上游冒烟：`relay-infra/monitor/results/wp7_real_smoke.json`，`passed=true`（线上 PID 3272：health UP、版本 0.1.0、未认证 401、模型列表 6 个、刷新 1.79s、非流式返回 `pong`+`x_relay`、流式 26 增量 + `[DONE]`、会话续接消息数 4、在线备份 712,704 字节/`integrity=ok`/迁移 0001→0007、Prometheus 指标齐全）；备份已保存到 `relay-infra/backups/wp7-pre-rollback.db`。
- 真实旧 Java 服务切换/回滚演练：`relay-infra/java-cutover-drill/report.json`，`passed=true`（`mode=legacy-java`，总耗时 29.18s）：旧 Java 服务真实启动并注册/刷新/建 Key/非流式/流式，旧库 20 表 17 行经 ETL 全量导入并校验通过；新服务旧口令登录/旧 Key 鉴权/403+429 切换/流式/续接/归档恢复/备份/快照/观察窗全通过；停新服务 0.0s，旧库哈希与行数未变，从备份副本重新启动旧 Java 服务并验证登录/Key/非流式/流式成功，回滚总耗时 12.97s。
