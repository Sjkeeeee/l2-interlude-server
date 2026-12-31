FROM eclipse-temurin:25-jdk AS compile
WORKDIR /src
COPY L2J_Mobius_CT_0_Interlude/dist/libs/mysql-connector-j-9.5.0.jar ./lib/
COPY web/fetch-gm-deps.sh ./
RUN sh fetch-gm-deps.sh lib
COPY web/Registration.java web/SiteCaptcha.java web/SiteData.java web/GmPanel.java web/GmAuth.java web/GmStore.java ./
RUN javac --release 25 -encoding UTF-8 -cp 'lib/*' -d classes *.java

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=compile /src/classes ./classes
COPY --from=compile /src/lib ./lib
COPY web/index.html web/style.css web/site.js web/gm.html web/gm.js ./
RUN mkdir /app/events && chown 10001:10001 /app/events
USER 10001:10001
EXPOSE 8080
CMD ["java", "-cp", "classes:lib/*", "Registration"]
