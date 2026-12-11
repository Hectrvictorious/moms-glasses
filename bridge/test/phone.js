// A pretend Super Twila for page_test.py: says hello, reports, and answers asks as Bridge.kt does.
import { b64u, aesKey, seal, open, makeHello, hex } from './crypto.js';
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
  charging: false, phone: 81, newer: '1.1.1', installs: true,
  lines: ['10:00:00.000  Link: connected [READY]', '10:00:15.000  Keep it on: starting conversation focus'], ...extra,
});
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
      } else if (a.act === 'focus_on') {
        await done(true, 'Asked the glasses to turn hearing help on.');
      } else {
        await done(true, `Did ${a.act}.`);
      }
    }
    await new Promise((r) => setTimeout(r, 800));
  }
}
