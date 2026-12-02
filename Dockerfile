# Etapa 1: compilación Maven y empaquetado uber-JAR (Java 21)
FROM maven:3.9.9-eclipse-temurin-21 AS builder
WORKDIR /build
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B clean package -DskipTests

# Etapa 2: imagen de ejecución ligera sin root
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

RUN apk add --no-cache curl tzdata \
 && addgroup -S nexus \
 && adduser -S -G nexus nexus \
 && mkdir -p /app/data /app/data/attachments /app/data/attachments_backup /app/logs \
 && chown -R nexus:nexus /app

COPY --from=builder /build/target/NexusDesk_Fiberlux.jar /app/NexusDesk_Fiberlux.jar

ENV TZ=America/Lima \
    PORT=8090 \
    SERVER_HOST=0.0.0.0 \
    NEXUSDESK_NO_BROWSER=true \
    NEXUSDESK_DATA=/app/data \
    NEXUSDESK_LOG_DIR=/app/logs \
    MAINTENANCE_INTERVAL_SEC=300

EXPOSE 8090
USER nexus

HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8090/api/health || exit 1

ENTRYPOINT ["java", "-Xms128m", "-Xmx512m", "-jar", "/app/NexusDesk_Fiberlux.jar"]
