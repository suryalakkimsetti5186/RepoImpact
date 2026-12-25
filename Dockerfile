# syntax=docker/dockerfile:1
# RepoImpact application image. Multi-stage: Maven build, then a small JRE runtime.

# ---- build stage ----
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
# Dependencies first so they are cached until pom.xml changes.
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline
COPY src ./src
# Unit tests are run separately (mvn clean test); the image build only packages.
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -DskipTests package \
 && cp target/repoimpact-*.jar /build/app.jar

# ---- runtime stage ----
FROM eclipse-temurin:21-jre-noble
RUN apt-get update \
 && apt-get install -y --only-upgrade login passwd \
 && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' login)" ge '1:4.13+dfsg1-4ubuntu3.4' \
 && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' passwd)" ge '1:4.13+dfsg1-4ubuntu3.4' \
 && rm -rf /var/lib/apt/lists/*
# git is required: the application clones repositories with the git command line.
RUN apt-get update \
 && apt-get install -y --no-install-recommends git curl ca-certificates \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --system --gid 10001 repoimpact \
 && useradd --system --uid 10001 --gid repoimpact --home-dir /app --shell /usr/sbin/nologin repoimpact \
 && mkdir -p /app /workspace \
 && chown -R repoimpact:repoimpact /app /workspace
WORKDIR /app
COPY --from=build --chown=repoimpact:repoimpact /build/app.jar /app/app.jar
ENV REPOIMPACT_WORKSPACE=/workspace \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
USER repoimpact
EXPOSE 8080
VOLUME ["/workspace"]
# start-period leaves room for the database wait performed by the start-up checks.
HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=5 \
  CMD curl -fsS http://localhost:8080/api/health || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
