package com.openrouter.relay.model;

import java.util.ArrayList;
import java.util.List;

public class ContextTrimmer {

    private static final int DEFAULT_RECENT_MESSAGES = 10;
    private static final int DEFAULT_SUMMARY_CHARS = 220;

    public List<Message> trim(List<Message> messages, Long contextLength, int maxMessages, int recentMessages) {
        if (messages == null || messages.isEmpty()) {
            return List.of();
        }
        int keepRecent = recentMessages > 0 ? recentMessages : DEFAULT_RECENT_MESSAGES;
        int keepCount = maxMessages > 0 ? Math.min(maxMessages, Math.max(1, messages.size())) : messages.size();
        List<Message> kept = new ArrayList<>(messages.subList(Math.max(0, messages.size() - keepCount), messages.size()));
        if (contextLength == null || contextLength <= 0 || messages.size() <= keepRecent) {
            return kept;
        }

        List<Message> older = messages.subList(Math.max(0, messages.size() - keepRecent - 1), Math.max(1, messages.size() - keepRecent));
        String summary = summarize(older);
        Message summaryMessage = Message.builder()
                .role("system")
                .content("[历史摘要] " + summary)
                .build();
        kept.add(0, summaryMessage);
        return kept;
    }

    private String summarize(List<Message> older) {
        StringBuilder builder = new StringBuilder();
        for (Message message : older) {
            String content = message.getContent() == null ? "" : message.getContent();
            if (content.length() > DEFAULT_SUMMARY_CHARS) {
                content = content.substring(0, DEFAULT_SUMMARY_CHARS) + "...";
            }
            if (!builder.isEmpty()) {
                builder.append('\n');
            }
            builder.append(message.getRole()).append(':').append(content);
        }
        return builder.toString();
    }
}
