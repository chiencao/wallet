# nexxo-fp: 84930ca9
# Multi-stage build: the host needs only Docker.
#   1. node   → builds the wallet SPA (frontend/)
#   2. maven  → builds the Spring Boot jar with the SPA inside (static/wallet)
#   3. JRE    → small runtime image, non-root

FROM node:22-alpine AS frontend
WORKDIR /frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npm run build

FROM eclipse-temurin:25-jdk-alpine AS backend
WORKDIR /backend
COPY backend/mvnw backend/pom.xml ./
COPY backend/.mvn .mvn
RUN sh ./mvnw -B -q dependency:go-offline
COPY backend/src src
COPY --from=frontend /frontend/dist src/main/resources/static/wallet
RUN sh ./mvnw -B -q package -DskipTests && cp target/wallet-platform-*.jar /app.jar

FROM eclipse-temurin:25-jre-alpine
RUN addgroup -S app && adduser -S app -G app
USER app
WORKDIR /app
COPY --from=backend /app.jar app.jar
# Small free-tier instances (512 MB): cap the heap, use the serial GC, start fast.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
