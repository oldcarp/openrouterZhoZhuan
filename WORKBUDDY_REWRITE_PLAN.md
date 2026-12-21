# WorkBuddy 云应用重写方案（Python + FastAPI）

- 文档状态：**已完成（2026-12-21 收尾）**；WP-0～WP-7 全部交付并线上验证，剩余仅外部凭据/平台能力项（见测试报告 §25）
- 编写日期：2026-12-21
- 对应问题：部署问题清单 `P-01`（WorkBuddy 云应用不支持 Java/Maven/Gradle）
- 旧系统：`openrouterZhoZhuan`（Spring Boot 3.2 + Java 17/21）
- 新系统：`workbuddy-relay`（Python + FastAPI 独立重写版，下面简称“新版中转”）
- 部署目标：WorkBuddy 云应用（Python、单 HTTP 端口）
- 约束级别：后续实现、验收、迁移和上线均以本文为准；需求变更先更新本文

## 实施进展（2026-12-21）

已完成首轮可运行垂直切片，代码位于 `workbuddy-relay/`：

- FastAPI/Uvicorn 应用入口、JSON 结构化日志、优雅退出和健康/版本/Prometheus 端点。
- SQLAlchemy Core 数据库层、`schema_migrations`、SQLite/PostgreSQL URL 适配、旧 Java 数据库误连保护。
- 生产配置守卫；开发/测试环境允许无外部 Key 启动。
- 用户/API Key/BCrypt/SHA-256/管理员角色和 Key 生命周期管理。
- 模型默认目录、刷新、`:free`/黑名单/中国区过滤和管理启停/优先级。
- OpenAI Chat 非流式与 SSE 流式、429/403/5xx/timeout 失败切换、`x_relay`、切换审计。
- 会话合并/查询、额度记账、IP/全局/API Key 限流和转发头白名单。
- 基于 `relay_locks` 的共享上游并发槽位、心跳租约、后台任务互斥与 `Retry-After` 解析。
- 管理审计写入/查询、会话透明归档/续聊恢复/清理、模型健康探针和租约互斥后台任务。
- `pytest` 26 项通过，`ruff check` 通过；真实 OpenRouter Key、模型刷新和非流式自动切换已验证，冒烟时上游免费池对流式请求仍间歇返回 429。

详细开发进度、已知限制和后续工作包见 `workbuddy-relay/DEVELOPMENT.md`。

**2026-12-21 最终进展**：阶段 0～5 / WP-0～WP-7 均已完成并上线（协议兼容层、策略与调度、治理/快照/S3 归档与定时调度、流量/容量/校准实验、旧 Java 数据 ETL、真实冒烟与真实旧 Java 服务切换/回滚演练、真实 S3 兼容服务端归档验证；管理员 keys/quotas/tenant 路由补齐）。全量测试 97 passed（配 PG + 旧 Java 演练环境）；线上 `OpenRouter 中转` 已发布并通过真实冒烟；本机每日 00:00 自动拉取线上 SQLite 备份（Windows 计划任务 00:05 双保险）。剩余仅：云厂商真实 S3 桶（需凭据）、真实旧 Java 生产库切流（需旧库与旧服务环境），以及平台侧 WB-04/06/08/09 限制。最终记录见 `workbuddy-relay/WORKBUDDY_TEST_REPORT_2026-12-21.md` §22–§25。

## 目录

