# Build stage
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace

COPY pom.xml .
COPY coderithm-mcp-server/pom.xml coderithm-mcp-server/pom.xml
COPY coderithm-app/pom.xml coderithm-app/pom.xml
COPY coderithm-mcp-server/src coderithm-mcp-server/src

RUN mvn -pl coderithm-mcp-server -am -DskipTests clean package

# Runtime stage
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 1001 coderithm && chown -R coderithm:coderithm /app
COPY --from=build /workspace/coderithm-mcp-server/target/coderithm-mcp-server-*-exec.jar app.jar
USER coderithm

EXPOSE 8081
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
