"""Emberdeep (glasses/emberdeep/index.html) in headless Chromium at the Display's 600 x 600, with what the glasses send:
swipes as arrow keys, a pinch as Enter, Back as a step back in the page's history.

    pip install playwright && playwright install chromium
    python3 testphone/emberdeep_check.py        (CHROME=/path/to/chrome for another browser, SHOTS=folder for pictures)
"""
import functools, http.server, json, os, socketserver, sys, threading
from pathlib import Path
from playwright.sync_api import sync_playwright

GLASSES = Path(__file__).resolve().parent.parent / "glasses"
SHOTS = os.environ.get("SHOTS")
SMALLEST = 22  # px, the smallest text on the Display that stays readable

class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a):
        pass

server = socketserver.ThreadingTCPServer(("127.0.0.1", 0), functools.partial(Quiet, directory=str(GLASSES)))
threading.Thread(target=server.serve_forever, daemon=True).start()
URL = f"http://127.0.0.1:{server.server_address[1]}/emberdeep/"
bad = []

def check(what, ok, more=""):
    print(("ok    " if ok else "WRONG ") + what + ("" if ok else f"  {more}"), flush=True)
    if not ok:
        bad.append(what)

# Every piece of text drawn: the smallest size, and whatever runs off the screen.
WATCH = """(() => { window.seen = { small: 99, off: [] }; const was = CanvasRenderingContext2D.prototype.fillText;
CanvasRenderingContext2D.prototype.fillText = function (t, x, y) { const n = parseFloat(this.font.match(/([\\d.]+)px/)[1]);
  if (n < seen.small) { seen.small = n; seen.what = t; } const w = this.measureText(t).width, l = this.textAlign === "center" ? x - w / 2 : this.textAlign === "right" ? x - w : x;
  if (l < 0 || l + w > 600 || y - n / 2 < 0 || y + n / 2 > 600) seen.off.push(t); return was.apply(this, arguments); }; })()"""

# What a player looking at the screen knows, and the next tile on the way to the chests and then the boss.
LOOK = """() => { const sc = shownScreen(), items = S.fresh ? [] : SCREENS[sc].items();
const next = (t) => { const from = { [S.x + "," + S.y]: 0 }, q = [[S.x, S.y]];
  while (q.length) { const [x, y] = q.shift(); for (const [dx, dy] of DIRS) { const a = x + dx, b = y + dy, k = a + "," + b;
    if (!isWall(a, b) && !(k in from) && (tileAt(a, b) !== "B" || tileAt(t.x, t.y) === "B")) { from[k] = [x, y]; q.push([a, b]); } } }
  let c = [t.x, t.y], last = c; while (from[c]) { last = c; c = from[c]; } return last; };
let want = 0; if (sc === "dungeon") { const n = next(CHEST_AT.find((c) => !S.opened.includes(c.x + "," + c.y)) || BOSS_AT); want = DIRS.findIndex((d) => d[0] === n[0] - S.x && d[1] === n[1] - S.y); }
return { sc, labels: items.map((i) => i.label), off: items.map((i) => !!i.off), sel: ui.sel, play: !!ui.play, anim: !!ui.anim, note: ui.notices.length, menu: ui.menu, hp: S.hp, mp: S.mp,
  max: S.fresh ? 0 : stats().hp, gold: S.gold, potions: S.fresh ? 0 : S.items.potion, dir: S.dir, want, level: S.level, party: S.party, boss: !!S.battle && ENEMIES[S.battle.foes[0].key].boss }; }"""

