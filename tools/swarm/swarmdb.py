#!/usr/bin/env python3
"""DB/log side of the swarm harness (uses `sudo -n mysql` on the local runtime DB).
  seed SEED        : (server stopped) level 20, position around the Giran hub and a fixed item kit for every swbot character
  snapshot FILE    : item totals per item id over all swbot characters (inventory, paperdoll, warehouse) -> json
  compare A B      : print differences between two snapshots
  watch OUT SECS   : every 30 s: new SEVERE/exception lines in the game/login logs, GameServer CPU/RSS, online bots, odd positions, bad item rows
  cleanup          : delete swbot accounts, characters and everything they own
"""
import json, os, random, re, subprocess, sys, time
DB = 'l2jmobiusinterlude'
RT = '/workspace/l2-interlude-setup/runtime'
HX, HY, HZ = 82050, 148600, -3464
KIT = [(57, 100000), (7562, 50), (1835, 500), (1060, 20), (112, 1), (112, 1)]  # adena, Dimensional Diamond, soulshot NG, lesser healing potion, 2x Apprentice's Earring
BOTS = "SELECT charId FROM characters WHERE account_name LIKE 'swbot%'"

def sql(q):
    r = subprocess.run(['sudo', '-n', 'mysql', '-N', '-B', DB, '-e', q], capture_output=True, text=True)
    if r.returncode: raise SystemExit(r.stderr)
    return [l.split('\t') for l in r.stdout.splitlines() if l]

def seed(s):
    rnd = random.Random(int(s))
    ids = [int(r[0]) for r in sql(BOTS + " ORDER BY charId")]
    nxt = max(int(sql("SELECT IFNULL(MAX(object_id),0) FROM items")[0][0]), int(sql("SELECT IFNULL(MAX(charId),0) FROM characters")[0][0])) + 1000
    q = ["DELETE i FROM items i JOIN characters c ON i.owner_id=c.charId WHERE c.account_name LIKE 'swbot%'"]
    rows = []
    for cid in ids:
        q.append("UPDATE characters SET level=20, exp=835854, x=%d, y=%d, z=%d WHERE charId=%d" % (HX + rnd.randint(-250, 250), HY + rnd.randint(-250, 250), HZ, cid))
        for item, cnt in KIT:
            rows.append("(%d,%d,%d,%d,0,'INVENTORY',0)" % (cid, nxt, item, cnt)); nxt += 1
    for i in range(0, len(rows), 500):
        q.append("INSERT INTO items (owner_id,object_id,item_id,count,enchant_level,loc,loc_data) VALUES " + ",".join(rows[i:i + 500]))
    sql(";".join(q))
    print("seeded %d characters, last object id %d" % (len(ids), nxt - 1))

def snapshot(path):
    tot = {r[0]: int(r[1]) for r in sql("SELECT i.item_id, SUM(i.count) FROM items i JOIN characters c ON i.owner_id=c.charId WHERE c.account_name LIKE 'swbot%' GROUP BY i.item_id")}
    tot['_rows'] = int(sql("SELECT COUNT(*) FROM items i JOIN characters c ON i.owner_id=c.charId WHERE c.account_name LIKE 'swbot%'")[0][0])
    tot['_online'] = int(sql("SELECT COUNT(*) FROM characters WHERE account_name LIKE 'swbot%' AND online=1")[0][0])
    json.dump(tot, open(path, 'w'), indent=1, sort_keys=True); print(path, tot)

def compare(a, b):
    A, B = json.load(open(a)), json.load(open(b))
    for k in sorted(set(A) | set(B), key=str):
        if A.get(k, 0) != B.get(k, 0): print("%-8s %12d -> %12d  (%+d)" % (k, A.get(k, 0), B.get(k, 0), B.get(k, 0) - A.get(k, 0)))

