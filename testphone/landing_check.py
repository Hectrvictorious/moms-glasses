#!/usr/bin/env python3
"""Josh's Glasses against The Landing itself, with no phone and no glasses.

Three real programs, each as it ships, on one made-up day with a throwaway key:
  - Josh's Glasses' own code for The Landing, the Display card and Claude's tools, run at a desk (testphone/desk);
  - The Landing's real phone app (site/index.html, app.js, page.js) in a real browser;
  - The Landing's real morning-pass tools (tools/landing_sync.py), which collect the phone's taps, check each one
    against what a tap may change, and publish the next edition.
They talk through a pretend relay, a pretend editions branch and a pretend GitHub that takes the page's taps into the
site's sealed copy, all on this computer: nothing reaches ntfy.sh or GitHub.

It checks that the glasses read the day as the page does, that a tap on either side shows on the other, that the
morning pass takes every tap the glasses make (none refused), that the next edition settles them, that a refusing
relay loses nothing, and that Claude's tools say and do the right thing. It draws the card in the Display simulator
(kit-fake's own renderer) for screenshots.

Run:  python3 testphone/landing_check.py --landing ../the-landing --desk testphone/desk/build/install/desk/bin/desk --out out
Needs: pip install playwright cryptography; Chromium (playwright install chromium)."""
import argparse, base64, datetime, functools, json, mimetypes, os, re, shutil, subprocess, sys, tempfile, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse
from zoneinfo import ZoneInfo

from playwright.sync_api import sync_playwright

ET = ZoneInfo('America/New_York')
FAILS = []


def check(ok, what):
    print(('ok    ' if ok else 'FAIL  ') + what, flush=True)
    if not ok: FAILS.append(what)
    return ok


# ---------- the pretend relay, editions branch and site ----------

class World:
    def __init__(self, site, sim):
        self.site, self.sim = site, sim
        self.lock = threading.Lock()
        self.topics = {}        # topic -> [(id, time, body)]
        self.edition = None     # the editions branch's edition.json
        self.copy = []          # the site's sealed copy (data/sync.json): the taps the page handed to GitHub
        self.refuse = 0         # how many posts to answer 429, as ntfy.sh does past its limit


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def reply(self, code, body=b'', kind='application/json'):
        self.send_response(code)
        self.send_header('Content-Type', kind)
        self.send_header('Content-Length', str(len(body)))
        self.send_header('Cache-Control', 'no-store')
        self.end_headers()
        self.wfile.write(body)

    def static(self, root, rel):
        path = os.path.realpath(os.path.join(root, rel))
        if not path.startswith(os.path.realpath(root) + os.sep) or not os.path.isfile(path): return self.reply(404)
        kind = mimetypes.guess_type(path)[0] or 'application/octet-stream'
        with open(path, 'rb') as fh: self.reply(200, fh.read(), kind)

    def do_GET(self):
        W = self.server.world; u = urlparse(self.path)
        if u.path == '/edition.json': return self.reply(200, W.edition) if W.edition else self.reply(404)
        if u.path == '/site/data/sync.json':
            with W.lock: events = list(W.copy)
            return self.reply(200, json.dumps({'events': events}).encode()) if events else self.reply(404)
        m = re.match(r'^/relay/([A-Za-z0-9_-]+)/json$', u.path)
        if m:
            with W.lock: msgs = list(W.topics.get(m.group(1), []))
            lines = [json.dumps({'id': i, 'time': t, 'event': 'message', 'topic': m.group(1), 'message': b}) for i, t, b in msgs]
            return self.reply(200, ('\n'.join(lines) + '\n').encode() if lines else b'', 'application/x-ndjson')
        if u.path.startswith('/site/'): return self.static(W.site, u.path[len('/site/'):])
        if u.path.startswith('/sim/'): return self.static(W.sim, u.path[len('/sim/'):])
        self.reply(404)

    def do_POST(self):
        W = self.server.world; u = urlparse(self.path)
        body = self.rfile.read(int(self.headers.get('Content-Length') or 0)).decode('utf-8', 'replace')
        m = re.match(r'^/relay/([A-Za-z0-9_-]+)$', u.path)
        if not m: return self.reply(404)
        with W.lock:
            if W.refuse > 0:
                W.refuse -= 1
                return self.reply(429, b'{"code":42901,"error":"limit reached"}')
            mid = base64.urlsafe_b64encode(os.urandom(9)).decode()
            W.topics.setdefault(m.group(1), []).append((mid, int(time.time()), body))
        self.reply(200, json.dumps({'id': mid, 'event': 'message', 'topic': m.group(1)}).encode())


