package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.ArchivedSessionCleanupRequest;
import com.openrouter.relay.api.dto.ArchivedSessionCleanupResponse;
import com.openrouter.relay.api.dto.ArchivedSessionDetailResponse;
import com.openrouter.relay.api.dto.ArchivedSessionPageResponse;
import com.openrouter.relay.api.dto.ArchivedSessionStatsResponse;
import com.openrouter.relay.api.dto.ArchivedSessionSummaryResponse;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ArchivedSessionEntity;
import com.openrouter.relay.model.Session;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.session.SessionArchiveService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/admin/sessions/archived")
@RequiredArgsConstructor
public class AdminSessionArchiveController {

    private final SessionArchiveService archiveService;
    private final ManagementAuditService auditService;

    @GetMapping
    public ArchivedSessionPageResponse list(@RequestParam(required = false) String userId,
                                            @RequestParam(defaultValue = "0") int page,
                                            @RequestParam(defaultValue = "20") int size,
                                            HttpServletRequest request) {
        requireAdmin(request);
        Page<ArchivedSessionEntity> result = archiveService.listArchived(userId, page, size);
        List<ArchivedSessionSummaryResponse> items = result.getContent().stream()
                .map(ArchivedSessionSummaryResponse::from)
                .toList();
        return ArchivedSessionPageResponse.builder()
                .page(result.getNumber())
                .size(result.getSize())
                .totalElements(result.getTotalElements())
                .totalPages(result.getTotalPages())
                .items(items)
                .build();
    }

    @GetMapping("/stats")
    public ArchivedSessionStatsResponse stats(HttpServletRequest request) {
        requireAdmin(request);
        return ArchivedSessionStatsResponse.from(archiveService.stats());
    }

    @GetMapping("/{sessionId}")
    public ArchivedSessionDetailResponse detail(@PathVariable String sessionId,
                                                HttpServletRequest request) {
        requireAdmin(request);
        ArchivedSessionEntity archived = archiveService.findArchived(sessionId);
        return ArchivedSessionDetailResponse.builder()
                .id(archived.getId())
                .userId(archived.getUserId())
                .apiKeyId(archived.getApiKeyId())
                .title(archived.getTitle())
                .currentModel(archived.getCurrentModel())
                .status("archived")
                .messages(archiveService.messages(archived))
                .messageCount(archived.getMessageCount())
                .createdAt(archived.getCreatedAt())
                .updatedAt(archived.getUpdatedAt())
                .expiresAt(archived.getExpiresAt())
                .archivedAt(archived.getArchivedAt())
                .build();
    }

    @PostMapping("/{sessionId}/restore")
    public ArchivedSessionDetailResponse restore(@PathVariable String sessionId,
                                                 HttpServletRequest request) {
        requireAdmin(request);
        Session session = archiveService.restore(sessionId);
        Map<String, Object> auditDetails = new LinkedHashMap<>();
        auditDetails.put("userId", session.getUserId());
        auditDetails.put("messageCount", session.getMessageCount());
        auditService.record(request, "session.archive.restore", "SESSION", session.getId(), auditDetails);
        return ArchivedSessionDetailResponse.builder()
                .id(session.getId())
                .userId(session.getUserId())
                .apiKeyId(session.getApiKeyId())
                .title(session.getTitle())
                .currentModel(session.getCurrentModel())
                .status(session.getStatus())
                .messages(session.getMessages())
                .messageCount(session.getMessageCount())
                .createdAt(session.getCreatedAt())
                .updatedAt(session.getUpdatedAt())
                .expiresAt(session.getExpiresAt())
                .archivedAt(null)
                .build();
    }

    @PostMapping("/cleanup")
    public ArchivedSessionCleanupResponse cleanup(@RequestBody(required = false) ArchivedSessionCleanupRequest body,
                                                  HttpServletRequest request) {
        requireAdmin(request);
        ArchivedSessionCleanupRequest requestBody = body == null ? new ArchivedSessionCleanupRequest() : body;
        SessionArchiveService.CleanupResult result = archiveService.cleanup(
                requestBody.getArchivedBefore(),
                requestBody.getExpiredBefore(),
                requestBody.getLimit(),
                Boolean.TRUE.equals(requestBody.getDryRun()));
        Map<String, Object> auditDetails = new LinkedHashMap<>();
        auditDetails.put("matched", result.matched());
        auditDetails.put("deleted", result.deleted());
        auditDetails.put("skippedLocked", result.skippedLocked());
        auditDetails.put("skippedChanged", result.skippedChanged());
        auditDetails.put("dryRun", result.dryRun());
        auditDetails.put("limit", result.limit());
        auditDetails.put("archivedBefore", result.archivedBefore());
        auditDetails.put("expiredBefore", result.expiredBefore());
        auditService.record(request, result.dryRun() ? "session.archive.cleanup.dry_run"
                        : "session.archive.cleanup", "SESSION_ARCHIVE", "archived_sessions", auditDetails);
        return ArchivedSessionCleanupResponse.from(result);
    }

    private void requireAdmin(HttpServletRequest request) {
        Object attribute = request.getAttribute("relay.user");
        if (!(attribute instanceof UserEntity user)) {
            throw ApiException.unauthorized("未认证用户");
        }
        if (!"ADMIN".equalsIgnoreCase(user.getRole())) {
            throw ApiException.forbidden("需要管理员权限");
        }
    }
}