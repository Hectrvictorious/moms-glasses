// Run once to make the fixed vectors both tests check (vectors.json and BridgeTest.kt).
import { b64u, aesKey, seal, makeHello } from '../crypto.js';
const EC = { name: 'ECDH', namedCurve: 'P-256' };
const page = await crypto.subtle.generateKey(EC, true, ['deriveBits']);
const phone = await crypto.subtle.generateKey(EC, true, ['deriveBits']);
const raw = async (fmt, k) => b64u.encode(new Uint8Array(await crypto.subtle.exportKey(fmt, k)));
const key = Uint8Array.from({ length: 32 }, (_, i) => i);
const nonce = Uint8Array.from({ length: 12 }, (_, i) => 0xa0 + i);
const ask = '{"id":"a1","t":1765400000000,"act":"check"}';
const note = '{"code":"ST1:AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4v","phone":"SM-F741U","app":"1.1.0","t":1765400000000}';
const phoneSpki = new Uint8Array(await crypto.subtle.exportKey('spki', phone.publicKey));
const v = {
  key: b64u.encode(key), nonce: b64u.encode(nonce), ask,
  sealedDown: await seal(await aesKey(key), 'd', ask, nonce),
  pagePkcs8: await raw('pkcs8', page.privateKey), pageSpki: await raw('spki', page.publicKey),
  phonePkcs8: await raw('pkcs8', phone.privateKey), phoneSpki: b64u.encode(phoneSpki),
  note,
  hello: await makeHello(page.publicKey, note, phone.privateKey, phoneSpki, nonce),
};
console.log(JSON.stringify(v, null, 1));
