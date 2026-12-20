package com.openrouter.relay;

import com.openrouter.relay.model.ArchivedSessionRepository;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.model.ModelRepository;
import com.openrouter.relay.model.Session;
import com.openrouter.relay.model.SessionEntity;
import com.openrouter.relay.model.SessionRepository;
import com.openrouter.relay.session.SessionConversationManager;
import com.openrouter.relay.session.SessionRetentionScheduler;
import com.openrouter.relay.session.SessionStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = RelayApplication.class, properties = {
    "spring.datasource.url=jdbc:sqlite:target/test-relay.db",
    "spring.jpa.hibernate.ddl-auto=create-drop"
})
class RelayApplicationTests {

    @Autowired
    private ModelRegistry modelRegistry;

    @Autowired
    private ModelRepository modelRepository;

    @Autowired
    private SessionStore sessionStore;

    @Autowired
    private SessionRepository sessionRepository;

    @Autowired
    private ArchivedSessionRepository archivedSessionRepository;

    @Autowired
    private SessionRetentionScheduler sessionRetentionScheduler;

    @Test
    void contextLoadsAndModelRegistrySeedsDefaults() {
        assertThat(modelRepository.count()).isGreaterThanOrEqualTo(6);
        List<ModelInfo> models = modelRegistry.listEnabled();
        assertThat(models).extracting(ModelInfo::getId)
                .contains("z-ai/glm-5.3:free", "nvidia/nemotron-3.5-super-vl:free");
    }

    @Test
    void archivesInactiveSessionAndRestoresItWhenConversationContinues() {
        Session created = sessionStore.create("archive-user", "archive-key");
        LocalDateTime now = LocalDateTime.now();
        SessionEntity stale = sessionRepository.findById(created.getId()).orElseThrow();
        stale.setUpdatedAt(now.minusDays(10));
        stale.setExpiresAt(now.plusDays(20));
        sessionRepository.save(stale);

        sessionRetentionScheduler.maintainSessions();

        assertThat(sessionRepository.findById(created.getId())).isEmpty();
        assertThat(archivedSessionRepository.findById(created.getId())).isPresent();
        Session archived = sessionStore.find(created.getId()).orElseThrow();
        assertThat(archived.getStatus()).isEqualTo("archived");
        assertThat(sessionStore.list("archive-user")).extracting(Session::getId)
                .doesNotContain(created.getId());

        Session restored = sessionStore.append(created.getId(),
                Message.builder().role("user").content("继续归档会话").build(), "model-restored");

        assertThat(restored.getStatus()).isEqualTo("active");
        assertThat(restored.getMessages()).extracting(Message::getContent).containsExactly("继续归档会话");
        assertThat(sessionRepository.findById(created.getId())).isPresent();
        assertThat(archivedSessionRepository.findById(created.getId())).isEmpty();
        assertThat(sessionStore.list("archive-user")).extracting(Session::getId)
                .contains(created.getId());
    }

    @Test
    void restoresArchivedHistoryAndContinuesWithAnotherModel() {
        Session created = sessionStore.create("archive-continue-user", "archive-continue-key");
        sessionStore.append(created.getId(), Message.builder().role("user").content("first").build(), "model-a");
        sessionStore.append(created.getId(), Message.builder().role("assistant").content("first-answer").build(), "model-a");
        LocalDateTime now = LocalDateTime.now();
        SessionEntity stale = sessionRepository.findById(created.getId()).orElseThrow();
        stale.setUpdatedAt(now.minusDays(10));
        stale.setExpiresAt(now.plusDays(20));
        sessionRepository.save(stale);
        sessionRetentionScheduler.maintainSessions();

        SessionConversationManager manager = new SessionConversationManager(sessionStore);
        ChatRequest request = ChatRequest.builder().sessionId(created.getId())
                .messages(List.of(Message.builder().role("user").content("second").build()))
                .build();
        SessionConversationManager.SessionTurn turn = manager.begin(
                request, "archive-continue-user", "archive-continue-key");

        assertThat(request.getMessages()).extracting(Message::getContent)
                .containsExactly("first", "first-answer", "second");
        turn.complete("model-b", Message.builder().role("assistant").content("second-answer").build());

        Session restored = sessionStore.find(created.getId()).orElseThrow();
        assertThat(restored.getStatus()).isEqualTo("active");
        assertThat(restored.getMessages()).extracting(Message::getContent)
                .containsExactly("first", "first-answer", "second", "second-answer");
        assertThat(restored.getCurrentModel()).isEqualTo("model-b");
        assertThat(archivedSessionRepository.findById(created.getId())).isEmpty();
    }
}
