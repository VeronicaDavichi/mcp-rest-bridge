# 012 O2: multi-stage build; JDK 25; non-root runtime; /readyz healthcheck.
# syntax=docker/dockerfile:1
FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /build
COPY pom.xml ./
COPY src ./src
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:25-jre
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system --gid 10001 mcpbridge \
    && useradd --system --uid 10001 --gid mcpbridge --home-dir /app --shell /usr/sbin/nologin mcpbridge \
    && mkdir -p /app /var/lib/mcpbridge/artifacts \
    && chown -R mcpbridge:mcpbridge /app /var/lib/mcpbridge

WORKDIR /app
COPY --from=build --chown=mcpbridge:mcpbridge /build/target/mcp-rest-bridge-*.jar /app/app.jar

ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -Duser.timezone=UTC"
EXPOSE 8080
VOLUME ["/var/lib/mcpbridge/artifacts"]

HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=5 \
    CMD curl -fsS http://127.0.0.1:8080/readyz || exit 1

USER mcpbridge
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
