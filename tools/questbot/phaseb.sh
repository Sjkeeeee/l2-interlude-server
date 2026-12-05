#!/bin/bash
# Phase B run on a fresh build: install jar+data, make 4 swbot characters GM, boot, crystallization check, quests in 4 parallel bots,
# plus a 100-bot open swarm recheck. usage: phaseb.sh OUT MINUTES_PER_QUEST
set -u
OUT=$1; QM=${2:-4}
HERE=$(cd $(dirname $0) && pwd); REPO=$(cd $HERE/../.. && pwd); A=/workspace/l2-audit; R=/workspace/l2-interlude-setup/runtime; M=$REPO/L2J_Mobius_CT_0_Interlude
export PATH=/workspace/l2-interlude-setup/tools/jdk-27.0.1.1+4/bin:$PATH
CP=$R/libs/GameServer.jar:$A/swarm/cls
mkdir -p $OUT; exec > $OUT/phaseb.log 2>&1
echo "start $(date)"
pkill -f QuestBot; pkill -f "Swarm mode"; pkill -f GameServer.jar; sleep 22; pkill -f LoginServer.jar; sleep 2
cp $REPO/build/dist/libs/GameServer.jar $R/libs/
cp $M/dist/game/data/stats/items/*.xml $R/game/data/stats/items/
cp -r $M/dist/game/data/scripts/quests/Q00232_TestOfTheLord $R/game/data/scripts/quests/
cp $M/dist/game/data/scripts/handlers/chat/commands/admin/AdminShowQuests.java $R/game/data/scripts/handlers/chat/commands/admin/
sudo -n mysql l2jmobiusinterlude -e "UPDATE characters SET accesslevel=100 WHERE char_name IN ('SwBot001','SwBot002','SwBot003','SwBot004','SwBot005')"
javac -cp $R/libs/GameServer.jar -d $A/swarm/cls $REPO/tools/swarm/Swarm.java $REPO/tools/swarm/CrystalBot.java && javac -cp $R/libs/GameServer.jar:$A/swarm/cls -d $A/swarm/cls $HERE/QuestBot.java
python3 $REPO/tools/swarm/swarmdb.py seed 7
bash $A/geodata/boot.sh phaseb
echo "SEVERE after boot: $(grep -c '<level>SEVERE' $R/game/log/java0.log)"
python3 $REPO/tools/crystaldiff/cases.py $M/dist/game/data/stats/items $A/acis-ref/aCis_datapack/data/xml/items > $OUT/crystal-cases.tsv
java -cp $CP CrystalBot $OUT/crystal-cases.tsv swbot001 SwBot001 $A/swarm/botpass $OUT/crystal-results.tsv
python3 $HERE/gen.py $M/dist/game/data/scripts/quests $M/dist/game/data/spawns $M/java/org/l2jmobius/gameserver/entity/actor/enums/player/PlayerClass.java $A/acis-ref/aCis_gameserver/java/net/sf/l2j/gameserver/scripting/quest $OUT/quest
IDS=$(cut -f1 $OUT/quest/scenarios.tsv)
for k in 1 2 3 4; do
  L=$(echo "$IDS" | awk -v k=$k 'NR%4==k%4' | paste -sd,)
  java -cp $CP QuestBot $OUT/quest/scenarios.tsv swbot00$k SwBot00$k $A/swarm/botpass $OUT/q$k $QM $L > $OUT/q$k.out 2>&1 &
done
python3 $REPO/tools/swarm/swarmdb.py watch $OUT 1500 &
java -cp $CP Swarm mode=open bots=100 first=6 seed=7 minutes=20 passfile=$A/swarm/botpass out=$OUT/swarm gm=swbot005:SwBot005:$A/swarm/botpass
wait
cat $OUT/q*/results.tsv | sort -n > $OUT/quest-results.tsv
echo "SEVERE: $(grep -c '<level>SEVERE' $R/game/log/java0.log)"
echo "done $(date)"
