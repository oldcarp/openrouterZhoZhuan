package com.openrouter.relay.scheduler.fallback;

import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class SwitchAuditService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_LIST_SIZE = 1000;
    private static final Sort DEFAULT_SORT = Sort.by(
            Sort.Order.desc("switchTime"), Sort.Order.desc("id"));

    private final SwitchRecordRepository repository;
    private final EntityManager entityManager;

    public SwitchAuditService(SwitchRecordRepository repository, EntityManager entityManager) {
        this.repository = repository;
        this.entityManager = entityManager;
    }

    @Transactional(readOnly = true)
    public Page<SwitchRecord> search(SwitchQuery query, int page, int size) {
        SwitchQuery normalized = query == null ? SwitchQuery.empty() : query;
        Pageable pageable = PageRequest.of(Math.max(0, page),
                Math.min(MAX_PAGE_SIZE, Math.max(1, size)), DEFAULT_SORT);
        return repository.findAll(specification(normalized), pageable).map(SwitchRecordMapper::toRecord);
    }

    @Transactional(readOnly = true)
    public List<SwitchRecord> list(SwitchQuery query, int limit) {
        SwitchQuery normalized = query == null ? SwitchQuery.empty() : query;
        int normalizedLimit = Math.min(MAX_LIST_SIZE, Math.max(1, limit));
        Pageable pageable = PageRequest.of(0, normalizedLimit, DEFAULT_SORT);
        return repository.findAll(specification(normalized), pageable).stream()
                .map(SwitchRecordMapper::toRecord)
                .toList();
    }

    @Transactional(readOnly = true)
    public SwitchStatistics stats(SwitchQuery query) {
        SwitchQuery normalized = query == null ? SwitchQuery.empty() : query;
        Object[] summary = summary(normalized);
        long total = toLong(summary[0]);
        long totalBackoff = toLong(summary[1]);
        long totalRetries = toLong(summary[2]);
        double averageBackoff = total == 0L ? 0.0D : (double) totalBackoff / total;
        return new SwitchStatistics(
                total,
                totalRetries,
                totalBackoff,
                averageBackoff,
                toLocalDateTime(summary[3]),
                toLocalDateTime(summary[4]),
                groupedCounts(normalized, "reason"),
                groupedCounts(normalized, "status"),
                groupedCounts(normalized, "fromModel"),
                groupedCounts(normalized, "toModel"),
                groupedCounts(normalized, "upstreamStatus")
        );
    }

    private Specification<SwitchRecordEntity> specification(SwitchQuery query) {
        return (root, criteriaQuery, builder) -> {
            Predicate[] predicates = predicates(builder, root, query);
            return predicates.length == 0 ? builder.conjunction() : builder.and(predicates);
        };
    }

    private Object[] summary(SwitchQuery query) {
        CriteriaBuilder builder = entityManager.getCriteriaBuilder();
        CriteriaQuery<Object[]> criteria = builder.createQuery(Object[].class);
        Root<SwitchRecordEntity> root = criteria.from(SwitchRecordEntity.class);
        Expression<LocalDateTime> time = root.get("switchTime");
        Expression<Long> backoff = builder.sum(builder.coalesce(root.<Long>get("backoffMillis"), 0L));
        Expression<Long> retries = builder.sum(builder.coalesce(root.<Long>get("retryCount"), 0L));
        criteria.multiselect(builder.count(root), backoff, retries,
                builder.least(time), builder.greatest(time));
        Predicate[] predicates = predicates(builder, root, query);
        if (predicates.length > 0) {
            criteria.where(predicates);
        }
        return entityManager.createQuery(criteria).getSingleResult();
    }

    private Map<String, Long> groupedCounts(SwitchQuery query, String attribute) {
        CriteriaBuilder builder = entityManager.getCriteriaBuilder();
        CriteriaQuery<Object[]> criteria = builder.createQuery(Object[].class);
        Root<SwitchRecordEntity> root = criteria.from(SwitchRecordEntity.class);
        Expression<?> grouping = root.get(attribute);
        criteria.multiselect(grouping, builder.count(root));
        criteria.groupBy(grouping);
        Predicate[] predicates = predicates(builder, root, query);
        if (predicates.length > 0) {
            criteria.where(predicates);
        }
        List<Object[]> rows = entityManager.createQuery(criteria).getResultList();
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Object[] row : rows) {
            String key = row[0] == null ? "unknown" : String.valueOf(row[0]);
            counts.put(key, toLong(row[1]));
        }
        return sortCounts(counts);
    }

    private Predicate[] predicates(CriteriaBuilder builder, Root<SwitchRecordEntity> root, SwitchQuery query) {
        List<Predicate> predicates = new ArrayList<>();
        if (query.sessionId() != null) {
            predicates.add(builder.equal(root.get("sessionId"), query.sessionId()));
        }
        if (query.fromModel() != null) {
            predicates.add(builder.equal(root.get("fromModel"), query.fromModel()));
        }
        if (query.toModel() != null) {
            predicates.add(builder.equal(root.get("toModel"), query.toModel()));
        }
        if (query.reason() != null) {
            predicates.add(builder.equal(root.get("reason"), query.reason()));
        }
        if (query.status() != null) {
            predicates.add(builder.equal(root.get("status"), query.status()));
        }
        if (query.userId() != null) {
            predicates.add(builder.equal(root.get("userId"), query.userId()));
        }
        if (query.apiKeyId() != null) {
            predicates.add(builder.equal(root.get("apiKeyId"), query.apiKeyId()));
        }
        if (query.upstreamStatus() != null) {
            predicates.add(builder.equal(root.get("upstreamStatus"), query.upstreamStatus()));
        }
        if (query.fromTime() != null) {
            predicates.add(builder.greaterThanOrEqualTo(root.<LocalDateTime>get("switchTime"), query.fromTime()));
        }
        if (query.toTime() != null) {
            predicates.add(builder.lessThanOrEqualTo(root.<LocalDateTime>get("switchTime"), query.toTime()));
        }
        return predicates.toArray(Predicate[]::new);
    }

    private Map<String, Long> sortCounts(Map<String, Long> counts) {
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                        (left, right) -> left, LinkedHashMap::new));
    }

    private long toLong(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private LocalDateTime toLocalDateTime(Object value) {
        if (value instanceof LocalDateTime dateTime) {
            return dateTime;
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toLocalDateTime();
        }
        return null;
    }
}