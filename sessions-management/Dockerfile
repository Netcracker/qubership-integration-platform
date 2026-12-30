FROM ghcr.io/netcracker/qubership-java-base:25-alpine-latest

USER 10001
VOLUME /tmp

EXPOSE 8080
COPY --chown=10001:0 target/qip-sessions-management-*-exec.jar /app/qip-sessions-management.jar
CMD ["java", "-Xmx512m", "-Djava.security.egd=file:/dev/./urandom", "-Dfile.encoding=UTF-8", "-jar", "/app/qip-sessions-management.jar"]
