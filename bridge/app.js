// Josh's side of the bridge: finds her phone by its hello, shows what it reports, sends the few asks it takes, and
// shows her screen when he asks to see it.
import { seal, open, openBytes, splitFrame, parseCode, makePageKeys, pageKeyText, helloTopic, openHello } from './crypto.js';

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
// What Super Twila needs for calls by voice, as its Settings > Phone access names them.
const CALL_NEEDS = { calls: 'Place and answer calls', contacts: 'Contacts', history: 'Call history (for "call them back")' };
// How her last call by voice that didn't go went, and what fixes it. Never whom she asked for.
const CALL_TROUBLE = {
  not_found: ['No contact matched the name she said.', 'Check how the person is saved in her Contacts. A nickname works too: add one such as "son" to your contact.'],
  several_people: ['More than one contact matched the name.', 'She can say the full name, or answer "which one?" when asked.'],
  several_numbers: ['That contact has more than one number and none is the main one.', 'In her Contacts, open the person and set one number as the default.'],
  no_such_number: ['That contact has no number of the kind she asked for.', ''],
  no_calls: ['Super Twila was not allowed to place calls.', 'On her phone: Super Twila > Settings > Phone access > Place and answer calls.'],
  no_contacts: ['Super Twila could not see her contacts.', 'On her phone: Super Twila > Settings > Phone access > Contacts.'],
  no_call_log: ['Super Twila could not see her recent calls, to call one back.', 'On her phone: Super Twila > Settings > Phone access > Call history.'],
  no_caller: ['There was no recent call to call back.', ''],
  hidden_caller: ['The call to return came from a hidden number.', ''],
  busy: ['A call was already under way.', ''],
  failed: ['The phone did not place the call.', 'If it keeps happening, look at her screen right after she tries.'],
};
// Why her last question got no answer.
const VOICE_TROUBLE = {
  key: 'Claude refused her key. Send her a new one.',
  credit: 'the Claude account is out of credit. Add some at platform.claude.com.',
  busy: 'Claude was too busy.',
  offline: 'her phone had no internet.',
  slow: 'the answer took too long.',
  no_model: 'no AI key is set.',
  other: 'the reason is not known.',
};
const SETTINGS = {
  assistant: 'Her assistant is switched off',
  voice: "Answers use the glasses' own voice, which is slow",
  search: 'Web search is off, so no news or store hours',
  keep: 'Keep it on is switched off',
};
// What Android asks for, as Super Twila's Settings > Phone access names it.
const NEEDS = {
  nearby: 'Nearby devices', listener: 'Notification access', notify: 'Notifications', mic: 'Microphone', contacts: 'Contacts',
  sms: 'Text messages', calls: 'Call history', call_control: 'Place and answer calls', calendar: 'Calendar', location: 'Location',
  location_always: 'Location, all the time', companion: 'Companion device',
};
const SAMSUNG_SLEEP = 'On a Samsung, also check Settings > Battery > Background usage limits: Super Twila must not be in Sleeping apps or Deep sleeping apps.';
const ACTS = {
  check: 'Check now',
  focus_on: 'Turn hearing help on',
  boost_up: 'Voice boost up',
  boost_down: 'Voice boost down',
  reconnect: 'Reconnect the glasses',
  send_log: 'Get her log',
  update: 'Install the latest update',
  screen_start: 'See her screen',
  screen_stop: 'Stop looking',
  screen_end: 'Her screen',
  screen_tap: 'Tap on her screen',
  screen_swipe: 'Swipe on her screen',
  screen_key: 'Button on her screen',
  screen_type: 'Typing on her screen',
};
// Asks her phone answers only when they fail: taps, swipes, buttons and typing on her screen, and "still looking".
const HANDS = new Set(['screen_tap', 'screen_swipe', 'screen_key', 'screen_type', 'screen_still']);
// Apps she is likely to have open, by the name she knows them by.
const APPS = {
  'com.android.settings': 'Settings',
  'com.android.systemui': 'Phone menus',
  'com.sec.android.app.launcher': 'Home screen',
  'com.google.android.apps.nexuslauncher': 'Home screen',
  'com.samsung.android.messaging': 'Messages',
  'com.google.android.apps.messaging': 'Messages',
  'com.samsung.android.dialer': 'Phone',
  'com.google.android.dialer': 'Phone',
  'com.samsung.android.app.contacts': 'Contacts',
  'com.hectrvictorious.momsglasses': 'Super Twila',
  'com.hectrvictorious.momsglasses.helper': 'Screen helper',
  'com.facebook.stella': 'Meta AI',
  'com.google.android.gm': 'Gmail',
  'com.android.chrome': 'Chrome',
  'com.sec.android.app.sbrowser': 'Samsung Internet',
};

