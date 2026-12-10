FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY src/main src/main
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre-alpine
RUN apk add --no-cache curl && addgroup -S tracker && adduser -S -G tracker tracker
WORKDIR /app
COPY --from=build /build/target/manga-tracker-poc-*.jar /app/tracker.jar
USER tracker
ENTRYPOINT ["java", "-jar", "/app/tracker.jar"]
