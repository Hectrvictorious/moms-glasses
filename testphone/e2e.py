"""Super Twila's test phone: the real app on an Android emulator, with pretend glasses, talking to Josh's real page
through the real ntfy.sh. Run by .github/workflows/test-phone.yml (testphone/run.sh), which builds two debug APKs:
OLD (9.0.0, installed first) and NEW (9.0.1, served as the "latest release" so the app can update itself).

Debug builds never use the page key built into Super Twila, so this phone only ever talks to the page made here.

    OLD=out/old.apk NEW=out/super-twila-9.0.1.apk python3 testphone/e2e.py
"""
import functools, hashlib, http.server, json, os, re, shutil, socketserver, subprocess, sys, tempfile, threading, time
from pathlib import Path
from playwright.sync_api import sync_playwright, expect

ROOT = Path(__file__).resolve().parent.parent
PKG = "com.hectrvictorious.momsglasses"
RECEIVER = f"{PKG}/com.macedonga.visor.testphone.TestPhoneReceiver"
OUT = Path(os.environ.get("OUT", ROOT / "testphone-out"))
OUT.mkdir(parents=True, exist_ok=True)
OLD = Path(os.environ["OLD"])
NEW = Path(os.environ["NEW"])
SLOW = 60_000  # ms: an ask to her phone and its answer, through ntfy.sh both ways

checks = []


def check(name, ok, detail=""):
    checks.append((name, bool(ok)))
    print(("PASS " if ok else "FAIL ") + name + (f"  ({detail})" if detail and not ok else ""), flush=True)
    return ok


def step(name, fn):
    """One check that may time out; a failure is recorded and the run goes on."""
    try:
        fn()
        return check(name, True)
    except Exception as e:  # noqa: BLE001 - Playwright raises its own types
        return check(name, False, str(e).splitlines()[0][:300])


def adb(*args, check_rc=True):
    r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=180)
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


# --- the pretend GitHub: latest.json says which release is newest, and serves its APK and sum ---------------------
SERVE = Path(tempfile.mkdtemp(prefix="releases-"))
shutil.copy(NEW, SERVE / "super-twila-9.0.1.apk")
(SERVE / "super-twila-9.0.1.apk.sha256").write_text(hashlib.sha256(NEW.read_bytes()).hexdigest() + "  super-twila-9.0.1.apk\n")
# Another app's APK first, as a release with the companion app would have it: the update must still pick Super Twila's.
(SERVE / "super-twila-helper-9.0.1.apk").write_bytes(b"not this one")


def release(v):
    base = "http://10.0.2.2:8001"
    assets = [] if v == "9.0.0" else [
        {"name": "super-twila-helper-9.0.1.apk", "browser_download_url": f"{base}/super-twila-helper-9.0.1.apk"},
        {"name": "super-twila-9.0.1.apk", "browser_download_url": f"{base}/super-twila-9.0.1.apk"},
        {"name": "super-twila-9.0.1.apk.sha256", "browser_download_url": f"{base}/super-twila-9.0.1.apk.sha256"},
    ]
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

# --- the phone -------------------------------------------------------------------------------------------------------
adb("logcat", "-c", check_rc=False)
check("9.0.0 installed", version() == "9.0.0", version())


def nudge(page):
    page.evaluate("document.dispatchEvent(new Event('visibilitychange'))")


ANSWERED = """([act, t0, answer]) => Object.values(JSON.parse(localStorage.getItem('st.asks') || '{}'))
    .some((a) => a.act === act && a.t >= t0 && (a.words || '').includes(answer))"""


def press(page, act, answer):
    """Press one of Josh's buttons and wait for her phone's answer to that press, not an earlier one."""
    t0 = page.evaluate("Date.now()")
    page.click(f"button[data-act={act}]")
    try:
        page.wait_for_function(ANSWERED, arg=[act, t0, answer], timeout=SLOW)
    except Exception:
        asks = page.evaluate("localStorage.getItem('st.asks')")
        raise TimeoutError(f"no answer {answer!r} to {act}; the page has {asks}")


