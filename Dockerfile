# 1단계: 빌드. JDK와 소스는 이 단계에만 있고 실행 이미지에는 들어가지 않는다
FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace

# 의존성을 먼저 받아 레이어로 캐시한다. build.gradle이 그대로면 코드가 바뀌어도 다시 받지 않는다
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN ./gradlew --no-daemon dependencies --configuration runtimeClasspath > /dev/null

# 테스트는 Docker(Testcontainers)가 필요해서 여기서 돌리지 않는다. CI의 ./gradlew build가 맡는다
COPY src src
RUN ./gradlew --no-daemon bootJar \
    && cp build/libs/*.jar app.jar \
    && java -Djarmode=tools -jar app.jar extract --layers --destination extracted

# 2단계: 실행. JRE만 있는 작은 이미지
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

# root로 실행하지 않는다. 볼륨은 처음 만들어질 때 이 폴더의 소유자를 물려받으므로 미리 만들어 둔다
RUN addgroup -S datagate && adduser -S -G datagate datagate \
    && mkdir -p /data/exports && chown datagate:datagate /data/exports

# 잘 안 바뀌는 것부터 복사한다. 코드만 바뀌면 마지막 레이어만 새로 만들어진다
COPY --from=build /workspace/extracted/dependencies/ ./
COPY --from=build /workspace/extracted/spring-boot-loader/ ./
COPY --from=build /workspace/extracted/snapshot-dependencies/ ./
COPY --from=build /workspace/extracted/application/ ./

USER datagate
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
