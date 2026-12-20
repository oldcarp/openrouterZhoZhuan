package com.openrouter.relay.model;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ContextTrimmerTest {

    private static Message message(String role, String content) {
        return Message.builder().role(role).content(content).build();
    }

    @Test
    void keepsAllMessagesWithoutTrimmingWhenNoTrimConditionApplies() {
        List<Message> messages = List.of(
                message("user", "first"),
                message("assistant", "second"),
                message("user", "third"));

        List<Message> result = new ContextTrimmer().trim(messages, null, 10, 10);

        assertThat(result).containsExactly(
                message("user", "first"),
                message("assistant", "second"),
                message("user", "third"));
    }

    @Test
    void enforcesMaxMessagesIncludingSummary() {
        List<Message> messages = List.of(
                message("user", "oldest-1"),
                message("assistant", "oldest-2"),
                message("user", "oldest-3"),
                message("assistant", "oldest-4"),
                message("user", "oldest-5"),
                message("assistant", "oldest-6"),
                message("user", "oldest-7"),
                message("assistant", "oldest-8"),
                message("user", "oldest-9"),
                message("assistant", "oldest-10"),
                message("user", "recent-1"),
                message("assistant", "recent-2"));

        List<Message> result = new ContextTrimmer().trim(messages, 512L, 2, 2);

        assertThat(result).hasSize(2);
        assertThat(result.get(0).getRole()).isEqualTo("system");
        assertThat(result.get(0).getContent()).contains("oldest-1", "recent-1");
        assertThat(result.subList(1, result.size()))
                .extracting(Message::getContent)
                .containsExactly("recent-2");
    }

    @Test
    void truncatesToMaxMessagesWhenMoreMessagesThanMaxLimit() {
        List<Message> messages = List.of(
                message("user", "old-1"),
                message("assistant", "old-2"),
                message("user", "old-3"),
                message("assistant", "old-4"),
                message("user", "old-5"),
                message("assistant", "old-6"),
                message("user", "old-7"),
                message("assistant", "old-8"),
                message("user", "old-9"),
                message("assistant", "old-10"),
                message("user", "old-11"),
                message("assistant", "old-12"),
                message("user", "old-13"),
                message("assistant", "old-14"),
                message("user", "old-15"));

        List<Message> result = new ContextTrimmer().trim(messages, null, 5, 10);

        assertThat(result).hasSize(5);
        assertThat(result)
                .extracting(Message::getRole)
                .containsExactly("user", "assistant", "user", "assistant", "user");
        assertThat(result)
                .extracting(Message::getContent)
                .containsExactly("old-11", "old-12", "old-13", "old-14", "old-15");
    }

    @Test
    void keepsHistorySummaryAndLatestMessagesWithinHardLimit() {
        List<Message> messages = List.of(
                message("user", "old-1"),
                message("assistant", "old-2"),
                message("user", "old-3"),
                message("assistant", "old-4"),
                message("user", "old-5"),
                message("user", "recent-1"),
                message("assistant", "recent-2"),
                message("user", "recent-3"),
                message("assistant", "recent-4"),
                message("user", "recent-5"),
                message("assistant", "recent-6"),
                message("user", "recent-7"),
                message("assistant", "recent-8"),
                message("user", "recent-9"),
                message("assistant", "recent-10"));

        List<Message> result = new ContextTrimmer().trim(messages, 512L, 10, 10);

        assertThat(result).hasSize(10);
        assertThat(result.get(0).getRole()).isEqualTo("system");
        assertThat(result.get(0).getContent()).contains("old-5", "recent-1");
        assertThat(result.subList(1, result.size()))
                .extracting(Message::getContent)
                .containsExactly("recent-2", "recent-3", "recent-4", "recent-5",
                        "recent-6", "recent-7", "recent-8", "recent-9", "recent-10");
    }

    @Test
    void keepsOnlyLatestMessageWhenMaxMessagesIsOne() {
        List<Message> messages = List.of(
                message("user", "first"),
                message("assistant", "second"),
                message("user", "latest"));

        List<Message> result = new ContextTrimmer().trim(messages, 512L, 1, 10);

        assertThat(result).extracting(Message::getContent).containsExactly("latest");
    }
}
