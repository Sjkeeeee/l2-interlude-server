import unittest
from types import SimpleNamespace

from l2bot.ai.recovery import death_message
from l2bot.protocol.buffer import PacketWriter
from l2bot.protocol.game import GameClient


def damage_packet(npc_id: int, dmg: int) -> bytes:
    # SystemMessage 36 S1_GAVE_YOU_S2_DMG: npc name (type 2, id+1000000), number (type 1)
    return PacketWriter().c(0x64).d(36).d(2).d(2).d(npc_id + 1_000_000).d(1).d(dmg).to_bytes()


class DeathReportTests(unittest.TestCase):
    def test_damage_messages_name_the_killer(self):
        game = GameClient(None)
        game.world.me.hp = 50
        game._dispatch(0x64, damage_packet(20035, 40))
        game._dispatch(0x64, damage_packet(20042, 75))
        game._dispatch(0x64, damage_packet(20042, 60))
        report = game.death_report()
        self.assertEqual(report["killer"], "npc:20042")
        self.assertEqual(report["damage"], {"npc:20035": 40, "npc:20042": 135})
        self.assertEqual(report["hits"], 3)
        text = death_message(game)
        self.assertIn("убил", text)
        self.assertIn("135", text)

    def test_no_damage_info_keeps_plain_message(self):
        self.assertEqual(death_message(SimpleNamespace()), "Я погиб. Восстанавливаюсь.")



class MoveAckTests(unittest.TestCase):
    def test_action_failed_right_after_move_is_not_a_failure_live_acis(self):
        # Живой прогон раунда 3: ActionFailed каждые ~4 с при ходьбе — ответ aCis на каждый Move.
        import time as _t
        from l2bot.protocol.game import GameClient
        from l2bot.protocol.buffer import PacketWriter
        game = GameClient(None)
        game._sent_tail.append((_t.monotonic(), 0x01))
        game._dispatch(0x25, PacketWriter().c(0x25).to_bytes())
        self.assertEqual(game.world.last_action_fail, 0.0)
        self.assertGreater(game.world.last_move_ack, 0.0)
        game._sent_tail.append((_t.monotonic(), 0x04))
        game._dispatch(0x25, PacketWriter().c(0x25).to_bytes())
        self.assertGreater(game.world.last_action_fail, 0.0)


if __name__ == "__main__":
    unittest.main()
