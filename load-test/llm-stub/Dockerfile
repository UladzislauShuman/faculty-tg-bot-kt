# Образ заглушки модели. Архив собирается на хосте (./gradlew :llm-stub:bootJar в scripts/run-load.sh): образ только запускает его.
FROM eclipse-temurin:25-jre
WORKDIR /app
RUN useradd --system --uid 10001 --home-dir /app stub && chown stub /app
USER stub
COPY --chown=stub build/libs/llm-stub-0.1.0-SNAPSHOT.jar /app/llm-stub.jar
EXPOSE 8089
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/llm-stub.jar"]
