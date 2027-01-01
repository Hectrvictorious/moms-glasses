"""Josh's Glasses on the test phone, end to end, with a pretend Visor and a pretend Landing.

The real app (a debug build of :rehearse, now Josh's Glasses) runs on the emulator. In place of Visor, the pretend
Visor (pretendvisor/) answers it over binder with the glasses kit's own server and FakeVisor, as Visor's kit service
does. In place of The Landing's relay and editions branch, this computer serves the made-up day of landing_check.py,
published by The Landing's real morning-pass tools, at 10.0.2.2 (the emulator's name for this computer). The test
links The Landing, turns on Connect to my glasses, says yes on Visor's consent screen, taps the Today card, calls
Claude's tools as the model would, puts a sermon on the Display and reads it aloud, puts the day's list in its own window
on the Display and checks a line off with the band, links a pretend boat app (boat_world.py) and puts the next boats on
the Display, opens both windows as their pages in the glasses' app list ask, and lets the morning pass collect the taps. Last, a newer release of the app on a pretend GitHub installs
itself: once from the notice's Install, and once while the glasses are away.

    LANDING=../the-landing OUT=testphone-out python3 testphone/glasses_e2e.py

Real glasses are still the test of what the Display itself draws and of Visor's own handling.
"""
import base64, datetime, functools, hashlib, html, http.server, json, os, re, shutil, socketserver, struct, subprocess, sys, tempfile
import threading, time, zlib
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from landing_check import ET, World, made_up_export, serve  # noqa: E402  the same pretend world as the desk check
from boat_world import Family, site as boat_site  # noqa: E402  and a pretend boat app

ROOT = Path(__file__).resolve().parent.parent
PKG = "com.hectrvictorious.glasses"
APP = f"{PKG}/com.hectrvictorious.rehearse.RehearseActivity"
SETUP = f"{PKG}/com.hectrvictorious.rehearse.TestGlassesReceiver"
EARS = f"{PKG}/com.hectrvictorious.rehearse.TestEarsReceiver"
VISOR = "com.macedonga.visor"
DRIVE = f"{VISOR}/com.hectrvictorious.pretendvisor.Drive"
BRIEFING = f"{VISOR}/com.hectrvictorious.pretendvisor.BriefingActivity"
MAIN = f"{PKG}/com.macedonga.visor.MainActivity"
UPDATES = f"{PKG}/com.macedonga.visor.testphone.TestPhoneReceiver"
# Where his app list pages live: the only site whose pages open his windows.
PAGES = "https://hectrvictorious.github.io"
# The app as built for the test phone (9.0.0, on the phone) and the newer one its pretend GitHub offers.
OLD_APK = Path(os.environ.get("OLD_GLASSES", ROOT / "out" / "glasses.apk"))
NEW_APK = Path(os.environ.get("NEW_GLASSES", ROOT / "out" / "joshs-glasses-9.0.1.apk"))
LANDING = Path(os.environ.get("LANDING", ROOT / "the-landing")).resolve()
OUT = Path(os.environ.get("OUT", ROOT / "testphone-out"))
OUT.mkdir(parents=True, exist_ok=True)

SERMON = ("The Neighbor on the Road\n\nA made-up manuscript for the test phone. A lawyer asked who his neighbor was, "
          "and Jesus told him a story.\n\nThe one who stopped on the road and showed mercy was the neighbor. Go and do "
          "likewise.")

checks = []


def check(name, ok, detail=""):
    checks.append((name, bool(ok)))
    print(("PASS " if ok else "FAIL ") + name + (f"  ({detail})" if detail and not ok else ""), flush=True)
    return ok


def adb(*args, check_rc=True, timeout=120):
    r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout)
    if check_rc and r.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)}: {r.stderr.strip() or r.stdout.strip()}")
    return r.stdout


def log(tag):
    return adb("logcat", "-d", "-s", f"{tag}:I", check_rc=False)


def wait_log(tag, pattern, seconds=30, after=0):
    """The newest match of [pattern] in [tag]'s lines, among lines after the first [after]."""
    end = time.time() + seconds
    while time.time() < end:
        lines = log(tag).splitlines()[after:]
        found = [m for m in (re.search(pattern, line) for line in lines) if m]
        if found:
            return found[-1]
        time.sleep(0.5)
    return None


def mark(tag):
    return len(log(tag).splitlines())


def broadcast(component, action, *extra):
    out = adb("shell", "am", "broadcast", "-n", component, "-a", action, *extra)
    if "Broadcast completed" not in out:
        raise RuntimeError(f"{component} didn't take {action}: {out.strip()}")


def b64(text):
    return base64.b64encode(text.encode()).decode()


def pretend(name):
    """A file the pretend Visor wrote, read as JSON."""
    r = subprocess.run(["adb", "exec-out", "run-as", VISOR, "cat", f"files/{name}"], capture_output=True, timeout=60)
    try:
        return json.loads(r.stdout.decode())
    except ValueError:
        return None


def state():
    broadcast(DRIVE, "test.STATE")
    time.sleep(0.5)
    return pretend("state.json") or {}


def call(tool, **args):
    """Claude calling one of the app's tools, as Visor passes the call on."""
    old = pretend("answer.json")
    broadcast(DRIVE, "test.CALL", "--es", "tool", tool, "--es", "b64", b64(json.dumps(args)))
    end = time.time() + 15
    while time.time() < end:
        a = pretend("answer.json")
        if a and a != old and a.get("tool") == tool:
            return a
        time.sleep(0.5)
    return {}


def window(ok, seconds):
    """The app's own window on the pretend Display (its texts and colours, top to bottom), once [ok] holds of it."""
    end = time.time() + seconds
    w = state().get("layout")
    while time.time() < end and not ok(w):
        time.sleep(0.5)
        w = state().get("layout")
    return w


def amber(lines):
    """The line he is on: the amber one."""
    return next((l.get("text") for l in (lines or []) if l.get("color") == "#F2A541"), None)


def hear(text):
    """He reads [text] aloud: the Display's guess grows two words at a time, then the sentence is final."""
    words = text.split()
    for k in range(2, len(words), 2):
        broadcast(DRIVE, "test.SAY", "--es", "b64", b64(" ".join(words[:k])), "--ez", "partial", "true")
    broadcast(DRIVE, "test.SAY", "--es", "b64", b64(text), "--ez", "partial", "false")


def card_text(card):
    """Every text on a card, face and detail, in order."""
    out = []

    def walk(node):
        if isinstance(node, dict):
            if isinstance(node.get("text"), str):
                out.append(node["text"])
            for v in node.values():
                walk(v)
        elif isinstance(node, list):
            for v in node:
                walk(v)
    walk(card)
    return out


