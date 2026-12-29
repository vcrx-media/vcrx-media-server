#!/usr/bin/env python3
"""ffmpeg for the trial's server. Before a converted stream it waits as long as
the file TRIAL_SLOW says, as a server does that needs long for the first piece."""
import os
import sys
import time

if "-hls_time" in sys.argv:
    with open(os.environ["TRIAL_SLOW"]) as f:
        time.sleep(float(f.read()))
os.execvp("ffmpeg", ["ffmpeg", *sys.argv[1:]])
