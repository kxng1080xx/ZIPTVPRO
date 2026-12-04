/* /api/en for /play: MovieBox and Movy, the app's English sources (ports of MovieBoxScraper.kt / MovyScraper.kt).
   Their APIs need signed headers a browser can't send, so the API calls run here. Only the small JSON answers
   pass through; the result is a list of video URLs the browser then opens itself (video never comes through here).
   ?tmdb=<id>&type=movie|tv&title=&year=&s=&e=  ->  [{url, height, title, label, hls}] */
const J = { 'Content-Type': 'application/json', 'Access-Control-Allow-Origin': '*' };
const get = (url, headers, ms = 6000, init = {}) => fetch(url, { headers, signal: AbortSignal.timeout(ms), ...init }).catch(() => null);
const b64 = s => Uint8Array.from(atob(s.replace(/-/g, '+').replace(/_/g, '/').padEnd(Math.ceil(s.length / 4) * 4, '=')), c => c.charCodeAt(0));
const utf8 = s => new TextEncoder().encode(s);
const hex = buf => [...new Uint8Array(buf)].map(b => b.toString(16).padStart(2, '0')).join('');
const md5 = async bytes => new Uint8Array(await crypto.subtle.digest('MD5', bytes)); // Workers-only MD5
const qn = s => parseInt(String(s || '').replace(/\D/g, ''), 10) || 0;
const norm = s => String(s || '').toLowerCase().replace(/[^a-z0-9]+/g, '');

/* ---------------------------------------------------------------- MovieBox */
const HOSTS = ['https://api3.aoneroom.com', 'https://api6.aoneroom.com', 'https://api5.aoneroom.com', 'https://apig.inmoviebox.com', 'https://api.inmoviebox.com'];
const KEYS = ['NzZpUmwwN3MweFNOOWpxbUVXQXQ3OUVCSlp1bElRSXNWNjRGWnIyTw==', 'WHFuMm5uTzQxL0w5Mm8xaXVYaFNMSFRiWHZZNFo1Wlo2Mm04bVNMQQ=='].map(k => b64(atob(k)));
const APP_UA = 'com.community.mbox.in/50020130 (Linux; U; Android 14; en_IN; SM-S918B; Build/UD1A.230803.041; Cronet/145.0.7582.0)';
const H5 = 'https://movie-box.co', H5_UA = 'Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/154.0.0.0 Mobile Safari/537.36';
// Workers forbid random values at load time, so the device id is made on first use.
let CLIENT = null;
const client = () => CLIENT || (CLIENT = JSON.stringify({ package_name: 'com.community.mbox.in', version_name: '4.0.03.0920.03', version_code: 50020130, os: 'android', os_version: '14',
  device_id: [...crypto.getRandomValues(new Uint8Array(16))].map(b => b.toString(16).padStart(2, '0')).join(''), install_store: 'official', gaid: '1b2212c1-dadf-43c3-a0c8-bd6ce48ae22d', brand: 'samsung', model: 'SM-S918B', system_language: 'en',
  net: 'NETWORK_WIFI', region: 'IN', timezone: 'Asia/Calcutta', sp_code: '' }));
let trace = []; const T = (...a) => trace.push(a.join(' ')); // ?debug=1 shows each step
let token = null, goodHost = null; // per isolate, like the app's cache

