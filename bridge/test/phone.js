// A pretend Super Twila for page_test.py: says hello, reports, and answers asks as Bridge.kt does.
import { b64u, aesKey, seal, open, sealBytes, makeHello, hex } from './crypto.js';
const params = new URLSearchParams(location.search);
const pageKeyText = params.get('key');
const mode = params.get('mode') || 'full';
const NTFY = 'https://ntfy.sh';
const EC = { name: 'ECDH', namedCurve: 'P-256' };
const say = (t) => { document.getElementById('log').textContent += t + '\n'; };
const pageSpki = b64u.decode(pageKeyText.replace('STK1:', ''));
const pagePublic = await crypto.subtle.importKey('spki', pageSpki, EC, true, []);
const helloTopic = 'st' + hex(new Uint8Array(await crypto.subtle.digest('SHA-256', pageSpki)).slice(0, 16)) + 'h';
const seed = crypto.getRandomValues(new Uint8Array(16));
const raw = crypto.getRandomValues(new Uint8Array(32));
const code = 'ST1:' + b64u.encode(new Uint8Array([...seed, ...raw]));
const up = 'st' + hex(seed) + 'u';
const down = 'st' + hex(seed) + 'd';
const key = await aesKey(raw);
const post = (topic, body) => fetch(`${NTFY}/${topic}`, { method: 'POST', body });
const report = async (r) => post(up, await seal(key, 'u', JSON.stringify({ t: Date.now(), ...r })));
const mine = await crypto.subtle.generateKey(EC, true, ['deriveBits']);
const mineSpki = new Uint8Array(await crypto.subtle.exportKey('spki', mine.publicKey));
const note = JSON.stringify({ code, phone: mode === 'other' ? 'SM-OTHER' : 'SM-F741U', app: '1.1.0', t: Date.now() });
await post(helloTopic, await makeHello(pagePublic, note, mine.privateKey, mineSpki));
say('HELLO');
const status = (extra = {}) => ({
  kind: 'status', app: '1.1.0', link: 'connected', worn: true, focus: 'on', keep: 'on', boost: 0, battery: 64,
  model: 'Ray-Ban Meta (Gen 2)', style: 'standard', allAround: 'chip',
  charging: false, phone: 81, newer: '1.1.1', installs: true, calls: 'contacts', sound: 'phone', callTrouble: 'not_found',
  callTroubleAt: Date.now() - 120000, ai: 'none', background: 'optimized',
  voice: { woke: 9, silent: 2, answered: 6, failed: 1, seconds: 5, trouble: 'credit', troubleAt: Date.now() - 300000 },
  wake: 'Hey SuperTwyla', settings: 'voice,search', needs: 'mic,sms',
  lines: ['10:00:00.000  Link: connected [READY]', '10:00:15.000  Keep it on: starting conversation focus'], ...extra,
});
// A look at "her screen": a drawn phone screen with one wide button a quarter of the way down, as a sealed file.
let look = null;
async function picture(screen) {
  const canvas = document.createElement('canvas');
  canvas.width = 360;
  canvas.height = 780;
  const g = canvas.getContext('2d');
  g.fillStyle = screen === 'home' ? '#204060' : '#f0f0f0';
  g.fillRect(0, 0, 360, 780);
  g.fillStyle = '#c62828';
  g.fillRect(36, 156, 288, 78);
  g.fillStyle = '#ffffff';
  g.font = '28px sans-serif';
  g.fillText(screen === 'home' ? 'Settings' : 'Network', 60, 206);
  const jpeg = new Uint8Array(await (await new Promise((r) => canvas.toBlob(r, 'image/jpeg', 0.6))).arrayBuffer());
  look.n += 1;
  const meta = new TextEncoder().encode(JSON.stringify({
    v: look.key, n: look.n, max: 80, t: Date.now(), w: 360, h: 780, app: screen === 'home' ? 'com.sec.android.app.launcher' : 'com.android.settings',
  }));
  const plain = new Uint8Array(4 + meta.length + jpeg.length);
  new DataView(plain.buffer).setUint32(0, meta.length);
  plain.set(meta, 4);
  plain.set(jpeg, 4 + meta.length);
  await fetch(`${NTFY}/${up}`, { method: 'PUT', headers: { Filename: `f${look.n}.bin` }, body: await sealBytes(key, 'f', plain) });
  say(`PICTURE ${look.n} ${screen}`);
}

