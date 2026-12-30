#!/usr/bin/env python3
"""Реальные клиенты Interlude и метрики локального стенда L2Dex."""

import argparse
import asyncio
from collections import Counter
from dataclasses import dataclass
from datetime import datetime, timezone
import json
import logging
import math
import os
from pathlib import Path
import re
import secrets
import statistics
import subprocess
import tempfile
import time

from l2bot.protocol import opcodes
from l2bot.protocol.game import GameClient
from l2bot.protocol.login import LOGIN_PACER, LoginBlocked, LoginClient

HOST = "127.0.0.1"
PROFILES = (100, 300, 500)
BASE_CLASSES = ((0, 0), (1, 18), (2, 31), (3, 44), (4, 53))
JFR_EVENTS = "l2dex.GameTimeTick,l2dex.LoadHeap,jdk.GarbageCollection"


def utc_now() -> datetime:
    return datetime.now(timezone.utc)


def milliseconds(seconds: float) -> float:
    return round(seconds * 1000, 3)


def stats(values: list[float]) -> dict | None:
    if not values:
        return None
    ordered = sorted(values)
    return {
        "samples": len(ordered),
        "min": round(ordered[0], 3),
        "median": round(statistics.median(ordered), 3),
        "p95": round(ordered[math.ceil(len(ordered) * 0.95) - 1], 3),
        "max": round(ordered[-1], 3),
    }


def java_duration_ms(text: str) -> float:
    match = re.fullmatch(r"PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?", text)
    if not match:
        raise ValueError("Неверный формат длительности JFR.")
    hours, minutes, seconds = (float(part or 0) for part in match.groups())
    return (hours * 3600 + minutes * 60 + seconds) * 1000


def profile_metrics(events: list, begin: datetime, end: datetime) -> dict:
    ticks, intervals, heap_used, heap_committed, pauses = [], [], [], [], []
    for entry in events:
        event = entry["values"]
        at = datetime.fromisoformat(event["startTime"])
        if not begin <= at < end:
            continue
        if entry["type"] == "l2dex.GameTimeTick":
            ticks.append(java_duration_ms(event["duration"]))
            if event["intervalNanos"] > 0:
                intervals.append(event["intervalNanos"] / 1_000_000)
        elif entry["type"] == "l2dex.LoadHeap":
            heap_used.append(event["used"] / (1024 * 1024))
            heap_committed.append(event["committed"] / (1024 * 1024))
        elif entry["type"] == "jdk.GarbageCollection":
            pauses.append(java_duration_ms(event["sumOfPauses"]))
    return {
        "tick_work_ms": stats(ticks),
        "tick_interval_ms": stats(intervals),
        "heap_used_mib": stats(heap_used),
        "heap_committed_mib": stats(heap_committed),
        "gc_count": len(pauses),
        "gc_pause_total_ms": round(sum(pauses), 3),
        "gc_pause_ms": stats(pauses),
    }


def jdk(home: Path, tool: str, *arguments: str) -> str:
    executable = home / "bin" / (tool + (".exe" if os.name == "nt" else ""))
    result = subprocess.run([str(executable), *arguments], capture_output=True, encoding="utf-8",
                            errors="replace", timeout=50)
    if result.returncode:
        raise RuntimeError(f"{tool} завершился с кодом {result.returncode}. Проверьте JVM тестового стенда.")
    return result.stdout


def verified_jvm(properties: str, jar: str, marker: str, ports: str) -> bool:
    selected = {}
    for line in properties.splitlines():
        key, separator, value = line.partition("=")
        if separator and key in {"sun.java.command", "l2dex.loadTestId", "l2dex.loadPorts"}:
            selected[key] = value
    command = selected.get("sun.java.command", "")
    return (selected.get("l2dex.loadTestId") == marker and selected.get("l2dex.loadPorts") == ports
            and command.replace("\\", "/").split("/")[-1] == jar)


def verify_redirect(session, port: int, server_id: int) -> None:
    if session.game_host != HOST or session.game_port != port or session.server_id != server_id:
        raise ValueError("LoginServer предложил другой игровой стенд. Соединение не открыто.")


@dataclass
class Participant:
    client: GameClient
    measuring: bool = False
    moves_seen: int = 0
    chats_seen: int = 0

    def listen(self, opcode: int, packet: bytes) -> None:
        if (not self.measuring or opcode not in (opcodes.S_MOVE_TO_LOCATION, opcodes.S_CREATURE_SAY)
                or len(packet) < 5 or int.from_bytes(packet[1:5], "little") != self.client.world.me.object_id):
            return
        if opcode == opcodes.S_MOVE_TO_LOCATION:
            self.moves_seen += 1
        else:
            self.chats_seen += 1