let keys = null;
let helloAt = null;
let phone = null;
let note = '';
let timer = null;
let quickUntil = 0;
const state = { report: store.get('report', null), asks: store.get('asks', {}), logs: {}, offer: null, hands: {} };

// A look at her screen. While one is open her phone's topic is streamed, so each picture arrives as it is sent; a
// picture is fetched only when it is the newest.
const look = {
  key: null, // the id of the ask that started it; her phone's pictures carry it
  frame: null, // the note of the picture shown
  url: null,
  newest: null, // the newest picture's file, waiting to be fetched
  fetching: false,
  words: '',
  askedAt: 0,
  stillAt: 0,
  stop: null, // a sealed "stop", ready for when the page closes
};

async function usePhone(saved) {
  const code = saved && (await parseCode(saved.code));
  // A stream open on another phone's topic stops with the change.
  endStream();
  phone = code ? { ...code, label: saved.label, app: saved.app } : null;
}

function parseLines(text) {
  return text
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
}

async function poll(topic, sinceKey) {
  const since = store.get(sinceKey, '12h');
  const res = await fetch(`${NTFY}/${topic}/json?poll=1&since=${encodeURIComponent(since)}`, { cache: 'no-store' });
  if (!res.ok) throw new Error(`ntfy answered ${res.status}`);
  const events = parseLines(await res.text());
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
    if (known && known.code === hello.code) {
      store.set('phone', { ...known, app: hello.app, t: hello.t });
      phone.app = hello.app;
    } else if (!state.offer || state.offer.t < hello.t) {
      // This page's key is public, so any phone could say hello with it. Josh says which one is hers.
      state.offer = saved;
    }
  }
}

/** One message on her phone's topic: a report, an answer, a part of her log, or a picture of her screen. */
async function take(e) {
  if (e.attachment && /^f\d+\.bin$/.test(e.attachment.name || '')) {
    // A picture: only while a look is open, and only the newest is fetched.
    if (look.key) {
      look.newest = e.attachment.url;
      fetchPicture();
    }
    return;
  }
  const plain = await open(phone.key, 'u', e.message || '');
  if (!plain) return;
  let r;
  try {
    r = JSON.parse(plain);
  } catch {
    return;
  }
  if (r.kind === 'status') {
    if (!state.report || r.t >= state.report.t) {
      state.report = r;
      store.set('report', r);
    }
  } else if (r.kind === 'done' && r.ask) {
    const hand = state.hands[r.ask];
    if (hand) {
      // Only a tap or button that didn't go is answered; it shows by the picture.
      if (look.key) look.words = r.words;
      state.asks[r.ask] = { ...hand, ok: r.ok, words: r.words, doneAt: r.t };
      return;
    }
    const a = state.asks[r.ask] || { act: '?', t: r.t };
    Object.assign(a, { ok: r.ok, words: r.words, doneAt: r.t });
    state.asks[r.ask] = a;
    if (r.ask === look.key) {
      if (r.ok === false) endLook();
      else if (!look.frame) look.words = r.words;
    }
  } else if (r.kind === 'log' && r.ask) {
    const log = (state.logs[r.ask] ||= { parts: r.parts, got: {} });
    log.got[r.part] = r.lines || [];
  } else if (r.kind === 'screen_note' && r.ask && r.ask === look.key) {
    look.words = r.words;
  } else if (r.kind === 'screen_end' && r.ask && r.ask === look.key) {
    state.asks[`${r.ask}-end`] = { act: 'screen_end', t: r.t, ok: true, words: r.words, doneAt: r.t };
    endLook();
  }
}

function keepAsks() {
  const kept = Object.entries(state.asks).sort((a, b) => b[1].t - a[1].t).slice(0, 20);
  state.asks = Object.fromEntries(kept);
  store.set('asks', state.asks);
}

