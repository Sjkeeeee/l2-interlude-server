"""Marker for offline scenarios that need a full aCis XML datapack."""
import unittest

from l2bot.data.datapack import datapack_xml_dir

requires_acis_datapack = unittest.skipUnless(
    datapack_xml_dir() is not None,
    "Нужен полный датапак aCis (npcs, spawnlist, items, skills); задайте L2_DATAPACK.",
)
