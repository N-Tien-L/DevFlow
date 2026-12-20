# -- build stage --
FROM gradle:8.14-jdk21 AS build
WORKDIR /home/gradle/project
COPY . .
RUN gradle :app:bootJar --no-daemon

# -- runtime stage --
FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /home/gradle/project/app/build/libs/app.jar app.jar
# 8080 serves the API; 8081 is the internal management port (actuator), not to be published.
EXPOSE 8080 8081
HEALTHCHECK --interval=15s --timeout=5s --retries=5 CMD curl -fsS -o /dev/null http://localhost:8081/actuator/health && \
    curl -fsS -o /dev/null http://localhost:8080/api/v1/auth/health || exit 1
ENTRYPOINT ["java", "-jar", "app.jar"]
