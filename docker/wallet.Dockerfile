# nexxo-fp: d92fea88
# The wallet (Spring Boot API + React SPA). Build context: the repo root. The host needs only Docker.
#   1. node   → builds the wallet SPA (frontend/)
#   2. maven  → builds the wallet module only, with the SPA inside (static/wallet)
#   3. JRE    → small runtime image, non-root

FROM node:22-alpine AS frontend
WORKDIR /frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npm run build

FROM eclipse-temurin:25-jdk-alpine AS build
WORKDIR /backend
COPY backend/mvnw backend/pom.xml ./
COPY backend/.mvn .mvn
# every module's pom (the parent lists them all); only this module is built
COPY backend/wallet/pom.xml wallet/pom.xml
COPY backend/bank/pom.xml bank/pom.xml
COPY backend/shop/pom.xml shop/pom.xml
COPY backend/system-tests/pom.xml system-tests/pom.xml
RUN sh ./mvnw -B -q -pl wallet dependency:go-offline
COPY backend/wallet/src wallet/src
COPY --from=frontend /frontend/dist wallet/src/main/resources/static/wallet
RUN sh ./mvnw -B -q -pl wallet package -DskipTests && cp wallet/target/wallet-*-exec.jar /app.jar

FROM eclipse-temurin:25-jre-alpine
RUN addgroup -S app && adduser -S app -G app
USER app
WORKDIR /app
COPY --from=build /app.jar app.jar
# Small free-tier instances (512 MB): cap the heap, use the serial GC, start fast.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
