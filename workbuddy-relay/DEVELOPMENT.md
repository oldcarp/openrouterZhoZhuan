# WorkBuddy Relay 开发进展与后续工作

- 更新日期：2026-12-21
- 分支基线：`master`
- 当前阶段：阶段 0 脚手架完成，阶段 1 核心网关垂直切片已落地
- 技术栈：Python 3.11+ / FastAPI / Uvicorn / httpx / SQLAlchemy Core / SQLite / PostgreSQL
- 设计总纲：[WORKBUDDY_REWRITE_PLAN.md](../WORKBUDDY_REWRITE_PLAN.md)
- 运行说明：[README.md](README.md)

---

## 1. 当前结论

Python 重写不再是空骨架：目前已能用 `python -m app` 启动真实 Uvicorn 服务，完成注册、API Key 鉴权、模型刷新、中国区过滤、OpenAI Chat 非流式/SSE 流式、失败切换、额度、会话、切换审计和基础管理模型接口。

本轮目标不是一次性平铺旧 Java 的 32 个 Controller，而是先建立一条可运行、可测试、可继续扩展的核心垂直链路。当前实现可以用于后续协议适配、管理治理、PostgreSQL 集成测试和 WorkBuddy 现场探测，但**尚未达到旧服务完整功能等价，也尚未部署到 WorkBuddy 云端**。

---

## 2. 已完成工作

### 2.1 应用入口与运行

- `app/__main__.py` 读取 `PORT` 并使用 Uvicorn 启动单端口应用。
- `app/main.py` 提供 `create_app()` 工厂，测试和设备依赖可注入替身上游。
- 结构化 JSON 日志：`app/logging_config.py`。
- 优雅停机时关闭刷新任务、httpx 连接池和数据库连接。
- 工作目录自动创建 `DATA_DIR`，解决首次启动 SQLite 目录不存在的问题。

### 2.2 配置与生产守卫

`app/config.py` 已实现：

- `OPENROUTER_API_KEY`、`OPENROUTER_BASE_URL`
- `PORT`、`DATA_DIR`、`DATABASE_URL`
- `RELAY_ADMIN_USERNAME`
- IP/全局入口限流、上游超时、429 退避
- 匿名 Ollama 回环、未知模型自动路由
- 本地/S3 归档开关
- 会话、额度、模型刷新周期
- `BUSINESS_TIMEZONE`、代理白名单、日志级别

生产模式会拒绝：

- 缺失/占位 `OPENROUTER_API_KEY`
- 缺失/占位管理员用户名
- 未配置 `DATABASE_URL` 且未显式允许 SQLite 生产使用
- 开启匿名回环
- 归档模式为 `none` 或 S3 配置不完整

### 2.3 数据层与迁移

`app/db.py`、`app/migrations.py` 已实现：

- SQLAlchemy Core 表结构，支持 `sqlite:///` 与 `postgresql+psycopg://`。
- `schema_migrations` 版本记录，当前 migration：`0001_initial`。
- PostgreSQL 启动时使用 advisory lock 串行执行 migration。
- SQLite 自动启用 WAL、`busy_timeout=5000` 和外键。
- 检测到旧 Java 表但无 `schema_migrations` 时拒绝启动，避免误写旧数据库。

当前已**定义**的表：

- 已实际读写：`users`、`api_keys`、`models`、`sessions`、`api_key_quotas`、`model_switches`、`relay_rate_limit_events`。
- 已定义 schema、业务逻辑待后续阶段：`archived_sessions`、`management_audit`、`relay_locks`。
- 尚未迁移：策略、调度规则、日/小时流量、运维事件、运行指标、治理快照/归档对象、校准实验/计划等表。

存储格式约定：

- 时间列当前统一用 `BIGINT` epoch milliseconds，兼容 SQLite 与 PostgreSQL。
- 业务日期用 `YYYY-MM-DD` 字符串，按 `BUSINESS_TIMEZONE` 计算。
- JSON 字段使用 `TEXT` 保存，API 层负责序列化/反序列化。

### 2.4 认证与 API Key

`app/auth.py`、`app/api/auth.py` 已实现：

