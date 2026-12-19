#!/usr/bin/env node
// The boat app's own schedule engine (site/index.html in Hectrvictorious/swans-island-boat), run on every day from
// April 2026 through 2027 and on a spread of weather, written out for the glasses' copy (rehearse boat/) to match:
//
//   node testphone/boat_golden.js ../swans-island-boat/site/index.html > rehearse/src/test/resources/boat/golden.json
//
// The Build workflow runs it on the boat app as it is now and compares, so a timetable changed there shows here.
'use strict';
const fs = require('fs');
const vm = require('vm');

const page = fs.readFileSync(process.argv[2], 'utf8');
const start = page.indexOf('/* ===== Schedule engine ===== */');
const end = page.indexOf('})(typeof window !== \'undefined\' ? window : globalThis);', start);
if (start < 0 || end < 0) throw new Error('no schedule engine in ' + process.argv[2]);
const box = { module: { exports: {} }, globalThis: {} };
vm.runInNewContext(page.slice(start, end) + '})(globalThis);', box);
const E = box.module.exports;

const notes = [], days = {};
const note = t => { let i = notes.indexOf(t); if (i < 0) { i = notes.length; notes.push(t); } return i; };
for (let t = Date.UTC(2026, 3, 1); t <= Date.UTC(2027, 11, 31); t += 864e5) {
  const d = new Date(t), p = E.dayPlan(d.getUTCFullYear(), d.getUTCMonth() + 1, d.getUTCDate());
  const legs = p.legs.map(L => [L.from, L.to, L.t, L.arr].join('-') + (L.nopax ? '-x' : '') + (L.soft ? '-s' : '')).join(',');
  days[p.key] = [p.label, p.holiday || '', p.season.assumed, legs, p.notes.map(n => note(n.text))];
}
// The ride rating: marine forecast sentences as the NWS writes them, and the five levels over a spread of weather.
const marine = [
  'SW winds 5 to 10 kt. Seas 1 to 2 ft. Wave Detail: E 1 foot at 5 seconds and SW 1 foot at 5 seconds.',
  'S winds 15 to 20 kt with gusts up to 30 kt. Seas 3 to 5 ft.',
  'NW winds less than 10 kt. Seas around 2 ft.',
  'E winds 10 kt, increasing to 20 to 25 kt after midnight. Seas building to 4 to 6 ft. Patchy fog.',
  'N winds 20 to 25 kt. Gusts up to 35 kt. Seas 4 to 7 ft. Freezing spray.',
  'Variable winds less than 5 kt. Seas less than 1 ft.',
  'SW winds around 10 kt. Waves 2 ft or less.',
  'W winds 10 to 15 kt with gusts to 20 kt. Seas 2 to 3 ft. Wave Detail: S 2 ft at 6 seconds.',
  'SE winds 25 to 30 kt with gusts up to 40 kt. Seas 8 to 11 ft. Rain and fog.',
].map(t => [t, E.parseMarine(t)]);
const tiers = [];
for (const S of [null, 5, 10, 15, 20, 30]) for (const G of [null, 20, 45]) for (const W of [null, 1, 3, 5, 7])
  for (const dir of [null, 200]) for (const alerts of [[], ['Small Craft Advisory'], ['Gale Warning']]) {
    const r = E.rideTier({ S, G, seasMid: W, dir, alerts: alerts.map(event => ({ event })) });
    tiers.push([S, G, W, dir, alerts[0] || '', r.tier, r.why.includes('south')]);
  }
process.stdout.write(JSON.stringify({ notes, days, marine, tiers }, null, 0).replace(/("\d{4}-\d\d-\d\d":|\["[A-Z]{1,3} winds|\[(?:null|\d+),(?:null|\d+),)/g, '\n$1') + '\n');
