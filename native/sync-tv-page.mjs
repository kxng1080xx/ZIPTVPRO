// Makes the PC's TV page (native/core/src/tv) a copy of /play (public/play on main): same app.js, styles and mkv.js.
// Only pc.js (what the page asks the PC's server) and vendor/ stay the PC's own.
//   node native/sync-tv-page.mjs        reads main as committed (what Cloudflare deploys after the push)
// Then rebuild the core (lan.rs include_str!s these files).
import { execFileSync } from 'node:child_process';
import { writeFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const out = join(dirname(fileURLToPath(import.meta.url)), 'core/src/tv');
const show = f => execFileSync('git', ['show', `main:public/${f}`], { cwd: out, encoding: 'utf8', maxBuffer: 1 << 26, stdio: ['ignore', 'pipe', 'ignore'] });
const put = (f, s) => { writeFileSync(join(out, f), s); console.log('tv/' + f); };

for (const f of ['app.js', 'app.css', 'web.css', 'mkv.js', 'a52.js']) {
  let s;
  try { s = show('play/' + f); } catch { continue; } // not on main yet
  if (/['"`(]\/play\//.test(s)) throw new Error(`play/${f} still names /play/ paths: go through PLAY.base`);
  put(f, s);
}

// index.html: play.html with the PC's scripts instead of backend.js, and no web-app icons (the PC has none).
const html = show('play.html')
  .split('\n').filter(l => !/rel="(manifest|apple-touch-icon|icon)"/.test(l)).join('\n')
  .replaceAll('/play/', '/tv/')
  .replace(/<script type="module" src="\/tv\/backend\.js"><\/script>/, '<script src="/tv/pc.js"></script>\n<script src="/tv/app.js"></script>');
if (!html.includes('/tv/pc.js')) throw new Error('play.html no longer loads backend.js the way this script expects');
put('index.html', html);
