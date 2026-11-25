FROM maven:3.9.9-eclipse-temurin-17 AS build

WORKDIR /app

# Download dependencies first so they are cached between builds.
COPY pom.xml ./
RUN mvn -B -q dependency:go-offline

COPY src ./src
RUN mvn -B -DskipTests clean package

FROM eclipse-temurin:17-jre-alpine

WORKDIR /app

RUN addgroup -S domaines && adduser -S domaines -G domaines \
    && mkdir -p /app/assets /app/data-import \
    && chown -R domaines:domaines /app

COPY --from=build /app/target/Domaines.jar app.jar
# seed-data.sql (reference data, replayed on every start) and seed-dev-users.sql (local only).
COPY config ./config
# Site content bundled in the image: imported once into the database, media copied to /app/assets.
COPY initial-data ./initial-data

USER domaines

ENV APP_MEDIA_STORAGE_PATH=/app/assets \
    APP_DATA_IMPORT_DIR=/app/initial-data/sql,/app/data-import \
    APP_INITIAL_ASSETS_DIR=/app/initial-data/assets \
    APP_SEED_ENABLED=true

EXPOSE 8090

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
