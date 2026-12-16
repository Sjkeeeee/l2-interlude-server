import asyncio
import sys
from contextlib import AsyncExitStack
from l2bot.config.loader import load_config
from l2bot.ai.enter import connect_and_enter
from l2bot.ai.warehouse import open_personal_list

async def stock(cl, expected):
    for _ in range(10):
        assert await cl.refresh_inventory()
        if (cl.world.adena,cl.world.item_count(1864)) == expected:
            return
        await asyncio.sleep(.2)
    raise RuntimeError("Unexpected ordinary personal warehouse balance")

async def run():
    async with asyncio.timeout(90), AsyncExitStack() as stack:
        for i,cfg in enumerate(sys.argv[1:3]):
            cl = await connect_and_enter(load_config(cfg))
            stack.push_async_callback(cl.close)
            await asyncio.sleep(1)
            npc = next(n for n in cl.world.npcs.values() if n.npc_id % 1000000 == 30055)
            start = (1000,5) if i == 0 else (29,5)
            await stock(cl,start)
            listing = await open_personal_list(cl,npc,True,lambda:False)
            assert listing
            item = next(item for item in listing.items if item.item_id == 1864)
            insufficient = asyncio.Event()
            if i == 1:
                def on_packet(op, packet):
                    if op == 0x64 and int.from_bytes(packet[1:5], "little") == 279:
                        insufficient.set()
                cl.add_listener(on_packet)
            await cl.warehouse_transfer(True,[(item.object_id,2)])
            await asyncio.sleep(2)
            if i == 0:
                await stock(cl,(970,3))
                listing = await open_personal_list(cl,npc,False,lambda:False)
                item = next(item for item in listing.items if item.item_id == 1864 and item.count == 2)
                await cl.warehouse_transfer(False,[(item.object_id,2)])
                await asyncio.sleep(2)
                await stock(cl,(970,5))
                print("Private warehouse: 2 Stem deposited and retrieved; fee 30 adena.",flush=True)
            else:
                await asyncio.wait_for(insufficient.wait(), 8)
                await stock(cl,start)
                listing = await open_personal_list(cl,npc,False,lambda:False)
                assert listing is None or all(item.item_id != 1864 for item in listing.items)
                print("Private warehouse: 29 adena below 30 fee; deposit did not occur.",flush=True)
asyncio.run(run())
