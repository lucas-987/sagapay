# Kafka Connect with Debezium and the metrics of both on port 9404. The image can run a Prometheus agent but does not
# carry it, so the agent is added here, checked against the checksum published with its release.
ARG DEBEZIUM_IMAGE
FROM ${DEBEZIUM_IMAGE}

ARG JMX_EXPORTER_VERSION=1.7.0
ARG JMX_EXPORTER_SHA256=0ad843261c567d1924a017d542e14c40f2afff523d940c25ee000742fde4b3a9

ADD --chown=kafka:kafka https://github.com/prometheus/jmx_exporter/releases/download/${JMX_EXPORTER_VERSION}/jmx_prometheus_javaagent-${JMX_EXPORTER_VERSION}.jar /kafka/libs/jmx_prometheus_javaagent-${JMX_EXPORTER_VERSION}.jar
RUN echo "${JMX_EXPORTER_SHA256}  /kafka/libs/jmx_prometheus_javaagent-${JMX_EXPORTER_VERSION}.jar" | sha256sum -c -
COPY --chown=kafka:kafka metrics.yaml /kafka/config/metrics.yaml
