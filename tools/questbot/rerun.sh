#!/bin/bash
# Re-run the failed quests of an earlier phaseb run with a fresh scenarios.tsv and a longer per-quest budget.
# usage: rerun.sh PREV_OUT OUT SCENARIOS [minutes-per-quest]   (server must be running, swbot001-004 GM)
PREV=$1; OUT=$2; SC=$3; QM=${4:-8}
HERE=$(cd $(dirname $0) && pwd); REPO=$(cd $HERE/../.. && pwd); A=/workspace/l2-audit; R=/workspace/l2-interlude-setup/runtime
mkdir -p $OUT/cls; javac -cp $R/libs/GameServer.jar -d $OUT/cls $REPO/tools/swarm/Swarm.java && javac -cp $R/libs/GameServer.jar:$OUT/cls -d $OUT/cls $HERE/QuestBot.java || exit 1
FAIL=$(awk -F'\t' '$3!="PASS"{print $1}' $PREV/quest-results.tsv)
SUB=$(awk -F'\t' '$6==1{print $1}' $SC)
NORM=$(comm -23 <(echo "$FAIL" | sort) <(echo "$SUB" | sort))
SUBF=$(comm -12 <(echo "$FAIL" | sort) <(echo "$SUB" | sort) | paste -sd,)
for k in 1 2 3; do
  L=$(echo "$NORM" | awk -v k=$k 'NR%3==k%3' | paste -sd,)
  java -cp $R/libs/GameServer.jar:$OUT/cls QuestBot $SC swbot00$k SwBot00$k $A/swarm/botpass $OUT/q$k $QM $L > $OUT/q$k.out 2>&1 &
done
[ -n "$SUBF" ] && java -cp $R/libs/GameServer.jar:$OUT/cls QuestBot $SC swbot004 SwBot004 $A/swarm/botpass $OUT/q4 $QM $SUBF > $OUT/q4.out 2>&1 &
wait
cat $OUT/q*/results.tsv | sort -n > $OUT/quest-results.tsv
echo "SEVERE: $(grep -c '<level>SEVERE' $R/game/log/java0.log)"; echo "done $(date)"
