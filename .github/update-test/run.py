"""Updates the app over Wi-Fi on a real Android, the way Home Assistant asks for it.

Usage: run.py OLD.apk NEW.apk OTHER_KEY.apk     (an emulator is running; OTHER_KEY is NEW signed with another key)
Plays Home Assistant: connects to the app, sends it the order and serves the APK.
"""
import functools
import hashlib
import http.server
import json
import os
import re
import socket
import subprocess
import sys
import threading
import time

APP = "com.msp1974.vacompanion"
PORT = 10800
WEB = 8099


def adb(*args, check=True):
    r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=300)
    if check and r.returncode:
        raise RuntimeError(f"adb {' '.join(args)}: {r.stdout} {r.stderr}")
    return r.stdout


def sh(command, check=True):
    return adb("shell", command, check=check)


def wait(what, seconds, why):
    end = time.time() + seconds
    while time.time() < end:
        found = what()
        if found:
            return found
        time.sleep(2)
    raise AssertionError(why)


def build():
    found = re.search(r"versionCode=(\d+)", sh(f"dumpsys package {APP}", check=False))
    return int(found.group(1)) if found else 0


def in_front():
    return APP in "".join(x for x in sh("dumpsys activity activities").splitlines() if "ResumedActivity" in x)


class HomeAssistant:
    """The few messages of the Wyoming protocol that this needs."""

    def __init__(self):
        adb("forward", f"tcp:{PORT}", f"tcp:{PORT}")
        self.socket = socket.create_connection(("127.0.0.1", PORT), timeout=20)
        self.file = self.socket.makefile("rb")
        self.version = None
        self.send("describe")
        self.read_until("info")
        self.send("run-satellite")
        self.event("settings", settings={"integration_version": "0.14.2", "min_required_apk_version": "0.14.2", "ha_port": WEB})
        threading.Thread(target=self.keep_alive, daemon=True).start()

    def send(self, kind, data=None):
        body = json.dumps(data or {}).encode()
        self.socket.sendall(json.dumps({"type": kind, "version": "1.0.0", "data_length": len(body)}).encode() + b"\n" + body)

    def event(self, kind, **data):
        self.send("custom-event", {"event_type": kind, **data})

    def read(self):
        line = self.file.readline()
        if not line:
            raise ConnectionError("closed")
        header = json.loads(line)
        data = json.loads(self.file.read(header.get("data_length") or 0) or b"{}")
        self.file.read(header.get("payload_length") or 0)
        found = re.search(r"\d+\.\d+\.\d+\+casita\.\d+", json.dumps(data))
        self.version = found.group(0) if found else self.version
        return header["type"]

    def read_until(self, kind):
        while self.read() != kind:
            pass

    def keep_alive(self):
        try:
            while True:
                if self.read() == "ping":
                    self.send("pong", {"text": ""})
        except (OSError, ValueError):
            pass


def connect():
    def attempt():
        try:
            return HomeAssistant()
        except (OSError, ValueError):
            return None
    return wait(attempt, 120, "the app does not answer")


def install(apk, overlay=False, home=False, unknown=True):
    """The app as it is on the Pixel: a fixed screen, set up long ago, with its permissions."""
    sh(f"am force-stop {APP}", check=False)
    adb("install", "-r", "-d", apk)     # as a device admin it cannot be uninstalled
    time.sleep(5)
    sh(f"am force-stop {APP}")          # installing it opens it too: it must start with the settings below
    prefs = f"/data/data/{APP}/shared_prefs"
    owner = sh(f"stat -c %U /data/data/{APP}").strip()
    xml = ('<?xml version="1.0" encoding="utf-8"?><map><boolean name="onboarded" value="true" />'
           '<boolean name="fixed_screen" value="true" /><string name="uuid">test_screen</string></map>')
    with open("/tmp/prefs.xml", "w", encoding="utf-8") as f:
        f.write(xml)
    adb("push", "/tmp/prefs.xml", "/data/local/tmp/prefs.xml")
    sh(f"rm -rf {prefs} && mkdir -p {prefs} && cp /data/local/tmp/prefs.xml {prefs}/{APP}_preferences.xml && chown -R {owner}:{owner} {prefs} "
       f"&& chmod 771 {prefs} && chmod 660 {prefs}/*.xml && restorecon -R {prefs}")
    for name in ("RECORD_AUDIO", "CAMERA", "POST_NOTIFICATIONS", "ACCESS_FINE_LOCATION", "BLUETOOTH_CONNECT", "BLUETOOTH_SCAN"):
        sh(f"pm grant {APP} android.permission.{name}", check=False)
    sh(f"appops set {APP} WRITE_SETTINGS allow")
    sh(f"cmd notification allow_dnd {APP}")
    sh(f"dpm set-active-admin {APP}/.VACADeviceAdminReceiver", check=False)
    sh(f"appops set {APP} SYSTEM_ALERT_WINDOW {'allow' if overlay else 'default'}")
    sh(f"appops set {APP} REQUEST_INSTALL_PACKAGES {'allow' if unknown else 'default'}")
    sh("input keyevent KEYCODE_HOME")   # whatever the one before left on the screen
    sh("input keyevent KEYCODE_WAKEUP")
    sh("wm dismiss-keyguard", check=False)
    sh(f"am start -n {APP}/.MainActivity")
    wait(in_front, 60, "the app does not open")
    time.sleep(5)                   # the app turns its home screen on when it starts
    launcher = f"{APP}/.HomeScreen" if home else "com.google.android.apps.nexuslauncher/.NexusLauncherActivity"
    print("home:", home, sh(f"cmd package set-home-activity {launcher}").strip())
    sh(f"am start -n {APP}/.MainActivity")


def order(ha, apk, sha=None):
    with open(apk, "rb") as f:
        sha = sha or hashlib.sha256(f.read()).hexdigest()
    def ask():
        ha.event("action", action="toast-message", payload={"message": f"vaca-update:{NEW}|{sha}|http://10.0.2.2:{WEB}/{os.path.basename(apk)}"})
        time.sleep(5)
        return "App update: downloading" in log()
    wait(ask, 60, "it does not listen to the order")


def log():
    return adb("logcat", "-d", "-v", "time")


def scenario(name, function):
    print(f"\n=== {name}", flush=True)
    adb("logcat", "-c", check=False)
    try:
        function()
        print("OK", flush=True)
        return True
    except Exception as error:  # noqa: BLE001 - the others are still worth knowing
        print("FAILED:", type(error).__name__, error)
        print("\n".join(x for x in log().splitlines()
                        if re.search(r"App update|PackageInstaller|BackgroundLaunch|Background activity|AndroidRuntime|FATAL|ReceiverRestr", x))[-6000:])
        sh("screencap -p /sdcard/s.png", check=False)
        adb("pull", "/sdcard/s.png", f"screenshots/{re.sub('[^a-z]+', '-', name.lower())}.png", check=False)
        return False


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


OLD_APK, NEW_APK, OTHER_APK = map(os.path.abspath, sys.argv[1:4])
OLD, NEW = (int(re.search(r"(\d+)\.apk$", x).group(1)) for x in (OLD_APK, NEW_APK))


class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *args):
        print("served:", self.path, flush=True)


os.makedirs("screenshots", exist_ok=True)
server = http.server.ThreadingHTTPServer(("0.0.0.0", WEB), functools.partial(Quiet, directory=os.path.dirname(NEW_APK)))
threading.Thread(target=server.serve_forever, daemon=True).start()
adb("root")
time.sleep(5)
adb("wait-for-device")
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
