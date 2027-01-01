# z-oss API 部署镜像
#
# 构建上下文必须是仓库根 z-oss/（父 pom z-boot-parent 不在磁盘上，在 repo1，
# 所以不能用 z-oss-api/ 当上下文，否则 Maven 拉不到 parent）：
#   mvn -B -DskipTests install
#   docker build -f _deploy/Dockerfile -t z-oss:<yyyymmdd>-<main sha> .
#
# jar 已迁到 JDK 17（class file 61.0），底座必须用 JRE 17，不能再用 JRE 8。
FROM --platform=linux/amd64 docker.m.daocloud.io/library/eclipse-temurin:17-jre-jammy

LABEL maintainer="zifang"

ENV TZ=Asia/Shanghai

WORKDIR /app

RUN mkdir -p /data/oss

ARG JAR_FILE=z-oss-api/target/z-oss-api-1.0.6-exec.jar
COPY ${JAR_FILE} /app/app.jar

EXPOSE 8082

HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=3 \
  CMD wget -q -O- http://127.0.0.1:8082/actuator/health || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
