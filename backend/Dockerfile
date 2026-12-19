FROM eclipse-temurin:21-jre-noble
# Keep installed runtime utilities patched when the Temurin base lags Ubuntu security updates.
RUN apt-get update -o APT::Update::Error-Mode=any \
    && apt-get install -y --no-install-recommends --only-upgrade login passwd perl-base curl libcurl4t64 wget dpkg \
    && apt-get clean \
    && rm -rf /var/lib/apt/lists/*
RUN mkdir -p /var/lib/dms && chown 10001:10001 /var/lib/dms
WORKDIR /app
COPY target/dms-backend-0.1.0-SNAPSHOT.jar /app/dms.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/dms.jar"]
