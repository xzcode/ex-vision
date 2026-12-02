FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml ./
COPY server/pom.xml server/pom.xml
RUN mvn -B -ntp dependency:go-offline
COPY server/src server/src
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre-jammy
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg curl ca-certificates \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 vision && useradd --uid 10001 --gid vision --no-create-home vision \
    && mkdir -p /app /data /recordings /exports && chown -R vision:vision /app /data /recordings /exports
WORKDIR /app
COPY --from=build --chown=10001:10001 /build/server/target/vision-server-0.5.0-SNAPSHOT.jar /app/vision-server.jar
USER 10001:10001
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=4s --start-period=45s --retries=5 CMD curl --fail --silent http://127.0.0.1:8080/api/auth/status > /dev/null || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/vision-server.jar"]
