# One file for all backend services: docker build --build-arg MODULE=worker-service ...
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY backend/pom.xml .
COPY backend/common/pom.xml common/
COPY backend/control-plane/pom.xml control-plane/
COPY backend/scheduler-service/pom.xml scheduler-service/
COPY backend/worker-service/pom.xml worker-service/
COPY backend/integration-tests/pom.xml integration-tests/
COPY backend/common/src common/src
COPY backend/control-plane/src control-plane/src
COPY backend/scheduler-service/src scheduler-service/src
COPY backend/worker-service/src worker-service/src
# Tests run in CI, not here. test.skip would also skip building the test-jar that other modules refer to.
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -ntp -q package -DskipTests -pl control-plane,scheduler-service,worker-service -am
# Dependencies change rarely; separate layers keep image updates small.
RUN for m in control-plane scheduler-service worker-service; do \
      java -Djarmode=tools -jar $m/target/$m-*-app.jar extract --layers --launcher --destination /out/$m || exit 1; done

FROM eclipse-temurin:21-jre-alpine
ARG MODULE
RUN addgroup -S -g 10001 pointsman && adduser -S -u 10001 -G pointsman pointsman
WORKDIR /app
COPY --from=build /out/${MODULE}/dependencies/ ./
COPY --from=build /out/${MODULE}/spring-boot-loader/ ./
COPY --from=build /out/${MODULE}/snapshot-dependencies/ ./
COPY --from=build /out/${MODULE}/application/ ./
USER 10001:10001
ENV PORT=8080
EXPOSE 8080
HEALTHCHECK --interval=5s --timeout=3s --start-period=60s --retries=12 \
  CMD wget -qO- "http://localhost:$PORT/actuator/health/readiness" >/dev/null || exit 1
# exec form: the JVM is PID 1 and receives SIGTERM, which starts the graceful shutdown
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
