# ─── Stage 1: Build ──────────────────────────────────────────────────────────
#
# maven:3.9-eclipse-temurin-21 is an official image that includes:
#   Maven 3.9 — build tool (reads pom.xml, downloads dependencies, compiles)
#   Eclipse Temurin JDK 21 — the Java compiler
#
# We don't ship this stage — it's just used to produce the JAR.
FROM maven:3.9-eclipse-temurin-21 AS builder

WORKDIR /app

# Copy pom.xml first and download dependencies as a separate layer.
# Docker caches layers by content hash. If pom.xml doesn't change between builds,
# Docker reuses this cached layer and skips the download (~2 min saved per build).
# The src/ copy below invalidates the cache only when source code changes.
COPY pom.xml .
RUN mvn dependency:go-offline -B

# Now copy source and build the fat JAR
COPY src ./src
RUN mvn package -DskipTests -B

# ─── Stage 2: Runtime ────────────────────────────────────────────────────────
#
# eclipse-temurin:21-jre-alpine is a minimal image (~85 MB vs ~400 MB for JDK).
# It contains only the JRE — no compiler, no Maven, no source code.
# "alpine" base uses musl libc and busybox, making the final image much smaller.
FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

# Copy only the compiled JAR from Stage 1. The builder image is discarded.
# *.jar matches the versioned filename (e.g. task-scheduler-0.0.1-SNAPSHOT.jar).
COPY --from=builder /app/target/*.jar app.jar

# ─── Application Insights Java agent ─────────────────────────────────────────
#
# The agent auto-instruments the app at JVM startup (bytecode instrumentation):
# HTTP requests, JDBC calls, Lettuce/Redis commands, logs, and JVM metrics all
# flow to Azure Application Insights — zero code changes required.
#
# It activates ONLY when the APPLICATIONINSIGHTS_CONNECTION_STRING environment
# variable is set (Azure Container Apps sets it from a secret). Locally, with
# no connection string, the agent logs a note and disables itself — harmless.
ARG APPINSIGHTS_AGENT_VERSION=3.6.2
ADD https://github.com/microsoft/ApplicationInsights-Java/releases/download/${APPINSIGHTS_AGENT_VERSION}/applicationinsights-agent-${APPINSIGHTS_AGENT_VERSION}.jar /app/applicationinsights-agent.jar

EXPOSE 8080

# exec form (JSON array) — runs Java directly as PID 1, not wrapped in a shell.
# This means Docker SIGTERM goes directly to the JVM, enabling graceful shutdown.
ENTRYPOINT ["java", "-javaagent:/app/applicationinsights-agent.jar", "-jar", "app.jar"]