1. [决策摘要](#1-决策摘要)
2. [选型说明](#2-选型说明)
3. [重写目标与非目标](#3-重写目标与非目标)
4. [WorkBuddy 平台约束与阶段 0 确认项](#4-workbuddy-平台约束与阶段-0-确认项)
5. [目标架构](#5-目标架构)
6. [技术栈与依赖策略](#6-技术栈与依赖策略)
7. [仓库结构与发布边界](#7-仓库结构与发布边界)
8. [对外 API 与行为契约](#8-对外-api-与行为契约)
9. [数据模型与迁移策略](#9-数据模型与迁移策略)
10. [核心运行时设计](#10-核心运行时设计)
11. [配置映射](#11-配置映射)
12. [WorkBuddy 部署方案](#12-workbuddy-部署方案)
13. [安全基线](#13-安全基线)
14. [测试与验收](#14-测试与验收)
15. [分批实施计划](#15-分批实施计划)
16. [数据迁移与上线切换](#16-数据迁移与上线切换)
17. [风险与应对](#17-风险与应对)
18. [重写完成定义](#18-重写完成定义definition-of-done)
19. [恢复工作时首先执行的任务](#19-恢复工作时首先执行的任务)

---

## 1. 决策摘要

1. **重写语言选择 Python**，最低运行版本按 Python 3.11 设计，本机 Python 3.13 可用于开发验证；WorkBuddy 实际 Python 版本在阶段 0 现场确认。
2. **新应用使用独立发布根目录 `workbuddy-relay/`**，其中不得出现 `pom.xml`、`build.gradle`、Gradle Wrapper 或任何 JVM 启动文件；WorkBuddy 发布目录只指向该子目录，必要时建立独立仓库/分支。
3. **HTTP 框架选择 FastAPI + Uvicorn**，使用 `httpx.AsyncClient` 处理上游和 SSE；不使用 Spring、Java 类库、JVM 包装或内嵌 JRE 方案。
4. **单 HTTP 端口**：监听环境变量 `PORT`（默认 `8080`），同时提供 `/healthz`、OpenAI/Anthropic/Gemini/Ollama/Azure 兼容入口和管理接口。
5. **数据持久化双模式**：
   - 生产/多实例：外部 PostgreSQL，使用 `DATABASE_URL` 注入。
   - 本地/单实例：SQLite 文件，使用 `DATA_DIR` 指定持久化目录。
   - WorkBuddy 没有持久化卷时不接受 SQLite 作为生产数据方案，必须接入外部 PostgreSQL。
6. **数据模型保持旧系统兼容**：保留原有表名、主键、自然键、JSON 字段和大部分列语义，以便离线 ETL、回滚和排查。
7. **旧 Java 服务保留为行为基准**：重写期间不删除旧代码、不修改旧数据库；新版通过黄金契约测试逐项对齐旧服务。
8. **分阶段交付**：先完成可上线的核心中转，再迁移管理治理、统计校准和运维自动化，禁止一次性平铺 32 个 Controller/20 余张表全部重写。

---

## 2. 选型说明

### 2.1 为什么选 Python + FastAPI

| 维度 | Python + FastAPI | Node.js | Go |
|---|---|---|---|
| WorkBuddy 支持 | 支持 | 支持 | 支持 |
| 现有开发机 | 已安装 Python 3.13/pip | 已安装 | 当前未安装 |
| JSON/协议转换 | 很强，Pydantic 直接校验/序列化 | 很强 | 强但样板代码更多 |
| SSE 流式代理 | `httpx` 异步流 + StreamingResponse | 原生流 | 很强 |
| SQLite/PostgreSQL | 标准库 `sqlite3` + SQLAlchemy Core + psycopg | 好 | 纯 Go 方案好 |
| 单元/集成测试 | pytest + pytest-asyncio + httpx ASGI | Vitest | `testing` |
| 交付速度 | 高，适合快速对齐旧测试与协议夹具 | 高 | 中等 |
| 运行时资源 | Python 进程 | Python 进程 | 单二进制、最低 |

决策：选择 Python + FastAPI。新版是“多协议 JSON 转换 + 流式网关 + 数据库状态机”，Python 的类型校验、快速迭代、协议夹具测试和已有运行环境更适合本项目的分阶段迁移。

### 2.2 明确不采用的方案

- 不采用内嵌 JRE、jlink、GraalVM Native Image 等方式绕过 WorkBuddy 限制。
- 不把 JAR 上传后由 Python 子进程启动。
- 不采用 Node.js/Go 作为主实现语言；如未来再次调整语言，必须回写本文件。
- 不把静态页面作为降级替代。
- 不做 Java 与 Python 双写同一数据库。
- 不在 WorkBuddy 发布根目录保留 Maven 文件。

---

## 3. 重写目标与非目标

### 3.1 目标

- 在 WorkBuddy 云应用上提供可访问的 OpenRouter 免费模型中转服务。
- 保持现有对外 API 路径、鉴权头、核心响应字段和错误语义兼容。
- 保持自动路由、额度调度、失败切换、会话续接、中国区模型过滤和 `x_relay` 观测能力。
- 提供与旧系统等价的核心管理、审计、监控、治理与运维能力。
- 支持现有 SQLite/PostgreSQL 数据迁移，保留用户、API Key、会话、额度和审计数据。
- 新版本可以独立构建、测试、部署、回滚，不依赖 JVM。

### 3.2 非目标

- 不要求保留 Java 包名、类名和内部接口。
- 不要求保留 Spring Boot 的 Bean 生命周期和 Hibernate 行为细节。
- 不在第一阶段实现阈值校准实验、小时容量模型和全部 HTTP 可视化复盘；这些放入阶段 4。
- 不保证兼容客户端未声明的私有扩展字段。
- 不在 WorkBuddy 上提供静态前端；管理能力先以管理 API 和 JSON/SVG 响应为主。

---

## 4. WorkBuddy 平台约束与阶段 0 确认项

已知约束：

- 发布沙箱只支持 Node.js、Python、Go 和静态站点，不提供 JVM/Maven/Gradle。
- 应用为单端口服务，需要通过平台分配的端口和健康检查访问。
- 平台可能不提供持久磁盘和内置数据库。
- 出口网络、长连接/SSE 超时、请求体大小、环境变量注入方式和日志查看方式必须现场验证。

阶段 0 必须记录以下探测结果：

| 探测项 | 验证方式 | 结果用途 |
|---|---|---|
| Python 版本 | 启动日志输出 `sys.version` | 决定 `python_requires` 和依赖版本 |
| 单端口监听 | 监听 `PORT`，访问 `/healthz` | 确认部署方式 |
| 环境变量/Secret | 注入测试变量并只输出是否存在 | 确认密钥方案 |
| 外部 PostgreSQL | 连接临时库并执行 `select 1` | 决定生产存储 |
| 文件持久化 | 写入文件后重启读取 | 判断 SQLite/本地归档是否可用 |
| SSE 长连接 | `/sse-probe` 每秒发一条，持续 60 秒 | 验证流式网关是否缓冲或提前断开 |
| 上游出口 | 访问 `https://openrouter.ai/api/v1/models` | 确认网络连通性 |
| 最大请求时长 | 模拟 300 秒读超时 | 核对 `relay.stream.timeout-millis` |
| 日志与退出 | 输出结构化日志并触发退出 | 确认排障和重启行为 |

> 阶段 0 未确认 SSE 和持久化能力前，不开始协议适配层的大规模实现。

---

## 5. 目标架构

```text
Client
  │  OpenAI / Responses / Anthropic / Gemini / Ollama / Azure
  ▼
FastAPI / Uvicorn ASGI Server (single PORT)
  ├─ Request ID / structured log / body limit
  ├─ Auth hook (Bearer / x-api-key / api-key / x-goog-api-key / query key)
  ├─ RateLimit hook (IP + API Key)
  ├─ Protocol adapter
  │    └─ 标准化为 InternalChatRequest
  ├─ ChatOrchestrator
  │    ├─ Router / Scheduler (7 条评分规则)
  │    ├─ Failover Orchestrator
  │    ├─ Session / ContextTrimmer
  │    ├─ QuotaLedger / PolicyResolver
  │    └─ Traffic recorder / audit
  ├─ OpenRouter Provider
  │    ├─ non-stream JSON
  │    ├─ OpenAI SSE pass-through
  │    └─ error classifier
  ├─ Protocol response formatter + x_relay
  └─ Metrics / Alerts / Jobs / Admin API
        │
        ├─ PostgreSQL (production / multi-instance)
        └─ SQLite (local / single-instance persistent volume)
              ├─ Data DB
              ├─ model-snapshot.json
              └─ governance-snapshots/
```

### 5.1 模块边界

| 模块 | 职责 |
|---|---|
| `config` | 环境变量解析、默认值、生产校验、配置对象 |
| `api` | FastAPI 应用、依赖注入、鉴权、限流、错误映射、请求上下文 |
| `protocols` | OpenAI/Responses/Anthropic/Gemini/Ollama/Azure 双向转换 |
| `provider/openrouter` | 上游请求、错误分类、SSE 解析、probe |
| `models` | 模型注册表、刷新、中国区过滤、能力与价格 |
| `scheduling` | 自动路由、评分规则、解释、灰度桶 |
| `fallback` | 429/403/timeout 切换、冷却、切换审计 |
| `sessions` | 会话续接、去重、归档、恢复、清理 |
| `quota` | 按 API Key/日/模型额度、请求窗口、原子增量 |
| `policy` | DEFAULT → TENANT → USER → API_KEY 继承 |
| `auth` | 用户、API Key、BCrypt、角色、过期/吊销 |
| `admin` | 管理 API、审计记录 |
| `traffic` | 日/小时/细分流量与 token/cost/latency |
| `governance` | 保留策略、清理、快照、CSV/JSONL、本地/S3 归档 |
| `analytics` | 容量预测、小时模型、阈值校准、实验与计划 |
| `metrics` | Prometheus 指标、应用内告警 |
| `jobs` | 刷新、探针、会话清理、治理快照、归档验证、实验计划 |
| `db` | 迁移器、Repository、事务、SQLite/PostgreSQL 方言适配 |

每个模块只能通过明确的 service/repository 接口调用其他模块，禁止路由层直接写 SQL 或直接拼装上游请求。

---

## 6. 技术栈与依赖策略

| 能力 | 选择 | 说明 |
|---|---|---|
| 运行时 | Python 3.11+ | 本机 3.13；`pyproject.toml` 声明 `requires-python = ">=3.11"` |
| HTTP | FastAPI + Uvicorn | ASGI 单端口，`StreamingResponse` 保留 SSE |
| 语言 | Python typing + mypy（可选） | 公共接口和领域对象完整类型标注 |
| 校验 | Pydantic v2 + pydantic-settings | 请求、响应、配置和环境变量 |
| 日志 | 标准库 logging JSON formatter | 脱敏 Authorization/API Key，输出 requestId |
| HTTP 上游 | httpx.AsyncClient | 异步连接池、超时、流式 SSE、`aclose` 清理 |
| SQL 访问 | SQLAlchemy 2 Core + sqlite3 + psycopg[binary] | 显式 SQL 和事务，避免重型 ORM |
| 数据库迁移 | 编号 Python/SQL migration | 启动加锁顺序执行，写入 `schema_migrations` |
| 密码 | bcrypt | 兼容旧系统 `$2a$` BCrypt 哈希 |
| API Key | hashlib SHA-256 | 与旧系统 `key_hash` 兼容，禁止明文落库 |
| 指标 | prometheus-client | 输出 `/actuator/prometheus` |
| 调度任务 | asyncio task + DB lease | 不依赖 JVM，支持多实例租约和优雅停机 |
| S3 | boto3（线程池执行） | 治理归档、校验；也保留本地目录模式 |
| 测试 | pytest + pytest-asyncio + httpx ASGITransport | 单元、SQLite/PostgreSQL 集成、黄金契约测试 |
| 进程 | 单 Uvicorn worker | WorkBuddy 单端口；多实例靠独立实例 + PostgreSQL 协调 |

依赖原则：

- 生产依赖锁定在 `requirements.txt`，开发依赖在 `requirements-dev.txt`；CI 使用固定版本安装。
- 阶段 0 验证 WorkBuddy 能否安装 `bcrypt`、`psycopg[binary]` 等 wheel；SQLite 使用 Python 标准库，无额外编译依赖。
- 如平台无法安装 PostgreSQL 驱动 wheel，阶段 0 先以持久化 SQLite 单实例上线，生产多实例再切换托管 PostgreSQL；不得在运行时动态安装依赖。
- 所有第三方依赖通过 `pip install --no-cache-dir -r requirements.txt` 安装。

---

## 7. 仓库结构与发布边界

推荐目录：

```text
openrouterZhoZhuan/                 # 旧 Java 服务与运维资产继续保留
  pom.xml                           # 不进入 WorkBuddy 发布根目录
  src/                              # 旧 Java 源码，作为行为基准
  workbuddy-relay/                  # ★ WorkBuddy 独立发布根目录
    pyproject.toml
    requirements.txt
    requirements-dev.txt
    .env.example
    app/
      __init__.py
      __main__.py
      main.py
      config.py
      logging_config.py
      errors.py
      db.py
      migrations.py
      api/
      protocols/
      provider/openrouter/
      models/
      scheduling/
      fallback/
      sessions/
      quota/
      policy/
      auth/
      admin/
      traffic/
      governance/
      analytics/
      metrics/
      jobs/
    tests/
      unit/
      integration/
      contract/
      fixtures/
    ops/
      Dockerfile                      # 可选，非 WorkBuddy 必需
      smoke-production.ps1
    README.md
```

发布规则：

1. WorkBuddy 项目根目录指向 `workbuddy-relay/`。
2. 如果 WorkBuddy 只能发布整个仓库根目录，则创建新的 `workbuddy` 分支/仓库，只包含 `workbuddy-relay/` 内容，不能携带 `pom.xml`。
3. 重写完成前不移动、不删除旧 Java 项目；切换完成后由单独提交归档旧目录。
4. 新版 README 必须写明本地启动、环境变量、数据库、健康检查和 WorkBuddy 发布步骤。
5. 阶段 0 建立新目录后，更新根 README 指向本文；切换完成后再更新根 `AGENTS.md`。

---

## 8. 对外 API 与行为契约

旧系统所有 Controller、Java DTO 和 362 项自动化测试是接口契约来源。新版必须逐项建立黄金用例，不允许只按名称实现。

行为基准文档：

- [README](README.md)（仓库根 README）
- [主流客户端连接与首次运行向导](ops/operations/client-compatibility.md)
- [生产上线检查清单](ops/operations/production-readiness.md)
- [治理快照、可视化与归档](ops/operations/governance-snapshots.md)

### 8.1 协议入口矩阵

| 协议 | 关键路径 | 行为 |
|---|---|---|
| OpenAI Chat | `POST /v1/chat/completions` | 非流式与原生 SSE，首个增量前允许切换 |
| OpenAI Responses | `POST /v1/responses` | 兼容事件 SSE，支持 `previous_response_id` 会话 |
| OpenAI Legacy | `POST /v1/completions` | 兼容响应/合成 SSE |
| Azure OpenAI 别名 | `/openai/deployments/{deployment}/...` | deployment 可作为模型名 |
| Anthropic Messages | `POST /v1/messages` | `x-api-key`/Bearer，兼容事件 SSE |
| Gemini | `/v1beta/models`、`:generateContent`、`:streamGenerateContent` | `x-goog-api-key`/`?key=`/Bearer |
| Ollama | `/api/tags`、`/api/version`、`/api/ps`、`/api/show`、`/api/chat`、`/api/generate` | NDJSON，回环匿名仅在显式配置时允许 |

兼容流式第一版保持旧系统行为：

- OpenAI Chat：原生增量透传。
- Responses/Anthropic/Gemini/Legacy/Ollama：先完整读取上游响应，再合成目标协议流式事件；文档明确首字延迟限制。
- 后续如需逐 token 透传，作为独立增强项并更新本文和客户端兼容文档。

### 8.2 鉴权契约

必须兼容以下凭据来源，优先级从高到低：

1. `Authorization: Bearer <key>`
2. `x-api-key`
3. `api-key`
4. `x-goog-api-key`
5. `x-relay-api-key`
6. 查询参数 `key`
7. 仅在 `RELAY_COMPAT_ANONYMOUS_LOOPBACK=true` 且真实回环客户端访问 `/api/**` 时使用本地兼容令牌

规则：

- 新签发 API Key 仍使用 `ork_` + 随机令牌格式；数据库只存 SHA-256 哈希，保留前 16 位 `prefix` 便于后台展示。
- API Key 支持启用/停用、过期时间、单 Key RPM。
- 用户密码使用 bcrypt；新版必须能验证旧库中的 `$2a$` 哈希。
- 普通用户不能访问 `/v1/admin/**`；角色由首个符合 `RELAY_ADMIN_USERNAME` 的注册用户获得。
- 生产默认关闭匿名回环。

### 8.3 统一行为不变量

- 自动路由先按文本/视觉分类，再按 `reasoning`、`tools`、上下文长度、优先级、健康度、额度、流量画像筛选；模型能力以 `architecture.input_modalities` 与 `supported_parameters` 为准，不硬编码。
- `chinaAvailable=false` 的模型在刷新、列表、路由、显式指定和兼容入口全部不可用。
- 上游 429、区域 403、超时、连接失败优先切换同池备用模型；4xx 参数错误不切换。
- 429 模型进入冷却并持久化；每日刷新保留冷却状态和历史信息。
- 所有聊天响应尽量在 JSON 中返回 `x_relay`（不是 HTTP 响应头）：`session_id`、`model_pool`、`model_used`、`upstream_model`、`switched`、`translated`、`quota_used`、`quota_limit`。
- 会话续接支持只发新消息和重发完整历史去重；读取归档会话透明恢复。
- 额度记账使用“日期 + API Key + 模型”自然键，数据库原子增量，避免多实例重复或丢失。
- 错误响应要按协议返回 OpenAI error、Anthropic error、Gemini error 或 Ollama error 包装，不能全部返回同一种 JSON。
- Prometheus 指标名尽量保持 `relay_*` 及现有标签语义，便于复用 `ops/monitoring/alerts.yml` 和 Grafana Dashboard。

### 8.4 管理与运维入口分组

新版按以下分组逐项迁移，具体 DTO 字段以旧 Controller 和测试夹具为准：

| 分组 | 路径前缀 | 主要能力 |
|---|---|---|
| 用户与 Key | `/v1/auth/**` | 注册、登录、Key 创建/列表/吊销 |
| 模型 | `/v1/models/**` | 列表、状态、手动刷新 |
| 会话 | `/v1/sessions/**` | 创建、查询、列表 |
| 切换审计 | `/v1/switches/**` | 列表、分页过滤、统计 |
| 管理 Key | `/v1/admin/keys/**` | 查询、吊销、启用、过期、RPM |
| 管理模型 | `/v1/admin/models/**` | 启停、优先级、降级、冷却 |
| 管理配额 | `/v1/admin/quotas/**` | 查看、调整、重置 |
| 管理策略 | `/v1/admin/policies/**` | 多级策略 CRUD、有效策略 |
| 管理调度 | `/v1/admin/scheduling/**` | 七条规则、灰度、解释 |
| 管理审计/会话归档 | `/v1/admin/audit/**`、`/v1/admin/sessions/archived/**` | 分页、恢复、清理 |
| 告警/运维事件 | `/v1/admin/alerts`、`/v1/admin/operations/**` | 应用内告警、事件上报与汇总 |
| 治理 | `/v1/admin/governance/**` | 报表、清理、趋势、导出、快照、归档对象 |
| 容量/校准 | `/v1/admin/capacity/**`、`/v1/admin/calibration/**` | 日报/预测/小时模型、实验和计划 |
| 探针 | `/healthz`、`/actuator/health`、`/actuator/info`、`/actuator/metrics`、`/actuator/prometheus` | 健康、版本、Prometheus 指标 |

---

## 9. 数据模型与迁移策略

### 9.1 表清单

新版首版保留以下表名：

- 基础：`users`、`api_keys`、`models`、`sessions`、`archived_sessions`
- 调度与额度：`api_key_quotas`、`relay_policies`、`relay_scheduling_rules`
- 审计与流量：`management_audit`、`model_switches`、`model_traffic_daily`、`model_traffic_breakdown_daily`、`model_traffic_hourly`
- 运维：`operational_events`、`operational_metrics_daily`
- 治理：`governance_report_snapshots`、`governance_archive_objects`
- 校准：`calibration_experiments`、`calibration_experiment_metrics_daily`、`calibration_experiment_plans`
- 协调与限流：`relay_locks`、`relay_rate_limit_events`

### 9.2 数据库方言

| 数据类型 | PostgreSQL | SQLite | 说明 |
|---|---|---|---|
| 主键/外键 ID | `VARCHAR` | `TEXT` | 使用现有 32 位 hex/generated ID 风格 |
| 布尔 | `BOOLEAN` | `INTEGER 0/1` | Repository 转 boolean |
| 时间 | `BIGINT` epoch ms（阶段 1） | `BIGINT` epoch ms | 跨数据库一致，旧值在 ETL 中转换；后续可迁 `TIMESTAMPTZ` |
| 业务日期 | `VARCHAR(10)` `YYYY-MM-DD` | `VARCHAR(10)` `YYYY-MM-DD` | 按 `BUSINESS_TIMEZONE` 计算，旧 epoch 日期由 ETL 转换 |
| JSON | `JSONB` 或 `TEXT` | `TEXT` | 保留旧 JSON 字段名，不改变对外结构 |
| 大文本 | `TEXT` | `TEXT` | session messages、snapshot payload |

关键约定：

- 当前 Python 阶段 1 的 `timestamp` 列统一使用 `BIGINT` epoch milliseconds（SQLite/PostgreSQL 均相同），便于跨数据库查询和 ETL。
- 业务日期列使用 `YYYY-MM-DD` 字符串，按 `BUSINESS_TIMEZONE`（默认 `Asia/Shanghai`）计算；旧 SQLite 的 epoch 日期值在 ETL 中转换。
- 阶段 1 使用显式 Python migration `0001_initial`，记录 `schema_migrations(version, applied_at)`；后续 migration 继续使用编号函数，不依赖自动 DDL。
- 多实例启动时用 PostgreSQL advisory lock 串行执行 migration；SQLite 用文件锁 + transaction。
- 禁止用 ORM 自动同步表结构。

### 9.3 旧数据导入

导入脚本分两次执行：先只读导出，后写入新库并比对。

必须保留：

- `users.id/username/email/password_hash/role/tenant_id/enabled`
- `api_keys.id/key_hash/prefix/user_id/expires_at/enabled/rate_limit_rpm`
- `sessions` / `archived_sessions` 的 ID、消息 JSON、模型溯源、过期时间
- `api_key_quotas` 与 `model_switches` 的统计和幂等自然键
- 策略、模型控制、审计、治理快照、实验状态

可重建：

- `models` 可重新刷新，但应保留管理员优先级/禁用/冷却配置
- `model_snapshot.json` 可从上游重新拉取
- `governance-snapshots/` 文件按原始路径搬迁并重建/校验归档索引

导入后必须验证：

1. 每个源表行数与目标表一致（模型目录按策略随机过滤时要有预期差异说明）。
2. 用户密码任选 1 条验证登录；API Key 哈希任选 1 条验证鉴权。
3. 归档会话可按 ID 读取并自动恢复。
4. 旧审计和切换记录分页总数一致。
5. 额度当日值一致，跨时区边界用例通过。

---

## 10. 核心运行时设计

### 10.1 请求与流式生命周期

1. 生成 `requestId`，记录入口请求。
2. 鉴权、解析 Key/用户，先做 IP 限流，再按 Key 可选 RPM 限流。
3. 协议适配为内部 `ChatRequest`。
4. 读取或创建会话；加载历史、裁剪上下文。
5. 路由/调度选主模型和候选列表。
6. 获取共享上游并发槽位。
7. 调用 OpenRouter；成功则记录 usage、会话、流量、额度和 `x_relay`。
8. 429/403/timeout 按失败分类：429 标记冷却并按策略重试/切换；区域 403 记录切换并立即尝试备用；超时/5xx 切换。
9. 流式请求必须在第一个有效增量发出前允许切换；首个增量后禁止切换，只透传。
10. 响应结束后原子记账、更新会话和释放并发槽位；异常路径必须释放锁/槽位。

### 10.2 调度评分

保留七条内置规则及默认权重：

- `quota_usage`
- `health`
- `priority`
- `context_fit`
- `model_cost`
- `traffic_performance`
- `request_type`

实现时固定：

- 规则按 Key 稳定灰度桶分配基础/灰度权重。
- 解释接口返回与旧版相同的关键字段：`eligible`、`exclusionReason`、`totalScore`、各规则原始/截断分和贡献。
- 缓存 15 秒可在环境变量中调整。
- 调度结果不可在日志中泄露完整 API Key。

### 10.3 并发与多实例协调

- `relay_locks` 保存短租约：任务名称、owner、过期时间。
- 上游并发、会话写、限流计数更新和后台任务通过租约串行化。
- 租约必须支持心跳续期，异常退出后过期接管。
- 单实例 SQLite 也复用同一 Repository 接口，不另写分支逻辑。

### 10.4 会话与内容边界

- `sessions.messages_json` 顺序保存 `role/content/reasoning/tool_calls/model/upstream_model` 等字段。
- 客户端重发完整历史时做尾部匹配去重，不用“总是以客户端为准”覆盖旧模型溯源。
- 超过 `RELAY_SESSION_ARCHIVE_AFTER_DAYS` 的未过期会话转入 `archived_sessions`；保留旧 ID。
- 读取归档会话时返回统一 API 结构；续聊时先恢复主表再写入。
- 上下文裁剪保留最近消息并生成简洁历史摘要，不能丢弃 system 约束。

### 10.5 治理、统计和校准迁移顺序

先迁移事实记录（审计、切换、流量、额度、事件、指标），再迁移查询、导出和治理清理，最后迁移快照归档、容量预测和校准实验。所有后台任务必须使用分布式租约，任务失败写 `operational_events` 并通过指标暴露。

---

## 11. 配置映射

新版只通过环境变量读取配置；本地可使用 `.env`，仓库禁止提交真实值。

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `PORT` | `8080` | WorkBuddy/容器单端口 |
| `NODE_ENV` | `development` | `production` 启用生产校验 |
| `OPENROUTER_API_KEY` | 无 | 上游 Key，生产必填 |
| `OPENROUTER_BASE_URL` | `https://openrouter.ai/api/v1` | 上游地址 |
| `RELAY_ADMIN_USERNAME` | 无 | 首个 ADMIN 用户名，生产必填 |
| `DATABASE_URL` | 无 | PostgreSQL 连接串；存在时优先 PostgreSQL |
| `DATA_DIR` | `./data` | SQLite/本地快照/本地归档根目录 |
| `RELAY_RUNTIME_MODE` | `development` | `development`/`production` 配置校验 |
| `RELAY_RATE_LIMIT_IP_RPM` | `20` | 单出口 IP 一分钟窗口 |
| `RELAY_RATE_LIMIT_GLOBAL_RPM` | `500` | 全局一分钟窗口 |
| `RELAY_COMPAT_ANONYMOUS_LOOPBACK` | `false` | 本机 Ollama 匿名回环，生产禁止开启 |
| `RELAY_COMPAT_LOCAL_TOKEN` | 空 | 本地兼容令牌，可空 |
| `RELAY_COMPAT_AUTO_ROUTE_UNKNOWN_MODELS` | `true` | 未知模型名自动路由 |
| `RELAY_GOVERNANCE_ARCHIVE_MODE` | `local` | `local` 或 `s3`；生产禁止 `none` |
| `GOVERNANCE_S3_ENDPOINT` / `REGION` / `BUCKET` / `PREFIX` | 空 | S3 归档 |
| `GOVERNANCE_S3_ACCESS_KEY` / `SECRET_KEY` / `SESSION_TOKEN` | 空 | 仅注入 Secret |
| `RELAY_UPSTREAM_MAX_CONCURRENCY` | `4` | 全实例共享上游并发 |
| `RELAY_UPSTREAM_QUEUE_WAIT_MS` | `200` | 等待共享上游槽位超时 |
| `RELAY_COORDINATION_LEASE_MS` | `30000` | 后台任务/短租约 TTL |
| `RELAY_UPSTREAM_SLOT_LEASE_MS` | `360000` | 上游请求槽位租约 TTL |
| `RELAY_SESSION_ARCHIVE_AFTER_DAYS` | `7` | 未过期会话转入归档阈值 |
| `RELAY_HEALTH_PROBE_INTERVAL_SECONDS` | `300` | 模型健康探测周期 |
| `RELAY_STREAM_TIMEOUT_MS` | `300000` | 流式总超时 |
| `RELAY_UPSTREAM_READ_TIMEOUT_MS` | `300000` | 上游读超时 |
| `BUSINESS_TIMEZONE` | `Asia/Shanghai` | 日额度/流量日期边界 |
| `TRUST_PROXY` | `false` | 是否信任平台代理转发头 |
| `TRUSTED_PROXY_CIDRS` | 空 | 可信代理网段列表，禁止信任任意公网来源 |
| `LOG_LEVEL` | `info` | 日志级别 |

其余会话、限流、调度、告警、治理和校准细项按旧 `application.properties` 的语义 1:1 映射为 `RELAY_*`，在阶段 1 生成完整配置表并放入新版 README。

生产校验规则与旧版一致：缺少真实上游 Key、管理员用户名、数据库凭据、有效归档目标或开启匿名回环时拒绝启动。启动日志只输出配置名和布尔状态，不输出 Secret。

---

## 12. WorkBuddy 部署方案

### 12.1 构建与启动

`workbuddy-relay/` 使用标准 Python 项目文件：

```toml
# pyproject.toml
[project]
name = "workbuddy-relay"
requires-python = ">=3.11"
dependencies = [
  "fastapi",
  "uvicorn[standard]",
  "httpx",
  "pydantic-settings",
  "SQLAlchemy",
  "psycopg[binary]",
  "bcrypt",
  "prometheus-client",
  "boto3"
]
```

```text
requirements.txt          # 生产依赖精确版本
requirements-dev.txt      # pytest / pytest-asyncio / ruff 等
app/__main__.py           # 读取 PORT 并启动 uvicorn
```

部署步骤：

1. 在 WorkBuddy 创建 Python 云应用，项目根目录指向 `workbuddy-relay/`。
2. 配置 Python 版本（优先 3.11–3.13 中平台支持的最高稳定版本；若平台版本受限，先在阶段 0 记录并回写本文）。
3. 安装命令：`python -m pip install --no-cache-dir -r requirements.txt`。
4. 启动命令：`python -m app`，内部按 `PORT` 启动 Uvicorn。
5. 服务只监听平台提供的 `PORT`，健康检查路径 `/healthz`。
6. 配置 Secret：`OPENROUTER_API_KEY`、`DATABASE_URL` 或持久化 `DATA_DIR`、`RELAY_ADMIN_USERNAME`、必要时 S3 凭据。
7. TLS、域名和边缘超时由 WorkBuddy 平台负责；如果平台传入 `X-Forwarded-*`，必须用 `TRUST_PROXY + TRUSTED_PROXY_CIDRS` 白名单解析，不能直接信任客户端头。
8. 先用 `/healthz` 和 `/v1/models` 验证，再运行真实聊天和流式测试。

### 12.2 存储选择决策

```text
是否有 WorkBuddy 持久化卷？
├─ 是 → 单实例可 DATA_DIR + SQLite；仍需每日备份
└─ 否 → 必须外部托管 PostgreSQL；SQLite 文件仅作为开发/临时模式
```

- WorkBuddy 若可能水平扩容，生产必须 PostgreSQL，禁止多实例共享一个 SQLite 文件。
- 本地归档目录必须位于持久化卷，否则使用 S3 兼容对象存储。
- 平台重启/重建会删除临时文件，不能把 `data/` 当成数据库。

---

## 13. 安全基线

- 生产环境缺失或占位 Secret 立即失败；启动日志、错误响应、审计详情均不打印明文 Key。
- API Key 仅保存 SHA-256 哈希；密码使用 bcrypt，校验使用恒定时间比较思路。
- 默认关闭匿名 Ollama 回环。
- 管理接口必须校验 ADMIN；WorkBuddy 单端口公网场景下建议进一步配置 `ADMIN_IP_ALLOWLIST` 或平台访问控制。
- 不暴露 `.env`、数据库文件、模型快照和本地归档到静态目录。
- `X-Forwarded-For` 只在可信代理来源下解析，限流取解析后的客户端 IP；客户端不能伪造绕过。
- 请求体设置上限，长文本/图片请求返回明确 413/400。
- 输出协议错误时隐藏内部堆栈和上游认证细节。
- 依赖使用固定版本 `requirements.txt`、`pip install --no-cache-dir -r requirements.txt` 和定期审计；禁止运行时安装依赖。

---

## 14. 测试与验收

### 14.1 测试分层

1. **单元测试**：调度评分、失败分类、协议转换、额度计算、日期边界、会话去重。
2. **Repository 集成测试**：SQLite 临时文件；PostgreSQL 使用 `TEST_DATABASE_URL`，CI 单独 job。
3. **契约测试**：用旧 Java 服务录制请求/响应夹具，通过 `httpx.ASGITransport` / Starlette `TestClient` 对比关键字段和错误码。
4. **上游模拟测试**：本地 mock OpenRouter，覆盖 200、429、403 region、504、断连、首包前失败、首包后断连和 SSE `[DONE]`。
5. **端到端冒烟**：旧 Jar/新 Python 进程 + 模拟上游 + 真实 SQLite/PostgreSQL。
6. **负载/泄漏测试**：并发 50 请求、连续 1000 次短请求、100 个流式连接，检查内存、锁、连接池和退出清理。

### 14.2 核心验收清单

- [ ] `/healthz` 返回 `UP`；`/actuator/info` 版本与部署版本一致。
- [ ] 配置缺失/占位值/匿名回环/归档 `none` 在 production 模式拒绝启动。
- [ ] 注册、登录、Key 创建、过期、吊销、普通用户 403 边界通过。
- [ ] `/v1/models` 和 `/v1/models/status` 不包含 `chinaAvailable=false`。
- [ ] 模型刷新后列表非空，模型价格、上下文、能力字段正确。
- [ ] 非流式聊天返回正文与 `x_relay` 额度。
- [ ] OpenAI SSE 逐增量返回，最终含 `[DONE]`，首包前失败能切换。
- [ ] 429 进入冷却；区域 403 自动切换；超时/连接失败切换；4xx 参数错误不切换。
- [ ] `/v1/switches`、分页和统计与审计一致，普通用户只能看到自己的记录。
- [ ] 会话续接、完整历史去重、归档读取和自动恢复通过。
- [ ] Responses/Anthropic/Gemini/Ollama/Azure 的成功和错误包装夹具通过。
- [ ] 治理快照归档到本地或 S3，SHA-256、verify、restore-verify 通过。
- [ ] Prometheus 指标、告警、管理告警接口正常。
- [ ] 旧数据 ETL 后用户、Key、会话、额度、审计行数一致。
- [ ] WorkBuddy 上 SSE 60 秒长连接不被边缘代理缓冲；300 秒超时配置可按平台能力调整。

### 14.3 性能与稳定性底线

- 空闲进程内存目标不超过 200 MiB（不含大日志/依赖缓存）。
- 非流式请求额外开销（不含上游）目标 P95 小于 100 ms。
- 流式首字节只增加协议解析开销，不在应用层等待完整响应。
- 并发槽位、数据库连接、定时器、httpx 流和 asyncio 任务在所有成功/失败路径释放。
- 进程收到 `SIGTERM` 后停止接新请求、等待在途最多 30 秒并释放数据库连接。

---

## 15. 分批实施计划

以下工期为单人估算，阶段可按实际平台探测结果调整；每阶段必须先过验收再进入下一阶段。

### 阶段 0：平台探测与骨架（约 1–2 天；脚手架已完成，WorkBuddy 现场探测待执行）

交付：

- `workbuddy-relay/` 空骨架、`pyproject.toml`、`requirements.txt`、FastAPI、Uvicorn、Pydantic、pytest。
- `/healthz`、`/actuator/info`、结构化日志和优雅退出。
- 部署到 WorkBuddy 的 hello/SSE 探测实例，记录 Python 版本、端口、SSE 和持久化结果。
- 确认 PostgreSQL 或持久化卷方案。

退出条件：WorkBuddy 上可访问健康检查；60 秒 SSE 探测成功；发布根目录无 Maven/Java 文件。

### 阶段 1：核心网关 MVP（约 3–5 天；首轮垂直切片已落地，继续补管理/协议与集成测试）

交付：

- 配置校验、DB migration、auth、API Key、额度、限流。
- 模型刷新/中国区过滤/健康探针。
- `POST /v1/chat/completions` 非流式、原生 SSE。
- 调度基础规则、候选排序、失败切换、`x_relay`。
- 会话持久化、上下文裁剪、基础管理模型/Key 接口。
- `/actuator/prometheus` 基础指标。

退出条件：OpenAI 兼容客户端真实完成 1 次非流式和 1 次流式请求；模拟 403/429/timeout 切换通过；WorkBuddy 上实际可访问。

### 阶段 2：多协议兼容（约 2–4 天）

交付：

- OpenAI Responses/Legacy/Azure、Anthropic Messages、Gemini、Ollama 全部路由和错误包装。
- 协议流式合成为第一版，契约测试覆盖。
- `previous_response_id`、工具调用、图片/system 字段最小兼容。

退出条件：每个协议至少 1 个成功夹具、1 个错误夹具、1 条流式/非流式测试通过。

### 阶段 3：管理、审计与治理（约 3–5 天）

交付：

- 管理 Key/模型/配额/策略/调度/审计/会话归档全接口。
- 切换审计分页/统计。
- 应用内告警、运维事件、治理报表/清理/导出、快照本地/S3 归档。
- Prometheus 告警规则和 Grafana 可继续复用（必要时更新 scrape target）。

退出条件：普通用户/管理员权限矩阵、审计写入、归档 verify/restore-verify 全部通过。

### 阶段 4：分析、容量与校准（约 3–5 天）

交付：

- 日/小时流量、token/cost/latency、容量报告与预测。
- 治理趋势、小时区间校准。
- 阈值校准、CANARY/OBSERVATION 实验、计划、停止守卫、对比和 SVG 复盘。
- 失败事件、指标和保留策略任务。

退出条件：统计/预测/实验状态机与旧测试矩阵对齐；后台任务租约互斥测试通过。

### 阶段 5：数据迁移与切换（约 1–2 天）

交付：

- 旧 SQLite/PostgreSQL 只读导出与 ETL 脚本。
- 目标库导入、行数/哈希/登录/Key/会话比对报告。
- 新版真实冒烟报告、性能与内存观察。
- 切换、回滚操作手册；旧 Java 服务只读保留一个观察周期。

退出条件：生产清单全部勾选，真实上游冒烟通过，回滚演练完成。

---

## 16. 数据迁移与上线切换

### 16.1 切换前

1. 停止旧服务写入，执行数据库备份并记录校验和。
2. 导出旧表行数与关键字段摘要。
3. 在隔离环境启动新版，导入旧数据。
4. 对比行数、关键 ID、时间边界、用户登录、API Key 鉴权、会话访问、额度和审计。
5. 新旧各取一个测试 Key，对模拟上游执行非流式/流式/切换冒烟。
6. 逐项核对生产配置：真实上游 Key、数据库、归档目标、TLS、监控接收人、管理员权限。

### 16.2 切换

- 先将 WorkBuddy 域名/Base URL 指向新版，保留旧 Java 服务可回退。
- 观察 `/healthz`、`/actuator/prometheus`、429 率、切换率、延迟、内存、数据库连接和归档状态至少一个观察窗口。
- 禁止新旧服务同时向同一数据库双写；如需灰度，按独立数据库或只读流量分流。

### 16.3 回滚

- 新版切换失败：切回旧入口和旧库备份；不覆盖旧库。
- 新版已产生新数据：先停新版，导出增量/备份，再决定是否回导入旧库；禁止直接覆盖目标库。
- 每次切换记录版本、时间、数据库备份位置、责任人、回滚地址，不记录 Secret。

---

## 17. 风险与应对

| 风险 | 影响 | 应对 |
|---|---|---|
| WorkBuddy 无持久磁盘 | SQLite/本地归档重启丢失 | 阶段 0 探测；生产强制 PostgreSQL + S3 或持久卷 |
| 平台 SSE 缓冲/超时 | 流式客户端长时间无响应 | 阶段 0 做 60 秒 SSE 探测；按平台限制调整超时并在文档声明 |
| Python wheel 无法安装 | 依赖安装失败 | 阶段 0 验证 bcrypt/psycopg 等 wheel；SQLite 用标准库，必要时仅部署纯 Python 核心依赖 |
| 旧业务逻辑面大 | 一次性重写不可控 | 按阶段 0–5，旧 Java 服务作为 oracle，黄金契约测试驱动 |
| 时间/日期语义不一致 | 日额度和流量跨日错账 | SQLite 保留 epoch ms，PostgreSQL 用 date/timestamptz，统一 `BUSINESS_TIMEZONE` 并做跨零点测试 |
| `X-Forwarded-For` 伪造 | 绕过 IP 限流/匿名回环 | 代理白名单 + 覆盖转发头 + 生产匿名回环 false |
| 管理接口暴露 | 越权操作 | ADMIN 鉴权 + 管理网/allowlist + 不公开 Actuator 敏感端点 |
| 429 重试阻塞 | 请求延迟大 | 429 首次退避后切换候选，设置总超时和取消信号，记录切换审计 |
| 迁移丢会话/Key | 用户无法继续使用 | 导入前备份、保留 ID/哈希/JSON、双遍比对、用真实登录/Key 验证 |
| 多实例共享 SQLite | 数据损坏/锁冲突 | 多实例强制 PostgreSQL，单实例 SQLite 文件锁和健康检查 |
| 依赖漂移 | 构建不可复现 | 精确版本 `requirements.txt` + CI 测试，禁止运行时安装依赖 |

---

## 18. 重写完成定义（Definition of Done）

只有同时满足以下条件才允许将新版标记为完成并从 WorkBuddy 替换旧服务：

- WorkBuddy 发布根目录只包含 Python 应用，无 Java/Maven/Gradle 文件。
- 阶段 0–5 交付物全部完成，`python -m compileall app`、`pytest`、`pytest tests/contract` 全部通过。
- 362 项旧行为对应的黄金用例已映射为新测试；未迁移项必须在文档中明确列为非目标，不得静默缺失。
- 真实上游非流式、流式 `[DONE]`、`x_relay` 额度、模型刷新、429/403/timeout 切换全部在目标环境实测通过。
- 生产数据库、TLS、管理接口隔离、监控告警接收人、治理归档目标全部验证。
- 旧数据 ETL 验证通过，回滚方案演练通过。
- 新 README/部署文档/配置表/运维 Runbook 完整，且不会暴露任何 Secret。
- 切换完成后保留旧服务只读观察窗口，确认无数据丢失和协议回归。

---

## 19. 恢复工作时首先执行的任务

1. 新建 `workbuddy-relay/` 并搭建 Python + FastAPI + Uvicorn + pytest 骨架。
2. 在 WorkBuddy 发布一个最小单端口探测应用，确认 Python 版本、`PORT`、`/healthz`、SSE 和持久化能力。
3. 记录探测结果，更新本文“阶段 0 确认项”后再选择 PostgreSQL 或 SQLite 配置路径。
4. 先实现 `auth + models refresh + OpenAI chat non-stream + SQLite/PostgreSQL repository`，不要先从管理报表或校准实验开始。
5. 每完成一个模块，先把旧 Java 测试/行为转成契约用例，再提交实现。

> 本文是 WorkBuddy 重写的唯一执行基线。实际平台探测结果、范围变更、语言/依赖调整必须先回写本文件，再修改代码。