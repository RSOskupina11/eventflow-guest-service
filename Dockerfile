# syntax=docker/dockerfile:1.10
FROM eclipse-temurin:21-jdk AS build

WORKDIR /workspace

COPY .mvn/ .mvn/
COPY mvnw pom.xml ./

RUN chmod +x mvnw

RUN --mount=type=secret,id=PACKAGES_USER,env=PACKAGES_USER,required=true \
    --mount=type=secret,id=PACKAGES_TOKEN,env=PACKAGES_TOKEN,required=true \
    ./mvnw -s .mvn/github.xml -B dependency:go-offline

COPY src/ src/

RUN --mount=type=secret,id=PACKAGES_USER,env=PACKAGES_USER,required=true \
    --mount=type=secret,id=PACKAGES_TOKEN,env=PACKAGES_TOKEN,required=true \
    ./mvnw -s .mvn/github.xml -B clean package -DskipTests


FROM eclipse-temurin:21-jre

WORKDIR /app

COPY --from=build /workspace/target/*.jar /app/app.jar

USER 10001:10001

EXPOSE 8083

ENTRYPOINT ["java", "-jar", "/app/app.jar"]