FROM docker.io/library/eclipse-temurin:25-jre-noble

WORKDIR /app
COPY target/${{ values.serviceName }}.jar app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-jar", "/app/app.jar"]
