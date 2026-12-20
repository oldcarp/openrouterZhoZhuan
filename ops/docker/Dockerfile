# syntax=docker/dockerfile:1.7
ARG VERSION=1.0.0-SNAPSHOT
ARG VCS_REF=unknown
ARG BUILD_DATE=unknown
ARG SOURCE_URL=https://github.com/oldcarp/openrouterZhoZhuan

FROM maven:3.9-eclipse-temurin-21 AS build
ARG VERSION
WORKDIR /workspace
COPY pom.xml ./
RUN mvn -B -ntp -DskipTests dependency:go-offline
COPY src ./src
RUN mvn -B -ntp -DskipTests -Drevision="$VERSION" package

FROM eclipse-temurin:21-jre-jammy AS runtime
ARG VERSION
ARG VCS_REF
ARG BUILD_DATE
ARG SOURCE_URL
LABEL org.opencontainers.image.title="OpenRouter Free Model API Relay" \
      org.opencontainers.image.description="OpenRouter free-model API relay with routing, quota, failover and multi-instance coordination" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.revision="${VCS_REF}" \
      org.opencontainers.image.created="${BUILD_DATE}" \
      org.opencontainers.image.source="${SOURCE_URL}" \
      org.opencontainers.image.licenses="NOASSERTION"

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system relay \
    && useradd --system --gid relay --home-dir /app --shell /usr/sbin/nologin relay \
    && mkdir -p /app/data /app/logs \
    && chown -R relay:relay /app
WORKDIR /app
COPY --from=build --chown=relay:relay /workspace/target/openrouter-relay-*.jar /app/app.jar

ENV SPRING_PROFILES_ACTIVE=postgres \
    JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+UseG1GC"
USER relay
EXPOSE 8080
VOLUME ["/app/data"]

HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8080/healthz || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]