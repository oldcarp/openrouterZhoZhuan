package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.OperationalEventRequest;
import com.openrouter.relay.api.dto.OperationalEventResponse;
import com.openrouter.relay.api.dto.OperationalEventSummaryResponse;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.operations.OperationalEventService;
import com.openrouter.relay.operations.OperationalEventSpec;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/admin/operations")
@RequiredArgsConstructor
public class AdminOperationsController {

    private final OperationalEventService eventService;

    @PostMapping("/events")
    public OperationalEventResponse record(@RequestBody OperationalEventRequest body,
                                           HttpServletRequest request) {
        requireAdmin(request);
        OperationalEventSpec spec = body == null ? null : new OperationalEventSpec(
                body.getEventType(), body.getStatus(), body.getSource(), body.getOccurredAt(), body.getDetails());
        return OperationalEventResponse.from(eventService.record(spec));
    }

    @GetMapping("/events/summary")
    public OperationalEventSummaryResponse summary(@RequestParam(defaultValue = "7") int days,
                                                   HttpServletRequest request) {
        requireAdmin(request);
        return OperationalEventSummaryResponse.from(eventService.summary(days));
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