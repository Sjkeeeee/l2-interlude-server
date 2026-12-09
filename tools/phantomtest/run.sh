#!/bin/sh
# Unit test of the phantom Grok brain (mocked HTTP, no network). Needs a built GameServer.jar (ant jar).
set -e
cd "$(dirname "$0")"
JAR=../../L2J_Mobius_CT_0_Interlude/build/dist/libs/GameServer.jar
[ -f "$JAR" ] || JAR=../../build/dist/libs/GameServer.jar
OUT=$(mktemp -d)
javac -nowarn -encoding UTF-8 -cp "$JAR" -d "$OUT" GrokBrainTest.java
java -Dfile.encoding=UTF-8 -cp "$JAR:$OUT" GrokBrainTest
