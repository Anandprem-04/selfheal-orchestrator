# ---------------------------------------------------------------------------
# Gateway image
# Stage 1 builds the jar with Maven, so no Java or Maven is needed on the host.
# Stage 2 runs it on a small Java 17 runtime as a non-root user.
# ---------------------------------------------------------------------------
FROM maven:3.10.0-eclipse-temurin-27 AS build
WORKDIR /build
COPY pom.xml .
# Download libraries first; this layer is cached until pom.xml changes
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q package -DskipTests

FROM eclipse-temurin:17-jre
RUN groupadd --system app && useradd --system --gid app --no-create-home --shell /usr/sbin/nologin app
WORKDIR /app
COPY --from=build /build/target/gateway.jar /app/gateway.jar
USER app
# 8080 public (customers), 8081 control (orchestrator only, never published)
EXPOSE 8080 8081
# Exec form: Java receives Docker's stop signal directly and finishes requests in progress
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/gateway.jar"]
