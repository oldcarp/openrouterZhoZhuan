package com.openrouter.relay.model;

import java.util.List;

public class ModalityDetector {

    public String detect(List<Message> messages, String requested) {
        if ("text".equalsIgnoreCase(requested) || "vision".equalsIgnoreCase(requested)) {
            return requested.toLowerCase();
        }
        if (containsMedia(messages, "audio")) {
            return "vision";
        }
        return containsMedia(messages, "image") || containsMedia(messages, "video") ? "vision" : "text";
    }

    private boolean containsMedia(List<Message> messages, String media) {
        if (messages == null) {
            return false;
        }
        return messages.stream().anyMatch(message -> message != null
                && message.getContentParts() != null
                && message.getContentParts().stream()
                .anyMatch(part -> part != null && part.getType() != null
                        && (part.getType().equalsIgnoreCase(media)
                        || part.getType().contains(media))));
    }
}
