FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml LICENSE ./
COPY LICENSES/RuoYi-MIT.txt LICENSES/RuoYi-MIT.txt
COPY panoragate-common/ panoragate-common/
COPY panoragate-system/ panoragate-system/
COPY panoragate-framework/ panoragate-framework/
COPY panoragate-fortress/ panoragate-fortress/
COPY panoragate-server/ panoragate-server/
RUN mvn -B -ntp -Dmaven.test.skip=true -pl panoragate-server -am package

FROM eclipse-temurin:21-jre-jammy
RUN apt-get update && apt-get install -y --no-install-recommends curl fontconfig fonts-dejavu-core \
    libx11-6 libxext6 libxrender1 libxtst6 libxi6 libxrandr2 libxfixes3 libasound2 libpulse0 \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 panoragate && useradd --uid 10001 --gid 10001 --create-home --shell /usr/sbin/nologin panoragate \
    && mkdir -m 0700 /deployment && mkdir -p /opt/panoragate-app && install -d -m 0700 -o 10001 -g 10001 /opt/panoragate-app/logs
WORKDIR /opt/panoragate-app
COPY --from=build /src/panoragate-server/target/panoragate-server.jar ./panoragate-server.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/opt/panoragate-app/panoragate-server.jar"]
