FROM eclipse-temurin:17-jdk AS build
WORKDIR /build
# wrapper and pom first, so source edits reuse the dependency layer
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN ./mvnw -q dependency:go-offline
COPY src src
RUN ./mvnw -q package -DskipTests

FROM eclipse-temurin:17-jre
RUN useradd --create-home app && mkdir /data && chown app /data
USER app
COPY --from=build /build/target/fetcher-*.jar /app/fetcher.jar
ENV DATA_DIR=/data
EXPOSE 8080
ENTRYPOINT ["java", "-Xmx256m", "-jar", "/app/fetcher.jar"]
