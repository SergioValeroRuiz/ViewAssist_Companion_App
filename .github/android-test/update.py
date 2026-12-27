"""Updates the app over Wi-Fi the way Home Assistant asks for it.

Usage: update.py OLD.apk NEW.apk OTHER_KEY.apk     (OTHER_KEY is NEW signed with another key)
"""
import hashlib
import os
import re
import sys
import time

from device import WEB, build, connect, in_front, install, log, scenario, serve, sh, wait

OLD_APK, NEW_APK, OTHER_APK = map(os.path.abspath, sys.argv[1:4])
OLD, NEW = (int(re.search(r"(\d+)\.apk$", x).group(1)) for x in (OLD_APK, NEW_APK))


def order(ha, apk, sha=None):
    time.sleep(20)      # Android asks for permission again if the last update by itself was less than 30 seconds ago
    with open(apk, "rb") as f:
        sha = sha or hashlib.sha256(f.read()).hexdigest()
    def ask():
        ha.event("action", action="toast-message", payload={"message": f"vaca-update:{NEW}|{sha}|http://10.0.2.2:{WEB}/{os.path.basename(apk)}"})
        time.sleep(5)
        return "App update: downloading" in log()
    wait(ask, 60, "it does not listen to the order")


def updates_alone(**how):
    install(OLD_APK, **how)
    ha = connect()
    assert ha.version and ha.version.endswith(f".{OLD}"), ha.version
    time.sleep(8)                   # until the satellite is running
    order(ha, NEW_APK)
    started = time.time()
    wait(lambda: build() == NEW, 240, f"still on {build()}")
    print(f"installed by itself in {time.time() - started:.0f} s")


def comes_back(**how):
    updates_alone(**how)
    wait(in_front, 60, "it did not open again")
    again = connect()
    assert again.version.endswith(f".{NEW}"), again.version
    print("open again and connected as", again.version)


def leaves_a_notification(**how):
    updates_alone(**how)
    time.sleep(15)
    print("in front without the permission:", in_front())
    assert in_front() or "App actualizada" in sh("dumpsys notification --noredact"), "neither open nor notified"


def screen_off():
    install(OLD_APK, overlay=True)
    ha = connect()
    time.sleep(8)
    sh("input keyevent KEYCODE_SLEEP")
    time.sleep(3)
    order(ha, NEW_APK)
    wait(lambda: build() == NEW, 240, f"still on {build()}")
    again = connect()
    assert again.version.endswith(f".{NEW}"), again.version


def asks():
    install(OLD_APK, overlay=True, unknown=False)
    ha = connect()
    time.sleep(8)
    order(ha, NEW_APK)
    wait(lambda: "PackageInstallerActivity" in "".join(x for x in sh("dumpsys activity activities").splitlines() if "ResumedActivity" in x),
         120, "Android does not ask")
    assert build() == OLD


def refuses(apk, sha=None):
    install(OLD_APK, overlay=True)
    ha = connect()
    time.sleep(8)
    order(ha, apk, sha)
    said = wait(lambda: re.search(r"App update (failed|refused).*", log()), 240, "it said nothing")
    print(said.group(0)[:200])
    assert build() == OLD and in_front(), "it changed something"


serve(os.path.dirname(NEW_APK))
results = [
    scenario("updates and comes back with the permission", lambda: comes_back(overlay=True)),
    scenario("without it, it leaves a notification", leaves_a_notification),
    scenario("without it, as the home screen", lambda: leaves_a_notification(home=True)),
    scenario("with the screen off", screen_off),
    scenario("without the permission to install, Android asks", asks),
    scenario("a damaged download changes nothing", lambda: refuses(NEW_APK, "0" * 64)),
    scenario("an app signed by somebody else changes nothing", lambda: refuses(OTHER_APK)),
]
sys.exit(0 if all(results) else 1)
