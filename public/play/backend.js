/* ZIPTV Pro on the web (/play): the TV page (app.js, the v11 phone/PC server's /tv page) with its
   /api/tv routes answered here, in this browser, the way native/core/src/lan.rs answers them.
   - Your provider login and your favorites, history, progress and playlists stay in this browser (localStorage).
   - Nothing about movies, shows or channels passes through Cloudflare: the provider's lists, TMDB, Cinemeta and the
     source sites are all asked by this browser directly, and the <video> element loads the video itself.
     (Cloudflare only serves these files and /api/config, the TMDB token.) A site that blocks browsers (CORS) can't be used. */
import { cleanTitle, fold, matchKey, cleanChannelName, guideFile } from './titles.js';
import { lookup, personMovies } from './tmdb.js';
import { findSources } from './scrapers.js';

const enc = encodeURIComponent;
const LS = {
  get(k, d) { try { const v = localStorage.getItem('zp.' + k); return v == null ? d : JSON.parse(v); } catch (e) { return d; } },
  set(k, v) { try { localStorage.setItem('zp.' + k, JSON.stringify(v)); } catch (e) {} },
};
/* Playlists saved in this browser: [{ id, name, host, user, pass, cloud }] (cloud = its id on the device code). */
let saved = LS.get('playlists', null);
if (!saved) { const c = LS.get('creds', null); saved = c ? [{ id: 'p' + Date.now(), name: c.host.replace(/^https?:\/\//, ''), ...c }] : []; LS.set('playlists', saved); }
let creds = saved.find(p => p.id === LS.get('active', '')) || saved[0] || null;
const YEAR = new Date().getFullYear();

/* ------------------------------------------------------------ provider (Xtream Codes player_api) */
// The provider's lists: straight from the provider when it lets browsers read them (CORS, https), else through
// /api/proxy (owner's choice: lists only, small JSON). Video never goes through the proxy.
let direct = null; // null = not tried yet
function getJson(u) {
  const ok = r => { if (!r.ok) throw new Error('HTTP ' + r.status); return r.json(); };
  const proxied = () => fetch('/api/proxy?url=' + enc(u)).then(ok);
  if (direct === false || (location.protocol === 'https:' && /^http:/i.test(u))) return proxied();
  return fetch(u).then(ok).then(j => { direct = true; return j; }, e => { if (direct || /^HTTP/.test(e.message)) throw e; direct = false; return proxied(); });
}
const xt = (c, params) => getJson(`${c.host}/player_api.php?username=${enc(c.user)}&password=${enc(c.pass)}${params ? '&' + params : ''}`);
const str = v => (v == null || v === '' ? null : String(v));
const uniq = (list, id = x => x.id) => { const seen = new Set(); return list.filter(x => !seen.has(id(x)) && seen.add(id(x))); };
const arr = v => (Array.isArray(v) ? v : v && typeof v === 'object' ? Object.values(v) : []);

// The M3U file: straight when the host allows browsers, else through /api/proxy.
function getM3u(url) {
  const get = u => fetch(u).then(r => { if (!r.ok) throw new Error('HTTP ' + r.status); return r.text(); });
  const t = location.protocol === 'https:' && /^http:/i.test(url) ? get('/api/proxy?url=' + enc(url)) : get(url).catch(() => get('/api/proxy?url=' + enc(url)));
  return t.then(x => { if (!/#EXTM3U|#EXTINF/i.test(x.slice(0, 2000))) throw new Error('not an M3U playlist'); return x; });
}
/* An M3U playlist (no username): one file, parsed like core/src/m3u.rs. A video file (.mp4/.mkv…) or an Xtream
   /movie/ or /series/ path is a movie, everything else a live channel; group-title is the category. */
const urls = new Map(); // channel/movie id -> its address in the file
let m3uP = null;
function m3u() {
  if (m3uP) return m3uP;
  return (m3uP = getM3u(creds.url).then(t => {
    const live = [], movies = [], groups = new Map();
    let info = null;
    for (const raw of t.split(/\r?\n/)) {
      const line = raw.trim();
      if (!line) continue;
      if (/^#EXTINF/i.test(line)) { info = line; continue; }
      if (line[0] === '#' || !info) continue;
      const attr = k => { const m = new RegExp(k + '="([^"]*)"', 'i').exec(info); return m ? m[1] : ''; };
      const name = info.slice(info.lastIndexOf(',') + 1).trim() || attr('tvg-name') || 'Channel';
      const group = attr('group-title') || 'Uncategorized', logo = attr('tvg-logo') || null, path = line.split('?')[0].toLowerCase();
      const vod = /\.(mp4|mkv|avi|mov|m4v|wmv|flv|webm)$/.test(path) || /\/(movie|series)\//.test(path);
      const id = (vod ? 'm' : 'l') + (live.length + movies.length);
      urls.set(id, line);
      if (vod) movies.push({ id, name, poster: logo, year: null, rating: 0, ext: (/\.(\w+)$/.exec(path) || [])[1] || null, added: 0 });
      else {
        if (!groups.has(group)) groups.set(group, String(groups.size + 1));
        live.push({ id, name: cleanChannelName(name), logo, alt: null, cat: groups.get(group), raw: name, epg: attr('tvg-id') || null });
      }
      info = null;
    }
    const count = {};
    for (const c of live) count[c.cat] = (count[c.cat] || 0) + 1;
    return { live: { items: live, cats: [...groups].map(([name, id]) => ({ id, name, count: count[id], pinned: false })) }, movie: { items: movies }, series: { items: [] } };
  }));
}
const cat = {};
function load(kind) {
  if (cat[kind]) return cat[kind];
  // ponytail: "Login without provider" on /connect: empty lists, so only TMDB/Cinemeta titles + scrapers show.
  if (creds.tmdb) return (cat[kind] = Promise.resolve({ items: [], cats: [] }));
  const p = creds.type === 'm3u' ? m3u().then(all => all[kind])
    : kind === 'live'
    ? Promise.all([xt(creds, 'action=get_live_categories'), xt(creds, 'action=get_live_streams')]).then(([cats, list]) => {
      const items = uniq(arr(list).filter(s => s && s.stream_id != null).map(s => ({ id: String(s.stream_id), name: cleanChannelName(s.name), logo: str(s.stream_icon), alt: null, cat: String(s.category_id ?? ''),
        raw: str(s.name), epg: str(s.epg_channel_id) })));
      const count = {};
      for (const c of items) count[c.cat] = (count[c.cat] || 0) + 1;
      return { items, cats: arr(cats).map(c => ({ id: String(c.category_id), name: String(c.category_name || ''), count: count[String(c.category_id)] || 0, pinned: false })) };
    })
    : kind === 'movie'
      ? xt(creds, 'action=get_vod_streams').then(list => ({ items: uniq(arr(list).filter(s => s && s.stream_id != null).map(s => ({
        id: String(s.stream_id), name: String(s.name || '').trim(), poster: str(s.stream_icon), year: str(s.year) || str(s.releaseDate),
        rating: parseFloat(s.rating) || 0, ext: str(s.container_extension), added: +s.added || 0,
      }))) }))
      // Series categories only matter for the Anime tab ("Anime …" categories); a provider without them is fine.
      : Promise.all([xt(creds, 'action=get_series'), xt(creds, 'action=get_series_categories').catch(() => [])]).then(([list, cats]) => ({
        items: uniq(arr(list).filter(s => s && s.series_id != null).map(s => ({
          id: String(s.series_id), name: String(s.name || '').trim(), poster: str(s.cover), year: str(s.year) || str(s.releaseDate),
          rating: parseFloat(s.rating) || 0, added: +s.last_modified || 0, cat: String(s.category_id ?? ''),
        }))),
        cats: arr(cats).map(c => ({ id: String(c.category_id), name: String(c.category_name || '') })),
      }));
  // ponytail: a failed list stays empty until Settings > Refresh (no retry storm through the proxy).
  cat[kind] = p.catch(e => { console.warn('provider', kind, e); blocked(); return { items: [], cats: [] }; });
  return cat[kind];
}
const out = ({ added, ...v }) => v; // the JSON shape lan.rs sends (no "added")
const byIds = (items, ids) => { const m = new Map(items.map(x => [x.id, x])); return uniq(ids.map(i => m.get(String(i))).filter(Boolean)).map(out); };
const recentlyAdded = (items, n) => items.filter(x => x.added > 0).sort((a, b) => b.added - a.added).slice(0, n).map(out);
const top = items => items.filter(x => x.rating >= 7 && x.rating <= 9.7).sort((a, b) => b.rating - a.rating || b.added - a.added).slice(0, 30).map(out);

/* "Dune" and "Dune 4K" are one title: matched on the cleaned title and, when both sides have one, the year. */
const indexes = {};
async function matcher(kind) {
  if (indexes[kind]) return indexes[kind];
  const { items } = await load(kind), by = new Map();
  for (const x of items) {
    const [t, y] = cleanTitle(x.name), k = matchKey(t);
    if (!by.has(k)) by.set(k, []);
    by.get(k).push([x.id, x.year || y]);
  }
  return (indexes[kind] = (title, year) => {
    const [t, y] = cleanTitle(title), want = year || y;
    const hit = (by.get(matchKey(t)) || []).find(([, yy]) => !yy || !want || String(yy).slice(0, 4) === String(want).slice(0, 4));
    return hit ? hit[0] : null;
  });
}

/* The provider's lists couldn't be read in this browser: say so once; the rest of the app still works. */
function blocked() {
  if (document.getElementById('blocked')) return;
  const d = document.createElement('div');
  d.id = 'blocked';
  d.innerHTML = '<span></span><a class="f" tabindex="0" data-go="settings">Playlists</a><a class="f" tabindex="0" aria-label="Dismiss">✕</a>';
  d.firstChild.textContent = `Couldn't load ${creds.name || creds.host}. Built-in movies and series still play.`;
  d.querySelectorAll('a').forEach(a => { a._act = a.onclick = () => { d.remove(); if (a.dataset.go && window.goTab) goTab('settings'); }; });
  document.body.appendChild(d);
}

/* ------------------------------------------------------------ this browser's user data (user.rs) */
// Cards taken off Continue watching (the app's removeFromContinue): id -> when (s). Watching it again brings it back.
const cardId = p => (p.series_id ? 'series:' + p.series_id : p.key);
const removed = () => LS.get('cwRemoved', {});
const favs = kind => LS.get('fav.' + kind, []);
const recent = () => LS.get('recent', []);
const progress = () => LS.get('progress', []);
const done = p => p.duration_ms > 0 && p.position_ms >= p.duration_ms * 0.95;
const lists = () => LS.get('lists', []); // [[name, [movie ids]]]
async function listsJson() {
  const l = lists();
  if (!l.length) return [];
  const { items } = await load('movie');
  return l.map(([name, ids]) => ({ name, movies: byIds(items, ids) })).filter(x => x.movies.length);
}

/* ------------------------------------------------------------ Cinemeta (Stremio's free catalog) */
const cineCache = {};
const cineGet = path => fetch('https://v3-cinemeta.strem.io/' + path).then(r => r.json()).catch(() => null);
function cineItems(v) {
  return arr(v && v.metas).map(m => {
    const imdb = [m.imdb_id, m.id].find(x => typeof x === 'string' && x.startsWith('tt'));
    if (!imdb || !m.name) return null;
    const y = /\d{4}/.exec(m.releaseInfo || '');
    return { imdb, name: m.name, year: y ? y[0] : null, poster: m.poster ? m.poster.replace('/poster/small/', '/poster/medium/') : null, rating: parseFloat(m.imdbRating) || 0 };
  }).filter(Boolean);
}
async function cineCatalog(kind, paths) {
  const pages = await Promise.all(paths.map(p => {
    const key = kind + '/' + p;
    return cineCache[key] || (cineCache[key] = cineGet(`catalog/${key}.json`).then(cineItems).then(v => { if (!v.length) delete cineCache[key]; return v; }));
  }));
  return uniq(pages.flat(), c => c.imdb);
}
/* A title the playlist has is its own copy (plays from the provider) with Cinemeta's name/poster/year; the rest are "ext:<imdb>". */
async function cineRow(series, items, onlyMissing) {
  const kind = series ? 'series' : 'movie', match = await matcher(kind), { items: all } = await load(kind);
  const own = new Map(all.map(x => [x.id, x]));
  return uniq(items.map(c => {
    const id = match(c.name, c.year), mine = id && own.get(id);
    if (mine) return onlyMissing ? null : { ...out(mine), name: c.name, ...(c.poster ? { poster: c.poster } : {}), ...(c.year ? { year: c.year } : {}),
      rating: mine.rating > 0 && mine.rating <= 9.7 ? mine.rating : c.rating }; // 0 or 10 = the provider has none
    return { id: 'ext:' + c.imdb, name: c.name, poster: c.poster, year: c.year, rating: c.rating };
  }).filter(Boolean));
}
const grids = {};
async function grid(series) {
  const kind = series ? 'series' : 'movie';
  if (grids[kind]) return grids[kind];
  const pages = Array.from({ length: 20 }, (_, i) => (i ? 'top/skip=' + i * 50 : 'top'));
  const [extras, match, { items }] = await Promise.all([cineCatalog(kind, pages), matcher(kind), load(kind)]);
  const own = uniq(items, x => match(x.name, x.year) || x.id).map(out);
  const yr = v => parseInt(String(v.year || '').slice(0, 4)) || 0;
  return (grids[kind] = own.concat(await cineRow(series, extras, true)).sort((a, b) => yr(b) - yr(a)));
}

/* ------------------------------------------------------------ guide (per channel), like core/src/lib.rs epg():
   the app's own guide first (epgshare01, built into the repo's epg-data branch by scripts/build-epg.mjs; provider
   guides are often empty or wrong), the provider's full schedule as fallback. GitHub serves both to browsers. */
const EXT_BASE = 'https://raw.githubusercontent.com/kxng1080xx/ZIPTVPRO/epg-data/';
let extIndex = null;
function external(ch) {
  if (!extIndex) extIndex = fetch(EXT_BASE + 'index.json').then(r => r.ok ? r.json() : null).catch(() => null)
    .then(i => { if (!i) extIndex = null; return i; }); // failed: ask again next time
  return extIndex.then(idx => {
    const f = guideFile(idx, ch.raw || ch.name, ch.epg);
    return f ? fetch(`${EXT_BASE}ch/${f}.json`).then(r => r.ok ? r.json() : []) : [];
  }).then(l => arr(l).map(e => ({ title: String(e.title || ''), desc: String(e.description || ''), start: +e.start_timestamp || 0, end: +e.end_timestamp || 0 })))
    .catch(() => []);
}
const b64 = s => {
  if (!s || s.length % 4 || !/^[A-Za-z0-9+/]+=*$/.test(s)) return s || '';
  try { return new TextDecoder().decode(Uint8Array.from(atob(s), c => c.charCodeAt(0))); } catch (e) { return s; }
};
const epgCache = {};
function epg(id) {
  const c = epgCache[id];
  if (c && Date.now() - c.at < 10 * 60000) return c.p;
  // get_simple_data_table is the whole schedule; get_short_epg often only has past items. M3U has no player_api.
  const provider = () => creds.type === 'm3u' || creds.tmdb ? [] : xt(creds, 'action=get_simple_data_table&stream_id=' + enc(id)).then(j => arr(j && j.epg_listings).map(e => ({
    title: b64(e.title), desc: b64(e.description), start: +e.start_timestamp || 0, end: +(e.stop_timestamp || e.end_timestamp) || 0,
  })).filter(e => e.end > e.start)).catch(() => []);
  const p = load('live').then(({ items }) => items.find(x => x.id === id)).then(ch => ch ? external(ch) : [])
    .then(l => l.length ? l : provider()).catch(() => []);
  epgCache[id] = { at: Date.now(), p };
  return p;
}

/* A running log of why things did or didn't play (sources, live channels, buffering, errors), like the apps':
   kept in this browser and sent to the device code's cloud record. logText = the recent log (/connect "Download log");
   logNew = lines not yet stored in R2 (/connect "Stream log"), kept here until the server says they're stored. */
let logText = LS.get('debug_log', ''), logNew = LS.get('debug_new', ''), logTimer = 0;
function dlog(line) {
  const d = new Date(), p = n => String(n).padStart(2, '0');
  const row = `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())} ${line}\n`;
  logText = (logText + row).slice(-100000);
  logNew = (logNew + row).slice(-200000); // ponytail: 200 KB waits here while R2 is unreachable; older unsent lines drop
  LS.set('debug_log', logText); LS.set('debug_new', logNew);
  if (!logTimer) logTimer = setTimeout(sendLog, 20000); // at most every 20 s, even while lines keep coming
}
function sendLog(leaving) {
  clearTimeout(logTimer); logTimer = 0;
  const lines = logNew;
  if (!lines) return;
  const tz = -new Date().getTimezoneOffset() / 60;
  // Leaving the page: keepalive lets the request finish after the tab closes (browsers cap such a body at 64 KB).
  fetch('/api/device', { method: 'POST', headers: { 'Content-Type': 'application/json' }, keepalive: !!leaving && lines.length < 60000,
    body: JSON.stringify({ device_id: deviceCode(), platform: 'web', app_version: 'web', action: 'log',
      log: leaving ? '' : `ZIPTV Pro web · ${navigator.userAgent}\n${logText}`,
      lines: `# ${new Date().toISOString()} · UTC${tz >= 0 ? '+' : ''}${tz} · ${navigator.userAgent}\n${lines}` }) })
    .then(r => r.json()).then(r => {
      if (r && r.r2 && logNew.startsWith(lines)) { logNew = logNew.slice(lines.length); LS.set('debug_new', logNew); }
    }).catch(() => {});
}
addEventListener('pagehide', () => sendLog(true));
document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'hidden') sendLog(true); });

/* ------------------------------------------------------------ built-in sources (scrapers.js, in this browser) */
async function sources(q) {
  const ext = /^ext:(tt\d+)/.exec(q.get('id') || '');
  const tag = `  [${q.get('title') || ''}${q.get('series') === '1' ? ` S${q.get('season')}E${q.get('episode')}` : ''}]`, log = m => dlog(`${tag} ${m}`);
  dlog(`Search ${q.get('title') || ''} (${q.get('year') || '?'})`);
  const found = await findSources({ title: q.get('title') || '', year: q.get('year') || '', series: q.get('series') || '0',
    season: q.get('season') || '0', episode: q.get('episode') || '0', imdb: ext ? ext[1] : '', log }).then(l => [l], e => { log(`search failed: ${e && e.message}`); return [[]]; });
  // Best first for a browser: H.264 before HEVC/HDR (unless this browser decodes it), plain audio before E-AC3/DTS,
  // then 1080p, 720p, 4K, the rest. Every link is a plain https URL the <video> element opens itself.
  const hevc = /hevc10/.test(q.get('caps') || ''), rank = h => (h === 1080 ? 0 : h === 720 ? 1 : h >= 2160 ? 2 : 3);
  // English first, like the app's default audio language: tagged English, then untagged, then other languages only.
  const other = /\b(hindi|tamil|telugu|malayalam|kannada|bengali|punjabi|marathi|urdu|korean|japanese|chinese|spanish|french|german|italian|russian|turkish)\b/;
  const lang = t => (/\b(english|eng)\b/.test(t) ? 0 : other.test(t) ? 200 : 100);
  const score = l => {
    const t = ((l.title || '') + ' ' + (l.label || '')).toLowerCase();
    return lang(t) + (!hevc && /hevc|x265|h\.?265|10.?bit|\bhdr|dolby.?vision|\bdv\b|\bav1\b/.test(t) ? 40 : 0) +
      // Safari plays Dolby Digital (Plus) itself: there only DTS/TrueHD-labelled copies go down the list.
      ((apple ? /truehd|\bdts/ : /e-?ac-?3|\bddp|dd\+|atmos|truehd|\bdts/).test(t) ? 20 : 0) + rank(l.height) * 4 + (/\.mkv\b|\bmkv\b/.test(l.url + ' ' + t) ? 1 : 0);
  };
  // A browser that can't switch soundtracks (Chrome, Firefox) would play a dual-audio file's first track, usually Hindi:
  // there, only English-only copies (and HLS, whose tracks hls.js switches) are offered.
  const canSwitch = 'audioTracks' in HTMLMediaElement.prototype;
  const hindiFirst = l => !l.hls && /\b(hindi|dual|multi)\b/i.test(`${l.title || ''} ${l.label || ''}`);
  // DASH (.mpd) plays nowhere here. Safari (iPad/iPhone/Mac) can't open MKV itself: mkv.js repackages it there
  // (MediaSource), and without MediaSource those are dropped up front.
  const apple = /Apple/.test(navigator.vendor || ''), remux = !!(window.ManagedMediaSource || window.MediaSource);
  const mkv = l => /\.(mkv|avi)(\?|$)|\bmkv\b/i.test(`${l.url} ${l.title || ''} ${l.label || ''}`);
  // PixelDrain refuses any download a web page makes (its hotlink check reads the browser's Sec-Fetch headers, and it
  // refuses Cloudflare too): only the apps play those.
  const ranked = uniq(found.flat().filter(l => l && /^https:/i.test(l.url) && !/\.mpd(\?|$)/i.test(l.url) && !(apple && mkv(l) && !remux) &&
    !/pixeldrain\./i.test(l.url) &&
    (canSwitch || !hindiFirst(l))), l => l.url)
    .map((l, i) => [score(l), i, l]).sort((a, b) => a[0] - b[0] || a[1] - b[1]).slice(0, 20).map(x => x[2]);
  // Only what this browser really plays: each link is opened here (host -> browser, never through the server).
  // HLS plays through hls.js, which needs the playlist readable here (CORS); Safari plays it natively.
  const hlsOk = u => (!window.MediaSource ? Promise.resolve(true) : fetch(u, { signal: AbortSignal.timeout(8000) }).then(r => r.ok && r.text()).then(t => !!t && t.includes('#EXTM3U'), () => false));
  // Safari won't load a video that isn't on screen, so it can't be test-played there: Auto tries each in turn instead
  // (a copy that errors or stalls moves on to the next). Its own HLS player needs no CORS.
  const ok = apple ? ranked.map(() => true) : await pool(ranked, 5, l => (l.hls ? hlsOk(l.url) : canPlay(l.url)));
  log(`found ${found.flat().length}, ${ranked.length} this browser can open, ${ok.filter(Boolean).length} played in a test`);
  return ranked.filter((l, i) => ok[i]).slice(0, 15).map(l => ({ url: l.url, label: l.label, height: l.height || 0, hls: !!l.hls, mkv: apple && !l.hls && mkv(l) }));
}
/* A link counts when a muted, hidden <video> decodes picture AND sound from it within 15 s (H.264/AAC yes;
   HEVC on most PCs, E-AC3/DTS audio in Chrome/Firefox, dead or HTML-challenge links: no). */
function canPlay(url) {
  return new Promise(res => {
    const v = document.createElement('video');
    let done = false;
    const end = ok => { if (done) return; done = true; clearTimeout(t); v.removeAttribute('src'); try { v.load(); } catch (e) {} res(ok); };
    const t = setTimeout(() => end(false), 15000);
    v.muted = true; v.playsInline = true; v.preload = 'auto';
    v.onerror = () => end(false);
    v.onloadedmetadata = () => { if (!v.videoWidth) return end(false); const p = v.play(); if (p && p.catch) p.catch(() => end(false)); };
    v.ontimeupdate = () => {
      if (v.currentTime < 0.6) return;
      const vid = v.webkitVideoDecodedByteCount, aud = v.webkitAudioDecodedByteCount;
      end((vid === undefined || vid > 0) && (aud !== undefined ? aud > 0 : v.mozHasAudio !== false));
    };
    v.src = url;
  });
}
async function pool(items, n, fn) {
  const out = new Array(items.length);
  let next = 0;
  await Promise.all(Array.from({ length: Math.min(n, items.length) }, async () => {
    while (next < items.length) { const i = next++; out[i] = await fn(items[i]).catch(() => false); }
  }));
  return out;
}

/* ------------------------------------------------------------ Anime (Kitsu's Stremio catalog) */
const kitsuCache = {};
function kitsu(path) {
  return kitsuCache[path] || (kitsuCache[path] = fetch(`https://anime-kitsu.strem.fun/catalog/anime/${path}.json`).then(r => r.json()).then(v => arr(v && v.metas).map(m => {
    if (m.type !== 'series' || !/^tt/.test(m.imdb_id || '')) return null;
    const y = /\d{4}/.exec(m.releaseInfo || '');
    // The English name ("My Hero Academia", not "Boku no Hero Academia").
    return { imdb: m.imdb_id, name: (m.aliases && m.aliases[0]) || m.name, year: y ? y[0] : null, poster: m.poster || null, rating: parseFloat(m.imdbRating) || 0 };
  }).filter(x => x && x.name)).catch(() => { delete kitsuCache[path]; return []; }));
}
// Kitsu lists each season on its own; IMDb has one show: the seasons fold into it (first season's name and poster).
async function animeRow(paths) {
  const first = new Map();
  for (const x of (await Promise.all(paths.map(kitsu))).flat()) { const o = first.get(x.imdb); if (!o || (x.year || '9999') < (o.year || '9999')) first.set(x.imdb, x); }
  return cineRow(true, [...first.values()], false);
}

/* ------------------------------------------------------------ companion (Continue Watching shared with the app) */
const secs = t => (t > 1e12 ? Math.floor(t / 1000) : t || 0); // early web entries were saved in ms
const historyApi = body => fetch('/api/history', { method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ device_id: deviceCode(), ...body }) }).then(r => r.json());
// Only when paired; never holds Home up more than 4 s.
function companion() {
  if (!LS.get('paired', null)) return Promise.resolve([]);
  const list = historyApi({ action: 'companion-list', limit: 100 }).then(j => arr(j && j.entries).map(e => {
    const kind = e.type === 'movie' ? 'Movie' : e.type === 'series' || e.type === 'episode' ? 'Series' : null, key = e.item_id;
    if (!kind || !key) return null;
    return { key, kind, title: e.name || '', subtitle: e.series_name || '', image: e.logo || null, stream_id: key.split(':')[1] || '',
      extension: null, series_id: e.series_id || null, position_ms: (+e.position || 0) * 1000, duration_ms: (+e.duration || 0) * 1000,
      updated_at: Math.floor(Date.parse(e.last_watched) / 1000) || 0 };
  }).filter(Boolean)).catch(() => []);
  return Promise.race([list, new Promise(r => setTimeout(() => r([]), 4000))]);
}
// The app's mirror (AppModel.recordHistory): one entry, at most every 30 s; built-in-source titles stay on this device.
let lastMirror = 0;
function mirror(w) {
  if (!LS.get('paired', null) || /^ext:/.test(String(w.stream_id)) || Date.now() - lastMirror < 30000) return;
  lastMirror = Date.now();
  const t = Math.floor(Date.now() / 1000);
  historyApi({ action: 'record', playlist_id: creds.cloud || creds.id, entries: [{
    id: w.key, type: w.kind === 'Movie' ? 'movie' : 'series', name: w.title, subtitle: w.subtitle, logo: w.image, streamId: w.stream_id,
    ext: w.extension, seriesId: w.series_id, position: Math.floor(w.position_ms / 1000), duration: Math.floor(w.duration_ms / 1000),
    updatedAt: t, seriesName: w.subtitle, lastWatched: t * 1000 }] }).catch(() => {});
}

/* ------------------------------------------------------------ the routes (lan.rs api()) */
const R = {
  info: () => ({ name: 'ZIPTV Web', recording: false }),
  recordings: () => [],
  record: () => ({ error: 'Recording isn\'t available on the web' }),
  async home() {
    const [L, M, S, other] = await Promise.all([load('live'), load('movie'), load('series'), companion()]);
    // Paired with the app: one Continue Watching for both; the same title keeps whichever was watched last.
    const ext = new Map(M.items.map(m => [m.id, m.ext]));
    const all = [...progress(), ...other.map(p => (p.kind === 'Movie' && ext.get(p.stream_id) ? { ...p, extension: ext.get(p.stream_id) } : p))];
    const newest = new Map();
    for (const p of all) { const t = secs(p.updated_at); if (!newest.has(p.key) || secs(newest.get(p.key).updated_at) < t) newest.set(p.key, { ...p, updated_at: t }); }
    const gone = removed(), shows = new Set(); // one card per show: its newest episode
    return {
      continue: [...newest.values()].filter(p => p.kind !== 'Live').sort((a, b) => b.updated_at - a.updated_at)
        .filter(p => !p.series_id || (!shows.has(p.series_id) && shows.add(p.series_id))).filter(p => !done(p) && p.updated_at > (gone[cardId(p)] || -1)),
      favorites: byIds(L.items, favs('live')), recent: byIds(L.items, recent()),
      movies: recentlyAdded(M.items, 30), series: recentlyAdded(S.items, 30),
      favMovies: byIds(M.items, favs('movie')), favSeries: byIds(S.items, favs('series')),
      topMovies: top(M.items), topSeries: top(S.items), lists: await listsJson(),
    };
  },
  async row(q) {
    const series = q.get('kind') === 'series', paths = (q.get('paths') || '').split('|').filter(Boolean);
    const items = (await cineCatalog(series ? 'series' : 'movie', paths))
      .filter(c => q.get('recent') !== '1' || (parseInt(c.year) || 0) >= YEAR - 1);
    return cineRow(series, items, false);
  },
  lists(q) {
    const l = lists(), name = (q.get('name') || '').replace(/[\t\n\r]/g, ' ').trim(), id = q.get('id') || '', op = q.get('op') || '';
    if (op === 'toggle' && name) {
      const hit = l.find(([n]) => n.toLowerCase() === name.toLowerCase());
      if (!hit) l.push([name, [id]]); else { const i = hit[1].indexOf(id); i >= 0 ? hit[1].splice(i, 1) : hit[1].push(id); }
    } else if (op === 'delete') l.splice(0, l.length, ...l.filter(([n]) => n !== name));
    else if (op === 'move') {
      const ids = (l.find(([n]) => n === name) || [, []])[1], from = +q.get('from') || 0, to = q.get('by') === '-1' ? from - 1 : from + 1;
      if (from >= 0 && to >= 0 && from < ids.length && to < ids.length) [ids[from], ids[to]] = [ids[to], ids[from]];
    }
    if (op) LS.set('lists', l.filter(([, ids]) => ids.length));
    return listsJson();
  },
  fav: q => ({ on: favs(q.get('kind')).includes(q.get('id')) }),
  favorite(q) {
    const k = q.get('kind'), id = q.get('id'), f = favs(k), i = f.indexOf(id);
    i >= 0 ? f.splice(i, 1) : f.unshift(id);
    LS.set('fav.' + k, f);
    return { on: i < 0 };
  },
  watched(q) { LS.set('recent', [q.get('id'), ...recent().filter(x => x !== q.get('id'))].slice(0, 30)); return { ok: true }; },
  progress: q => progress().find(p => p.key === q.get('key')) || null,
  'save-progress'(q, w) {
    if (w && w.key) {
      const rest = progress().filter(p => p.key !== w.key);
      // A finished movie is forgotten; a finished episode stays (Watched in its season), off Continue watching.
      LS.set('progress', (done(w) && w.kind === 'Movie' ? rest : [{ ...w, updated_at: Math.floor(Date.now() / 1000) }, ...rest]).slice(0, 300));
      mirror(w);
    }
    return { ok: true };
  },
  async similar(q) {
    const m = await lookup(false, q.get('title') || '', q.get('year') || '').catch(() => null);
    return matchMovies((m && m.related) || [], q.get('id'));
  },
  async person(q) { return matchMovies(await personMovies(parseInt(q.get('id'), 10) || 0).catch(() => []), ''); },
  meta: q => lookup(q.get('kind') === 'series', q.get('title') || '', q.get('year') || '').catch(() => null),
  async categories() {
    const { cats } = await load('live');
    return [{ id: '__fav', name: 'Favorites', count: favs('live').length, icon: 'star' },
      { id: '__recent', name: 'Recently watched', count: recent().length, icon: 'history' }, ...cats];
  },
  async channels(q) {
    const { items } = await load('live'), c = q.get('cat') || '', s = (q.get('q') || '').toLowerCase(), f = new Set(favs('live'));
    let list = c === '__fav' ? byIds(items, favs('live')) : c === '__recent' ? byIds(items, recent()) : c ? items.filter(x => x.cat === c) : items;
    if (s) list = list.filter(x => x.name.toLowerCase().includes(s));
    const off = +q.get('offset') || 0, lim = Math.min(+q.get('limit') || 60, 200);
    return { total: list.length, items: list.slice(off, off + lim).map(x => ({ ...x, fav: f.has(x.id) })) };
  },
  async nows(q) {
    // ponytail: one short-guide request per channel shown (through /api/proxy when the provider blocks browsers).
    // A whole-guide (XMLTV) cache if that's ever too many requests.
    const now = Date.now() / 1000, ids = (q.get('ids') || '').split(',').filter(Boolean).slice(0, 200), o = {};
    await Promise.all(ids.map(id => epg(id).then(l => { const e = l.find(x => x.start <= now && x.end > now); if (e) o[id] = e.title; })));
    return o;
  },
  async epg(q) { const now = Date.now() / 1000; return (await epg(q.get('id'))).filter(e => e.end > now).slice(0, 12); },
  async movies(q) { return page(q, false); },
  async series(q) { return page(q, true); },
  async episodes(q) {
    const id = q.get('id') || '', prog = new Map(progress().map(p => [p.key, p]));
    const withProgress = e => { const p = prog.get('episode:' + e.id); return { ...e, progress: p ? { pos: p.position_ms, dur: p.duration_ms } : null }; };
    if (id.startsWith('ext:')) {
      const imdb = id.slice(4), today = new Date().toISOString().slice(0, 10);
      const v = await cineGet(`meta/series/${imdb}.json`);
      return arr(v && v.meta && v.meta.videos).map(e => {
        const season = +e.season || 0, number = +e.episode || +e.number || 0;
        if (!season || !number || (e.released && String(e.released).slice(0, 10) > today)) return null;
        return { id: `ext:${imdb}:${season}:${number}`, season, number, title: e.name || e.title || '', plot: e.overview || e.description || '',
          image: e.thumbnail || null, ext: null, duration: 0 };
      }).filter(Boolean).sort((a, b) => a.season - b.season || a.number - b.number).map(withProgress);
    }
    const j = await xt(creds, 'action=get_series_info&series_id=' + enc(id));
    const eps = Array.isArray(j && j.episodes) ? j.episodes.flat() : Object.entries((j && j.episodes) || {}).flatMap(([s, l]) => arr(l).map(e => ({ season: s, ...e })));
    const secs = d => { const m = /^(\d+):(\d+):(\d+)$/.exec(d || ''); return m ? m[1] * 3600 + m[2] * 60 + +m[3] : 0; };
    return uniq(eps.map(e => ({
      id: String(e.id), season: +e.season || 0, number: +e.episode_num || 0, title: String(e.title || ''),
      plot: (e.info && e.info.plot) || '', image: (e.info && e.info.movie_image) || null, ext: str(e.container_extension),
      duration: (e.info && (+e.info.duration_secs || secs(e.info.duration))) || 0,
    }))).sort((a, b) => a.season - b.season || a.number - b.number).map(withProgress);
  },
  sources,
  async search(q) {
    const s = fold(q.get('q') || '');
    if (s.length < 2) return { channels: [], movies: [], series: [] };
    const [L, M, S] = await Promise.all([load('live'), load('movie'), load('series')]);
    const ranked = items => {
      const a = [], b = [];
      for (const x of items) { const n = fold(x.name); if (n.startsWith(s)) a.push(x); else if (n.includes(s)) b.push(x); }
      return a.concat(b).slice(0, 40).map(out);
    };
    return { channels: ranked(L.items), movies: ranked(M.items), series: ranked(S.items) };
  },
  // Anime (Extras.kt): Kitsu's catalog (its shows carry IMDb ids, so they play like any extra series) + the playlist's own.
  async anime(q) { return animeRow((q.get('paths') || '').split('|').filter(Boolean)); },
  async 'anime-own'() {
    const { items, cats } = await load('series'), mine = new Set((cats || []).filter(c => /\banime\b/i.test(c.name)).map(c => c.id));
    return items.filter(x => mine.has(x.cat)).map(out);
  },
  async 'search-extra'(q) {
    const path = ['top/search=' + enc((q.get('q') || '').trim())];
    const pick = async series => (await cineRow(series, await cineCatalog(series ? 'series' : 'movie', path), true)).slice(0, 20);
    const anime = (await animeRow(['kitsu-anime-list/search=' + enc((q.get('q') || '').trim())]).catch(() => [])).slice(0, 20);
    return { movies: await pick(false), series: await pick(true), anime };
  },
};
async function page(q, series) {
  const off = +q.get('offset') || 0, lim = +q.get('limit') || 48; // the filters ask for the whole list
  const all = q.get('sort') === 'added' ? recentlyAdded((await load(series ? 'series' : 'movie')).items, 200) : await grid(series);
  return { total: all.length, items: all.slice(off, off + lim) };
}
async function matchMovies(titles, exclude) {
  const match = await matcher('movie'), { items } = await load('movie');
  return byIds(items, titles.map(t => match(t.title, t.year)).filter(id => id && id !== exclude));
}

/* ------------------------------------------------------------ what app.js calls (window.PLAY) */
// An http provider on this https page: browsers (Safari always) refuse its video, so it streams through /api/proxy
// (HLS playlists are rewritten there so every segment follows). https providers still stream straight here.
const mixed = u => location.protocol === 'https:' && /^http:/i.test(u);
const path = (kind, id, ext) => {
  const u = creds.type === 'm3u' ? urls.get(String(id)) || '' : `${creds.host}/${kind}/${enc(creds.user)}/${enc(creds.pass)}/${id}.${ext}`;
  return mixed(u) ? '/api/proxy?url=' + enc(u) : u;
};
window.PLAY = {
  base: '/play/', // where hls.js, mpegts.js and mkv.js are
  log: dlog,
  api(p, body) {
    const i = p.indexOf('?'), route = i < 0 ? p : p.slice(0, i), q = new URLSearchParams(i < 0 ? '' : p.slice(i + 1));
    const f = R[route];
    if (!f) return Promise.reject(new Error('unknown route ' + route));
    return Promise.resolve().then(() => f(q, body)).catch(e => { console.warn('play api', route, e); throw e; });
  },
  live: (id, ext) => path('live', id, ext),
  // Why a channel didn't start, tested rather than guessed: an opaque (no-cors) request only fails when the browser
  // blocks the http address itself; a readable (cors) one also fails when the provider doesn't allow web players.
  liveError: async id => {
    const u = path('live', id, 'ts'), ask = async mode => {
      const c = new AbortController(), t = setTimeout(() => c.abort(), 8000);
      try { await fetch(u, { mode, signal: c.signal }); return true; } catch (e) { return false; } finally { c.abort(); clearTimeout(t); }
    };
    if (mixed(creds.host || creds.url)) return (await ask('cors')) ? 'This channel didn\'t start: it may be offline. Try another channel' : 'Your provider didn\'t answer for this channel';
    if (!(await ask('no-cors'))) return 'Live TV can\'t reach your provider from this browser';
    if (!(await ask('cors'))) return 'Your provider doesn\'t allow web players to read its live streams (no CORS), so live TV only plays in the app';
    return 'This channel didn\'t start: it may be offline. Try another channel';
  },
  // Only the card goes: the position stays.
  removeContinue: p => LS.set('cwRemoved', Object.fromEntries([...Object.entries({ ...removed(), [cardId(p)]: Math.floor(Date.now() / 1000) })].sort((a, b) => b[1] - a[1]).slice(0, 300))),
  vod: (kind, id, ext) => path(kind === 'movie' ? 'movie' : 'series', id, ext || 'mp4'),
  // Watch Together rooms (watch.js). Both sides must be on the same provider: its address, hashed like the app's sub_hash.
  watch: {
    can: id => creds.type !== 'm3u' || /^ext:/.test(id), // an M3U's ids are only this browser's
    async call(action, body) {
      const server = String(creds.url || creds.server || creds.host || '').trim().toLowerCase().replace(/^https?:\/\//, '').replace(/\/+$/, '');
      const sum = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(server));
      return watchPost({ action, ...body, sub_hash: [...new Uint8Array(sum)].map(b => b.toString(16).padStart(2, '0')).join('') });
    },
    end: code => watchPost({ action: 'end', code }),
  },
};
// keepalive: "end" still goes out while the tab closes.
const watchPost = body => fetch('/api/watch', { method: 'POST', keepalive: true, headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ device_id: deviceCode(), ...body }) }).then(r => r.json());

/* ------------------------------------------------------------ sign in / out, playlists */
// Accepts "http://host:port" + user + pass, or a whole M3U / player_api link with username= and password=.
function parseLogin(host, user, pass) {
  host = String(host || '').trim();
  if (!/^https?:\/\//i.test(host)) host = 'http://' + host;
  try {
    const u = new URL(host);
    user = String(user || '').trim() || u.searchParams.get('username') || '';
    pass = pass || u.searchParams.get('password') || '';
    if (!user) return u.pathname.length > 1 || u.search ? { type: 'm3u', url: u.href } : null; // no username: an M3U link
    // server: as written. The app hashes it with its port, and u.origin drops a ":80".
    return { host: u.origin, user, pass, server: host.replace(/^(https?:\/\/[^/?#]+).*$/i, '$1') };
  } catch (e) { return null; }
}
/* Device activation, like the app's Welcome screen (core/src/cloud.rs): a 6-character code the provider adds a
   playlist to in the admin panel; it shows up here by itself. Same /api/device endpoint the apps use. */
const CODE_CHARS = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'; // no look-alike characters
function deviceCode() {
  let c = LS.get('device', '');
  if (!/^[A-Z0-9]{4,12}$/.test(c)) {
    c = Array.from(crypto.getRandomValues(new Uint8Array(6)), b => CODE_CHARS[b % CODE_CHARS.length]).join('');
    LS.set('device', c);
  }
  return c;
}
const cloud = body => fetch('/api/device', { method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ device_id: deviceCode(), platform: 'web', app_version: 'web', ...body }) }).then(r => r.json());
let device = null; // the last check-in: { expired, expires_at, notice, playlists }

/* The device code's playlists (admin panel, or added here) merged into this browser's list:
   new ones added, changed ones updated, ones the panel removed (or an expired code) dropped. Local-only ones stay. */
function merge(d) {
  if (!d || d.error) return false;
  device = d;
  if (d.companion !== undefined) LS.set('paired', d.companion || null);
  const remote = (d.expired ? [] : d.playlists || []).filter(x => x.server_url || x.type === 'tmdb');
  const next = saved.filter(p => !p.cloud || remote.some(r => r.id === p.cloud));
  for (const r of remote) {
    const c = r.type === 'tmdb' ? { host: '', user: '', pass: '', tmdb: true } : parseLogin(r.server_url, r.username, r.password || '');
    if (!c) continue;
    const name = r.playlistName || r.name || label(c);
    const hit = next.find(p => p.cloud === r.id) || next.find(p => !p.cloud && same(p, c));
    if (hit) Object.assign(hit, c, { name, cloud: r.id }); else next.push({ id: 'c' + r.id, name, ...c, cloud: r.id });
  }
  const before = JSON.stringify(saved);
  saved = next;
  LS.set('playlists', saved);
  return before !== JSON.stringify(saved);
}
const label = c => (c.tmdb ? 'TMDB + scrapers' : c.url ? new URL(c.url).hostname : c.host.replace(/^https?:\/\//, ''));
const same = (a, b) => (b.url ? a.url === b.url : a.host === b.host && a.user === b.user);
function setActive(p) {
  // Another playlist: its categories are different, so the Live tab starts from the list again.
  if ((p ? p.id : '') !== LS.get('active', '')) try { localStorage.removeItem('tv_cat'); } catch (e) {}
  LS.set('active', p ? p.id : '');
}

function loginScreen(msg) {
  const box = document.createElement('div');
  box.id = 'login';
  box.innerHTML = `<div class="card">
    <div class="brand">ZIPTV <b>PRO</b></div>
    <div class="act-code">
      <div class="notice"></div>
      <div class="lbl">DEVICE ACTIVATION</div>
      <div class="code">${deviceCode()}</div>
      <p class="muted">Give this code to your provider. Your playlist appears here once it's added.</p>
      <button class="alt" type="button" data-to="manual">Enter playlist details instead</button>
    </div>
    <form class="hidden">
      <input class="field" name="host" placeholder="Server URL or M3U link" autocomplete="url" autocapitalize="off" spellcheck="false" required>
      <input class="field" name="user" placeholder="Username" autocomplete="username" autocapitalize="off" spellcheck="false">
      <input class="field" name="pass" placeholder="Password" type="password" autocomplete="current-password">
      <div class="err" aria-live="polite">${msg || ''}</div>
      <button class="go" type="submit">Sign in</button>
      <button class="alt" type="button" data-to="code">Back to device activation</button>
    </form>
  </div>`;
  document.body.appendChild(box);
  const form = box.querySelector('form'), act = box.querySelector('.act-code');
  const show = manual => { form.classList.toggle('hidden', !manual); act.classList.toggle('hidden', manual); if (manual) form.host.focus(); };
  box.querySelectorAll('[data-to]').forEach(b => { b.onclick = () => show(b.dataset.to === 'manual'); });
  if (msg) show(true);
  const enter = () => { clearInterval(poll); location.reload(); };
  // Checks in now and every 10 s until the provider adds a playlist to this code.
  const check = () => cloud({}).then(d => {
    merge(d);
    box.querySelector('.notice').textContent = d && d.expired ? ['Your subscription has expired', d.notice].filter(Boolean).join('\n') : '';
    if (saved.length && document.body.contains(box)) { setActive(saved[0]); enter(); }
  }).catch(() => {});
  const poll = setInterval(check, 10000);
  check();
  form.onsubmit = e => {
    e.preventDefault();
    addPlaylist(form.host.value, form.user.value, form.pass.value, t => { form.querySelector('.err').textContent = t; }).then(ok => { if (ok) enter(); });
  };
}
/* Sign in to a provider, save it (here and on the device code, so the admin panel sees it) and make it the one playing.
   Resolves true when it's saved; says what went wrong through note(). */
function addPlaylist(host, user, pass, note) {
  const c = parseLogin(host, user, pass);
  if (!c) { note('Enter the server URL, username and password, or an M3U link'); return Promise.resolve(false); }
  note('Signing in…');
  const check = c.url ? getM3u(c.url).then(() => true) : xt(c, '').then(j => !!(j && j.user_info && String(j.user_info.auth) === '1'));
  return check.then(ok => {
    if (!ok) throw new Error('auth');
    const name = label(c), p = saved.find(x => same(x, c)) || { id: 'p' + Date.now(), name };
    Object.assign(p, c);
    if (!saved.includes(p)) saved.push(p);
    LS.set('playlists', saved); setActive(p);
    if (c.url) return true; // the device code only keeps Xtream logins
    return cloud({ action: 'add_playlist', name, server_url: c.host, username: c.user, password: c.pass })
      .then(r => { if (r && r.id) { p.cloud = r.id; LS.set('playlists', saved); } }, () => {}).then(() => true);
  }).catch(e => {
    note(c.url ? 'Couldn\'t load that M3U link' : /^HTTP/.test(e.message) || e.message === 'auth' ? 'Couldn\'t sign in: check the server URL, username and password'
      : 'Couldn\'t reach the provider from this browser (it may block web browsers)');
    return false;
  });
}

/* What the Settings page uses (app.js). Switching reloads: every list in this file belongs to one provider. */
window.ACCOUNT = {
  list: () => saved.map(p => ({ id: p.id, name: p.name, host: p.url ? 'M3U · ' + label(p) : p.tmdb ? 'No provider' : p.host, active: !!creds && p.id === creds.id })),
  code: deviceCode,
  device: () => device,
  // The provider's own account: expiry date (unix s) and connections.
  info: id => { const p = saved.find(x => x.id === id); return p && !p.url && !p.tmdb ? xt(p, '').then(j => (j && j.user_info) || null, () => null) : Promise.resolve(null); },
  use(id) { const p = saved.find(x => x.id === id); if (p) { setActive(p); location.reload(); } },
  add: addPlaylist,
  remove(id) {
    const p = saved.find(x => x.id === id);
    if (!p) return Promise.resolve();
    saved = saved.filter(x => x !== p);
    LS.set('playlists', saved);
    const done = () => { if (creds && creds.id === id) { setActive(saved[0]); location.reload(); } };
    return (p.cloud ? cloud({ action: 'remove_playlist', playlist_id: p.cloud }).catch(() => {}) : Promise.resolve()).then(done);
  },
  // Sign out = this browser forgets everything, device code included: the next sign-in starts fresh, and the
  // admin panel's playlists stay on the old code instead of signing straight back in.
  signOut() { Object.keys(localStorage).filter(k => k.startsWith('zp.')).forEach(k => localStorage.removeItem(k)); location.replace(location.pathname); },
  refresh: () => location.reload(),
  // Companion device: pair this browser with the app's code (Settings > Companion in the app shows it).
  paired: () => LS.get('paired', null),
  pair: code => cloud({ action: 'pair', companion_code: String(code || '').trim().toUpperCase() })
    .then(r => { if (r && r.companion) LS.set('paired', r.companion); return r || { error: "Couldn't reach ZIPTV" }; }, () => ({ error: "Couldn't reach ZIPTV" })),
  unpair: () => cloud({ action: 'unpair' }).then(() => LS.set('paired', null), () => {}),
};

/* A playlist the admin panel changes follows it here: switched to, edited, or removed (back to the code screen). */
function recheck() {
  cloud({}).then(d => {
    if (!merge(d)) return;
    const now = saved.find(p => p.id === creds.id);
    if (!now) { setActive(saved[0]); location.reload(); }
    else if (now.host !== creds.host || now.user !== creds.user || now.pass !== creds.pass || now.url !== creds.url) location.reload();
  }).catch(() => {});
}
function start() {
  for (const src of ['/play/app.js', '/play/watch.js']) {
    const s = document.createElement('script');
    s.src = src; s.async = false; // in this order
    document.body.appendChild(s);
  }
}
if (creds) { start(); recheck(); } else loginScreen();
