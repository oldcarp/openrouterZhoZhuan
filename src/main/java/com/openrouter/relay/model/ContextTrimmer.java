package com.openrouter.relay.model;

import java.util.ArrayList;
import java.util.List;

public class ContextTrimmer {

    private static final int DEFAULT_RECENT_MESSAGES = 10;
    private static final int SUMMARY_MESSAGE_CHARS = 220;
    private static final int SUMMARY_TOTAL_CHARS = 2_000;

    public List<Message> trim(List<Message> messages, Long contextLength, int maxMessages, int recentMessages) {
        if (messages == null || messages.isEmpty()) {
            return List.of();
        }
        int total = messages.size();
        int limit = maxMessages > 0 ? Math.min(maxMessages, total) : total;
        if (limit <= 0) {
            return List.of();
        }
        int keepRecent = recentMessages > 0 ? recentMessages : DEFAULT_RECENT_MESSAGES;

        if (contextLength == null || contextLength <= 0) {
            return new ArrayList<>(messages.subList(total - limit, total));
        }
        if (total <= keepRecent) {
            return new ArrayList<>(messages.subList(total - limit, total));
        }
        if (limit == 1) {
            return new ArrayList<>(messages.subList(total - 1, total));
        }

        int recentSlots = Math.min(keepRecent, limit - 1);
        int recentStart = total - recentSlots;
        List<Message> kept = new ArrayList<>(messages.subList(recentStart, total));
        Message summary = Message.builder()
                .role("system")
                .content("[历史摘要] " + summarize(messages.subList(0, recentStart)))
                .build();
        kept.add(0, summary);
        return kept;
    }

    private String summarize(List<Message> older) {
        StringBuilder builder = new StringBuilder();
        for (int index = 0; index < older.size(); index++) {
            Message message = older.get(index);
            String content = message.getContent();
            if (content == null) {
                content = message.getContentParts() == null || message.getContentParts().isEmpty()
                        ? "" : "[多模态内容]";
            }
            if (content.length() > SUMMARY_MESSAGE_CHARS) {
                content = content.substring(0, SUMMARY_MESSAGE_CHARS) + "...";
            }
            String line = message.getRole() + ":" + content;
            int separatorLength = builder.isEmpty() ? 0 : 1;
            if (builder.length() + separatorLength + line.length() > SUMMARY_TOTAL_CHARS) {
                int omitted = older.size() - index;
                if (!builder.isEmpty()) {
                    builder.append('\n');
                }
                builder.append("...[省略 ").append(omitted).append(" 条较早消息]");
                break;
            }
            if (!builder.isEmpty()) {
                builder.append('\n');
            }
            builder.append(line);
        }
        return builder.toString();
    }
}
