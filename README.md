# OpenRouter Free Model API Relay Service

基于 Spring Boot 3.2 的 OpenRouter 免费模型 API 中转服务。核心聊天链路、调度、限流、持久化、会话管理、流式输出、多实例共享协调、差异化配额调度与监控告警均已完成。

## 已实现能力

- 统一入口：`POST /v1/chat/completions`
- 流式输出：支持 `stream=true` 的 OpenAI 兼容 SSE 增量透传，首个增量前失败自动切换，增量附带 `x_relay`，结束时记录配额与会话内容
- 用户认证与 API Key 鉴权：`POST /v1/auth/register`、`POST /v1/auth/login`；Key 支持分页列表、创建时设置过期与单 Key RPM、用户自助吊销，以及认证阶段过期/停用校验
- 管理员 Key 运维：`GET /v1/admin/keys`、详情、吊销/启用、过期时间调整、单 Key 限流调整
- 管理员模型与额度治理：模型禁用/启用、优先级调整/手动降级、手动冷却/清除；查看 API Key 当日额度明细、调整日额度/请求窗口并可重置当日用量
- 管理操作审计：记录操作者、Key、动作、目标与 JSON 详情；`GET /v1/admin/audit` 支持按操作者、动作、目标类型分页过滤
- 模型列表与健康状态：`GET /v1/models`、`GET /v1/models/status`
- 会话管理：`POST /v1/sessions`、`GET /v1/sessions`、`GET /v1/sessions/{session_id}`，会话持久化到 SQLite；长期未活跃但未过期会话按批归档到冷表，仍可按 ID 读取，续聊时自动恢复到主表，过期主表与归档记录定时清理
- 归档运维：管理员可分页查询归档列表/详情/统计，使用 `POST /v1/admin/sessions/archived/{id}/restore` 手动恢复，使用 `POST /v1/admin/sessions/archived/cleanup` 以 dry-run 或实际模式按截止时间清理归档会话
- 跨模型会话续接：传入 `session_id` 自动加载并合并主表或归档历史；客户端可只发新消息，也可重发完整历史并自动去重。自动路由、指定模型、流式和非流式入口统一保存用户消息、助手正文与最终实际模型
- 消息级模型溯源：每条新产生的助手消息记录 `model`（中转实际选用模型）与 `upstream_model`（上游返回模型），覆盖非流式、流式、自动路由回退和视觉翻译；客户端重发无溯源完整历史时保留服务端旧溯源
- 模型自动路由：文本/视觉自动识别，并按 `reasoning`、`tools` 与 `architecture.input_modalities` 过滤能力
- 可插拔调度评分：保留原 `SchedulerStrategy` 接口，通过上下文感知评分规则综合额度、健康、优先级、上下文贴合度、模型成本和工具请求类型
- 调度上下文：自动路由读取 `tools`、`stream`、`max_tokens` 与 token 估算；模型快照解析 OpenRouter `pricing.prompt/completion` 并在模型接口暴露 `inputCost/outputCost`
- 差异化配额与调度：支持 `DEFAULT → TENANT → USER → API_KEY` 策略继承；可配置 API Key 合计日额度、请求窗口、自动路由优先级上限和调度权重
- 策略管理：仅 `ADMIN` 可访问策略 CRUD、有效策略查询和用户租户分配接口；配置 `RELAY_ADMIN_USERNAME` 后注册指定用户名即可获得管理员角色
- 额度与健康调度：按 API Key 跨模型合计检查日额度和请求窗口，按模型健康分、优先级、模型用量和请求权重选择模型，并排除 429 冷却中的模型
- 无缝切换：上游 429、区域 403、超时等失败自动切换到同池备选模型，429 冷却状态持久化并随每日刷新保留
- 切换审计与统计：`GET /v1/switches` 保留最近 1000 条列表，`GET /v1/switches/page` 支持多条件过滤和分页，`GET /v1/switches/stats` 返回原因/状态/模型/上游状态分布及重试退避汇总；记录调用方、上游错误、原始状态和退避信息，普通用户仅可查询本人记录
- 每日模型刷新：`POST /v1/models/refresh`，并支持定时拉取 OpenRouter 免费模型
- 模型健康探测：定时探测并更新健康状态
- 上下文裁剪：保留最近消息、追加历史摘要，避免切换后上下文丢失
- 多实例协调：数据库租约锁统一协调会话串行、上游总并发和后台任务；同一维护任务仅由一个实例执行，租约支持心跳续期和异常退出后的过期接管
- 入口流量控制：`RateLimitStrategy` 可插拔，默认使用共享数据库的一分钟滑动窗口；先按出口 IP 限流，再按 API Key 独立 RPM 限流，多实例合计生效
- 上游并发控制：聊天请求通过共享并发槽位限制全实例同时访问上游的请求数，默认全实例合计最大并发 4
- 额度原子记账：确定性主键、自然键唯一约束和数据库原子增量更新，避免多实例丢账或生成重复记录
- 健康检查与指标：`GET /healthz`、`/actuator/metrics`、`/actuator/prometheus`，使用 `micrometer-registry-prometheus` 暴露入口、聊天结果、上游尝试、限流、429 冷却、切换原因与共享并发指标
- 阈值告警：应用内滚动窗口评估队列拒绝率、入口 429 率、上游 429 率、模型切换率和上游错误率，支持最小样本抑制、状态切换日志和 `GET /v1/admin/alerts` 管理员查询
- 多实例监控资产：`ops/monitoring` 提供 Prometheus 抓取配置、8 条告警规则、12 面板 Grafana Dashboard 与部署说明
- 部署与容量治理：多阶段 JDK 21 Dockerfile、Relay + PostgreSQL Compose、优雅停机、连接池配置、PostgreSQL/SQLite 备份恢复脚本、容量规划与告警 Runbook