async def enter(args, account_prefix: str, index: int) -> Participant:
    account = f"ld{account_prefix}{index:03}"
    password = secrets.token_hex(7)
    login = LoginClient(HOST, args.login_port, account, password, server="mobius")
    async with asyncio.timeout(55):
        session = await login.connect_and_play(preferred_id=args.server_id)
        verify_redirect(session, args.game_port, args.server_id)
        client = GameClient(session)
        participant = Participant(client)
        client.add_listener(participant.listen)
        try:
            await client.connect()
            slots = await client.wait_char_list()
            if not slots:
                race, character_class = BASE_CLASSES[index % len(BASE_CLASSES)]
                name = f"Ld{account_prefix}{index:03}"
                if not await client.create_character(name, race=race, class_id=character_class):
                    raise RuntimeError("Создание тестового персонажа отклонено.")
                await client.wait_char_list()
            await client.select_and_enter()
            return participant
        except BaseException:
            await client.close()
            raise


async def ramp(args, clients: list[Participant], prefix: str, start: int, target: int) -> tuple[int, Counter, bool]:
    errors = Counter()
    attempted = start
    for offset in range(start, target, 4):
        batch = range(offset, min(offset + 4, target))
        attempted += len(batch)
        batch_results = await asyncio.gather(*(enter(args, prefix, index) for index in batch), return_exceptions=True)
        for result in batch_results:
            if isinstance(result, BaseException):
                errors[type(result).__name__] += 1
            else:
                clients.append(result)
        if errors["LoginBlocked"] or errors["ValueError"]:
            return attempted, errors, True
        if attempted % 20 == 0:
            active = sum(item.client.connected for item in clients)
            print(f"Подключения: {active} из {target}", flush=True)
        if len(clients) == 0 and attempted >= 4:
            return attempted, errors, True
    return attempted, errors, False


async def exercise(participant: Participant, delay: float, index: int) -> tuple[bool, bool, float | None]:
    await asyncio.sleep(delay)
    client = participant.client
    if not client.connected:
        return False, False, None
    me = client.world.me
    x, y = ((48, 0), (0, 48), (-48, 0), (0, -48))[index % 4]
    await client.move_to(me.x + x, me.y + y, me.z)
    await client.say_all("L2Dex QA")
    start = time.perf_counter()
    latency = milliseconds(time.perf_counter() - start) if await client.refresh_inventory() else None
    return True, True, latency


async def capture(args, count: int, clients: list[Participant], directory: Path) -> dict:
    name = "l2dex-profile-" + secrets.token_hex(6)
    recording = directory / (name + ".jfr")
    await asyncio.to_thread(jdk, args.java_home, "jcmd", str(args.game_pid), "JFR.start", f"name={name}",
                            "settings=default", "maxsize=32m", "disk=true")
    try:
        start = utc_now()
        before = sum(player.client.connected for player in clients)
        minimum = before
        active = [player for player in clients if player.client.connected]
        for player in active:
            player.measuring = True
            player.moves_seen = player.chats_seen = 0
        pending = asyncio.gather(*(exercise(player, args.seconds * index / (2 * len(active)), index)
                                   for index, player in enumerate(active)), return_exceptions=True)
        for _ in range(args.seconds):
            await asyncio.sleep(1)
            minimum = min(minimum, sum(player.client.connected for player in active))
        measurements = await pending
        end = utc_now()
        for player in active:
            player.measuring = False
    finally:
        await asyncio.to_thread(jdk, args.java_home, "jcmd", str(args.game_pid), "JFR.stop", f"name={name}",
                                'filename="' + recording.as_posix() + '"')
    exported = await asyncio.to_thread(jdk, args.java_home, "jfr", "print", "--json", "--events", JFR_EVENTS, str(recording))
    metadata = profile_metrics(json.loads(exported)["recording"]["events"], start, end)
    recording.unlink()
    commands = [entry for entry in measurements if isinstance(entry, tuple)]
    metadata.update({
        "requested_clients": count,
        "clients_at_start": before,
        "clients_min": minimum,
        "seconds": round((end - start).total_seconds(), 3),
        "movement_commands": sum(move for move, _, _ in commands),
        "movement_confirmed_clients": sum(player.moves_seen > 0 for player in active),
        "chat_commands": sum(chat for _, chat, _ in commands),
        "chat_confirmed_clients": sum(player.chats_seen > 0 for player in active),
        "inventory_rtt_ms": stats([latency for _, _, latency in commands if latency is not None]),
        "activity_errors": dict(Counter(type(entry).__name__ for entry in measurements if isinstance(entry, BaseException))),
    })
    return metadata