def serve(world):
    httpd = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
    httpd.world = world
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    return httpd, f'http://127.0.0.1:{httpd.server_address[1]}/'


# ---------- a made-up day ----------

def made_up_export(root, today):
    """The page's database as the morning pass exports it: one folder per collection, one file per document. All of it
    invented for the test."""
    d = datetime.date.fromisoformat(today)
    day = lambda n: (d + datetime.timedelta(days=n)).isoformat()
    at = lambda ymd, hh, mm: datetime.datetime(*map(int, ymd.split('-')), hh, mm, tzinfo=ET).astimezone(datetime.timezone.utc).isoformat(timespec='milliseconds').replace('+00:00', 'Z')
    docs = {
        'areas/home': {'title': 'Home', 'order': 1},
        'areas/church': {'title': 'Church', 'order': 2},
        'loops/L1': {'title': "Draft Sunday's sermon outline", 'area': 'church', 'status': 'open', 'kind': 'task', 'firstStep': 'Open last week\'s notes', 'minutes': 25},
        'loops/L2': {'title': 'Order the furnace filter', 'area': 'home', 'status': 'open', 'kind': 'task'},
        'loops/R1': {'title': 'Call the plumbing supply about the faucet', 'kind': 'reminder', 'due': today, 'time': '10:30', 'repeat': '', 'status': 'open'},
        'loops/R2': {'title': 'Take out the recycling', 'kind': 'reminder', 'due': day(-7), 'time': 'evening', 'repeat': 'weekly', 'status': 'open'},
        'loops/R3': {'title': 'Return the library books', 'kind': 'reminder', 'due': day(-2), 'repeat': '', 'status': 'open'},
        'loops/R4': {'title': 'Renew the car registration', 'kind': 'reminder', 'due': day(5), 'repeat': '', 'status': 'open'},
        'days/' + day(-1): {'date': day(-1), 'nameTheDay': 'A quiet Thursday.', 'today': [{'id': 'y1', 'title': 'Coffee', 'time': '8:30 AM', 'kind': 'rhythm'}], 'ticks': {'y1': at(day(-1), 8, 40)}},
        'days/' + today: {
            'date': today, 'long': d.strftime('%A, %B ') + str(d.day), 'edition': 'Morning edition', 'nameTheDay': 'A day for small steps.',
            'today': [
                {'id': 't1', 'title': 'Coffee', 'time': '8:30 AM', 'kind': 'rhythm'},
                {'id': 't2', 'title': 'Walk the dog', 'time': '3:00 PM', 'kind': 'rhythm'},
                {'id': 't3', 'title': "Draft Sunday's sermon outline", 'time': '1:00 PM', 'kind': 'task', 'loopId': 'L1', 'area': 'church'},
                {'id': 't4', 'title': 'Staff call', 'time': '11:00 AM', 'kind': 'event'},
                {'id': 't5', 'title': 'Keyboard practice', 'time': 'Evening', 'kind': 'rhythm'},
            ],
            'ticks': {'t1': at(today, 8, 35)},
            'oneThing': {'title': "Draft Sunday's sermon outline", 'loopId': 'L1', 'firstStep': "Open last week's notes", 'minutes': 25, 'why': 'Sunday comes fast.'},
            'areas': {},
        },
        'inbox/P1': {'kind': 'capture', 'ref': 'add/reminder', 'text': 'New reminder: Email the deacons', 'at': at(today, 7, 0), 'day': today, 'handled': False,
                     'value': json.dumps({'t': 'Email the deacons', 'due': today, 'time': 'afternoon', 'repeat': ''})},
        'habits/H1': {'title': 'Keyboard every evening', 'tiny': 'play one scale', 'anchor': 'dinner ends', 'status': 'building', 'startedOn': day(-4), 'rhythmId': 't5', 'days': {}},
        'meta/config': {'owner': 'test'},
        'meta/sync': {'folded': {}},
    }
    for p, v in docs.items():
        col, did = p.split('/')
        os.makedirs(os.path.join(root, col), exist_ok=True)
        with open(os.path.join(root, col, did + '.json'), 'w') as fh: json.dump(v, fh)