async function reports() {
  for (const e of await poll(phone.up, 'since.up')) await take(e);
  keepAsks();
}

/** Seals an ask for her phone: its id, the moment, the act and anything the act carries. */
async function sealAsk(act, extra = {}) {
  const a = { id: crypto.randomUUID(), t: Date.now(), act, ...extra };
  return { a, body: await seal(phone.key, 'd', JSON.stringify(a)) };
}

async function ask(act, extra = {}) {
  if (!phone) return null;
  const { a, body } = await sealAsk(act, extra);
  const quiet = HANDS.has(act);
  if (quiet) state.hands[a.id] = { act, t: a.t };
  else state.asks[a.id] = { act, t: a.t };
  render();
  try {
    const res = await fetch(`${NTFY}/${phone.down}`, { method: 'POST', body });
    if (!res.ok) throw new Error(`ntfy answered ${res.status}`);
  } catch (e) {
    // Since December 2026 ntfy.sh refuses a web page's sends (an app's still go), and the browser says only that the
    // fetch failed.
    const words = e instanceof TypeError
      ? "Couldn't send it from this page: ntfy.sh doesn't take a web page's sends. The Mom tab in Josh's Glasses sends it."
      : `Couldn't send it: ${e.message}.`;
    const failed = { act, t: a.t, ok: false, words };
    state.asks[a.id] = failed;
    if (quiet && look.key) look.words = failed.words;
  }
  if (!quiet) {
    store.set('asks', state.asks);
    quickUntil = Date.now() + 90_000;
    listen();
  }
  render();
  return a.id;
}

function schedule(ms) {
  clearTimeout(timer);
  timer = setTimeout(tick, ms);
}

// ntfy.sh allows a burst of requests from an address, then one every 5 seconds or so, so the page asks sparingly:
// a poll every 15 seconds while it is open, and while an answer or a picture is awaited, one stream.
let helloPolledAt = 0;

async function tick() {
  if (document.hidden) return;
  let wait = 15000;
  try {
    if (keys) {
      // Once her phone is known, a new hello (a reinstall) is looked for every few minutes.
      if (!phone || Date.now() - helloPolledAt > 180_000) {
        await hellos();
        helloPolledAt = Date.now();
      }
      // While an answer is awaited or a look is open, the stream brings everything.
      if (phone && !streaming) await reports();
      if (look.key) stillLooking();
    }
    note = '';
  } catch (e) {
    note = `Can't reach ntfy right now (${e.message}).`;
    wait = 60_000;
  }
  render();
  schedule(wait);
}

// --- her screen ------------------------------------------------------------------------------------------------------

let streaming = null;
let streamEnds = 0;
let streamNote = '';

/**
 * Her phone's topic as one long request while a look is open or an answer is awaited: what she sends arrives the
 * moment she sends it, for one request instead of a poll every few seconds.
 */
function listen() {
  if (!phone) return;
  stream();
  clearTimeout(streamEnds);
  if (!look.key) streamEnds = setTimeout(quieten, Math.max(0, quickUntil - Date.now()) + 100);
}

/** Back to the slow poll once nothing is awaited. */
function quieten() {
  if (look.key || Date.now() < quickUntil) listen();
  else endStream();
}

async function stream() {
  if (streaming) return;
  const ctl = new AbortController();
  streaming = ctl;
  let wait = 1000;
  while (streaming === ctl) {
    try {
      const since = store.get('since.up', '12h');
      const res = await fetch(`${NTFY}/${phone.up}/json?since=${encodeURIComponent(since)}`, { cache: 'no-store', signal: ctl.signal });
      if (!res.ok) throw new Error(`ntfy answered ${res.status}`);
      if (streamNote) {
        streamNote = '';
        render();
      }
      const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
      let buffer = '';
      for (;;) {
        const { value, done } = await reader.read();
        if (done) break;
        buffer += value;
        const cut = buffer.lastIndexOf('\n');
        if (cut < 0) continue;
        const events = parseLines(buffer.slice(0, cut));
        buffer = buffer.slice(cut + 1);
        for (const e of events) {
          store.set('since.up', e.id);
          await take(e);
        }
        if (events.length) {
          keepAsks();
          render();
        }
      }
      wait = 1000;
    } catch (e) {
      if (streaming !== ctl) break;
      streamNote = `Can't reach ntfy right now (${e.message}). Trying again.`;
      if (look.key) look.words = `The pictures can't get through right now (${e.message}). Trying again.`;
      wait = Math.min(wait * 2, 30_000);
      render();
    }
    await new Promise((r) => setTimeout(r, wait));
  }
}

