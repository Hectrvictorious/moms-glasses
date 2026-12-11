// Josh's side of the bridge: finds her phone by its hello, shows what it reports, and sends the few asks it takes.
import { seal, open, parseCode, makePageKeys, pageKeyText, helloTopic, openHello } from './crypto.js';

const NTFY = 'https://ntfy.sh';
const $ = (id) => document.getElementById(id);

const store = {
  get(key, fallback) {
    try {
      return JSON.parse(localStorage.getItem('st.' + key)) ?? fallback;
    } catch {
      return fallback;
    }
  },
  set(key, value) {
    try {
      localStorage.setItem('st.' + key, JSON.stringify(value));
    } catch {
      // A full or blocked store only costs the page its memory between visits.
    }
  },
};

// IndexedDB keeps the page's key pair: a CryptoKey can't go in localStorage, and its private half can't be read out.
function idb() {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open('super-twila-bridge', 1);
    req.onupgradeneeded = () => req.result.createObjectStore('keys');
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}
async function idbGet(name) {
  const db = await idb();
  return new Promise((resolve, reject) => {
    const q = db.transaction('keys').objectStore('keys').get(name);
    q.onsuccess = () => resolve(q.result);
    q.onerror = () => reject(q.error);
  });
}
async function idbPut(name, value) {
  const db = await idb();
  return new Promise((resolve, reject) => {
    const t = db.transaction('keys', 'readwrite');
    t.objectStore('keys').put(value, name);
    t.oncomplete = () => resolve();
    t.onerror = () => reject(t.error);
  });
}

const KEEP = {
  switched_off: 'Keep it on is switched off.',
  no_link: 'Waiting for the glasses to connect.',
  not_worn: 'Starts by itself when the glasses go on.',
  on: 'On, and kept on.',
  starting: 'Turning it on.',
  held_off: 'Stopped by hand. Back on the next time the glasses go on.',
  other_mode: 'Hearing correction is running.',
  after_sound: 'Back on when the call or the sound ends.',
  after_video: 'Back on when the video ends.',
  after_unused: 'The glasses paused it after a while unused. Back on shortly.',
  after_warm: 'Paused while the glasses are warm. Back on in a few minutes.',
  bouncing: 'It keeps ending soon after it starts, so it waits longer before the next try.',
  retrying: 'The glasses did not answer. Trying again shortly.',
  refused: 'The glasses refused it. Trying again in a few minutes.',
  gave_up: 'The glasses refused it. It tries again the next time they go on.',
};
const TROUBLE = new Set(['bouncing', 'retrying', 'refused', 'gave_up']);
const ACTS = {
  check: 'Check now',
  focus_on: 'Turn hearing help on',
  boost_up: 'Voice boost up',
  boost_down: 'Voice boost down',
  reconnect: 'Reconnect the glasses',
  send_log: 'Get her log',
  update: 'Install the latest update',
};

let keys = null;
let helloAt = null;
let phone = null;
let note = '';
let timer = null;
let quickUntil = 0;
const state = { report: store.get('report', null), asks: store.get('asks', {}), logs: {}, offer: null };

async function usePhone(saved) {
  const code = saved && (await parseCode(saved.code));
  phone = code ? { ...code, label: saved.label, app: saved.app } : null;
}

async function poll(topic, sinceKey) {
  const since = store.get(sinceKey, '12h');
  const res = await fetch(`${NTFY}/${topic}/json?poll=1&since=${encodeURIComponent(since)}`, { cache: 'no-store' });
  if (!res.ok) throw new Error(`ntfy answered ${res.status}`);
  const events = (await res.text())
    .split('\n')
    .filter(Boolean)
    .map((line) => {
      try {
        return JSON.parse(line);
      } catch {
        return null;
      }
    })
    .filter((e) => e && e.event === 'message');
  if (events.length) store.set(sinceKey, events[events.length - 1].id);
  return events;
}

async function hellos() {
  for (const e of await poll(helloAt, 'since.hello')) {
    const plain = await openHello(keys.privateKey, e.message || '');
    if (!plain) continue;
    let hello;
    try {
      hello = JSON.parse(plain);
    } catch {
      continue;
    }
    if (!(await parseCode(hello.code))) continue;
    const known = store.get('phone', null);
    const saved = { code: hello.code, label: hello.phone, app: hello.app, t: hello.t };
    if (!known) {
      store.set('phone', saved);
      await usePhone(saved);
    } else if (known.code === hello.code) {
      store.set('phone', { ...known, app: hello.app, t: hello.t });
      phone.app = hello.app;
    } else if (!state.offer || state.offer.t < hello.t) {
      // A phone with a new code: a reinstall, or someone else's. Josh says which.
      state.offer = saved;
    }
  }
}

