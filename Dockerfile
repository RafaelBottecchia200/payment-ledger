FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
COPY ops/checkstyle.xml ops/checkstyle.xml
RUN mvn -B dependency:go-offline
COPY src src
RUN mvn -B -Dmaven.test.skip=true package
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/target/payment-ledger-1.0.0.jar app.jar
USER 10001
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
