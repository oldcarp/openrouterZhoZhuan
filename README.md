# OpenRouter Free Model API Relay Service

基于 Spring Boot 3.2 的 OpenRouter 免费模型 API 中转服务。当前已完成 **第一阶段 MVP** 与 **第二阶段核心能力**。

## 已实现能力

- 统一入口：`POST /v1/chat/completions`
- 用户认证与 API Key 鉴权：`POST /v1/auth/register`、`POST /v1/auth/login`、`POST /v1/auth/keys`
- 模型列表与健康状态：`GET /v1/models`、`GET /v1/models/status`
- 会话管理：`POST /v1/sessions`、`GET /v1/sessions`、`GET /v1/sessions/{session_id}`
- 模型自动路由：文本/视觉自动识别、模型优先级与能力过滤
- 额度与健康调度：按 API Key 按日额度、健康分、优先级选择模型
- 无缝切换：上游 429、区域 403、超时等失败自动切换到同池备选模型
- 切换审计：`GET /v1/switches`
- 每日模型刷新：`POST /v1/models/refresh`，并支持定时拉取 OpenRouter 免费模型
- 模型健康探测：定时探测并更新健康状态
- 上下文裁剪：保留最近消息、追加历史摘要，避免切换后上下文丢失
- 健康检查与指标：`GET /healthz`、`/actuator/metrics`、`/actuator/prometheus`

## 运行

1. 配置 OpenRouter 上游 Key：

```powershell
$env:OPENROUTER_API_KEY="your-openrouter-key"
```

2. 启动服务：

```powershell
mvn spring-boot:run
```

默认监听 `8080`，SQLite 数据库文件位于 `data/relay.db`。

## 测试

```powershell
mvn test
```

## 目录结构

- `adapter`：OpenRouter 上游适配层
- `api`：统一 REST 接口、DTO、限流拦截器
- `auth`：用户、API Key 注册与校验
- `config`：配置属性与 Spring Bean 装配
- `error`：上游错误分类
- `model`：模型注册表、模型元数据、默认目录、上下文裁剪
- `quota`：按 API Key 的额度账本
- `refresh`：每日快照、健康探测与调度
- `router`：自动路由策略
- `scheduler`：调度策略与模型切换编排
- `session`：会话存储
- `metrics`：调用指标
