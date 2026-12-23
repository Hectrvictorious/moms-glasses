// Trap Stack on the Display. The band's and the touchpad's swipes come as arrow keys and a pinch as Enter; Back is the
// glasses' own. It all runs on the glasses once the page is in: nothing goes to the phone, and the game and the best
// score stay in the page's own storage.
import { COLS, Game, LOADS, ROWS } from "./game.mjs";

const $ = (id) => document.getElementById(id);
const board = $("board"), next = $("next"), menu = $("menu");
const GAME = "traps.game", BEST = "traps.best";
const FLASH_MS = 450, SAID_MS = 1800, FRAME_MS = 33;

// A colour and a mark each, so colour alone never tells two apart.
const LOOKS = [
  ["#ffffff", "dot"], ["#7fe3ff", "bar"], ["#ffd27a", "slash"], ["#ff9d8a", "cross"],
  ["#9df0b0", "back"], ["#d9b8ff", "post"], ["#ffb35c", "ring"], ["#8fb8ff", "mesh"],
];

const read = (key) => { try { return JSON.parse(localStorage.getItem(key)); } catch { return null; } };
const write = (key, value) => { try { localStorage.setItem(key, JSON.stringify(value)); } catch {} };

let game = Game.load(read(GAME));
let best = Number.isInteger(read(BEST)) ? read(BEST) : 0;
let playing = false;
let dirty = true;
let flash = null; // { rows, left }
let saidLeft = 0;

function fit(canvas) {
  const scale = window.devicePixelRatio || 1;
  const w = Math.round(canvas.clientWidth * scale), h = Math.round(canvas.clientHeight * scale);
  if (canvas.width !== w || canvas.height !== h) Object.assign(canvas, { width: w, height: h });
  const g = canvas.getContext("2d");
  g.clearRect(0, 0, w, h);
  return g;
}

/** One trap: a wire crate, lit at its edges, with its load's mark inside. */
function trap(g, x, y, s, kind) {
  const [color, mark] = LOOKS[kind];
  const p = s * 0.07, a = x + p, b = y + p, w = s - 2 * p, u = w / 4;
  g.strokeStyle = g.fillStyle = color;
  g.globalAlpha = 0.16;
  g.fillRect(a, b, w, w);
  g.globalAlpha = 1;
  g.lineWidth = Math.max(2, s * 0.07);
  g.beginPath();
  g.roundRect(a, b, w, w, s * 0.14);
  const line = (x1, y1, x2, y2) => { g.moveTo(a + x1 * u, b + y1 * u); g.lineTo(a + x2 * u, b + y2 * u); };
  if (mark === "bar") line(1, 2, 3, 2);
  if (mark === "post") line(2, 1, 2, 3);
  if (mark === "slash" || mark === "cross") line(1, 3, 3, 1);
  if (mark === "back" || mark === "cross") line(1, 1, 3, 3);
  if (mark === "mesh") { line(1.35, 0.8, 1.35, 3.2); line(2.65, 0.8, 2.65, 3.2); }
  if (mark === "ring") { g.moveTo(a + 2.9 * u, b + 2 * u); g.arc(a + 2 * u, b + 2 * u, 0.9 * u, 0, 7); }
  g.stroke();
  if (mark === "dot") { g.beginPath(); g.arc(a + 2 * u, b + 2 * u, 0.6 * u, 0, 7); g.fill(); }
}

function drawBoard() {
  const g = fit(board);
  const s = Math.min(board.width / (COLS + 0.4), board.height / (ROWS + 0.4));
  const left = (board.width - COLS * s) / 2, top = board.height - (ROWS + 0.3) * s;
  // The wharf: two pilings and the planks, and a small mark at each column's foot to aim by.
  g.strokeStyle = "#6d8896";
  g.lineWidth = Math.max(2, s * 0.06);
  g.beginPath();
  g.moveTo(left - s * 0.08, top);
  g.lineTo(left - s * 0.08, top + ROWS * s + s * 0.08);
  g.lineTo(left + COLS * s + s * 0.08, top + ROWS * s + s * 0.08);
  g.lineTo(left + COLS * s + s * 0.08, top);
  for (let c = 1; c < COLS; c++) { g.moveTo(left + c * s, top + (ROWS + 0.08) * s); g.lineTo(left + c * s, top + (ROWS + 0.25) * s); }
  g.stroke();
  if (!game) return;
  game.wharf.forEach((row, r) => row.forEach((k, c) => { if (k >= 0) trap(g, left + c * s, top + r * s, s, k); }));
  if (!game.over) {
    const rest = game.restY;
    if (rest !== game.y) {
      g.strokeStyle = LOOKS[game.kind][0];
      g.globalAlpha = 0.65;
      g.lineWidth = Math.max(2, s * 0.05);
      g.setLineDash([s * 0.12, s * 0.12]);
      for (const [c, r] of game.cells) if (rest + r >= 0) g.strokeRect(left + (game.x + c + 0.18) * s, top + (rest + r + 0.18) * s, s * 0.64, s * 0.64);
      g.setLineDash([]);
      g.globalAlpha = 1;
    }
    for (const [c, r] of game.cells) if (game.y + r >= 0) trap(g, left + (game.x + c) * s, top + (game.y + r) * s, s, game.kind);
  }
  if (flash) {
    g.fillStyle = "#ffd27a";
    g.globalAlpha = 0.7 * (flash.left / FLASH_MS);
    for (const r of flash.rows) g.fillRect(left, top + (r + 0.4) * s, COLS * s, s * 0.2);
    g.globalAlpha = 1;
  }
}

