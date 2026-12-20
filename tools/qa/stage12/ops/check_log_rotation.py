#!/usr/bin/env python3
"""Exercise the installed JUL FileHandler configs in isolated directories."""
import argparse
from pathlib import Path
import re
import subprocess
import tempfile

KEY='java.util.logging.FileHandler.'
JAVA="""public class Rotate {
    public static void main(String[] args) {
        var engine = java.util.logging.Logger.getLogger("stage12.rotation");
        for (int i = 0; i < 80; i++) {
            engine.info("STAGE12_Y" + i + " " + "x".repeat(220));
        }
    }
}
"""

def read_prop(cfg, name):
    v=re.findall(r"(?m)^[ \t]*"+re.escape(name)+r"[ \t]*=[ \t]*([^\r\n]*)",cfg)
    if len(v)!=1:
        raise ValueError(f"{name} must appear once")
    return v[0].strip()

def run(cfg_path, app):
    conf=cfg_path.read_text(encoding="utf-8-sig")
    pattern=read_prop(conf,KEY+"pattern")
    bound=int(read_prop(conf,KEY+"limit"))
    count=int(read_prop(conf,KEY+"count"))
    if pattern!="log/java%g.log" or bound<=0 or count<2:
        raise ValueError(f"{app}: rotating file configuration missing")
    with tempfile.TemporaryDirectory(prefix=f"stage12-log-{app}-") as tmp:
        w=Path(tmp);(w/"log").mkdir()
        for prop,v in [("limit",1024),("count",3)]:
            conf,n=re.subn(r"(?m)^"+re.escape(KEY+prop)+r"[ \t]*=[^\n]*$",f"{KEY+prop} = {v}",conf)
            if n!=1:
                raise ValueError(f"{prop}: replacement not unique")
        (w/"log.cfg").write_text(conf)
        (w/"Rotate.java").write_text(JAVA)
        p=subprocess.run(["java","-Djava.util.logging.config.file=log.cfg","Rotate.java"],cwd=w,check=True,encoding="utf-8",stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=30)
        logs=sorted((w/"log").glob("java*.log"))
        if [x.name for x in logs]!=[f"java{i}.log" for i in range(3)]:
            raise ValueError(f"{app}: wrong generations")
        joined="\n".join(x.read_text() for x in logs)
        if "STAGE12_Y79 " not in joined or "STAGE12_Y0 " in joined:
            raise ValueError(f"{app}: failed newest/evicted control")
        if "Can't load log handler" in p.stderr:
            raise ValueError(f"{app}: logger failed")
        print(f"{app}: stock_limit={bound} stock_generations={count} test_generations=3 newest_present=yes oldest_evicted=yes bytes={sum(x.stat().st_size for x in logs)}")

if __name__=="__main__":
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("dist",type=Path)
    p=ap.parse_args()
    for app in ("login","game"):
        run(p.dist/app/"log.cfg", app)
