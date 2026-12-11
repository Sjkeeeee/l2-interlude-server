"""Differences in the documented local Interlude QA exchange."""
from dataclasses import dataclass
from ipaddress import ip_address

from l2bot.protocol import opcodes as op
from l2bot.protocol.buffer import PacketWriter


def require_loopback(host: str) -> str:
    if host.lower() == "localhost":
        return "127.0.0.1"
    try:
        addr = ip_address(host)
    except ValueError:
        raise ValueError("l2bot предназначен только для loopback QA") from None
    if not addr.is_loopback:
        raise ValueError("l2bot предназначен только для loopback QA")
    return str(addr)


@dataclass(frozen=True)
class Profile:
    name: str
    auth_session_id: bool = False
    server_list_marker: int | None = None
    enter_world_padding: int = 0
    character_template_request: bool = False
    selection_before_create_ok: bool = False

    def auth_login(self, encrypted_block: bytes, session_id: int) -> bytes:
        if len(encrypted_block) != 128:
            raise ValueError("Expected the standard 128-byte Interlude credentials block")
        packet = PacketWriter().c(op.C_REQUEST_AUTH_LOGIN).b(encrypted_block)
        if self.auth_session_id:
            packet.d(session_id)
        return packet.to_bytes()

    def server_list(self, first_key: int, second_key: int) -> bytes:
        packet = PacketWriter().c(op.C_REQUEST_SERVER_LIST).d(first_key).d(second_key)
        if self.server_list_marker is not None:
            packet.c(self.server_list_marker)
        return packet.to_bytes()

    def enter_world(self) -> bytes:
        return PacketWriter().c(op.C_ENTER_WORLD).b(bytes(self.enter_world_padding)).to_bytes()

    def quest_script(self, quest_id: int, default: str) -> str:
        if self.name == "mobius" and quest_id == 409:
            return "Q00409_PathOfTheElvenOracle"
        return default


# Mobius flags follow the bundled, normal-client QA reference tools/testclient/L2TestClient.java.
_PROFILES = {
    "acis": Profile("acis"),
    "mobius": Profile("mobius", True, 4, 104, True, True),
}


def get_profile(name: str) -> Profile:
    try:
        return _PROFILES[name]
    except KeyError:
        raise ValueError("server должен быть acis или mobius") from None
