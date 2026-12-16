FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /backend
COPY shared/ shared/
COPY biometric-service/pom.xml app/pom.xml
WORKDIR /backend/app
RUN mvn dependency:go-offline -B
COPY biometric-service/ ./
RUN mvn clean package -DskipTests -B

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /backend/app/target/*.jar app.jar
USER 10001:10001
EXPOSE 8083 9094
ENTRYPOINT ["java", "-jar", "app.jar"]
