"""What the tests on a real Android share: installing the app as it is on the Pixel, and playing Home Assistant.

An emulator is running. The app reaches what is served here at http://10.0.2.2:8099.
"""
import functools
import http.server
import json
import os
import re
import socket
import subprocess
import threading
import time

APP = "com.msp1974.vacompanion"
PORT = 10800
WEB = 8099
# Of the log of the device, what is shown when a case fails
INTERESTING = re.compile(r"App update|TV sound|PackageInstaller|Music player|Speaker:|Voice |[Pp]ipeline|Background activity|AndroidRuntime: FATAL|FATAL")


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
        self.lock = threading.Lock()
        self.heard = []             # the kinds of message that the app has sent
        self.sensors = {}           # the last value of each one
        self.closed = False
        self.send("describe")
        self.read_until("info")
        self.send("run-satellite")
        self.event("settings", settings={"integration_version": "0.14.2", "min_required_apk_version": "0.14.2", "ha_port": WEB})
        threading.Thread(target=self.keep_alive, daemon=True).start()

    def send(self, kind, data=None, payload=b""):
        body = json.dumps(data or {}).encode()
        header = {"type": kind, "version": "1.0.0", "data_length": len(body), "payload_length": len(payload)}
        with self.lock:             # the answers to its pings leave from another thread
            self.socket.sendall(json.dumps(header).encode() + b"\n" + body + payload)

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
        self.heard.append(header["type"])
        if data.get("event_type") == "status":
            self.sensors.update((data.get("data") or {}).get("sensors") or {})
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
            self.closed = True


def connect():
    def attempt():
        try:
            return HomeAssistant()
        except (OSError, ValueError):
            return None
    return wait(attempt, 120, "the app does not answer")


def steady():
    """Connected, and with the satellite running. As Home Assistant does, it connects again if the app hangs up."""
    for _ in range(3):
        ha = connect()
        time.sleep(8)
        if not ha.closed:
            return ha
        pid = sh(f"pidof {APP}", check=False).strip()
        print("the app hung up; its process is", pid or "gone")
        print("\n".join(x[:300] for x in log().splitlines() if APP in x or (pid and f"({pid.rjust(5)})" in x))[-6000:])
    raise AssertionError("the app hangs up again and again")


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


def log():
    return adb("logcat", "-d", "-v", "time")


def scenario(name, function):
    print(f"\n=== {name}", flush=True)
    adb("logcat", "-G", "8M", check=False)
    adb("logcat", "-c", check=False)
    try:
        function()
        print("OK", flush=True)
        return True
    except Exception as error:  # noqa: BLE001 - the others are still worth knowing
        print("FAILED:", type(error).__name__, error)
        print("\n".join(x for x in log().splitlines() if INTERESTING.search(x))[-6000:])
        sh("screencap -p /sdcard/s.png", check=False)
        adb("pull", "/sdcard/s.png", f"screenshots/{re.sub('[^a-z]+', '-', name.lower())}.png", check=False)
        return False


def serve(folder):
    """Hands out the files of that folder, and leaves the device ready for the tests."""
    class Quiet(http.server.SimpleHTTPRequestHandler):
        def log_message(self, *args):
            print("served:", self.path, flush=True)

    os.makedirs("screenshots", exist_ok=True)
    server = http.server.ThreadingHTTPServer(("0.0.0.0", WEB), functools.partial(Quiet, directory=folder))
    threading.Thread(target=server.serve_forever, daemon=True).start()
    adb("root")
    time.sleep(5)
    adb("wait-for-device")
