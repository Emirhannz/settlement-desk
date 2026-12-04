FROM eclipse-temurin:25-jdk AS build
RUN apt-get update && apt-get install -y --no-install-recommends unzip && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY backend/.mvn backend/.mvn
COPY backend/mvnw backend/mvnw
COPY backend/src/main/resources/contracts backend/src/main/resources/contracts
COPY samples/golden/provider-*.csv samples/golden/
COPY legacy-soap/pom.xml legacy-soap/pom.xml
COPY legacy-soap/src legacy-soap/src
RUN ./backend/mvnw --batch-mode -f legacy-soap/pom.xml package

FROM eclipse-temurin:25-jre
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /src/legacy-soap/target/legacy-soap-0.2.0.jar app.jar
USER 10001
EXPOSE 8081
ENTRYPOINT ["java", "-jar", "app.jar"]
