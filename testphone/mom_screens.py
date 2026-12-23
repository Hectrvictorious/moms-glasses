"""Mom's simple screens on the test phone, walked as she would and photographed: a phone the shape of her Galaxy Z Flip
with its text at the largest size, pretend glasses, made-up contacts and a pretend model. Run by
.github/workflows/mom-screens.yml.

    APK=out/app.apk HELPER=out/helper.apk OUT=screens python3 testphone/mom_screens.py
"""
import base64, http.server, io, json, os, re, subprocess, sys, threading, time
from pathlib import Path
from PIL import Image

PKG = "com.hectrvictorious.momsglasses"
RECEIVER = f"{PKG}/com.macedonga.visor.testphone.TestPhoneReceiver"
HELPER_SERVICE = f"{PKG}.helper/com.hectrvictorious.screenhelper.ScreenHelper"
OUT = Path(os.environ.get("OUT", "screens"))
OUT.mkdir(parents=True, exist_ok=True)
WIDTH, HEIGHT = 1080, 2640
ANSWER = "Easter is on Sunday, March twenty-eighth."
checks = []


def adb(*args, ok=True, raw=False):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=180)
    if ok and r.returncode:
        raise RuntimeError(f"adb {' '.join(args)}: {r.stderr.decode(errors='replace')[:300]}")
    return r.stdout if raw else r.stdout.decode(errors="replace")


def tell(action, *extras):
    adb("shell", "am", "broadcast", "-n", RECEIVER, "-a", f"test.{action}", *extras)


def check(name, ok, detail=""):
    checks.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + name + (f"  ({detail})" if detail and not ok else ""), flush=True)
    return ok


def screen():
    adb("shell", "rm", "-f", "/sdcard/ui.xml", ok=False)
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", ok=False)
    return adb("shell", "cat", "/sdcard/ui.xml", ok=False).replace("&#10;", " ").replace("&quot;", '"').replace("&apos;", "'")


def texts():
    return [t for t in re.findall(r' text="(.*?)" resource-id', screen()) if t][:40]


