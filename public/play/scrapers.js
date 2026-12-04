/* The app's built-in sources, run in the viewer's browser (ported from native/app/shared/kotlin/com/ziptv/sources:
   Wing) plus Vidlink and Vidnest from yoruix/nuvio-providers. English only: the Indian sites (HdHub, 4KHDHub,
   Hindmoviez, HDhub4u, Movies4u, VegaMovies) were removed at the owner's request (git history has them). Each site is asked
   by the browser first; one that blocks browsers is read through /api/page (text pages only).
   Only plain https links that need no special headers are kept; backend.js then test-plays them. */
import { tm, search, details } from './tmdb.js';
import { cleanTitle } from './titles.js';

const enc = encodeURIComponent;
const UA = 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15';
const HTML = { 'User-Agent': UA, Accept: 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8', 'Accept-Language': 'en-US,en;q=0.9' };

/* ------------------------------------------------------------ http */
// The browser asks each site itself first. A site that blocks browsers (CORS) is fetched once through /api/page
// instead, with the headers the app sends (UA, Referer, Cookie), and remembered for the rest of the visit.
// /api/page returns text pages only; video never goes through it (owner's rule).
const viaPage = new Set();
async function get(ctx, url, headers, max = 3e6) {
  const host = hostOf(url);
  if (!viaPage.has(host)) {
    try {
      const r = await fetch(url, { redirect: 'follow', signal: AbortSignal.timeout(9000) });
      if (!r.ok) { r.body && r.body.cancel(); if (r.status !== 401 && r.status !== 403) return null; throw 0; } // refused a browser: ask via the server
      const t = await r.text();
      return { text: t.slice(0, max), url: r.url };
    } catch (e) { viaPage.add(host); } // blocked (or down): try the server once
  }
  try {
    const r = await fetch(`/api/page?url=${enc(url)}&h=${enc(JSON.stringify(headers || {}))}`, { signal: AbortSignal.timeout(12000) });
    if (!r.ok) return null;
    const t = await r.text();
    return { text: t.slice(0, max), url: r.headers.get('X-Final-Url') || url };
  } catch (e) { return null; }
}
const getJson = async (ctx, url, headers) => { const r = await get(ctx, url, { ...HTML, Accept: 'application/json', ...headers }); try { return r && JSON.parse(r.text); } catch (e) { return null; } };
const hostOf = u => { try { return new URL(u).host; } catch (e) { return ''; } };

/* ------------------------------------------------------------ text helpers */
const norm = s => s.toLowerCase().replace(/&#?\w+;/g, ' ').replace(/&/g, ' and ').replace(/[^a-z0-9]+/g, ' ').trim();
function qualityNum(t) {
  if (/2160p|\b4k\b|\buhd\b/i.test(t)) return 2160;
  return Math.max(0, ...[...t.matchAll(/(\d{3,4})p/gi)].map(m => +m[1]).filter(n => n >= 240 && n <= 4320));
}

/* Vidnest answers AES-GCM encrypted (key = the base64 passphrase, 12-byte IV in front, as WebCrypto expects);
   if that guess is wrong, the provider's own decrypt service is asked. */
const VIDNEST_KEY = 'A7kP9mQeXU2BWcD4fRZV+Sg8yN0/M5tLbC1HJQwYe6o=';
async function vidnestDecrypt(data) {
  const bytes = s => Uint8Array.from(atob(s), c => c.charCodeAt(0));
  try {
    const raw = bytes(data), key = await crypto.subtle.importKey('raw', bytes(VIDNEST_KEY), 'AES-GCM', false, ['decrypt']);
    return JSON.parse(new TextDecoder().decode(await crypto.subtle.decrypt({ name: 'AES-GCM', iv: raw.slice(0, 12) }, key, raw.slice(12))));
  } catch (e) {}
  try {
    const r = await fetch('https://aesdec.nuvioapp.space/decrypt', { method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ encryptedData: data, passphrase: VIDNEST_KEY }), signal: AbortSignal.timeout(8000) });
    const j = await r.json();
    return j && j.decrypted ? JSON.parse(j.decrypted) : null;
  } catch (e) { return null; }
}

