# Image of cohiradia-server. Build it with scripts/docker-build.sh, run it with compose.yaml.

# The jars do not depend on the platform, so the build always runs natively on the build machine.
FROM --platform=$BUILDPLATFORM docker.io/library/eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
ARG MAVEN_ARGS=""
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -ntp -pl cohiradia-server -am package $MAVEN_ARGS

FROM docker.io/library/eclipse-temurin:25-jre
WORKDIR /app
# Separate layers: libraries rarely change.
COPY --from=build /src/cohiradia-server/target/quarkus-app/lib/ lib/
COPY --from=build /src/cohiradia-server/target/quarkus-app/quarkus/ quarkus/
COPY --from=build /src/cohiradia-server/target/quarkus-app/app/ app/
COPY --from=build /src/cohiradia-server/target/quarkus-app/quarkus-run.jar ./
EXPOSE 8080
USER 1001
# Native access: sqlite-jdbc. user.home: JGit needs a writable home, any uid may run the container.
ENTRYPOINT ["java", "--enable-native-access=ALL-UNNAMED", "-Duser.home=/tmp", "-jar", "quarkus-run.jar"]
