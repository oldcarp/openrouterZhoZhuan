package com.openrouter.relay.api.controller;

import com.openrouter.relay.api.dto.GovernanceTrendResponse;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.governance.DataGovernanceExportService;
import com.openrouter.relay.governance.DataGovernanceTrendService;
import com.openrouter.relay.model.UserEntity;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/v1/admin/governance")
@RequiredArgsConstructor
public class AdminGovernanceAnalyticsController {

    private final DataGovernanceTrendService trendService;
    private final DataGovernanceExportService exportService;
    private final ManagementAuditService auditService;

    @GetMapping("/trends")
    public GovernanceTrendResponse trends(@RequestParam(defaultValue = "14") int days,
                                          @RequestParam(required = false) Integer horizonDays,
                                          HttpServletRequest request) {
        requireAdmin(request);
        return GovernanceTrendResponse.from(trendService.report(days, horizonDays));
    }

    @GetMapping("/export")
    public void export(@RequestParam String dataset,
                       @RequestParam(required = false) String from,
                       @RequestParam(required = false) String to,
                       @RequestParam(required = false) Integer limit,
                       @RequestParam(defaultValue = "csv") String format,
                       HttpServletRequest request,
                       HttpServletResponse response) throws IOException {
        requireAdmin(request);
        LocalDate toDate = parseDate(to, LocalDate.now(), "to");
        LocalDate fromDate = parseDate(from, toDate.minusDays(29), "from");
        String safeDataset = dataset.replaceAll("[^A-Za-z0-9_-]", "_");
        String safeFormat = format.replaceAll("[^A-Za-z0-9_-]", "_").toLowerCase();
        String extension = "jsonl".equals(safeFormat) ? "jsonl" : "csv";
        response.setContentType("jsonl".equals(safeFormat)
                ? "application/x-ndjson;charset=UTF-8" : "text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=\"governance-" + safeDataset + "-"
                + LocalDateTime.now().withNano(0).toString().replace(':', '-') + "." + extension + "\"");
        long count = exportService.export(dataset, fromDate, toDate, limit, format, response.getOutputStream());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("dataset", dataset);
        details.put("from", fromDate.toString());
        details.put("to", toDate.toString());
        details.put("format", format);
        details.put("limit", limit);
        details.put("exportedRows", count);
        auditService.record(request, "governance.export", "GOVERNANCE_EXPORT", dataset, details);
    }

    private LocalDate parseDate(String value, LocalDate fallback, String field) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException exception) {
            throw ApiException.badRequest(field + " 必须为 ISO-8601 日期");
        }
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