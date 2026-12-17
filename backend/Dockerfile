# ---- Build stage: compile the Spring Boot jar with the Maven wrapper ----
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src

# Copy only the build files first so the dependency download is cached
# until pom.xml changes (source edits don't re-download the internet).
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN chmod +x mvnw && ./mvnw -q -B dependency:go-offline

COPY src src
# Tests run in CI (they need Docker for Testcontainers), not inside the image build.
RUN ./mvnw -q -B package -DskipTests && cp target/*.jar /app.jar

# ---- Runtime stage: JRE only, non-root user ----
FROM eclipse-temurin:21-jre
RUN groupadd --system app && useradd --system --gid app app
WORKDIR /app
COPY --from=build /app.jar app.jar
USER app

EXPOSE 8081
# Heap size comes from JAVA_TOOL_OPTIONS in docker-compose.prod.yml, sized for a 1 GB VM.
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
