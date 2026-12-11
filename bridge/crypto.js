// Sealing as Super Twila does it (Seal.kt, Hello.kt): AES-256-GCM with the direction sealed in, a version byte and a
// 12-byte nonce in front, unpadded base64url. Hellos agree a key over P-256 and HKDF-SHA256.

const enc = new TextEncoder();
const dec = new TextDecoder();

export const b64u = {
  encode(bytes) {
    let s = '';
    for (const b of bytes) s += String.fromCharCode(b);
    return btoa(s).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '');
  },
  decode(text) {
    const s = atob(text.replaceAll('-', '+').replaceAll('_', '/') + '==='.slice((text.length + 3) % 4));
    return Uint8Array.from(s, (c) => c.charCodeAt(0));
  },
};

export const hex = (bytes) => Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');

const label = (dir) => enc.encode('ST1' + dir);

export const aesKey = (raw) => crypto.subtle.importKey('raw', raw, 'AES-GCM', false, ['encrypt', 'decrypt']);

export async function seal(key, dir, plain, nonce = crypto.getRandomValues(new Uint8Array(12))) {
  const sealed = new Uint8Array(
    await crypto.subtle.encrypt({ name: 'AES-GCM', iv: nonce, additionalData: label(dir), tagLength: 128 }, key, enc.encode(plain)),
  );
  const out = new Uint8Array(13 + sealed.length);
  out[0] = 1;
  out.set(nonce, 1);
  out.set(sealed, 13);
  return b64u.encode(out);
}

/** The plain text, or null for anything not sealed with this key for this direction. */
export async function open(key, dir, text) {
  try {
    const b = b64u.decode(text.trim());
    if (b.length < 29 || b[0] !== 1) return null;
    const plain = await crypto.subtle.decrypt(
      { name: 'AES-GCM', iv: b.slice(1, 13), additionalData: label(dir), tagLength: 128 }, key, b.slice(13),
    );
    return dec.decode(plain);
  } catch {
    return null;
  }
}

/** Bytes sealed as [seal] seals text, left as bytes: a picture of her screen travels as a file (Seal.sealBytes). */
export async function sealBytes(key, dir, plain, nonce = crypto.getRandomValues(new Uint8Array(12))) {
  const sealed = new Uint8Array(
    await crypto.subtle.encrypt({ name: 'AES-GCM', iv: nonce, additionalData: label(dir), tagLength: 128 }, key, plain),
  );
  const out = new Uint8Array(13 + sealed.length);
  out[0] = 1;
  out.set(nonce, 1);
  out.set(sealed, 13);
  return out;
}

/** The plain bytes of a file from [sealBytes], or null for anything not sealed with this key for this direction. */
export async function openBytes(key, dir, b) {
  try {
    if (!(b instanceof Uint8Array) || b.length < 29 || b[0] !== 1) return null;
    return new Uint8Array(
      await crypto.subtle.decrypt({ name: 'AES-GCM', iv: b.slice(1, 13), additionalData: label(dir), tagLength: 128 }, key, b.slice(13)),
    );
  } catch {
    return null;
  }
}

/**
 * A picture from her phone, opened: its note (FrameNote in Bridge) and the JPEG. The plain bytes are a 4-byte
 * big-endian length, the note's JSON, then the JPEG. Null for anything else.
 */
export function splitFrame(plain) {
  if (!plain || plain.length < 4) return null;
  const n = new DataView(plain.buffer, plain.byteOffset, plain.byteLength).getUint32(0);
  if (n > plain.length - 4) return null;
  try {
    return { note: JSON.parse(dec.decode(plain.subarray(4, 4 + n))), jpeg: plain.subarray(4 + n) };
  } catch {
    return null;
  }
}

/** A phone's code, "ST1:" and 16 + 32 bytes: its two topics and its key. */
export async function parseCode(text) {
  if (typeof text !== 'string' || !text.startsWith('ST1:')) return null;
  let b;
  try {
    b = b64u.decode(text.slice(4));
  } catch {
    return null;
  }
  if (b.length !== 48) return null;
  const base = 'st' + hex(b.slice(0, 16));
  return { up: base + 'u', down: base + 'd', key: await aesKey(b.slice(16)) };
}

const EC = { name: 'ECDH', namedCurve: 'P-256' };

/** The page's own key: the private half never leaves this browser. */
export const makePageKeys = () => crypto.subtle.generateKey(EC, false, ['deriveBits']);

export async function pageKeyText(publicKey) {
  return 'STK1:' + b64u.encode(new Uint8Array(await crypto.subtle.exportKey('spki', publicKey)));
}

export async function helloTopic(publicKey) {
  const spki = new Uint8Array(await crypto.subtle.exportKey('spki', publicKey));
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', spki));
  return 'st' + hex(digest.slice(0, 16)) + 'h';
}

async function helloKey(privateKey, publicKey) {
  const shared = await crypto.subtle.deriveBits({ name: 'ECDH', public: publicKey }, privateKey, 256);
  const ikm = await crypto.subtle.importKey('raw', shared, 'HKDF', false, ['deriveBits']);
  const bits = await crypto.subtle.deriveBits(
    { name: 'HKDF', hash: 'SHA-256', salt: enc.encode('ST1 hello salt'), info: enc.encode('ST1 hello') }, ikm, 256,
  );
  return aesKey(new Uint8Array(bits));
}

/** A phone's hello opened with the page's private key: the plain text, or null. */
export async function openHello(privateKey, text) {
  const parts = text.trim().split('.');
  if (parts.length !== 3 || parts[0] !== 'H1') return null;
  try {
    const theirs = await crypto.subtle.importKey('spki', b64u.decode(parts[1]), EC, false, []);
    return await open(await helloKey(privateKey, theirs), 'h', parts[2]);
  } catch {
    return null;
  }
}

/** What the phone does (Hello.make), kept here for the tests. */
export async function makeHello(pagePublicKey, plain, mine, mineSpki, nonce) {
  const key = await helloKey(mine, pagePublicKey);
  return 'H1.' + b64u.encode(mineSpki) + '.' + (await seal(key, 'h', plain, nonce));
}
