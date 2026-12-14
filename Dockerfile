# ---- build stage -----------------------------------------------------------
FROM eclipse-temurin:21-jdk AS build

WORKDIR /app

# Wrapper + build scripts first (better layer caching)
COPY gradle ./gradle
COPY gradlew gradlew.bat settings.gradle.kts build.gradle.kts gradle.properties ./
RUN sed -i 's/\r$//' gradlew && chmod +x gradlew

COPY src ./src

# Produces build/libs/backend-all.jar (fat jar via the Ktor Gradle plugin)
RUN ./gradlew --no-daemon buildFatJar

# ---- runtime stage ---------------------------------------------------------
FROM eclipse-temurin:21-jre

WORKDIR /app

RUN useradd --create-home --uid 10001 app

COPY --from=build /app/build/libs/*-all.jar /app/app.jar
RUN mkdir -p /app/data/media && chown -R app:app /app

USER app

EXPOSE 8080

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