export async function hmacMd5(key, msg) {
  const k = new Uint8Array(64); k.set(key.length > 64 ? await md5(key) : key);
  const pad = x => k.map(b => b ^ x), cat = (a, b) => { const o = new Uint8Array(a.length + b.length); o.set(a); o.set(b, a.length); return o; };
  return md5(cat(pad(0x5c), await md5(cat(pad(0x36), msg))));
}
async function signed(url, method, body, alt, mode) {
  const ts = Date.now(), ct = method === 'POST' ? 'application/json; charset=utf-8' : 'application/json';
  const m = /^https?:\/\/[^/?#]+([^?#]*)(?:\?([^#]*))?/i.exec(url), path = (m && m[1]) || '/';
  const dec = s => { try { return decodeURIComponent(s); } catch (e) { return s; } };
  const pairs = ((m && m[2]) || '').split('&').filter(Boolean).map(p => { const i = p.indexOf('='); return i < 0 ? [dec(p), ''] : [dec(p.slice(0, i)), dec(p.slice(i + 1))]; });
  const query = [...new Set(pairs.map(p => p[0]))].sort().map(k => pairs.filter(p => p[0] === k).map(p => `${k}=${p[1]}`).join('&')).join('&');
  const bytes = body != null ? utf8(body) : null;
  const canon = [method, 'application/json', ct, bytes ? bytes.length : '', ts, bytes ? hex(await md5(bytes)) : '', query ? `${path}?${query}` : path].join('\n');
  const sig = btoa(String.fromCharCode(...(await hmacMd5(KEYS[alt ? 1 : 0], utf8(canon)))));
  const h = { 'User-Agent': APP_UA, Accept: 'application/json', 'Content-Type': ct, 'x-client-token': `${ts},${hex(await md5(utf8(String(ts).split('').reverse().join(''))))}`,
    'x-tr-signature': `${ts}|2|${sig}`, 'x-client-info': client(), 'x-client-status': '0' };
  if (mode) h['x-play-mode'] = mode;
  if (token) h.authorization = `Bearer ${token}`;
  return h;
}
const hosts = () => (goodHost ? [goodHost, ...HOSTS.filter(h => h !== goodHost)] : HOSTS);
const jwtOk = t => { try { return JSON.parse(new TextDecoder().decode(b64(t.split('.')[1]))).exp * 1000 > Date.now() + 60000; } catch (e) { return false; } };
async function getToken() {
  if (token && jwtOk(token)) return;
  token = null;
  for (const host of hosts().slice(0, 3)) for (const alt of [false, true]) {
    const url = `${host}/wefeed-mobile-bff/tab/ranking-list?tabId=0&categoryType=4516404531735022304&page=1&perPage=1`;
    const r = await get(url, await signed(url, 'GET', null, alt), 4000);
    const why = r && !r.ok ? (await r.text().catch(() => '')).slice(0, 160) : '';
    if (r && r.body && !r.bodyUsed) r.body.cancel();
    const t = r && (/"token"\s*:\s*"([^"]+)"/.exec(r.headers.get('x-user') || '') || [])[1];
    T('token', host, alt ? 'alt' : 'default', r ? r.status : 'no answer', t ? 'got token' : 'no token', why);
    if (t && jwtOk(t)) { token = t; goodHost = host; return; }
  }
}
async function call(path, { method = 'GET', body = null, mode = null } = {}) {
  for (const host of hosts().slice(0, 3)) for (const alt of [false, true]) {
    const url = host + path, r = await get(url, await signed(url, method, method === 'POST' ? body || '' : null, alt, mode), 5000, method === 'POST' ? { method, body: body || '' } : {});
    const j = r && (await r.json().catch(() => null));
    T('call', path.split('?')[0], host, r ? r.status : 'no answer', j ? 'code ' + j.code + ' ' + String(j.message || j.msg || '').slice(0, 120) : 'not json');
    if (j && j.code === 0) { goodHost = host; return j.data || {}; }
  }
  return null;
}
async function findSubject(q, tv) {
  const d = await call('/wefeed-mobile-bff/subject-api/search/v2', { method: 'POST', body: JSON.stringify({ page: 1, perPage: 20, keyword: q.title, restrictKid: 1 }) });
  const subs = ((d && d.results) || []).flatMap(r => r.subjects || []).filter(s => s.subjectType === (tv ? 2 : 1));
  T('search', JSON.stringify(subs.slice(0, 6).map(s => `${s.title} ${s.year || s.releaseDate || ''}`)));
  if (tv) { // same title, and has this season/episode
    const base = norm(q.title), strip = t => norm(String(t).replace(/\[[^\]]*\]/g, ' ').replace(/\bS\d+(\s*-\s*S?\d+)?\b/gi, ' '));
    for (const s of subs.filter(s => strip(s.title) === base).slice(0, 4)) {
      const si = await call(`/wefeed-mobile-bff/subject-api/season-info?subjectId=${s.subjectId}`, { mode: '2' });
      if (((si && si.seasons) || []).some(x => x.se === q.s && x.maxEp >= q.e)) return s;
    }
  }
  let best = null, bestScore = 0;
  for (const s of subs) {
    const t = norm(s.title), y = String(s.year || s.releaseDate || '').slice(0, 4), w = norm(q.title);
    const score = (t === w ? 50 : t.includes(w) || w.includes(t) ? 15 : 0) + (q.year && y === q.year ? 35 : 0);
    if (score > bestScore) { bestScore = score; best = s; }
  }
  return bestScore >= 40 ? best : null;
}
const pathOf = d => (d && ((d.subject && d.subject.detailPath) || d.detailPath || (d.detailUrl || '').split('/').pop().split('?')[0])) || '';
const broken = u => /b164fbfb43477929|macdn\.aoneroom\.com\/other\//.test(u);
async function moviebox(q, tv, lang) {
  await getToken();
  const subj = await findSubject(q, tv);
  T('subject', subj ? `${subj.subjectId} ${subj.title}` : 'none');
  if (!subj) return [];
  const d = await call(`/wefeed-mobile-bff/subject-api/get?subjectId=${subj.subjectId}`, { mode: '2' });
  // The original, plus an English dub when the original isn't English. Other dubs are skipped (English first).
  const list = [{ id: String(subj.subjectId), lang: `${lang} (Original Audio)`, path: pathOf(d) }];
  const en = lang !== 'English' && ((d && d.dubs) || []).find(x => /english/i.test(x.lanName || '') && String(x.subjectId) !== String(subj.subjectId));
  if (en) list.push({ id: String(en.subjectId), lang: 'English Dub', path: en.detailPath || '' });
  const se = tv ? q.s : 0, ep = tv ? q.e : 0, out = [];
  await Promise.all(list.map(async s => {
    if (!s.path) return;
    const url = `${H5}/wefeed-h5api-bff/subject/play?subjectId=${s.id}&se=${se}&ep=${ep}&detailPath=${encodeURIComponent(s.path)}&streamSignType=1&supportCodecs%5Bhevc%5D=1&supportCodecs%5Bh264%5D=1`;
    const r = await get(url, { 'User-Agent': H5_UA, Origin: H5, Referer: `${H5}/movies/${s.path}?id=${s.id}&type=/movie/detail&detailSe=&detailEp=&lang=en`, Accept: 'application/json',
      'x-client-info': '{"timezone":"Asia/Calcutta"}', 'x-request-lang': 'en', 'x-vip-restrict': '0', 'x-no-high-risk-restrict': '0', 'x-source': '', ...(token ? { Authorization: `Bearer ${token}` } : {}) });
    const j = r && (await r.json().catch(() => null));
    T('h5', s.lang, r ? r.status : 'no answer', JSON.stringify(((j && j.data && j.data.streams) || []).map(x => `${x.format} ${x.resolutions} ${(x.url || '').slice(0, 60)}`)), 'dash:', ((j && j.data && j.data.dash) || []).length);
    for (const st of (j && j.data && j.data.streams) || []) { // mp4 / hls only: a browser has no DASH player
      const u = st.url || '';
      if (!/^https:/i.test(u) || broken(u) || /dash/i.test(st.format || '') || /\.mpd(\?|$)/.test(u)) continue;
      const n = qn((st.resolutions || '').split(',')[0]), hls = /hls/i.test(st.format || '') || /\.m3u8(\?|$)/.test(u);
      out.push({ url: u, height: n, hls, title: `MovieBox ${s.lang}`, label: [n ? n + 'p' : '', 'MovieBox', s.lang].filter(Boolean).join(' · ') });
    }
  }));
  return out;
}