function endStream() {
  clearTimeout(streamEnds);
  streaming?.abort();
  streaming = null;
  streamNote = '';
}

/** Fetches the newest picture, opens it and shows it; any that came in meanwhile wait for the next round. */
async function fetchPicture() {
  if (look.fetching) return;
  look.fetching = true;
  try {
    while (look.newest && look.key) {
      const url = look.newest;
      look.newest = null;
      const res = await fetch(url, { cache: 'no-store' });
      if (!res.ok) {
        look.words = res.status === 404 ? 'A picture expired before it arrived.' : `A picture didn't arrive (ntfy answered ${res.status}).`;
        continue;
      }
      const frame = splitFrame(await openBytes(phone.key, 'f', new Uint8Array(await res.arrayBuffer())));
      // Another look's picture, or something that isn't from her phone.
      if (!frame || frame.note.v !== look.key) continue;
      if (look.frame && frame.note.n < look.frame.n) continue;
      const next = URL.createObjectURL(new Blob([frame.jpeg], { type: 'image/jpeg' }));
      const old = look.url;
      look.url = next;
      look.frame = frame.note;
      look.words = '';
      $('shot').src = next;
      if (old) setTimeout(() => URL.revokeObjectURL(old), 1000);
      renderLook();
    }
  } catch (e) {
    look.words = `A picture didn't arrive (${e.message}).`;
  } finally {
    look.fetching = false;
    renderLook();
  }
}

async function startLook() {
  if (!phone) return;
  if (!look.key) {
    look.frame = null;
    look.words = 'Asking her phone…';
    look.askedAt = Date.now();
  }
  look.key = 'pending';
  renderLook();
  $('screen').scrollIntoView({ behavior: 'smooth', block: 'start' });
  const id = await ask('screen_start');
  if (!id || state.asks[id]?.ok === false) {
    endLook();
    return;
  }
  look.key = id;
  look.stillAt = Date.now();
  await readyStop();
  listen();
  render();
}

/** A minute's "still looking" keeps the look going while this page stays open and in view. */
function stillLooking() {
  if (!look.key || look.key === 'pending' || document.hidden) return;
  if (Date.now() - look.stillAt < 60_000) return;
  look.stillAt = Date.now();
  ask('screen_still');
  readyStop();
  if (!look.frame && Date.now() - look.askedAt > 60_000) look.words = 'No picture yet. Her phone may be offline or asleep.';
}

// A stop sealed ahead of time, so closing the page can still send it.
async function readyStop() {
  if (!phone) return;
  look.stop = (await sealAsk('screen_stop')).body;
}

function endLook() {
  look.key = null;
  look.newest = null;
  look.stop = null;
  quieten();
  render();
}

async function stopLook() {
  endLook();
  await ask('screen_stop');
}

/** Where on her screen a pointer is, as fractions of its width and height. */
function spot(e) {
  const box = $('shot').getBoundingClientRect();
  const clamp = (v) => Math.min(1, Math.max(0, v));
  return { x: clamp((e.clientX - box.left) / box.width), y: clamp((e.clientY - box.top) / box.height) };
}

// A tap or drag carries the picture it was made on, so her phone does it only if her screen still looks that way. The
// keys and scroll buttons don't depend on where ([anchored] false), so a picture not shown here yet doesn't stop them.
function hand(act, extra, anchored = true) {
  if (!look.key || look.key === 'pending') return;
  const on = look.frame && anchored ? { visit: look.frame.v, frame: look.frame.n } : {};
  look.words = act === 'screen_type' ? 'Typing it…' : '';
  ask(act, { ...extra, ...on });
  renderLook();
}

function showTouch(x, y, kind) {
  const dot = $('touch');
  dot.hidden = true;
  void dot.offsetWidth; // so the ring starts over for a quick second tap
  dot.className = kind;
  dot.style.left = `${x * 100}%`;
  dot.style.top = `${y * 100}%`;
  dot.hidden = false;
  clearTimeout(showTouch.timer);
  showTouch.timer = setTimeout(() => (dot.hidden = true), 900);
}

