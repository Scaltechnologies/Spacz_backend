# JAR_SOURCE=build (default, e.g. docker compose) compiles the jar here with Maven.
# JAR_SOURCE=prebuilt (CI) packages the jar already built and tested by the pipeline, read from ci-jar/.
ARG JAR_SOURCE=build

# ---- build ----
FROM maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q package -DskipTests

FROM build AS jar-build

FROM scratch AS jar-prebuilt
COPY ci-jar/spacz-studyhall-service.jar /build/target/spacz-studyhall-service.jar

FROM jar-${JAR_SOURCE} AS jar

# ---- runtime ----
FROM eclipse-temurin:17-jre
RUN groupadd --system spacz && useradd --system --gid spacz --uid 1001 --no-create-home spacz
# vendor-uploaded hall photos (named volume, see docker-compose.yml)
RUN mkdir -p /data/hall-images && chown spacz:spacz /data/hall-images
WORKDIR /app
COPY --from=jar /build/target/spacz-studyhall-service.jar app.jar
USER spacz
EXPOSE 8083
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
HEALTHCHECK --interval=10s --timeout=5s --start-period=90s --retries=6 \
  CMD curl -fsS http://localhost:8083/actuator/health/readiness || exit 1
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
