#!/bin/bash
set -euo pipefail
D=$(cd "$(dirname "$0")" && pwd)
W="$D"
A="$D/../dot-release-audit"
repo="$A/candidate"
p="$A/db-pkg/usr"
d=$(mktemp -d "$D/freight.XXXXXX")
chmod 700 "$d"
pkg="$d/server"
export JAVA_HOME="$A/toolchain/jdk"
java="$JAVA_HOME/bin/java"
export LD_LIBRARY_PATH="$p/lib/x86_64-linux-gnu"
export PATH="$p/bin:$p/sbin:$PATH"
export PYTHONPATH="${L2DEX_QA_CLIENT_SRC:-$repo/tools/l2bot/src}"
export L2BOT_HOME="$repo/tools/l2bot"
dbport=13515; lp=12515; gp=17515; glp=19515
python - "$dbport" "$lp" "$gp" "$glp" <<'PY2'
import socket, sys
for p in sys.argv[1:]:
    with socket.socket() as s:
        s.bind(("127.0.0.1", int(p)))
PY2
db= lp_pid= gs=
stop_one(){ [ -z "$1" ] || { kill "$1" 2>/dev/null || true; wait "$1" 2>/dev/null || true; }; }
cleanup() {
 rc=$?
 set +e
 stop_one "$gs"; stop_one "$lp_pid"
 if [ "$rc" -ne 0 ] && [ -n "$db" ] && [ -s "$d/pre.sql" ]; then
   "${q[@]}" -e "DROP DATABASE $schema; CREATE DATABASE $schema" &&
   "${q[@]}" "$schema" < "$d/pre.sql" &&
   "${dump[@]}" > "$d/restored.sql" &&
   cmp "$d/pre.sql" "$d/restored.sql" &&
   echo "Recovery after unsuccessful attempt: restored dump matches."
 fi
 stop_one "$db"
 rm -f "$d/party0.yaml" "$d/party1.yaml"
}
trap cleanup EXIT
mkdir "$pkg"
if [ -n "${L2DEX_QA_PACKAGE:-}" ]; then
  python -m zipfile -e "$L2DEX_QA_PACKAGE" "$pkg"
else
  cp -a "$repo/L2J_Mobius_CT_0_Interlude/dist/." "$pkg/"
  cp -a "$repo/build/dist/." "$pkg/"
fi
python - "$pkg" "$dbport" "$lp" "$gp" "$glp" <<'PY2'
import re,sys
from pathlib import Path
p, d, lp, gp, glp = Path(sys.argv[1]), *sys.argv[2:]
def patch(relpath, values):
    f=p/relpath
    s=f.read_text()
    for k,v in values.items():
        s,n=re.subn(rf'^{k}\s*=.*$', f'{k} = {v}', s, flags=re.M)
        assert n==1, (k,n)
    f.write_text(s)
for srv in ("game", "login"):
    f=p/f"{srv}/config/Database.ini"
    s=re.sub(r"jdbc:mysql://(?:localhost|127[.]0[.]0[.]1)(?::3306)?/", f"jdbc:mysql://127.0.0.1:{d}/", f.read_text())
    assert f":{d}/" in s
    f.write_text(s)
    patch(f"{srv}/config/Database.ini", {"Login":"root","Password":""})
