# Build first (the Android modules need an SDK, so the image doesn't run Gradle itself):
#   ./gradlew :server:installDist
FROM eclipse-temurin:21-jre

RUN useradd --system --uid 10001 pqopay \
    && mkdir -p /data && chown pqopay /data

COPY build/install/server /app
USER pqopay

# Issuer and transport key seeds live here; mount a volume so they survive upgrades.
ENV PQO_DATA_DIR=/data
VOLUME /data
EXPOSE 8080

ENTRYPOINT ["/app/bin/server"]
