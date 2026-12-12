"""Rehearse, the sermon reader in Josh's own app (Josh's Glasses), on the test phone. An emulator has no voice, so a debug build takes the words "heard" over
adb (TestEarsReceiver) and the follower does the rest: a manuscript opened, the place kept as it is read, a sentence read
again, a shared link refused, and the Listen button pressed with whatever speech recognizer the emulator has.

    OUT=testphone-out python3 testphone/rehearse_e2e.py
"""
import base64, os, re, subprocess, sys, time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PKG = "com.hectrvictorious.glasses"  # Josh's Glasses now; its classes keep Rehearse's names
ACTIVITY = f"{PKG}/com.hectrvictorious.rehearse.RehearseActivity"
RECEIVER = f"{PKG}/com.hectrvictorious.rehearse.TestEarsReceiver"
OUT = Path(os.environ.get("OUT", ROOT / "testphone-out"))
OUT.mkdir(parents=True, exist_ok=True)

# The sample sermon of the follower's own tests, so both read the same words.
TESTS = ROOT / "rehearse/src/test/kotlin/com/hectrvictorious/rehearse/follow/FollowerTest.kt"
SERMON = re.search(r'const val SERMON = """(.*?)"""', TESTS.read_text(), re.S).group(1)
PARAGRAPHS = SERMON.split("\n\n")

checks = []


def check(name, ok, detail=""):
    checks.append((name, bool(ok)))
    print(("PASS " if ok else "FAIL ") + name + (f"  ({detail})" if detail and not ok else ""), flush=True)
    return ok


def adb(*args, check_rc=True):
    r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=120)
    if check_rc and r.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)}: {r.stderr.strip() or r.stdout.strip()}")
    return r.stdout


def said():
    return adb("logcat", "-d", "-s", "Rehearse:I", check_rc=False)


def wait_said(pattern, seconds=20):
    end = time.time() + seconds
    while time.time() < end:
        m = re.findall(pattern, said())
        if m:
            return m[-1]
        time.sleep(0.5)
    return None


def place():
    """The newest place the app reports."""
    m = re.findall(r"at word (\d+) of", said())
    return int(m[-1]) if m else None


def send(action, text, *extra):
    b64 = base64.b64encode(text.encode()).decode()
    out = adb("shell", "am", "broadcast", "-n", RECEIVER, "-a", f"test.{action}", "--es", "b64", b64, *extra)
    if "Broadcast completed" not in out:
        raise RuntimeError(f"Rehearse didn't take {action}: {out.strip()}")


def hear(paragraph):
    """A paragraph read aloud as a recognizer hears it: each sentence growing, then final."""
    for sentence in re.split(r"(?<=[.;:!?])\s+", paragraph):
        words = sentence.split()
        if len(words) > 3:
            send("HEAR", " ".join(words[: len(words) // 2]), "--ez", "final", "false")
        send("HEAR", sentence, "--ez", "final", "true")
        time.sleep(0.2)


def crashed():
    return "FATAL EXCEPTION" in adb("logcat", "-d", "-b", "crash", check_rc=False)


def screenshot(name):
    with open(OUT / name, "wb") as f:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=f, timeout=60)


def tap_text(text):
    adb("shell", "uiautomator", "dump", "/sdcard/rehearse.xml")
    xml = adb("shell", "cat", "/sdcard/rehearse.xml")
    m = re.search(r'text="' + re.escape(text) + r'"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if not m:
        return False
    x1, y1, x2, y2 = map(int, m.groups())
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
    return True


adb("logcat", "-c", check_rc=False)
adb("logcat", "-b", "crash", "-c", check_rc=False)
adb("shell", "am", "start", "-W", "-n", ACTIVITY)
time.sleep(2)

send("OPEN", SERMON)
opened = wait_said(r"opened (.*?) \((\d+) words\), at word 0")
check("a manuscript opens, at its first word", opened and opened[0].startswith("Good morning, church."), str(opened))
words = int(opened[1]) if opened else 0

hear(PARAGRAPHS[0])
hear(PARAGRAPHS[1])
wait_said(r"at word 55 of", 10)
check("reading aloud keeps the place: the end of the second paragraph", place() == 55, f"at {place()}")

send("HEAR", "He makes me lie down in green pastures", "--ez", "final", "true")
wait_said(r"at word 45 of", 10)
check("reading a sentence again goes back to it", place() == 45, f"at {place()}")

send("HEAR", "He leads me beside still waters. He restores my soul.", "--ez", "final", "true")
wait_said(r"at word 55 of", 10)
check("and reading on goes on from there", place() == 55, f"at {place()}")

send("HEAR", "let me tell you about my grandmother's kitchen table on a winter morning", "--ez", "final", "true")
time.sleep(1)
check("words off the page don't move it", place() == 55, f"at {place()}")

hear(PARAGRAPHS[2])
wait_said(r"at word 9\d of", 10)
screenshot("rehearse-reader.png")
check("the third paragraph follows", place() is not None and place() > 55, f"at {place()}")

# A Google Docs link shared to Rehearse is not a manuscript: it says what to send instead.
adb("shell", "am", "start", "-a", "android.intent.action.SEND", "-t", "text/plain",
    "--es", "android.intent.extra.TEXT", "https://docs.google.com/document/d/abc/edit", "-n", ACTIVITY)
check("a shared link is refused, with what to send instead", wait_said(r"refused: That is a link") is not None)
screenshot("rehearse-link.png")
adb("shell", "input", "keyevent", "KEYCODE_BACK")  # the note's OK
time.sleep(1)

# The Listen button, with whatever recognizer this emulator has (often none): listening, or a plain reason why not.
pressed = tap_text("Listen")
ears = wait_said(r"ears (\S.*)", 10)
check("Listen starts listening or says why it can't", pressed and ears is not None, f"pressed={pressed} ears={ears}")
time.sleep(3)
screenshot("rehearse-listen.png")
print("    the app said:", ears, flush=True)
tap_text("Stop")

check("Rehearse never crashed", not crashed(), adb("logcat", "-d", "-b", "crash", check_rc=False)[-1500:])
(OUT / "rehearse-logcat.txt").write_text(said())

passed = sum(ok for _, ok in checks)
print(f"Rehearse: {passed}/{len(checks)} passed")
sys.exit(0 if passed == len(checks) else 1)