patch("login/config/Server.ini",{"LoginserverHostname":"127.0.0.1","LoginserverPort":lp,"LoginPort":glp})
patch("game/config/Server.ini",{"GameserverHostname":"127.0.0.1","GameserverPort":gp,"LoginPort":glp})
patch("game/config/GeoEngine.ini",{"PathFinding":"0"})
patch("game/config/General.ini",{"LogItems":"True"})
(p/"game/config/ipconfig.xml").write_text('<gameserver address="127.0.0.1"><define subnet="127.0.0.0/8" address="127.0.0.1"/></gameserver>')
PY2
mariadb-install-db --no-defaults --basedir="$p" --datadir="$d/db" --auth-root-authentication-method=normal --skip-test-db > "$d/db-install" 2>&1
mariadbd --no-defaults --basedir="$p" --datadir="$d/db" --socket= --bind-address=127.0.0.1 --port="$dbport" --pid-file="$d/db.pid" --log-error="$d/db.log" &
db=$!
q=(mariadb --no-defaults --protocol=tcp -h127.0.0.1 "-P$dbport" -uroot -NB)
for i in $(seq 100); do if "${q[@]}" -e 'SELECT 1' > /dev/null 2>&1; then break; fi; kill -0 "$db"; sleep .2; done
schema=l2jmobiusinterlude
"${q[@]}" -e "CREATE DATABASE $schema"
for f in "$pkg"/db_installer/sql/{login,game}/*.sql; do "${q[@]}" "$schema" < "$f"; done
dump=(mariadb-dump --no-defaults --protocol=tcp -h127.0.0.1 "-P$dbport" -uroot --skip-comments --skip-dump-date --order-by-primary "$schema")
"${dump[@]}" > "$d/pre.sql"
test -s "$d/pre.sql"
( cd "$pkg/login" && exec "$java" -Xms128m -Xmx512m -jar ../libs/LoginServer.jar ) > "$d/login.log" 2>&1 &
lp_pid=$!
start_game(){
( cd "$pkg/game" && exec "$java" -Xms256m -Xmx1536m -jar ../libs/GameServer.jar ) >> "$d/game.log" 2>&1 &
 gs=$!
 python - "$gp" <<'PY2'
import socket,sys,time
for _ in range(180):
    try:
        with socket.create_connection(("127.0.0.1",int(sys.argv[1])), .3):
            break
    except OSError:
        time.sleep(.5)
else:
    raise SystemExit("Local test game server failed to listen")
PY2
 sleep 2
}
start_game
python - "$d" "$lp" <<'PY2'
import secrets, sys, yaml
from pathlib import Path
for idx,name in enumerate(("WxPartyAlpha","WxPartyBravo")):
    p=Path(sys.argv[1])/f"party{idx}.yaml"
    p.write_text(yaml.safe_dump(dict(server="mobius",login=dict(host="127.0.0.1",port=int(sys.argv[2])),game=dict(protocol=746),account=dict(login=secrets.token_hex(5),password=secrets.token_hex(6)),character=dict(name=name,race=0,class_id=0),start_mode="fresh",panel=dict(enabled=False),hunt=dict(radius=700,pickup=False))))
PY2
python "$D/trade.py" "$d/party0.yaml" "$d/party1.yaml" create
sleep 3
stop_one "$gs"; gs=
"${q[@]}" "$schema" <<'SQL'
SET @a = (SELECT charId FROM characters WHERE char_name='WxPartyAlpha');
SET @b = (SELECT charId FROM characters WHERE char_name='WxPartyBravo');
SET @oid = (SELECT GREATEST(COALESCE(MAX(object_id),0), @a, @b)+500 FROM items);
DELETE FROM items WHERE owner_id IN (@a,@b) AND item_id IN (57,1864);
INSERT INTO items (owner_id,object_id,item_id,count,loc,loc_data) VALUES (@a,@oid,57,2000,'INVENTORY',0),(@b,@oid+1,57,29,'INVENTORY',0),(@a,@oid+2,1864,5,'INVENTORY',0);
UPDATE characters SET x=-81895, y=243917, z=-3712 WHERE charId IN (@a,@b);
SET @sender = (SELECT account_name FROM characters WHERE charId=@a);
UPDATE characters SET account_name=@sender WHERE charId=@b;
SQL
python3 - "$d" <<'PY2'
from pathlib import Path
import sys, yaml
d=Path(sys.argv[1])
a,b=[d/f"party{i}.yaml" for i in range(2)]
x,y=yaml.safe_load(a.read_text()),yaml.safe_load(b.read_text())
y["account"]=x["account"]
b.write_text(yaml.safe_dump(y))
PY2
start_game
python "$W/freight.py" "$d/party0.yaml" send
sleep 3
got=$("${q[@]}" "$schema" -e "SELECT CONCAT(loc,':',SUM(count)) FROM items INNER JOIN characters ON owner_id=charId WHERE char_name='WxPartyBravo' AND item_id=1864 GROUP BY loc")
test "$got" = 'FREIGHT:2'
echo "MariaDB verified recipient FREIGHT:2 before withdrawal."
python "$W/freight.py" "$d/party1.yaml" receive
sleep 3
stop_one "$gs"; gs=
stop_one "$lp_pid"; lp_pid=
got=$("${q[@]}" "$schema" -e "SELECT CONCAT(IF(char_name='WxPartyAlpha','A','B'), ':',item_id,':',SUM(count)) FROM items INNER JOIN characters ON owner_id=charId WHERE char_name IN ('WxPartyAlpha','WxPartyBravo') AND item_id IN (57,1864) GROUP BY char_name,item_id ORDER BY char_name,item_id")
printf '%s\n' "$got"
test "$got" = $'A:57:1000\nA:1864:3\nB:57:29\nB:1864:2'
test "$("${q[@]}" "$schema" -e "SELECT COUNT(*) FROM items INNER JOIN characters ON owner_id=charId WHERE char_name IN ('WxPartyAlpha','WxPartyBravo') AND item_id=1864 AND loc<>'INVENTORY'")" = 0
"${q[@]}" -e "DROP DATABASE $schema; CREATE DATABASE $schema"
"${q[@]}" "$schema" < "$d/pre.sql"
"${dump[@]}" > "$d/restored.sql"
cmp "$d/pre.sql" "$d/restored.sql"
echo "Recovery: pre-test dump and restored dump identical."