- `POST /v1/auth/register`
- `POST /v1/auth/login`
- `POST /v1/auth/keys`
- `GET /v1/auth/keys`
- `DELETE /v1/auth/keys/{key_id}`
- BCrypt 密码哈希，兼容旧 `$2a$` 哈希语义。
- `ork_` + 随机 hex 令牌；数据库只存 SHA-256 哈希和 16 位 prefix。
- API Key 启用/停用、过期判断、最后使用时间、单 Key RPM 字段。
- 首个匹配 `RELAY_ADMIN_USERNAME` 的注册用户获得 `ADMIN` 角色。
- 支持 Bearer、`x-api-key`、`api-key`、`x-goog-api-key`、`x-relay-api-key`、查询参数 `key`。
- `RELAY_COMPAT_ANONYMOUS_LOOPBACK=true` 时的 `/api/**` 本机回环兼容令牌逻辑。

### 2.5 模型目录

`app/models/service.py`、`app/api/models.py` 已实现：

- 默认模型目录（当前包含 2 个中国区可用 GLM 模型）。
- OpenRouter `/models` 刷新与解析。
- `:free` 过滤、旧黑名单过滤、中国区可用性过滤。
- `input_modalities`、`supported_parameters`、reasoning/tools、价格和上下文解析。
- 刷新时保留已有优先级、启停、健康分和冷却状态。
- `GET /v1/models`
- `GET /v1/models/status`
- `POST /v1/models/refresh`
- 管理员模型列表、启停、优先级接口：
  - `GET /v1/admin/models`
  - `POST /v1/admin/models/disable`
  - `POST /v1/admin/models/enable`
  - `PUT /v1/admin/models/priority`

### 2.6 OpenAI Chat 与失败切换

`app/provider/openrouter.py`、`app/relay.py` 已实现：

- `POST /v1/chat/completions` 非流式与 `stream=true` SSE。
- 显式模型校验、自动路由、文本/视觉识别、tools/reasoning 能力过滤。
- 上游 429：冷却 + 单次重试 + 后续切换。
- 上游 403 区域限制：记录切换并尝试同池备用模型。
- 上游 4xx 参数/鉴权错误：不重试、不切换。
- 超时、连接失败、5xx：切换候选。
- 首包前流式失败允许切换；首个有效增量后不再切换。
- 响应 JSON 中返回 `x_relay`：会话、模型池、实际模型、上游模型、切换标记、额度和额度上限。
- SSE 增量透传、`x_relay`、usage 归集和 `[DONE]`。
- `GET /v1/switches` 写入并查询切换审计；普通用户只能看到本人记录。
- OpenRouter 客户端已使用异步连接池，并对超时/连接错误做上游错误封装。

### 2.7 会话、额度与限流

- `app/sessions.py` 已实现会话创建、列表、查询、服务端历史合并、用户隔离和助手消息模型溯源。
- `POST/GET /v1/sessions`、`GET /v1/sessions/{id}`。
- `app/quota.py` 已实现按 Key、业务日期、模型的额度记录和总用量查询。
- 请求前预估 token 额度检查，完成后按 usage 或正文估算记账。
- `app/rate_limit.py` 已实现全局、出口 IP、API Key 三个滑动窗口维度。
- 默认不信任 `X-Forwarded-For`；只有 `TRUST_PROXY=true` 且来源命中 `TRUSTED_PROXY_CIDRS` 才解析。
- 限流事件落库 `relay_rate_limit_events`，并输出 `relay_rate_limited_total`。

### 2.8 观测与健康

- `GET /healthz` → `{"status":"UP"}`
- `GET /actuator/health`
- `GET /actuator/info`（artifact/name/version）
- `GET /actuator/prometheus`
- 已暴露指标：入口请求、聊天结果、限流、上游尝试、模型切换、当前上游活跃 gauge。

---

## 3. 当前验证结果

### 3.1 自动化检查

在 `workbuddy-relay/` 执行：

```powershell
.\.venv\Scripts\python.exe -m ruff check app tests
.\.venv\Scripts\python.exe -m pytest -q
.\.venv\Scripts\python.exe -m compileall -q app
.\.venv\Scripts\python.exe -m pip check
```

结果：

