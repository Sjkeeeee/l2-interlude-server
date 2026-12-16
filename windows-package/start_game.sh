#!/bin/bash
# Linux test twin of start_game.bat: runs the GameServer in a loop. exit 0 = stop, 2 = restart, other = crash (restart, max 10).
cd "$(dirname "$0")/game" || exit 1
JAVA="${JAVA:-java}"
[ -x "../runtime/java/bin/java" ] && JAVA=../runtime/java/bin/java
JOPTS=$(tr -d '\r' < java.cfg)
CRASHES=0
while true; do
  $JAVA $JOPTS -jar ../libs/GameServer.jar
  RC=$?
  [ $RC -eq 0 ] && exit 0
  if [ $RC -eq 2 ]; then echo "restart requested, in 10 s"; sleep 10; continue; fi
  CRASHES=$((CRASHES+1))
  echo "GameServer crashed, exit code $RC (crash $CRASHES of 10)"
  [ $CRASHES -ge 10 ] && exit $RC
  sleep 15
done
