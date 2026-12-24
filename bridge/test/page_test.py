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

class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a):
        pass

# Any free port: a run just before may still hold the last one.
server = socketserver.TCPServer(("127.0.0.1", 0), functools.partial(Quiet, directory=SITE))
PORT = server.server_address[1]
threading.Thread(target=server.serve_forever, daemon=True).start()

topics = {}
files = {}
# While set, sends fail as ntfy.sh's refusal of a web page's sends does in a browser: no answer the page can read.
refuse = [False]
def ntfy(route):
    req = route.request
    url = urlparse(req.url)
    parts = url.path.strip("/").split("/")
    topic = parts[0]
    cors = {"Access-Control-Allow-Origin": "*", "Access-Control-Allow-Methods": "GET, PUT, POST", "Access-Control-Allow-Headers": "*"}
    if req.method == "OPTIONS":
        return route.fulfill(status=204, headers=cors, body="")
    if refuse[0] and req.method in ("POST", "PUT"):
        return route.abort()
    if topic == "file":
        body = files.get(parts[1])
        return route.fulfill(status=200 if body else 404, headers=cors, content_type="application/octet-stream", body=body or b"")
    msgs = topics.setdefault(topic, [])
    if req.method == "PUT":
        # A file, as ntfy keeps an attachment: the message names it and says where to fetch it.
        fid = secrets.token_hex(6) + ".bin"
        files[fid] = req.post_data_buffer
        name = req.headers.get("filename", "file")
        m = {"id": secrets.token_hex(6), "time": int(time.time()), "event": "message", "topic": topic,
             "message": "You received a file: " + name,
             "attachment": {"name": name, "type": "application/octet-stream", "size": len(files[fid]), "url": "https://ntfy.sh/file/" + fid}}
        msgs.append(m)
        return route.fulfill(status=200, headers=cors, content_type="application/json", body=json.dumps(m))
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
    gets = []
    ctx.on("request", lambda r: gets.append(r.url) if r.method == "GET" and "/json?" in r.url and r.url.split("/")[3].endswith("u") else None)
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
    # The page's key is public: even the first phone waits for Josh to say it is hers.
    expect(page.locator("#offer")).to_be_visible(timeout=10000)
    check("the first phone is offered, not taken", "SM-F741U" in page.locator("#offer").inner_text() and page.locator("#status").is_hidden())
    page.click("#offer button.primary")
    expect(page.locator("#status")).to_be_visible(timeout=10000)
    expect(phone.locator("#log")).to_contain_text("ASK check", timeout=15000)
    check("picking it says hello back at once", True)
    expect(page.locator("#rows")).to_contain_text("Connected", timeout=15000)
    rows = page.locator("#rows").inner_text()
    check("status: connected, wearing, hearing help on", "Connected" in rows and "On, and kept on." in rows and "Yes" in rows)
    check("battery, phone and app rows", "64%" in rows and "81%" in rows and "1.1.1 is out." in rows and "install themselves" in rows)
    check("calls by voice: what's missing and where to turn it on", "Calls by voice" in rows and "Partly set up" in rows and "turn on Contacts" in rows)
    check("call sound on the phone while the glasses are connected says how to fix it", "On the phone itself" in rows and "not for calls" in rows)
    check("the last voice call that didn't go, by what went wrong, no name", "No contact matched the name she said." in rows and "2 min ago." in rows)
    check("AI and background rows", "Not set up" in rows and "places calls only" in rows and "Battery saver may stop it" in rows and "Sleeping apps" in rows)
    check("her questions, in numbers and why the last one failed", "6 of 7 answered" in rows and "woke 9 times, twice with no question" in rows and "out of credit" in rows)
    check("which glasses she has and what they can do", "Ray-Ban Meta (Gen 2)" in rows and "its sound chip" in rows and "Standard style" in rows)
    check("her real wake word, settings and permissions", "Hey SuperTwyla" in rows and "Web search is off" in rows and "turn on Microphone, Text messages" in rows)
    check("heard line names the phone", "SM-F741U" in page.locator("#heard").inner_text())
    check("status lines show", "Keep it on: starting" in page.locator("#lines").inner_text())
    check("buttons work now", page.locator("button[data-act=check]").is_enabled())

    page.click("button[data-act=boost_up]")
    expect(page.locator("#results")).to_contain_text("Voice boost is now +1.", timeout=15000)
    expect(page.locator("#rows")).to_contain_text("+1", timeout=15000)
    check("voice boost up answered and shown", True)
    # ntfy.sh allows an address few requests: an awaited answer comes on one stream, not a poll every few seconds.
    check("answers come on a stream, not quick polls", any("poll=1" not in u for u in gets))

    page.click("button[data-act=send_log]")
    expect(page.locator("#lines")).to_contain_text("Bridge: three", timeout=15000)
    log = page.locator("#lines").inner_text()
    check("her log arrives in order", log.index("one") < log.index("two") < log.index("three"))

    page.click("button[data-act=reconnect]")
    expect(page.locator("#rows")).to_contain_text("Bluetooth is off on her phone. Last connected 3 h ago.", timeout=15000)
    check("glasses that can't connect: why, and since when", "Not connected" in page.locator("#rows").inner_text())

    page.click("button[data-act=focus_on]")
    expect(page.locator("#results")).to_contain_text("turn hearing help on.", timeout=15000)
    check("hearing help ask answered", True)
    check("the phone read every ask", all(a in phone.locator("#log").inner_text() for a in ("ASK check", "ASK boost_up", "ASK send_log", "ASK focus_on")) and "UNREADABLE" not in phone.locator("#log").inner_text())

    # Her screen: a picture arrives, a tap on it reaches her phone with where and on which picture, buttons and
    # typing go, a refusal shows by the picture, and the look ends from either side.
    page.click("button[data-act=screen_start]")
    expect(page.locator("#screen")).to_be_visible(timeout=5000)
    expect(phone.locator("#log")).to_contain_text("PICTURE 1 home", timeout=15000)
    page.wait_for_function("() => document.getElementById('shot').naturalWidth === 360", timeout=15000)
    check("a picture of her screen shows", "Picture 1 of 80" in page.locator("#screen-meta").inner_text() and "Home screen" in page.locator("#screen-meta").inner_text())
    # A locator click waits for the picture to stop moving: the page scrolls it into view smoothly.
    box = page.locator("#shot").bounding_box()
    page.locator("#shot").click(position={"x": box["width"] * 0.5, "y": box["height"] * 0.25})
    expect(phone.locator("#log")).to_contain_text("HAND screen_tap", timeout=15000)
    hand = [l for l in phone.locator("#log").inner_text().splitlines() if l.startswith("HAND screen_tap")][-1]
    tap = json.loads(hand.split(" ", 2)[2])
    check("a tap goes where it was made, on that picture", abs(tap["x"] - 0.5) < 0.02 and abs(tap["y"] - 0.25) < 0.02 and tap["visit"] and tap["frame"] == 1 and tap["hold"] is False)
    page.wait_for_function("() => document.getElementById('screen-meta').textContent.includes('Picture 2 of 80')", timeout=15000)
    check("the next picture follows the tap", "Settings" in page.locator("#screen-meta").inner_text())
    page.screenshot(path=f"{SITE}/screen.png", full_page=True)
    box = page.locator("#shot").bounding_box()
    page.mouse.move(box["x"] + box["width"] * 0.5, box["y"] + box["height"] * 0.8)
    page.mouse.down()
    page.mouse.move(box["x"] + box["width"] * 0.5, box["y"] + box["height"] * 0.3, steps=8)
    page.mouse.up()
    expect(phone.locator("#log")).to_contain_text("HAND screen_swipe", timeout=15000)
    swipe = json.loads([l for l in phone.locator("#log").inner_text().splitlines() if l.startswith("HAND screen_swipe")][-1].split(" ", 2)[2])
    check("a drag is a swipe", swipe["y"] > 0.75 and swipe["y2"] < 0.35 and swipe["frame"] == 2)
    page.click("#screen button[data-key=back]")
    expect(phone.locator("#log")).to_contain_text('"text":"back"', timeout=15000)
    page.wait_for_function("() => document.getElementById('screen-meta').textContent.includes('Picture 3 of 80')", timeout=15000)
    check("Back goes, and the picture follows", True)
    back = json.loads([l for l in phone.locator("#log").inner_text().splitlines() if l.startswith("HAND screen_key")][-1].split(" ", 2)[2])
    check("Back isn't tied to a picture, so a newer one can't stop it", back.get("frame") is None and not back.get("visit"))
    page.fill("#type-text", "refuse me")
    page.click("#type-form button")
    expect(page.locator("#screen-note")).to_contain_text("no box has the cursor", timeout=15000)
    check("a refused tap or typing shows by the picture and in what happened",
          "no box has the cursor" in page.locator("#results").inner_text())
    phone.evaluate("window.pretend.screenOff()")
    expect(page.locator("#screen-note")).to_contain_text("Her screen is off", timeout=15000)
    check("why no picture is coming shows", True)
    page.click("#screen-stop")
    expect(page.locator("#screen")).to_be_hidden(timeout=5000)
    expect(page.locator("#results")).to_contain_text("Stopped looking at her screen.", timeout=15000)
    check("Stop looking closes it, and her phone says so", "ASK screen_stop" in phone.locator("#log").inner_text())
    page.click("button[data-act=screen_start]")
    expect(phone.locator("#log")).to_contain_text("PICTURE 1 home", timeout=15000)
    page.wait_for_function("() => document.getElementById('screen-meta').textContent.includes('Picture 1 of 80')", timeout=15000)
    phone.evaluate("window.pretend.quiet()")
    expect(page.locator("#screen")).to_be_hidden(timeout=15000)
    check("a look her phone ends closes, with the reason", "went quiet for three minutes" in page.locator("#results").inner_text())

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

    # ntfy.sh refusing the page's sends, as it has since December 2026: the page says what sends them now.
    refuse[0] = True
    page.click("button[data-act=check]")
    expect(page.locator("#results")).to_contain_text("The Mom tab in Josh's Glasses sends it.", timeout=10000)
    refuse[0] = False
    # The browser reports the refused request itself as a console error.
    errors[:] = [e for e in errors if "ERR_FAILED" not in e]
    check("a send ntfy.sh refuses says what sends it now", True)

    # Her code, copied for the Mom tab in Josh's Glasses, with words that say what it is.
    ctx.grant_permissions(["clipboard-read", "clipboard-write"], origin=f"http://127.0.0.1:{PORT}")
    page.click("#code-copy")
    copied = page.evaluate("navigator.clipboard.readText()")
    code = json.loads(page.evaluate("localStorage.getItem('st.phone')"))["code"]
    check("her code copies for Josh's Glasses", code in copied and "Josh's Glasses" in copied and page.locator("#code-note").is_visible())

    # On his phone the page goes on the home screen as an app: a manifest with its icons.
    manifest = page.request.get(f"http://127.0.0.1:{PORT}/manifest.json").json()
    icons = [page.request.get(f"http://127.0.0.1:{PORT}/{i['src']}") for i in manifest.get("icons", [])]
    check("the page can go on a home screen, with its icon",
          manifest.get("display") == "standalone" and len(icons) >= 2 and all(r.ok and r.headers.get("content-type") == "image/png" for r in icons))

    page.reload()
    expect(page.locator("#status")).to_be_visible(timeout=10000)
    check("reload keeps the phone and key", "SM-F741U" in page.locator("#heard").inner_text() and page.locator("#setup").is_hidden())
    page.screenshot(path=f"{SITE}/page.png", full_page=True)
    check("no page errors", not errors)
    if errors:
        print("\n".join(errors))
    browser.close()
server.shutdown()
print(f"{sum(ok for _, ok in checks)}/{len(checks)} passed; screenshots in {SITE}")
sys.exit(0 if all(ok for _, ok in checks) else 1)