/* ---------------------------------------------------------------- Movy (mvm1 cipher) */
const MOVY = 'https://api.wecollege.net', SHARDS = ['miami', 'boise', 'atlanta', 'phoenix'], SLOTS = 61, MS = 0x9E3779B9 | 0, ACC = 0xA5A5A5A5 | 0;
const MOVY_H = { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36',
  Accept: 'application/json, text/plain, */*', Origin: 'https://www.movy.sx', Referer: 'https://www.movy.sx/' };
const mix = v => { v ^= v >>> 16; v = Math.imul(v, 0x85EBCA6B | 0); v ^= v >>> 13; v = Math.imul(v, 0xC2B2AE35 | 0); return v ^ (v >>> 16); };
const rotl = (x, n) => (x << n) | (x >>> (32 - n));
const urem = x => (x >>> 0) % SLOTS;
export function movyDecrypt(enc, seed, tmdbId) {
  const raw = b64(enc.trim()), slots = new Int32Array(SLOTS), present = new Uint8Array(SLOTS);
  let o = 0x811C9DC5 | 0;
  for (let c = 0; c < seed.length; c++) o = Math.imul(o ^ seed.charCodeAt(c), 16777619);
  let i = mix(mix(o) ^ mix(tmdbId ^ MS));
  for (let r = 0; r < 8; r++) { const n = urem(i); i = rotl((i + MS) | 0, 7 + (r & 7)); slots[n] = i ^ mix(i); present[n] = 1; i = mix((i + n) | 0); }
  let acc = mix(i ^ ACC);
  for (let idx = 0, off = 0; idx < raw.length; off++) {
    const r = urem(acc), neg = present[r] ? -1 : 0, x = slots[r] ^ Math.imul(MS, off + 1);
    let g = (acc ^ x) | (acc & x & neg);
    g = rotl((g + acc) | 0, r & 31) ^ rotl(acc, (r * 7) & 31);
    acc = mix((g + MS) | 0); slots[r] = acc; present[r] = 1;
    for (let k = 0; k < 4 && idx < raw.length; k++, idx++) raw[idx] ^= (acc >>> (8 * k)) & 0xff;
  }
  if (String.fromCharCode(...raw.slice(0, 4)) !== 'mvm1') throw new Error('movy: bad payload');
  return new TextDecoder().decode(raw.slice(4));
}
async function movy(q, tv, imdb) {
  let sr = await get(`${MOVY}/seed?mediaId=${q.tmdb}`, MOVY_H, 5000);
  if (sr && sr.status === 429) { await new Promise(r => setTimeout(r, 1200)); sr = await get(`${MOVY}/seed?mediaId=${q.tmdb}`, MOVY_H, 5000); } // the app retries once too
  const seed = sr && sr.ok && ((await sr.json().catch(() => ({}))).seed);
  T('movy seed', sr ? sr.status : 'no answer', seed ? 'ok' : 'none', 'colo ' + (globalThis.__colo || ''));
  if (!seed) return [];
  const p = new URLSearchParams({ title: q.title, mediaType: tv ? 'tv' : 'movie', year: q.year, tmdbId: String(q.tmdb), imdbId: imdb || '', seasonId: String(q.s), episodeId: String(q.e), enc: '2', seed });
  const seen = new Set(), out = [];
  await Promise.all(SHARDS.map(async shard => {
    const r = await get(`${MOVY}/${shard}/sources?${p}`, MOVY_H, 8000);
    T('movy shard', shard, r ? r.status : 'no answer');
    let d; try { d = r && r.ok && JSON.parse(movyDecrypt(await r.text(), seed, +q.tmdb)); } catch (e) { T('movy shard', shard, 'decrypt failed'); return; }
    for (const s of (d && d.sources) || []) {
      const u = s.url || s.file || '';
      if (!/^https:/i.test(u) || seen.has(u)) continue;
      seen.add(u);
      const n = qn((/(\d{3,4})/.exec(s.quality || '') || [])[1]) || qn((/[-_/]s?(2160|1440|1080|720|480|360)p/.exec(u) || [])[1]);
      out.push({ url: u, height: n, hls: !/\.mp4(\?|$)/.test(u), title: 'Movy English', label: [n ? n + 'p' : '', 'Movy', shard, 'English'].filter(Boolean).join(' · ') });
    }
  }));
  return out;
}

