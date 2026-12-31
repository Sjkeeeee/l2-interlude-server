#!/bin/sh
set -eu
dest=$1
mkdir -p "$dest"
name=java-otp-0.4.0.jar
url="https://repo.maven.apache.org/maven2/com/eatthepath/java-otp/0.4.0/$name"
if command -v curl >/dev/null 2>&1; then
    curl --fail --silent --show-error --location "$url" --output "$dest/$name"
else
    wget -q -O "$dest/$name" "$url"
fi
printf '%s  %s\n' c430c1039189635e4b6b7daee98b0c56288e459a3b8ec851cb7bcb9918107247 "$dest/$name" | sha256sum --check
