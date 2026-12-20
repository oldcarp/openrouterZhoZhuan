# AGENTS.md - OpenRouter 中转项目记忆

## 项目目标
基于 Spring Boot 3.2，构建 OpenRouter 免费模型 API 中转服务，统一入口、自动路由、额度调度、无缝切换、会话管理、每日模型刷新与健康探测。

## 构建与运行环境
- 项目要求 Java 17+，但应优先使用 **IntelliJ IDEA 2025.3 捆绑 JDK 21**，无需额外下载 JDK。
- JDK 路径：`D:\Program Files (x86)\idea-2025.3.4.win\jbr\bin\java.exe`
- JAVA_HOME 建议设置为：`D:\Program Files (x86)\idea-2025.3.4.win\jbr`
- 构建命令：`mvnw.cmd clean test` / `mvnw.cmd spring-boot:run`；项目已提供 Maven Wrapper，无需本机预装 Maven。
- 不要为构建下载新的 JDK；优先复用 IntelliJ 捆绑 JDK。

## 架构与已完成进度
- 已完成：MVP 认证、API Key 鉴权、模型注册表、自动路由、按 API Key 额度调度、429/403/超时无缝切换、会话存储、模型状态接口、切换审计、每日模型快照刷新、健康探测、上下文裁剪。
- 已完成：入口限流策略化、按出口 IP 的一分钟滑动窗口限流、自动路由按 `reasoning`/`tools` 能力过滤。
- 已完成：会话归档策略，长期未活跃但未过期会话按批迁入 `archived_sessions`，读取透明兼容，续聊时自动恢复到主表。
- 已完成：跨模型会话续接，按 `session_id` 加载并合并服务端历史，兼容完整历史去重，四类聊天入口统一保存助手正文与实际模型。
- 核心链路：`POST /v1/chat/completions` → `ModelScheduler` → `ModelSwitchOrchestrator` → `ProviderAdapter`。
- 目录职责：`adapter` 上游适配，`api` REST，`auth` 认证，`error` 错误分类，`model` 模型与上下文，`quota` 额度，`refresh` 快照与探针，`scheduler` 调度与切换，`session` 会话，`metrics` 指标。

## 关键约定
- 上游请求失败时，优先切换到同池备用免费模型，避免直接向调用方暴露 429/区域限制。
- 模型能力以 `architecture.input_modalities`、`supported_parameters` 为准，不硬编码模型能力。
- 中文区域不可用模型在每日刷新时直接剔除，不进入启用列表。
- 额度按 API Key 按日记录，响应中通过 `x_relay` 返回 `quota_used` / `quota_limit`。
- 限流策略通过 `RateLimitStrategy` 接入，当前默认按出口 IP 精确计数，避免上游 20 RPM 免费额度触发 429。