def save_collected(export, out):
    """What the agent does after collect: saves each changed document back into the page's database (the export)."""
    for entry in json.load(open(os.path.join(out, 'changed.json'))):
        dest = os.path.join(export, entry['collection'], entry['doc_id'] + '.json')
        if entry['mode'] == 'delete':
            if os.path.exists(dest): os.remove(dest)
            continue
        os.makedirs(os.path.dirname(dest), exist_ok=True)
        shutil.copyfile(entry['file'], dest)


# ---------- the Display simulator ----------

SIM_PAGE = '''<!doctype html><html><head><meta charset="utf-8">
<link rel="stylesheet" href="https://fonts.googleapis.com/css2?family=Inter:wght@400;700&family=Material+Symbols+Rounded:opsz,wght,FILL,GRAD@24,400,0..1,0&display=block">
<link rel="stylesheet" href="display.css">
<style>body { margin: 0; background: #000; } .lens { padding: 0; }</style>
</head><body><div class="lens"><div class="vd-screen" id="screen"></div></div>
<script src="renderer.js"></script>
<script>
window.clicks = [];
window.showCards = cards => { window.view = VisorDisplay.briefing(cards, document.getElementById("screen"), { cardClick(card, id) { window.clicks.push(id); }, back() {} }); };
</script></body></html>'''


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--landing', required=True, help="a checkout of The Landing's repository")
    ap.add_argument('--desk', required=True, help='testphone/desk, built with installDist')
    ap.add_argument('--out', default='landing-check-out')
    ap.add_argument('--chrome', default=os.environ.get('CHROME', ''), help="a Chrome or Chromium to use instead of Playwright's own")
    a = ap.parse_args()
    landing, desk_bin, out = os.path.abspath(a.landing), os.path.abspath(a.desk), os.path.abspath(a.out)
    os.makedirs(out, exist_ok=True)
    work = tempfile.mkdtemp(prefix='landing-check-')
    export, sim, sermons, ddir = (os.path.join(work, n) for n in ('export', 'sim', 'sermons', 'desk'))
    for p in (sim, sermons, ddir): os.makedirs(p)
    today = datetime.datetime.now(ET).date().isoformat()
    made_up_export(export, today)
    with open(os.path.join(sermons, 'm1700000000000.txt'), 'w') as fh:
        fh.write('The Neighbor on the Road\n\nA made-up manuscript for the test. Who is my neighbor, he asked.\n\nThe one who showed mercy.\n')
    key = base64.urlsafe_b64encode(os.urandom(32)).decode().rstrip('=')
    keyf = os.path.join(work, 'key.txt')
    with open(keyf, 'w') as fh: fh.write(key)
    with open(os.path.join(sim, 'index.html'), 'w') as fh: fh.write(SIM_PAGE)

    world = World(os.path.join(landing, 'site'), sim)
    httpd, base = serve(world)
    relay, edition = base + 'relay/', base + 'edition.json'

    def desk(*args):
        r = subprocess.run([desk_bin, '--dir', ddir, '--key-file', keyf, '--edition', edition, '--relay', relay,
                            '--archive', base + 'site/data/sync.json', '--sermons', sermons] + list(args),
                           capture_output=True, text=True, timeout=180)
        if r.returncode != 0: raise SystemExit('the desk failed on %s: %s' % (args[0], r.stderr.strip()[-800:]))
        return json.loads(r.stdout.strip().splitlines()[-1])

    def agent(cmd, out_dir, *extra):
        r = subprocess.run([sys.executable, os.path.join(landing, 'tools', 'landing_sync.py'), cmd, '--export', export,
                            '--key-file', keyf, '--out', out_dir, '--relay', relay, '--site', base + 'site/', '--taps', base + 'taps.json'] + list(extra),
                           capture_output=True, text=True, timeout=600)
        lines = r.stdout.strip().splitlines()
        if not lines: raise SystemExit('the morning pass printed nothing (%s): %s' % (cmd, r.stderr.strip()[-800:]))
        return json.loads(lines[-1])

    def publish(name):
        o = os.path.join(work, name)
        res = agent('publish', o, '--via', 'relay')
        check(res.get('ok') is True and res.get('via') == 'relay', 'the morning pass publishes %s (%s)' % (name, json.dumps({k: res.get(k) for k in ('documents', 'parts', 'via')})))
        world.edition = open(os.path.join(o, 'edition.json'), 'rb').read()
        return res

    # 1. The morning pass publishes the day; the glasses take it in.
    publish('edition-1')
    s = desk('sync')
    t = s['today']
    check(t and t['date'] == today and t['isToday'], 'the glasses read today\'s edition (%s)' % (t and t['date']))
    rem = [r['title'] for r in t['reminders']]
    check(rem == ['Return the library books', 'Call the plumbing supply about the faucet', 'Email the deacons', 'Take out the recycling'],
          'the glasses list the reminders as the page orders them: %s' % rem)
    check([i['key'] for i in t['items']] == ['i/t1', 'i/t2', 'i/t3', 'i/t4', 'i/t5'] and [i['done'] for i in t['items']] == [True, False, False, False, False],
          "the glasses read the day's list and its ticks")
    check(t['one'] and t['one']['itemKey'] == 'i/t3', 'the one thing is the sermon outline, which is on the list')

    with sync_playwright() as pw:
        browser = pw.chromium.launch(executable_path=a.chrome) if a.chrome else pw.chromium.launch()
        ctx = browser.new_context(viewport={'width': 412, 'height': 915})
        ctx.add_init_script('window.__LANDING_TEST__ = { noSW: true, relay: %s, archive: %s, edition: %s };' % (
            json.dumps(relay), json.dumps(base + 'site/data/sync.json'), json.dumps(edition)))
        # The page hands its taps to GitHub, which puts them in the site's sealed copy a few minutes later; here, at once.
        ctx.add_init_script("localStorage.setItem('tl.gh', JSON.stringify({ key: 'github_pat_' + 'T'.repeat(60) }));")

        def handover(route):
            cors = {'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Headers': '*, Authorization'}
            if route.request.method == 'POST':
                envs = json.loads(json.loads(route.request.post_data)['inputs']['taps'])
                with world.lock: world.copy += [dict(e, rt=int(time.time())) for e in envs]
            route.fulfill(status=204, headers=cors)

        ctx.route('https://api.github.com/**', handover)
        page = ctx.new_page(); errors = []
        page.on('pageerror', lambda e: errors.append(str(e)))
        page.goto(base + 'site/index.html#join=' + key)
        page.wait_for_selector('button[data-act="tick"]', timeout=30000)

        def page_lists():
            return page.evaluate('''() => {
              const read = act => [...document.querySelectorAll('button[data-act="' + act + '"]')].map(b => ({
                id: b.dataset.id, on: b.getAttribute('aria-pressed') === 'true', title: b.closest('.trow').querySelector('.ttitle').textContent }));
              return { rem: read('remtick'), tick: read('tick') };
            }''')

        def page_sync():
            page.evaluate('() => window.LandingApp.sync()')
            page.wait_for_timeout(600)

        def glasses_lists(t):
            return ([{'title': r['title'], 'on': r['done']} for r in t['reminders']],
                    [{'title': i['title'], 'on': i['done']} for i in t['items'] if i['tickable']])

        def same_as_page(t, what):
            pl = page_lists()
            g_rem, g_tick = glasses_lists(t)
            p_rem = [{'title': r['title'], 'on': r['on']} for r in pl['rem']]
            p_tick = [{'title': r['title'], 'on': r['on']} for r in pl['tick']]
            check(g_rem == p_rem, what + ': the reminders match the page%s' % ('' if g_rem == p_rem else ' (glasses %s, page %s)' % (g_rem, p_rem)))
            check(g_tick == p_tick, what + ': the day\'s list matches the page%s' % ('' if g_tick == p_tick else ' (glasses %s, page %s)' % (g_tick, p_tick)))

        # 2. The page and the glasses show the same day.
        same_as_page(t, 'Morning')

        # 3. The card, drawn by the Display simulator.
        page2 = ctx.new_page()
        desk('simulator', sim)

        def card_shots(tag):
            c = desk('card')
            check(c['problem'] is None, 'the card is one Visor takes (%s)' % (c['problem'] or 'no problem'))
            page2.goto(base + 'sim/index.html')
            page2.evaluate('cards => window.showCards(cards)', [c['card']])
            page2.wait_for_timeout(1500)
            page2.locator('#screen').screenshot(path=os.path.join(out, 'display-%s-briefing.png' % tag))
            page2.evaluate('() => window.view.select()')
            page2.wait_for_timeout(800)
            page2.locator('#screen').screenshot(path=os.path.join(out, 'display-%s-detail.png' % tag))
            return c['card']

        card = card_shots('morning')
        face = json.dumps(card['layout'])
        check('4 to go' in face or '7 to go' in face, 'the card says how many are left')

        def ids(node):
            got = [(node.get('id'), node)] if node.get('id') else []
            for ch in node.get('children') or []: got += ids(ch)
            return got

        def row_id(card, title):
            for i, n in ids(card['detail']['root']):
                if title in json.dumps(n): return i
            return None

        walk = row_id(card, 'Walk the dog')
        check(walk is not None and walk.startswith('d-'), 'the open card has a line to tap for Walk the dog')

        # 4. Josh taps and talks: a tap on the card, Claude's tools, a reminder still being filed, something new.
        r = desk('click', walk)
        check(r.get('wrote') == 1 and r['status']['waiting'] == 0, 'a tap on the card checks Walk the dog off and sends it')
        r = desk('click', walk)
        check(r.get('wrote') == 0, 'a second tap on the same (now old) line changes nothing')
        r = desk('tool', 'landing_check_off', json.dumps({'item': 'plumbing supply'}))
        check(not r['error'] and 'Checked off "Call the plumbing supply about the faucet"' in r['text'], 'Claude checks off a reminder from a few words: ' + r['text'])
        r = desk('tool', 'landing_check_off', json.dumps({'item': 'the sermon outline'}))
        check(not r['error'] and "Draft Sunday's sermon outline" in r['text'], 'Claude checks off a task on the list: ' + r['text'])
        r = desk('tick', 'p/P1')
        check(len(r['wrote']) == 1 and r['wrote'][0]['d']['ref'] == 'add/done/P1', 'a reminder still being filed gets a note that it was done')
        r = desk('tool', 'landing_add', json.dumps({'text': 'call Sam about the youth retreat'}))
        check(not r['error'] and 'Sent to The Landing' in r['text'], 'Claude sends something new to The Landing: ' + r['text'])
        r = desk('tool', 'landing_check_off', json.dumps({'item': 'walk'}))
        check('already checked off' in r['text'], 'Claude hears that a line is already checked off: ' + r['text'])
        r = desk('tool', 'landing_check_off', json.dumps({'item': 'zebra'}))
        check(r['error'] and 'The lines are' in r['text'], 'Claude hears which lines there are when nothing fits')
        r = desk('tool', 'landing_today')
        check(not r['error'] and 'Left (' in r['text'] and 'Walk the dog' in r['text'], "Claude reads today's list")
        with open(os.path.join(out, 'claude-reads-today.txt'), 'w') as fh: fh.write(r['text'] + '\n')

        # 5. The page sees the glasses' taps.
        page_sync()
        t = desk('today')
        same_as_page(t, "After the glasses' taps")

        # 6. Josh taps on the page; the glasses see it.
        page.click('button[data-act="tick"][data-id="t5"]')
        page.click('button[data-act="remtick"][data-id="R2"]')
        page.wait_for_function('() => window.LandingApp.status().waiting === 0', timeout=60000)      # it gathers taps for 15 s
        check(len(world.copy) > 0, "the page's taps go out through GitHub")
        t = desk('sync')['today']
        check(next(i for i in t['items'] if i['key'] == 'i/t5')['done'], 'a tap on the page reaches the glasses (Keyboard practice)')
        check(next(r for r in t['reminders'] if r['title'] == 'Take out the recycling')['done'], 'a reminder done on the page is done on the glasses')
        same_as_page(t, "After the page's taps")
        card_shots('afternoon')

        # 7. The morning pass takes every tap, the glasses' and the page's, and refuses none.
        c1 = os.path.join(work, 'collect-1')
        res = agent('collect', c1)
        rejected = json.load(open(os.path.join(c1, 'rejected.json')))
        check(res.get('ok') and res.get('taps') == 8 and res.get('rejected') == 0 and res.get('held') == 0,
              'the morning pass takes all 8 taps (5 from the glasses, 3 from the page): %s %s' % (json.dumps(res), json.dumps(rejected)))
        changed = {e['collection'] + '/' + e['doc_id']: json.load(open(e['file'])) for e in json.load(open(os.path.join(c1, 'changed.json')))}
        dayd = changed.get('days/' + today, {})
        check(bool(dayd.get('ticks', {}).get('t2')) and bool(dayd.get('ticks', {}).get('t5')), "the day's ticks hold Walk the dog (glasses) and Keyboard practice (page)")
        check(changed.get('loops/L1', {}).get('status') == 'done' and changed['loops/L1'].get('doneVia') == 'glasses', 'the sermon outline is done, by the glasses')
        check(changed.get('loops/R1', {}).get('status') == 'done', 'the plumbing reminder is done')
        check(changed.get('loops/R2', {}).get('doneVia') == 'page', 'the recycling is done, by the page')
        check(changed.get('habits/H1', {}).get('days', {}).get(today) == 'yes', "the habit got its yes from the page's tick")
        refs = sorted(v.get('ref') for p, v in changed.items() if p.startswith('inbox/'))
        check(refs == ['add/done/P1', 'add/other'], 'two notes reach the inbox: the reminder done and the new thing (%s)' % refs)

        # 8. The next edition settles them: the taps fold in, nothing shows twice, nothing goes back.
        save_collected(export, c1)
        publish('edition-2')
        t = desk('sync')['today']
        ops = json.load(open(os.path.join(ddir, 'ops.json')))
        check(ops == [], 'the glasses let go of the taps the new edition took in (%d left)' % len(ops))
        check([i['done'] for i in t['items']] == [True, True, True, False, True], "the new edition carries every tick")
        page_sync()
        check(page.evaluate('() => window.LandingApp.status().taps') == 0, 'the page lets go of its taps too')
        same_as_page(t, 'After the next edition')

        # 9. The relay says "not now": the tap waits on the phone, then goes.
        world.refuse = 1
        r = desk('tick', 'i/t2', 'undo')
        check(r['status']['waiting'] == 1, 'a refused tap waits on the phone')
        check(not next(i for i in desk('today')['items'] if i['key'] == 'i/t2')['done'], 'and shows on the glasses at once')
        r = desk('flush')
        check(r['waiting'] == 0, 'and goes when the relay takes it again')
        page_sync()
        same_as_page(desk('today'), 'After the refused tap')
        c2 = os.path.join(work, 'collect-2')
        res = agent('collect', c2)
        check(res.get('taps') == 1 and res.get('rejected') == 0, 'the morning pass takes the put-back tap too: %s' % json.dumps(res))

        # 10. A sermon on the Display, and off again.
        r = desk('tool', 'sermon_show', json.dumps({'title': 'neighbor'}))
        check(not r['error'] and (r.get('prompter') or '').startswith('The Neighbor on the Road'), 'Claude puts the sermon on the teleprompter: ' + r['text'])
        r = desk('tool', 'sermon_close')
        check(not r['error'] and r.get('prompter') is None, 'and takes it off')
        r = desk('tool', 'sermon_show', json.dumps({'title': 'zebra'}))
        check(r['error'] and 'The Neighbor on the Road' in r['text'], 'an unknown title lists the manuscripts there are')

        specs = desk('specs')
        names = [s['name'] for s in specs]
        check(names == ['landing_today', 'landing_check_off', 'landing_add', 'sermon_show', 'sermon_close'] and
              all(re.match(r'^[A-Za-z][A-Za-z0-9_-]{0,39}$', n) for n in names), 'the tools have names Visor takes: %s' % names)
        check(not errors, 'the page ran with no errors%s' % (': ' + '; '.join(errors[:3]) if errors else ''))
        browser.close()
    httpd.shutdown()
    shutil.rmtree(work, ignore_errors=True)
    print(('%d problems' % len(FAILS)) if FAILS else 'all checks passed')
    sys.exit(1 if FAILS else 0)


if __name__ == '__main__':
    main()
