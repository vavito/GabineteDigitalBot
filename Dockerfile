FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace

COPY pom.xml mvnw ./
COPY .mvn/ .mvn/
RUN chmod +x ./mvnw
COPY src/ src/
RUN ./mvnw -B -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg && rm -rf /var/lib/apt/lists/*
RUN groupadd --system app && useradd --system --gid app --home-dir /app app
COPY --from=build --chown=app:app /workspace/target/gabinete-digital-0.0.1-SNAPSHOT.jar /app/app.jar

USER app
ENV SERVER_ADDRESS=0.0.0.0
EXPOSE 10000
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
