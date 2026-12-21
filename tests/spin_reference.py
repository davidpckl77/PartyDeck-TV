"""Target the local emulator only. No mDNS, discovery, hardware or real media."""
import argparse
import asyncio
import logging
import time

from importlib.metadata import version
from aiohttp import web
from aiosendspin.noise.keys import Identity
from aiosendspin.noise.trust_store import InMemoryServerPairingStore
from aiosendspin.audio.format import AudioFormat
from aiosendspin.server.server import SendspinServer


async def run(seconds=7, timeout=150):
    if version("aiosendspin") != "14.0.0":
        raise RuntimeError("Unexpected server version")
    server = SendspinServer(asyncio.get_running_loop(), Identity.generate(), "PartyDeck Reference",
                             pairing_store=InMemoryServerPairingStore(),
                             allow_unencrypted=True, allow_noncompliant_clients=True)
    # Register just the inbound endpoint. SendspinServer.start_server also starts Zeroconf.
    app = web.Application()
    app.router.add_get(server.API_PATH, server.on_client_connect)
    runner = web.AppRunner(app, access_log=None, shutdown_timeout=1)
    try:
        await runner.setup()
        site = web.TCPSite(runner, "127.0.0.1", 0)
        await site.start()
        print(f"PORT={runner.addresses[0][1]}", flush=True)
        async with asyncio.timeout(timeout):
            while not any(c.available and c.role("player@v1") for c in server.connected_clients):
                await asyncio.sleep(.03)
        client, = server.connected_clients
        player = client.role("player@v1")
        print("READY", client.active_role_ids, "volume", player.get_player_volume(),
              "muted", player.get_player_muted(), flush=True)
        await asyncio.sleep(.7)
        stream = client.group.start_stream()
        fmt = AudioFormat(sample_rate=48000, channels=2, bit_depth=16)
        block = bytes(4800 * 4)
        print(f"START silence {seconds}s", flush=True)
        started = time.perf_counter()
        for i in range(seconds * 10):
            if not client.is_connected or not client.available:
                raise RuntimeError("Player disconnected")
            stream.prepare_audio(block, fmt)
            ts = await stream.commit_audio()
            if i == 0:
                print("FIRST lead_us", ts - stream.now_us(), flush=True)
            await asyncio.sleep(max(0, started + .1 * (i + 1) - time.perf_counter()))
        await stream.flush_audio()
        await asyncio.sleep(.5)
        await client.group.stop()
        print("STOP", seconds * 48000, "silent frames committed", flush=True)
        await asyncio.sleep(3)
        if not client.is_connected:
            raise RuntimeError("Player disconnected after stop")
        print("PASS", flush=True)
    finally:
        await server.close()
        await runner.cleanup()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--seconds", type=int, choices=(5, 6, 7, 8), default=7)
    parser.add_argument("--timeout", type=int, default=150)
    args = parser.parse_args()
    logging.basicConfig(level=logging.ERROR)
    asyncio.run(run(args.seconds, args.timeout))
