# ---------------------------------------------------------------------------
# Orchestrator image
# Stage 1 builds the jar with Maven; nothing but Docker is needed on the host.
# Stage 2 runs it as a non-root user. docker-compose.yml also makes the file
# system read-only (only /tmp is writable) - security risk SEC-03.
# ---------------------------------------------------------------------------
FROM maven:3.10.0-eclipse-temurin-27 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q package -DskipTests

FROM eclipse-temurin:17-jre
RUN groupadd --system app && useradd --system --gid app --no-create-home --shell /usr/sbin/nologin app
WORKDIR /app
COPY --from=build /build/target/orchestrator.jar /app/orchestrator.jar
USER app
EXPOSE 9090
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-Djava.io.tmpdir=/tmp", "-jar", "/app/orchestrator.jar"]
