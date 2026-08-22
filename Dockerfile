FROM eclipse-temurin:21-jre
WORKDIR /app
COPY target/opspilot-aiops-0.0.1-SNAPSHOT.jar /app/opspilot.jar
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/opspilot.jar"]
