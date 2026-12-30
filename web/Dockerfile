FROM eclipse-temurin:25-jdk AS compile
WORKDIR /src
COPY L2J_Mobius_CT_0_Interlude/dist/libs/mysql-connector-j-9.5.0.jar ./lib/
COPY web/Registration.java web/SiteCaptcha.java web/SiteData.java ./
RUN javac --release 25 -encoding UTF-8 -cp 'lib/*' -d classes *.java

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=compile /src/classes ./classes
COPY --from=compile /src/lib ./lib
COPY web/index.html web/style.css web/site.js ./
RUN mkdir /app/events && chown 10001:10001 /app/events
USER 10001:10001
EXPOSE 8080
CMD ["java", "-cp", "classes:lib/*", "Registration"]
