"""Super Twila's test phone: the real app on an Android emulator, with pretend glasses, talking to Josh's real page
and Josh's Glasses through the real ntfy.sh. Run by .github/workflows/test-phone.yml (testphone/run.sh), which builds
two debug APKs: OLD (9.0.0, installed first) and NEW (9.0.1, served as the "latest release" so the app can update
itself), and the screen helper (HELPER), which her home screen's card installs from the release she has.

Since December 2026 ntfy.sh refuses a web page's sends, so Josh's asks go from the Mom tab in Josh's Glasses: its own
code, run here by the desk (testphone/desk, built with installDist), and at the end the app itself on this phone. His
page still shows her status: reads aren't refused.

Debug builds never use the page key built into Super Twila, so this phone only ever talks to the page made here.

    OLD=out/old.apk NEW=out/super-twila-9.0.1.apk HELPER=out/helper.apk python3 testphone/e2e.py
"""
import base64, functools, hashlib, http.server, json, os, re, shutil, socketserver, subprocess, sys, tempfile, threading, time
import urllib.error, urllib.request, uuid
from pathlib import Path
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from playwright.sync_api import sync_playwright, expect

ROOT = Path(__file__).resolve().parent.parent
PKG = "com.hectrvictorious.momsglasses"
RECEIVER = f"{PKG}/com.macedonga.visor.testphone.TestPhoneReceiver"
HELPER = "com.hectrvictorious.momsglasses.helper"
HELPER_SERVICE = f"{HELPER}/com.hectrvictorious.screenhelper.ScreenHelper"
ABOUT = f"{HELPER}/com.hectrvictorious.screenhelper.AboutActivity"
OUT = Path(os.environ.get("OUT", ROOT / "testphone-out"))
OUT.mkdir(parents=True, exist_ok=True)
OLD = Path(os.environ["OLD"])
NEW = Path(os.environ["NEW"])
HELPER_APK = Path(os.environ["HELPER"])
MAIN = f"{PKG}/com.macedonga.visor.MainActivity"
SLOW = 60_000  # ms: an ask to her phone and its answer, through ntfy.sh both ways

DESK = ROOT / "testphone/desk/build/install/desk/bin/desk"
GLASSES = "com.hectrvictorious.glasses/com.hectrvictorious.rehearse.RehearseActivity"

checks = []
PAGE = None  # Josh's page, once open: a failure prints what it says
CONSOLE = []  # its console's errors, such as a send ntfy.sh refused
TAB = None  # the Mom tab's link to her phone, once paired


def check(name, ok, detail=""):
    checks.append((name, bool(ok)))
    print(("PASS " if ok else "FAIL ") + name + (f"  ({detail})" if detail and not ok else ""), flush=True)
    return ok


def step(name, fn):
    """One check that may time out; a failure is recorded, with what her phone and the page said, and the run goes on."""
    try:
        fn()
        return check(name, True)
    except Exception as e:  # noqa: BLE001 - Playwright raises its own types
        check(name, False, str(e).splitlines()[0][:300])
        explain()
        return False


def explain():
    """Her phone's last log lines and the page's own note, for a failure: the run's artifacts can be hard to reach."""
    if adb("get-state", check_rc=False).strip() != "device":
        print("    the test phone itself has stopped (run.sh prints its last log lines)", flush=True)
        return
    lines = [l for l in logcat().splitlines() if "Visor" in l]
    print("    her phone's last lines:\n      " + "\n      ".join(l[-220:] for l in lines[-25:]), flush=True)
    if PAGE is not None:
        try:
            print("    the page says:", PAGE.locator("#heard").inner_text(), "|", PAGE.locator("#screen-meta").inner_text(), "|",
                  PAGE.locator("#screen-note").inner_text(), flush=True)
            print("    what happened:", PAGE.locator("#results").inner_text().replace("\n", " / ")[:600], flush=True)
            if CONSOLE:
                print("    its console:\n      " + "\n      ".join(c[:300] for c in CONSOLE[-4:]), flush=True)
        except Exception as e:  # noqa: BLE001
            print("    the page didn't say:", e, flush=True)
    if TAB is not None:
        try:
            st = TAB.state()
            print("    the Mom tab:", st["trouble"], "| look:", json.dumps(st["look"]), flush=True)
            print("    its answers:", json.dumps(st["answers"][:6])[:600], flush=True)
        except Exception as e:  # noqa: BLE001
            print("    the Mom tab didn't say:", e, flush=True)
    tasks = [l.strip() for l in adb("shell", "dumpsys", "activity", "activities", check_rc=False).splitlines()
             if "ActivityRecord{" in l and ("Hist" in l or "Resumed" in l)]
    print("    her phone's activities:\n      " + "\n      ".join(l[:200] for l in tasks[:8]), flush=True)


def adb(*args, check_rc=True):
    r = subprocess.run(["adb", *args], capture_output=True, text=True, errors="replace", timeout=180)
    if check_rc and r.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)}: {r.stderr.strip() or r.stdout.strip()}")
    return r.stdout


def tell(action, *extras):
    out = adb("shell", "am", "broadcast", "-n", RECEIVER, "-a", f"test.{action}", *extras)
    if "Broadcast completed" not in out:
        raise RuntimeError(f"the test phone didn't take {action}: {out.strip()}")


def logcat():
    return adb("logcat", "-d", "-s", "Visor:I", check_rc=False)


def wait_log(text, seconds=60):
    end = time.time() + seconds
    while time.time() < end:
        if text in logcat():
            return
        time.sleep(2)
    raise TimeoutError(f"no log line with {text!r} in {seconds}s")


def version():
    m = re.search(r"versionName=(\S+)", adb("shell", "dumpsys", "package", PKG))
    return m.group(1) if m else None


def on_top():
    """The activity her phone shows."""
    out = adb("shell", "dumpsys", "activity", "activities", check_rc=False)
    m = re.search(r"(?:topResumedActivity|mResumedActivity|ResumedActivity)[:=].*? ([\w.]+/[\w.$]+)", out)
    return m.group(1) if m else ""


def wait_top(part, seconds=45):
    end = time.time() + seconds
    while time.time() < end:
        if part in on_top():
            return
        time.sleep(1.5)
    raise TimeoutError(f"her phone shows {on_top()!r}, not {part!r}; on screen: {texts()}")


def helper_bound():
    """Whether Android has the screen helper running. Read from dumpsys: a UI dump would switch it off while it runs."""
    out = adb("shell", "dumpsys", "accessibility", check_rc=False)
    bound = [l for l in out.splitlines() if "Bound services" in l]
    if not bound:
        return None  # this Android says it some other way
    return any("screen helper" in l.lower() or HELPER in l for l in bound)


def wait_helper(seconds=30):
    end = time.time() + seconds
    while time.time() < end:
        b = helper_bound()
        if b is None:
            time.sleep(6)
            return
        if b:
            return
        time.sleep(1)
    print("the screen helper isn't bound:", [l.strip() for l in adb("shell", "dumpsys", "accessibility", check_rc=False).splitlines() if "services" in l.lower()][:6], flush=True)


