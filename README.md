# OpenRouter Free Model API Relay Service

基于 Spring Boot 3.2 的 OpenRouter 免费模型 API 中转服务。核心链路、调度、限流、持久化、会话管理与流式输出均已完成。

## 已实现能力

- 统一入口：`POST /v1/chat/completions`
- 流式输出：支持 `stream=true` 的 OpenAI 兼容 SSE 增量透传，首个增量前失败自动切换，增量附带 `x_relay`，结束时记录配额与会话内容
- 用户认证与 API Key 鉴权：`POST /v1/auth/register`、`POST /v1/auth/login`、`POST /v1/auth/keys`
- 模型列表与健康状态：`GET /v1/models`、`GET /v1/models/status`
- 会话管理：`POST /v1/sessions`、`GET /v1/sessions`、`GET /v1/sessions/{session_id}`，会话持久化到 SQLite；长期未活跃但未过期会话按批归档到冷表，仍可按 ID 读取，续聊时自动恢复到主表，过期主表与归档记录定时清理
- 跨模型会话续接：传入 `session_id` 自动加载并合并主表或归档历史；客户端可只发新消息，也可重发完整历史并自动去重。自动路由、指定模型、流式和非流式入口统一保存用户消息、助手正文与最终实际模型，同一会话请求串行处理
- 模型自动路由：文本/视觉自动识别，并按 `reasoning`、`tools` 与 `architecture.input_modalities` 过滤能力
- 额度与健康调度：按 API Key 按日额度、健康分、优先级选择模型，支持请求级 `priority` 与 `weight`，额度按模型持久化到 SQLite，并排除 429 冷却中的模型
- 无缝切换：上游 429、区域 403、超时等失败自动切换到同池备选模型，429 冷却状态持久化并随每日刷新保留
- 切换审计：`GET /v1/switches`，审计记录持久化到 SQLite
- 每日模型刷新：`POST /v1/models/refresh`，并支持定时拉取 OpenRouter 免费模型
- 模型健康探测：定时探测并更新健康状态
- 上下文裁剪：保留最近消息、追加历史摘要，避免切换后上下文丢失
- 入口流量控制：`RateLimitStrategy` 可插拔，默认按出口 IP 一分钟滑动窗口限制请求
- 上游并发控制：聊天请求在访问上游前获取有界并发许可，避免多用户同时打满免费 RPM
- 健康检查与指标：`GET /healthz`、`/actuator/metrics`、`/actuator/prometheus`，包含限流、429 冷却、切换原因、上游退避和并发队列指标

## 运行

1. 配置 OpenRouter 上游 Key：

```powershell
$env:OPENROUTER_API_KEY="your-openrouter-key"
```

2. 使用项目 Wrapper 启动服务：

```powershell
.\mvnw.cmd spring-boot:run
```

默认监听 `8080`，SQLite 数据库文件位于 `data/relay.db`。Wrapper 会固定使用 IntelliJ 捆绑 JDK 21，无需本机额外安装 Maven。

## 测试

```powershell
.\mvnw.cmd clean test
```

## 目录结构

- `adapter`：OpenRouter 上游适配层
- `api`：统一 REST 接口、DTO、限流拦截器与限流策略
- `auth`：用户、API Key 注册与校验
- `config`：配置属性与 Spring Bean 装配
- `error`：上游错误分类
- `model`：模型注册表、模型元数据、默认目录、能力检测、上下文裁剪
- `quota`：按 API Key 的额度账本
- `refresh`：每日快照、健康探测与调度
- `router`：自动路由策略
- `scheduler`：调度策略与模型切换编排
- `session`：会话存储
- `metrics`：调用指标
