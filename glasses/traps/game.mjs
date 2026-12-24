// The rules of Trap Stack, with no screen in them: the page draws what this holds, and tests play it.
// Lobster traps come down onto a wharf eight across; a full row is hauled away. Narrower than most block games,
// because on the glasses every step sideways is a swipe.
export const COLS = 8;
export const ROWS = 13;

// Each load's traps as [column, row]. Twos and threes among the fours, and no zigzags: kinder to slow hands.
export const LOADS = [
  { name: "pair", size: 2, cells: [[0, 0], [1, 0]] },
  { name: "three", size: 3, cells: [[0, 1], [1, 1], [2, 1]] },
  { name: "corner", size: 2, cells: [[0, 0], [0, 1], [1, 1]] },
  { name: "square", size: 2, cells: [[0, 0], [1, 0], [0, 1], [1, 1]] },
  { name: "hook", size: 3, cells: [[2, 0], [0, 1], [1, 1], [2, 1]] },
  { name: "gaff", size: 3, cells: [[0, 0], [0, 1], [1, 1], [2, 1]] },
  { name: "tee", size: 3, cells: [[1, 0], [0, 1], [1, 1], [2, 1]] },
  { name: "string", size: 4, cells: [[0, 1], [1, 1], [2, 1], [3, 1]] },
];

const POINTS = [0, 10, 30, 60, 100];
const ROWS_A_LEVEL = 8;
const REST_MS = 600; // on the pile, before a load is set
const DROP_REST_MS = 350; // after a drop: time for one last slide
const MAX_RESTS = 8; // moves that may put the setting off

export class Game {
  constructor(random = Math.random, saved = null) {
    this.random = random;
    this.wharf = saved?.wharf ?? Array.from({ length: ROWS }, () => Array(COLS).fill(-1));
    this.score = saved?.score ?? 0;
    this.hauled = saved?.hauled ?? 0;
    this.bag = saved?.bag ?? [];
    this.next = saved?.next ?? this.draw();
    this.over = false;
    this.last = null; // the rows the last load filled, for the page to flash
    if (saved?.kind != null) this.bring(saved.kind);
    else this.bringNext();
  }

  /** What it takes to go on later: the load in the air starts again at the top. */
  save() {
    const { wharf, score, hauled, bag, next, kind } = this;
    return { wharf, score, hauled, bag, next, kind };
  }

  /** A saved game if [s] is one, else null: storage can hold anything. */
  static load(s, random = Math.random) {
    const kind = (k) => Number.isInteger(k) && k >= 0 && k < LOADS.length;
    const ok = s && Array.isArray(s.wharf) && s.wharf.length === ROWS &&
      s.wharf.every((r) => Array.isArray(r) && r.length === COLS && r.every((c) => c === -1 || kind(c))) &&
      kind(s.next) && kind(s.kind) && Array.isArray(s.bag) && s.bag.every(kind) &&
      Number.isInteger(s.score) && Number.isInteger(s.hauled);
    if (!ok) return null;
    const game = new Game(random, s);
    return game.over ? null : game;
  }

  get level() { return 1 + Math.floor(this.hauled / ROWS_A_LEVEL); }

  /** How long a load takes to come down one row. */
  get stepMs() { return Math.max(300, Math.round(1100 * 0.88 ** (this.level - 1))); }

  /** Every load once, shuffled, before any comes again. */
  draw() {
    if (!this.bag.length) {
      this.bag = LOADS.map((_, i) => i);
      for (let i = this.bag.length - 1; i > 0; i--) {
        const j = Math.floor(this.random() * (i + 1));
        [this.bag[i], this.bag[j]] = [this.bag[j], this.bag[i]];
      }
    }
    return this.bag.pop();
  }

  bringNext() {
    const kind = this.next;
    this.next = this.draw();
    this.bring(kind);
  }

  bring(kind) {
    const { size, cells } = LOADS[kind];
    this.kind = kind;
    this.cells = cells;
    this.x = Math.floor((COLS - size) / 2);
    this.y = -Math.min(...cells.map(([, r]) => r));
    this.fallen = 0;
    this.rested = 0;
    this.restMs = REST_MS;
    this.rests = 0;
    if (!this.fits(this.cells, this.x, this.y)) this.over = true;
  }

  fits(cells, x, y) {
    return cells.every(([c, r]) => {
      const col = x + c, row = y + r;
      return col >= 0 && col < COLS && row < ROWS && (row < 0 || this.wharf[row][col] === -1);
    });
  }

  get landed() { return !this.fits(this.cells, this.x, this.y + 1); }

  /** The row the load would come to rest at. */
  get restY() {
    let y = this.y;
    while (this.fits(this.cells, this.x, y + 1)) y++;
    return y;
  }

  place(cells, x, y) {
    if (this.over || !this.fits(cells, x, y)) return false;
    Object.assign(this, { cells, x, y });
    if (this.rested > 0 && this.rests < MAX_RESTS) {
      this.rested = 0;
      this.rests++;
    }
    return true;
  }

  move(by) { return this.place(this.cells, this.x + by, this.y); }

  /** A quarter turn clockwise, stepping aside or up one where the side or the pile is in the way. */
  turn() {
    const size = LOADS[this.kind].size;
    const turned = this.cells.map(([c, r]) => [size - 1 - r, c]);
    return [[0, 0], [-1, 0], [1, 0], [0, -1], [-2, 0], [2, 0]].some(([dx, dy]) => this.place(turned, this.x + dx, this.y + dy));
  }

  drop() {
    if (this.over) return;
    this.y = this.restY;
    this.rested = 0;
    this.restMs = DROP_REST_MS;
  }

  /** [ms] go by. True when a load was set. */
  tick(ms) {
    if (this.over) return false;
    if (this.landed) {
      this.fallen = 0;
      this.rested += ms;
      if (this.rested < this.restMs) return false;
      this.set();
      return true;
    }
    this.fallen += ms;
    if (this.fallen >= this.stepMs) {
      this.fallen = 0;
      this.y++;
    }
    return false;
  }

  set() {
    let above = false;
    for (const [c, r] of this.cells) {
      if (this.y + r < 0) above = true;
      else this.wharf[this.y + r][this.x + c] = this.kind;
    }
    const full = this.wharf.flatMap((row, i) => (row.includes(-1) ? [] : [i]));
    const points = POINTS[full.length] * this.level;
    this.last = { rows: full, points };
    if (full.length) {
      this.wharf = this.wharf.filter((_, i) => !full.includes(i));
      while (this.wharf.length < ROWS) this.wharf.unshift(Array(COLS).fill(-1));
      this.hauled += full.length;
      this.score += points;
    }
    if (above) this.over = true;
    else this.bringNext();
  }
}
