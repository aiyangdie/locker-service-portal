FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY backend/pom.xml backend/pom.xml
COPY backend/src backend/src
COPY static static
RUN mvn -f backend/pom.xml -B -ntp package

FROM eclipse-temurin:17-jre-jammy
RUN groupadd --gid 10001 locker && useradd --uid 10001 --gid locker --no-create-home locker \
    && install -d -m 0700 -o locker -g locker /var/lib/locker/certs
WORKDIR /app
COPY --from=build /src/backend/target/locker-service.jar /app/locker-service.jar
COPY LICENSE /app/LICENSE
RUN chown locker:locker /var/lib/locker && chmod 0700 /var/lib/locker
ENV LOCKER_BIND=0.0.0.0 LOCKER_WXPAY_PROFILES=/var/lib/locker/wechat-pay.json
USER locker
EXPOSE 8791
ENTRYPOINT ["java","-Dfile.encoding=UTF-8","-jar","/app/locker-service.jar"]
