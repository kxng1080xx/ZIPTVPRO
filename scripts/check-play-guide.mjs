// node scripts/check-play-guide.mjs — /play's ports of names.rs logo_key and epg.rs KeyIndex::lookup (same cases as the Rust tests).
import assert from 'node:assert';
import { logoKey, guideFile } from '../public/play/titles.js';

assert.deepStrictEqual(logoKey('US: CNN HD'), { name: 'cnn', cc: 'us' });
assert.deepStrictEqual(logoKey('[UK] Sky Sports Main Event FHD'), { name: 'skysportsmainevent', cc: 'gb' });
assert.deepStrictEqual(logoKey('USA - Catchy Comedy'), { name: 'catchycomedy', cc: 'us' });
assert.deepStrictEqual(logoKey('ESPN 2'), { name: 'espn2', cc: '' });
assert.deepStrictEqual(logoKey('WGN AMERICA HD | USA'), { name: 'wgnamerica', cc: 'us' });

const idx = { urls: ['a', 'b', 'c'], ids: { 'bbctwo.uk': 0 }, names: { cnn: 1, 'cnn.us': 2 } };
assert.strictEqual(guideFile(idx, 'whatever', 'BBCTwo.uk'), 'a');
assert.strictEqual(guideFile(idx, 'US: CNN HD', null), 'c');
assert.strictEqual(guideFile(idx, 'CNN', null), 'b');
assert.strictEqual(guideFile(idx, 'zzz', null), null);
const tv = { urls: ['cozi', 'metv'], names: { cozitv: 0, me: 1 } };
assert.strictEqual(guideFile(tv, 'Cozi', null), 'cozi');
assert.strictEqual(guideFile(tv, 'US| COZI TV', null), 'cozi');
assert.strictEqual(guideFile(tv, 'Me TV', null), 'metv');
assert.strictEqual(guideFile(tv, 'Nothing', null), null);
console.log('play guide ok');
