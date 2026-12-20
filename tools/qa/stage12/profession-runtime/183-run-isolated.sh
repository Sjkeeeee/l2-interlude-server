#!/usr/bin/env bash
set -euo pipefail
umask 077
mode=${1:?stage C or S}; shift
runner=${1:?Java class}; shift
pass=${1:?literal PASS marker}; shift
[[ "$mode" == C || "$mode" == S ]]
[[ "$runner" =~ ^Retail[A-Za-z0-9]+$ ]]
w=${RETAIL_12_WORK_ROOT:-/tmp/l2dex-stage123-q211}
evidence=${RETAIL_12_EVIDENCE_DIR:-/workspace/scratch/e4cc013cfeff/retail12-3-recovery}
stamp=$(date -u +%Y%m%dT%H%M%SZ)-$runner
mkdir -p "$evidence"
summary="$evidence/$stamp.summary"

j=${RETAIL_12_JAVA_BIN:-/workspace/scratch/e4cc013cfeff/dot-release-audit/toolchain/jdk/bin}
p=${RETAIL_12_MARIADB_ROOT:-/workspace/scratch/e4cc013cfeff/dot-release-audit/db-pkg/usr}
export LD_LIBRARY_PATH="$p/lib/x86_64-linux-gnu"
export PATH="$p/bin:$p/sbin:$PATH"
src=${RETAIL_12_REPO:-$w/src}
app="$src/L2J_Mobius_CT_0_Interlude"
run=$(mktemp -d "$w/runtime.XXXXXX")
printf "RETAIL_12_WORK %s expected=%s
" "$run" "$pass" | tee "$summary"
ls_pid= gs_pid= db_pid= sampler_pid=
stop(){ if [[ -n "$1" ]]; then kill "$1" 2>/dev/null||true; wait "$1" 2>/dev/null||true; fi; }
cleanup(){
  local status=$?
  stop "$sampler_pid"; stop "$gs_pid"; stop "$ls_pid"; stop "$db_pid"
  # Preserve only compact evidence on disk before removing the disposable world and DB.
  {
    printf 'EXIT=%s\n' "$status"
    if [[ -f "$run/game.log" ]]; then
      sha256sum "$run/game.log"
      grep -E '(_PHASE|LOADOUT|FARM_DONE|STATE|COMPLETE|PASS|ERROR|Exception|RETAIL_12)' "$run/game.log" | tail -100 | cut -c1-400 || :
      tail -18 "$run/game.log" | cut -c1-400
    fi
  } >>"$summary"
  rm -rf -- "$run/db" "$run/server"
}
trap cleanup EXIT
mkdir "$run/server"
cp -a "$app/dist/." "$run/server"
cp "$src/build/dist/libs/"*.jar "$run/server/libs/"
read -r db lp gp bridge < <(python3 -c 'import socket; ss=[socket.socket() for i in range(4)]; [s.bind(("127.0.0.1",0)) for s in ss]; print(*(s.getsockname()[1] for s in ss))')
mariadb-install-db --no-defaults --basedir="$p" --datadir="$run/db" --auth-root-authentication-method=normal --skip-test-db >"$run/db-init.log" 2>&1
mariadbd --no-defaults --basedir="$p" --datadir="$run/db" --socket= --bind-address=127.0.0.1 --port="$db" --pid-file="$run/db.pid" --log-error="$run/db.log" --innodb-log-file-size=16M &
db_pid=$!
sql=(mariadb --no-defaults --protocol=tcp -h127.0.0.1 "-P$db" -uroot --skip-ssl -NB)
dump=(mariadb-dump --no-defaults --protocol=tcp -h127.0.0.1 "-P$db" -uroot --skip-ssl --skip-comments --skip-dump-date --order-by-primary l2dex_q211_qa)
for _ in $(seq 1 100); do
  if [[ -s "$run/db.pid" && $(<"$run/db.pid") == "$db_pid" ]] && "${sql[@]}" -e 'SELECT 1' >/dev/null 2>&1; then break; fi
  kill -0 "$db_pid"; sleep .2
