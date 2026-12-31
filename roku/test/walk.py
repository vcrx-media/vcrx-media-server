#!/usr/bin/env python3
"""Runs the built app in brs-node's simulated Roku and presses keys, against a real server.

  python3 roku/test/walk.py OUT_DIR STEP...

A step is a key (up down left right ok back play options fwd rev), type:WORDS, wait:SECONDS,
or shot:NAME, which saves OUT_DIR/NAME.png. Start scripts/dev-server.sh first. The simulator
plays no film, so test/fake/FakeVideo stands in for the player and prints what it was asked;
FAKE_LENGTH is its film's length in seconds. A pass here says nothing about playback on a Roku.
"""
import fcntl, os, pty, re, select, struct, sys, termios, time, zipfile

KEYS = {"up": "\x1b[A", "down": "\x1b[B", "right": "\x1b[C", "left": "\x1b[D", "ok": "\r", "back": "\x1b",
        "play": "\x1b[F", "options": "\x1b[2~", "fwd": "\x1b[6~", "rev": "\x1b[5~"}
here = os.path.dirname(os.path.abspath(__file__))
out = os.path.abspath(sys.argv[1])
os.makedirs(out, exist_ok=True)
shot = os.path.join(out, "_shot.png")
log = open(os.path.join(out, "log.txt"), "wb")

fake = os.path.join(here, "fake")
app = os.path.join(out, "app.zip")
with zipfile.ZipFile(os.path.join(here, "..", "build", "vcrx-roku.zip")) as built, zipfile.ZipFile(app, "w") as z:
    for name in built.namelist():
        data = built.read(name)
        if name == "components/screens/PlayerScreen.xml":
            assert b"<Video " in data
            data = data.replace(b"<Video ", b"<FakeVideo ")
        z.writestr(name, data)
    for name in os.listdir(fake):
        with open(os.path.join(fake, name)) as f:
            z.writestr("components/" + name, f.read().replace("m.length = 3600", "m.length = " + os.environ.get("FAKE_LENGTH", "3600")))

pid, fd = pty.fork()
if pid == 0:
    os.chdir(os.path.join(here, ".."))
    os.execvp("node", ["node", "node_modules/brs-node/bin/brs.cli.js", "--snapshot", shot, "--log-level", "warning", app])
fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack("HHHH", 50, 200, 0, 0))


def stopped():
    log.close()
    sys.exit("walk: the app stopped\n" + open(os.path.join(out, "log.txt"), errors="replace").read()[-3000:])


def press(keys):
    try:
        os.write(fd, keys)
    except OSError:
        stopped()


def pump(seconds):
    end = time.time() + seconds
    while time.time() < end:
        if select.select([fd], [], [], 0.05)[0]:
            try:
                log.write(os.read(fd, 65536))
            except OSError:
                return


pump(3)
for step in sys.argv[2:]:
    kind, _, value = step.partition(":")
    if kind == "wait":
        pump(float(value))
    elif kind == "type":
        for c in value:
            press(c.encode())
            pump(0.2)
    elif kind == "shot":
        press(b"\x13")
        pump(1)
        made = sorted((os.path.join(out, f) for f in os.listdir(out) if f.startswith("_shot")), key=os.path.getmtime)
        if made:
            os.replace(made[-1], os.path.join(out, value + ".png"))
        else:
            sys.exit(f"walk: no picture for {value}")
    else:
        press(KEYS[kind].encode())
        pump(0.7)
try:
    os.write(fd, b"\x04")
    pump(1)
    os.kill(pid, 9)
except OSError:
    pass
log.close()
text = re.sub(r"\x1b\[[0-9;]*m", "", open(os.path.join(out, "log.txt"), errors="replace").read())
print(text[-5000:])
# The simulator goes on after a fault in a page, and its exit code does not tell.
if re.search(r"error", text, re.I):
    sys.exit("walk: the app printed an error")
