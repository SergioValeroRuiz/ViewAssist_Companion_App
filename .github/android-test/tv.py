"""With the microphone open, the app asks the network for what the TV sounds, and Android lets it.

What comes back, and what is done with it, is in TvSoundTest. Usage: tv.py APP.apk
"""
import os
import re
import sys
import tempfile

from device import install, log, scenario, serve, steady, wait


def asks():
    said = wait(lambda: re.findall(r"TV sound: asking at (.*)", log()), 60, "it does not ask")
    print("asked:", said)
    assert any(re.fullmatch(r"/[\d.]+", x.strip()) for x in said), "Android does not let it out"


serve(tempfile.mkdtemp())


def start():
    install(os.path.abspath(sys.argv[1]))
    steady()
    asks()


sys.exit(0 if scenario("asks for the sound of the TV", start) else 1)
