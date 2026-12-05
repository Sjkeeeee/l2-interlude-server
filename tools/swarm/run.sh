#!/bin/bash
# Full swarm run: seed -> closed-economy run -> snapshot -> open run -> snapshot. Runs unattended; results in $OUT.
# usage: run.sh OUT CLOSED_BOTS CLOSED_MIN OPEN_BOTS OPEN_MIN SEED   (server is restarted; needs swbot characters from mode=create)
set -u
OUT=$1; CB=$2; CM=$3; OB=$4; OM=$5; SEED=${6:-1}
HERE=$(cd $(dirname $0) && pwd); A=/workspace/l2-audit; R=/workspace/l2-interlude-setup/runtime
export PATH=/workspace/l2-interlude-setup/tools/jdk-27.0.1.1+4/bin:$PATH
CP=$R/libs/GameServer.jar:$A/swarm/cls
mkdir -p $OUT; exec > $OUT/run.log 2>&1
echo "start $(date)"
pkill -f GameServer.jar; sleep 22; pkill -f LoginServer.jar; sleep 2
python3 $HERE/swarmdb.py seed $SEED
bash $A/geodata/boot.sh swarm
python3 $HERE/swarmdb.py snapshot $OUT/snap0.json
python3 $HERE/swarmdb.py watch $OUT $(( (CM + OM) * 60 + 300 )) &
java -cp $CP Swarm mode=closed bots=$CB seed=$SEED minutes=$CM passfile=$A/swarm/botpass out=$OUT/closed
sleep 15; python3 $HERE/swarmdb.py snapshot $OUT/snap1.json
echo "closed economy diff:"; python3 $HERE/swarmdb.py compare $OUT/snap0.json $OUT/snap1.json
java -cp $CP Swarm mode=open bots=$OB seed=$SEED minutes=$OM passfile=$A/swarm/botpass out=$OUT/open gm=pr3test:Pr3Test1:$A/pr3/testpass
sleep 15; python3 $HERE/swarmdb.py snapshot $OUT/snap2.json
echo "open run diff:"; python3 $HERE/swarmdb.py compare $OUT/snap1.json $OUT/snap2.json
echo "SEVERE: $(grep -c '<level>SEVERE' $R/game/log/java0.log)"
echo "done $(date)"
