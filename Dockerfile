FROM eclipse-temurin:25-jre
WORKDIR /app
COPY *.jar app.jar
HEALTHCHECK --interval=5s --timeout=3s --retries=20 \
    CMD ["/bin/bash", "-ec", "exec 3<>/dev/tcp/127.0.0.1/$SERVER_PORT; printf 'GET %s HTTP/1.0\\r\\n\\r\\n' \"$HEALTH_PATH\" >&3; read -r status <&3; [[ $status == HTTP/*' 200'* ]]"]
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
