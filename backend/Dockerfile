FROM eclipse-temurin:21-jre-noble
RUN mkdir -p /var/lib/dms && chown 10001:10001 /var/lib/dms
WORKDIR /app
COPY target/dms-backend-0.1.0-SNAPSHOT.jar /app/dms.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/dms.jar"]