// For the test to play the phone's side of a look: her screen going off, and the look ending by itself.
window.pretend = {
  screenOff: () => report({ kind: 'screen_note', ask: look?.key, words: 'Her screen is off. Pictures come again when she turns it on.' }),
  quiet: async () => {
    const k = look?.key;
    look = null;
    await report({ kind: 'screen_end', ask: k, words: "Josh's page went quiet for three minutes." });
    say('ENDED');
  },
};

if (mode !== 'other') {
  await report(status());
  say('STATUS');
  let since = 'all';
  const seen = new Set();
  for (;;) {
    const events = (await (await fetch(`${NTFY}/${down}/json?poll=1&since=${since}`)).text())
      .split('\n').filter(Boolean).map((l) => JSON.parse(l)).filter((e) => e.event === 'message');
    for (const e of events) {
      since = e.id;
      if (seen.has(e.id)) continue;
      seen.add(e.id);
      const plain = await open(key, 'd', e.message);
      if (!plain) { say('UNREADABLE'); continue; }
      const a = JSON.parse(plain);
      say('ASK ' + a.act);
      const done = (ok, words) => report({ kind: 'done', ask: a.id, ok, words });
      if (a.act === 'boost_up') {
        await report(status({ boost: 1 }));
        await done(true, 'Voice boost is now +1.');
      } else if (a.act === 'send_log') {
        await report({ kind: 'log', ask: a.id, lines: ['10:01  Keep it on: one', '10:02  Hearing: two'], part: 1, parts: 2 });
        await report({ kind: 'log', ask: a.id, lines: ['10:03  Bridge: three'], part: 2, parts: 2 });
        await done(true, 'Sent her log.');
      } else if (a.act === 'reconnect') {
        await report(status({ link: 'off', bluetooth: false, linkedAt: Date.now() - 3 * 3600000 }));
        await report({ kind: 'done', ask: a.id, ok: false, words: 'Bluetooth is off on her phone, so nothing can connect.' });
      } else if (a.act === 'focus_on') {
        await report(status());
        await done(true, 'Asked the glasses to turn hearing help on.');
      } else if (a.act === 'screen_start') {
        look = { key: a.id, n: 0 };
        await done(true, 'Looking at her screen. A new picture comes whenever it changes.');
        await picture('home');
      } else if (a.act === 'screen_tap' || a.act === 'screen_swipe' || a.act === 'screen_key' || a.act === 'screen_type') {
        say(`HAND ${a.act} ${JSON.stringify({ x: a.x, y: a.y, x2: a.x2, y2: a.y2, hold: a.hold, text: a.text, visit: a.visit === look?.key, frame: a.frame })}`);
        if (a.act === 'screen_type' && a.text === 'refuse me') {
          await done(false, "Her screen didn't take that: no box has the cursor.");
        } else if (a.act === 'screen_tap' && a.x > 0.1 && a.x < 0.9 && a.y > 0.2 && a.y < 0.3) {
          await picture('settings');
        } else if (a.act === 'screen_key' && a.text === 'back') {
          await picture('home');
        }
      } else if (a.act === 'screen_still') {
        say('STILL');
      } else if (a.act === 'screen_stop') {
        await done(true, 'Stopped looking at her screen.');
        await report({ kind: 'screen_end', ask: look?.key, words: 'Josh stopped looking.' });
        look = null;
      } else {
        await done(true, `Did ${a.act}.`);
      }
    }
    await new Promise((r) => setTimeout(r, 800));
  }
}
