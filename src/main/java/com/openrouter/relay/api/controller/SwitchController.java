package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.SwitchRecordPageResponse;
import com.openrouter.relay.api.dto.SwitchStatsResponse;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.scheduler.fallback.SwitchAuditService;
import com.openrouter.relay.scheduler.fallback.SwitchQuery;
import com.openrouter.relay.scheduler.fallback.SwitchRecord;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;

@RestController
@RequestMapping("/v1/switches")
@RequiredArgsConstructor
public class SwitchController {

    private static final int LEGACY_LIST_LIMIT = 1000;

    private final SwitchAuditService switchAuditService;

    @GetMapping
    public List<SwitchRecord> list(HttpServletRequest request) {
        SwitchQuery query = SwitchQuery.empty().scopedToUser(userScope(request));
        return switchAuditService.list(query, LEGACY_LIST_LIMIT);
    }

    @GetMapping("/page")
    public SwitchRecordPageResponse page(@RequestParam(required = false) String sessionId,
                                         @RequestParam(required = false) String fromModel,
                                         @RequestParam(required = false) String toModel,
                                         @RequestParam(required = false) String reason,
                                         @RequestParam(required = false) String status,
                                         @RequestParam(required = false) String userId,
                                         @RequestParam(required = false) String apiKeyId,
                                         @RequestParam(required = false) Integer upstreamStatus,
                                         @RequestParam(required = false) String from,
                                         @RequestParam(required = false) String to,
                                         @RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = "20") int size,
                                         HttpServletRequest request) {
        SwitchQuery query = buildQuery(sessionId, fromModel, toModel, reason, status,
                userId, apiKeyId, upstreamStatus, from, to, request);
        Page<SwitchRecord> result = switchAuditService.search(query, page, size);
        return SwitchRecordPageResponse.builder()
                .page(result.getNumber())
                .size(result.getSize())
                .totalElements(result.getTotalElements())
                .totalPages(result.getTotalPages())
                .items(result.getContent())
                .build();
    }

    @GetMapping("/stats")
    public SwitchStatsResponse stats(@RequestParam(required = false) String sessionId,
                                     @RequestParam(required = false) String fromModel,
                                     @RequestParam(required = false) String toModel,
                                     @RequestParam(required = false) String reason,
                                     @RequestParam(required = false) String status,
                                     @RequestParam(required = false) String userId,
                                     @RequestParam(required = false) String apiKeyId,
                                     @RequestParam(required = false) Integer upstreamStatus,
                                     @RequestParam(required = false) String from,
                                     @RequestParam(required = false) String to,
                                     HttpServletRequest request) {
        SwitchQuery query = buildQuery(sessionId, fromModel, toModel, reason, status,
                userId, apiKeyId, upstreamStatus, from, to, request);
        return SwitchStatsResponse.from(switchAuditService.stats(query));
    }

    private SwitchQuery buildQuery(String sessionId, String fromModel, String toModel,
                                   String reason, String status, String userId, String apiKeyId,
                                   Integer upstreamStatus, String from, String to,
                                   HttpServletRequest request) {
        SwitchQuery query = new SwitchQuery(sessionId, fromModel, toModel, reason, status,
                userId, apiKeyId, upstreamStatus,
                parseDateTime(from, "from"), parseDateTime(to, "to"));
        return query.scopedToUser(userScope(request));
    }

    private String userScope(HttpServletRequest request) {
        UserEntity user = authenticatedUser(request);
        return "ADMIN".equalsIgnoreCase(user.getRole()) ? null : user.getId();
    }

    private UserEntity authenticatedUser(HttpServletRequest request) {
        Object attribute = request.getAttribute("relay.user");
        if (attribute instanceof UserEntity user) {
            return user;
        }
        throw ApiException.unauthorized("未认证用户");
    }

    private LocalDateTime parseDateTime(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(value.trim());
        } catch (DateTimeParseException exception) {
            throw ApiException.badRequest(field + " 必须为 ISO-8601 本地日期时间");
        }
    }
}