def spot_of(text):
    """Where a button with [text] is on her screen, as fractions of its width and height. Android's UI dump suspends
    every accessibility service while it runs, the screen helper too, so this is never used during a look."""
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    xml = adb("shell", "cat", "/sdcard/ui.xml")
    m = re.search(r'text="' + re.escape(text) + r'"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml, re.IGNORECASE)
    if not m:
        raise RuntimeError(f"no {text!r} on her screen")
    x1, y1, x2, y2 = map(int, m.groups())
    w, h = map(int, re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size"))[-1])
    return (x1 + x2) / 2 / w, (y1 + y2) / 2 / h


def screen():
    """What her screen shows, as Android's UI dump has it; empty when the dump failed, never an older one. The dump
    suspends the screen helper while it runs."""
    adb("shell", "rm", "-f", "/sdcard/ui.xml", check_rc=False)
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", check_rc=False)
    return adb("shell", "cat", "/sdcard/ui.xml", check_rc=False)


def texts(xml=None):
    """The words on her screen, for a failure's report."""
    return [t for t in re.findall(r' text="([^"]*)"', xml if xml is not None else screen()) if t][:40]


def tap_text(text, seconds=15):
    """Taps what shows exactly [text] on her screen, as she would; False when it never shows."""
    end = time.time() + seconds
    while time.time() < end:
        m = re.search(r'text="' + re.escape(text) + r'"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', screen())
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
            return True
        time.sleep(1)
    return False


def swipe(down):
    """One swipe on her screen's list: [down] brings up what's below. The test phone's screen is small."""
    w, h = map(int, re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size"))[-1])
    a, b = (int(h * 0.7), int(h * 0.35)) if down else (int(h * 0.35), int(h * 0.7))
    adb("shell", "input", "swipe", str(w // 2), str(a), str(w // 2), str(b), "400")
    time.sleep(1)


def seek(text, swipes=4):
    """Scrolls until [text] shows somewhere on her screen, down and then back up; False when it never does."""
    for down in (True, False):
        for i in range(swipes + 1):
            if text in screen():
                return True
            if i < swipes:
                swipe(down)
    return False


def installs_allowed():
    return "allow" in adb("shell", "appops", "get", PKG, "REQUEST_INSTALL_PACKAGES", check_rc=False).lower()


def helper_installer():
    """Who installed the screen helper: Super Twila's package, another, or None when it isn't installed."""
    out = adb("shell", "dumpsys", "package", HELPER, check_rc=False)
    if f"Package [{HELPER}]" not in out:
        return None
    m = re.search(r"installerPackageName=(\S+)", out)
    return m.group(1) if m else "unknown"


def notified(text):
    return text in adb("shell", "dumpsys", "notification", "--noredact", check_rc=False)


def wait_notified(text, there, seconds=30):
    end = time.time() + seconds
    while time.time() < end:
        if (f"String ({text})" in adb("shell", "dumpsys", "notification", "--noredact", check_rc=False).split("mArchive")[0]) == there:
            return
        time.sleep(1)
    raise TimeoutError(f"the notice {text!r} is {'not there' if there else 'still there'} after {seconds}s")


def add_contact(name, numbers, nickname=None):
    """A contact on her phone as her Contacts app saves one: a name, numbers by kind (1 home, 2 mobile, 3 work)."""
    adb("shell", "content", "insert", "--uri", "content://com.android.contacts/raw_contacts",
        "--bind", "account_type:n:", "--bind", "account_name:n:")
    out = adb("shell", "content", "query", "--uri", "content://com.android.contacts/raw_contacts", "--projection", "_id")
    raw = max(int(i) for i in re.findall(r"_id=(\d+)", out))

    def data(kind, *binds):
        adb("shell", "content", "insert", "--uri", "content://com.android.contacts/data", "--bind", f"raw_contact_id:i:{raw}",
            "--bind", f"mimetype:s:vnd.android.cursor.item/{kind}", *binds)

    data("name", "--bind", f"data1:s:'{name}'")
    for number, kind in numbers:
        data("phone_v2", "--bind", f"data1:s:{number}", "--bind", f"data2:i:{kind}")
    if nickname:
        data("nickname", "--bind", f"data1:s:{nickname}")


CALL_LINE = re.compile(r"Test phone: (call |the call failed|\".*\" is not a call)")


def asked(words, seconds=40):
    """Her glasses' words, as Super Twila gets them: how the call went, from her log ("call calling: Calling Josh.")."""
    before = sum(1 for l in logcat().splitlines() if CALL_LINE.search(l))
    tell("CALL", "--es", "said", f"'{words}'")
    end = time.time() + seconds
    while time.time() < end:
        lines = [l for l in logcat().splitlines() if CALL_LINE.search(l)]
        if len(lines) > before:
            said = lines[-1].split("Test phone: ", 1)[1]
            print(f"    \"{words}\" -> {said}", flush=True)
            return said
        time.sleep(1)
    raise TimeoutError(f"no word from her phone on \"{words}\" in {seconds}s")


def tool(name, seconds=40, during=None, **given):
    """One of the phone's tools, run as the AI runs it: "ok: ..." or "failed: ...", with what the AI would be told."""
    mark = f"Test phone: tool {name} "
    before = sum(1 for l in logcat().splitlines() if mark in l)
    tell("TOOL", "--es", "name", name, "--es", "input", "'" + json.dumps(given) + "'")
    end = time.time() + seconds
    while time.time() < end:
        lines = [l for l in logcat().splitlines() if mark in l]
        if len(lines) > before:
            told = lines[-1].split(mark, 1)[1]
            print(f"    {name} {given or ''} -> {told[:600]}", flush=True)
            return told
        if during:
            during()
        time.sleep(1)
    raise TimeoutError(f"no word from her phone on the tool {name} in {seconds}s")


def wait_for(ok, seconds):
    end = time.time() + seconds
    while time.time() < end:
        if ok():
            return True
        time.sleep(1)
    return ok()


def calls_now():
    """The calls Android's Telecom holds, one line each, as its dump lists them. The emulator's own list ("gsm list")
    shows none of the calls the phone places."""
    lines = adb("shell", "dumpsys", "telecom", check_rc=False).splitlines()
    start = next((i for i, l in enumerate(lines) if l.strip().startswith("mCalls:")), None)
    if start is None:
        return []
    calls = []
    for l in lines[start + 1:]:
        if not l.strip().startswith("["):
            break
        calls.append(l.strip())
    return calls


def call_states():
    """Each call's state, such as DIALING, ACTIVE or RINGING."""
    return [(re.search(r"state=(\w+)", c) or re.match(r"\[[^,]+, (\w+)", c) or re.match(r"(.{0,60})", c)).group(1) for c in calls_now()]


LIVE = {"NEW", "CONNECTING", "SELECT_PHONE_ACCOUNT", "DIALING", "RINGING", "ACTIVE", "ON_HOLD", "PULLING", "ANSWERED",
        "AUDIO_PROCESSING", "SIMULATED_RINGING"}


def going_out(seconds=20):
    """True once Android has the call on its way: dialing, or answered."""
    return wait_for(lambda: any(s in ("DIALING", "ACTIVE", "ON_HOLD") for s in call_states()), seconds)


def call_report():
    """What Android, the pretend network and her screen say about calls, for a failure."""
    reg = [l.strip()[:160] for l in adb("shell", "dumpsys", "telephony.registry", check_rc=False).splitlines()
           if re.search(r"mCallState|mForegroundCallState|mRingingCallState", l)][:6]
    raw = [l.strip()[:220] for l in adb("shell", "dumpsys", "telecom", check_rc=False).splitlines() if "Call id=" in l or "TC@" in l][:6]
    return (f"telecom: {calls_now()} | raw: {raw} | registry: {reg} | network: {adb('emu', 'gsm', 'list', check_rc=False).strip()!r} "
            f"| screen: {texts()[:12]}")


def hang_up():
    """Ends any call under way, as her phone's end-call button does, and waits until Android holds none. Never fails a
    check: a call that won't end is printed, and the next check says what it did to it."""
    for _ in range(3):
        if not LIVE & set(call_states()):
            break
        adb("shell", "input", "keyevent", "KEYCODE_ENDCALL", check_rc=False)
        wait_for(lambda: not LIVE & set(call_states()), 10)
    else:
        print("    a call wouldn't end:", call_report(), flush=True)
    time.sleep(2)


def last_phone_line():
    """Her phone's last "Phone:" log line, such as "Phone: calling Josh Greene, mobile by voice"."""
    lines = re.findall(r"Visor\s*: (Phone: .*)", logcat())
    return lines[-1].strip() if lines else ""


def assert_said(said, expected):
    """Her phone's words begin with [expected]."""
    assert said.startswith(expected), said


def send_ask(page, act, **extra):
    """An ask sealed here, as the page seals one, straight to her phone's topic: for asks the page would never make."""
    code = json.loads(page.evaluate("() => localStorage.getItem('st.phone')"))["code"]
    raw = base64.urlsafe_b64decode(code[4:] + "=" * (-len(code[4:]) % 4))
    a = {"id": str(uuid.uuid4()), "t": int(time.time() * 1000), "act": act, **extra}
    nonce = os.urandom(12)
    sealed = b"\x01" + nonce + AESGCM(raw[16:]).encrypt(nonce, json.dumps(a).encode(), b"ST1d")
    body = base64.urlsafe_b64encode(sealed).rstrip(b"=")
    urllib.request.urlopen(urllib.request.Request(f"https://ntfy.sh/st{raw[:16].hex()}d", data=body, method="POST"), timeout=20).read()
    return a["id"]


def rest(seconds):
    """ntfy.sh takes about 60 requests at once from one address, then one each 5 s. Here her phone, his page and the tab
    share one address and press everything within a minute, which no real day does."""
    time.sleep(seconds)


def answer_to(page, ask_id, seconds=60):
    end = time.time() + seconds
    while time.time() < end:
        a = json.loads(page.evaluate("() => localStorage.getItem('st.asks') || '{}'")).get(ask_id)
        if a and a.get("words"):
            return a
        time.sleep(2)
    raise TimeoutError(f"no answer to {ask_id}")


class MomTab:
    """The Mom tab in Josh's Glasses: the app's own code (rehearse/.../mom), run here by the desk and kept open as the
    app keeps it, paired with her code as Josh pairs it from his page."""

    def __init__(self, code):
        f = Path(tempfile.mkdtemp(prefix="mom-")) / "code.txt"
        f.write_text(f"Her phone's code, for Josh's Glasses only: {code}")
        self.errors = OUT / "desk-mom.txt"
        self.p = subprocess.Popen([str(DESK), "mom", "--code-file", str(f)], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                  stderr=self.errors.open("w"), text=True, bufsize=1)
        self.lock = threading.Lock()

    def do(self, *words):
        with self.lock:
            self.p.stdin.write(" ".join(str(w) for w in words) + "\n")
            self.p.stdin.flush()
            line = self.p.stdout.readline()
        if not line:
            raise RuntimeError("the desk stopped: " + self.errors.read_text(errors="replace")[-600:])
        return json.loads(line)

    def state(self):
        return self.do("state")

    def answer(self, ask_id, seconds=SLOW / 1000):
        """Her phone's answer to the tab's ask [ask_id]."""
        end = time.time() + seconds
        while time.time() < end:
            a = next((a for a in self.state()["answers"] if a["id"] == ask_id), None)
            if a and a.get("words"):
                return a
            time.sleep(2)
        raise TimeoutError(f"no answer to {ask_id}; the tab has {json.dumps(self.state()['answers'][:5])[:400]}")

    def press(self, act, answer):
        """One of the tab's buttons, and her phone's answer to that press."""
        a = self.answer(self.do("ask", act))
        assert answer in a["words"], a
        return a

    def rows(self):
        return " | ".join(f"{r['name']}: {r['value']} {r['note']}" for r in self.state()["rows"])

    def rows_say(self, text, seconds=SLOW / 1000):
        """Until her status, in the tab's words, says [text]."""
        end = time.time() + seconds
        while time.time() < end:
            self.do("refresh")
            if text in self.rows():
                return
            time.sleep(5)
        raise TimeoutError(f"the tab's rows never said {text!r}: {self.rows()[:500]}")

    def look(self):
        return self.state()["look"] or {}

    def close(self):
        try:
            with self.lock:
                self.p.stdin.write("quit\n")
                self.p.stdin.flush()
            self.p.wait(10)
        except Exception:  # noqa: BLE001
            self.p.kill()


def press(act, answer):
    return TAB.press(act, answer)


# --- the pretend GitHub: latest.json says which release is newest, and serves its APK and sum ---------------------
SERVE = Path(tempfile.mkdtemp(prefix="releases-"))
shutil.copy(NEW, SERVE / "super-twila-9.0.1.apk")
(SERVE / "super-twila-9.0.1.apk.sha256").write_text(hashlib.sha256(NEW.read_bytes()).hexdigest() + "  super-twila-9.0.1.apk\n")
# The screen helper, in the release she has (9.0.0), as the Release workflow names it: her home screen's card gets it.
shutil.copy(HELPER_APK, SERVE / "super-twila-screen-helper-9.0.0.apk")
(SERVE / "super-twila-screen-helper-9.0.0.apk.sha256").write_text(
    hashlib.sha256(HELPER_APK.read_bytes()).hexdigest() + "  super-twila-screen-helper-9.0.0.apk\n")
# Other apps' APKs, one listed before Super Twila's: the update must still pick its own.
(SERVE / "screen-helper-9.0.1.apk").write_bytes(b"not this one")
(SERVE / "super-twila-helper-9.0.1.apk").write_bytes(b"nor this one")


def release(v):
    base = "http://10.0.2.2:8001"
    if v == "9.0.0":
        names = [f"super-twila-screen-helper-{v}.apk", f"super-twila-screen-helper-{v}.apk.sha256"]
    else:
        names = [f"screen-helper-{v}.apk", f"super-twila-helper-{v}.apk", f"super-twila-{v}.apk", f"super-twila-{v}.apk.sha256"]
    # Listed by name, as GitHub lists a release's files.
    assets = [{"name": n, "browser_download_url": f"{base}/{n}"} for n in sorted(names)]
    (SERVE / "latest.json").write_text(json.dumps({"tag_name": f"v{v}", "html_url": f"{base}/", "assets": assets}))


class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a):
        pass


class Server(socketserver.ThreadingMixIn, socketserver.TCPServer):
    allow_reuse_address = True
    daemon_threads = True


release("9.0.0")
releases = Server(("0.0.0.0", 8001), functools.partial(Quiet, directory=str(SERVE)))
threading.Thread(target=releases.serve_forever, daemon=True).start()
# Josh's page, as GitHub Pages serves it.
site = Server(("127.0.0.1", 8000), functools.partial(Quiet, directory=str(ROOT / "bridge")))
threading.Thread(target=site.serve_forever, daemon=True).start()

# --- what ntfy.sh allows this address today, for the record --------------------------------------------------------
try:
    with urllib.request.urlopen("https://ntfy.sh/v1/account", timeout=20) as r:
        account = json.load(r)
    print("ntfy.sh limits:", json.dumps(account.get("limits")), "stats:", json.dumps(account.get("stats")), flush=True)
except Exception as e:  # noqa: BLE001
    print("ntfy.sh limits: couldn't read them,", e, flush=True)

# --- the phone -------------------------------------------------------------------------------------------------------
adb("logcat", "-c", check_rc=False)
check("9.0.0 installed", version() == "9.0.0", version())


def nudge(page):
    page.evaluate("document.dispatchEvent(new Event('visibilitychange'))")


def ntfy_takes_page_sends():
    """What ntfy.sh says to a send made as Josh's page makes one, with its address as the Origin. Since Dec 2026 it
    refuses every web page's sends but its own ("blocked", 403); apps', and her phone's, still go."""
    req = urllib.request.Request(f"https://ntfy.sh/tp{os.urandom(8).hex()}", data=b"a test", method="POST",
                                 headers={"Origin": "https://hectrvictorious.github.io"})
    try:
        urllib.request.urlopen(req, timeout=20).read()
        return True, ""
    except urllib.error.HTTPError as e:
        return False, f"ntfy.sh answered {e.code}: {e.read()[:120].decode(errors='replace')}"


with sync_playwright() as p:
    browser = p.chromium.launch(headless=True)
    ctx = browser.new_context(viewport={"width": 420, "height": 1100})
    page = ctx.new_page()
    PAGE = page
    errors = []
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.on("console", lambda m: m.type == "error" and CONSOLE.append(m.text))
    page.goto("http://127.0.0.1:8000/index.html")
    expect(page.locator("#setup")).to_be_visible(timeout=15_000)
    page.click("#make")
    expect(page.locator("#key-text")).to_contain_text("STK1:", timeout=15_000)
    key = page.locator("#key-text").inner_text().strip()
    check("the page made its key", key.startswith("STK1:"))
    # His page in a second browser (his phone as well as his PC), with a key of its own.
    ctx2 = browser.new_context(viewport={"width": 420, "height": 900})
    page2 = ctx2.new_page()
    page2.on("pageerror", lambda e: errors.append(str(e)))
    page2.goto("http://127.0.0.1:8000/index.html")
    page2.click("#make")
    expect(page2.locator("#key-text")).to_contain_text("STK1:", timeout=15_000)
    key2 = page2.locator("#key-text").inner_text().strip()

    tell("KEY", "--es", "key", f"{key},{key2}")
    tell("RELEASES", "--es", "url", "http://10.0.2.2:8001/latest.json")

    # --- her home screen: the card that sets up Josh's help, one step at a time ----------------------------------
    # As on her phone after the update from 1.0.1: Super Twila may not install apps yet, and there is no helper.
    check("starts with installs not allowed and no helper", not installs_allowed() and helper_installer() is None,
          f"allowed={installs_allowed()} helper={helper_installer()}")
    tell("ONBOARDED")
    opened = adb("shell", "am", "start", "-W", "-n", MAIN)
    time.sleep(4)

    def past_full_screen_note():
        """Android's note the first time an app fills the whole screen ("Viewing full screen"). It covers everything
        until Got it is tapped, as she did on 1.0.1 long ago; Android doesn't show it to her again."""
        if "Got it" in texts():
            tap_text("Got it")
            time.sleep(1)

    past_full_screen_note()
    print("    her home screen:", " ".join(l.strip() for l in opened.splitlines() if l.startswith(("Status", "TotalTime"))),
          "| shows:", texts(), flush=True)

    def card_at(n, button):
        past_full_screen_note()
        assert seek(f"Step {n} of 3"), f"her home screen has no step {n}: {texts()}"
        assert seek(button), f"step {n} has no {button!r} button: {texts()}"

    def allow_installs():
        card_at(1, "Allow")
        assert tap_text("Allow"), "couldn't tap Allow"
        wait_top("com.android.settings")
        # Android's own switch, as she turns it on.
        assert tap_text("Allow from this source"), f"Android's page has no switch: {texts()}"
        end = time.time() + 15
        while not installs_allowed() and time.time() < end:
            time.sleep(1)
        assert installs_allowed(), "the switch didn't allow installs"
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        wait_top(MAIN)
        card_at(2, "Get the helper")

    def get_helper():
        card_at(2, "Get the helper")
        assert tap_text("Get the helper"), "couldn't tap Get the helper"
        # A new app always asks first: she taps Install. Google's Play Protect may ask too, and is answered as she would.
        asked = False
        end = time.time() + 150
        while helper_installer() is None and time.time() < end:
            xml = screen()
            for button in ("Install", "Install anyway", "Install without scanning", "Don't send", "Got it"):
                m = re.search(r'text="' + re.escape(button) + r'"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
                if m:
                    asked = asked or button == "Install"
                    x1, y1, x2, y2 = map(int, m.groups())
                    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
                    break
            time.sleep(2)
        assert helper_installer() is not None, f"the helper never installed: {texts()}"
        check("Android asked her before installing the helper", asked)
        check("the helper was installed by Super Twila, so it keeps it up to date", helper_installer() == PKG, helper_installer())
        wait_top(MAIN)
        card_at(3, "Open settings")

    def turn_on():
        card_at(3, "Open settings")
        assert tap_text("Open settings"), "couldn't tap Open settings"
        wait_top("com.android.settings")
        # Her switch in Accessibility, as Android keeps it.
        adb("shell", "settings", "put", "secure", "enabled_accessibility_services", HELPER_SERVICE)
        adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
        wait_helper()
        # Settings sometimes takes the first Back for itself (a tip about the switch just turned on): Back again, up to three.
        for _ in range(3):
            adb("shell", "input", "keyevent", "KEYCODE_BACK")
            try:
                wait_top(MAIN, 10)
                break
            except TimeoutError:
                pass
        wait_top(MAIN)
        # The card looks again for a few seconds; the UI dump pauses the helper, so it waits before reading the screen.
        time.sleep(8)
        assert seek("All set"), f"no All set: {texts()}"
        assert tap_text("OK"), "couldn't tap OK"
        time.sleep(2)
        xml = screen()
        assert "Help from Josh" not in xml, f"the card stayed: {texts(xml)}"

    if step("card, step 1: Allow takes her to Android's switch, and back to step 2", allow_installs):
        if step("card, step 2: Get the helper installs it, with her tap on Install", get_helper):
            step("card, step 3: Open settings, the helper on, All set, and the card is gone", turn_on)

    # Whatever the card managed, the rest of the run starts from installs allowed and the helper installed but off.
    if not installs_allowed():
        adb("shell", "appops", "set", PKG, "REQUEST_INSTALL_PACKAGES", "allow")
    if helper_installer() is None:
        adb("install", "-r", "-g", str(HELPER_APK))
    adb("shell", "settings", "delete", "secure", "enabled_accessibility_services", check_rc=False)
    adb("shell", "settings", "put", "secure", "accessibility_enabled", "0", check_rc=False)
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    time.sleep(3)

    tell("START")

    def first_hello():
        wait_log("Test phone: the bridge runs with pretend glasses", 60)
        for _ in range(12):
            nudge(page)
            if page.locator("#offer").is_visible():
                break
            time.sleep(5)
        # The page's key is public, so the first phone too waits for Josh to say it is hers.
        expect(page.locator("#offer")).to_be_visible(timeout=5_000)
        page.click("#offer button.primary")
        expect(page.locator("#status")).to_be_visible(timeout=5_000)
        expect(page.locator("#rows")).to_contain_text("Connected", timeout=SLOW)

    if not step("her phone says hello through ntfy.sh, and the page shows it", first_hello):
        page.screenshot(path=str(OUT / "page-no-hello.png"), full_page=True)
        print(logcat()[-6000:])
        browser.close()
        sys.exit(1)

    def second_page():
        for _ in range(12):
            nudge(page2)
            if page2.locator("#offer").is_visible():
                break
            time.sleep(5)
        expect(page2.locator("#offer")).to_be_visible(timeout=5_000)
        page2.click("#offer button.primary")
        expect(page2.locator("#rows")).to_contain_text("Connected", timeout=SLOW)

    step("his page in a second browser gets her phone too", second_page)
    ctx2.close()

    # Josh pairs the Mom tab with her code, copied from his page.
    code = json.loads(page.evaluate("() => localStorage.getItem('st.phone')"))["code"]
    TAB = MomTab(code)

    rows = page.locator("#rows").inner_text()
    check("status: wearing, hearing help on, battery, app", all(t in rows for t in ("Yes", "On, and kept on.", "80%", "Super Twila 9.0.0")), rows)
    check("status: updates install themselves", "Updates install themselves." in rows, rows)
    check("status: calls by voice ready, AI not set up, allowed to run in the background",
          all(t in rows for t in ("Calls by voice", "Ready", "AI answers", "Not set up", "Runs in the background")), rows)

    # His page's sends, for the record: ntfy.sh has refused every web page's since December 2026. The tab's go.
    print("ntfy.sh and a send from a web page:", ntfy_takes_page_sends(), flush=True)
    step("the Mom tab hears her phone, in the page's words", lambda: TAB.rows_say("On, and kept on."))
    step("voice boost up: answered", lambda: press("boost_up", "Voice boost is now +1."))
    step("voice boost up: her glasses tell her", lambda: wait_log("Pretend glasses said: Josh turned up the voice boost.", 30))
    step("check now shows the new boost", lambda: (press("check", "Sent the latest."), TAB.rows_say("+1")))
    step("everything Android asks for: the page names what's missing, or says everything", lambda: expect(page.locator("#rows")).to_contain_text("Allowed on her phone", timeout=SLOW))

    def settings_right():
        tell("GLASSES", "--es", "keep", "switched_off")
        tell("WOKE", "--es", "phrases", "'Hey SuperTwyla,hey muse'")
        press("get_ready", "Her settings are right now. Hearing help is all the way up.")
        wait_log("Pretend glasses said: Josh turned your hearing help all the way up. If it's too loud, just ask me to turn it down.", 30)
        # The switch is seen, and put right, with the glasses away too.
        tell("GLASSES", "--es", "link", "off", "--es", "keep", "no_link", "--ez", "keep_on", "false")
        press("get_ready", "Her settings are right now.")
        tell("GLASSES", "--es", "link", "connected", "--es", "keep", "on")
        press("get_ready", "Her settings were already right.")
        rows = page.locator("#rows")
        expect(rows).to_contain_text("Hey SuperTwyla", timeout=SLOW)
        assert "hey muse" not in rows.inner_text(), rows.inner_text()
        TAB.rows_say("+2")
        expect(rows).to_contain_text("Ray-Ban Meta (Gen 2)", timeout=SLOW)

    step("get her settings right: done, she is told, and the page shows her real wake word", settings_right)
    rest(60)
    step("voice boost down: answered", lambda: press("boost_down", "Voice boost is now +1."))

    tell("GLASSES", "--es", "focus", "off", "--es", "keep", "held_off")
    step("hearing help on: answered", lambda: press("focus_on", "Asked the glasses to turn hearing help on."))
    step("hearing help on: her glasses tell her", lambda: wait_log("Pretend glasses said: Josh turned your hearing help on.", 30))

    tell("GLASSES", "--es", "link", "off", "--ez", "worn", "false", "--ez", "bluetooth", "false")
    step("Bluetooth off: her phone tells her, with a button", lambda: wait_notified("Your hearing help is off", True))
    # His page still reads her reports: it shows what the tab's Check now brought.
    step("glasses away: check now shows it, on his page too", lambda: (press("check", "Sent the latest."), TAB.rows_say("Not connected"),
                                                                        expect(page.locator("#rows")).to_contain_text("Bluetooth is off on her phone. Last connected", timeout=SLOW)))
    step("reconnect with Bluetooth off: says so", lambda: press("reconnect", "Bluetooth is off on her phone"))
    tell("GLASSES", "--ez", "bluetooth", "true")
    step("Bluetooth back on: the notice goes", lambda: wait_notified("Your hearing help is off", False))
    step("reconnect: answered and done", lambda: (press("reconnect", "Asked her phone to try the glasses again."), wait_log("Pretend glasses: connected again", 30)))

    def her_log():
        press("send_log", "Sent her log.")
        end = time.time() + SLOW / 1000
        while time.time() < end:
            if any("Bridge: Josh asked to turn the voice boost up" in l for l in TAB.state()["log"]):
                return
            time.sleep(2)
        raise TimeoutError("her log never came whole")

    step("her log arrives", her_log)

    # --- her screen --------------------------------------------------------------------------------------------
    tell("GLASSES", "--ez", "worn", "true")

    def look_answer(words):
        """See her screen, as the tab starts a look, and her phone's answer to it."""
        a = TAB.answer(TAB.do("look"))
        assert words in a["words"], a
        return a

    def helper_off():
        look_answer("turned off in her phone's Accessibility settings")
        # A look her phone can't start ends in the tab too.
        assert wait_for(lambda: not TAB.look(), 5), TAB.look()

    step("her screen: says so while the helper is off", helper_off)
    adb("shell", "settings", "put", "secure", "enabled_accessibility_services", HELPER_SERVICE)
    adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
    wait_helper()
    adb("shell", "am", "start", "-W", "-n", ABOUT)
    time.sleep(2)
    # Where the helper's Open Accessibility button is, found before the look (the UI dump suspends the helper), and
    # time for Android to bring the helper back afterwards.
    try:
        spot = spot_of("Open Accessibility")
    except Exception as e:  # noqa: BLE001
        spot = None
        print("no Open Accessibility button found:", e, flush=True)
    time.sleep(2)
    wait_helper()

    def shows(app, seconds=SLOW / 1000):
        """Until the tab's newest picture of her screen is of [app]."""
        if not wait_for(lambda: TAB.look().get("app") == app and (TAB.look().get("bytes") or 0) > 0, seconds):
            raise TimeoutError(f"no picture of {app}: {TAB.look()}")

    def looking():
        look_answer("Looking at her screen.")
        shows(HELPER)

    looked = step("her screen: a picture of it reaches Josh's Glasses", looking)
    step("her screen: her glasses tell her", lambda: wait_log("Pretend glasses said: Josh is looking at your phone screen, to help.", 30))
    check("her screen: her phone shows that Josh is looking", notified("Josh is looking at your screen"))
    if looked:
        TAB.do("save", OUT / "glasses-screen.jpg")

    def picture():
        return TAB.look().get("n") or 0

    seen = {}

    def settled(quiet=4, limit=40):
        """Until no new picture has come for [quiet] seconds, as Josh would look before he taps."""
        end = time.time() + limit
        last, since = picture(), time.time()
        while time.time() < end:
            time.sleep(1)
            now = picture()
            if now != last:
                last, since = now, time.time()
            elif time.time() - since >= quiet:
                return

    def tap_through():
        assert spot, "no Open Accessibility button to tap"
        fx, fy = spot
        settled()
        TAB.do("tap", fx, fy)
        wait_top("com.android.settings")
        shows("com.android.settings")
        # The picture of Settings once it has finished opening, not one from the way there.
        settled()
        shows("com.android.settings", 5)
        seen["settings"] = picture()

    step("her screen: a tap on the picture taps her screen", tap_through)

    def back():
        TAB.do("key", "back")
        wait_top(HELPER)
        shows(HELPER)

    step("her screen: Back", back)

    def stale_tap():
        # A tap made on the Settings picture, arriving after Back: her screen no longer looks that way.
        assert seen.get("settings"), "no Settings picture to tap on"
        look = TAB.look()["key"]
        fx, fy = spot
        a = answer_to(page, send_ask(page, "screen_tap", x=fx, y=fy, visit=look, frame=seen["settings"]))
        assert a.get("ok") is False and "changed before that arrived" in a["words"], a
        time.sleep(3)
        assert HELPER in on_top(), on_top()

    step("her screen: a tap meant for an older picture is not done", stale_tap)

    def opens_pages():
        for name, top in (("access", MAIN), ("notifications", "com.android.settings"), ("home", MAIN)):
            rest(20)
            a = answer_to(page, send_ask(page, "screen_open", text=name))
            assert a.get("ok") is True, (name, a)
            wait_top(top)
        a = answer_to(page, send_ask(page, "screen_open", text="elsewhere"))
        assert a.get("ok") is False, a

    step("her screen: the right page opens for him, and no other", opens_pages)
    rest(30)

    def stop_looking():
        TAB.do("stop")
        assert not TAB.look(), TAB.look()
        wait_log("Bridge: Josh's look at her screen ended.", 60)
        end = time.time() + 20
        while notified("Josh is looking at your screen") and time.time() < end:
            time.sleep(2)
        assert not notified("Josh is looking at your screen"), "the notice stayed"

    step("her screen: Stop looking ends it on her phone too", stop_looking)

    # Trouble goes out by itself, within a minute or so, with nothing pressed.
    tell("GLASSES", "--es", "keep", "refused", "--es", "focus", "off", "--ez", "worn", "true")

    def trouble():
        end = time.time() + 150
        while time.time() < end:
            nudge(page)
            if "The glasses refused it." in page.locator("#rows").inner_text():
                return
            time.sleep(10)
        raise TimeoutError("no trouble report in 150s")

    step("trouble is reported without asking", trouble)

    step("update when she has the latest", lambda: press("update", "She already has the latest, 9.0.0."))

    release("9.0.1")
    tell("GLASSES", "--es", "keep", "on", "--es", "focus", "on", "--ez", "worn", "true")
    step("update: answered", lambda: press("update", "Installing 9.0.1."))
    step("update: her glasses tell her first", lambda: wait_log("Pretend glasses said: Josh is updating your glasses app.", 30))

    def updated():
        end = time.time() + 180
        while time.time() < end:
            if version() == "9.0.1":
                return
            time.sleep(5)
        raise TimeoutError(f"still {version()} after 180s")

    step("the update installs itself, with no tap", updated)
    # The helper's first install asked her for a tap (the card, step 2), as a new app's always does; this update didn't.
    check("Android never asked for a tap", "wants a tap on her phone to install the update" not in logcat())

    def after_update():
        # The update restarted the app. On her phone the glasses service starts the bridge again; here, the test phone.
        time.sleep(20)
        tell("START")
        time.sleep(10)
        press("check", "Sent the latest.")
        TAB.rows_say("Super Twila 9.0.1")
        expect(page.locator("#rows")).to_contain_text("Super Twila 9.0.1", timeout=SLOW)

    step("after the update Josh's Glasses and his page hear 9.0.1, with the same pairing", after_update)

    # A release her phone refuses (here an older build, sold as 9.0.2: Android won't go back a version) shows on his
    # page, with why, as an update Samsung's Auto Blocker stopped would.
    shutil.copy(OLD, SERVE / "super-twila-9.0.2.apk")
    (SERVE / "super-twila-9.0.2.apk.sha256").write_text(hashlib.sha256(OLD.read_bytes()).hexdigest() + "  super-twila-9.0.2.apk\n")
    release("9.0.2")

    def refused_update():
        press("update", "Installing 9.0.2.")
        end = time.time() + 120
        while time.time() < end:
            time.sleep(10)
            press("check", "Sent the latest.")
            rows = TAB.rows()
            if "didn't install" in rows:
                print("    the Mom tab says:", rows[rows.find("Last install"):][:300], flush=True)
                return
        raise TimeoutError("the refused update never showed in Josh's Glasses")

    step("an update her phone refuses shows in Josh's Glasses, with why", refused_update)
    check("and her app is still 9.0.1", version() == "9.0.1", version())

    # --- calls by voice: "Super Twila, call Josh", placed with no AI, as her glasses' words reach Super Twila -----
    def contacts():
        add_contact("Josh Greene", [("2075550101", 2), ("2075550102", 1)], nickname="son")
        add_contact("Ruth Rossi", [("2075550111", 1), ("2075550112", 3)])
        add_contact("Mary Lane", [("2075550121", 2)])
        add_contact("Mary Hill", [("2075550131", 2)])
        names = adb("shell", "content", "query", "--uri", "content://com.android.contacts/contacts", "--projection", "display_name")
        assert all(n in names for n in ("Josh Greene", "Ruth Rossi", "Mary Lane", "Mary Hill")), names

    step("her contacts: Josh (mobile and home, nickname son), Ruth (home and work), two Marys", contacts)

    def call_josh():
        said = asked("Hey Meta, call Josh.")
        assert said.startswith("call calling: Calling Josh Greene."), said
        # The emulator has no Bluetooth: the words say the call is on the phone.
        assert "Hold your phone to your ear" in said, said
        assert last_phone_line() == "Phone: calling Josh Greene, mobile by voice", last_phone_line()
        assert going_out(), f"Android has no call going out: {call_report()}"

    step('"call Josh" calls his mobile at once, with no AI, and says the call is on the phone', call_josh)
    step("a second call while one is under way says so", lambda: assert_said(asked("call Mary Lane"), "call busy: You're already on a call."))
    hang_up()
    step("a name's first letters alone call no one", lambda: assert_said(asked("call Jos"), "call not_found: I couldn't find jos in your contacts."))
    step('"call Mary" asks which one', lambda: assert_said(asked("call Mary"), "call several_people: More than one contact matches mary: Mary Hill and Mary Lane. Which one?"))

    def ruth():
        said = asked("call Ruth")
        assert said.startswith("call several_numbers: Ruth Rossi has a") and "home" in said and "work" in said and said.endswith("Which one?"), said
        said = asked("call Ruth at work")
        assert said.startswith("call calling: Calling Ruth Rossi."), said
        assert last_phone_line() == "Phone: calling Ruth Rossi, work by voice", last_phone_line()
        assert going_out(), f"Android has no call going out: {call_report()}"

    step("two numbers and no main one: she's asked which, and \"at work\" calls that one", ruth)
    hang_up()

    def son():
        said = asked("Please call my son")
        assert said.startswith("call calling: Calling Josh Greene."), said
        assert last_phone_line() == "Phone: calling Josh Greene, mobile by voice", last_phone_line()
        assert going_out(), f"Android has no call going out: {call_report()}"

    step('"call my son" finds Josh by his nickname', son)
    hang_up()

    def wake_word():
        # Her glasses wake on "Super Twila", and the phone hears it first, spelled its own way.
        said = asked("Super Twyla, call my son.")
        assert said.startswith("call calling: Calling Josh Greene."), said
        assert last_phone_line() == "Phone: calling Josh Greene, mobile by voice", last_phone_line()
        assert going_out(), f"Android has no call going out: {call_report()}"

    step('after her own wake word, "Super Twila, call my son" still calls Josh', wake_word)
    hang_up()

    def ring_josh():
        said = asked("Hey Supertwila - Ring Josh")
        assert said.startswith("call calling: Calling Josh Greene."), said
        assert going_out(), f"Android has no call going out: {call_report()}"

    step('"Hey Supertwila - Ring Josh" calls him too', ring_josh)
    hang_up()

    def emergency():
        said = asked("call 911")
        assert said == "call emergency: I can't call 911 from your glasses. Please dial 911 on your phone.", said
        assert last_phone_line().startswith("Phone: 911 asked for; only the phone's dialer may call it"), last_phone_line()
        time.sleep(3)
        assert not calls_now(), f"a call went out: {call_report()}"

    step("911 is never dialled from the glasses: she's told to dial it on her phone", emergency)
    hang_up()
    adb("shell", "input", "keyevent", "KEYCODE_HOME", check_rc=False)

    def call_back():
        # A call from a number not in her contacts rings, and stops before she answers: a missed call.
        adb("emu", "gsm", "call", "2075550199")
        rang = wait_for(lambda: bool(calls_now()), 15)
        adb("emu", "gsm", "cancel", "2075550199", check_rc=False)
        if not wait_for(lambda: not calls_now(), 10):
            hang_up()
        assert rang, f"the pretend call never rang: {call_report()}"
        time.sleep(3)  # the call log is written once the call has ended
        said = asked("call them back")
        # A number with no contact is read digit by digit.
        assert said.startswith("call calling: Calling ") and "5 5 5 0 1 9 9." in said, said
        assert last_phone_line() == "Phone: calling 2075550199 by voice", last_phone_line()
        assert going_out(), f"Android has no call going out: {call_report()}"

    step('"call them back" returns the last missed call', call_back)
    hang_up()
    adb("shell", "input", "keyevent", "KEYCODE_HOME", check_rc=False)

    def trouble_on_page():
        # Her phone tells the page by itself: a change goes once it has held 20 seconds, 3 minutes after the last report.
        expect(page.locator("#rows")).to_contain_text("That contact has more than one number and none is the main one.", timeout=5 * 60_000)
        rows = page.locator("#rows").inner_text()
        assert "Ruth" not in rows and "Josh Greene" not in rows and "2075550" not in rows, rows

    step("his page shows the last voice call that didn't go, by what went wrong, never whom", trouble_on_page)

    def not_allowed():
        # Taking a permission away stops the app, as Android does; the test phone starts it again.
        adb("shell", "pm", "revoke", PKG, "android.permission.CALL_PHONE")
        time.sleep(3)
        assert_said(asked("call Josh"), "call no_calls: Super Twila isn't allowed to make calls yet. Josh can turn that on.")
        tell("START")
        # Android starts the app again by itself once the permission is gone, and its first report says calls aren't
        # allowed. The call that didn't go follows as any change does: once it has held 20 seconds, and 3 minutes after
        # the report before.
        expect(page.locator("#rows")).to_contain_text("Not allowed yet", timeout=2 * 60_000)
        expect(page.locator("#rows")).to_contain_text("Super Twila was not allowed to place calls.", timeout=5 * 60_000)
        rows = page.locator("#rows").inner_text()
        assert "Place and answer calls" in rows, rows

    step("calls not allowed: she hears who can fix it, and his page says what to turn on", not_allowed)
    adb("shell", "pm", "grant", PKG, "android.permission.CALL_PHONE", check_rc=False)

    # --- what she asks for most, as the AI does it for her: texts, missed calls, finding the phone, where she is, the
    # weather, her calendar. Which tool the AI picks, and what the camera sees, are not tried here.
    adb("shell", "cmd", "notification", "allow_listener", f"{PKG}/com.macedonga.visor.notify.MirrorListener", check_rc=False)

    def text_josh():
        told = tool("send_text", to="my son", text="I am fine")
        assert told.startswith('ok: Sent to Josh Greene, mobile: "I am fine".'), told

    step("a text to my son goes to Josh's mobile", text_josh)

    def his_text():
        adb("emu", "sms", "send", "2075550101", "Dinner at six")
        assert wait_for(lambda: "Dinner at six" in tool("messages"), 30), "the text never showed"
        for who in ("Josh", "my son"):
            told = tool("messages", **{"from": who})
            assert told.startswith("ok: ") and "Dinner at six" in told and "Josh Greene" in told, told
        assert re.search(r"\d:\d\d [AP]M", told), told
        told = tool("messages", **{"from": "Ruth"})
        assert told == "ok: No messages from Ruth found.", told

    step("his text back is read out by his name, asked for as Josh or my son", his_text)

    def missed():
        adb("emu", "gsm", "call", "2075550121")
        rang = wait_for(lambda: bool(calls_now()), 15)
        adb("emu", "gsm", "cancel", "2075550121", check_rc=False)
        if not wait_for(lambda: not calls_now(), 10):
            hang_up()
        assert rang, f"the pretend call never rang: {call_report()}"
        time.sleep(3)
        told = tool("recent_calls", missed=True)
        assert told.startswith("ok: missed call from Mary Lane") and re.search(r"today \d+:\d\d [AP]M", told), told
        assert_said(asked("call her back"), "call calling: Calling Mary Lane.")

    step("who called: Mary Lane, by name, and \"call her back\" calls her", missed)
    hang_up()
    adb("shell", "input", "keyevent", "KEYCODE_HOME", check_rc=False)

    def ring():
        told = tool("find_phone")
        assert told.startswith("ok: The phone rings for 30 seconds"), told
        time.sleep(2)
        told = tool("find_phone", stop=True)
        assert told == "ok: The phone stopped ringing.", told

    step("find my phone rings it, and stops when she says so", ring)

    adb("shell", "cmd", "location", "set-location-enabled", "true", check_rc=False)
    adb("shell", "pm", "grant", PKG, "android.permission.ACCESS_BACKGROUND_LOCATION", check_rc=False)

    def topsham():
        adb("emu", "geo", "fix", "-69.9759", "43.9276", check_rc=False)

    def where():
        topsham()
        told = tool("location", during=topsham)
        assert told.startswith("ok: ") and "43.92" in told, told

    step("where am I: the phone's own place", where)

    def weather():
        told = tool("weather", during=topsham)
        assert told.startswith("ok: "), told

    step("the weather where she is", weather)

    def town_weather():
        told = tool("weather", town="Topsham, Maine")
        assert told.startswith("ok: ") and "Topsham" in told, told

    step("the weather in Topsham, by name", town_weather)

    def calendar():
        cal = "'content://com.android.calendar/calendars?caller_is_syncadapter=true&account_name=test&account_type=LOCAL'"
        adb("shell", "content", "insert", "--uri", cal, "--bind", "account_name:s:test", "--bind", "account_type:s:LOCAL",
            "--bind", "name:s:test", "--bind", "calendar_displayName:s:test", "--bind", "calendar_access_level:i:700",
            "--bind", "ownerAccount:s:test", "--bind", "visible:i:1", "--bind", "sync_events:i:1")
        out = adb("shell", "content", "query", "--uri", "content://com.android.calendar/calendars", "--projection", "_id")
        which = max(int(i) for i in re.findall(r"_id=(\d+)", out))
        start = (int(time.time()) // 86400 + 1) * 86400 + 18 * 3600  # tomorrow, 6 PM where the test phone is (UTC)
        adb("shell", "content", "insert", "--uri", "content://com.android.calendar/events", "--bind", f"calendar_id:i:{which}",
            "--bind", "title:s:Dentist", "--bind", f"dtstart:l:{start * 1000}", "--bind", f"dtend:l:{(start + 3600) * 1000}",
            "--bind", "eventTimezone:s:UTC")
        told = tool("calendar", **{"from": 0, "days": 3})
        assert told.startswith("ok: ") and "Dentist" in told and re.search(r"[AP]M to \d+:\d\d [AP]M", told), told

    step("her calendar: tomorrow's dentist, in hours as she reads them", calendar)

    # --- a new Claude key from the Mom tab: tried with Claude on her phone, kept only if it works -----------------
    def wrong_key():
        assert TAB.do("aikey", "not a key") is None
        a = TAB.answer(TAB.do("aikey", "sk-ant-api03-" + "x" * 90))
        print("her phone on a made-up key:", a["words"], flush=True)
        assert a["ok"] is False and "Her key is unchanged." in a["words"], a
        TAB.rows_say("AI answers: Not set up")

    step("a made-up AI key: her phone tries it, refuses it, and keeps her key", wrong_key)

    def real_key():
        key = os.environ.get("ANTHROPIC_API_KEY", "")
        if not key:
            print("No ANTHROPIC_API_KEY: the real key check is skipped.", flush=True)
            return
        a = TAB.answer(TAB.do("aikey", key))
        assert a["ok"] is True and f"took the key ending {key[-4:]}" in a["words"], a
        TAB.rows_say("AI answers: Set up")
        assert key not in logcat(), "the key showed in her phone's log"

    step("a real AI key: her phone takes it, and the tab says AI answers are set up", real_key)
    TAB.close()

    # --- Josh's Glasses itself, on this phone: his page's Copy her code, shared to it, pairs the Mom tab ----------
    def app_pairs():
        adb("shell", "am", "start", "-W", "-a", "android.intent.action.SEND", "-t", "text/plain",
            "--es", "android.intent.extra.TEXT", code, "-n", GLASSES)
        # Josh's Glasses is a whole glasses app now: at its first start it asks the phone for its speech model, and
        # Google's offer to download it can come up over the app. He'd tap Download; the test phone says Cancel.
        end = time.time() + 30
        while time.time() < end:
            if "speech recognition offline" in screen():
                tap_text("Cancel", 5)
            elif tap_text("OK", 2):
                break
        else:
            raise AssertionError(texts())
        # Pairing asks her phone for a report at once.
        assert wait_for(lambda: "Last heard from her phone" in screen(), 60), texts()

    def app_button():
        said = "Pretend glasses said: Josh turned up the voice boost."
        before = logcat().count(said)
        assert seek("Everything else", 8) and tap_text("Everything else"), texts()
        assert seek("Voice boost +", 8), texts()
        assert tap_text("Voice boost +"), texts()
        assert wait_for(lambda: logcat().count(said) > before, 60), "her glasses never said it"
        end = time.time() + 60
        while time.time() < end:
            if seek("Voice boost up: Voice boost is now", 8):
                return
            time.sleep(3)
        raise AssertionError(f"no answer in what happened: {texts()}")

    if step("Josh's Glasses on the phone: her code shared from his page pairs the Mom tab", app_pairs):
        step("Josh's Glasses on the phone: a button reaches her phone, and her answer shows", app_button)
    adb("shell", "screencap", "-p", "/sdcard/mom-tab.png", check_rc=False)
    adb("pull", "/sdcard/mom-tab.png", str(OUT / "mom-tab.png"), check_rc=False)
    # The next checks start Josh's Glasses afresh, on its first tab.
    adb("shell", "am", "force-stop", "com.hectrvictorious.glasses", check_rc=False)
    adb("shell", "input", "keyevent", "KEYCODE_HOME", check_rc=False)

    page.screenshot(path=str(OUT / "page.png"), full_page=True)
    check("no page errors", not errors, "; ".join(errors))
    browser.close()

try:
    with urllib.request.urlopen("https://ntfy.sh/v1/account", timeout=20) as r:
        print("ntfy.sh after the run:", json.dumps(json.load(r).get("stats")), flush=True)
except Exception as e:  # noqa: BLE001
    print("ntfy.sh after the run: couldn't read it,", e, flush=True)

(OUT / "logcat.txt").write_text(adb("logcat", "-d", check_rc=False))
passed = sum(ok for _, ok in checks)
print(f"{passed}/{len(checks)} passed")
sys.exit(0 if passed == len(checks) else 1)
