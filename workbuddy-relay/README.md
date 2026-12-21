# WorkBuddy Relay（Python / FastAPI）

这是旧 Spring Boot 中转服务的 Python 重写工程，发布根目录独立于旧 Java 项目，不包含 `pom.xml` 或 Gradle 文件，目标运行环境为 WorkBuddy 云应用（Python + 单 HTTP 端口）。

完整迁移方案与阶段计划见 [WORKBUDDY_REWRITE_PLAN.md](../WORKBUDDY_REWRITE_PLAN.md)。

当前开发进度、已知限制和后续工作包见 [DEVELOPMENT.md](DEVELOPMENT.md)。

## 当前进度

已完成“核心网关垂直切片”：

- FastAPI + Uvicorn 单端口应用，支持 `PORT` 环境变量。
- `/healthz`、`/actuator/health`、`/actuator/info`、`/actuator/prometheus`。
- SQLite/PostgreSQL SQLAlchemy Core 数据层和版本化 migration；检测到旧 Java 数据库且无迁移标记时拒绝直接启动。
- 生产配置守卫：真实上游 Key、管理员、数据库/SQLite 显式许可、匿名回环、归档目标校验。
- 用户注册/登录、BCrypt 密码、`ork_` API Key 签发/吊销、SHA-256 哈希存储。
- 模型默认目录、OpenRouter 模型刷新、`:free`/黑名单/中国区可用性过滤。
- 自动路由候选、OpenRouter 非流式聊天、原生 SSE 流式聊天、首包前失败切换。
- 429 冷却、403 区域限制切换、4xx 不重试、超时/5xx 切换、切换审计。
- `x_relay`、按 API Key 日额度和模型用量记账。
- 会话创建/列表/查询、服务端历史合并、模型溯源落库。
- 出口 IP/全局/API Key 限流；默认不信任 `X-Forwarded-For`。

后续按主方案继续迁移：Responses/Anthropic/Gemini/Ollama/Azure、管理策略与调度规则、审计/治理/快照/归档、容量预测与校准实验、PostgreSQL 集成测试和 WorkBuddy 现场探测。

## 本地启动

Windows PowerShell：

```powershell
cd workbuddy-relay
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements-dev.txt
Copy-Item .env.example .env
# 编辑 .env：填入 OPENROUTER_API_KEY、RELAY_ADMIN_USERNAME、DATA_DIR 或 DATABASE_URL
.\.venv\Scripts\python.exe -m app
```

Linux/macOS：

```bash
cd workbuddy-relay
python3 -m venv .venv
. .venv/bin/activate
python -m pip install -r requirements-dev.txt
cp .env.example .env
# 编辑 .env
python -m app
```

默认监听 `0.0.0.0:8080`，需要保持单实例 SQLite 时使用 `DATA_DIR` 持久化目录；多实例或 WorkBuddy 无持久磁盘时必须配置 `DATABASE_URL`（PostgreSQL 自动使用 `psycopg`）。

## WorkBuddy 发布参数

- 项目根目录：`workbuddy-relay/`
- 安装命令：`python -m pip install --no-cache-dir -r requirements.txt`
- 启动命令：`python -m app`
- 健康检查：`/healthz`
- 必须注入：`OPENROUTER_API_KEY`、`RELAY_ADMIN_USERNAME`，以及 `DATABASE_URL` 或显式 `RELAY_ALLOW_SQLITE_PRODUCTION=true + 持久 DATA_DIR`
- 生产默认：入口 IP 限流 `20 RPM`、匿名回环关闭、归档 `local`；WorkBuddy 边缘 TLS/转发头需在阶段 0 实测并配置 `TRUST_PROXY`/`TRUSTED_PROXY_CIDRS`。

## 已实现入口

- `GET /healthz`
- `GET /actuator/health|info|prometheus`
- `POST /v1/auth/register|login`
- `POST/GET/DELETE /v1/auth/keys`
- `GET /v1/models`、`GET /v1/models/status`、`POST /v1/models/refresh`
- `POST /v1/chat/completions`（非流式/SSE）
- `POST/GET /v1/sessions`、`GET /v1/sessions/{id}`
- `GET /v1/switches`
- `GET /v1/admin/models`、enable/disable/priority

## 测试与检查

```powershell
.\.venv\Scripts\python.exe -m pytest -q
.\.venv\Scripts\python.exe -m ruff check app tests
.\.venv\Scripts\python.exe -m compileall -q app
```

当前 19 项测试通过，覆盖生产配置、数据库迁移冲突、鉴权/角色/Key 哈希、模型刷新过滤、非流式与流式失败切换、额度与会话、切换审计、IP 转发头防护、OpenRouter 客户端解析。