## 策略与配额管理

策略按 `DEFAULT → TENANT → USER → API_KEY` 顺序继承，空字段继续继承，`0` 表示不限制。支持的字段：

- `dailyTokenLimit`：API Key 当日跨模型合计 token 上限
- `requestWindowLimit`：API Key 当日跨模型合计请求上限
- `schedulingPriorityLimit`：自动路由与回退候选允许的最大模型优先级数值，默认 `0`
- `schedulingWeight`：调度权重乘数，范围 `0.1` 到 `100.0`
- `enabled`：禁用后忽略该策略并继续继承上层

管理员接口：

- `GET /v1/admin/policies`
- `GET /v1/admin/policies/{scopeType}/{scopeId}`
- `PUT /v1/admin/policies/{scopeType}/{scopeId}`
- `DELETE /v1/admin/policies/{scopeType}/{scopeId}`
- `GET /v1/admin/policies/effective/{apiKeyId}`
- `PUT /v1/admin/users/{userId}/tenant`

`scopeType` 支持 `DEFAULT`、`TENANT`、`USER`、`API_KEY`；`DEFAULT` 的 `scopeId` 会被归一化为 `*`。策略在每个实例缓存 15 秒，本实例更新后立即生效，其他实例最多延迟 15 秒。

## 切换审计查询

- `GET /v1/switches`：兼容旧列表结构，最多返回最近 1000 条；普通用户仅返回本人记录，管理员可查看全部。
- `GET /v1/switches/page`：分页查询，默认 `page=0&size=20`，`size` 上限 100。
- `GET /v1/switches/stats`：按与分页接口相同的过滤条件返回聚合统计。

支持的过滤参数：`sessionId`、`fromModel`、`toModel`、`reason`、`status`、`userId`、`apiKeyId`、`upstreamStatus`、`from`、`to`。`from`/`to` 使用 ISO-8601 本地日期时间（例如 `2026-12-20T10:00:00`），格式错误或 `from > to` 返回 400。

切换记录字段：`id`、`time`、`sessionId`、`fromModel`、`toModel`、`reason`、`status`、`userId`、`apiKeyId`、`upstreamStatus`、`errorType`、`errorMessage`、`backoffMillis`、`retryCount`。统计字段：`total`、`totalRetries`、`totalBackoffMillis`、`averageBackoffMillis`、`firstSwitchAt`、`lastSwitchAt`、`byReason`、`byStatus`、`byFromModel`、`byToModel`、`byUpstreamStatus`。

## 部署与运维

- Docker/Compose：`ops/docker/Dockerfile`、`docker-compose.yml`、`.env.example`。
- 运维入口：`ops/operations/README.md`。
- 部署与滚动升级：`ops/operations/deployment.md`。
- 容量规划：`ops/operations/capacity-planning.md`。
- 告警处置：`ops/operations/alert-runbook.md`。
- 备份恢复：`ops/scripts/backup-postgres.sh`、`restore-postgres.sh`；本地 SQLite 使用 `backup-sqlite.ps1`、`restore-sqlite.ps1`。

