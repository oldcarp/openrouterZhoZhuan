package com.openrouter.relay.traffic;

public interface ModelTrafficProfileProvider {

    ModelTrafficProfile profile(String modelId);

    double trafficScore(String modelId);

    default double trafficScore(String modelId, com.openrouter.relay.scheduler.strategy.SchedulingContext context) {
        return trafficScore(modelId);
    }

    ModelTrafficProfileProvider NONE = new ModelTrafficProfileProvider() {
        @Override
        public ModelTrafficProfile profile(String modelId) {
            return ModelTrafficProfile.EMPTY;
        }

        @Override
        public double trafficScore(String modelId) {
            return 0.5D;
        }
    };
}