def proc():
    p = subprocess.run(['pgrep', '-f', 'GameServer.jar'], capture_output=True, text=True).stdout.split()
    if not p: return None
    pid = p[0]
    st = open('/proc/%s/stat' % pid).read().split(')')[1].split()
    ticks = int(st[11]) + int(st[12])
    rss = [l for l in open('/proc/%s/status' % pid) if l.startswith('VmRSS')][0].split()[1]
    return pid, ticks, int(rss) // 1024

def watch(out, secs):
    os.makedirs(out, exist_ok=True)
    logs = {f: os.path.getsize(f) if os.path.exists(f) else 0 for f in [RT + '/game/log/java0.log', RT + '/game/log/stdout.log', RT + '/login/log/stdout.log']}
    pat = re.compile(r'SEVERE|Exception|Error:|WARNING')
    w = open(out + '/watcher.log', 'a'); end = time.time() + float(secs); last = proc(); lt = time.time()
    while time.time() < end:
        time.sleep(30)
        bad = []
        for f in logs:
            if not os.path.exists(f): continue
            sz = os.path.getsize(f)
            if sz < logs[f]: logs[f] = 0
            with open(f, errors='replace') as h:
                h.seek(logs[f]); new = h.read(); logs[f] = sz
            bad += ["%s: %s" % (os.path.basename(os.path.dirname(os.path.dirname(f))) + '/' + os.path.basename(f), l.strip()[:300]) for l in new.splitlines() if pat.search(l)]
        p = proc(); cpu = -1
        if p and last and p[0] == last[0]: cpu = round((p[1] - last[1]) / os.sysconf('SC_CLK_TCK') / (time.time() - lt) * 100)
        last, lt = p, time.time()
        onl = sql("SELECT COUNT(*) FROM characters WHERE account_name LIKE 'swbot%' AND online=1")[0][0]
        odd = sql("SELECT char_name,x,y,z FROM characters WHERE account_name LIKE 'swbot%%' AND (ABS(x-%d)>6000 OR ABS(y-%d)>6000 OR z<%d OR z>%d)" % (HX, HY, HZ - 400, HZ + 400))
        badrows = sql("SELECT COUNT(*) FROM items WHERE count<=0 OR count>2147483647")[0][0]
        w.write("%s cpu=%s%% rss=%sMiB online_bots=%s odd_pos=%s bad_item_rows=%s log_hits=%d\n" % (time.strftime('%H:%M:%S'), cpu, p[2] if p else '-', onl, odd[:5], badrows, len(bad)))
        for l in bad[:40]: w.write("   LOG " + l + "\n")
        w.flush()

def cleanup():
    B = "(SELECT charId FROM characters WHERE account_name LIKE 'swbot%')"
    q = ["DELETE FROM items WHERE owner_id IN (SELECT * FROM %s t)" % B]
    for t in ['character_skills', 'character_skills_save', 'character_shortcuts', 'character_variables', 'character_quests', 'character_item_reuse_save',
              'character_macroses', 'character_hennas', 'character_recipebook', 'character_subclasses', 'character_offline_trade', 'character_offline_trade_items']:
        q.append("DELETE FROM %s WHERE charId IN (SELECT * FROM %s t)" % (t, B))
    q += ["DELETE FROM characters WHERE account_name LIKE 'swbot%'", "DELETE FROM account_gsdata WHERE account_name LIKE 'swbot%'", "DELETE FROM accounts WHERE login LIKE 'swbot%'"]
    for x in q:
        try: sql(x)
        except SystemExit as e: print("skip:", x[:60], str(e)[:80])
    print("bots removed")

if __name__ == '__main__':
    c = sys.argv[1]
    {'seed': lambda: seed(sys.argv[2]), 'snapshot': lambda: snapshot(sys.argv[2]), 'compare': lambda: compare(sys.argv[2], sys.argv[3]),
     'watch': lambda: watch(sys.argv[2], sys.argv[3]), 'cleanup': cleanup}[c]()
