# 开发日志：以 DeepSeek 为基准的档位划分与视觉翻译流程

日期：2026-12-17

## 一、档位划分机制

- 新增 `ModelTier` 枚举（HIGH/LOW），以 DeepSeek 为性能基准。
- 新增 `TierAssigner`：视觉模型归 LOW；纯文本模型以 DeepSeek 基准优先级数值比较，小于等于基准归 HIGH。
- `ModelSnapshotRefresher.applyTier()` 在每日快照刷新时对当日收集的免费模型分档，写入 `ModelInfo.tier`。
- `EntityModel`、`ModelRegistry`、`ModelInfo` 同步增加 `tier` 字段读写映射。
- `/v1/models/status` 接口暴露 `tier` 字段。

## 二、低档视觉翻译 → 高档处理流程

- 新增 `VisionTranslator`：`needsTranslation()` 检测媒体，`translateImages()` 将媒体部分替换为"原文本+图片描述"文本。
- `ChatController` 在 `auto` 请求检测到图文且高档无视觉能力时，进入 `handleVisionTranslatedRequest()`：
  1. 从 LOW 档视觉模型选候选，逐个调用翻译，失败自动切换备选。
  2. 提取描述，翻译消息转为纯文本。
  3. 切换为 text 模态，交由高档模型处理。
- 响应 `xrelay.translated=true`、`switched=true`、`modelPool=text`。

## 三、多模态反序列化修复

- `Message` 改用 `@JsonCreator`，兼容 `content` 为字符串或数组，数组自动绑定 `contentParts`。

## 四、验证

- 全量测试 43 个通过，BUILD SUCCESS。
- 端到端验证：图文请求经低档视觉翻译后由高档模型处理成功。