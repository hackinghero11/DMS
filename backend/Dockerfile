ARG SOURCE=packaged
FROM maven:3.9.11-eclipse-temurin-21 AS compile
WORKDIR /build
COPY pom.xml .
COPY src/main src/main
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -Dmaven.test.skip=true package && cp target/dms-backend-*.jar /dms.jar

FROM scratch AS packaged
COPY target/dms-backend-0.1.0-SNAPSHOT.jar /dms.jar
FROM ${SOURCE} AS artifact
FROM eclipse-temurin:21-jre-noble
# Keep installed runtime utilities patched when the Temurin base lags Ubuntu security updates.
RUN apt-get update -o APT::Update::Error-Mode=any \
    && apt-get install -y --no-install-recommends --only-upgrade login passwd perl-base curl libcurl4t64 wget dpkg \
    && apt-get clean \
    && rm -rf /var/lib/apt/lists/*
RUN mkdir -p /var/lib/dms && chown 10001:10001 /var/lib/dms
WORKDIR /app
COPY --from=artifact /dms.jar /app/dms.jar
USER 10001:10001
STOPSIGNAL SIGTERM
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/dms.jar"]
