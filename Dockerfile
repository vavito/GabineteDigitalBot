FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace

COPY pom.xml mvnw ./
COPY .mvn/ .mvn/
RUN chmod +x ./mvnw
COPY src/ src/
RUN ./mvnw -B -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg python3 python3-venv && rm -rf /var/lib/apt/lists/*
RUN groupadd --system app && useradd --system --gid app --create-home --home-dir /home/app app
COPY --from=build --chown=app:app /workspace/target/gabinete-digital-0.0.1-SNAPSHOT.jar /app/app.jar

ENV PLAYWRIGHT_BROWSERS_PATH=/opt/playwright
RUN python3 -m venv /opt/projuris \
    && /opt/projuris/bin/pip install --no-cache-dir playwright==1.51.0 \
    && /opt/projuris/bin/playwright install --with-deps firefox \
    && rm -rf /var/lib/apt/lists/* \
    && install -d -o app -g app /app/work/projuris
COPY --chown=app:app tools/projuris/session.py tools/projuris/summary_filters.py /app/tools/projuris/
ENV PROJURIS_PYTHON=/opt/projuris/bin/python PROJURIS_HEADLESS=true

USER app
ENV SERVER_ADDRESS=0.0.0.0
EXPOSE 10000
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