function wireScreen() {
  const shot = $('shot');
  let down = null;
  shot.addEventListener('pointerdown', (e) => {
    if (!look.frame) return;
    e.preventDefault();
    shot.setPointerCapture(e.pointerId);
    down = { ...spot(e), at: performance.now() };
  });
  shot.addEventListener('pointerup', (e) => {
    if (!down) return;
    const to = spot(e);
    const from = down;
    down = null;
    const ratio = look.frame ? look.frame.h / look.frame.w : 2;
    if (Math.hypot(to.x - from.x, (to.y - from.y) * ratio) > 0.04) {
      showTouch(to.x, to.y, 'swipe');
      hand('screen_swipe', { x: from.x, y: from.y, x2: to.x, y2: to.y });
    } else {
      const hold = performance.now() - from.at > 600;
      showTouch(from.x, from.y, hold ? 'hold' : 'tap');
      hand('screen_tap', { x: from.x, y: from.y, hold });
    }
  });
  shot.addEventListener('pointercancel', () => (down = null));
  shot.addEventListener('contextmenu', (e) => e.preventDefault());
  for (const b of document.querySelectorAll('[data-key]')) b.onclick = () => hand('screen_key', { text: b.dataset.key }, false);
  // A scroll is a swipe in the middle of her screen: up shows what is above, down what is below.
  const scroll = { up: [0.3, 0.75], down: [0.75, 0.3] };
  for (const b of document.querySelectorAll('[data-scroll]')) {
    b.onclick = () => {
      const [y, y2] = scroll[b.dataset.scroll];
      hand('screen_swipe', { x: 0.5, y, x2: 0.5, y2 }, false);
    };
  }
  $('type-form').onsubmit = (e) => {
    e.preventDefault();
    const text = $('type-text').value;
    if (!text) return;
    hand('screen_type', { text });
    $('type-text').value = '';
  };
  $('screen-stop').onclick = () => stopLook();
  window.addEventListener('pagehide', () => {
    if (look.key && look.stop && phone) fetch(`${NTFY}/${phone.down}`, { method: 'POST', body: look.stop, keepalive: true });
  });
}

function renderLook() {
  const open = !!look.key;
  $('screen').hidden = !open;
  if (!open) return;
  const f = look.frame;
  $('shot-box').hidden = !f;
  const parts = [];
  if (f) {
    parts.push(`Picture ${f.n} of ${f.max}, ${time(f.t, true)}`);
    if (f.app) parts.push(APPS[f.app] || f.app);
  }
  $('screen-meta').textContent = parts.join(' · ');
  $('screen-note').textContent = look.words || (f ? '' : 'Waiting for the first picture…');
  for (const b of document.querySelectorAll('#screen [data-key], #screen [data-scroll], #type-form button')) b.disabled = !f;
}

// --- the rest of the page --------------------------------------------------------------------------------------------

function ago(t) {
  const s = Math.max(0, (Date.now() - t) / 1000);
  if (s < 60) return 'just now';
  if (s < 3600) return `${Math.round(s / 60)} min ago`;
  if (s < 86400) return `${Math.round(s / 3600)} h ago`;
  return new Date(t).toLocaleString();
}

const time = (t, seconds = false) =>
  new Date(t).toLocaleTimeString([], seconds ? { hour: 'numeric', minute: '2-digit', second: '2-digit' } : { hour: 'numeric', minute: '2-digit' });
const signed = (n) => (n > 0 ? `+${n}` : `${n}`);

const STYLES = { boosted: 'Boosted style, the strongest.', standard: 'Standard style, softer than Boosted.' };
// Whether her pair could run Meta's own all-around hearing.
const ALL_AROUND = {
  chip: "This pair can't do all-around hearing: its sound chip doesn't allow it.",
  off: 'Meta leaves all-around hearing off for this pair.',
  offered: 'Meta offers all-around hearing on this pair, as a paid feature.',
};

