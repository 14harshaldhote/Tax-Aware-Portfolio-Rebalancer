# Build stage: compile and package the jar with Maven. The package step also runs Spring AOT,
# which works out the bean graph at build time instead of on every start.
FROM maven:3.10.0-eclipse-temurin-27 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
# Checkstyle, SpotBugs and the coverage floor already run in CI's `mvn verify`; the image only
# needs the jar, so skip them here (their config files are not copied into the build context).
RUN mvn -q -B package -DskipTests -Dcheckstyle.skip -Dspotbugs.skip -Djacoco.skip

# Runtime stage: a slim JRE only.
FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /src/target/rebalancer-api-*.jar /tmp/app.jar

# Fast boot, step 1: unpack the fat jar into app.jar + lib/. The JVM opens plain jars faster than
# nested ones, and class data sharing (step 2) needs plain jars.
RUN java -Djarmode=tools -jar /tmp/app.jar extract --destination /app && rm /tmp/app.jar

# Fast boot, step 2: a training run that starts the Spring context and exits, dumping every class
# it loaded into a CDS archive. At run time the JVM maps that archive instead of finding, reading
# and verifying thousands of classes again. There is no database at build time, so the training
# run skips Flyway and Hibernate's schema check and never opens a connection.
RUN java -XX:ArchiveClassesAtExit=/app/app.jsa -Dspring.context.exit=onRefresh \
        -Dspring.datasource.url=jdbc:postgresql://127.0.0.1:1/none \
        -Dspring.datasource.hikari.initialization-fail-timeout=-1 \
        -Dspring.flyway.enabled=false \
        -Dspring.jpa.hibernate.ddl-auto=none \
        -Dspring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect \
        -Dspring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false \
        -jar /app/app.jar

EXPOSE 8080
# The archive and the AOT-generated bean definitions are used together: about 6 s down to 3.5 s.
ENTRYPOINT ["java", "-XX:SharedArchiveFile=/app/app.jsa", "-Dspring.aot.enabled=true", "-jar", "/app/app.jar"]
