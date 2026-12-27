"""Android lets the app ask for a connection to a Bluetooth speaker. The emulator has none, so it must say
that it is not paired: that is as far as it can get, but it goes through the function that is not public.

Usage: speaker.py APP.apk
"""
import os
import re
import sys
import tempfile
import time

from device import connect, in_front, install, log, scenario, serve, sh, wait


def order(address):
    HA.event("action", action="toast-message", payload={"message": f"vaca-speaker:{address}"})


def said(text, seconds=40):
    return wait(lambda: re.search(rf"Speaker: .*{text}.*", log()), seconds, f"it does not say «{text}»").group(0)


def not_paired():
    order("EC:81:93:00:00:01")
    print(said("Android refuses"))
    print(said("not paired"))
    assert in_front()


def malformed():
    order("../../x")
    print(said("malformed"))


def bluetooth_off():
    sh("cmd bluetooth_manager disable")
    time.sleep(8)
    order("EC:81:93:00:00:01")
    print(said("Bluetooth is off"))
    sh("cmd bluetooth_manager enable")


serve(tempfile.mkdtemp())
install(os.path.abspath(sys.argv[1]))
sh("cmd bluetooth_manager enable", check=False)
HA = connect()
time.sleep(8)                       # until the satellite is running
sys.exit(0 if all([
    scenario("a speaker that is not paired", not_paired),
    scenario("a malformed order", malformed),
    scenario("with bluetooth off", bluetooth_off),
]) else 1)
