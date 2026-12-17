package com.openrouter.relay.model;

public enum ModelCategory {
    TEXT_PRIMARY("text-primary", "主力文本模型"),
    TEXT_FALLBACK("text-fallback", "备用文本模型"),
    VISION_PRIMARY("vision-primary", "主力视觉模型"),
    VISION_FALLBACK("vision-fallback", "备用视觉模型"),
    TOOLS_SPECIALIZED("tools-specialized", "工具调用专用"),
    REASONING("reasoning", "推理增强模型"),
    OMNI("omni", "全模态模型");

    private final String code;
    private final String description;

    ModelCategory(String code, String description) {
        this.code = code;
        this.description = description;
    }

    public String getCode() {
        return code;
    }

    public String getDescription() {
        return description;
    }
}