function drawNext() {
  const g = fit(next);
  if (!game) return;
  const cells = LOADS[game.next].cells;
  const xs = cells.map(([c]) => c), ys = cells.map(([, r]) => r);
  const s = Math.min(next.width / 4, next.height / 2);
  for (const [c, r] of cells) trap(g, (c - Math.min(...xs)) * s, (r - Math.min(...ys)) * s, s, game.next);
}

function draw() {
  $("score").textContent = game?.score ?? 0;
  $("best").textContent = best;
  $("hauled").textContent = game?.hauled ?? 0;
  drawBoard();
  drawNext();
}

function show(title, words, go, { fresh = false, keys = false } = {}) {
  playing = false;
  $("title").textContent = title;
  $("words").textContent = words;
  $("words").hidden = !words;
  $("go").textContent = go;
  $("fresh").hidden = !fresh;
  $("keys").hidden = !keys;
  menu.hidden = false;
  $("go").focus();
  dirty = true;
}

function pause() {
  if (!playing) return;
  write(GAME, game.save());
  show("Paused", `${game.score} points`, "Keep playing", { fresh: true });
}

function play(fresh) {
  if (fresh || !game || game.over) {
    game = new Game();
    flash = null;
    $("said").textContent = "";
  }
  menu.hidden = true;
  playing = true;
  board.focus();
  dirty = true;
}

function set() {
  const { rows, points } = game.last;
  if (rows.length) {
    flash = { rows, left: FLASH_MS };
    $("said").textContent = `${rows.length === 1 ? "Hauled" : `${rows.length} rows hauled`} +${points}`;
    saidLeft = SAID_MS;
  }
  if (!game.over) return write(GAME, game.save());
  const record = game.score > best;
  if (record) write(BEST, (best = game.score));
  write(GAME, null);
  show(record ? "New best!" : "Wharf's full", `${game.score} points, ${game.hauled} ${game.hauled === 1 ? "row" : "rows"} hauled`, "Play again");
  // A pinch meant for the last load must not start the next game.
  $("go").disabled = true;
  setTimeout(() => { $("go").disabled = false; $("go").focus(); }, 900);
}

const KEYS = {
  ArrowLeft: () => game.move(-1),
  ArrowRight: () => game.move(1),
  ArrowDown: () => game.drop(),
  ArrowUp: pause,
  Escape: pause,
  Enter: () => game.turn(),
};

document.addEventListener("keydown", (e) => {
  if (playing) {
    const act = KEYS[e.key];
    if (!act) return;
    e.preventDefault();
    // Held down, a key slides on, but turns, drops and pauses once.
    if (e.repeat && e.key !== "ArrowLeft" && e.key !== "ArrowRight") return;
    act();
    dirty = true;
  } else if (e.key === "ArrowDown" || e.key === "ArrowUp") {
    e.preventDefault();
    (e.key === "ArrowDown" && !$("fresh").hidden ? $("fresh") : $("go")).focus();
  }
});
$("go").addEventListener("click", () => play(false));
$("fresh").addEventListener("click", () => play(true));

// The world comes first: whatever takes the page off the front stops the game.
document.addEventListener("visibilitychange", () => { if (document.hidden) pause(); });
window.addEventListener("blur", pause);
window.addEventListener("pagehide", pause);
window.addEventListener("resize", () => { dirty = true; });

let before = performance.now();
function frame(now) {
  requestAnimationFrame(frame);
  if (now - before < FRAME_MS - 4) return;
  const ms = Math.min(now - before, 100);
  before = now;
  if (playing) {
    const y = game.y;
    if (game.tick(ms)) set();
    if (game.y !== y || game.last) dirty = true;
    game.last = null;
  }
  if (flash) {
    flash.left -= ms;
    if (flash.left <= 0) flash = null;
    dirty = true;
  }
  if (saidLeft > 0 && (saidLeft -= ms) <= 0) $("said").textContent = "";
  if (dirty) {
    dirty = false;
    draw();
  }
}

if (game) show("Trap Stack", `Your last game: ${game.score} points`, "Keep playing", { fresh: true });
else show("Trap Stack", "Fill a row to haul it.", "Play", { keys: true });
requestAnimationFrame(frame);