Compose 快速启动：

```powershell
cd ops/docker
Copy-Item .env.example .env
# 编辑 .env 中的 OPENROUTER_API_KEY 和数据库密码
docker compose up -d --build
Invoke-RestMethod http://localhost:8080/healthz
```
## 监控告警与多实例看板

- Prometheus 抓取：`ops/monitoring/prometheus.yml`，抓取各实例 `/actuator/prometheus`，自动保留 `instance` 标签供聚合。
- 告警规则：`ops/monitoring/alerts.yml`，覆盖队列拒绝率、入口 429 率、上游 429 冷却率、模型切换率、上游错误率、队列饱和、实例不可抓取和应用内告警激活。
- Grafana Dashboard：`ops/monitoring/grafana-dashboard.json`，共 12 个面板，按实例、模型和切换原因聚合多实例指标。
- 应用内告警通过 `relay.alert.rate{alert}`、`relay.alert.active{alert}` 输出；默认使用 5 分钟滚动窗口、60 秒评估周期和最少 5 个样本。
- 详细部署步骤与阈值配置参见 `ops/monitoring/README.md`。
## 运行

### 单实例（默认 SQLite）

1. 配置 OpenRouter 上游 Key，可选配置管理员用户名：

```powershell
$env:OPENROUTER_API_KEY="your-openrouter-key"
$env:RELAY_ADMIN_USERNAME="admin"
```

2. 使用项目 Wrapper 启动服务：

```powershell
.\mvnw.cmd spring-boot:run
```

默认监听 `8080`，SQLite 数据文件位于 `data/relay.db`。Wrapper 会固定使用 IntelliJ 捆绑 JDK 21，无需本机额外安装 Maven。管理员用户名仅在使用该用户名注册时授予 `ADMIN` 角色。

### 多实例（共享 PostgreSQL）

```powershell
$env:OPENROUTER_API_KEY="your-openrouter-key"
$env:SPRING_PROFILES_ACTIVE="postgres"
$env:RELAY_DATABASE_URL="jdbc:postgresql://db-host:5432/openrouter_relay"
$env:RELAY_DATABASE_USERNAME="openrouter"
$env:RELAY_DATABASE_PASSWORD="your-password"
.\mvnw.cmd spring-boot:run
```

所有实例必须连接同一个 PostgreSQL 数据库。首次使用全新库时，建议先启动一个实例完成 Hibernate 建表，再启动其余实例。会话、额度、策略、429 冷却、切换审计、限流事件和协调租约均由共享数据库维护。

## 测试

```powershell
.\mvnw.cmd clean test
```

当前自动化测试 **170 项，0 失败，0 错误**，覆盖跨实例租约互斥与续期、会话串行、上游共享并发、共享 IP/Key 限流、任务单实例执行、并发额度原子记账、策略继承/失效、管理员鉴权、可插拔调度评分、上下文/成本/工具类型评分、策略化额度窗口、滚动窗口告警、Prometheus 端点、归档列表/恢复/清理、消息级模型溯源、API Key 生命周期、管理审计、模型控制、额度调整和切换审计过滤分页统计链路。

## 目录结构

- `adapter`：OpenRouter 上游适配层
- `api`：统一 REST 接口、DTO、限流拦截器与管理接口
- `auth`：用户与 API Key 注册、校验、过期、吊销与 Key 管理
- `audit`：管理操作审计落库与过滤查询
- `coordination`：数据库租约锁、任务租约与协调记录清理
- `config`：配置属性与 Spring Bean 装配
- `error`：上游错误分类
- `model`：模型注册表、模型元数据、默认目录、能力检测、上下文裁剪
- `policy`：多级配额与调度策略、策略解析和缓存
- `quota`：按 API Key 的额度账本
- `refresh`：每日快照、健康探测与调度
- `router`：自动路由策略
- `scheduler`：调度策略、上游并发闸门与模型切换编排
- `session`：会话存储与生命周期
- `metrics`：调用指标、滚动窗口告警评估与告警状态
- `ops/monitoring`：Prometheus 配置、告警规则与 Grafana 多实例 Dashboard
- `ops/docker`：Dockerfile、Compose 与环境变量模板
- `ops/scripts`：PostgreSQL/SQLite 备份恢复脚本
- `ops/operations`：部署、容量规划与告警处置 Runbook