"""The music goes down while the assistant listens and speaks, and always comes back up, however the turn ends.

Usage: music.py APP.apk
"""
import os
import re
import sys
import tempfile
import time
import wave

from device import WEB, install, log, scenario, serve, steady, wait

LOUD, RATE = 0.9, 22050


def level():
    """The last volume that the music player was given."""
    found = re.findall(r"Music player: (?:Ducking volume to|setting volume to) ([0-9.]+)", log())
    return float(found[-1]) if found else LOUD


def low():
    return level() < 0.2


def loud():
    return level() > LOUD - 0.01


class Turn:
    """One turn, from the wake word. What Home Assistant answers is up to each case."""

    def __init__(self):
        assert loud(), "the music was already down"
        self.wake()

    def wake(self):
        before = HA.heard.count("run-pipeline")
        HA.event("action", action="wake")
        wait(lambda: HA.heard.count("run-pipeline") > before, 20, "it does not start to listen")
        wait(low, 10, "the music does not go down")
        HA.send("transcribe", {"language": "es"})

    def not_understood(self):
        HA.send("error", {"text": "No text recognized", "code": "stt-no-text-recognized"})
        HA.send("pipeline-ended")

    def understood(self, answer=""):
        HA.send("transcript", {"text": "enciende la luz"})
        if answer:
            HA.send("synthesize", {"text": answer})

    def speak(self):
        HA.send("audio-start", {"rate": RATE, "width": 2, "channels": 1, "timestamp": 0})
        for _ in range(20):
            HA.send("audio-chunk", {"rate": RATE, "width": 2, "channels": 1}, bytes(RATE // 5))
            time.sleep(0.1)
        assert low(), "the music comes back while it is still speaking"
        HA.send("audio-stop", {"timestamp": 2000})

    def back(self, seconds=8):
        started = time.time()
        wait(loud, seconds, f"the music stays at {level()}")
        print(f"back up in {time.time() - started:.0f} s")
        time.sleep(2)
        assert loud(), "it went down again"


def cancelled():
    turn = Turn()
    time.sleep(1)
    HA.event("action", action="interrupt")
    turn.not_understood()
    turn.back()


def cancelled_again_and_again():
    for _ in range(3):
        cancelled()


def nobody_answers():
    Turn().back(20)


def nothing_to_say():
    turn = Turn()
    turn.understood()
    HA.send("pipeline-ended")
    turn.back()


def answer_after_the_end():
    turn = Turn()
    turn.understood("Luz encendida")
    HA.send("pipeline-ended")
    turn.speak()
    turn.back()


def answer_before_the_end():
    turn = Turn()
    turn.understood("Luz encendida")
    turn.speak()
    time.sleep(1)
    HA.send("pipeline-ended")
    turn.back()


def answer_that_never_comes():
    turn = Turn()
    turn.understood("Luz encendida")
    HA.send("pipeline-ended")
    turn.back(15)


def cancelled_while_it_speaks():
    turn = Turn()
    turn.understood("Luz encendida")
    HA.send("pipeline-ended")
    HA.send("audio-start", {"rate": RATE, "width": 2, "channels": 1, "timestamp": 0})
    for i in range(20):
        HA.send("audio-chunk", {"rate": RATE, "width": 2, "channels": 1}, bytes(RATE // 5))
        time.sleep(0.1)
        if i == 10:
            HA.event("action", action="interrupt")
    HA.send("audio-stop", {"timestamp": 2000})
    turn.back()


def in_silence():
    """The answer is only read: the music goes down to listen, not while it is silent."""
    HA.event("settings", settings={"notification_volume": 0})
    time.sleep(2)
    try:
        turn = Turn()
        turn.understood("Luz encendida")
        HA.send("pipeline-ended")
        speak_in_silence()
        time.sleep(2)
        assert loud(), "the music went down when it ended"
        speak_in_silence()          # and a notice that nobody asked for
        time.sleep(3)
        assert loud(), "the music went down after the notice"
    finally:
        HA.event("settings", settings={"notification_volume": 5})
        time.sleep(2)


def speak_in_silence():
    HA.send("audio-start", {"rate": RATE, "width": 2, "channels": 1, "timestamp": 0})
    for i in range(30):
        HA.send("audio-chunk", {"rate": RATE, "width": 2, "channels": 1}, bytes(RATE // 5))
        time.sleep(0.1)
        assert i < 20 or loud(), f"in silence the music stays at {level()}"
    HA.send("audio-stop", {"timestamp": 3000})


folder = tempfile.mkdtemp()
with wave.open(folder + "/song.wav", "wb") as song:
    song.setnchannels(1)
    song.setsampwidth(2)
    song.setframerate(8000)
    song.writeframes(bytes(2 * 8000 * 900))
serve(folder)
install(os.path.abspath(sys.argv[1]))
HA = steady()
HA.event("action", action="play-media", payload={"url": f"http://10.0.2.2:{WEB}/song.wav", "volume": 100 * LOUD})
time.sleep(5)
sys.exit(0 if all([
    scenario("a normal answer, said to be over before it is heard", answer_after_the_end),
    scenario("a normal answer, over after it is heard", answer_before_the_end),
    scenario("cancelled with the X", cancelled),
    scenario("cancelled three times in a row", cancelled_again_and_again),
    scenario("nobody answers", nobody_answers),
    scenario("nothing to say", nothing_to_say),
    scenario("an answer that never comes", answer_that_never_comes),
    scenario("cancelled while it speaks", cancelled_while_it_speaks),
    scenario("in silence", in_silence),
    scenario("a normal answer after all that", answer_after_the_end),
]) else 1)
