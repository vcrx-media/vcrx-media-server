#!/usr/bin/env python3
"""The trial's server, and a gate in front of it that can close.

Runs scripts/dev-server.sh with the trial's films, and passes everything the
app asks for through a port of its own, so that a test can take the network
away or restart the server in mid film. Tests ask it over HTTP:

    POST /cut?seconds=10   nothing gets through, and no connection is closed,
                           as when a phone loses its Wi-Fi
    POST /restart          stops the server and starts it again; answers once
                           it is up
    POST /slow?seconds=8   ffmpeg starts each converted stream this much later,
                           as on a slow server; 0 ends it
    GET  /ready            200 once the films are there

Usage: gate.py WORK_DIR   (ports: server 3802, gate 3803, tests ask 3804)
Listens on this machine only.
"""
import asyncio
import os
import signal
import sys
import time
import urllib.request
from urllib.parse import parse_qs, urlsplit

HERE = os.path.dirname(os.path.abspath(__file__))
SERVER, GATE, ASK = 3802, 3803, 3804
# The films run at about 6 Mbit/s. A faster gate would let the player fetch so
# much ahead that it would never notice a gap.
BYTES_PER_SECOND = 2_000_000


class Gate:
    def __init__(self, work):
        self.work = work
        self.log = open(os.path.join(work, "server.log"), "ab")
        self.process = None
        self.ready = False
        self.open = asyncio.Event()
        self.open.set()
        self.budget_at = 0.0
        self.slow(0)

    def slow(self, seconds):
        with open(os.path.join(self.work, "slow"), "w") as f:
            f.write(str(seconds))

    async def start_server(self):
        begin = os.path.getsize(self.log.name)
        env = dict(os.environ, VCRX_PORT=str(SERVER), VCRX_DEV_DIR=os.path.join(self.work, "dev"),
                   VCRX_FFMPEG=os.path.join(HERE, "slow-ffmpeg.py"), TRIAL_SLOW=os.path.join(self.work, "slow"))
        self.process = await asyncio.create_subprocess_exec(
            os.path.join(HERE, "../../scripts/dev-server.sh"), stdout=self.log, stderr=self.log, env=env)
        while True:
            with open(self.log.name, "rb") as f:
                f.seek(begin)
                if sum(line.startswith(b"scan ") for line in f) >= 4:  # one line for each library
                    return
            if self.process.returncode is not None:
                sys.exit("gate: the dev server ended; see server.log")
            await asyncio.sleep(0.3)

    async def stop_server(self):
        self.process.send_signal(signal.SIGTERM)
        await self.process.wait()
        while self.answers():
            await asyncio.sleep(0.1)

    @staticmethod
    def answers():
        try:
            urllib.request.urlopen(f"http://127.0.0.1:{SERVER}/healthz", timeout=1).close()
            return True
        except OSError:
            return False

    async def prepare(self):
        await self.start_server()
        films = await asyncio.create_subprocess_exec(os.path.join(HERE, "films.sh"), os.path.join(self.work, "dev", "media"))
        if await films.wait() != 0:
            sys.exit("gate: films.sh failed")
        await self.restart()  # the server scans as it starts, and finds them
        self.ready = True
        print("gate: ready", flush=True)

    async def restart(self):
        await self.stop_server()
        await self.start_server()

    async def cut(self, seconds):
        self.open.clear()
        await asyncio.sleep(seconds)
        self.open.set()

    async def pay(self, size):
        """Waits until `size` more bytes fit in BYTES_PER_SECOND, over all connections."""
        now = time.monotonic()
        self.budget_at = max(self.budget_at, now) + size / BYTES_PER_SECOND
        await asyncio.sleep(self.budget_at - now)

    async def pipe(self, reader, writer, paid):
        try:
            while data := await reader.read(32768):
                await self.open.wait()
                if paid:
                    await self.pay(len(data))
                writer.write(data)
                await writer.drain()
        except OSError:
            pass
        finally:
            writer.close()

    async def passage(self, reader, writer):
        await self.open.wait()
        try:
            up_reader, up_writer = await asyncio.open_connection("127.0.0.1", SERVER)
        except OSError:
            writer.close()
            return
        await asyncio.gather(self.pipe(reader, up_writer, False), self.pipe(up_reader, writer, True))

    async def asked(self, reader, writer):
        method, target, _ = (await reader.readline()).decode().split(" ", 2)
        while (await reader.readline()).strip():
            pass
        url, status = urlsplit(target), "200 OK"
        match (method, url.path):
            case ("GET", "/ready"):
                status = "200 OK" if self.ready else "503 Not Ready"
            case ("POST", "/cut"):
                self.gap = asyncio.create_task(self.cut(float(parse_qs(url.query)["seconds"][0])))
            case ("POST", "/slow"):
                self.slow(float(parse_qs(url.query)["seconds"][0]))
            case ("POST", "/restart"):
                await self.restart()
            case _:
                status = "404 Not Found"
        print(f"gate: {time.strftime('%H:%M:%S')} {method} {target} {status}", flush=True)
        writer.write(f"HTTP/1.1 {status}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".encode())
        await writer.drain()
        writer.close()


async def main():
    work = os.path.abspath(sys.argv[1])
    os.makedirs(work, exist_ok=True)
    gate = Gate(work)
    stop = asyncio.Event()
    for sig in (signal.SIGINT, signal.SIGTERM):
        asyncio.get_running_loop().add_signal_handler(sig, stop.set)
    await asyncio.start_server(gate.passage, "127.0.0.1", GATE)
    await asyncio.start_server(gate.asked, "127.0.0.1", ASK)
    preparing = asyncio.create_task(gate.prepare())
    preparing.add_done_callback(lambda task: task.cancelled() or (task.exception() and stop.set()))
    await stop.wait()
    if gate.process and gate.process.returncode is None:
        await gate.stop_server()
    if preparing.done():
        preparing.result()


asyncio.run(main())
