# syntax=docker/dockerfile:1
#
# SPDX-FileCopyrightText: 2026 Eric Jalal
#
# SPDX-License-Identifier: EUPL-1.2
#
# Encore Plus: encore-web built from this repository, with FFmpeg and MediaInfo, ready to run.
# Build from the repository root: docker build -f plus/Dockerfile -t encore-plus .

FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
# The version comes from git tags (axion-release), so .git is part of the build context.
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew --no-daemon -Dorg.gradle.jvmargs=-Xmx1536m -Pkotlin.compiler.execution.strategy=in-process \
      :encore-web:bootJar -x test \
 && cp encore-web/build/libs/encore-web-*-boot.jar /encore-web.jar

FROM mwader/static-ffmpeg:9.0.2 AS ffmpeg

FROM eclipse-temurin:25-jre
RUN apt-get update \
 && apt-get install -y --no-install-recommends mediainfo \
 && rm -rf /var/lib/apt/lists/*
COPY --from=ffmpeg /ffmpeg /ffprobe /usr/local/bin/
COPY --from=build /encore-web.jar /app/encore-web.jar
WORKDIR /app
EXPOSE 8080
CMD ["java", "-jar", "encore-web.jar"]
