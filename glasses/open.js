// A page in the glasses' app list that opens one of Josh's Glasses' windows on the Display (the Landing list, the
// boat). The Display's browser hands a page's Bluetooth scans to the phone; a scan whose filter starts with "VDK1" is
// a message to the app there, which opens the window and answers on the same scan. This page only asks and says
// what happened. A pinch on the page asks again.
(() => {
  const me = document.currentScript;
  const name = me.dataset.window;
  const label = me.dataset.label;
  const say = document.getElementById("say");
  const MAGIC = [0x56, 0x44, 0x4b, 0x31];
  const COMPANY = 0xffff;
  const WAIT_MS = 12000;
  let busy = false;
  let hiddenAt = 0;

  // "VDK1", a flags byte (0: the whole message), a message id (4 bytes, big endian), then the message.
  function frame(message) {
    const bytes = new TextEncoder().encode(JSON.stringify(message));
    const out = new Uint8Array(9 + bytes.length);
    out.set(MAGIC, 0);
    new DataView(out.buffer).setUint32(5, Math.floor(Math.random() * 0x7fffffff));
    out.set(bytes, 9);
    return out;
  }

  function answerIn(event) {
    const view = event.manufacturerData && event.manufacturerData.get(COMPANY);
    if (!view || view.byteLength < 9) return null;
    const bytes = new Uint8Array(view.buffer, view.byteOffset, view.byteLength);
    if (!MAGIC.every((b, i) => bytes[i] === b)) return null;
    try {
      return JSON.parse(new TextDecoder().decode(bytes.slice(9)));
    } catch {
      return null;
    }
  }

  // [again]: the page came back to the front, which must not reopen a window just closed with back.
  async function ask(again) {
    const bt = navigator.bluetooth;
    if (!bt || typeof bt.requestLEScan !== "function") {
      say.textContent = "Open this from the app list on your glasses.";
      return;
    }
    if (busy) return;
    busy = true;
    // Back in front is most often back from the window itself: no "Opening…" then, which read as the app reopening.
    say.textContent = again ? `Pinch to open ${label} again.` : `Opening ${label}…`;
    let listener;
    const answer = new Promise((resolve) => {
      listener = (event) => {
        const a = answerIn(event);
        if (a && a.launch === name) resolve(a);
      };
      bt.addEventListener("advertisementreceived", listener);
      setTimeout(() => resolve(null), WAIT_MS);
    });
    let scan;
    try {
      scan = await bt.requestLEScan({
        filters: [{ manufacturerData: [{ companyIdentifier: COMPANY, dataPrefix: frame({ v: 1, origin: location.origin, session: crypto.randomUUID(), launch: name, again }) }] }],
        keepRepeatedDevices: true,
      });
    } catch (e) {
      bt.removeEventListener("advertisementreceived", listener);
      busy = false;
      say.textContent = `Your glasses didn't let this page reach your phone (${e && e.message ? e.message : e}). Pinch to try again.`;
      return;
    }
    const a = await answer;
    bt.removeEventListener("advertisementreceived", listener);
    try {
      scan.stop();
    } catch {}
    busy = false;
    if (!a) say.textContent = "Josh's Glasses on your phone didn't answer. Keep the phone close, then pinch to try again.";
    else if (a.ok) say.textContent = a.words;
    else if (a.words === "closed") {
      say.textContent = `Pinch to open ${label} again.`;
      // He went back to leave: the page goes too, where the glasses let a page close itself. Opened again from the
      // app list, it starts fresh and opens the window.
      if (again) window.close();
    }
    else say.textContent = a.words;
  }

  document.getElementById("again").addEventListener("click", () => ask(false));
  document.addEventListener("visibilitychange", () => {
    if (document.visibilityState === "hidden") hiddenAt = Date.now();
    else if (hiddenAt && Date.now() - hiddenAt > 1000) ask(true);
  });
  ask(false);
})();
