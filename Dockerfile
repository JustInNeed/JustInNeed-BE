# 운영 이미지 (EC2 배포용)
# 빌드: docker build -t justinneed-be .
# 실행: docker run -d --name justinneed-be --env-file /etc/justinneed/prod.env -p 127.0.0.1:8080:8080 justinneed-be
#   - 운영 값(DB, JWT, OAuth 키, FE 도메인)은 --env-file 로 주입한다. .env 는 이미지에 넣지 않는다.
#   - 8080 은 127.0.0.1 에만 바인딩하고 외부 노출은 Nginx(HTTPS) 가 담당한다.
#   - Apple Silicon 에서 빌드해 x86 EC2 에 올릴 때는 --platform linux/amd64 를 붙인다.

# 1단계: bootJar 빌드
FROM eclipse-temurin:17-jdk AS build
WORKDIR /workspace

# 의존성 레이어를 소스와 분리해 소스만 바뀌면 의존성 다운로드를 건너뛴다
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN chmod +x gradlew && ./gradlew dependencies --no-daemon > /dev/null

COPY src src
RUN ./gradlew bootJar --no-daemon -x test

# 2단계: 실행 (JRE 만 포함)
FROM eclipse-temurin:17-jre
WORKDIR /app

RUN groupadd --system app && useradd --system --gid app app
COPY --from=build /workspace/build/libs/*.jar app.jar
USER app

ENV SPRING_PROFILES_ACTIVE=prod
# 서버 시간대 KST (앱도 main 에서 Asia/Seoul 로 고정한다. 로그 시각까지 맞추려고 OS 도 같이 둔다)
ENV TZ=Asia/Seoul
# 힙을 고정하지 않으면 JVM 이 RAM 의 1/4 을 잡아 같은 VM 의 분석 서비스(Python)와 경합한다.
# OOM 이 나면 멈춘 채 남지 않고 프로세스를 끝내 compose 의 restart 정책이 다시 띄우게 한다 (2026-12-01 장애: 힙이 차서 몇 시간 응답 없음).
# 그때 힙 덤프를 컨테이너 안 /tmp 에 남긴다. 재시작해도 남고 다음 배포(컨테이너 재생성) 때 지워지므로 docker cp 로 꺼내 본다.
# 같은 이름 파일이 있으면 덮어쓰지 않아 첫 덤프가 남는다
ENV JAVA_OPTS="-Xmx640m -XX:+ExitOnOutOfMemoryError -XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/tmp/justinneed-be-oom.hprof"

EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
