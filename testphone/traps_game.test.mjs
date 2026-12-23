// Trap Stack's rules (glasses/traps/game.mjs). Run: node --test testphone/traps_game.test.mjs
import assert from "node:assert/strict";
import test from "node:test";
import { COLS, Game, LOADS, ROWS } from "../glasses/traps/game.mjs";

function seeded(seed) {
  return () => {
    seed = (seed * 1664525 + 1013904223) >>> 0;
    return seed / 2 ** 32;
  };
}
const kind = (name) => LOADS.findIndex((l) => l.name === name);
/** A game with [name] in the air and [rows] at the foot of the wharf, "#" a trap. */
function at(name, ...rows) {
  const game = new Game(seeded(1));
  rows.forEach((row, i) => { game.wharf[ROWS - rows.length + i] = [...row].map((c) => (c === "#" ? 0 : -1)); });
  game.bring(kind(name));
  return game;
}
const settle = (game) => { while (!game.tick(50)); };

test("every load comes once before any comes again", () => {
  const game = new Game(seeded(7));
  const seen = [game.kind, game.next, ...Array.from({ length: LOADS.length - 2 }, () => game.draw())];
  assert.equal(new Set(seen).size, LOADS.length);
});

test("loads stop at both sides, and four turns bring each back", () => {
  for (const l of LOADS) {
    const game = at(l.name);
    game.tick(game.stepMs);
    const before = JSON.stringify([game.x, game.y, [...game.cells].sort()]);
    for (let i = 0; i < 4; i++) assert.ok(game.turn(), l.name);
    assert.equal(JSON.stringify([game.x, game.y, [...game.cells].sort()]), before, l.name);
    while (game.move(-1));
    assert.equal(Math.min(...game.cells.map(([c]) => game.x + c)), 0);
    while (game.move(1));
    assert.equal(Math.max(...game.cells.map(([c]) => game.x + c)), COLS - 1);
  }
});

test("a full row is hauled, what is above comes down, and it scores", () => {
  const game = at("pair", "#.......", "###..###");
  game.drop();
  settle(game);
  assert.deepEqual(game.last, { rows: [ROWS - 1], points: 10 });
  assert.equal(game.hauled, 1);
  assert.deepEqual(game.wharf[ROWS - 1], [0, -1, -1, -1, -1, -1, -1, -1]);
});

test("two rows at once are worth more than two apart", () => {
  const game = at("square", "###..###", "###..###");
  game.drop();
  settle(game);
  assert.equal(game.score, 30);
});

test("a dropped load can still slide once under a ledge, but not for ever", () => {
  const game = at("pair");
  game.drop();
  game.tick(200);
  assert.ok(game.move(-1));
  let ms = 0;
  while (!game.tick(50)) {
    ms += 50;
    game.move(ms % 100 ? 1 : -1);
    assert.ok(ms < 5000, "it never set");
  }
});

test("a turn against the side steps in", () => {
  const game = at("string");
  game.tick(game.stepMs);
  game.turn();
  while (game.move(1));
  assert.ok(game.turn());
  assert.ok(game.fits(game.cells, game.x, game.y));
});

test("it speeds up by the rows hauled, to a limit", () => {
  const game = new Game(seeded(1));
  const slow = game.stepMs;
  game.hauled = 8;
  assert.ok(game.level === 2 && game.stepMs < slow);
  game.hauled = 800;
  assert.equal(game.stepMs, 300);
});

test("a saved game goes on as it was, and anything else is refused", () => {
  const game = at("tee", "##....##");
  game.score = 40;
  const back = Game.load(JSON.parse(JSON.stringify(game.save())), seeded(2));
  assert.deepEqual(back.save(), game.save());
  for (const bad of [null, 3, {}, { ...game.save(), kind: 99 }, { ...game.save(), wharf: [[]] }]) assert.equal(Game.load(bad), null);
});

test("random play always ends, with nothing left full and nothing out of bounds", () => {
  for (let seed = 1; seed <= 200; seed++) {
    const random = seeded(seed);
    const game = new Game(random);
    let sets = 0;
    while (!game.over) {
      const r = random();
      if (r < 0.3) game.move(-1);
      else if (r < 0.6) game.move(1);
      else if (r < 0.8) game.turn();
      else game.drop();
      if (game.tick(120)) sets++;
      assert.ok(game.over || game.fits(game.cells, game.x, game.y));
      assert.ok(game.wharf.length === ROWS && game.wharf.every((row) => row.length === COLS && row.includes(-1)));
      assert.ok(sets < 5000);
    }
  }
});
