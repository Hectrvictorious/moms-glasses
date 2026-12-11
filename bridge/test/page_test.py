"""Josh's page in headless Chromium, with ntfy played by a stand-in here and Super Twila by phone.js in another tab.

    pip install playwright && playwright install chromium
    python3 bridge/test/page_test.py        (CHROME=/path/to/chrome to use another browser)
"""
import os, sys, time, threading, http.server, functools, socketserver, shutil, json, secrets, tempfile
from pathlib import Path
from urllib.parse import urlparse, parse_qs
from playwright.sync_api import sync_playwright, expect

HERE = Path(__file__).resolve().parent
SITE = tempfile.mkdtemp(prefix="bridge-page-")
shutil.copytree(HERE.parent, SITE, ignore=shutil.ignore_patterns("test"), dirs_exist_ok=True)
for f in ("phone.html", "phone.js"):
    shutil.copy(HERE / f, SITE)
PORT = 8765

class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a):
        pass

server = socketserver.TCPServer(("127.0.0.1", PORT), functools.partial(Quiet, directory=SITE))
threading.Thread(target=server.serve_forever, daemon=True).start()

topics = {}
def ntfy(route):
    req = route.request
    url = urlparse(req.url)
    parts = url.path.strip("/").split("/")
    topic = parts[0]
    msgs = topics.setdefault(topic, [])
    cors = {"Access-Control-Allow-Origin": "*"}
    if req.method == "POST":
        m = {"id": secrets.token_hex(6), "time": int(time.time()), "event": "message", "topic": topic, "message": req.post_data or ""}
        msgs.append(m)
        return route.fulfill(status=200, headers=cors, content_type="application/json", body=json.dumps(m))
    since = parse_qs(url.query).get("since", ["all"])[0]
    ids = [m["id"] for m in msgs]
    after = msgs[ids.index(since) + 1:] if since in ids else msgs
    body = "".join(json.dumps(m) + "\n" for m in after)
    return route.fulfill(status=200, headers=cors, content_type="application/x-ndjson", body=body)

checks = []
def check(name, ok):
    checks.append((name, ok))
    print(("PASS " if ok else "FAIL ") + name, flush=True)

def nudge(page):
    page.evaluate("document.dispatchEvent(new Event('visibilitychange'))")

with sync_playwright() as p:
    browser = p.chromium.launch(executable_path=os.environ.get("CHROME") or None, headless=True)
    ctx = browser.new_context(viewport={"width": 420, "height": 900})
    ctx.route("https://ntfy.sh/**", ntfy)
    page = ctx.new_page()
    errors = []
    page.on("console", lambda m: errors.append(m.text) if m.type == "error" else None)
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.goto(f"http://127.0.0.1:{PORT}/index.html")
    expect(page.locator("#setup")).to_be_visible(timeout=10000)
    check("first visit asks to set up", page.locator("#heard").inner_text() == "Not set up yet.")
    check("buttons wait for a phone", page.locator("button[data-act=check]").is_disabled())
    page.click("#make")
    expect(page.locator("#key-text")).to_contain_text("STK1:", timeout=10000)
    key = page.locator("#key-text").inner_text().strip()
    check("the key shows", key.startswith("STK1:") and len(key) > 100)
    check("waiting for her phone", page.locator("#waiting").is_visible())

    phone = ctx.new_page()
    phone.goto(f"http://127.0.0.1:{PORT}/phone.html?key={key}")
    expect(phone.locator("#log")).to_contain_text("STATUS", timeout=10000)
    nudge(page)
    expect(page.locator("#status")).to_be_visible(timeout=10000)
    rows = page.locator("#rows").inner_text()
    check("status: connected, wearing, hearing help on", "Connected" in rows and "On, and kept on." in rows and "Yes" in rows)
    check("battery, phone and app rows", "64%" in rows and "81%" in rows and "1.1.1 is out." in rows and "install themselves" in rows)
    check("heard line names the phone", "SM-F741U" in page.locator("#heard").inner_text())
    check("status lines show", "Keep it on: starting" in page.locator("#lines").inner_text())
    check("buttons work now", page.locator("button[data-act=check]").is_enabled())

    page.click("button[data-act=boost_up]")
    expect(page.locator("#results")).to_contain_text("Voice boost is now +1.", timeout=15000)
    expect(page.locator("#rows")).to_contain_text("+1", timeout=15000)
    check("voice boost up answered and shown", True)

    page.click("button[data-act=send_log]")
    expect(page.locator("#lines")).to_contain_text("Bridge: three", timeout=15000)
    log = page.locator("#lines").inner_text()
    check("her log arrives in order", log.index("one") < log.index("two") < log.index("three"))

    page.click("button[data-act=focus_on]")
    expect(page.locator("#results")).to_contain_text("turn hearing help on.", timeout=15000)
    check("hearing help ask answered", True)
    check("the phone read every ask", all(a in phone.locator("#log").inner_text() for a in ("ASK boost_up", "ASK send_log", "ASK focus_on")) and "UNREADABLE" not in phone.locator("#log").inner_text())

    other = ctx.new_page()
    other.goto(f"http://127.0.0.1:{PORT}/phone.html?key={key}&mode=other")
    expect(other.locator("#log")).to_contain_text("HELLO", timeout=10000)
    nudge(page)
    expect(page.locator("#offer")).to_be_visible(timeout=20000)
    check("a new code is offered, not taken", "SM-F741U" in page.locator("#heard").inner_text() and "SM-OTHER" in page.locator("#offer").inner_text())
    page.click("#offer button:not(.primary)")
    check("ignoring the offer keeps her phone", page.locator("#offer").is_hidden() and "SM-F741U" in page.locator("#heard").inner_text())

    # Rubbish on her topics is ignored.
    topics.setdefault(next(t for t in topics if t.endswith("u")), []).append({"id": "junk1", "time": 0, "event": "message", "message": "not sealed"})
    nudge(page)
    time.sleep(1.5)
    check("rubbish on the topic changes nothing", "Connected" in page.locator("#rows").inner_text())

    page.reload()
    expect(page.locator("#status")).to_be_visible(timeout=10000)
    check("reload keeps the phone and key", "SM-F741U" in page.locator("#heard").inner_text() and page.locator("#setup").is_hidden())
    page.screenshot(path=f"{SITE}/page.png", full_page=True)
    check("no page errors", not errors)
    if errors:
        print("\n".join(errors))
    browser.close()
server.shutdown()
print(f"{sum(ok for _, ok in checks)}/{len(checks)} passed")
sys.exit(0 if all(ok for _, ok in checks) else 1)
