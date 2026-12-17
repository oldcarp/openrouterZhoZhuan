package com.openrouter.relay.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 视觉翻译纯逻辑：当高档主流模型缺乏视觉能力时，先将图文消息中的媒体内容
 * 交给低档视觉模型翻译为文字描述，再拼接回文本交由高档模型处理。
 *
 * <p>本类仅做消息结构变换，不发起网络调用，便于独立测试与复用。
 */
public final class VisionTranslator {

    private VisionTranslator() {
    }

    /** 消息中是否包含需要视觉翻译的媒体内容（image/image_url/video/audio）。 */
    public static boolean needsTranslation(List<Message> messages) {
        if (messages == null) {
            return false;
        }
        return messages.stream().anyMatch(message -> message != null && hasMedia(message.getContentParts()));
    }

    /**
     * 将消息中所有含媒体的 content_parts 替换为文本描述，纯文本部分原样保留。
     * 无 content_parts 的消息原样返回。不修改入参。
     */
    public static List<Message> translateImages(List<Message> messages, String description) {
        if (messages == null) {
            return List.of();
        }
        List<Message> result = new ArrayList<>(messages.size());
        for (Message message : messages) {
            if (message == null || message.getContentParts() == null || message.getContentParts().isEmpty()) {
                result.add(message);
                continue;
            }
            if (!hasMedia(message.getContentParts())) {
                result.add(message);
                continue;
            }
            String translatedText = buildTranslatedText(message, description);
            Message translated = Message.builder()
                    .role(message.getRole())
                    .content(translatedText)
                    .build();
            result.add(translated);
        }
        return result;
    }

    private static String buildTranslatedText(Message message, String description) {
        StringBuilder builder = new StringBuilder();
        if (message.getContent() != null && !message.getContent().isBlank()) {
            builder.append(message.getContent());
        }
        if (message.getContentParts() != null) {
            for (ContentPart part : message.getContentParts()) {
                if (part != null && part.getText() != null && !part.getText().isBlank()) {
                    if (!builder.isEmpty()) {
                        builder.append(' ');
                    }
                    builder.append(part.getText());
                }
            }
        }
        String descriptionText = description == null ? "" : description;
        if (!descriptionText.isBlank()) {
            if (!builder.isEmpty()) {
                builder.append(' ');
            }
            builder.append(descriptionText);
        }
        return builder.toString();
    }

    private static boolean hasMedia(List<ContentPart> parts) {
        if (parts == null) {
            return false;
        }
        return parts.stream().anyMatch(part -> part != null && part.getType() != null
                && (part.getType().equalsIgnoreCase("image")
                || part.getType().equalsIgnoreCase("image_url")
                || part.getType().equalsIgnoreCase("video")
                || part.getType().equalsIgnoreCase("audio")));
    }
}