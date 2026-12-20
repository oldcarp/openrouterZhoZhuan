package com.openrouter.relay.model;

import java.time.LocalDateTime;
import java.util.List;

public final class DefaultModelCatalog {

    private static final int TEXT_CONTEXT = 1024 * 1024;
    private static final int MEDIUM_CONTEXT = 262 * 1024;

    private DefaultModelCatalog() {
    }

    public static List<ModelInfo> models() {
        LocalDateTime now = LocalDateTime.now();
        return List.of(
                text("z-ai/glm-5.3:free", "GLM 主力文本", TEXT_CONTEXT, 0, true,
                        "1M 上下文，国产可用，支持推理与工具"),
                text("~z-ai/glm-latest:free", "GLM Latest 别名", TEXT_CONTEXT, 1, true,
                        "GLM 最新版本别名，国产可用"),
                text("nemotron/nemotron-3-ultra-550b-a55b:free", "Nemotron 大参数文本", TEXT_CONTEXT, 2, true,
                        "高参数文本备选，需按出口 IP 实测"),
                text("recursive/flint-v1.1:free", "Flint 轻量文本", MEDIUM_CONTEXT, 3, false,
                        "轻量文本，支持工具，无推理"),
                text("recursive/~flint-latest:free", "Flint Latest 别名", MEDIUM_CONTEXT, 4, false,
                        "Flint 最新版本别名"),
                text("scaledown/toolcall:free", "ToolCall 工具模型", TEXT_CONTEXT, 5, false,
                        "工具调用专用文本模型"),
                vision("nvidia/nemotron-3.5-super-vl:free", "Nemotron VL 主力", TEXT_CONTEXT, 0,
                        "视觉主力，最大上下文，图像/视频理解"),
                vision("google/gemma-4-31b-it:free", "Gemma 4 Vision", MEDIUM_CONTEXT, 1,
                        "视觉稳定备选，图像/视频理解"),
                vision("google/gemma-4-26b-a4b-it:free", "Gemma 4 轻量视觉", MEDIUM_CONTEXT, 2,
                        "轻量视觉备选，图像/视频理解"),
                omni("nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free", "Nemotron Omni 全模态", 256 * 1024, 0,
                        "文本、音频、图像、视频全模态")
        );
    }

    private static ModelInfo text(String id, String name, int context, int priority, boolean reasoning, String description) {
        return base(id, name, context, priority, "text", ModelCategory.TEXT_PRIMARY, description,
                List.of("text"), List.of("reasoning_effort", "tools", "temperature", "max_tokens"),
                true, List.of("text"), reasoning, true, true, id.startsWith("z-ai") || id.startsWith("~z-ai"));
    }

    private static ModelInfo vision(String id, String name, int context, int priority, String description) {
        return base(id, name, context, priority, "vision", ModelCategory.VISION_PRIMARY, description,
                List.of("text", "image"), List.of("tools", "temperature", "max_tokens"),
                true, List.of("text", "image"), false, true, true, false);
    }

    private static ModelInfo omni(String id, String name, int context, int priority, String description) {
        return base(id, name, context, priority, "vision", ModelCategory.OMNI, description,
                List.of("text", "audio", "image"), List.of("temperature", "max_tokens"),
                true, List.of("text", "audio", "image"), false, true, true, false);
    }

    private static ModelInfo base(String id, String name, int context, int priority, String modality,
                                  ModelCategory category, String description, List<String> inputModalities,
                                  List<String> supportedParameters, boolean enabled, List<String> normalizeModalities,
                                  boolean reasoning, boolean tools, boolean china, boolean chinaAvailable) {
        return ModelInfo.builder()
                .id(id)
                .name(name)
                .contextLength((long) context)
                .inputCost(0.0D)
                .outputCost(0.0D)
                .modality(modality)
                .category(category.getCode())
                .description(description)
                .inputModalities(inputModalities)
                .supportedParameters(supportedParameters)
                .enabled(enabled)
                .priority(String.valueOf(priority))
                .healthScore(100.0D)
                .reasoning(reasoning)
                .tools(tools)
                .chinaAvailable(chinaAvailable)
                .updatedAt(LocalDateTime.now())
                .build();
    }
}
