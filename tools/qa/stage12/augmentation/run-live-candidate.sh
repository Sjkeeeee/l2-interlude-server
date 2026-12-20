#!/usr/bin/env bash
set -euo pipefail
umask 077
here=$(cd -- "$(dirname -- "$0")" && pwd)
[[ $# == 3 ]] || { echo "Usage: $0 server.zip MariaDB-install-prefix evidence-dir" >&2; exit 64; }
archive=$(realpath "$1"); [[ -f "$archive" ]]
p=$(realpath "$2"); [[ -x "$p/sbin/mariadbd" && -x "$p/bin/mariadb" ]]
: "${JAVA_HOME:?Set JAVA_HOME to JDK 27}"
export PATH="$JAVA_HOME/bin:$p/bin:$p/sbin:$PATH"
mkdir -p "$3"; evidence=$(realpath "$3")
d=$(mktemp -d /tmp/l2dex-stage122-aug.XXXXXX)
db= lpid= gpid=
halt() { if [ -n "$1" ]; then kill "$1" 2>/dev/null || true; wait "$1" 2>/dev/null || true; fi; }
cleanup(){ code=$?; halt "$gpid"; halt "$lpid"; halt "$db"; if ((code)); then
  for f in "$d"/{db-install,db.log,login.log,game.log}; do if [[ -f "$f" ]]; then tail -42 "$f"; fi; done
fi; rm -rf -- "$d"; exit "$code"; }
trap cleanup EXIT
server="$d/server"
unzip -q "$archive" -d "$server"
find "$server/libs" -maxdepth 1 -name '*-sources.jar' -delete
read -r dbport lp gp glp < <(python3 - <<'PY'
import socket
s=[socket.socket() for _ in range(4)]
for x in s:x.bind(("127.0.0.1",0))
print(*(x.getsockname()[1] for x in s))
PY
)
schema=l2dex_test_augmentation_B
python3 - "$server" "$schema" "$dbport" "$lp" "$gp" "$glp" <<'PY'
from pathlib import Path
import re,sys
root=Path(sys.argv[1]); schema,db,lp,gp,glp=sys.argv[2:]
def patch(rel, **values):
 f=root/rel; s=f.read_text()
 for key,val in values.items():
  s,n=re.subn(rf"(?m)^{key}[ \t]*=.*$", lambda _:f"{key} = {val}",s)
  assert n==1,(rel,key,n)
 f.write_text(s)
for app in ("login","game"):
 patch(f"{app}/config/Database.ini",URL=f"jdbc:mysql://127.0.0.1:{db}/{schema}",Login="root",Password="")
patch("login/config/Server.ini",LoginserverHostname="127.0.0.1",LoginserverPort=lp,LoginHostname="127.0.0.1",LoginPort=glp)
patch("game/config/Server.ini",GameserverHostname="127.0.0.1",GameserverPort=gp,LoginHost="127.0.0.1",LoginPort=glp)
def expect(file,key,value):
    t=(root/file).read_text()
    assert [line.split("=",1)[1].strip() for line in t.splitlines() if "=" in line and line.split("=",1)[0].strip()==key]==[value],(file,key,value)
expect("game/config/Development.ini","NoSpawns","False")
patch("game/config/Development.ini",NoSpawns="True")
expect("game/config/General.ini","AllowWater","True")
expect("game/config/Custom/ServerStage.ini","StartStage","D")
patch("game/config/Custom/ServerStage.ini",StartStage="S")
expect("game/config/Player.ini","RetailLikeAugmentation","True")
expect("game/config/Custom/Phantom.ini","Enabled","False")
expect("game/config/Custom/Phantom.ini","GrokApiKey","")
expect("game/config/General.ini","GridsAlwaysOn","False")
(root / "game/config/ipconfig.xml").write_text(
    '<gameserver address="127.0.0.1" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" '
    'xsi:noNamespaceSchemaLocation="../data/xsd/ipconfig.xsd"><define subnet="127.0.0.0/8" '
    'address="127.0.0.1" /></gameserver>' + chr(10), encoding="utf-8")

for key in ("RateXp","RateSp","RateQuestReward","RateQuestRewardXP","RateQuestRewardSP","RateQuestRewardAdena","RateQuestRewardPotion","RateQuestRewardScroll","RateQuestRewardRecipe","RateQuestRewardMaterial"):
    expect("game/config/Rates.ini",key,"1")
PY
mariadb-install-db --no-defaults --basedir="$p" --datadir="$d/db" --auth-root-authentication-method=normal --skip-test-db --innodb-log-file-size=16M > "$d/db-install" 2>&1
mariadbd --no-defaults --basedir="$p" --datadir="$d/db" --socket= --bind-address=127.0.0.1 --port="$dbport" --pid-file="$d/db.pid" --log-error="$d/db.log" --innodb-log-file-size=16M &
db=$!
q=(mariadb --no-defaults --protocol=tcp -h127.0.0.1 "-P$dbport" -uroot --skip-ssl -NB)
for i in $(seq 100); do if "${q[@]}" -e 'SELECT 1' > /dev/null 2>&1; then break; fi; kill -0 "$db"; sleep .2; done
"${q[@]}" -e "CREATE DATABASE $schema"
for f in "$server"/db_installer/sql/{login,game}/*.sql; do "${q[@]}" "$schema" < "$f"; done
dump=(mariadb-dump --no-defaults --protocol=tcp -h127.0.0.1 "-P$dbport" -uroot --skip-ssl --skip-comments --skip-dump-date --order-by-primary "$schema")
"${dump[@]}" > "$d/pre.sql"
[[ $("${q[@]}" "$schema" -e 'SELECT (SELECT COUNT(*) FROM accounts),(SELECT COUNT(*) FROM characters)') == $'0\t0' ]]
javac --release 27 -cp "$server/libs/*" -d "$d" "$here/RetailAugmentationLive.java"
(cd "$server/login" && exec java -XX:ActiveProcessorCount=2 -Xms128m -Xmx384m -jar ../libs/LoginServer.jar) > "$d/login.log" 2>&1 & lpid=$!
for i in $(seq 120); do grep -q 'Login client listener started' "$d/login.log" && break; kill -0 "$lpid"; sleep .3; done
outcome=0
(cd "$server/game" && exec timeout 330 java -XX:ActiveProcessorCount=2 -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xms128m -Xmx660m -Dretail.aug.isolated=true -Dretail.aug.expectWeaponsOnly=true -cp "$d:../libs/*" RetailAugmentationLive) > "$d/game.log" 2>&1 & gpid=$!
wait "$gpid" || { echo "RETAIL_AUG_JAVA_EXIT code=$?"; outcome=1; }
gpid=
cp -- "$d/game.log" "$evidence/game-augmentation-B.log"
cp -- "$d/login.log" "$evidence/login-augmentation-B.log"
grep -aE 'RETAIL_AUG_|GeoEngine: Loaded|Registered on login|Shutdown persistence outcome' "$d/game.log" || true
grep -Fq 'RETAIL_AUG_COMPLETE' "$d/game.log" || outcome=1
grep -Fq 'Registered on login as Server' "$d/game.log" || outcome=1
grep -Fq 'Shutdown persistence outcome: no reported error' "$d/game.log" || outcome=1
if grep -Eq '(^|[ :])(WARNING|SEVERE)([ :]|$)|Shutdown persistence outcome: NOT_CONFIRMED' "$d/game.log" "$d/login.log"; then outcome=1; fi
halt "$lpid"; lpid=
"${q[@]}" -e "DROP DATABASE $schema; CREATE DATABASE $schema"
"${q[@]}" "$schema" < "$d/pre.sql"
"${dump[@]}" > "$d/restored.sql"
cmp "$d/pre.sql" "$d/restored.sql"
echo "RETAIL_AUG_DB_RESTORE exact=yes scratch_stage=S temp_NoSpawns=True"
exit "$outcome"