def row_id(card, title):
    """The id of the detail's box whose texts include [title]: what a tap on that line sends."""
    def walk(node):
        if isinstance(node, dict):
            if node.get("id") and title in card_text(node):
                return node["id"]
            for v in node.values():
                hit = walk(v)
                if hit:
                    return hit
        elif isinstance(node, list):
            for v in node:
                hit = walk(v)
                if hit:
                    return hit
        return None
    return walk(card.get("detail"))


def to_go(card):
    for t in card_text(card):
        m = re.match(r"^(\d+) to go$", t)
        if m:
            return int(m.group(1))
    return None


def screen():
    adb("shell", "uiautomator", "dump", "/sdcard/glasses.xml", check_rc=False)
    return adb("shell", "cat", "/sdcard/glasses.xml", check_rc=False)


def bounds(xml, attr, value):
    m = re.search(attr + r'="' + re.escape(value) + r'"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if not m:
        return None
    x1, y1, x2, y2 = map(int, m.groups())
    return (x1 + x2) // 2, (y1 + y2) // 2


def tap(attr, value, seconds=15):
    end = time.time() + seconds
    while time.time() < end:
        at = bounds(screen(), attr, value)
        if at:
            adb("shell", "input", "tap", str(at[0]), str(at[1]))
            return True
        time.sleep(1)
    return False


def shows(text, seconds=30):
    end = time.time() + seconds
    while time.time() < end:
        if f'text="{text}"' in screen():
            return True
        time.sleep(1)
    return False


_size = []


def size():
    """The screen's width and height in pixels (the test phone's is small: a list soon runs off it)."""
    if not _size:
        found = re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size", check_rc=False))
        _size.extend(map(int, found[-1]) if found else (1080, 2400))  # an override size, when set, comes last
    return _size


def swipe(down):
    """One swipe on a list: [down] brings up what's below, otherwise what's above."""
    w, h = size()
    a, b = int(h * 0.7), int(h * 0.35)
    if not down:
        a, b = b, a
    adb("shell", "input", "swipe", str(w // 2), str(a), str(w // 2), str(b), "400")
    time.sleep(1)


def seek(text, swipes=8):
    """Scrolls until [text] is on screen, down and then back up, as a person would: a long list only draws what shows."""
    for down in (True, False):
        for i in range(swipes + 1):
            if f'text="{text}"' in screen():
                return True
            if i < swipes:
                swipe(down)
    return False


def seek_where(ok, swipes=8):
    """Scrolls, down and then back up, until a text on screen satisfies [ok]; that text, or None."""
    for down in (True, False):
        for i in range(swipes + 1):
            hit = next((x for x in all_texts() if ok(x)), None)
            if hit is not None:
                return hit
            if i < swipes:
                swipe(down)
    return None


def texts():
    """The words on screen, for a failure's report."""
    return all_texts()[:40]


def all_texts():
    """Every text on screen, top to bottom."""
    return [html.unescape(t) for t in re.findall(r' text="([^"]*)"', screen()) if t]


def text_after(label, nudges=2):
    """The text on screen right after [label]. When [label] is at the bottom edge, what follows it may be cut off: a
    short swipe brings it up."""
    for i in range(nudges + 1):
        t = all_texts()
        if label in t and t.index(label) + 1 < len(t):
            return t[t.index(label) + 1]
        if i < nudges:
            w, h = size()
            adb("shell", "input", "swipe", str(w // 2), str(int(h * 0.6)), str(w // 2), str(int(h * 0.45)), "400")
            time.sleep(1)
    return None


def screenshot(name):
    with open(OUT / name, "wb") as f:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=f, timeout=60)


def crashed():
    return "FATAL EXCEPTION" in adb("logcat", "-d", "-b", "crash", check_rc=False)


def tap_where(ok, seconds=10):
    """Taps the first text on screen that satisfies [ok]; False when none shows."""
    end = time.time() + seconds
    while time.time() < end:
        for m in re.finditer(r' text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', screen()):
            if ok(html.unescape(m.group(1))):
                x1, y1, x2, y2 = map(int, m.groups()[1:])
                adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
                return True
        time.sleep(1)
    return False


def on_top():
    """The activity the phone shows."""
    out = adb("shell", "dumpsys", "activity", "activities", check_rc=False)
    m = re.search(r"(?:topResumedActivity|mResumedActivity|ResumedActivity)[:=].*? ([\w.]+/[\w.$]+)", out)
    return m.group(1) if m else ""


def version():
    m = re.search(r"versionName=(\S+)", adb("shell", "dumpsys", "package", PKG))
    return m.group(1) if m else None


def becomes(v, seconds):
    end = time.time() + seconds
    while time.time() < end and version() != v:
        time.sleep(3)
    return version() == v


def notice(text, seconds=30):
    """Whether a notification on the phone says [text], within [seconds]."""
    end = time.time() + seconds
    while True:
        if text in adb("shell", "dumpsys", "notification", "--noredact", check_rc=False):
            return True
        if time.time() > end:
            return False
        time.sleep(1)


def installs_allowed():
    return "allow" in adb("shell", "appops", "get", PKG, "REQUEST_INSTALL_PACKAGES", check_rc=False).lower()


class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a):
        pass


class Server(socketserver.ThreadingMixIn, socketserver.TCPServer):
    allow_reuse_address = True
    daemon_threads = True


def pretend_github(where):
    """GitHub's list of releases, newest first, as the app reads it: a draft of his, one of Super Twila's, then his
    9.0.1 with its APK and sum. Served to the phone at 10.0.2.2; the address it is served at."""
    github = Server(("127.0.0.1", 0), functools.partial(Quiet, directory=str(where)))
    threading.Thread(target=github.serve_forever, daemon=True).start()
    base = f"http://10.0.2.2:{github.server_address[1]}"
    apk = "joshs-glasses-9.0.1.apk"
    shutil.copy(NEW_APK, where / apk)
    (where / f"{apk}.sha256").write_text(hashlib.sha256(NEW_APK.read_bytes()).hexdigest() + f"  {apk}\n")

    def asset(n):
        return {"name": n, "browser_download_url": f"{base}/{n}"}

    (where / "releases.json").write_text(json.dumps([
        {"tag_name": "glasses-v9.0.2", "draft": True, "html_url": base, "assets": []},
        {"tag_name": "v9.0.5", "draft": False, "html_url": base, "assets": [asset("super-twila-9.0.5.apk")]},
        {"tag_name": "glasses-v9.0.1", "draft": False, "prerelease": True, "html_url": base, "assets": [asset(apk), asset(f"{apk}.sha256")]},
    ]))
    return github, base


def main():
    work = Path(tempfile.mkdtemp(prefix="glasses-e2e-"))
    export, sim = work / "export", work / "sim"
    sim.mkdir()
    today = datetime.datetime.now(ET).date().isoformat()
    made_up_export(str(export), today)
    key = base64.urlsafe_b64encode(os.urandom(32)).decode().rstrip("=")
    keyf = work / "key.txt"
    keyf.write_text(key)

    world = World(str(LANDING / "site"), str(sim))
    httpd, base = serve(world)
    port = httpd.server_address[1]
    phone = f"http://10.0.2.2:{port}/"

    def agent(cmd, out_dir, *extra):
        r = subprocess.run([sys.executable, str(LANDING / "tools" / "landing_sync.py"), cmd, "--export", str(export),
                            "--key-file", str(keyf), "--out", str(out_dir), "--relay", base + "relay/", "--site", base + "site/", *extra],
                           capture_output=True, text=True, timeout=600)
        lines = r.stdout.strip().splitlines()
        if not lines:
            raise SystemExit(f"the morning pass printed nothing ({cmd}): {r.stderr.strip()[-800:]}")
        return json.loads(lines[-1])

    def posts():
        with world.lock:
            return sum(len(v) for v in world.topics.values())

    # The morning pass publishes the made-up day.
    res = agent("publish", work / "edition-1", "--via", "relay")
    check("the morning pass publishes the made-up day", res.get("ok") is True, json.dumps(res)[:300])
    world.edition = (work / "edition-1" / "edition.json").read_bytes()
    published = posts()

    adb("logcat", "-c", check_rc=False)
    adb("logcat", "-b", "crash", "-c", check_rc=False)

    # Both apps opened once, as a person does after installing: Android holds back broadcasts from an app never opened.
    adb("shell", "am", "start", "-W", "-n", BRIEFING)
    time.sleep(2)
    adb("shell", "am", "start", "-W", "-n", APP)
    time.sleep(2)
    if shows("‹ Shelf", 3):  # the sermon reader, left open by rehearse_e2e.py
        tap("text", "‹ Shelf")
    tap("text", "Today")

    # 1. The Landing, linked from its link.
    broadcast(SETUP, "test.ENDS", "--es", "edition", phone + "edition.json", "--es", "relay", phone + "relay/",
              "--es", "archive", phone + "site/data/sync.json")
    broadcast(SETUP, "test.LINK", "--es", "b64", b64(f"https://hectrvictorious.github.io/the-landing/#join={key}"))
    check("The Landing links from the link its app copies", wait_log("Glasses", r"test: linked", 15) is not None)
    print(f"the test phone's screen: {size()[0]}x{size()[1]}", flush=True)
    check("today's list shows on the phone, the one thing and the reminders first",
          shows("Draft Sunday's sermon outline", 45) and seek("Call the plumbing supply about the faucet"), texts())
    screenshot("glasses-today.png")
    check("and the day's list below them", seek("Walk the dog"), texts())

    # 2. A tap on the phone's list goes to The Landing, sealed.
    before = posts()
    seek("Keyboard practice") and tap("text", "Keyboard practice")
    end = time.time() + 20
    while posts() < before + 2 and time.time() < end:
        time.sleep(0.5)
    check("a tap on the phone's list sends the line and the habit it builds", posts() == before + 2, f"{posts() - before} sent")

    # 3. Connect to my glasses: the pretend Visor binds; nothing is allowed yet.
    tap("text", "Glasses")
    time.sleep(1)
    screenshot("glasses-tab-before.png")
    at = mark("Glasses")
    switched = seek("Connect to my glasses") and tap("text", "Connect to my glasses")
    opened = wait_log("Glasses", r"visor open: scopes (.*), card (\w+), tools (\w+)", 45, at)
    check("Connect to my glasses reaches Visor", switched and opened is not None, f"switch={switched} {texts()}")
    check("before Visor's yes, no card and no tools", opened is not None and opened.group(2) == "false" and opened.group(3) == "false",
          opened.group(0) if opened else "")

    # 4. Visor's consent screen says yes; the app connects again with the Display and Claude.
    at = mark("Glasses")
    asked = seek("Allow the Display and Claude") and tap("text", "Allow the Display and Claude")
    opened = wait_log("Glasses", r"visor open: scopes (.*), card (\w+), tools (\w+)", 45, at)
    check("after Visor's yes, the card and the tools are on", asked and opened is not None and opened.group(2) == "true" and opened.group(3) == "true",
          opened.group(0) if opened else f"asked={asked} {texts()}")
    time.sleep(2)
    screenshot("glasses-tab-on.png")

    # 5. The Today card on the Briefing, and a tap on one of its lines.
    s = {}
    end = time.time() + 20
    while time.time() < end:
        s = state()
        if s.get("cards"):
            break
        time.sleep(1)
    cards = s.get("cards") or []
    card = cards[0] if cards else {}
    check("the Today card is on the Briefing", card.get("id") == "landing-today" and card.get("name") == "The Landing", json.dumps(card)[:200])
    left = to_go(card)
    check("the card counts what's left", left is not None, " | ".join(card_text(card))[:300])
    # Seventeen inside the glasses app: the Claude app and Duet on the phone, and the phone's own screen on the Display.
    check("Claude has the seventeen tools", s.get("tools") == ["landing_today", "landing_check_off", "landing_add", "landing_show", "landing_close",
                                                            "sermon_show", "sermon_close", "boat_times", "boat_show", "boat_close", "text_show", "picture_show", "screen_clear",
                                                            "phone_claude", "phone_duet", "phone_screen_show", "phone_screen_close"], str(s.get("tools")))
    walk = row_id(card, "Walk the dog")
    check("the card's detail has a tap for each line", walk is not None and walk.startswith("d-"))
    before = posts()
    at = mark("Glasses")
    broadcast(DRIVE, "test.CLICK", "--es", "card", "landing-today", "--es", "id", walk or "none")
    check("a tap on the card checks the line off", wait_log("Glasses", r"ticked i/t2", 15, at) is not None)
    end = time.time() + 20
    after = None
    while time.time() < end:
        after = to_go((state().get("cards") or [{}])[0])
        if left is not None and after == left - 1:
            break
        time.sleep(1)
    check("and the card shows one fewer to go", left is not None and after == left - 1, f"{left} then {after}")
    check("and the tap went to The Landing", posts() > before)

    # 6. Claude's tools, called as the model calls them.
    a = call("landing_check_off", item="the plumbing supply")
    check("check off by Claude", a.get("answered") and not a.get("error") and (a.get("text") or "").startswith('Checked off "Call the plumbing supply about the faucet".'),
          (a.get("text") or "") or json.dumps(a))
    a = call("landing_check_off", item="plumbing")
    check("checking it off twice says it's done already", a.get("text") == '"Call the plumbing supply about the faucet" is already checked off.', (a.get("text") or ""))
    a = call("landing_today")
    check("today's list for Claude", a.get("answered") and not a.get("error") and "Left (" in (a.get("text") or "") and "Walk the dog" in (a.get("text") or ""), (a.get("text") or "")[:300])
    (OUT / "glasses-claude-reads-today.txt").write_text((a.get("text") or ""))
    a = call("landing_add", text="call Sam about the youth retreat")
    check("add to The Landing by Claude", a.get("answered") and not a.get("error") and (a.get("text") or "").startswith('Sent to The Landing: "call Sam about the youth retreat".'), (a.get("text") or ""))
    a = call("landing_check_off", item="zebra")
    check("a line that isn't there is an error that lists the lines", a.get("error") is True and "The lines are:" in (a.get("text") or ""), (a.get("text") or ""))

    # 7. A sermon on the Display, in the app's own window, kept at his place by the app's own follower; and by Claude.
    broadcast(EARS, "test.OPEN", "--es", "b64", b64(SERMON))
    check("the manuscript opens in the reader", wait_log("Rehearse", r"opened The Neighbor on the Road", 15) is not None)
    shown = shows("On glasses", 15) and tap("text", "On glasses")
    lines = window(lambda w: amber(w) is not None, 15)
    check("On glasses puts it on the Display in the app's own window, its first line in amber",
          shown and amber(lines) == "The Neighbor on the Road" and len(lines) == 6 and state().get("prompter") is None,
          f"tapped={shown} window={lines} {texts() if not shown else ''}")
    screenshot("glasses-reader.png")
    end = time.time() + 15
    while time.time() < end and not (state().get("listening") or 0) > 0:
        time.sleep(0.5)
    check("and the Display listens for him", (state().get("listening") or 0) > 0)
    hear("The Neighbor on the Road. A made-up manuscript for the test phone.")
    lines = window(lambda w: amber(w) == "test phone. A lawyer asked who", 15)
    check("his voice moves it on, a line at a time, the line said dimmed",
          amber(lines) == "test phone. A lawyer asked who" and any(l.get("text") == "A made-up manuscript for the" and l.get("color") == "#7A808A" for l in lines),
          str(lines))
    broadcast(DRIVE, "test.INPUT", "--es", "source", "band", "--es", "action", "nav_down")
    lines = window(lambda w: amber(w) == "his neighbor was,", 10)
    check("a swipe on the band moves it a line", amber(lines) == "his neighbor was,", str(lines))
    broadcast(DRIVE, "test.INPUT", "--es", "source", "touchpad", "--es", "action", "nav_up")
    lines = window(lambda w: amber(w) == "test phone. A lawyer asked who", 10)
    check("a swipe back on the touchpad moves it back", amber(lines) == "test phone. A lawyer asked who", str(lines))
    broadcast(DRIVE, "test.BACK")
    gone = window(lambda w: w is None, 10) is None
    check("back on the glasses closes it, and the reader's button says so", gone and shows("On glasses", 10), f"gone={gone} {texts()}")
    a = call("sermon_show", title="neighbor")
    lines = window(lambda w: amber(w) == "test phone. A lawyer asked who", 10)
    check("Claude puts it back on by its title, where he was", a.get("answered") and not a.get("error") and amber(lines) == "test phone. A lawyer asked who",
          f"{a.get('text')} {lines}")
    a = call("sermon_close")
    check("Claude takes it off", a.get("answered") and not a.get("error") and window(lambda w: w is None, 10) is None, (a.get("text") or ""))
    a = call("sermon_show", title="neighbor")
    lines = window(lambda w: amber(w) is not None, 10)
    check("and on again after that, from the top", a.get("answered") and not a.get("error") and amber(lines) == "The Neighbor on the Road",
          f"{a.get('text')} {lines}")
    call("sermon_close")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")

    # 8. The day's list in its own window on the Display: a swipe on the band moves, a pinch checks a line off.
    adb("shell", "am", "start", "-W", "-n", APP)
    time.sleep(1)
    if shows("‹ Shelf", 3):
        tap("text", "‹ Shelf")
    tap("text", "Today")
    at = mark("Glasses")
    shown = seek("On glasses") and tap("text", "On glasses")
    lines = window(lambda w: amber(w) is not None, 15)
    said = [l.get("text") or "" for l in (lines or [])]
    left = next((int(m.group(1)) for m in (re.match(r"^(\d+) to go · 1 of \d+$", t) for t in said) if m), None)
    check("On glasses on the Today tab puts the list on the Display, on the first line not done, in amber",
          shown and amber(lines) == "Draft Sunday's sermon outline" and (said or [""])[0].startswith("Today, ") and left is not None,
          f"tapped={shown} window={lines} {texts() if not shown else ''}")
    screenshot("glasses-list.png")

    def hint(lines):
        """What the line he's on says under it: what a pinch does there."""
        texts_ = [l.get("text") for l in (lines or [])]
        i = next((k for k, l in enumerate(lines or []) if l.get("color") == "#F2A541"), None)
        return texts_[i + 1] if i is not None and i + 1 < len(texts_) else None

    check("the line he's on says a pinch checks it off", hint(lines) == "The one thing · 1:00 PM · Pinch to check off", str(lines))
    before = posts()
    broadcast(DRIVE, "test.INPUT", "--es", "source", "band", "--es", "action", "select")
    lines = window(lambda w: hint(w) == "The one thing · 1:00 PM · Done · pinch to undo", 10)
    ticked = wait_log("Glasses", r"landing window: checked off i/t3", 10, at)
    check("a pinch checks it off, and the window says so", ticked is not None and hint(lines) == "The one thing · 1:00 PM · Done · pinch to undo" and
          any(re.match(rf"^{left - 1 if left else 0} to go · 1 of \d+$", l.get("text") or "") for l in (lines or [])), str(lines))
    end = time.time() + 20
    while posts() == before and time.time() < end:
        time.sleep(0.5)
    check("and the tap goes to The Landing", posts() > before, f"{posts() - before} sent")
    broadcast(DRIVE, "test.INPUT", "--es", "source", "band", "--es", "action", "nav_down")
    lines = window(lambda w: amber(w) == "Return the library books", 10)
    check("a swipe on the band moves to the next line", amber(lines) == "Return the library books" and hint(lines) == "Reminder · Pinch to check off", str(lines))
    broadcast(DRIVE, "test.INPUT", "--es", "source", "touchpad", "--es", "action", "nav_up")
    lines = window(lambda w: amber(w) == "Draft Sunday's sermon outline", 10)
    check("a swipe back on the touchpad moves back", amber(lines) == "Draft Sunday's sermon outline", str(lines))
    time.sleep(1)  # two pinches this close would be one pinch heard twice
    broadcast(DRIVE, "test.INPUT", "--es", "source", "touchpad", "--es", "action", "select")
    lines = window(lambda w: hint(w) == "The one thing · 1:00 PM · Pinch to check off", 10)
    check("a pinch again puts it back", hint(lines) == "The one thing · 1:00 PM · Pinch to check off" and
          wait_log("Glasses", r"landing window: put back i/t3", 10, at) is not None, str(lines))
    broadcast(DRIVE, "test.BACK")
    gone = window(lambda w: w is None, 10) is None
    check("back on the glasses closes it, and the Today tab's button says so", gone and shows("On glasses", 10), f"gone={gone} {texts()}")
    a = call("landing_show")
    lines = window(lambda w: amber(w) is not None, 10)
    check("Claude opens it", a.get("answered") and not a.get("error") and (a.get("text") or "").startswith("His Landing list is on the Display now")
          and amber(lines) == "Draft Sunday's sermon outline", f"{a.get('text')} {lines}")
    check("and the Today tab's button says it's on", shows("Off glasses", 10), str(texts()))
    a = call("landing_close")
    check("Claude closes it", a.get("answered") and not a.get("error") and window(lambda w: w is None, 10) is None, (a.get("text") or ""))

    # 8b. From the glasses' app list: the Landing's page there asks the phone for the window (on the Display, through
    #     its Bluetooth scans; here the test phone hands the ask over). Back in front right after back, the page doesn't
    #     reopen it, and no other site's page opens anything.
    at = mark("Visor")
    broadcast(UPDATES, "test.WEB_LAUNCH", "--es", "origin", PAGES, "--es", "window", "landing")
    lines = window(lambda w: amber(w) is not None, 10)
    check("Landing in the glasses' app list opens the list's window", amber(lines) == "Draft Sunday's sermon outline" and
          wait_log("Visor", r"Test phone: web launch landing: ok=true, Your Landing list is open\.", 10, at) is not None, f"{lines} {log('Visor')[-800:]}")
    broadcast(DRIVE, "test.BACK")
    gone = window(lambda w: w is None, 10) is None
    broadcast(UPDATES, "test.WEB_LAUNCH", "--es", "origin", PAGES, "--es", "window", "landing", "--ez", "again", "true")
    check("its page, back in front right after back, doesn't reopen it", gone and
          wait_log("Visor", r"Test phone: web launch landing: ok=false, closed", 10, at) is not None and window(lambda w: w is not None, 3) is None,
          log("Visor")[-800:])
    broadcast(UPDATES, "test.WEB_LAUNCH", "--es", "origin", "https://example.com", "--es", "window", "landing")
    check("another site's page opens nothing", wait_log("Visor", r"Test phone: web launch landing: ok=false, Only Josh's own pages", 10, at) is not None
          and window(lambda w: w is not None, 3) is None, log("Visor")[-800:])

    # 9. The boat app: its timetable and weather, and with its family link the car reservations and his planned trip; in
    #    its own window on the Display, a swipe for the later boats; and for Claude.
    fam = Family()
    now = datetime.datetime.now(ET)
    ms = int(now.timestamp() * 1000)
    boat_dir = str(sim / "boat")
    saved = [fam.seal("b", {"boat": "philbrook", "src": "auto", "sure": True, "at": ms}, ms)]
    boat_site(boat_dir, now, fam, saved)
    broadcast(SETUP, "test.BOAT_ENDS", "--es", "site", phone + "sim/boat/", "--es", "relay", phone + "relay/sibphone")
    adb("shell", "am", "start", "-W", "-n", APP)
    time.sleep(1)
    if shows("‹ Shelf", 3):
        tap("text", "‹ Shelf")
    tap("text", "Boat")
    check("the Boat tab shows the next boat each way", shows("Swan's Island Boat", 20) and shows("From Swan's Island", 20) and seek("From Bass Harbor"), texts())
    # Both lines from one look at the screen: "in 49m" can be "in 48m" by the next. The second may need bringing up.
    bh, when = "", ""
    for i in range(4):
        t = all_texts()
        at = t.index("From Bass Harbor") if "From Bass Harbor" in t else len(t)
        bh, when = (t[at + 1:at + 3] + ["", ""])[:2]
        if " kt" in when:
            break
        if i < 3:
            w, h = size()
            adb("shell", "input", "swipe", str(w // 2), str(int(h * 0.6)), str(w // 2), str(int(h * 0.45)), "400")
            time.sleep(1)
    m = re.match(r"^(\d{1,2}):(\d\d) ([AP]M)( · in .+| tomorrow| [A-Z][a-z]+day)$", bh)
    check("the next boat from Bass Harbor says when it goes", m is not None, bh)
    check("and the ride the site's forecast gives it", "NW 9 kt, gusts 14" in when, when)
    check("and the notice on 511", seek("New England 511, Bass Harbor to Swans Island: The 3:00 PM is running 30 minutes late (made up)."), texts())
    check("before the family link, the tab says how to link it", seek("Link your boat app") and seek("Paste the link"), texts())
    # The day's car reservations on that boat and a trip he planned on it, sealed with the family key in the saved copy.
    if m:
        t = int(m.group(1)) % 12 * 60 + int(m.group(2)) + (720 if m.group(3) == "PM" else 0)
        day = now.date() + datetime.timedelta(days=0 if " in " in m.group(4) else 1 if m.group(4) == " tomorrow" else 2)
        saved += [
            fam.seal("x", {"date": day.isoformat(), "src": "auto", "at": ms, "rows": [{"sec": "bh", "t": t, "to": "si", "truck": 25, "cars": 2}]}, ms),
            fam.seal("t", {"tid": "phone1", "date": day.isoformat(), "from": "bh", "t": t, "who": "Josh", "car": True, "at": ms}, ms),
        ]
        boat_site(boat_dir, now, fam, saved)
    at = mark("Glasses")
    broadcast(SETUP, "test.BOAT_LINK", "--es", "b64", b64("Tap this to link your Swan’s Island Boat app with mine, so planned trips show up on both phones: " + fam.link))
    check("the boat app links from the family link its Info tab sends", wait_log("Glasses", r"test: boat linked", 15, at) is not None)

    end, cars = time.time() + 30, None
    while time.time() < end and cars is None:
        cars = seek_where(lambda x: x.startswith("2/4 cars") and x.endswith("Planned · Josh"), 3)
    check("with it, the car reservations and his trip on that boat", cars is not None, texts())
    check("and the boat on the run", seek_where(lambda x: x.endswith(" · the Philbrook")) is not None, texts())
    screenshot("glasses-boat.png")
    shown = seek("On glasses") and tap("text", "On glasses")

    def boat_lines(w):
        return [l.get("text") or "" for l in (w or [])]

    lines = window(lambda w: boat_lines(w)[:1] == ["Swan's Island Boat"] and any(x.startswith("2/4 cars") for x in boat_lines(w)), 15)
    said = boat_lines(lines)
    gone_at = f"{m.group(1)}:{m.group(2)} {m.group(3)}" if m else "?"
    check("On glasses on the Boat tab puts the next boat each way on the Display, the times in amber, the cars on the boat",
          shown and said[:1] == ["Swan's Island Boat"] and len([l for l in lines or [] if l.get("color") == "#F2A541"]) == 2 and
          any(x.startswith(gone_at) for x in said) and any(x.startswith("2/4 cars") and x.endswith("Planned · Josh") for x in said),
          f"tapped={shown} window={lines}")
    broadcast(DRIVE, "test.INPUT", "--es", "source", "band", "--es", "action", "nav_down")
    lines = window(lambda w: "Later boats · swipe back for the next" in boat_lines(w), 10)
    check("a swipe on the band shows the boats after those", "Later boats · swipe back for the next" in boat_lines(lines) and
          not any(x.startswith("2/4 cars") for x in boat_lines(lines)), str(lines))
    broadcast(DRIVE, "test.INPUT", "--es", "source", "touchpad", "--es", "action", "nav_up")
    lines = window(lambda w: any(x.startswith("2/4 cars") for x in boat_lines(w)), 10)
    check("a swipe back on the touchpad, the next ones again", any(x.startswith("2/4 cars") for x in boat_lines(lines)), str(lines))
    broadcast(DRIVE, "test.BACK")
    gone = window(lambda w: w is None, 10) is None
    check("back on the glasses closes it, and the Boat tab's button says so", gone and seek("On glasses"), f"gone={gone} {texts()}")
    a = call("boat_times")
    t_ = a.get("text") or ""
    check("Claude reads the next boats, the car reservations and his trip", a.get("answered") and not a.get("error") and
          f"Next from Bass Harbor: the {gone_at}" in t_ and "2 of 4 car reservations taken" in t_ and "Planned · Josh." in t_ and
          "The boat running: the Philbrook." in t_, t_[:600])
    (OUT / "glasses-claude-reads-the-boat.txt").write_text(t_)
    a = call("boat_show")
    lines = window(lambda w: boat_lines(w)[:1] == ["Swan's Island Boat"], 10)
    check("Claude opens the boat on the Display", a.get("answered") and not a.get("error") and boat_lines(lines)[:1] == ["Swan's Island Boat"],
          f"{a.get('text')} {lines}")
    check("and the Boat tab's button says it's on", seek("Off glasses"), str(texts()))
    a = call("boat_close")
    check("Claude closes it", a.get("answered") and not a.get("error") and window(lambda w: w is None, 10) is None, (a.get("text") or ""))
    # Claude's own words: a few large, more of them in pages he swipes through; another window makes way for them.
    a = call("boat_show")
    window(lambda w: boat_lines(w)[:1] == ["Swan's Island Boat"], 10)
    a = call("text_show", text="Para: Mi Amor", title="To: My Love, in Spanish")
    lines = window(lambda w: "Para: Mi Amor" in boat_lines(w), 10)
    check("Claude puts words on the Display, in place of the boat", a.get("answered") and not a.get("error") and
          boat_lines(lines) == ["To: My Love, in Spanish", "Para: Mi Amor"], f"{a.get('text')} {lines}")
    a = call("text_show", text="\n".join(f"Step {i}: stir the pot" for i in range(1, 21)))
    lines = window(lambda w: "1 of 3 · swipe for more" in boat_lines(w), 10)
    check("more of them come in pages", "3 pages" in (a.get("text") or "") and "Step 1: stir the pot" in boat_lines(lines), f"{a.get('text')} {lines}")
    broadcast(DRIVE, "test.INPUT", "--es", "source", "band", "--es", "action", "nav_down")
    lines = window(lambda w: "2 of 3 · swipe for more" in boat_lines(w), 10)
    check("a swipe on the band turns the page", "Step 10: stir the pot" in boat_lines(lines), str(lines))
    # Pictures, from pretend sites beside the phone: Wikipedia's first, one that isn't a picture skipped, a swipe to the next.
    shots = sim / "pictures"
    shots.mkdir()
    row = b"\0" + b"\x20\x60\xa0" * 900
    png = lambda kind, data: struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    (shots / "puffin.png").write_bytes(b"\x89PNG\r\n\x1a\n" + png(b"IHDR", struct.pack(">IIBBBBB", 900, 700, 8, 2, 0, 0, 0)) +
                                       png(b"IDAT", zlib.compress(row * 700)) + png(b"IEND", b""))
    (shots / "broken.png").write_text("not a picture")
    at_ = phone + "sim/pictures/"
    (shots / "wikipedia.json").write_text(json.dumps({"query": {"pages": [
        {"index": 2, "title": "Atlantic puffin", "thumbnail": {"source": at_ + "puffin.png?1"}},
        {"index": 1, "title": "Broken", "thumbnail": {"source": at_ + "broken.png"}}]}}))
    (shots / "commons.json").write_text(json.dumps({"query": {"pages": [
        {"index": 1, "title": "File:Puffins at Seal Island.jpg", "imageinfo": [{"thumburl": at_ + "puffin.png?2"}]}]}}))
    broadcast(SETUP, "test.PICTURES", "--es", "site", at_)
    a = call("picture_show", search="Atlantic puffin")
    lines = window(lambda w: "Atlantic puffin" in boat_lines(w), 10)
    check("Claude shows a picture from the web, passing over one that won't load", a.get("answered") and not a.get("error") and
          boat_lines(lines) == ["Atlantic puffin", "Wikipedia · 1 of 2 · swipe for more"], f"{a.get('text')} {lines}")
    broadcast(DRIVE, "test.INPUT", "--es", "source", "band", "--es", "action", "nav_right")
    lines = window(lambda w: "Puffins at Seal Island" in boat_lines(w), 10)
    check("a swipe on the band brings the next picture", boat_lines(lines) == ["Puffins at Seal Island", "Wikimedia Commons · 2 of 2 · swipe for more"], str(lines))
    a = call("screen_clear")
    check("Claude takes them off", a.get("answered") and not a.get("error") and window(lambda w: w is None, 10) is None, (a.get("text") or ""))
    # The phone screen switch is off on the test phone: Claude says how to turn it on, and nothing goes on the Display.
    a = call("phone_screen_show")
    check("with the phone screen switch off, Claude says how to turn it on", a.get("answered") and a.get("error") and
          "phone screen switch is off" in (a.get("text") or "") and window(lambda w: w is None, 5) is None, (a.get("text") or ""))
    at = mark("Visor")
    broadcast(UPDATES, "test.WEB_LAUNCH", "--es", "origin", PAGES, "--es", "window", "boat")
    lines = window(lambda w: boat_lines(w)[:1] == ["Swan's Island Boat"], 10)
    check("Boat in the glasses' app list opens the boat's window", boat_lines(lines)[:1] == ["Swan's Island Boat"] and
          wait_log("Visor", r"Test phone: web launch boat: ok=true, The boat is open\.", 10, at) is not None, f"{lines} {log('Visor')[-800:]}")
    broadcast(DRIVE, "test.BACK")
    check("and back closes it", window(lambda w: w is None, 10) is None)

    # Claude reads the phone's notifications, from any app, as the model would be told them.
    adb("shell", "cmd", "notification", "allow_listener", f"{PKG}/com.macedonga.visor.notify.MirrorListener")
    adb("shell", "cmd notification post -t 'Ferry notice' ferry 'The two o clock boat is late'")
    told = ""
    end = time.time() + 30
    while "Ferry notice" not in told and time.time() < end:
        at = mark("Visor")
        broadcast(UPDATES, "test.TOOL", "--es", "name", "notifications")
        found = wait_log("Visor", r"Test phone: tool notifications (.*)", 5, at)
        told = found.group(1) if found else ""
    check("Claude reads the phone's notifications, whichever app they are from",
          told.startswith("ok: ") and "Ferry notice: The two o clock boat is late" in told, told or log("Visor")[-800:])

    # Claude plays a podcast's newest episode itself, from a pretend directory and feed: two minutes of silence.
    (shots / "ep.wav").write_bytes(b"RIFF" + struct.pack("<I", 36 + 1920000) + b"WAVEfmt " + struct.pack("<IHHIIHH", 16, 1, 1, 8000, 16000, 2, 16) +
                                 b"data" + struct.pack("<I", 1920000) + bytes(1920000))
    item = lambda n, date: (f"<item><title>{n}: Made up</title><pubDate>{date}</pubDate>"
                            f'<enclosure url="{at_}ep.wav?{n}" type="audio/wav" length="1"/></item>')
    (shots / "feed.xml").write_text('<?xml version="1.0" encoding="UTF-8"?><rss version="2.0"><channel><title>The Holy Post</title>' +
                                  item(2, "Wed, 23 Dec 2026 11:00:00 +0000") + item(1, "Wed, 16 Dec 2026 11:00:00 +0000") + "</channel></rss>")
    (shots / "podcasts.json").write_text(json.dumps({"results": [
        {"collectionName": "Holy Posture", "feedUrl": at_ + "none.xml"}, {"collectionName": "The Holy Post", "feedUrl": at_ + "feed.xml"}]}))
    adb("shell", "input", "keyevent", "KEYCODE_HOME")

    def player(name, directory=at_ + "podcasts.json", **args):
        at = mark("Visor")
        where = ["--es", "directory", directory] if directory else []
        adb("shell", f"am broadcast -n {UPDATES} -a test.PHONE --es name {name} --es input '{json.dumps(args)}' " + " ".join(where))
        found = wait_log("Visor", rf"Test phone: tool {name} (.*)", 30, at)
        return found.group(1) if found else ""

    told = player("play_podcast", show="Holy Post")
    check("Claude plays a podcast's newest episode, with the app off the screen",
          told.startswith("ok: Playing in Josh's Glasses") and "2: Made up" in told and "December 23, 2026" in told, told or log("Visor")[-800:])
    services = adb("shell", "dumpsys", "activity", "services", f"{PKG}/com.macedonga.visor.phone.PodcastService", check_rc=False)
    check("and keeps it allowed to play with the phone away", "isForeground=true" in services, services[-600:])
    told = player("now_playing")
    check("now playing says so", told.startswith("ok: Playing in Josh's Glasses: 2: Made up by The Holy Post"), told)
    told = player("media_control", action="next")
    check("skip goes ahead in it", "skips ahead 30 seconds" in told, told)
    player("media_control", action="pause")
    told = player("now_playing")
    check("pause pauses it", told.startswith("ok: Paused in Josh's Glasses"), told)
    told = player("media_control", action="resume")
    check("resume goes on", told.startswith("ok: Done") and player("now_playing").startswith("ok: Playing"), told)
    player("media_control", action="next")
    player("media_control", action="stop")
    told = player("play_podcast", show="The Holy Post")
    check("asked for again, it goes on from where it was left", "1 min in" in told, told)
    told = player("play_podcast", show="The Holy Post", about="1")
    check("an older episode by its number", "1: Made up" in told, told)
    player("media_control", action="stop")
    # The real thing, from the internet: not a check, since it hangs on other people's servers.
    print("    the real Holy Post: " + player("play_podcast", directory=None, show="The Holy Post"), flush=True)
    time.sleep(8)
    print("    8 seconds on: " + player("now_playing"), flush=True)
    player("media_control", action="stop")

    # 10. The Briefing as the Display simulator draws it, with the card as it stands.
    adb("shell", "am", "start", "-W", "-n", BRIEFING)
    time.sleep(5)
    screenshot("glasses-briefing.png")

    # 11. The morning pass takes every tap the phone sent, and refuses none.
    res = agent("collect", work / "collect")
    check("the morning pass takes every tap from the phone and the glasses, refusing none",
          res.get("ok") is True and res.get("rejected") == 0 and res.get("held") == 0 and res.get("taps") == posts() - published,
          json.dumps(dict({k: res.get(k) for k in ("ok", "taps", "rejected", "held", "notes")}, posted=posts() - published))[:400])

    # 12. Off again: the tools go.
    adb("shell", "am", "start", "-W", "-n", APP)
    tap("text", "Glasses")
    at = mark("Glasses")
    off = seek("Connect to my glasses") and tap("text", "Connect to my glasses")
    check("turning it off closes the connection", off and wait_log("Glasses", r"visor closed", 20, at) is not None, f"tapped={off} {texts()}")
    time.sleep(1)
    check("and Claude's tools go with it", state().get("tools") == [], str(state().get("tools")))

    # 13. Send log to Claude: one tap hands the log on. There's no Claude app here, so Android's share sheet opens and shows it.
    # The home hides the gesture handle; Android's one-time note about that can come up over it and take the tap.
    adb("shell", "settings", "put", "secure", "immersive_mode_confirmations", "confirmed")
    broadcast(UPDATES, "test.ONBOARDED")
    adb("shell", "am", "start", "-W", "-n", MAIN)
    at = mark("Visor")
    tapped = seek("Send log to Claude") and tap("text", "Send log to Claude")
    shared = wait_log("Visor", r"Log shared from the home screen", 15, at) is not None
    end = time.time() + 15
    while on_top().startswith(PKG) and time.time() < end:
        time.sleep(1)
    check("Send log to Claude hands the log on in one tap", tapped and shared and on_top() and not on_top().startswith(PKG),
          f"tapped={tapped} shared={shared} top={on_top()} {texts()}")
    screenshot("glasses-send-log.png")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")

    # 14. Updates install themselves. A newer release of his on a pretend GitHub pops up a notice; its Install opens
    # Android's switch for the app, once, and back from it the app is the new version with no other tap. Then, back on
    # the old version, the same release waits while the glasses are worn and goes on by itself once they've been away.
    if check("the test phone has the app's 9.0.0 and a 9.0.1 to update to", version() == "9.0.0" and NEW_APK.exists(), f"{version()} {NEW_APK}"):
        updates(work / "releases")

    check("Josh's Glasses and the pretend Visor never crashed", not crashed(), adb("logcat", "-d", "-b", "crash", check_rc=False)[-1500:])
    (OUT / "glasses-logcat.txt").write_text(log("Glasses") + log("PretendVisor"))
    httpd.shutdown()

    passed = sum(ok for _, ok in checks)
    if passed < len(checks):
        print("--- the app's log (made-up data only) ---\n" + log("Glasses")[-6000:] + "\n--- the pretend Visor's ---\n" + log("PretendVisor")[-3000:])
    print(f"Josh's Glasses: {passed}/{len(checks)} passed")
    return 0 if passed == len(checks) else 1


def updates(where):
    where.mkdir()
    github, base = pretend_github(where)
    # As on his phone before: the app may not install apps yet, and a test phone's service keeps it running, as the
    # glasses service does on his.
    adb("shell", "appops", "set", PKG, "REQUEST_INSTALL_PACKAGES", "default")
    adb("shell", "cmd", "deviceidle", "whitelist", f"+{PKG}", check_rc=False)
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    at = mark("Visor")
    # Worn for now: nothing installs by itself in this part. Ticks every 2 s; away counts after 30 s.
    broadcast(UPDATES, "test.UPDATE_GLASSES", "--ez", "away", "false")
    broadcast(UPDATES, "test.UPDATE_TIMING", "--el", "tick", "2000", "--el", "away", "30000")
    broadcast(UPDATES, "test.RELEASES", "--es", "url", f"{base}/releases.json")
    check("a newer release of his, past a draft and one of Super Twila's, pops up a notice that says how to install it",
          notice("Josh's Glasses 9.0.1 is out") and notice("Tap to install it", 2), log("Visor")[-1500:])

    # His tap on the notice, in the shade; if the shade won't show it, what its tap does.
    adb("shell", "cmd", "statusbar", "expand-notifications", check_rc=False)
    tapped = tap_where(lambda t: t.endswith("9.0.1 is out"))
    if not tapped:
        adb("shell", "cmd", "statusbar", "collapse", check_rc=False)
        adb("shell", "am", "start", "-n", MAIN, "--es", "open", "update", "-f", str(0x20000000))
    print(f"    tapped the notice in the shade: {tapped}", flush=True)
    end = time.time() + 15
    while "com.android.settings" not in on_top() and time.time() < end:
        time.sleep(1)
    asked = "com.android.settings" in on_top()
    switched = asked and tap("text", "Allow from this source")
    end = time.time() + 15
    while not installs_allowed() and time.time() < end:
        time.sleep(1)
    check("Install opens Android's switch for the app, and he turns it on", asked and installs_allowed(), f"top={on_top()} switched={switched} {texts()}")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    check("back from it, the update installs itself with no other tap", becomes("9.0.1", 180), f"{version()} {texts()}")
    check("Android never asked for a tap", wait_log("Visor", r"Update: Android wants a tap", 1, at) is None)
    check("back on 9.0.1, a quiet notice says it updated itself",
          notice("Updated to 9.0.1", 60) and notice("It updated itself from 9.0.0", 2), log("Visor")[-1500:])
    print(f"    on top after the update: {on_top()}", flush=True)

    # Back on 9.0.0, as if he hadn't updated: worn, it waits; away for the while, it installs itself.
    adb("install", "-r", "-d", "-g", str(OLD_APK), timeout=300)
    adb("shell", "appops", "set", PKG, "REQUEST_INSTALL_PACKAGES", "allow")
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    at = mark("Visor")
    broadcast(UPDATES, "test.UPDATE_GLASSES", "--ez", "away", "false")
    broadcast(UPDATES, "test.START")
    check("put back on 9.0.0", version() == "9.0.0", version())
    time.sleep(45)
    check("while the glasses are worn, it waits", version() == "9.0.0", version())
    broadcast(UPDATES, "test.UPDATE_GLASSES", "--ez", "away", "true")
    check("once the glasses have been away a while, it installs itself, with nothing tapped", becomes("9.0.1", 150) and
          wait_log("Visor", r"Update: the glasses have been away", 1, at) is not None, f"{version()} {log('Visor')[-1500:]}")
    check("and says so once it's back", wait_log("Visor", r"Update: Josh's Glasses 9\.0\.1 is on, after 9\.0\.0", 60, at) is not None)
    github.shutdown()


if __name__ == "__main__":
    sys.exit(main())
