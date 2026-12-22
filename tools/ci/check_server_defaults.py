"""Check the tracked retail defaults; never print configured values."""
from decimal import Decimal, InvalidOperation
from pathlib import Path
import re


CONFIG = (Path(__file__).resolve().parents[2]
          / "L2J_Mobius_CT_0_Interlude" / "dist" / "game" / "config")
RATES = (
    "RateXp", "RateSp", "RatePartyXp", "RatePartySp",
    "DeathDropAmountMultiplier", "DeathDropChanceMultiplier",
    "SpoilDropAmountMultiplier", "SpoilDropChanceMultiplier",
)
EXPECTED = {
    "Rates.ini": dict.fromkeys(RATES, "1"),
    "Custom/ServerStage.ini": {"Enabled": "true", "StartStage": "D"},
    "Custom/Phantom.ini": {
        "Enabled": "true", "AutoSpawnCount": "60", "PopulationPreset": "stage_living",
        "StrictX1Economy": "True", "ChatBrain": "template", "GrokApiKey": "",
    },
}


def check_defaults(config):
    errors = []
    for name, defaults in EXPECTED.items():
        try:
            lines = (config / name).read_text(encoding="utf-8-sig").splitlines()
        except (OSError, UnicodeError):
            errors.append(f"{name}: cannot read config")
            continue
        for key, expected in defaults.items():
            pattern = re.compile(rf"^\s*{re.escape(key)}\s*=\s*(.*?)\s*$")
            values = [match[1] for line in lines if (match := pattern.fullmatch(line))]
            if len(values) != 1:
                errors.append(f"{name}: {key} must appear exactly once")
                continue
            value = values[0]
            if key in RATES:
                try:
                    valid = Decimal(value) == 1
                except InvalidOperation:
                    valid = False
            elif key == "Enabled":
                valid = value.casefold() == expected
            else:
                valid = value == expected
            if not valid:
                errors.append(f"{name}: unexpected default for {key}")
    return errors


if __name__ == "__main__":
    try:
        problems = check_defaults(CONFIG)
    except OSError:
        raise SystemExit("Cannot read tracked Interlude configuration") from None
    if problems:
        raise SystemExit("\n".join(problems))
    print("Tracked Interlude defaults are correct.")
