# Test sandbox image for RepoImpact. Build it on a trusted machine and keep the tag pinned (never ":latest").
#
#   docker build -t repoimpact/runner:1.0.0 docker/runner
#
# For production, pin the base image by digest as well (FROM maven@sha256:...).
# Needs Maven >= 3.9 (maven.repo.local.tail is used for the read-only dependency cache).
FROM maven:3.9.9-eclipse-temurin-21

RUN apt-get update \
 && apt-get install -y --no-install-recommends zip unzip \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --gid 10001 runner \
 && useradd --uid 10001 --gid 10001 --home-dir /home/runner --shell /usr/sbin/nologin runner \
 && mkdir -p /opt/repoimpact /work /m2-cache

COPY run-tests.sh /opt/repoimpact/run-tests.sh
RUN chmod 0555 /opt/repoimpact/run-tests.sh

ENV MAVEN_OPTS="-Xmx1g" \
    MAVEN_CONFIG="" \
    HOME=/home/runner
USER 10001:10001
WORKDIR /work
# The runner script is passed explicitly by RepoImpact; no default command.
ENTRYPOINT []