async function reports() {
  for (const e of await poll(phone.up, 'since.up')) {
    const plain = await open(phone.key, 'u', e.message || '');
    if (!plain) continue;
    let r;
    try {
      r = JSON.parse(plain);
    } catch {
      continue;
    }
    if (r.kind === 'status') {
      if (!state.report || r.t >= state.report.t) {
        state.report = r;
        store.set('report', r);
      }
    } else if (r.kind === 'done' && r.ask) {
      const a = state.asks[r.ask] || { act: '?', t: r.t };
      Object.assign(a, { ok: r.ok, words: r.words, doneAt: r.t });
      state.asks[r.ask] = a;
    } else if (r.kind === 'log' && r.ask) {
      const log = (state.logs[r.ask] ||= { parts: r.parts, got: {} });
      log.got[r.part] = r.lines || [];
    }
  }
  const kept = Object.entries(state.asks).sort((a, b) => b[1].t - a[1].t).slice(0, 20);
  state.asks = Object.fromEntries(kept);
  store.set('asks', state.asks);
}

async function ask(act) {
  if (!phone) return;
  const a = { id: crypto.randomUUID(), t: Date.now(), act };
  state.asks[a.id] = { act, t: a.t };
  render();
  try {
    const res = await fetch(`${NTFY}/${phone.down}`, { method: 'POST', body: await seal(phone.key, 'd', JSON.stringify(a)) });
    if (!res.ok) throw new Error(`ntfy answered ${res.status}`);
  } catch (e) {
    Object.assign(state.asks[a.id], { ok: false, words: `Couldn't send it: ${e.message}.` });
  }
  store.set('asks', state.asks);
  quickUntil = Date.now() + 90_000;
  render();
  schedule(1500);
}

function schedule(ms) {
  clearTimeout(timer);
  timer = setTimeout(tick, ms);
}

// ntfy.sh allows one request every 5 seconds from an address over time, so the page asks sparingly.
let helloPolledAt = 0;

async function tick() {
  if (document.hidden) return;
  let wait = Date.now() < quickUntil ? 3000 : 15000;
  try {
    if (keys) {
      // Once her phone is known, a new hello (a reinstall) is looked for every few minutes.
      if (!phone || Date.now() - helloPolledAt > 180_000) {
        await hellos();
        helloPolledAt = Date.now();
      }
      if (phone) await reports();
    }
    note = '';
  } catch (e) {
    note = `Can't reach ntfy right now (${e.message}).`;
    wait = 60_000;
  }
  render();
  schedule(wait);
}

function ago(t) {
  const s = Math.max(0, (Date.now() - t) / 1000);
  if (s < 60) return 'just now';
  if (s < 3600) return `${Math.round(s / 60)} min ago`;
  if (s < 86400) return `${Math.round(s / 3600)} h ago`;
  return new Date(t).toLocaleString();
}

const time = (t) => new Date(t).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
const signed = (n) => (n > 0 ? `+${n}` : `${n}`);

function rows(r) {
  const out = [];
  const link = { connected: ['Connected', 'good'], connecting: ['Connecting', 'warn'], off: ['Not connected', 'bad'], none: ['No glasses set up', 'bad'] }[r.link] || ['Unknown', ''];
  out.push(['Glasses', link[0], link[1]]);
  if (r.worn != null) out.push(['Wearing them', r.worn ? 'Yes' : 'No', '']);
  const focus = { on: ['On', 'good'], paused: ['Paused', 'warn'], off: ['Off', ''] }[r.focus] || ['Unknown', ''];
  out.push(['Hearing help', focus[0], TROUBLE.has(r.keep) ? 'bad' : focus[1], KEEP[r.keep]]);
  if (r.boost != null) out.push(['Voice boost', signed(r.boost), '']);
  if (r.battery != null) out.push(['Glasses battery', `${r.battery}%${r.charging ? ', charging' : ''}`, r.battery <= 15 && !r.charging ? 'bad' : '']);
  if (r.phone != null) out.push(['Phone battery', `${r.phone}%`, r.phone <= 15 ? 'bad' : '']);
  const app = [`Super Twila ${r.app || '?'}`, r.newer ? 'warn' : '', r.newer ? `${r.newer} is out.` : 'Up to date.'];
  app[2] += r.installs ? ' Updates install themselves.' : ' Updates need "Install unknown apps" allowed on her phone.';
  out.push(['App', ...app]);
  return out;
}