with sync_playwright() as p:
    browser = p.chromium.launch(headless=True)
    ctx = browser.new_context(viewport={"width": 420, "height": 1100})
    page = ctx.new_page()
    errors = []
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.goto("http://127.0.0.1:8000/index.html")
    expect(page.locator("#setup")).to_be_visible(timeout=15_000)
    page.click("#make")
    expect(page.locator("#key-text")).to_contain_text("STK1:", timeout=15_000)
    key = page.locator("#key-text").inner_text().strip()
    check("the page made its key", key.startswith("STK1:"))

    tell("KEY", "--es", "key", key)
    tell("RELEASES", "--es", "url", "http://10.0.2.2:8001/latest.json")
    tell("START")

    def first_hello():
        wait_log("Test phone: the bridge runs with pretend glasses", 60)
        for _ in range(12):
            nudge(page)
            if page.locator("#status").is_visible():
                break
            time.sleep(5)
        expect(page.locator("#status")).to_be_visible(timeout=5_000)
        expect(page.locator("#rows")).to_contain_text("Connected", timeout=SLOW)

    if not step("her phone says hello through ntfy.sh, and the page shows it", first_hello):
        page.screenshot(path=str(OUT / "page-no-hello.png"), full_page=True)
        print(logcat()[-6000:])
        browser.close()
        sys.exit(1)

    rows = page.locator("#rows").inner_text()
    check("status: wearing, hearing help on, battery, app", all(t in rows for t in ("Yes", "On, and kept on.", "80%", "Super Twila 9.0.0")), rows)
    check("status: updates install themselves", "Updates install themselves." in rows, rows)

    step("voice boost up: answered", lambda: press(page, "boost_up", "Voice boost is now +1."))
    step("voice boost up: her glasses tell her", lambda: wait_log("Pretend glasses said: Josh turned up the voice boost.", 30))
    step("check now shows the new boost", lambda: (press(page, "check", "Sent the latest."), expect(page.locator("#rows")).to_contain_text("+1", timeout=SLOW)))
    step("voice boost down: answered", lambda: press(page, "boost_down", "Voice boost is now 0."))

    tell("GLASSES", "--es", "focus", "off", "--es", "keep", "held_off")
    step("hearing help on: answered", lambda: press(page, "focus_on", "Asked the glasses to turn hearing help on."))
    step("hearing help on: her glasses tell her", lambda: wait_log("Pretend glasses said: Josh turned your hearing help on.", 30))

    tell("GLASSES", "--es", "link", "off", "--ez", "worn", "false")
    step("glasses away: check now shows it", lambda: (press(page, "check", "Sent the latest."), expect(page.locator("#rows")).to_contain_text("Not connected", timeout=SLOW)))
    step("reconnect: answered and done", lambda: (press(page, "reconnect", "Asked her phone to try the glasses again."), wait_log("Pretend glasses: connected again", 30)))
    step("her log arrives", lambda: (page.click("button[data-act=send_log]"), expect(page.locator("#lines")).to_contain_text("Bridge: Josh asked to turn the voice boost up", timeout=SLOW)))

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

    step("update when she has the latest", lambda: press(page, "update", "She already has the latest, 9.0.0."))

    release("9.0.1")
    tell("GLASSES", "--es", "keep", "on", "--es", "focus", "on", "--ez", "worn", "true")
    step("update: answered", lambda: press(page, "update", "Installing 9.0.1."))
    step("update: her glasses tell her first", lambda: wait_log("Pretend glasses said: Josh is updating your glasses app.", 30))

    def updated():
        end = time.time() + 180
        while time.time() < end:
            if version() == "9.0.1":
                return
            time.sleep(5)
        raise TimeoutError(f"still {version()} after 180s")

    step("the update installs itself, with no tap", updated)
    check("Android never asked for a tap", "wants a tap" not in logcat())

    def after_update():
        # The update restarted the app. On her phone the glasses service starts the bridge again; here, the test phone.
        time.sleep(20)
        tell("START")
        time.sleep(10)
        press(page, "check", "Sent the latest.")
        expect(page.locator("#rows")).to_contain_text("Super Twila 9.0.1", timeout=SLOW)

    step("after the update the page hears 9.0.1, with the same pairing", after_update)

    page.screenshot(path=str(OUT / "page.png"), full_page=True)
    check("no page errors", not errors, "; ".join(errors))
    browser.close()

(OUT / "logcat.txt").write_text(adb("logcat", "-d", check_rc=False))
passed = sum(ok for _, ok in checks)
print(f"{passed}/{len(checks)} passed")
sys.exit(0 if passed == len(checks) else 1)
