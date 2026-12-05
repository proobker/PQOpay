# PQOpay server. Builds only the core and server modules, so no Android SDK is needed.
#   docker build -t pqopay-server .

FROM eclipse-temurin:17-jdk AS build
WORKDIR /src
ENV PQO_SERVER_ONLY=1 GRADLE_OPTS="-Dorg.gradle.daemon=false"
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle gradle
COPY core core
COPY server server
RUN sh ./gradlew :server:installDist --no-configuration-cache -x test

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 pqopay && mkdir -p /data && chown pqopay /data
COPY --from=build /src/server/build/install/server /app
USER pqopay

# Key seeds go here when they aren't given as PQO_ISSUER_SEED / PQO_TRANSPORT_SEED.
ENV PQO_DATA_DIR=/data
EXPOSE 8080
ENTRYPOINT ["/app/bin/server"]
