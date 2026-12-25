# syntax=docker/dockerfile:1

# ---- build: compiles the application jar (tests are run separately, they need Docker) ----
FROM gradle:8.14.3-jdk21 AS build
WORKDIR /src
COPY settings.gradle.kts build.gradle.kts ./
COPY src ./src
RUN gradle bootJar --no-daemon --console=plain -x test \
    && cp build/libs/*-SNAPSHOT.jar /app.jar

# ---- run: JRE only, non-root, with the PostgreSQL client for the beta database export ----
FROM eclipse-temurin:21-jre-alpine
# pg_dump must not be older than the server (PostgreSQL 16).
RUN apk add --no-cache postgresql16-client \
    && addgroup -S app && adduser -S -G app -u 10001 app
WORKDIR /app
COPY --from=build /app.jar /app/app.jar
USER 10001
EXPOSE 8080
# Heap follows the container's memory limit; the beta machine is small.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60"
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
