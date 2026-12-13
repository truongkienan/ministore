# services/catalog-service - TASK-164.
#
# All eleven services share one shape; only the module path and the ports below
# differ. `DockerfileConsistencyTest` in `common` fails if they drift apart, if
# a port here disagrees with the three places that already declare it, or if a
# twelfth service arrives without a Dockerfile.

# ---------------------------------------------------------------------------
# Build stage
# ---------------------------------------------------------------------------
# Pinned to 3.9.16 because that is the version `.mvn/wrapper` pins, so an image
# builds with the same Maven as CI and as a developer machine. `maven:3.9`
# would float and diverge silently; using ./mvnw instead would re-download the
# distribution on every build for the same result.
FROM maven:3.9.16-eclipse-temurin-17 AS build

WORKDIR /build

COPY . .

# `-pl <module> -am` (also-make) builds the parent, contracts, common and this
# service - four modules, not all fourteen. Building the whole reactor in each
# of eleven images would multiply the slowest step by eleven. This is the same
# invocation CLAUDE.md's Local commands table already uses for `common`.
#
# -Dmaven.test.skip=true, not -DskipTests: the suite needs PostgreSQL, Redis, Kafka and
# MongoDB through Testcontainers, which would mean a Docker daemon inside the
# build. CI runs it in its own job (TASK-163) where those containers exist, and
# an image build that cannot run the tests should not appear to.
#
# The cache mount keeps ~/.m2 between builds, which is what makes eleven builds
# affordable; it is BuildKit-only, and BuildKit is the default since Docker 23.
# sharing=locked, NOT BuildKit's default of sharing=shared - TASK-166.
# Compose builds thirteen images in parallel, so eleven Maven processes would
# otherwise write ONE local repository at the same time, and Maven has no
# inter-process locking for it: two builds resolving the same artifact can
# leave a truncated or half-written file in the cache, which then poisons
# every later build until somebody clears it. locked serialises the Maven
# stage instead, which costs wall time and cannot corrupt anything.
RUN --mount=type=cache,target=/root/.m2/repository,sharing=locked     mvn -B --no-transfer-progress -pl services/catalog-service -am -Dmaven.test.skip=true package

# ---------------------------------------------------------------------------
# Runtime stage
# ---------------------------------------------------------------------------
# A JRE, not a JDK: no compiler, a smaller attack surface. Alpine to match the
# house style - infra/docker-compose.yml pins postgres:17-alpine and
# redis:8-alpine - and pinned by tag for the same reason every image there is.
FROM eclipse-temurin:17-jre-alpine AS runtime

# Non-root, with a numeric UID as well as a name: Kubernetes runAsNonRoot
# (Phase 17) checks the UID and will not resolve a name out of the image.
RUN addgroup -g 10001 -S ministore  && adduser -u 10001 -S -G ministore -h /app ministore

WORKDIR /app

COPY --from=build --chown=10001:10001 /build/services/catalog-service/target/*.jar /app/app.jar

# The media directory, created in the IMAGE and owned by the runtime user -
# TASK-166. catalog-service is the only service that writes to disk
# (CATALOG_MEDIA_PATH, TASK-089), and Compose mounts a named volume over
# /app/media so uploads survive a rebuild.
#
# MEASURED: without this the service dies at startup with
# `java.nio.file.AccessDeniedException: /app/media/products`. A FRESH named
# volume is created root-owned, while this container runs as uid 10001 since
# TASK-164 - so ImageStorageService cannot mkdir its own subdirectory. Note the
# failure is at CONTEXT INITIALISATION, so the container restarts in a loop
# and reports no health at all rather than degrading.
#
# Creating it here rather than in an entrypoint is what makes the fix work
# without root: Docker initialises an empty named volume FROM THE IMAGE's
# contents at that path, ownership included. An existing volume keeps its old
# ownership, so a stack that has already run needs
# `docker volume rm ministore_catalogmedia` once.
RUN mkdir -p /app/media && chown -R 10001:10001 /app/media

USER 10001:10001

EXPOSE 8094 9094

# Container-aware memory. UseContainerSupport is already the default in 17, so
# the JVM reads the cgroup limit rather than the host's RAM. What it does NOT do
# by default is leave enough room outside the heap: MaxRAMPercentage=75 keeps a
# quarter for metaspace, thread stacks, direct buffers and the JVM itself, where
# the default of 25% wastes most of a small container.
#
# ExitOnOutOfMemoryError so an orchestrator restarts a process that can no
# longer make progress, rather than one thread dying while the service stays
# "up" and fails every request.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError"

# Shell form so $JAVA_OPTS expands, and `exec` so java becomes PID 1 and gets
# SIGTERM directly. Without exec the shell is PID 1, swallows the signal, and
# the container is killed after the grace period instead of shutting down.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
