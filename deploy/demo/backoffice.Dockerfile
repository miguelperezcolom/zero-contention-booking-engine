# Backoffice (write side) image for the public demo. Build context = repository root, after
#   mvn -B clean install -DskipTests -pl backoffice -am
# so that backoffice/target/backoffice-*.jar holds the current code.
#
#   docker buildx build --platform linux/amd64,linux/arm64 -f deploy/demo/backoffice.Dockerfile \
#       -t miguelperezcolom/zcbe-backoffice:<tag> --push .
#
# Pure Java, so multi-arch; the EventConductor orchestrator next to it is amd64 only (the demo cluster is amd64).
FROM eclipse-temurin:25-jre
WORKDIR /app
COPY backoffice/target/backoffice-*.jar /app/backoffice.jar
EXPOSE 8090
USER 10001
# Everything (database, Kafka, EventConductor, guards) comes from the deployment: JAVA_OPTS + SPRING_* / ZCBE_* env.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/backoffice.jar"]
