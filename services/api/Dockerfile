FROM maven:3.9.12-eclipse-temurin-21-alpine AS build
WORKDIR /workspace
COPY services/api/pom.xml ./
RUN mvn --batch-mode --no-transfer-progress dependency:go-offline
COPY services/api/src src
RUN mvn --batch-mode --no-transfer-progress -DskipTests package

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S quickdish && adduser -S -G quickdish -u 10001 quickdish
WORKDIR /app
COPY --from=build --chown=quickdish:quickdish /workspace/target/quickdish-api-*.jar app.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java","-XX:MaxRAMPercentage=75","-jar","/app/app.jar"]
