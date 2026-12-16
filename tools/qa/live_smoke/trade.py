import asyncio
import struct
import sys
from contextlib import AsyncExitStack
from l2bot.config.loader import load_config
from l2bot.ai.enter import connect_and_enter

async def run():
    async with asyncio.timeout(90), AsyncExitStack() as stack:
        clients = []
        for config in sys.argv[1:3]:
            cl = await connect_and_enter(load_config(config))
            clients.append(cl)
            stack.push_async_callback(cl.close)
        if sys.argv[3] == 'create':
            return
        a, b = clients
        qa, qb = asyncio.Queue(), asyncio.Queue()
        for c, q in zip(clients, (qa, qb)):
            c.add_listener(lambda op, data, q=q: q.put_nowait((op, data)))
        async def event(q, opcode):
            async with asyncio.timeout(8):
                while True:
                    o, d = await q.get()
                    if o == opcode:
                        return d
        async def send(cl, opcode, *args):
            await cl._send(struct.pack('<B'+'I'*len(args), opcode, *args))
        await asyncio.sleep(.8)
        async def start_trade():
            await asyncio.sleep(1.2)
            await send(a, 0x15, b.world.me.object_id)
            await event(qb, 0x5e)
            await send(b, 0x44, 1)
            await asyncio.gather(event(qa, 0x1e), event(qb, 0x1e))
        async def offer(cl, q, iid, qty):
            assert await cl.refresh_inventory()
            item = next(i for i in cl.world.inventory.values() if i.item_id == iid)
            await send(cl,0x16,0,item.object_id,qty)
            await event(q,0x20)
        async def outcome(expected):
            responses = await asyncio.gather(event(qa,0x22),event(qb,0x22))
            assert all(struct.unpack_from('<I', packet, 1)[0] == expected for packet in responses)
        await start_trade()
        await offer(a,qa,1864,2)
        await asyncio.sleep(1.2)
        await send(a,0x17,0)
        await outcome(0)
        for cl, expected in ((a,{57:1000,1864:5}),(b,{57:1000})):
            assert await cl.refresh_inventory()
            got = {i.item_id:i.count for i in cl.world.inventory.values() if i.item_id in (57,1864)}
            assert got == expected, got
        print("TradeDone(0) for both after ordinary cancel; both inventories unchanged.",flush=True)
        await start_trade()
        await offer(a,qa,1864,2)
        await offer(b,qb,57,100)
        await asyncio.sleep(1.2)
        await send(a,0x17,1)
        await send(b,0x17,1)
        await outcome(1)
        print("TradeDone(1) for both after ordinary exchange.",flush=True)
asyncio.run(run())