- `ruff check`：通过。
- `pytest`：**19 passed**。
- `compileall`：通过。
- `pip check`：`No broken requirements found.`
- 测试覆盖：生产配置守卫、数据库迁移/旧库保护、鉴权与角色、Key 哈希、模型刷新过滤、非流式 403/429 切换、400 不切换、流式切换、`x_relay`、额度、会话、切换审计、伪造转发头、OpenRouter 客户端请求解析。

### 3.2 实际进程端到端验证

已执行 `python -m app` 实际启动 Uvicorn，并使用模拟 OpenRouter 服务验证：

- `/healthz` 200。
- 注册用户并签发 `ork_` 令牌。
- `/v1/models/refresh` 返回 2 个模型。
- 非流式聊天首次上游 403 后自动切换到备用模型，返回 `failover-ok`、`switched=true`、`quota_used=7`。
- SSE 流式返回 `stream-ok`、`x_relay`、额度字段和 `[DONE]`。
- 会话保存 2 条消息。
- `/v1/switches` 写入 `region_blocked`、HTTP 403 的切换审计。
- `/actuator/prometheus` 可访问并包含 `relay_entry_requests_total`。

以上验证使用模拟上游，**不等同于真实 OpenRouter Key 验证**。

---

## 4. 当前已知限制

以下内容尚未实现或仅完成表结构，不能误认为已经等价旧 Java 服务：

1. 未在 WorkBuddy 实际发布，Node/Python 运行版本、SSE 60–300 秒长连接、持久化卷、平台转发头仍未现场确认。
2. 仅 OpenAI Chat 协议原生可用；Responses、Anthropic Messages、Gemini、Ollama、Legacy/Azure 兼容路由尚未迁移。
3. 协议流式合成、工具调用/图片/system 兼容夹具尚未完整迁移。
4. 调度目前只有优先级/健康/成本/能力过滤，尚未迁移七条可配置评分规则、灰度桶、解释接口。
5. 尚未实现 `DEFAULT → TENANT → USER → API_KEY` 策略继承。
6. `relay_upstream_max_concurrency` 配置已存在，但共享并发槽位尚未强制实施；`relay_locks` 目前只有表结构。
7. 管理审计表已定义，但管理操作尚未统一写 `management_audit`。
8. 会话归档/过期清理表已定义，但定时归档、恢复和清理逻辑未实现。
9. 模型健康探针定时任务和每日刷新后台任务中，刷新循环仅有骨架，健康探针未实现。
10. 日/小时流量、token/cost/latency 画像、容量报告/预测尚未迁移。
11. 治理报表、清理、趋势、导出、快照、本地/S3 归档、verify/restore-verify、生命周期策略尚未迁移。
12. 应用内告警评估、运维事件和阈值校准/实验/计划尚未迁移。
13. SQLite 限流/额度热点路径当前无数据库租约串行化，多实例 PostgreSQL 高并发原子性仍需集成测试和优化。
14. 尚无 PostgreSQL 真实服务集成测试和旧 SQLite/PostgreSQL 数据 ETL 脚本。
15. 尚无真实 OpenRouter Key 冒烟、真实 429/超时/连接故障冒烟和负载/内存泄漏测试。

---

## 5. 后续工作包

### WP-0：完成 WorkBuddy 平台探测

目标：验证“能否稳定部署”，先于继续扩展协议。

工作项：

- 发布最小单端口应用到 WorkBuddy。
- 记录 Python 版本、`PORT`、健康检查、日志查看和进程退出行为。
- 验证 60 秒 SSE 长连接、300 秒读超时和平台代理是否缓冲。
- 验证环境变量注入、外部 PostgreSQL 连通性、是否存在持久化卷。
- 记录平台传入的 `X-Forwarded-*` 与源地址。

验收：

- WorkBuddy 上 `/healthz` 可访问。
- SSE 探测通过或得到明确平台限制。
- 确定生产使用 PostgreSQL 还是持久化卷 + SQLite。
- 结果回写 `WORKBUDDY_REWRITE_PLAN.md` 和本文。

### WP-1：补齐阶段 1 核心网关

工作项：

