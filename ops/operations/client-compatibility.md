# 主流客户端连接与首次运行向导

## 1. 首次运行

构建或下载 JAR 后，可直接运行：

```bash
java -jar openrouter-relay-*.jar --setup
```

Windows 可使用交互式启动脚本：

```powershell
.\ops\launchers\openrouter-relay.cmd
```

首次启动且本机配置文件不存在时，Jar 会在交互终端自动进入向导；非交互容器/服务不会阻塞，仍按环境变量运行。

向导会依次询问：

1. OpenRouter API Key（隐藏输入，必填）。
2. 监听端口（默认 `8080`）。
3. 监听地址（默认 `0.0.0.0`；本机自用可填 `127.0.0.1`）。
4. 管理员用户名（默认 `admin`）。
5. 本地数据目录（默认 `~/.openrouter-relay/data`）。
6. 是否允许本机回环 Ollama 客户端免密钥（默认是）。

配置保存在用户目录：

```text
Windows: C:\Users\<user>\.openrouter-relay\config.properties
Linux/macOS: ~/.openrouter-relay/config.properties
```

数据默认保存在同目录的 `data/`：

```text
~/.openrouter-relay/data/relay.db
~/.openrouter-relay/data/model-snapshot.json
~/.openrouter-relay/data/governance-snapshots/
```

以后每次启动会自动读取 `config.properties`，无需重复输入。可用环境变量覆盖：

- `OPENROUTER_RELAY_HOME`：自定义配置/数据根目录。
- `OPENROUTER_RELAY_CONFIG`：自定义配置文件路径。
- `OPENROUTER_API_KEY`、`RELAY_ADMIN_USERNAME`、`SERVER_PORT` 等 Spring 环境变量仍具有更高优先级。

常用启动参数：

```text
--setup             重新运行向导并随后启动
--setup-only        只运行向导，不启动服务
--config=<path>     使用指定配置文件
--no-setup          禁用首次交互向导
```

向导会生成一个本地客户端令牌（`ork_...`）。支持自定义 API Key 的客户端填写该令牌即可；启动日志不会再次打印令牌，令牌保存在本地配置文件。POSIX 系统会将配置文件权限收紧为仅当前用户可读写。

## 2. 协议与地址矩阵

假设服务运行在 `http://localhost:8080`，本地令牌为 `LOCAL_TOKEN`。

| 协议/客户端类型 | Base URL | 端点 | 鉴权 | 流式 |
|---|---|---|---|---|
| OpenAI Chat Completions | `http://localhost:8080/v1` | `/chat/completions`、`/models` | `Authorization: Bearer LOCAL_TOKEN` | 原生 SSE |
| OpenAI Responses API | `http://localhost:8080/v1` | `/responses` | `Authorization: Bearer LOCAL_TOKEN` | 兼容事件 SSE（完整响应后合成事件） |
| OpenAI Legacy Completions | `http://localhost:8080/v1` | `/completions` | `Authorization: Bearer LOCAL_TOKEN` | 兼容 SSE（合成） |
| Anthropic Messages | `http://localhost:8080` | `/v1/messages` | `x-api-key: LOCAL_TOKEN` 或 Bearer | 兼容事件 SSE（合成） |
| Google Gemini API | `http://localhost:8080/v1beta` | `/models`、`/models/{model}:generateContent`、`:streamGenerateContent` | `x-goog-api-key`、`?key=` 或 Bearer | SSE/JSON（合成） |
| Ollama API | `http://localhost:8080` | `/api/tags`、`/api/chat`、`/api/generate`、`/api/show` | 本机回环可免密钥；远端 Bearer/x-api-key | NDJSON（合成） |
| Azure OpenAI 兼容别名 | `http://localhost:8080` | `/openai/deployments/{deployment}/chat/completions`、`/responses`、`/completions` | `api-key: LOCAL_TOKEN` 或 Bearer | `/chat/completions` 原生；其余合成 |

未知模型名默认回退自动路由，因此客户端中的 `gpt-4o`、`claude-*`、`gemini-*` 等展示名可直接填写，不必改成中转内部模型 ID。可通过 `relay.compat.auto-route-unknown-models=false` 关闭该行为。

## 3. 常见产品配置示例

### Chatbox / Cherry Studio / NextChat / LobeChat / Cursor / Cline / Roo Code / Continue

选择 OpenAI Compatible：

- Base URL：`http://localhost:8080/v1`
- API Key：向导生成的 `ork_...` 本地令牌
- Model：任意名称或 `auto`；需要指定真实模型时使用 `GET /v1/models` 返回的 ID

支持 OpenAI Responses API 的新版客户端可将 Base URL 设为 `http://localhost:8080/v1`，模型名任意，请求会走 `/v1/responses`。返回的 `resp_<session_id>` 可作为 `previous_response_id` 续接服务端会话。

### Claude Code / Anthropic SDK 客户端

- Base URL：`http://localhost:8080`
- API Key：本地令牌
- Messages 路径：`/v1/messages`
- 支持 system、文本、图片、tool_use、tool_result 和工具声明的基本转换；`anthropic-version` 等额外请求头会被忽略。

### Gemini SDK / Gemini 风格客户端

- Base URL：`http://localhost:8080/v1beta`
- API Key：`x-goog-api-key` 或 `?key=`
- `generateContent` 与 `streamGenerateContent` 均可用；内联图片、systemInstruction、functionDeclarations 会转换到中转聊天链路。

### Ollama 客户端

- Base URL：`http://localhost:8080`
- 本机回环客户端可不填 Key；远端调用需填写本地令牌。
- `/api/tags` 返回中转当前启用的免费模型；`/api/chat`、`/api/generate` 接受 stream 与常见 options（temperature、num_predict），支持 images。
- `/api/ps` 返回空运行列表；`/api/show` 对已知模型返回基础详情。

### Azure OpenAI 兼容客户端

- Base URL：`http://localhost:8080`
- 使用 `api-key: LOCAL_TOKEN`；deployment 名可作为模型名。
- `/chat/completions` 直接走中转原生聊天链路；`/responses` 与 `/completions` 使用兼容转换。

## 4. 流式语义说明

- OpenAI `/v1/chat/completions` 保持原生上游流式透传，首字节前切换。
- Responses、Anthropic、Gemini、Legacy Completions 与 Ollama 兼容流式接口当前采用“先获取完整响应，再按目标协议合成流式事件/NDJSON”，用于保证主流客户端协议兼容；首字延迟等于完整响应时间，不等同于逐 token 实时透传。
- 图片/工具转换以主流文本聊天场景为目标；复杂多模态或供应商专有扩展字段会被忽略。

## 5. 本地数据与安全

- 配置文件只在用户目录，不写入仓库；`.env`、`data/`、`backups/` 已被 `.gitignore` 排除。
- 本机 Ollama 免密钥仅允许回环地址且只在 `relay.compat.local-token` 存在时生效；局域网/公网请求仍要求有效 API Key。
- 本地兼容令牌对应普通 `USER` 角色，不能访问 `/v1/admin/**`。
- 如设备多人共用，请使用操作系统账户隔离/文件权限保护 `~/.openrouter-relay`，并定期备份该目录中的数据与配置。
- 对外开放且使用反向代理时，建议同时启用 TLS、入口 IP/API Key 限流和管理接口网络隔离。