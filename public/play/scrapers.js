/* The app's built-in sources, run in the viewer's browser (ported from native/app/shared/kotlin/com/ziptv/sources:
   CinemaKit's HubCloud chain, Wing, HdHub, 4KHDHub, Hindmoviez, HDhub4u, Movies4u, VegaMovies)
   plus Vidlink and Vidnest from yoruix/nuvio-providers. Each site is asked
   by the browser first; one that blocks browsers is read through /api/page (text pages only).
   Only plain https links that need no special headers are kept; backend.js then test-plays them. */
import { tm, search, details } from './tmdb.js';
import { cleanTitle } from './titles.js';

const enc = encodeURIComponent;
const UA = 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15';
const HTML = { 'User-Agent': UA, Accept: 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8', 'Accept-Language': 'en-US,en;q=0.9' };
const MAX_RELEASES = 4;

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

let domains = null, domainsAt = 0;
async function domain(ctx, key, fallback) {
  if (!domains || Date.now() - domainsAt > 30 * 60000) {
    const j = await getJson(ctx, 'https://raw.githubusercontent.com/phisher98/TVVVV/main/domains.json');
    if (j) { domains = j; domainsAt = Date.now(); }
  }
  const v = domains && typeof domains[key] === 'string' ? domains[key].trim().replace(/\/+$/, '') : '';
  return /^http/i.test(v) ? v : fallback;
}

/* ------------------------------------------------------------ text helpers (CinemaKit) */
const b64 = s => { try { let t = s.trim().replace(/-/g, '+').replace(/_/g, '/'); while (t.length % 4) t += '='; return new TextDecoder().decode(Uint8Array.from(atob(t), c => c.charCodeAt(0))); } catch (e) { return null; } };
const rot13 = s => s.replace(/[a-z]/gi, c => String.fromCharCode((c <= 'Z' ? 65 : 97) + ((c.toLowerCase().charCodeAt(0) - 97 + 13) % 26)));
const stripTags = s => s.replace(/<[^>]+>/g, ' ').replace(/&nbsp;/g, ' ').replace(/&amp;/g, '&').replace(/\s+/g, ' ').trim();
const norm = s => s.toLowerCase().replace(/&#?\w+;/g, ' ').replace(/&/g, ' and ').replace(/[^a-z0-9]+/g, ' ').trim();
const amp = s => s.replace(/&amp;/g, '&');
function qualityNum(t) {
  if (/2160p|\b4k\b|\buhd\b/i.test(t)) return 2160;
  return Math.max(0, ...[...t.matchAll(/(\d{3,4})p/gi)].map(m => +m[1]).filter(n => n >= 240 && n <= 4320));
}
function parseSize(t) {
  const m = /(\d+(?:[.,]\d+)?)\s*(GB|MB)/i.exec(t);
  if (!m) return [null, 0];
  const v = parseFloat(m[1].replace(',', '.')), u = m[2].toUpperCase();
  return [`${m[1]} ${u}`, u === 'GB' ? v : v / 1024];
}
const stripQualities = t => t.replace(/\b(4K|2160p|1080p|720p|480p|360p)\b/gi, ' ').replace(/\s{2,}/g, ' ').trim();
function postMatches(post, title, year, movie) {
  const t = norm(title);
  if (!t) return false;
  const p = ' ' + norm(post) + ' ', variants = [t, ...(t.startsWith('the ') ? [t.slice(4)] : [])];
  for (const v of variants) {
    for (let at = p.indexOf(` ${v} `); at >= 0; at = p.indexOf(` ${v} `, at + 1)) {
      const first = p.slice(at + v.length + 2).trim().split(' ').filter(Boolean)[0];
      if (!first) return true;
      if (movie) { if (/^(19|20)\d\d$/.test(first) && (year.length !== 4 || Math.abs(+first - +year) <= 1)) return true; }
      else if (/^(season|s\d+|complete|series|web|\d{3,4}p|4k|(19|20)\d\d|hindi|english|dual|all|tv)$/.test(first)) return true;
    }
  }
  return false;
}
function seasonOk(post, season) {
  const ms = [...post.matchAll(/seasons?\s*0*(\d+)(?:\s*(?:-|–|to|&|and)\s*0*(\d+))?/gi)];
  return !ms.length || ms.some(m => { const a = +m[1], b = m[2] ? +m[2] : a; return season >= Math.min(a, b) && season <= Math.max(a, b); });
}
function labelBefore(html, index) {
  const text = stripTags(html.slice(Math.max(0, index - 420), index));
  const all = [...text.matchAll(/\d{3,4}p[^[\]]{0,40}\[[^\]]*\]/gi)], m = all[all.length - 1];
  if (!m) return text.slice(-80);
  const lead = text.slice(Math.max(0, m.index - 90), m.index).split(']').pop();
  return (lead + m[0]).replace(/Download( Links| Now)?|Episode List|How To Download/gi, ' ').replace(/\s+/g, ' ').trim();
}

/* ------------------------------------------------------------ redirectors and the HubCloud chain */
async function unwrap(ctx, url) {
  if (/hubcloud|hubdrive|hblinks|hubcdn|vcloud|nexdrive|pixeldrain/i.test(hostOf(url))) return url;
  const r = await get(ctx, url, HTML, 256e3);
  const m = r && /s\('o','([^']+)'/.exec(r.text);
  if (!m) return null;
  try {
    const a = b64(m[1]), b = a && b64(a), j = b && b64(rot13(b)), o = j && b64(JSON.parse(j).o);
    return o && /^http/.test(o.trim()) ? o.trim() : null;
  } catch (e) { return null; }
}
const HUB_PAGE = /https?:\/\/[^"'\s<>]*hubcloud[^"'\s<>]*\/(?:drive|video)\/[A-Za-z0-9_]+/i;
async function toHubCloud(ctx, url) {
  let cur = url;
  for (let i = 0; i < 2; i++) {
    if (HUB_PAGE.test(cur)) return cur;
    if (!/hblinks|hubdrive/i.test(hostOf(cur))) return null;
    const r = await get(ctx, cur, HTML, 1e6), m = r && HUB_PAGE.exec(r.text);
    if (!m) return null;
    cur = m[0];
  }
  return HUB_PAGE.test(cur) ? cur : null;
}
async function resolveAny(ctx, url) {
  const real = await unwrap(ctx, url), hub = real && (await toHubCloud(ctx, real));
  return hub ? hubCloud(ctx, hub) : [];
}
function gateUrl(html) {
  let m = /https?:\/\/[^"'\s<>]+\/hubcloud\.php\?[^"'\s<>]+/i.exec(html);
  if (m) return amp(m[0]);
  m = /var\s+url\s*=\s*'(https?:\/\/[^']+)'/.exec(html);
  if (m) return m[1];
  m = /atob\(atob\('([^']+)'\)\)/.exec(html);
  const a = m && b64(m[1]), b = a && b64(a);
  return b && /^http/.test(b.trim()) ? b.trim() : null;
}
/* HubCloud / vcloud page -> 10Gbps (Google), FSL / FSLv2, plain file links, PixelDrain. */
async function hubCloud(ctx, pageUrl) {
  const origin = (/^(https?:\/\/[^/]+)/i.exec(pageUrl) || [])[1] || '';
  const headers = { ...HTML, Referer: origin + '/' };
  const r1 = await get(ctx, pageUrl, headers, 1e6);
  if (!r1) return [];
  const gate = gateUrl(r1.text), r2 = gate ? await get(ctx, gate, headers, 1e6) : r1;
  if (!r2) return [];
  const html = r2.text;
  const t = /<title>([^<]+)<\/title>/i.exec(html), file = t && /\.(mkv|mp4)$/i.test(amp(t[1]).trim()) ? amp(t[1]).trim() : null;
  const direct = [], redirecting = [];
  for (const m of html.matchAll(/<a\s+([^>]*)>([\s\S]*?)<\/a>/gi)) {
    const attrs = m[1];
    if (!/class\s*=\s*"[^"]*\bbtn/i.test(attrs)) continue;
    const h = /href\s*=\s*"([^"]+)"/.exec(attrs), href = h && amp(h[1]);
    if (!href || !/^http/i.test(href)) continue;
    const text = stripTags(m[2]).toLowerCase();
    if (/telegram|zip|buzz|mega/.test(text) || /\/tg\/go|t\.me\//i.test(href)) continue;
    const pd = /pixeldrain\.[a-z]+\/u\/([A-Za-z0-9]+)/i.exec(href);
    if (text.includes('10gbps')) redirecting.push(href);
    else if (pd) direct.push({ url: 'https://pixeldrain.dev/api/file/' + pd[1], server: 'PixelDrain', file });
    else if (text.includes('fslv2')) direct.push({ url: href, server: 'FSLv2', file });
    else if (text.includes('fsl')) direct.push({ url: href, server: 'FSL', file });
    else if (text.includes('download file') || text.includes('s3')) direct.push({ url: href, server: 'Direct', file });
  }
  const fast = await Promise.all(redirecting.slice(0, 1).map(u => followGoogle(ctx, u)));
  return fast.filter(Boolean).map(u => ({ url: u, server: '10Gbps', file })).concat(direct);
}
/* The 10Gbps button redirects to a signed Google video url (often carried in a link= parameter). */
async function followGoogle(ctx, url) {
  // Only the final address matters: the server follows the redirects and drops the body (it's the video).
  try {
    const r = await fetch(`/api/page?final=1&url=${enc(url)}&h=${enc(JSON.stringify(HTML))}`, { signal: AbortSignal.timeout(12000) });
    const j = await r.json();
    const fin = (j && j.url) || '', at = fin.indexOf('link=');
    if (at >= 0) { let t = fin.slice(at + 5); if (/^http%/i.test(t)) t = decodeURIComponent(t); return /^http/.test(t) ? t : null; }
    return j.ok && /googleusercontent/i.test(hostOf(fin)) ? fin : null;
  } catch (e) { return null; }
}