const LANGS = { en: 'English', hi: 'Hindi', ta: 'Tamil', te: 'Telugu', ko: 'Korean', ja: 'Japanese', zh: 'Chinese', es: 'Spanish', fr: 'French', de: 'German', it: 'Italian', ru: 'Russian', tr: 'Turkish' };
export async function onRequestGet({ request, env }) {
  const a = new URL(request.url).searchParams, tv = a.get('type') === 'tv';
  trace = []; globalThis.__colo = (request.cf && request.cf.colo) + ' ' + (request.cf && request.cf.country);
  const q = { tmdb: a.get('tmdb') || '', title: a.get('title') || '', year: a.get('year') || '', s: +a.get('s') || 0, e: +a.get('e') || 0 };
  if (!/^\d+$/.test(q.tmdb) || !q.title) return new Response('[]', { headers: J });
  const t = env.TMDB_TOKEN && (await get(`https://api.themoviedb.org/3/${tv ? 'tv' : 'movie'}/${q.tmdb}?append_to_response=external_ids`, { Authorization: `Bearer ${env.TMDB_TOKEN}`, Accept: 'application/json' }, 5000));
  const td = (t && t.ok && (await t.json().catch(() => null))) || {};
  const lang = LANGS[td.original_language] || (td.original_language ? td.original_language.toUpperCase() : 'Original');
  const imdb = td.imdb_id || (td.external_ids && td.external_ids.imdb_id) || '';
  const safe = (p, ms) => Promise.race([p.catch(() => []), new Promise(r => setTimeout(() => r([]), ms))]);
  const [mb, mv] = await Promise.all([safe(moviebox(q, tv, lang), 25000), safe(movy(q, tv, imdb), 18000)]);
  const links = [...mv, ...mb];
  return new Response(JSON.stringify(a.get('debug') ? { trace, links } : links, null, a.get('debug') ? 1 : 0), { headers: J });
}
