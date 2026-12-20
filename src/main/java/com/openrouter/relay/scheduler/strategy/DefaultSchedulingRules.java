package com.openrouter.relay.scheduler.strategy;

import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.traffic.ModelTrafficProfileProvider;

import java.util.List;

/**
 * 默认可插拔评分规则集合。规则权重与分项分数可按部署需求替换或重新组合。
 */
public final class DefaultSchedulingRules {

    private DefaultSchedulingRules() {
    }

    public static List<ModelScoringRule> create() {
        return create(ModelTrafficProfileProvider.NONE);
    }

    public static List<ModelScoringRule> create(ModelTrafficProfileProvider trafficProfileProvider) {
        return List.of(
                new QuotaUsageScoreRule(),
                new HealthScoreRule(),
                new PriorityScoreRule(),
                new ContextFitScoreRule(),
                new ModelCostScoreRule(),
                new TrafficPerformanceScoreRule(trafficProfileProvider),
                new RequestTypeScoreRule());
    }

    public static final class QuotaUsageScoreRule implements ModelScoringRule {
        @Override
        public String name() {
            return "quota_usage";
        }

        @Override
        public double weight() {
            return 1.0D;
        }

        @Override
        public double score(ModelInfo model, SchedulingContext context, int usedToday) {
            double weightedUsed = Math.max(0, usedToday) * Math.max(0.1D, context.requestWeight());
            return Math.min(1.0D, Math.log1p(weightedUsed) / 20.0D);
        }
    }

    public static final class HealthScoreRule implements ModelScoringRule {
        @Override
        public String name() {
            return "health";
        }

        @Override
        public double weight() {
            return 2.0D;
        }

        @Override
        public double score(ModelInfo model, SchedulingContext context, int usedToday) {
            if (model.getHealthScore() == null) {
                return 0.5D;
            }
            return 1.0D - clamp(model.getHealthScore() / 100.0D);
        }
    }

    public static final class PriorityScoreRule implements ModelScoringRule {
        @Override
        public String name() {
            return "priority";
        }

        @Override
        public double weight() {
            return 0.5D;
        }

        @Override
        public double score(ModelInfo model, SchedulingContext context, int usedToday) {
            return parsePriority(model.getPriority()) / 99.0D;
        }
    }

    public static final class ContextFitScoreRule implements ModelScoringRule {
        @Override
        public String name() {
            return "context_fit";
        }

        @Override
        public double weight() {
            return 1.5D;
        }

        @Override
        public double score(ModelInfo model, SchedulingContext context, int usedToday) {
            long available = model.getContextLength() == null ? 0L : Math.max(0L, model.getContextLength());
            int required = Math.max(1, context.requiredContextTokens());
            if (available <= 0L) {
                return 1.0D;
            }
            if (available < required) {
                return clamp(0.5D + 0.5D * (1.0D - (double) available / required));
            }
            double ratio = (double) available / required;
            return clamp(0.2D * Math.max(0.0D, ratio - 1.0D));
        }
    }

    public static final class ModelCostScoreRule implements ModelScoringRule {
        @Override
        public String name() {
            return "model_cost";
        }

        @Override
        public double weight() {
            return 1.5D;
        }

        @Override
        public double score(ModelInfo model, SchedulingContext context, int usedToday) {
            if (model.getInputCost() == null && model.getOutputCost() == null) {
                return 0.5D;
            }
            double input = model.getInputCost() == null ? 0.0D : Math.max(0.0D, model.getInputCost());
            double output = model.getOutputCost() == null ? 0.0D : Math.max(0.0D, model.getOutputCost());
            return clamp((input + output) * 1_000_000.0D / 10.0D);
        }
    }

    public static final class RequestTypeScoreRule implements ModelScoringRule {
        @Override
        public String name() {
            return "request_type";
        }

        @Override
        public double weight() {
            return 1.0D;
        }

        @Override
        public double score(ModelInfo model, SchedulingContext context, int usedToday) {
            if (context.requestType() == RequestType.TOOL_CALL) {
                return Boolean.TRUE.equals(model.getTools()) ? 0.0D : 1.0D;
            }
            return 0.0D;
        }
    }

    public static final class TrafficPerformanceScoreRule implements ModelScoringRule {

        private final ModelTrafficProfileProvider trafficProfileProvider;

        public TrafficPerformanceScoreRule(ModelTrafficProfileProvider trafficProfileProvider) {
            this.trafficProfileProvider = trafficProfileProvider == null
                    ? ModelTrafficProfileProvider.NONE : trafficProfileProvider;
        }

        @Override
        public String name() {
            return "traffic_performance";
        }

        @Override
        public double weight() {
            return 1.0D;
        }

        @Override
        public double score(ModelInfo model, SchedulingContext context, int usedToday) {
            return clamp(trafficProfileProvider.trafficScore(model.getId(), context));
        }
    }

    private static double clamp(double value) {
        return Math.max(0.0D, Math.min(1.0D, value));
    }

    private static int parsePriority(String priority) {
        try {
            return Math.max(0, Math.min(99, Integer.parseInt(priority == null ? "99" : priority)));
        } catch (NumberFormatException exception) {
            return 99;
        }
    }
}