/* Up to MAX_RELEASES releases spread over 4K / 1080p / 720p / 480p, resolved in parallel. No probing:
   the player just moves on to the next link if one won't play. */
async function collect(provider, rels) {
  const buckets = [r => r.q >= 2160, r => r.q >= 1080 && r.q < 2160, r => r.q >= 720 && r.q < 1080, r => r.q > 0 && r.q < 720, r => r.q <= 0]
    .map(f => rels.filter(f).sort((a, b) => a.gb - b.gb));
  const picked = [];
  while (picked.length < MAX_RELEASES && buckets.some(b => b.length)) for (const b of buckets) if (picked.length < MAX_RELEASES && b.length) picked.push(b.shift());
  const groups = await Promise.all(picked.map(async rel => {
    const links = await rel.resolve().catch(() => []);
    return [...new Map(links.map(l => [l.url, l])).values()].slice(0, 3).map(l => {
      const name = l.file ? l.file.replace(/^\([^)]*\)\.?/, '').replace(/\.(mkv|mp4|avi|webm|m4v)$/i, '').replace(/[._]/g, ' ') : rel.title;
      const height = qualityNum(name) || rel.q;
      return { url: l.url, height, title: `${l.file || ''} ${rel.title}`, label: [height ? (height >= 2160 ? '4K' : height + 'p') : '', provider, l.server, rel.size].filter(Boolean).join(' · ') };
    });
  }));
  return groups.flat();
}
const rel = (title, q, sizeText, resolve) => { const [size, gb] = parseSize(sizeText); return { title, q, size, gb, resolve }; };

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
  async hdhub(ctx, r) {
    if (!r.imdb) return [];
    const base = 'https://hdhub.thevolecitor.qzz.io/eyJ0b3Jib3giOiJ1bnNldCIsInF1YWxpdGllcyI6IjIxNjBwLDEwODBwLDcyMHAiLCJzb3J0IjoiZGVzYyJ9';
    const d = await getJson(ctx, `${base}/stream/${r.movie ? 'movie/' + r.imdb : `series/${r.imdb}%3A${r.season}%3A${r.episode}`}.json`);
    const ep = new RegExp(`\\bs0*${r.season}\\s?e0*${r.episode}\\b|\\b0*${r.season}x0*${r.episode}\\b`);
    return ((d && d.streams) || []).map(st => {
      const h = st.behaviorHints && st.behaviorHints.proxyHeaders && st.behaviorHints.proxyHeaders.request;
      if (!st.url || st.externalUrl || (h && Object.keys(h).length) || /\/resolve\/cj\//i.test(st.url)) return null;
      const desc = st.description || st.title || '', lines = desc.split('\n');
      const file = (lines[0] || '').replace(/^(\[[^\]]*\]\s*)+/, '').trim() || st.name || '';
      const host = ((/^\[([^\]]+)\]/.exec(lines[0] || '') || [])[1] || (lines[lines.length - 1] || '').split('|')[0] || 'HDHub').trim();
      if (/download only/i.test(host + ' ' + file)) return null;
      const nf = ' ' + norm(file) + ' ';
      if (!r.movie && !ep.test(nf)) return null;
      if (!postMatches(file.replace(/\.(mkv|mp4)$/i, ''), r.title, r.year, true) && !nf.includes(' ' + norm(r.title) + ' ')) return null;
      const n = qualityNum((st.name || '') + ' ' + desc), size = (/💾\s*([\d.]+\s*[GMK]B)/.exec(desc) || [])[1];
      return { url: st.url, height: n, title: file, label: [n ? (n >= 2160 ? '4K' : n + 'p') : '', 'HDHub', host, size].filter(Boolean).join(' · ') };
    }).filter(Boolean).slice(0, 20);
  },
  async '4khdhub'(ctx, r) {
    const base = await domain(ctx, '4khdhub', 'https://4khdhub.one');
    const s = await get(ctx, `${base}/?s=${enc(r.title)}`);
    if (!s) return [];
    let path = null;
    for (const m of s.text.matchAll(/<a href="([^"]+)" class="movie-card"[^>]*>([\s\S]*?)<\/a>/g)) {
      const body = m[2], t = (/movie-card-title">([^<]*)</.exec(body) || [])[1] || '', y = (/movie-card-meta">\s*(\d{4})/.exec(body) || [])[1] || '';
      if (r.movie ? !/>\s*Movies\s*</.test(body) : !/>\s*Series\s*</.test(body)) continue;
      if (norm(t) !== norm(r.title)) continue;
      if (r.movie && r.year.length === 4 && y.length === 4 && Math.abs(+y - +r.year) > 1) continue;
      path = m[1]; break;
    }
    if (!path) return [];
    const page = await get(ctx, /^http/.test(path) ? path : base + path, HTML, 4e6);
    if (!page) return [];
    const hubLink = /<a[^>]*href="([^"]+)"[^>]*>\s*(?:<span[^>]*>)?\s*Download\s+HubCloud/i, rels = [];
    if (r.movie) {
      for (const c of page.text.split('<div class="download-item').slice(1)) {
        const link = hubLink.exec(c);
        if (!link) continue;
        const file = stripTags((/class="file-title">([\s\S]*?)<\/div>/.exec(c) || [])[1] || '');
        const badges = [...c.matchAll(/<span class="badge"[^>]*>([^<]*)<\/span>/g)].map(x => x[1]).join(' ');
        const head = stripTags((/flex-1 text-left font-semibold">([\s\S]*?)<br>/.exec(c) || [])[1] || '');
        const label = file || head;
        if (!label || parseSize(badges)[1] > 50) continue;
        rels.push(rel(`${label} ${badges}`.trim(), qualityNum(label + ' ' + head), badges, () => resolveAny(ctx, amp(link[1]))));
      }
    } else {
      const ep = new RegExp(`\\bs0*${r.season}\\s?e0*${r.episode}\\b`, 'i');
      for (const c of page.text.split('<div class="episode-download-item').slice(1)) {
        const file = stripTags((/episode-file-title">([\s\S]*?)<\/div>/.exec(c) || [])[1] || '');
        const link = ep.test(file.replace(/\./g, ' ')) && hubLink.exec(c);
        if (!link) continue;
        const size = (/badge-size">([^<]*)</.exec(c) || [])[1] || '';
        if (parseSize(size)[1] > 6) continue;
        rels.push(rel(file, qualityNum(file), size, () => resolveAny(ctx, amp(link[1]))));
      }
    }
    return collect('4KHDHub', rels);
  },
  async hindmoviez(ctx, r) {
    const base = await domain(ctx, 'hindmoviez', 'https://v5.hindmovie.im');
    const s = await get(ctx, `${base}/?s=${enc(r.title)}`);
    if (!s) return [];
    const posts = [...s.text.matchAll(/class="entry-title-link"[^>]*href="([^"]+)"[^>]*>([^<]*)</g)]
      .map(m => [m[1], stripTags(m[2])]).filter(([, t]) => postMatches(t, r.title, r.year, r.movie) && (r.movie || seasonOk(t, r.season))).slice(0, 2);
    const ep = new RegExp(`\\bs0*${r.season}\\s?e0*${r.episode}\\b`, 'i'), rels = [];
    const fromHshare = async hs => {
      const file = (() => { try { return decodeURIComponent(hs.split('?id=')[1].replace(/\+/g, '%2B')); } catch (e) { return null; } })();
      const p = await get(ctx, hs, HTML, 512e3), gd = p && /href="(https?:\/\/gdirect\.[a-z]+\/redirect\.php\?id=[^"]+)"/i.exec(p.text);
      const g = gd && (await get(ctx, amp(gd[1]), HTML, 512e3)), d = g && /href="(https:\/\/video-downloads\.googleusercontent\.com\/[^"]+)"/.exec(g.text);
      return d ? [{ url: amp(d[1]), server: 'GDirect', file }] : [];
    };
    const resolve = async mv => {
      const p = await get(ctx, mv, HTML, 1e6);
      if (!p) return [];
      const all = [...p.text.matchAll(/href="(https?:\/\/hshare\.[a-z]+\/\?id=[^"]+)"/gi)].map(m => amp(m[1]));
      const hs = r.movie ? all[0] : all.find(u => /\.mkv$/i.test(u) && ep.test(u.replace(/\./g, ' ')));
      return hs ? fromHshare(hs) : [];
    };
    for (const [url] of posts) {
      const page = await get(ctx, url);
      if (!page) continue;
      const seen = new Set();
      for (const m of page.text.matchAll(/href="(https?:\/\/mvlink\.[a-z]+\/(?:web\/)?\d+)"/gi)) {
        const link = m[1], web = link.includes('/web/');
        if (web === r.movie || seen.has(link)) continue;
        seen.add(link);
        const label = labelBefore(page.text, m.index);
        if (!r.movie && +((/season\s*0*(\d+)/i.exec(label) || [])[1]) !== r.season) continue;
        if (r.movie && parseSize(label)[1] > 12) continue;
        rels.push(rel(label, qualityNum(label), label, () => resolve(link)));
      }
    }
    return collect('Hindmoviez', rels);
  },
  async hdhub4u(ctx, r) {
    if (!r.movie) return [];
    const base = await domain(ctx, 'HDHUB4u', 'https://new17.hdhub4u.cl');
    const s = await getJson(ctx, `https://search.pingora.fyi/collections/post/documents/search?q=${enc(r.title)}&query_by=post_title,category&query_by_weights=4,2&sort_by=sort_by_date:desc&limit=8&highlight_fields=none&use_cache=true&page=1`,
      { Cookie: 'xla=s4t', Referer: base + '/' });
    const posts = [];
    for (const h of (s && s.hits) || []) {
      const d = h.document || {};
      if (!d.post_title || !d.permalink) continue;
      if ((r.imdb && d.imdb_id === r.imdb) || postMatches(d.post_title, r.title, r.year, true)) posts.push([base + ((/^https?:\/\/[^/]+(\/.*)$/.exec(d.permalink) || [])[1] || d.permalink), d.post_title]);
      if (posts.length >= 2) break;
    }
    const rels = [];
    for (const [url, postTitle] of posts) {
      const page = await get(ctx, url);
      if (!page) continue;
      const head = stripQualities(postTitle.split(' | ')[0]).replace(/&/g, 'and'), seen = new Set();
      for (const m of page.text.matchAll(/<a[^>]*href="(https?:\/\/[^"]+)"[^>]*>(?:\s*<em>)?([^<]*(?:\d{3,4}p|4K)[^<]*)(?:<\/em>)?<\/a>/gi)) {
        const link = amp(m[1]), text = stripTags(m[2]);
        if (seen.has(link) || !/greenmotors|hubdrive|hblinks|hubcloud/i.test(hostOf(link)) || /watch|player|trailer/i.test(text)) continue;
        seen.add(link);
        const q = qualityNum(text);
        if (!q || parseSize(text)[1] > 12) continue;
        rels.push(rel(`${head} ${text}`, q, text, () => resolveAny(ctx, link)));
      }
    }
    return collect('HDhub4u', rels);
  },
  async movies4u(ctx, r) {
    if (!r.movie) return [];
    const base = await domain(ctx, 'movies4u', 'https://new9.movies4u.garden');
    const s = await getJson(ctx, `${base}/wp-json/wp/v2/search?subtype=post&per_page=10&search=${enc(r.title)}`);
    const hit = (Array.isArray(s) ? s : []).find(o => o && o.title && o.url && postMatches(o.title, r.title, r.year, true));
    const post = hit && (await get(ctx, hit.url));
    const list = post && /href="(https?:\/\/m4ulinks\.[a-z]+\/[a-z]+\/\d+)"/i.exec(post.text);
    const links = list && (await get(ctx, list[1]));
    if (!links) return [];
    const rels = [], seen = new Set();
    for (const m of links.text.matchAll(/href="(https?:\/\/hubcloud\.[a-z]+\/(?:drive|video)\/[A-Za-z0-9_]+)"/gi)) {
      if (seen.has(m[1])) continue;
      seen.add(m[1]);
      const label = labelBefore(links.text, m.index), q = qualityNum(label);
      if (!q || parseSize(label)[1] > 12) continue;
      rels.push(rel(stripTags(`${r.title} ${r.year} ${label}`), q, label, () => hubCloud(ctx, m[1])));
    }
    return collect('Movies4u', rels);
  },
  async vegamovies(ctx, r) {
    if (!r.movie) return [];
    const base = await domain(ctx, 'vegamovies', 'https://vegamovies.latino');
    const s = await getJson(ctx, `${base}/search.php?q=${enc(r.title)}`);
    const paths = [];
    for (const h of (s && s.hits) || []) {
      const d = h.document || {};
      if (!d.post_title || !d.permalink) continue;
      if ((r.imdb && d.imdb_id === r.imdb) || postMatches(d.post_title, r.title, r.year, true)) paths.push(d.permalink);
      if (paths.length >= 2) break;
    }
    const gDirect = async embed => {
      const p = await get(ctx, embed, HTML, 512e3), m = p && /reurl\s*=\s*"([^"]+)"/.exec(p.text);
      if (!m) return [];
      const at = m[1].indexOf('link='), d = at >= 0 ? m[1].slice(at + 5) : m[1];
      return /^http/.test(d) ? [{ url: d, server: 'G-Direct' }] : [];
    };
    const nexdrive = async url => {
      const p = await get(ctx, url, HTML, 1e6);
      if (!p) return [];
      const f = /href="(https?:\/\/fastdl\.[a-z]+\/embed\?download=[^"]+)"/i.exec(p.text), v = /href="(https?:\/\/vcloud\.[a-z]+\/[A-Za-z0-9_]+)"/i.exec(p.text);
      const [a, b] = await Promise.all([f ? gDirect(amp(f[1])) : [], v ? hubCloud(ctx, v[1]) : []]);
      return a.concat(b);
    };
    const rels = [];
    for (const p of paths) {
      const page = await get(ctx, /^http/.test(p) ? p : base + p);
      if (!page) continue;
      const seen = new Set();
      for (const m of page.text.matchAll(/<a [^>]*href="(https?:\/\/nexdrive\.[a-z]+\/[^"]+)"[^>]*>/gi)) {
        if (seen.has(m[1])) continue;
        seen.add(m[1]);
        const label = labelBefore(page.text, m.index), q = qualityNum(label);
        if (!q || parseSize(label)[1] > 12) continue;
        rels.push(rel(label, q, label, () => nexdrive(m[1])));
      }
    }
    return collect('VegaMovies', rels);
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