function rows(r) {
  const out = [];
  const link = { connected: ['Connected', 'good'], connecting: ['Connecting', 'warn'], off: ['Not connected', 'bad'], none: ['No glasses set up', 'bad'] }[r.link] || ['Unknown', ''];
  const away = r.linkedAt ? `Last connected ${ago(r.linkedAt)}.` : '';
  out.push(['Glasses', link[0], link[1], r.bluetooth === false ? `Bluetooth is off on her phone. ${away}` : away]);
  if (r.worn != null) out.push(['Wearing them', r.worn ? 'Yes' : 'No', '']);
  const focus = { on: ['On', 'good'], paused: ['Paused', 'warn'], off: ['Off', ''] }[r.focus] || ['Unknown', ''];
  out.push(['Hearing help', focus[0], TROUBLE.has(r.keep) ? 'bad' : focus[1], KEEP[r.keep]]);
  if (r.boost != null) out.push(['Voice boost', signed(r.boost), '', STYLES[r.style]]);
  if (r.model) out.push(['Her glasses', r.model, '', ALL_AROUND[r.allAround]]);
  if (r.battery != null) out.push(['Glasses battery', `${r.battery}%${r.charging ? ', charging' : ''}`, r.battery <= 15 && !r.charging ? 'bad' : '']);
  if (r.phone != null) out.push(['Phone battery', `${r.phone}%`, r.phone <= 15 ? 'bad' : '']);
  const app = [`Super Twila ${r.app || '?'}`, r.newer ? 'warn' : '', r.newer ? `${r.newer} is out.` : 'Up to date.'];
  app[2] += r.installs ? ' Updates install themselves.' : ' Updates need "Install unknown apps" allowed on her phone.';
  out.push(['App', ...app]);
  if (r.install) out.push(['Last install', r.install, 'bad']);
  out.push(...callRows(r));
  return out;
}

// Calls by voice, the sound of calls, the AI, and whether Android lets the app run: what "not connected" and calls that
// don't work come down to. Older builds of her app send none of these.
function callRows(r) {
  const out = [];
  if (r.calls) {
    const missing = r.calls === 'ready' ? [] : r.calls.split(',');
    if (!missing.length) out.push(['Calls by voice', 'Ready', 'good', 'She says her wake word, then "call" and the name.']);
    else {
      const needs = missing.map((m) => CALL_NEEDS[m] || m);
      const tone = missing.includes('calls') || missing.includes('contacts') ? 'bad' : 'warn';
      out.push(['Calls by voice', missing.includes('calls') ? 'Not allowed yet' : 'Partly set up', tone,
        `On her phone: Super Twila > Settings > Phone access, turn on ${needs.join(', ')}.`]);
    }
  }
  if (r.sound) {
    const linked = r.link === 'connected';
    const sound = {
      glasses: ['In her glasses', 'good', ''],
      headset: ['Another Bluetooth device', 'warn', "Calls go to a Bluetooth device that isn't her glasses, such as hearing aids or a speaker."],
      phone: linked
        ? ['On the phone itself', 'bad', "Her glasses are connected to Super Twila but not for calls. On her phone: Settings > Connections > Bluetooth, tap her glasses. If they aren't listed, they need pairing again."]
        : ['On the phone itself', '', 'Her glasses are away, so calls ring on the phone.'],
    }[r.sound];
    if (sound) out.push(['Call sound', ...sound]);
  }
  if (r.callTrouble) {
    const [what, fix] = CALL_TROUBLE[r.callTrouble] || ['It did not go.', ''];
    out.push(["Last voice call that didn't go", what, 'warn', [r.callTroubleAt ? `${ago(r.callTroubleAt)}.` : '', fix].join(' ').trim()]);
  }
  if (r.ai) {
    out.push(r.ai === 'ready'
      ? ['AI answers', 'Set up', 'good']
      : ['AI answers', 'Not set up', 'warn', `Her wake word places calls only. Anything else gets "I can't answer questions yet."`]);
  }
  if (r.voice) out.push(...voiceRows(r));
  if (r.settings) out.push(['Settings', 'Not as she needs them', 'warn', `${r.settings.split(',').map((s) => SETTINGS[s] || s).join('. ')}.`]);
  if (r.needs != null) {
    out.push(r.needs === ''
      ? ['Allowed on her phone', 'Everything', 'good']
      : ['Allowed on her phone', 'Not everything', 'warn', `On her phone: Super Twila > Settings > Phone access, turn on ${r.needs.split(',').map((n) => NEEDS[n] || n).join(', ')}.`]);
  }
  if (r.background) {
    const bg = {
      free: ['Yes', 'good', SAMSUNG_SLEEP],
      optimized: ['Battery saver may stop it', 'warn', 'On her phone: Settings > Apps > Super Twila > Battery > Unrestricted. ' + SAMSUNG_SLEEP],
      restricted: ['Restricted', 'bad', 'Android stops it in the background, and her glasses lose it. On her phone: Settings > Apps > Super Twila > Battery > Unrestricted.'],
    }[r.background];
    if (bg) out.push(['Runs in the background', ...bg]);
  }
  return out;
}