- 用 `relay_locks` 实现上游共享并发槽位与多实例任务租约。
- 增加管理操作 `management_audit` 写入。
- 增加模型健康探针、会话过期清理、会话归档/恢复任务。
- 增加日级流量统计和基础应用内告警评估。
- 完善 429 冷却、连接超时、PostgreSQL 并发额度和限流的集成测试。
- 增加完整配置测试和启动失败矩阵。

验收：

- 429/403/timeout/连接失败均有自动化测试。
- 普通用户/管理员权限矩阵完整。
- 多实例租约互斥和队列槽位测试通过。

### WP-2：协议兼容层

工作项：

- OpenAI Responses、Legacy Completions、Azure 兼容别名。
- Anthropic Messages。
- Gemini v1beta。
- Ollama `/api/tags|version|ps|show|chat|generate`。
- 建立旧 Java 服务黄金夹具，保留各协议错误包装和流式语义。
- 第一版按旧行为实现兼容流式合成，文档标注首字延迟限制。

验收：

- 每个协议至少成功/错误/流式与非流式夹具。
- 客户端 Base URL、鉴权头、模型名解析与旧服务一致。

### WP-3：调度策略与管理治理

工作项：

- 七条调度规则、基础/灰度权重、稳定分桶、解释接口。
- 策略继承与管理员 CRUD。
- 管理 Key、模型、配额、调度规则、审计、会话归档完整接口。
- 访问权限和审计详情脱敏。

验收：

- 调度解释字段与旧服务对齐。
- 策略继承、灰度权重、审计写入和权限边界测试通过。

### WP-4：数据治理、快照与归档

工作项：

- 十类数据集的保留策略、分批清理、dry-run、最大批次保护。
- 治理报表、趋势、CSV/JSONL 导出。
- 治理快照、差异、HTML 可视化、JSON 下载。
- 本地文件归档和 S3 兼容归档（Signer/客户端）。
- SHA-256 校验、verify、restore-verify、生命周期状态和批次审计。

验收：

- 本地归档 SHA/大小/恢复验证通过。
- S3 模拟服务测试和真实目标环境 verify 通过。
- 数据库清理与外部对象删除互不混淆。

### WP-5：流量、容量与校准

工作项：

- 日/小时、池/请求类型流量画像。
- token/cost/latency 直方图和容量预测。
- 运维事件、每日运行指标、阈值校准。
- CANARY/OBSERVATION 实验、计划、停止守卫、对比与 SVG 复盘。

验收：

- 与旧 Java 性能/容量算法测试矩阵对齐。
- 多实例后台任务租约、自动回滚和守卫逻辑测试通过。

### WP-6：PostgreSQL、迁移与负载测试

工作项：

- 使用真实 PostgreSQL 运行迁移、额度、限流、会话、切换审计集成测试。
- 编写旧 SQLite/PostgreSQL 只读导出和 ETL 导入工具。
- 对比表行数、用户/Key 哈希、会话 JSON、额度、审计总数。
- 50 并发、1000 次短请求、100 条流式连接的内存/连接/取消清理测试。

验收：

- 旧数据导入报告完整。
- PostgreSQL 测试通过。
- 无连接、槽位、定时器、流读取泄漏。

### WP-7：真实冒烟与切换

工作项：

- 注入真实 `OPENROUTER_API_KEY`、管理员和目标数据库。
- 真实模型刷新、非流式、流式 `[DONE]`、`x_relay` 额度。
- 真实 429/403/timeout 切换和审计。
- WorkBuddy 域名 TLS、代理转发头、日志、告警接收人。
- 切换、观察、回滚演练。

验收：满足 `WORKBUDDY_REWRITE_PLAN.md` 第 18 节 Definition of Done 后才允许切换正式流量。

---

## 6. 开发约定

- 新代码只放在 `workbuddy-relay/`，不要在 Python 发布根目录放 Maven/Gradle 文件。
- 旧 Java 服务是行为基准；新功能先补契约测试，再实现。
- 路由层不写 SQL；数据库操作放 service/repository。
- 新表必须走编号 migration，不启用自动建表推断。
- Secret 只能经环境变量注入；日志/错误/审计不得输出 Key 原文。
- 新增依赖锁定到 `requirements.txt` / `requirements-dev.txt`。
- 每个工作包完成后更新本文的“当前进度”“验证结果”“已知限制”和根目录重写方案。