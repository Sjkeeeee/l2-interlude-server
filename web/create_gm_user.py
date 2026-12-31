from argparse import ArgumentParser
import base64
import getpass
import hashlib
import os
from pathlib import Path
import re
import secrets


def main():
    parser = ArgumentParser(description="Добавить отдельную учётную запись панели GM.")
    parser.add_argument("file", type=Path, help="Путь к файлу пользователей вне репозитория.")
    parser.add_argument("login")
    args = parser.parse_args()
    if not re.fullmatch(r"[a-z0-9_.-]{3,32}", args.login):
        parser.error("Имя должно содержать от 3 до 32 строчных букв ASCII, цифр, точек, дефисов или подчёркиваний.")
    output = args.file.resolve()
    if any((parent / ".git").exists() for parent in [output.parent, *output.parent.parents]):
        parser.error("Храните файл пользователей вне рабочей копии Git.")
    if output.exists() and any(line.startswith(args.login + "\t") for line in output.read_text(encoding="utf-8").splitlines()):
        parser.error("Такой пользователь уже есть.")
    value = getpass.getpass("Пароль GM (12–128 символов): ")
    if not 12 <= len(value) <= 128 or value != getpass.getpass("Повторите пароль: "):
        parser.error("Проверьте длину пароля и повторный ввод.")
    salt, seed = secrets.token_bytes(16), secrets.token_bytes(20)
    password_hash = hashlib.pbkdf2_hmac("sha256", value.encode("utf-8"), salt, 600_000)
    with os.fdopen(os.open(output, os.O_APPEND | os.O_CREAT | os.O_WRONLY, 0o600), "a", encoding="utf-8") as file:
        file.write("\t".join((args.login, "GM", salt.hex(), password_hash.hex(), seed.hex())) + "\n")
    print("Добавьте ключ в приложение как TOTP, SHA-1, 6 цифр, 30 секунд.")
    print(base64.b32encode(seed).decode("ascii"))


if __name__ == "__main__":
    main()
