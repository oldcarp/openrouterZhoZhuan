package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.ArchivedSessionCleanupRequest;
import com.openrouter.relay.api.dto.ArchivedSessionCleanupResponse;
import com.openrouter.relay.api.dto.ArchivedSessionDetailResponse;
import com.openrouter.relay.api.dto.ArchivedSessionPageResponse;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ArchivedSessionEntity;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.Session;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.session.SessionArchiveService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminSessionArchiveControllerTest {

    private final SessionArchiveService archiveService = mock(SessionArchiveService.class);
    private final ManagementAuditService auditService = mock(ManagementAuditService.class);
    private final AdminSessionArchiveController controller = new AdminSessionArchiveController(archiveService, auditService);

    @Test
    void rejectsNonAdminUser() {
        HttpServletRequest request = request(user("USER"));

        assertThatThrownBy(() -> controller.list(null, 0, 20, request))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(403));
    }

    @Test
    void adminListsArchivedSessions() {
        ArchivedSessionEntity entity = archived("s-1");
        when(archiveService.listArchived("u-1", 0, 20))
                .thenReturn(new PageImpl<>(List.of(entity), PageRequest.of(0, 20), 1));

        ArchivedSessionPageResponse response = controller.list("u-1", 0, 20, request(user("ADMIN")));

        assertThat(response.getTotalElements()).isEqualTo(1);
        assertThat(response.getItems()).singleElement()
                .satisfies(item -> {
                    assertThat(item.getId()).isEqualTo("s-1");
                    assertThat(item.getMessageCount()).isEqualTo(2);
                    assertThat(item.getArchivedAt()).isNotNull();
                });
    }

    @Test
    void adminRestoresAndCleansArchivedSessions() {
        Session restored = Session.builder()
                .id("s-1")
                .userId("u-1")
                .apiKeyId("key-1")
                .currentModel("model-a")
                .status("active")
                .messages(List.of(Message.builder().role("user").content("hello").build()))
                .messageCount(1)
                .createdAt(LocalDateTime.now().minusDays(2))
                .updatedAt(LocalDateTime.now())
                .expiresAt(LocalDateTime.now().plusDays(30))
                .build();
        when(archiveService.restore("s-1")).thenReturn(restored);
        LocalDateTime cutoff = LocalDateTime.now();
        when(archiveService.cleanup(eq(cutoff), eq(null), eq(10), eq(true)))
                .thenReturn(new SessionArchiveService.CleanupResult(2, 0, 0, 0, true, 10, cutoff, null));
        HttpServletRequest request = request(user("ADMIN"));

        ArchivedSessionDetailResponse restoredResponse = controller.restore("s-1", request);
        ArchivedSessionCleanupRequest cleanupRequest = new ArchivedSessionCleanupRequest();
        cleanupRequest.setArchivedBefore(cutoff);
        cleanupRequest.setLimit(10);
        cleanupRequest.setDryRun(true);
        ArchivedSessionCleanupResponse cleanupResponse = controller.cleanup(cleanupRequest, request);

        assertThat(restoredResponse.getStatus()).isEqualTo("active");
        assertThat(restoredResponse.getArchivedAt()).isNull();
        assertThat(restoredResponse.getMessages()).extracting(Message::getContent).containsExactly("hello");
        assertThat(cleanupResponse.getMatched()).isEqualTo(2);
        assertThat(cleanupResponse.isDryRun()).isTrue();
        verify(auditService).record(eq(request), eq("session.archive.restore"), eq("SESSION"),
                eq("s-1"), org.mockito.ArgumentMatchers.anyMap());
        verify(auditService).record(eq(request), eq("session.archive.cleanup.dry_run"),
                eq("SESSION_ARCHIVE"), eq("archived_sessions"), org.mockito.ArgumentMatchers.anyMap());
    }

    private ArchivedSessionEntity archived(String id) {
        ArchivedSessionEntity entity = new ArchivedSessionEntity();
        entity.setId(id);
        entity.setUserId("u-1");
        entity.setApiKeyId("key-1");
        entity.setCurrentModel("model-a");
        entity.setMessageCount(2);
        entity.setCreatedAt(LocalDateTime.now().minusDays(10));
        entity.setUpdatedAt(LocalDateTime.now().minusDays(8));
        entity.setExpiresAt(LocalDateTime.now().plusDays(20));
        entity.setArchivedAt(LocalDateTime.now().minusDays(2));
        return entity;
    }

    private HttpServletRequest request(UserEntity user) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute("relay.user")).thenReturn(user);
        return request;
    }

    private UserEntity user(String role) {
        UserEntity user = new UserEntity();
        user.setId("admin-1");
        user.setUsername("admin");
        user.setRole(role);
        return user;
    }
}