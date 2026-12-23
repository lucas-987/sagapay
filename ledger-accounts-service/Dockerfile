# syntax=docker/dockerfile:1
#
# Built from the repository root: the Maven reactor needs every module.

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml .
COPY build-rules/pom.xml build-rules/
COPY common/pom.xml common/
COPY contracts/pom.xml contracts/
COPY ledger-accounts-service/pom.xml ledger-accounts-service/
COPY transfer-orchestrator/pom.xml transfer-orchestrator/
COPY fraud-detection-service/pom.xml fraud-detection-service/
COPY api-gateway/pom.xml api-gateway/
# Optional Maven mirror, for builds without direct access to Maven Central.
ARG MAVEN_MIRROR_URL=
RUN if [ -n "$MAVEN_MIRROR_URL" ]; then \
      mkdir -p /root/.m2 && printf '<settings><mirrors><mirror><id>build-mirror</id><mirrorOf>*</mirrorOf><url>%s</url></mirror></mirrors></settings>' "$MAVEN_MIRROR_URL" > /root/.m2/settings.xml; \
    fi
# Dependencies resolve in their own layer, so a source change does not download them again.
RUN mvn -q -B -pl ledger-accounts-service -am dependency:go-offline -DexcludeGroupIds=dev.treyer.sagapay
COPY . .
RUN mvn -q -pl ledger-accounts-service -am package -DskipTests

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S sagapay && adduser -S sagapay -G sagapay
COPY --from=build /workspace/ledger-accounts-service/target/ledger-accounts-service-*.jar app.jar
EXPOSE 8081 9091
# The folder of the rolling log files: owned by the service's user, so that a named volume mounted
# on it starts with that owner.
RUN mkdir -p /var/log/sagapay && chown sagapay:sagapay /var/log/sagapay
ENV LOG_FILE_DIR=/var/log/sagapay
USER sagapay
ENTRYPOINT ["java", "-jar", "app.jar"]
