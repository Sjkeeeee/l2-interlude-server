"""Normal merchant catalog packet regression, with no network or test credentials."""
import struct
import unittest

from l2bot.protocol.buffer import PacketReader
from l2bot.protocol.game import GameClient
from l2bot.protocol.login import LoginSession


def client_for(profile):
    return GameClient(LoginSession("", 0, 0, 0, 0, "127.0.0.1", 7777, 1, profile))


def entry(object_or_item, item, price):
    return struct.pack("<HIIIHHIHHHI", 0, object_or_item, item, 0, 0, 0, 0, 0, 0, 0, price)


class BuyListProfileTests(unittest.TestCase):
    def test_normal_merchants_decode_item_id_and_price_in_both_profiles(self):
        for profile in ("mobius", "acis"):
            with self.subTest(profile=profile):
                client = client_for(profile)
                rows = [(1835, 8), (736, 460)]
                raw = struct.pack("<IIH", 1000, 3000400, 2)
                raw += b"".join(entry(0 if profile == "mobius" else i, i, p) for i, p in rows)
                client._on_buy_list(PacketReader(raw))
                result = client.world.last_buylist
                self.assertEqual((result.money, result.list_id), (1000, 3000400))
                self.assertEqual([(i.item_id, i.price) for i in result.items], rows)
                self.assertTrue(client._buy_event.is_set())

    def test_mobius_can_skip_out_of_stock_rows(self):
        client = client_for("mobius")
        raw = struct.pack("<IIH", 1000, 3000400, 2) + entry(0, 1835, 8)
        client._on_buy_list(PacketReader(raw))
        self.assertEqual([i.item_id for i in client.world.last_buylist.items], [1835])

    def test_mobius_does_not_publish_an_incomplete_catalog(self):
        for raw in (bytes(8), struct.pack("<IIH", 1000, 3000400, 1) + entry(0, 1835, 8)[:-1]):
            with self.subTest(size=len(raw)):
                client = client_for("mobius")
                client._on_buy_list(PacketReader(raw))
                self.assertIsNone(client.world.last_buylist)
                self.assertFalse(client._buy_event.is_set())
