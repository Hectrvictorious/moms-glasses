// The page's sealing against the fixed vectors BridgeTest.kt checks too: node --test bridge/test/crypto.test.mjs
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { b64u, aesKey, seal, open, parseCode, openHello, makeHello, makePageKeys, pageKeyText, helloTopic } from '../crypto.js';

const v = JSON.parse(readFileSync(new URL('./vectors.json', import.meta.url)));
const EC = { name: 'ECDH', namedCurve: 'P-256' };

test('seals as the phone does', async () => {
  const key = await aesKey(b64u.decode(v.key));
  assert.equal(await seal(key, 'd', v.ask, b64u.decode(v.nonce)), v.sealedDown);
  assert.equal(await open(key, 'd', v.sealedDown), v.ask);
  assert.equal(await open(key, 'u', v.sealedDown), null);
  assert.equal(await open(key, 'd', 'rubbish'), null);
});

test('opens the phone\'s hello, and nobody else can', async () => {
  const page = await crypto.subtle.importKey('pkcs8', b64u.decode(v.pagePkcs8), EC, false, ['deriveBits']);
  const pagePublic = await crypto.subtle.importKey('spki', b64u.decode(v.pageSpki), EC, true, []);
  const phone = await crypto.subtle.importKey('pkcs8', b64u.decode(v.phonePkcs8), EC, false, ['deriveBits']);
  assert.equal(await makeHello(pagePublic, v.note, phone, b64u.decode(v.phoneSpki), b64u.decode(v.nonce)), v.hello);
  assert.equal(await openHello(page, v.hello), v.note);
  const other = await makePageKeys();
  assert.equal(await openHello(other.privateKey, v.hello), null);
  assert.equal(await openHello(page, 'H1.nope.nope'), null);
});

test('reads a phone code', async () => {
  const code = await parseCode(JSON.parse(v.note).code);
  assert.equal(code.up, 'st000102030405060708090a0b0c0d0e0fu');
  assert.equal(code.down, 'st000102030405060708090a0b0c0d0e0fd');
  assert.equal(await parseCode('ST1:AAEC'), null);
  assert.equal(await parseCode(null), null);
});

test('a page key reads back as the phone expects', async () => {
  const keys = await makePageKeys();
  const text = await pageKeyText(keys.publicKey);
  assert.match(text, /^STK1:[A-Za-z0-9_-]+$/);
  assert.match(await helloTopic(keys.publicKey), /^st[0-9a-f]{32}h$/);
});
