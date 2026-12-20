#!/usr/bin/env python3
"""Check an ordinary isolated 15x boat regression. Fail closed on any application errors."""
from collections import Counter
import hashlib
import pathlib
import re
import sys
root = pathlib.Path(sys.argv[1])
game, login = ((root / name).read_text(errors="replace") for name in ("game.log", "login.log"))
expected = {
    "Rune>Primeval", "Primeval>Rune", "TalkingIsland>Gludin", "Gludin>TalkingIsland",
    "Gludin>Rune", "Rune>Gludin",
}
passes = Counter(re.findall(r"^BOAT121 PASS route=\d+ (\S+) .*no_water=true moving_off_denied=true sail_samples=\d+ hp_loss=0\.0$",game,re.M))
visibility = Counter(re.findall(r"^BOAT121 VISIBILITY point=(\S+).*world_unchanged=true$",game,re.M))
assert passes == Counter(expected), passes
assert len(visibility)==12 and all(value==1 for value in visibility.values()),visibility
assert len(re.findall(r"^BOAT121 wrong_ticket .*water=false.*still_onboard=false wrong_count=1 pass=true$",game,re.M))==6
assert "BOAT121 DONE route_failures=0 mode=candidate" in game
assert "native_initial_docks talking=true gludin=true rune=true" in game
assert re.search(r"^BOAT121 paid route=5 Rune .*dock_talking=true dock_gludin=true dock_rune=false$",game,re.M)
for text in (game,login):
    assert not re.search(r"\b(?:WARNING|SEVERE|ERROR)\b|StackOverflowError|Exception in thread",text), "application diagnostics"
before=(root/"pre.sql").read_bytes()
assert before==(root/"restored.sql").read_bytes()
assert "Shutdown complete" in (root/"db.log").read_text()
print("BOAT121 PROTECTED CHECK PASS: 6 directions, 6 wrong-ticket controls, 12 visibility controls, DB SHA256",hashlib.sha256(before).hexdigest())
