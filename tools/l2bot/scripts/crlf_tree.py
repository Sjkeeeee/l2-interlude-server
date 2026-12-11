"""Перевести .bat/.ini/README.txt в CRLF (для cmd.exe)."""
from pathlib import Path
import sys

def main() -> int:
    root = Path(sys.argv[1])
    files = list(root.rglob("*.bat")) + list(root.rglob("*.ini")) + [root / "README.txt"]
    for path in files:
        if not path.is_file():
            continue
        data = path.read_bytes().replace(b"\r\n", b"\n").replace(b"\n", b"\r\n")
        path.write_bytes(data)
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