/* ------------------------------------------------------------ the sites */
const SITES = {
  // Streaming sites from yoruix/nuvio-providers (English). They return HLS/MP4 links; backend.js keeps the ones
  // this browser can open (their CDNs may want their own Referer, which a browser can't send).
  async vidlink(ctx, r) {
    if (!r.tmdb) return [];
    const e = await getJson(ctx, `https://enc-dec.app/api/enc-vidlink?text=${r.tmdb}`);
    if (!e || !e.result) return [];
    const d = await getJson(ctx, `https://vidlink.pro/api/b/${r.movie ? 'movie/' + e.result : `tv/${e.result}/${r.season}/${r.episode}`}`,
      { Referer: 'https://vidlink.pro/', Origin: 'https://vidlink.pro' });
    const st = (d && d.stream) || {}, out = [];
    if (st.playlist) out.push({ url: st.playlist, height: 0, hls: true });
    for (const [k, v] of Object.entries(st.qualities || {})) if (v && v.url) out.push({ url: v.url, height: qualityNum(k + 'p') || parseInt(k, 10) || 0, hls: !/\.mp4(\?|$)/i.test(v.url) });
    return out.map(l => ({ ...l, title: 'English Vidlink', label: [l.height ? l.height + 'p' : 'Auto', 'Vidlink', 'English'].join(' · ') }));
  },
  async vidnest(ctx, r) {
    if (!r.tmdb) return [];
    const H = { Referer: 'https://vidnest.fun/', Origin: 'https://vidnest.fun' }, out = [];
    await Promise.all(['hollymoviehd', 'primesrc', 'ophim', 'flixhq', 'vidlink', 'rogflix'].map(async srv => {
      let d = await getJson(ctx, `https://first.vidnest.fun/${srv}/${r.movie ? 'movie' : 'tv'}/${r.tmdb}${r.movie ? '' : `/${r.season}/${r.episode}`}${srv === 'flixhq' ? '?server=upcloud' : ''}`, H);
      if (d && d.encrypted && d.data) d = await vidnestDecrypt(d.data);
      if (!d) return;
      const list = d.sources || d.streams || (typeof d.url === 'string' ? [{ url: d.url }] : typeof d.data === 'string' ? [{ url: d.data }] : []);
      for (const x of Array.isArray(list) ? list : []) {
        let u = x && (x.file || x.url || x.src || x.link);
        if (!u || !/^https:/i.test(u)) continue;
        // Their own proxy for CDNs that check Origin/Referer (vidnest's server, not Cloudflare), as the provider does.
        const lethe = /lethe399key\.com/.test(u) && /\/stream2\//.test(u);
        if (/flashstream\.cc|streamsvr\/|\/pl\/|rogflix/.test(u) || lethe) {
          const o = lethe ? 'https://lethe399key.com' : 'https://flashstream.cc';
          u = `https://vidnest.animanga.fun/proxy?url=${enc(u)}&headers=${enc(JSON.stringify({ origin: o, referer: o + '/' }))}`;
        }
        const n = qualityNum(`${x.quality || x.label || ''} ${u}`);
        out.push({ url: u, height: n, hls: !/\.mp4(\?|$)/i.test(u), title: `${x.language || 'English'} Vidnest`,
          label: [n ? n + 'p' : 'Auto', 'Vidnest', srv, x.language || ''].filter(Boolean).join(' · ') });
      }
    }));
    return out;
  },
  async wing(ctx, r) {
    if (!r.tmdb) return [];
    const d = await getJson(ctx, `https://downloads2.wing.st/${r.movie ? 'movie/' + r.tmdb : `tv/${r.tmdb}/${r.season}/${r.episode}`}`);
    const q = v => parseInt(String(v || ''), 10) || 0;
    return ((d && d.links) || []).filter(l => l && /^https:\/\//i.test(l.url || '') && !/^https?:\/\/(a|p)\.111477\.xyz\//i.test(l.url))
      .sort((a, b) => q(b.quality) - q(a.quality)).slice(0, 20)
      .map(l => ({ url: l.url, height: q(l.quality), title: `${l.name || ''} ${l.source || ''}`, label: [q(l.quality) ? q(l.quality) + 'p' : '', 'Wing', l.source, l.size].filter(Boolean).join(' · ') }));
  },
};

/* title/year (+ ext:tt id) -> TMDB id, canonical title/year, IMDb id. Without a TMDB token Cinemeta gives the
   IMDb id (search) and the TMDB id (its meta's moviedb_id). */
async function brief(ctx, q) {
  const tv = q.series === '1';
  const [clean, y] = cleanTitle(q.title), year = q.year || y || '';
  let id = 0, imdb = q.imdb || '';
  if (imdb) {
    const f = await tm(`/find/${imdb}?external_source=imdb_id`);
    const hit = f && (tv ? f.tv_results : f.movie_results);
    id = (hit && hit[0] && hit[0].id) || 0;
  }
  if (!id) id = await search(tv, q.title, year);
  const d = id && (await details(tv, id));
  if (d) {
    return { tmdb: String(id), title: (tv ? d.name : d.title) || clean, year: ((tv ? d.first_air_date : d.release_date) || year).slice(0, 4),
      imdb: (d.external_ids && d.external_ids.imdb_id) || d.imdb_id || imdb };
  }
  const kind = tv ? 'series' : 'movie';
  if (!imdb) {
    const c = await getJson(ctx, `https://v3-cinemeta.strem.io/catalog/${kind}/top/search=${enc(clean)}.json`);
    const m = ((c && c.metas) || []).find(x => norm(x.name || '') === norm(clean) && (!year || String(x.releaseInfo || '').startsWith(year)));
    imdb = (m && (m.imdb_id || m.id)) || '';
  }
  const meta = imdb && (await getJson(ctx, `https://v3-cinemeta.strem.io/meta/${kind}/${imdb}.json`));
  const mid = meta && meta.meta && meta.meta.moviedb_id;
  return { tmdb: mid ? String(mid) : '', title: clean, year, imdb };
}

const withTimeout = (p, ms) => Promise.race([p.catch(() => []), new Promise(r => setTimeout(() => r([]), ms))]);

/** Every site at once (like the app's Auto search); q = { title, year, series: '0'|'1', season, episode, imdb }. */
export async function findSources(q) {
  const ctx = {};
  q = { title: '', year: '', series: '0', season: '0', episode: '0', imdb: '', ...q };
  const b = await brief(ctx, q).catch(() => ({ title: cleanTitle(q.title)[0], year: q.year, imdb: q.imdb, tmdb: '' }));
  const r = { ...q, ...b, movie: q.series !== '1', season: +q.season || 0, episode: +q.episode || 0 };
  if (!r.title || (!r.movie && (!r.season || !r.episode))) return [];
  const found = await Promise.all(Object.values(SITES).map(site => withTimeout(site(ctx, r), 40000)));
  return found.flat().filter(l => l && /^https:\/\//i.test(l.url));
}
