#!/usr/bin/env bash
# Linux/test twin of apply_preset.bat. Usage: apply_preset.sh x1|x3|x7 [config_dir]
# Merges game/config/presets/<name>/**/*.ini into the config: only the listed keys change.
set -euo pipefail
preset="${1:-}"
root="$(cd "$(dirname "$0")" && pwd)"
config="${2:-$root/game/config}"
src="$config/presets/$preset"
if [ -z "$preset" ] || [ ! -d "$src" ]; then
  echo "Usage: apply_preset.sh x1|x3|x7 [config_dir]  (available: $(ls "$config/presets" 2>/dev/null | grep -v active.txt | tr '\n' ' '))"
  exit 1
fi
python3 - "$src" "$config" "$preset" <<'PY'
import os, re, sys
src, config, preset = sys.argv[1:4]
for dp, _, files in os.walk(src):
    for f in files:
        if not f.endswith('.ini'):
            continue
        rel = os.path.relpath(os.path.join(dp, f), src)
        target = os.path.join(config, rel)
        if not os.path.isfile(target):
            print('Skip', rel)
            continue
        text = open(target, newline='').read()
        nl = '\r\n' if '\r\n' in text else '\n'
        n = 0
        for line in open(os.path.join(dp, f), newline='').read().splitlines():
            m = re.match(r'^\s*([A-Za-z0-9_]+)\s*=\s*(.*?)\s*$', line)
            if not m:
                continue
            key, value = m.groups()
            pat = re.compile(r'^' + re.escape(key) + r'[ \t]*=[ \t]*[^\r\n]*', re.M)
            if pat.search(text):
                text = pat.sub(lambda _m: key + ' = ' + value, text, count=1)
            else:
                if not text.endswith(nl):
                    text += nl
                text += key + ' = ' + value + nl
            n += 1
        open(target, 'w', newline='').write(text)
        print(f'{rel} : {n} keys set from preset {preset}')
open(os.path.join(config, 'presets', 'active.txt'), 'w').write(preset + '\n')
PY
echo "Preset $preset applied. Restart the game server."