function render() {
  $('setup').hidden = !!keys;
  $('waiting').hidden = !keys || !!phone;
  $('status').hidden = !phone;
  const r = state.report;
  $('heard').textContent = note || (!keys
    ? 'Not set up yet.'
    : !phone
      ? "Her phone hasn't said hello yet."
      : r
        ? `${phone.label} · last heard ${ago(r.t)}`
        : `${phone.label} · waiting for the first report`);

  const dl = $('rows');
  dl.replaceChildren();
  if (r) {
    for (const [name, value, tone, small] of rows(r)) {
      const dt = document.createElement('dt');
      dt.textContent = name;
      const dd = document.createElement('dd');
      dd.textContent = value;
      if (tone) dd.className = tone;
      if (small) {
        const s = document.createElement('small');
        s.textContent = small;
        dd.append(s);
      }
      dl.append(dt, dd);
    }
  }

  const offer = state.offer;
  let banner = document.getElementById('offer');
  if (offer && !banner) {
    banner = document.createElement('section');
    banner.id = 'offer';
    $('status').before(banner);
  }
  if (banner) {
    banner.hidden = !offer;
    if (offer) {
      banner.replaceChildren();
      const p = document.createElement('p');
      p.textContent = `A phone with a new code said hello (${offer.label}, Super Twila ${offer.app}, ${ago(offer.t)}). ` +
        'Reinstalling Super Twila does this. Use it only if it is hers.';
      const use = document.createElement('button');
      use.className = 'primary';
      use.textContent = 'Use this phone';
      use.onclick = async () => {
        store.set('phone', offer);
        store.set('since.up', '12h');
        store.set('report', null);
        state.report = null;
        state.offer = null;
        await usePhone(offer);
        schedule(0);
      };
      const ignore = document.createElement('button');
      ignore.textContent = 'Ignore';
      ignore.onclick = () => {
        state.offer = null;
        render();
      };
      banner.append(p, use, ignore);
    }
  }

  const list = $('results');
  list.replaceChildren();
  const asks = Object.values(state.asks).sort((a, b) => b.t - a.t).slice(0, 8);
  for (const a of asks) {
    const li = document.createElement('li');
    const waiting = a.words == null;
    const late = waiting && Date.now() - a.t > 120_000;
    li.textContent = `${time(a.t)} · ${ACTS[a.act] || a.act}: ` +
      (waiting ? (late ? 'no answer yet. Her phone may be offline.' : 'sent, waiting for her phone…') : a.words);
    if (a.ok === false || late) li.className = 'bad';
    list.append(li);
  }

  const full = Object.values(state.logs).reverse().find((l) => Object.keys(l.got).length === l.parts);
  const lines = full
    ? Array.from({ length: full.parts }, (_, i) => full.got[i + 1]).flat()
    : (r && r.lines) || [];
  $('lines').textContent = lines.join('\n') || 'Nothing yet.';

  for (const b of document.querySelectorAll('[data-act]')) b.disabled = !phone;
}

async function showKey() {
  $('key').hidden = false;
  $('key-text').textContent = await pageKeyText(keys.publicKey);
  $('key-note').textContent = store.get('phone', null)
    ? 'Her phone already knows this key. A new key would need a new build of Super Twila.'
    : 'Send this to Claude to build into Super Twila. It is safe to share: it only lets her phone seal messages for this page.';
}

async function start() {
  keys = (await idbGet('page')) || null;
  if (keys) helloAt = await helloTopic(keys.publicKey);
  await usePhone(store.get('phone', null));

  $('make').onclick = async () => {
    $('make').disabled = true;
    keys = await makePageKeys();
    await idbPut('page', keys);
    helloAt = await helloTopic(keys.publicKey);
    await showKey();
    render();
    schedule(0);
  };
  $('copy').onclick = async () => {
    await navigator.clipboard.writeText($('key-text').textContent);
    $('copy').textContent = 'Copied';
  };
  $('key-show').onclick = () => (keys ? showKey() : null);
  for (const b of document.querySelectorAll('[data-act]')) b.onclick = () => ask(b.dataset.act);
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) return;
    helloPolledAt = 0;
    schedule(0);
  });
  render();
  schedule(0);
}

start();
