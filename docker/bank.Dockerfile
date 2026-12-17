# nexxo-fp: 63eb69cd
# Demo Bank (simulator): a separate system with its own image. Build context: the repo root. The host needs only Docker.

FROM eclipse-temurin:25-jdk-alpine AS build
WORKDIR /backend
COPY backend/mvnw backend/pom.xml ./
COPY backend/.mvn .mvn
# every module's pom (the parent lists them all); only this module is built
COPY backend/wallet/pom.xml wallet/pom.xml
COPY backend/bank/pom.xml bank/pom.xml
COPY backend/shop/pom.xml shop/pom.xml
COPY backend/system-tests/pom.xml system-tests/pom.xml
RUN sh ./mvnw -B -q -pl bank dependency:go-offline
COPY backend/bank/src bank/src
RUN sh ./mvnw -B -q -pl bank package -DskipTests && cp bank/target/bank-*-exec.jar /app.jar

FROM eclipse-temurin:25-jre-alpine
RUN addgroup -S app && adduser -S app -G app
USER app
WORKDIR /app
COPY --from=build /app.jar app.jar
# Small free-tier instances (512 MB): cap the heap, use the serial GC, start fast.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k"
EXPOSE 8090
ENTRYPOINT ["java", "-jar", "app.jar"]