done
"${sql[@]}" -e 'CREATE DATABASE l2dex_q211_qa CHARACTER SET utf8mb4'
for f in "$run/server"/db_installer/sql/{login,game}/*.sql; do "${sql[@]}" l2dex_q211_qa < "$f"; done
"${dump[@]}" > "$run/pre.sql"
python3 - "$run/server" "$db" "$lp" "$gp" "$bridge" "$mode" <<'PY'
from pathlib import Path
import re,sys
root=Path(sys.argv[1]); db,lp,gp,bridge,mode=sys.argv[2:]
def patch(relpath, values):
    f=root/relpath;s=f.read_text()
    for k,v in values.items():
        s,n=re.subn(rf"(?m)^{k}[ \t]*=[ \t]*[^\n]*$",lambda _:f"{k} = {v}",s)
        assert n==1,(relpath,k,n)
    f.write_text(s)
for app in ('login','game'):
    patch(f'{app}/config/Database.ini',dict(URL=f'jdbc:mysql://127.0.0.1:{db}/l2dex_q211_qa',Login='root',Password=''))
patch('login/config/Server.ini',dict(LoginserverHostname='127.0.0.1',LoginserverPort=lp,LoginHostname='127.0.0.1',LoginPort=bridge))
patch('game/config/Server.ini',dict(GameserverHostname='127.0.0.1',GameserverPort=gp,LoginHost='127.0.0.1',LoginPort=bridge))
patch('game/config/Development.ini',dict(NoSpawns='False'))
stages=[f for f in (root/'game'/'config').rglob('ServerStage.ini') if re.search(r'(?m)^StartStage\s*=\s*D\s*$',f.read_text())]
assert len(stages)==1,stages
stage=stages[0].relative_to(root)
patch(stage,dict(StartStage=mode))
PY
(cd "$run/server/login" && exec "$j/java" -XX:ActiveProcessorCount=2 -Xmx384m -jar ../libs/LoginServer.jar) >"$run/login.log" 2>&1 &
ls_pid=$!
for _ in $(seq 1 100); do
  if grep -Fq 'Login client listener started' "$run/login.log"; then break; fi
  kill -0 "$ls_pid"; sleep .3
done
grep -Fq 'Login client listener started' "$run/login.log"
(cd "$run/server/game" && exec timeout 250m "$j/java" -XX:ActiveProcessorCount=2 -Xmx1150m -Dretail.q211.isolated=true -Dretail.saga.isolated=true -Dretail.second.isolated=true -Dretail.q217.allowCrumaFloorQaRelocation=true -cp "$w/classes:../libs/*" "$runner" "$@") >"$run/game.log" 2>&1 &
gs_pid=$!
(
 while kill -0 "$gs_pid" 2>/dev/null; do
  { date -u +%FT%TZ; grep -E '(_PHASE|LOADOUT|FARM_DONE|_STEP|COMPLETE|PASS|ERROR|Exception|NATIVE_RECOVERY)' "$run/game.log" | tail -65 | cut -c1-350 || :; } >"$summary.live.new"
  mv -f "$summary.live.new" "$summary.live"
  if [[ "${GITHUB_ACTIONS:-}" == true ]]; then tail -4 "$summary.live" || :; fi
  sleep 20
 done
) &
sampler_pid=$!
rc=0
wait "$gs_pid" || rc=$?
gs_pid=
grep -F 'Registered on login as Server' "$run/game.log" || rc=1
grep -F "$pass" "$run/game.log" || rc=1
stop "$ls_pid"; ls_pid=
"${sql[@]}" -e 'DROP DATABASE l2dex_q211_qa;CREATE DATABASE l2dex_q211_qa CHARACTER SET utf8mb4'
"${sql[@]}" l2dex_q211_qa < "$run/pre.sql"
"${dump[@]}" > "$run/restored.sql"
cmp "$run/pre.sql" "$run/restored.sql"
echo RETAIL_12_DB_RESTORED_EXACT | tee -a "$summary"
"${sql[@]}" -e 'DROP DATABASE l2dex_q211_qa'
if grep -E '\b(WARNING|SEVERE)\b' "$run/login.log" "$run/game.log"; then rc=1; else echo RETAIL_12_LOGS_WARNING_0_SEVERE_0 | tee -a "$summary"; fi
exit "$rc"


