"""Home Assistant gets the temperature of the battery, and again when it changes half a degree.

Usage: battery.py APP.apk
"""
import os
import sys
import tempfile
import time

from device import install, scenario, serve, sh, steady, wait


def heat(celsius):
    sh(f"dumpsys battery set temp {round(celsius * 10)}")


def told(celsius):
    wait(lambda: abs(HA.sensors.get("battery_temperature", 0) - celsius) < 0.01, 30,
         f"it does not say {celsius}, but {HA.sensors.get('battery_temperature')}")
    print("told:", HA.sensors["battery_temperature"])


def hot():
    heat(31)
    told(31)
    heat(43.7)
    told(43.7)
    assert "temperature" not in HA.sensors, "that name is for the one of the room"


def small_changes_wait():
    heat(43.5)
    time.sleep(8)
    told(43.7)
    heat(43.2)
    told(43.2)


serve(tempfile.mkdtemp())
install(os.path.abspath(sys.argv[1]))
HA = steady()
GOOD = all([scenario("a hot battery", hot), scenario("small changes wait", small_changes_wait)])
sh("dumpsys battery reset")
sys.exit(0 if GOOD else 1)