// Her voice questions over the last day, in numbers, never words.
function voiceRows(r) {
  const v = r.voice;
  const out = [];
  const asked = (v.answered || 0) + (v.failed || 0);
  if (v.woke || asked) {
    const notes = [];
    if (v.woke) notes.push(`Her glasses woke ${times(v.woke)}${v.silent ? `, ${times(v.silent)} with no question after it` : ''}.`);
    if (v.seconds != null) notes.push(`The AI usually takes ${v.seconds} s.`);
    if (v.trouble) notes.push(`The last one failed ${ago(v.troubleAt)}: ${VOICE_TROUBLE[v.trouble] || 'the reason is not known.'}`);
    out.push(['Questions in the last day', asked ? `${v.answered || 0} of ${asked} answered` : 'None', v.trouble ? 'bad' : '', notes.join(' ')]);
  }
  if (r.wake) out.push(['Wake word on her glasses', r.wake, '']);
  return out;
}

const times = (n) => (n === 1 ? 'once' : n === 2 ? 'twice' : `${n} times`);

function render() {
  $('setup').hidden = !!keys;
  $('waiting').hidden = !keys || !!phone || !!state.offer;
  $('status').hidden = !phone;
  const r = state.report;
  $('heard').textContent = note || streamNote || (!keys
    ? 'Not set up yet.'
    : !phone
      ? (state.offer ? 'A phone said hello. Is it hers?' : "Her phone hasn't said hello yet.")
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
  const banner = $('offer');
  banner.hidden = !offer;
  if (offer) {
    banner.replaceChildren();
    const p = document.createElement('p');
    p.textContent = phone
      ? `A phone with a new code said hello (${offer.label}, Super Twila ${offer.app}, ${ago(offer.t)}). ` +
        'Reinstalling Super Twila does this. Use it only if it is hers.'
      : `A phone said hello: ${offer.label}, Super Twila ${offer.app}, ${ago(offer.t)}. ` +
        'Use it if it is hers. This page answers only the phone you pick.';
    const use = document.createElement('button');
    use.className = 'primary';
    use.textContent = 'Use this phone';
    use.onclick = async () => {
      endLook();
      store.set('phone', offer);
      store.set('since.up', '12h');
      store.set('report', null);
      state.report = null;
      state.offer = null;
      await usePhone(offer);
      // Her phone hears from this page at once, so it stops saying hello and sends its first report.
      await ask('check');
    };
    const ignore = document.createElement('button');
    ignore.textContent = 'Ignore';
    ignore.onclick = () => {
      state.offer = null;
      render();
    };
    banner.append(p, use, ignore);
  }

  const list = $('results');
  list.replaceChildren();
  // Answers to asks this page didn't make (his page in another browser) are kept, not shown.
  const asks = Object.values(state.asks)
    .filter((a) => a.act !== '?' && (!HANDS.has(a.act) || a.ok === false))
    .sort((a, b) => b.t - a.t)
    .slice(0, 8);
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
  renderLook();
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
  // Her code, for the Mom tab in Josh's Glasses, which still can send. Words around it say what it is.
  $('code-copy').onclick = async () => {
    const saved = store.get('phone', null);
    if (!saved) return;
    await navigator.clipboard.writeText(`Her phone's code, for Josh's Glasses only: ${saved.code}`);
    $('code-note').hidden = false;
  };
  for (const b of document.querySelectorAll('[data-act]')) {
    b.onclick = () => (b.dataset.act === 'screen_start' ? startLook() : ask(b.dataset.act));
  }
  wireScreen();
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) return;
    helloPolledAt = 0;
    schedule(0);
  });
  render();
  schedule(0);
}

start();