with sync_playwright() as pw:
    browser = pw.chromium.launch(executable_path=os.environ.get("CHROME") or None)
    context = browser.new_context(viewport={"width": 600, "height": 600})
    context.add_init_script(WATCH)
    errors, small, off = [], [99, ""], set()

    def open_page():
        page = context.new_page()
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.clock.install()
        page.goto(URL)
        page.clock.run_for(600)
        return page

    def read_text(page):
        got = page.evaluate("seen")
        if got["small"] < small[0]:
            small[:] = [got["small"], got.get("what")]
        off.update(got["off"])

    page = open_page()
    look = lambda: page.evaluate(LOOK)
    state = lambda: page.evaluate("JSON.stringify(S)")
    def key(name, ms=450):
        page.keyboard.press(name)
        page.clock.run_for(ms)
    def shot(name):
        if SHOTS:
            page.screenshot(path=f"{SHOTS}/{name}.png")
    def choose(label):
        v = look()
        for _ in range((v["labels"].index(label) - v["sel"]) % len(v["labels"])):
            key("ArrowRight", 60)
        key("Enter")

    # Controls.
    check("the canvas has the keys as soon as the page opens", page.evaluate("document.activeElement === canvas"))
    key("Enter")
    check("a pinch starts the game", look()["sc"] == "town")
    choose("Dungeon")
    d = look()["dir"]
    key("ArrowRight"); key("ArrowRight"); key("ArrowLeft")
    check("swipes turn", look()["dir"] == (d + 1) % 4)
    check("hints say Pinch on the Display", page.evaluate("confirmName()") == "Pinch")
    key("ArrowDown")
    check("a swipe down opens the menu", look()["menu"] == "main")
    choose("Close")
    page.evaluate("history.back()"); page.wait_for_timeout(150); page.clock.run_for(300)
    check("the glasses' Back opens the menu and stays in the game", look()["menu"] == "main" and page.url == URL)
    shot("back")
    key("ArrowRight")
    page.evaluate("history.back()"); page.wait_for_timeout(150); page.clock.run_for(300)
    check("after a swipe, Back is the game's again", look()["menu"] is None and page.url == URL)
    check("a second Back in a row is left to the glasses", page.evaluate("!(history.state && history.state.playing)"))
    at = page.evaluate("[S.x, S.y]")
    page.evaluate("canvas.dispatchEvent(new PointerEvent('click', { bubbles: true, pointerType: '' }))"); page.clock.run_for(400)
    check("a pinch that comes as a click steps too", page.evaluate("[S.x, S.y]") != at)
    at = page.evaluate("[S.x, S.y, ui.menu]")
    page.mouse.click(300, 300); page.clock.run_for(400)
    check("a mouse does nothing", page.evaluate("[S.x, S.y, ui.menu]") == at)
    # A still screen isn't drawn again.
    page.clock.run_for(1500)
    page.evaluate("() => { window.draws = 0; const f = SCREENS.dungeon.draw; SCREENS.dungeon.draw = (...a) => { draws++; f(...a); }; }")
    page.clock.run_for(2000)
    check("a still dungeon rests", page.evaluate("draws") == 0 or look()["sc"] != "dungeon", page.evaluate("draws"))

    # The whole game, from a new hero to the win, with left, right and pinch alone; closed and opened again on the way.
    page.evaluate("newGame(); ui.title = false; ui.menu = null; ui.notices = []; ui.play = null; ui.anim = null")
    page.clock.run_for(600)
    closed, lost, won, taken = 0, 0, False, set()
    for n in range(2500):
        v = look()
        name = v["sc"] + (("-" + v["menu"]) if v["menu"] else "") + ("-boss" if v["boss"] else "") + ("-play" if v["play"] else "")
        if name not in taken and not v["anim"]:
            taken.add(name); shot(name)
        if n % 60 == 59:
            read_text(page)
            before = state()
            page.close()
            page = open_page()
            closed += 1
            lost += state() != before
            key("Enter", 600)
        elif v["anim"] or v["play"]: page.clock.run_for(100 if v["anim"] else 850)
        elif v["note"]: key("Enter")
        elif v["sc"] == "win": won = True; read_text(page); break
        elif v["sc"] == "town":
            choose("Tavern" if len(v["party"]) < 2 and v["gold"] >= 40 else "Shop" if v["potions"] < 4 and v["gold"] >= 22 else "Inn" if v["hp"] < v["max"] else "Dungeon")
        elif v["sc"] == "tavern":
            who = [l for l in ("Healer", "Archer") if not v["off"][v["labels"].index(l)] and l.lower() not in v["party"]]
            choose(who[0] if who and len(v["party"]) < 2 else "Back")
        elif v["sc"] == "shop": choose("Potion" if v["potions"] < 4 and v["gold"] >= 22 else "Back")
        elif v["sc"] == "battle":
            if v["menu"]: choose({"items": "Potion", "spells": "Fire"}.get(v["menu"], v["labels"][0]))
            else: choose("Item" if v["hp"] < v["max"] / 2 and v["potions"] else "Spell" if v["boss"] and v["mp"] >= 4 else "Attack")
        elif v["menu"]: choose("Stay" if v["menu"] == "stairs" else "Close")
        else:
            turn = (v["want"] - v["dir"]) % 4
            key("Enter" if turn == 0 else "ArrowLeft" if turn == 3 else "ArrowRight", 260)
    check("the game can be won with left, right and pinch alone", won, look())
    check(f"closed and opened {closed} times, it went on exactly where it was", closed > 2 and lost == 0, lost)
    check(f"no text under {SMALLEST} px", small[0] >= SMALLEST, small)
    check("no text runs off the screen", not off, off)

    # Storage that refuses, and a save that isn't one.
    for what, script in (("with storage blocked", "Storage.prototype.setItem = Storage.prototype.getItem = () => { throw Error('no') }"),
                         ("with a broken save", "localStorage.setItem('emberdeep-save-1', '{\"level\":3')")):
        other = browser.new_context(viewport={"width": 600, "height": 600})
        other.add_init_script(script)
        p = other.new_page()
        p.on("pageerror", lambda e: errors.append(str(e)))
        p.goto(URL); p.wait_for_timeout(400); p.keyboard.press("Enter"); p.wait_for_timeout(200)
        check(f"{what}, a new game starts", p.evaluate("S.screen") == "town")
        other.close()

    icon = json.loads((GLASSES / "emberdeep/.well-known/meta-wearables-manifest.json").read_text())["appearance"]["icon"]["src"]
    check("the icon the Display reads is there", (GLASSES / "emberdeep/.well-known" / icon).resolve().is_file())
    check("no errors on the page", not errors, errors)
    browser.close()

sys.exit(f"{len(bad)} wrong" if bad else 0)