async def run(args, report: dict, output) -> bool:
    clients: list[Participant] = []
    prefix = secrets.token_hex(3)
    ports = f"{args.login_port},{args.game_port}"
    for pid, jar in ((args.login_pid, "LoginServer.jar"), (args.game_pid, "GameServer.jar")):
        properties = await asyncio.to_thread(jdk, args.java_home, "jcmd", str(pid), "VM.system_properties")
        if not verified_jvm(properties, jar, args.test_id, ports):
            raise RuntimeError("Не подтверждён отдельный JVM-стенд с двумя указанными портами.")
    start = 0
    successful = True
    with tempfile.TemporaryDirectory(prefix="l2dex-load-") as temp:
        directory = Path(temp)
        # Keep the existing client's pacing while isolating its state from other local clients.
        LOGIN_PACER.path = str(directory / "login-pacer.json")
        try:
            for count in args.profiles:
                start, errors, interrupted = await ramp(args, clients, prefix, start, count)
                if interrupted:
                    report["stopped"] = {"requested_clients": count, "entered": len(clients), "login_errors": dict(errors)}
                    return False
                metric = await capture(args, count, clients, directory)
                metric["login_errors"] = {name: amount for name, amount in errors.items() if amount}
                report["profiles"].append(metric)
                successful &= (metric["clients_min"] == count and metric["movement_confirmed_clients"] > 0
                               and metric["chat_confirmed_clients"] > 0 and metric["inventory_rtt_ms"] is not None
                               and metric["movement_commands"] == count and metric["chat_commands"] == count
                               and metric["tick_work_ms"] is not None and metric["heap_used_mib"] is not None)
                write_report(output, report)
                print(f"Профиль {count}: минимум {metric['clients_min']} клиентов за {metric['seconds']} с.", flush=True)
        finally:
            await asyncio.gather(*(player.client.close() for player in clients), return_exceptions=True)
    return successful


def write_report(output, data: dict):
    output.seek(0)
    json.dump(data, output, ensure_ascii=False, indent=2)
    output.write("\n")
    output.truncate()
    output.flush()


def arguments():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", type=Path, default=os.environ.get("JAVA_HOME"))
    parser.add_argument("--login-pid", type=int, required=True)
    parser.add_argument("--game-pid", type=int, required=True)
    parser.add_argument("--login-port", type=int, required=True)
    parser.add_argument("--game-port", type=int, required=True)
    parser.add_argument("--server-id", type=int, default=1)
    parser.add_argument("--test-id", required=True, help="Метка из параметров обеих тестовых JVM.")
    parser.add_argument("--profile", action="append", type=int, choices=PROFILES)
    parser.add_argument("--smoke", action="store_true", help="Проверка сценария двумя клиентами.")
    parser.add_argument("--seconds", type=int, default=20)
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    if (not args.java_home or min(args.login_pid, args.game_pid) < 1 or args.login_pid == args.game_pid
            or not re.fullmatch(r"[A-Za-z0-9_-]{16,64}", args.test_id)):
        parser.error("Проверьте Java, PID обеих JVM и метку тестового стенда.")
    if (not all(1 <= port <= 65535 for port in (args.login_port, args.game_port))
            or args.login_port == args.game_port or not 1 <= args.server_id <= 255):
        parser.error("Проверьте порты и ID GameServer.")
    if not 8 <= args.seconds <= 120 or (args.smoke and args.profile):
        parser.error("Длительность профиля 8–120 с. Укажите либо --smoke, либо --profile.")
    args.profiles = (2,) if args.smoke else sorted(set(args.profile or PROFILES))
    return args


def main() -> int:
    logging.getLogger("l2bot").setLevel(logging.CRITICAL)
    args = arguments()
    result = {"started_at": utc_now().isoformat(), "host": HOST, "profiles": []}
    with args.report.open("x", encoding="utf-8") as output:
        try:
            result["completed"] = asyncio.run(run(args, result, output))
        except (OSError, RuntimeError, ValueError, subprocess.SubprocessError, KeyboardInterrupt) as error:
            result["completed"] = False
            result["error"] = type(error).__name__
            if isinstance(error, (RuntimeError, ValueError)):
                print(str(error))
        finally:
            result["ended_at"] = utc_now().isoformat()
            write_report(output, result)
    return 0 if result["completed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