def shows(*words, seconds=20):
    end = time.time() + seconds
    while True:
        xml = screen()
        # A slow emulator can stall Android's own home screen, whose notice then covers everything. Only that one is put away.
        wait = "Pixel Launcher isn't responding" in xml and re.search(r' text="Wait" resource-id.*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
        if wait and time.time() < end:
            x1, y1, x2, y2 = map(int, wait.groups())
            adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
            time.sleep(2)
            continue
        if all(w in xml for w in words):
            return True
        if time.time() > end:
            return False
        time.sleep(1)


def swipe(down):
    a, b = (1900, 800) if down else (800, 1900)
    adb("shell", "input", "swipe", str(WIDTH // 2), str(a), str(WIDTH // 2), str(b), "400")
    time.sleep(1.5)


def tap(text, swipes=3):
    for direction in (None, *[True] * swipes, *[False] * swipes):
        if direction is not None:
            swipe(direction)
        m = re.search(r' text="' + re.escape(text) + r'" resource-id.*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', screen())
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
            time.sleep(2)
            return True
    print("    nothing to tap for", repr(text), "on", texts(), flush=True)
    return False


def back():
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    time.sleep(2)


def picture(name):
    """Kept as a file, and printed too: the run's log is the easiest part of it to fetch."""
    png = adb("exec-out", "screencap", "-p", raw=True)
    image = Image.open(io.BytesIO(png)).convert("RGB")
    image.save(OUT / f"{name}.png")
    small = io.BytesIO()
    image.resize((720, round(720 * image.height / image.width))).save(small, "JPEG", quality=85)
    text = base64.b64encode(small.getvalue()).decode()
    for i in range(0, len(text), 4000):
        print(f"@@{name}@@{text[i:i + 4000]}", flush=True)
    print(f"    picture: {name}  {texts()}", flush=True)


def contact(name, numbers, starred):
    adb("shell", "content", "insert", "--uri", "content://com.android.contacts/raw_contacts",
        "--bind", "account_type:n:", "--bind", "account_name:n:", "--bind", f"starred:i:{int(starred)}")
    out = adb("shell", "content", "query", "--uri", "content://com.android.contacts/raw_contacts", "--projection", "_id")
    raw = max(int(i) for i in re.findall(r"_id=(\d+)", out))
    rows = [("name", f"data1:s:{name}")] + [("phone_v2", f"data1:s:{n}", f"data2:i:{k}") for n, k in numbers]
    for kind, *binds in rows:
        adb("shell", "content", "insert", "--uri", "content://com.android.contacts/data", "--bind", f"raw_contact_id:i:{raw}",
            "--bind", f"mimetype:s:vnd.android.cursor.item/{kind}", *[a for b in binds for a in ("--bind", b)])


class Model(http.server.BaseHTTPRequestHandler):
    """An OpenAI-compatible server that knows one thing."""
    broken = False

    def do_POST(self):
        self.rfile.read(int(self.headers.get("Content-Length", 0)))
        time.sleep(6)
        body = json.dumps({"choices": [{"message": {"role": "assistant", "content": ANSWER}, "finish_reason": "stop"}]}).encode()
        self.send_response(500 if Model.broken else 200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *a):
        pass


threading.Thread(target=http.server.ThreadingHTTPServer(("127.0.0.1", 8003), Model).serve_forever, daemon=True).start()

adb("wait-for-device")
adb("shell", 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done')
adb("shell", "wm", "size", f"{WIDTH}x{HEIGHT}")
adb("shell", "wm", "density", "480")
adb("shell", "settings", "put", "system", "font_scale", "2.0")
adb("shell", "settings", "put", "secure", "immersive_mode_confirmations", "confirmed")
adb("shell", "svc", "power", "stayon", "true")
adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
adb("shell", "wm", "dismiss-keyguard", ok=False)
adb("install", "-r", "-g", os.environ["APK"])
adb("install", "-r", "-g", os.environ["HELPER"])
adb("shell", "cmd", "deviceidle", "whitelist", f"+{PKG}")
adb("shell", "appops", "set", PKG, "REQUEST_INSTALL_PACKAGES", "allow")
adb("shell", "settings", "put", "secure", "enabled_accessibility_services", HELPER_SERVICE)
adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
contact("Josh", [("2075550101", 2)], True)
contact("Ruth", [("2075550102", 1), ("2075550103", 2)], True)
contact("Ellen", [("2075550104", 1)], True)
tell("ONBOARDED")
tell("START")
tell("MODEL", "--es", "url", "http://10.0.2.2:8003/v1")
tell("GLASSES", "--es", "link", "connected")
# A model set up, Super Twila has Google's recogniser fetch its English, and on this phone Google asks first, over everything.
if shows("Download English", seconds=15):
    tap("Cancel", swipes=0)


def seek(text, swipes=4):
    """Whether [text] is on the page, scrolled to if it must be."""
    for direction in (None, *[True] * swipes, *[False] * swipes * 2):
        if direction is not None:
            swipe(direction)
        if text in screen():
            return True
    return False


def helper_running():
    """The screen helper switched on afresh and seen bound, or her home shows the card about turning it on."""
    adb("shell", "settings", "put", "secure", "enabled_accessibility_services", '""')
    time.sleep(2)
    adb("shell", "settings", "put", "secure", "enabled_accessibility_services", HELPER_SERVICE)
    adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
    lines = []
    for _ in range(20):
        lines = [l.strip() for l in adb("shell", "dumpsys", "accessibility", ok=False).splitlines() if "services" in l.lower()]
        if any("Bound services" in l and "helper" in l.lower() for l in lines):
            return
        time.sleep(1)
    print("    the screen helper isn't bound:", lines[:6], flush=True)


def home():
    """Her home screen from a fresh start, the screen helper left alone long enough to be seen running: a UI dump stops it."""
    helper_running()
    adb("shell", "am", "start", "-W", "-n", f"{PKG}/com.macedonga.visor.MainActivity")
    time.sleep(15)
    if "Cancel" in screen():
        tap("Cancel", swipes=0)
        adb("shell", "am", "start", "-W", "-n", f"{PKG}/com.macedonga.visor.MainActivity")
        time.sleep(15)
    if "All set" in screen():
        tap("OK")


home()
if not check("home: glasses connected, hearing help on, battery", shows("Glasses connected", "Hearing help is on", "Battery 80%"), texts()):
    picture("00-stuck")
    print(adb("logcat", "-d", "-s", "Visor:I", "AndroidRuntime:E", ok=False)[-6000:])
    sys.exit(1)  # nothing after this can be read
picture("01-home")
swipe(True)
swipe(True)
check("home: the rest, and Josh's way to everything", shows("Get help from Josh", "All settings, for Josh"), texts())
picture("02-home-lower")
swipe(False)
swipe(False)

for name, extras, words in (
    ("03-put-them-on", ("--ez", "worn", "false", "--es", "focus", "off", "--es", "keep", "not_worn"), "Put them on."),
    ("04-on-a-break", ("--ez", "worn", "true", "--es", "focus", "paused", "--es", "keep", "after_sound"), "taking a break"),
    ("05-hearing-off", ("--es", "focus", "off", "--es", "keep", "held_off", "--ei", "battery", "15"), "Hearing help is off"),
):
    tell("GLASSES", *extras)
    check(f"home: {words}", shows(words), texts())
    picture(name)
check("home: a low battery is said", shows("Time to charge"), texts())
tap("Turn it on")
check("home: Turn it on asks the glasses, and hearing help is back", shows("Hearing help is on"), texts())

tell("GLASSES", "--es", "link", "off", "--ei", "battery", "80")
check("home: looks for the glasses first", shows("Looking for your glasses", seconds=8), texts())
picture("06-looking")
check("home: then says they aren't connected", shows("Glasses not connected", "Try again", seconds=40), texts())
picture("07-not-connected")
tap("Try again")
check("home: Try again reconnects", shows("Hearing help is on"), texts())

tap("Ask a question")
check("ask: listens, or says it caught nothing", shows("listening", seconds=3) or shows("Tap and talk"), texts())
picture("08-ask")
shows("Type it instead", seconds=25)
picture("09-ask-waiting")
tap("Type it instead")
tap("Type your question here")
adb("shell", "input", "text", "What%sday%sis%sEaster?")
time.sleep(1)
back()  # the keyboard
tap("Ask")
check("ask: says it is finding the answer", shows("Finding your answer", seconds=5), texts())
check("ask: the answer, with a way to hear it", shows(ANSWER, "Read it to me", "Ask something else"), texts())
picture("10-answer")
Model.broken = True
tap("Ask something else")
shows("Type it instead", seconds=25)
tap("Type it instead")
tap("Type your question here")
adb("shell", "input", "text", "Who%swon%slast%snight?")
time.sleep(1)
back()
tap("Ask")
check("ask: a failure in plain words, with Josh one tap away", shows("get an answer just now", "Get help from Josh", seconds=40), texts())
picture("11-no-answer")
back()

tap("Call or text")
check("people: Josh first, with Call and Text", shows("Call Josh", "Text Josh"), texts())
picture("12-people")
swipe(True)
picture("13-people-lower")
tap("Text Ruth")
check("text: words to pick", shows("Say your message", "Please call me when you can."), texts())
picture("14-text")
tap("Please call me when you can.")
check("text: nothing goes until she says so", shows("Send it", "Change it"), texts())
picture("15-text-ready")
tap("Send it")
check("text: sent", shows("Sent to Ruth", seconds=40), texts())
picture("16-text-sent")
tap("Done")
tap("Call Josh")
check("people: Call Josh starts the call", re.search(r"DIALING|ACTIVE|CONNECTING", adb("shell", "dumpsys", "telecom", ok=False)))
adb("shell", "input", "keyevent", "KEYCODE_ENDCALL")
time.sleep(4)
adb("shell", "am", "start", "-W", "-n", f"{PKG}/com.macedonga.visor.MainActivity")
time.sleep(3)
back()

tap("Get help from Josh")
check("help: call or text Josh, and what to read him", shows("Call Josh", "Text Josh", "read him this"), texts())
picture("17-help")
back()
check("Back goes home", seek("Ask a question"), texts())
tap("All settings, for Josh")
time.sleep(4)
picture("18-everything")
back()
check("Back from the full app goes home", seek("Ask a question"), texts())
print(f"{sum(checks)}/{len(checks)} checks passed", flush=True)
if not all(checks):
    print(adb("logcat", "-d", "-s", "Visor:I", "AndroidRuntime:E", ok=False)[-6000:])
sys.exit(0 if all(checks) else 1)
