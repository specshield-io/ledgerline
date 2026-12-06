# syntax=docker/dockerfile:1
# Production image for Ledgerline (SpecShield Labs internal demonstration, synthetic data only).
# Base images are pinned by multi-arch index digest; Dependabot (docker ecosystem) keeps them current.
#
#   docker build --build-arg GIT_SHA=$(git rev-parse --short HEAD) --build-arg APP_VERSION=1.0.0 -t ledgerline-api .
#
# Two stages. The console is not a separate Node stage on purpose: the Maven build that CI tests also builds the console
# with the Node and npm versions pinned in ledgerline-api/pom.xml, so the image and CI cannot drift apart.
# The runtime runs as UID 10001, works with a read-only root filesystem (only /tmp must be writable; mount a tmpfs),
# and has no HEALTHCHECK: the platform checks GET /actuator/health (compose healthcheck, load balancer target group).

# ---- Build stage -------------------------------------------------------------
FROM eclipse-temurin:25-jdk-noble@sha256:4ddc1a8bdaf283421df5487411aff10b797ccf1e06a339041005114c8f489b5c AS build
WORKDIR /workspace

# mvnw falls back to the .tar.gz distribution when unzip is missing, which would not match the pinned
# distributionSha256Sum (computed for the -bin.zip). Install unzip so every platform verifies the same file.
RUN apt-get update \
 && apt-get install -y --no-install-recommends unzip \
 && rm -rf /var/lib/apt/lists/*

# Copy build descriptors first so dependency resolution is cached between source changes.
COPY mvnw ./
COPY .mvn/ .mvn/
COPY pom.xml ./
COPY ledgerline-api/pom.xml ledgerline-api/
# Maven Central rate-limits busy CI runners (HTTP 429). Maven retries artifact downloads itself (.mvn/maven.config), but
# the wrapper's download of Maven has no retry, so both Maven steps run up to 3 times.
RUN --mount=type=cache,target=/root/.m2 \
    for attempt in 1 2 3; do \
      ./mvnw -B -q -pl ledgerline-api dependency:go-offline && break; \
      [ "$attempt" -lt 3 ] || exit 1; \
      echo "Maven attempt $attempt failed; retrying in $((attempt * 30)) s"; sleep $((attempt * 30)); \
    done

COPY ledgerline-api/src ledgerline-api/src
# The operations console is built by the same Maven run (Node and npm are downloaded, pinned, into ops-console/node)
# and packaged into the jar's static/ folder, so one container serves both.
COPY ops-console/ ops-console/
# Tests run in CI (`./mvnw verify`), not inside the image build.
RUN --mount=type=cache,target=/root/.m2 --mount=type=cache,target=/root/.npm \
    for attempt in 1 2 3; do \
      ./mvnw -B -q -pl ledgerline-api package -DskipTests && break; \
      [ "$attempt" -lt 3 ] || exit 1; \
      echo "Maven attempt $attempt failed; retrying in $((attempt * 30)) s"; sleep $((attempt * 30)); \
    done \
 && cp ledgerline-api/target/ledgerline-api-*.jar /workspace/app.jar \
 && java -Djarmode=tools -jar /workspace/app.jar extract --layers --destination /workspace/extracted
# Extracted as app.jar + lib/*.jar (no launcher): the JVM AOT cache below only supports a classpath of jar files.

# ---- Runtime stage -----------------------------------------------------------
FROM eclipse-temurin:25-jre-noble@sha256:f3dd0838e69b881cc382237d5901e74ae3705b1056ad964b2e0e523b174fef99
# Reported by GET /api/v1/meta and in the image labels.
ARG GIT_SHA=unknown
ARG APP_VERSION=dev
LABEL org.opencontainers.image.title="ledgerline-api" \
      org.opencontainers.image.description="SpecShield Labs internal demonstration. Synthetic data only." \
      org.opencontainers.image.licenses="Apache-2.0" \
      org.opencontainers.image.source="https://github.com/specshield-io/ledgerline" \
      org.opencontainers.image.revision="${GIT_SHA}" \
      org.opencontainers.image.version="${APP_VERSION}"

RUN groupadd --system --gid 10001 ledgerline \
 && useradd --system --uid 10001 --gid ledgerline --no-create-home --shell /usr/sbin/nologin ledgerline

WORKDIR /app
# Spring Boot layers, least to most frequently changing.
COPY --from=build --chown=ledgerline:ledgerline /workspace/extracted/dependencies/ ./
COPY --from=build --chown=ledgerline:ledgerline /workspace/extracted/spring-boot-loader/ ./
COPY --from=build --chown=ledgerline:ledgerline /workspace/extracted/snapshot-dependencies/ ./
COPY --from=build --chown=ledgerline:ledgerline /workspace/extracted/application/ ./

# JVM AOT cache (JEP 483 and 514, Java 25), the successor of CDS: a training run records the classes loaded and linked
# while the Spring context starts, and every later start reuses them. It roughly halves startup (measured numbers in
# docs/runbook.md#1-build-the-image). Spring's own AOT mode (spring.aot.enabled) is not used: it fixes profiles and
# conditions at build time, and this image runs with the local and prod profiles.
# The training start needs no database: Flyway and JDBC metadata lookups are off, and the context exits as soon as it
# has refreshed, before any runner, scheduled job or request. Expected warnings about skipped classes are hidden.
RUN java -XX:AOTCacheOutput=/app/app.aot -Xlog:aot=error \
      -Dspring.context.exit=onRefresh \
      -Dspring.profiles.active=local \
      -Dspring.flyway.enabled=false \
      -Dspring.jpa.hibernate.ddl-auto=none \
      -Dspring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false \
      -Dspring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect \
      -Dspring.datasource.url=jdbc:postgresql://aot-training.invalid:5432/none \
      -jar app.jar

USER 10001:10001
# /tmp is the only path the JVM and Tomcat write to. Declared as a volume so platforms that mount an empty volume there
# (ECS Fargate, with a read-only root filesystem) copy the image's /tmp, including its 1777 permissions, into it.
VOLUME ["/tmp"]
EXPOSE 8080
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
ENV LEDGERLINE_GIT_SHA=${GIT_SHA}
ENTRYPOINT ["java", "-XX:AOTCache=app.aot", "-jar", "app.jar"]
