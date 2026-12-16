import asyncio
import re
import sys
from l2bot.config.loader import load_config
from l2bot.ai.enter import connect_and_enter
from l2bot.ai.approach import open_npc_html
from l2bot.protocol.buffer import PacketReader, PacketWriter


async def run():
    config, mode = sys.argv[1:3]
    cl = await connect_and_enter(load_config(config))
    try:
        async with asyncio.timeout(45):
            await asyncio.sleep(1)
            npc = next(n for n in cl.world.npcs.values() if n.npc_id % 1000000 == 30054)
            html = await open_npc_html(cl, npc.object_id)
            cmd = re.search(rf"bypass\s+(npc_{npc.object_id}_Chat 1)\b", html or "")
            assert cmd, "Missing normal freight NPC menu"
            await asyncio.sleep(1.3)
            cl.clear_html()
            await cl.bypass(cmd[1])
            html = await cl.wait_html()
            action = "deposit" if mode == "send" else "withdraw"
            cmd = re.search(rf"bypass\s+(?:-h\s+)?(npc_{npc.object_id}_package_{action})\b", html)
            assert cmd, "Missing normal freight action"
            queue = asyncio.Queue()
            cl.add_listener(lambda op, data: queue.put_nowait((op, data)) if op in (0xC2, 0xC3) else None)
            cl.clear_warehouse_list()

            async def recv(opcode):
                async with asyncio.timeout(8):
                    while True:
                        op, data = await queue.get()
                        if op == opcode:
                            return PacketReader(data, 1)

            async def send(op, *fields):
                w = PacketWriter().c(op)
                for value in fields:
                    w.d(value)
                await cl._send(w.to_bytes())

            assert await cl.refresh_inventory()
            await asyncio.sleep(1.3)
            await cl.bypass(cmd[1])
            if mode == "send":
                assert (cl.world.adena, cl.world.item_count(1864)) == (2000, 5)
                recipients = await recv(0xC2)
                options = {}
                for _ in range(recipients.d()):
                    oid, name = recipients.d(), recipients.s()
                    options[name.casefold()] = oid
                target = options["wxpartybravo"]
                await send(0x9E, target)
                inventory = await recv(0xC3)
                assert inventory.d() == target and inventory.d() == 2000
                count = inventory.d()
                offer = None
                for _ in range(count):
                    inventory.h()
                    item_oid, iid, qty = inventory.d(), inventory.d(), inventory.d()
                    inventory.raw(18)
                    if iid == 1864 and qty >= 2:
                        offer = item_oid
                assert offer
                await send(0x9F, target, 1, offer, 2)
                expect = (1000, 3)
            else:
                listing = await cl.wait_warehouse_list()
                offer = next(i for i in listing.items if i.item_id == 1864 and i.count == 2)
                assert cl.world.item_count(1864) == 0
                await cl.warehouse_transfer(False, [(offer.object_id, 2)])
                expect = (29, 2)
            await asyncio.sleep(2)
            assert await cl.refresh_inventory()
            assert (cl.world.adena, cl.world.item_count(1864)) == expect
            print(f"Normal freight {action}: wallet {expect[0]}, Stem {expect[1]}.", flush=True)
    finally:
        await cl.close()


asyncio.run(run())
