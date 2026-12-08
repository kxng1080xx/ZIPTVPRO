/* ZIPTV Pro on the web (/play): the TV page (app.js, the v11 phone/PC server's /tv page) with its
   /api/tv routes answered here, in this browser, the way native/core/src/lan.rs answers them.
   - Your provider login and your favorites, history, progress and playlists stay in this browser (localStorage).
   - Nothing about movies, shows or channels passes through Cloudflare: the provider's lists, TMDB, Cinemeta and the
     source sites are all asked by this browser directly, and the <video> element loads the video itself.
     (Cloudflare only serves these files and /api/config, the TMDB token.) A site that blocks browsers (CORS) can't be used. */
import { cleanTitle, fold, matchKey, cleanChannelName } from './titles.js';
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

const cat = {};
function load(kind) {
  if (cat[kind]) return cat[kind];
  const p = kind === 'live'
    ? Promise.all([xt(creds, 'action=get_live_categories'), xt(creds, 'action=get_live_streams')]).then(([cats, list]) => {
      const items = uniq(arr(list).filter(s => s && s.stream_id != null).map(s => ({ id: String(s.stream_id), name: cleanChannelName(s.name), logo: str(s.stream_icon), alt: null, cat: String(s.category_id ?? '') })));
      const count = {};
      for (const c of items) count[c.cat] = (count[c.cat] || 0) + 1;
      return { items, cats: arr(cats).map(c => ({ id: String(c.category_id), name: String(c.category_name || ''), count: count[String(c.category_id)] || 0, pinned: false })) };
    })
    : kind === 'movie'
      ? xt(creds, 'action=get_vod_streams').then(list => ({ items: uniq(arr(list).filter(s => s && s.stream_id != null).map(s => ({
        id: String(s.stream_id), name: String(s.name || '').trim(), poster: str(s.stream_icon), year: str(s.year) || str(s.releaseDate),
        rating: parseFloat(s.rating) || 0, ext: str(s.container_extension), added: +s.added || 0,
      }))) }))
      : xt(creds, 'action=get_series').then(list => ({ items: uniq(arr(list).filter(s => s && s.series_id != null).map(s => ({
        id: String(s.series_id), name: String(s.name || '').trim(), poster: str(s.cover), year: str(s.year) || str(s.releaseDate),
        rating: parseFloat(s.rating) || 0, added: +s.last_modified || 0,
      }))) }));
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
const favs = kind => LS.get('fav.' + kind, []);
const recent = () => LS.get('recent', []);
const progress = () => LS.get('progress', []);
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
    if (mine) return onlyMissing ? null : { ...out(mine), name: c.name, ...(c.poster ? { poster: c.poster } : {}), ...(c.year ? { year: c.year } : {}) };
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

/* ------------------------------------------------------------ guide (short EPG, per channel) */
const b64 = s => {
  if (!s || s.length % 4 || !/^[A-Za-z0-9+/]+=*$/.test(s)) return s || '';
  try { return new TextDecoder().decode(Uint8Array.from(atob(s), c => c.charCodeAt(0))); } catch (e) { return s; }
};
const epgCache = {};
function epg(id) {
  const c = epgCache[id];
  if (c && Date.now() - c.at < 10 * 60000) return c.p;
  const p = xt(creds, 'action=get_short_epg&limit=12&stream_id=' + enc(id)).then(j => arr(j && j.epg_listings).map(e => ({
    title: b64(e.title), desc: b64(e.description), start: +e.start_timestamp || 0, end: +(e.stop_timestamp || e.end_timestamp) || 0,
  }))).catch(() => []);
  epgCache[id] = { at: Date.now(), p };
  return p;
}

/* ------------------------------------------------------------ built-in sources (scrapers.js, in this browser) */
async function sources(q) {
  const ext = /^ext:(tt\d+)/.exec(q.get('id') || '');
  const found = await findSources({ title: q.get('title') || '', year: q.get('year') || '', series: q.get('series') || '0',
    season: q.get('season') || '0', episode: q.get('episode') || '0', imdb: ext ? ext[1] : '' }).then(l => [l], () => [[]]);
  // Best first for a browser: H.264 before HEVC/HDR (unless this browser decodes it), plain audio before E-AC3/DTS,
  // then 1080p, 720p, 4K, the rest. Every link is a plain https URL the <video> element opens itself.
  const hevc = /hevc10/.test(q.get('caps') || ''), rank = h => (h === 1080 ? 0 : h === 720 ? 1 : h >= 2160 ? 2 : 3);
  // English first, like the app's default audio language: tagged English, then untagged, then other languages only.
  const other = /\b(hindi|tamil|telugu|malayalam|kannada|bengali|punjabi|marathi|urdu|korean|japanese|chinese|spanish|french|german|italian|russian|turkish)\b/;
  const lang = t => (/\b(english|eng)\b/.test(t) ? 0 : other.test(t) ? 200 : 100);
  const score = l => {
    const t = ((l.title || '') + ' ' + (l.label || '')).toLowerCase();
    return lang(t) + (!hevc && /hevc|x265|h\.?265|10.?bit|\bhdr|dolby.?vision|\bdv\b|\bav1\b/.test(t) ? 40 : 0) +
      (/e-?ac-?3|\bddp|dd\+|atmos|truehd|\bdts/.test(t) ? 20 : 0) + rank(l.height) * 4 + (/\.mkv\b|\bmkv\b/.test(l.url + ' ' + t) ? 1 : 0);
  };
  // A browser that can't switch soundtracks (Chrome, Firefox) would play a dual-audio file's first track, usually Hindi:
  // there, only English-only copies (and HLS, whose tracks hls.js switches) are offered.
  const canSwitch = 'audioTracks' in HTMLMediaElement.prototype;
  const hindiFirst = l => !l.hls && /\b(hindi|dual|multi)\b/i.test(`${l.title || ''} ${l.label || ''}`);
  const ranked = uniq(found.flat().filter(l => l && /^https:/i.test(l.url) && (canSwitch || !hindiFirst(l))), l => l.url)
    .map((l, i) => [score(l), i, l]).sort((a, b) => a[0] - b[0] || a[1] - b[1]).slice(0, 20).map(x => x[2]);
  // Only what this browser really plays: each link is opened here (host -> browser, never through the server).
  // HLS plays through hls.js, which needs the playlist readable here (CORS); Safari plays it natively.
  const hlsOk = u => (!window.MediaSource ? Promise.resolve(true) : fetch(u, { signal: AbortSignal.timeout(8000) }).then(r => r.ok && r.text()).then(t => !!t && t.includes('#EXTM3U'), () => false));
  const ok = await pool(ranked, 5, l => (l.hls ? hlsOk(l.url) : canPlay(l.url)));
  return ranked.filter((l, i) => ok[i]).slice(0, 15).map(l => ({ url: l.url, label: l.label, height: l.height || 0, hls: !!l.hls }));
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

/* ------------------------------------------------------------ the routes (lan.rs api()) */
const R = {
  info: () => ({ name: 'ZIPTV Web', recording: false }),
  recordings: () => [],
  record: () => ({ error: 'Recording isn\'t available on the web' }),
  async home() {
    const [L, M, S] = await Promise.all([load('live'), load('movie'), load('series')]);
    return {
      continue: progress().filter(p => p.kind !== 'Live'),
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
      const done = w.duration_ms > 0 && w.position_ms >= w.duration_ms * 0.95;
      LS.set('progress', (done ? rest : [{ ...w, updated_at: Date.now() }, ...rest]).slice(0, 60));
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
  async 'search-extra'(q) {
    const path = ['top/search=' + enc((q.get('q') || '').trim())];
    const pick = async series => (await cineRow(series, await cineCatalog(series ? 'series' : 'movie', path), true)).slice(0, 20);
    return { movies: await pick(false), series: await pick(true) };
  },
};
async function page(q, series) {
  const off = +q.get('offset') || 0, lim = Math.min(+q.get('limit') || 48, 200);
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
const mixed = () => location.protocol === 'https:' && /^http:/i.test(creds.host);
const path = (kind, id, ext) => {
  const u = `${creds.host}/${kind}/${enc(creds.user)}/${enc(creds.pass)}/${id}.${ext}`;
  return mixed() ? '/api/proxy?url=' + enc(u) : u;
};
window.PLAY = {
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
    if (mixed()) return (await ask('cors')) ? 'This channel didn\'t start: it may be offline. Try another channel' : 'Your provider didn\'t answer for this channel';
    if (!(await ask('no-cors'))) return 'Live TV can\'t reach your provider from this browser';
    if (!(await ask('cors'))) return 'Your provider doesn\'t allow web players to read its live streams (no CORS), so live TV only plays in the app';
    return 'This channel didn\'t start: it may be offline. Try another channel';
  },
  vod: (kind, id, ext) => path(kind === 'movie' ? 'movie' : 'series', id, ext || 'mp4'),
};

/* ------------------------------------------------------------ sign in / out, playlists */
// Accepts "http://host:port" + user + pass, or a whole M3U / player_api link with username= and password=.
function parseLogin(host, user, pass) {
  host = String(host || '').trim();
  if (!/^https?:\/\//i.test(host)) host = 'http://' + host;
  try {
    const u = new URL(host);
    user = String(user || '').trim() || u.searchParams.get('username') || '';
    pass = pass || u.searchParams.get('password') || '';
    return { host: u.origin, user, pass };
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
  const remote = (d.expired ? [] : d.playlists || []).filter(x => x.server_url && x.username);
  const next = saved.filter(p => !p.cloud || remote.some(r => r.id === p.cloud));
  for (const r of remote) {
    const c = parseLogin(r.server_url, r.username, r.password || '');
    if (!c) continue;
    const name = r.playlistName || r.name || c.host.replace(/^https?:\/\//, '');
    const hit = next.find(p => p.cloud === r.id) || next.find(p => !p.cloud && p.host === c.host && p.user === c.user);
    if (hit) Object.assign(hit, c, { name, cloud: r.id }); else next.push({ id: 'c' + r.id, name, ...c, cloud: r.id });
  }
  const before = JSON.stringify(saved);
  saved = next;
  LS.set('playlists', saved);
  return before !== JSON.stringify(saved);
}
function setActive(p) { LS.set('active', p ? p.id : ''); }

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
      <input class="field" name="host" placeholder="Server URL (http://example.com:8080)" autocomplete="url" autocapitalize="off" spellcheck="false" required>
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
  if (!c || !c.user) { note('Enter the server URL, username and password'); return Promise.resolve(false); }
  note('Signing in…');
  return xt(c, '').then(j => {
    if (!j || !j.user_info || String(j.user_info.auth) !== '1') throw new Error('auth');
    const name = c.host.replace(/^https?:\/\//, ''), p = saved.find(x => x.host === c.host && x.user === c.user) || { id: 'p' + Date.now(), name };
    Object.assign(p, c);
    if (!saved.includes(p)) saved.push(p);
    LS.set('playlists', saved); setActive(p);
    return cloud({ action: 'add_playlist', name, server_url: c.host, username: c.user, password: c.pass })
      .then(r => { if (r && r.id) { p.cloud = r.id; LS.set('playlists', saved); } }, () => {}).then(() => true);
  }).catch(e => {
    note(/^HTTP/.test(e.message) || e.message === 'auth' ? 'Couldn\'t sign in: check the server URL, username and password'
      : 'Couldn\'t reach the provider from this browser (it may block web browsers)');
    return false;
  });
}

/* What the Settings page uses (app.js). Switching reloads: every list in this file belongs to one provider. */
window.ACCOUNT = {
  list: () => saved.map(p => ({ id: p.id, name: p.name, host: p.host, active: !!creds && p.id === creds.id })),
  code: deviceCode,
  device: () => device,
  // The provider's own account: expiry date (unix s) and connections.
  info: id => { const p = saved.find(x => x.id === id); return p ? xt(p, '').then(j => (j && j.user_info) || null, () => null) : Promise.resolve(null); },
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
};

/* A playlist the admin panel changes follows it here: switched to, edited, or removed (back to the code screen). */
function recheck() {
  cloud({}).then(d => {
    if (!merge(d)) return;
    const now = saved.find(p => p.id === creds.id);
    if (!now) { setActive(saved[0]); location.reload(); }
    else if (now.host !== creds.host || now.user !== creds.user || now.pass !== creds.pass) location.reload();
  }).catch(() => {});
}
function start() {
  const s = document.createElement('script');
  s.src = '/play/app.js';
  document.body.appendChild(s);
}
if (creds) { start(); recheck(); } else loginScreen();
