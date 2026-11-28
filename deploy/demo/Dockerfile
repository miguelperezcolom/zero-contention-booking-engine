# Search node image for the public demo. Build context = repository root, after
#   mvn -B clean install -DskipTests -pl search-node -am
# so that search-node/target/search-node.jar holds the current code.
#
#   docker buildx build --platform linux/amd64,linux/arm64 -f deploy/demo/Dockerfile \
#       -t miguelperezcolom/zcbe-search-node:<tag> --push .
FROM eclipse-temurin:25-jre
WORKDIR /app
COPY search-node/target/search-node.jar /app/search-node.jar
EXPOSE 8080
USER 10001
# The synthetic catalog (1660 hotels) needs ~220 MB of heap; JAVA_OPTS is set by the deployment.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/search-node.jar"]
