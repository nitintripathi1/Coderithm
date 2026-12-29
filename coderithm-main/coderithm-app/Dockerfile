# Build stage
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace

COPY pom.xml .
COPY coderithm-mcp-server/pom.xml coderithm-mcp-server/pom.xml
COPY coderithm-app/pom.xml coderithm-app/pom.xml
COPY coderithm-mcp-server/src coderithm-mcp-server/src
COPY coderithm-app/src coderithm-app/src

RUN mvn -pl coderithm-app -am -DskipTests clean package

# Runtime stage
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends git curl && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 1001 --create-home --home-dir /home/coderithm coderithm && mkdir -p /tmp/coderithm-workspaces /home/coderithm/.config/jgit \
    && chown -R coderithm:coderithm /app /tmp/coderithm-workspaces /home/coderithm

COPY --from=build /workspace/coderithm-app/target/coderithm-app-*.jar app.jar
ENV HOME=/home/coderithm
USER coderithm

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

