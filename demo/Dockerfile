FROM eclipse-temurin:21-jre
WORKDIR /app
COPY target/opspilot-demo-0.0.1-SNAPSHOT.jar /app/opspilot-demo.jar
EXPOSE 18081
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/opspilot-demo.jar"]
