// The app's background service on a Samsung TV (config.xml <tizen:service>, Node without npm packages).
// A page can't send Referer/User-Agent/Cookie, read other sites' answers or resume a cut stream; this can. It answers
// on 127.0.0.1 only, with the same /src/play and /src/live as the apps' LAN server (native/core/src/lan.rs, stream.rs),
// so the shared code's player links work unchanged. Run it on a PC for tests: node service.js
'use strict';
const http = require('http');
const https = require('https');
const zlib = require('zlib');
const URL = require('url').URL;

const PORT = 47620;
// A page gets 6 connections per address, far too few for everything at once: host.js spreads its requests over
// PORT..PORT+5 (playback and checks, images, then data).
const PORTS = 6;
const VLC = 'VLC/3.0.20';
const TEST_ORIGIN = process.env.ZIPTV_ORIGIN || ''; // PC tests only: the page is served over http there

// ---- upstream ----

/** GET/POST following redirects. cb(err, response, finalUrl); err has .code = HTTP-ish status. Returns {abort}. */
function request(url, o, cb) {
  let req = null, done = false, aborted = false;
  const finish = (e, r, u) => { if (done) { if (r) r.destroy(); return; } done = true; cb(e, r, u); };
  const go = (at, method, headers, body, hops) => {
    let u;
    try { u = new URL(at); } catch (e) { return finish(new Error('bad url')); }
    if (u.protocol !== 'http:' && u.protocol !== 'https:') return finish(new Error('bad url'));
    const h = Object.assign({}, headers);
    if (body) h['Content-Length'] = body.length;
    try {
      req = (u.protocol === 'https:' ? https : http).request({
        protocol: u.protocol, hostname: u.hostname.replace(/^\[|\]$/g, ''), port: u.port || undefined, path: u.pathname + u.search,
        method: method, headers: h, auth: u.username ? decodeURIComponent(u.username) + ':' + decodeURIComponent(u.password) : undefined,
      }, (r) => {
        const loc = r.headers.location;
        if (loc && [301, 302, 303, 307, 308].indexOf(r.statusCode) >= 0 && hops < 8) {
          r.resume(); r.destroy();
          let next;
          try { next = new URL(loc, at); } catch (e) { return finish(new Error('bad redirect')); }
          const nh = Object.assign({}, headers);
          // Another host doesn't get this one's credentials.
          if (next.host !== u.host) Object.keys(nh).forEach((k) => { if (/^(cookie|authorization|host)$/i.test(k)) delete nh[k]; });
          const toGet = r.statusCode === 303 || (r.statusCode < 303 && method === 'POST');
          if (!aborted) go(next.href, toGet ? 'GET' : method, nh, toGet ? null : body, hops + 1);
          return;
        }
        finish(null, r, at);
      });
    } catch (e) { return finish(e); } // a header Node won't send
    req.setTimeout(o.idleMs || 20000, () => req.destroy(new Error('timed out')));
    req.on('error', (e) => finish(e));
    req.end(body || undefined);
  };
  go(url, o.method || 'GET', o.headers || {}, o.body || null, 0);
  return { abort: () => { aborted = true; if (req) req.destroy(); } };
}

/** The body, un-gzipped. */
function plain(r) {
  const enc = String(r.headers['content-encoding'] || '').toLowerCase();
  const z = enc === 'gzip' || enc === 'x-gzip' ? zlib.createGunzip() : enc === 'deflate' ? zlib.createInflate()
    : enc === 'br' && zlib.createBrotliDecompress ? zlib.createBrotliDecompress() : null;
  if (!z) return r;
  r.on('error', (e) => z.destroy(e));
  return r.pipe(z);
}

/** Up to max bytes of the body (0 = all), then cb(err, Buffer) once; the connection is dropped when cut short. */
function collect(r, max, cb) {
  const s = plain(r), parts = [];
  let n = 0, done = false;
  const end = (e) => { if (done) return; done = true; const b = Buffer.concat(parts); cb(e, max && b.length > max ? b.slice(0, max) : b); };
  s.on('data', (c) => { if (done) return; parts.push(c); n += c.length; if (max && n >= max) { end(null); r.destroy(); } });
  s.on('end', () => end(null));
  s.on('error', (e) => end(e));
  r.on('aborted', () => end(new Error('cut off')));
}

// ---- download speed (bits/s over the last seconds), for Auto's pick ----
let samples = [], lastBps = 0, lastAt = 0;
function measured(bytes, ms) {
  if (bytes < 32768 || ms < 2) return;
  const now = Date.now();
  samples = samples.filter((s) => now - s.at < 5000);
  samples.push({ at: now, bytes: bytes, ms: ms });
  const b = samples.reduce((a, s) => a + s.bytes, 0), t = samples.reduce((a, s) => a + s.ms, 0);
  if (b >= 32768 && t >= 20) { lastBps = Math.round(b * 8000 / t); lastAt = now; }
}
const bps = () => (Date.now() - lastAt < 25000 ? lastBps : 0);

/** Feeds the meter from a response being forwarded; time spent waiting for the player doesn't count. */
function meter(r) {
  let bytes = 0, t = Date.now(), waiting = false;
  const flush = () => { const ms = Date.now() - t; if (!waiting) measured(bytes, ms); bytes = 0; t = Date.now(); };
  r.on('data', (c) => { bytes += c.length; if (Date.now() - t > 250) flush(); });
  r.on('pause', () => { flush(); waiting = true; });
  r.on('resume', () => { waiting = false; t = Date.now(); });
}

// ---- helpers ----
function headerLines(text) { // "Name: value" lines
  const h = {};
  String(text || '').split('\n').forEach((l) => { const i = l.indexOf(':'); if (i > 0) h[l.slice(0, i).trim()] = l.slice(i + 1).trim(); });
  return h;
}
const has = (h, name) => Object.keys(h).some((k) => k.toLowerCase() === name);
const streamHeaders = (h) => (has(h, 'user-agent') ? h : Object.assign({ 'User-Agent': VLC }, h));
const fail = (res, code) => { if (res.headersSent) res.destroy(); else { res.writeHead(code); res.end(); } };

/** Every URI of an HLS playlist comes back through /src/play with the same headers. */
function rewrite(text, base, lines) {
  const via = (u) => { try { return '/src/play?u=' + encodeURIComponent(new URL(u, base).href) + '&h=' + encodeURIComponent(lines) + '&s=1'; } catch (e) { return u; } };
  return text.split(/\r?\n/).map((l) => {
    const t = l.trim();
    if (!t) return '';
    return t[0] !== '#' ? via(t) : t.replace(/URI="([^"]*)"/, (_, u) => 'URI="' + via(u) + '"');
  }).join('\n');
}

// ---- /src/play: a link with its headers ----
function play(req, res, q) {
  const url = q.get('u') || '', lines = q.get('h') || '', headers = streamHeaders(headerLines(lines)), segment = q.get('s') === '1';
  const range = req.headers.range;
  const open = /^bytes=(\d+)-$/.exec(range || '');
  const resumable = !range || !!open;
  const base = open ? +open[1] : 0;
  let up = null, sent = 0, total = null, fails = 0, closed = false;
  res.on('close', () => { closed = true; if (up) up.abort(); });

  const playlist = (r, at, first) => collect(r, 8 << 20, (e, b) => {
    if (e) return fail(res, 502);
    res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl', 'Cache-Control': 'no-cache' });
    res.end(rewrite(Buffer.concat([first || Buffer.alloc(0), b]).toString('utf8'), at, lines));
  });

  /** Forwards r; a drop mid-file carries on at the next byte. skip: bytes the player already has. */
  const pump = (r, skip) => {
    let got = 0;
    let over = false;
    const ended = (clean) => {
      if (over || closed) return;
      over = true;
      if (resumable && (total == null ? !clean : base + sent < total)) again(); else res.end();
    };
    const again = () => {
      if (!got && ++fails > 12) return res.destroy(); // owes bytes it can't deliver: cut, never a clean end
      setTimeout(resume, got ? 0 : Math.min(500 << Math.min(fails - 1, 4), 8000));
    };
    meter(r);
    r.on('data', (c) => {
      if (over || closed) return;
      if (skip) { const d = Math.min(skip, c.length); skip -= d; c = c.slice(d); if (!c.length) return; }
      got += c.length; sent += c.length; fails = 0;
      if (!res.write(c)) { r.pause(); res.once('drain', () => r.resume()); }
    });
    r.on('end', () => ended(true)); r.on('error', () => ended(false)); r.on('aborted', () => ended(false)); r.on('close', () => ended(false));
  };
  const resume = () => {
    if (closed) return;
    const at = base + sent;
    up = request(url, { headers: Object.assign({}, headers, { Range: 'bytes=' + at + '-' }) }, (e, r) => {
      if (closed) { if (r) r.destroy(); return; }
      if (!e && r.statusCode === 416) { r.destroy(); return res.end(); }
      if (e || (r.statusCode !== 200 && r.statusCode !== 206)) {
        if (r) r.destroy();
        if (++fails > 12) return res.destroy();
        return setTimeout(resume, Math.min(500 << Math.min(fails - 1, 4), 8000));
      }
      const from = r.statusCode === 206 ? +((/bytes (\d+)-/.exec(r.headers['content-range'] || '') || [])[1] || 0) : 0;
      if (from > at) { r.destroy(); return res.destroy(); }
      pump(r, at - from);
    });
  };

  up = request(url, { headers: range ? Object.assign({}, headers, { Range: range }) : headers }, (e, r, at) => {
    if (closed) { if (r) r.destroy(); return; }
    if (e) return fail(res, 502);
    if (r.statusCode !== 200 && r.statusCode !== 206) { const c = r.statusCode; r.destroy(); return fail(res, c >= 400 ? c : 502); }
    const ct = String(r.headers['content-type'] || 'video/mp4').toLowerCase();
    if (/mpegurl/.test(ct) || /\.m3u8$/i.test(url.split('?')[0])) return playlist(r, at);
    if (segment) return piece(r, at);
    if (/^text\/html/.test(ct)) { r.destroy(); return fail(res, 502); } // a host's web page, not the file: try the next link
    const cr = r.headers['content-range'], len = r.headers['content-length'];
    if (cr) { const m = /\/(\d+)\s*$/.exec(cr); if (m) total = +m[1]; } else if (r.statusCode === 200 && len) total = +len;
    const h = { 'Content-Type': r.headers['content-type'] || 'video/mp4', 'Accept-Ranges': 'bytes' };
    if (cr) h['Content-Range'] = cr;
    if (len) h['Content-Length'] = len;
    res.writeHead(r.statusCode, h);
    pump(r, 0);
  });

  /** A playlist's entry, whatever the host labels it: a nested playlist, or a segment with its disguise removed. */
  const piece = (r, at) => {
    let head = Buffer.alloc(0), decided = false;
    const decide = () => {
      decided = true;
      if (/^\s*#EXTM3U/.test(head.slice(0, 32).toString('latin1'))) { r.removeListener('data', onData); r.removeListener('end', onEnd); return playlist(r, at, head); }
      const body = head.slice(tsStart(head));
      res.writeHead(200, { 'Content-Type': isFmp4(body) ? 'video/mp4' : 'video/mp2t' });
      res.write(body);
    };
    const onData = (c) => {
      if (closed) return;
      if (decided) { if (!res.write(c)) { r.pause(); res.once('drain', () => r.resume()); } return; }
      head = Buffer.concat([head, c]);
      if (head.length >= 65536 || (head.length >= 32 && !disguised(head)) || (disguised(head) && tsStart(head) > 0)) decide();
    };
    const onEnd = () => { if (closed) return; if (!decided) decide(); res.end(); };
    meter(r);
    r.on('data', onData); r.on('end', onEnd);
    r.on('aborted', () => res.destroy()); r.on('error', () => res.destroy());
  };
}
const isFmp4 = (b) => /^(ftyp|styp|moof|sidx)$/.test(b.slice(4, 8).toString('latin1'));
/** An image glued in front of the video (anime CDNs). Keys, subtitles, AAC and fMP4 pass through untouched. */
function disguised(b) {
  return (b[0] === 0x89 && b[1] === 0x50) || (b[0] === 0xff && b[1] === 0xd8) || b.slice(0, 4).toString('latin1') === 'GIF8' || b.slice(0, 4).toString('latin1') === 'RIFF';
}
function tsStart(b) {
  if (!disguised(b)) return 0;
  for (let i = 0; i + 376 < b.length; i++) if (b[i] === 0x47 && b[i + 188] === 0x47 && b[i + 376] === 0x47) return i;
  return 0;
}

// ---- /src/live: a live MPEG-TS channel that outlives the provider's session cuts (server/index.js proxyLiveStream) ----
function videoPts(p, o) { // the packet at o starts a video frame: its 33-bit PTS, else -1
  if (p[o] !== 0x47 || !(p[o + 1] & 0x40)) return -1;
  const afc = (p[o + 3] >> 4) & 3;
  if (!(afc & 1)) return -1;
  const s = afc === 3 ? 5 + p[o + 4] : 4;
  if (s + 14 > 188) return -1;
  const i = o + s;
  if (p[i] || p[i + 1] || p[i + 2] !== 1 || p[i + 3] < 0xe0 || p[i + 3] > 0xef || !(p[i + 7] & 0x80)) return -1;
  return ((p[i + 9] >> 1) & 7) * 1073741824 + (((p[i + 10] << 7) | (p[i + 11] >> 1)) & 0x7fff) * 32768 + (((p[i + 12] << 7) | (p[i + 13] >> 1)) & 0x7fff);
}
const ptsAtOrAfter = (a, b) => ((a - b + 8589934592) % 8589934592) < 4294967296;

function live(req, res, q) {
  const url = q.get('u') || '';
  let up = null, closed = false, last = -1, quick = 0, at = 0, first = true;
  res.on('close', () => { closed = true; if (up) up.abort(); });
  const connect = () => {
    if (closed) return;
    quick = Date.now() - at < 1000 ? quick + 1 : 0; at = Date.now();
    if (quick > 6) return fail(res, 502);
    let over = false;
    const again = (ms) => { if (over || closed) return; over = true; setTimeout(connect, ms); };
    up = request(url, { headers: { 'User-Agent': VLC } }, (e, r) => {
      if (closed) { if (r) r.destroy(); return; }
      if (e || (r.statusCode !== 200 && r.statusCode !== 206)) {
        const code = e ? 502 : r.statusCode;
        if (r) r.destroy();
        return first ? fail(res, code >= 400 ? code : 502) : again(800);
      }
      if (first) { res.writeHead(200, { 'Content-Type': 'video/mp2t', 'Accept-Ranges': 'none' }); first = false; }
      let carry = Buffer.alloc(0), skipping = last >= 0, skipped = 0;
      meter(r);
      r.on('data', (c) => {
        if (closed) return;
        let b = carry.length ? Buffer.concat([carry, c]) : c;
        const s = b[0] === 0x47 ? 0 : b.indexOf(0x47);
        if (s < 0) { carry = Buffer.alloc(0); return; }
        const end = s + Math.floor((b.length - s) / 188) * 188;
        carry = b.slice(end); b = b.slice(s, end);
        let from = 0;
        if (skipping) { // the new session replays what the player has: start at the first newer frame
          from = -1;
          for (let i = 0; i < b.length; i += 188) { const p = videoPts(b, i); if (p >= 0 && ptsAtOrAfter(p, last)) { from = i; break; } }
          skipped += from < 0 ? b.length : from;
          if (from < 0 && skipped > 48 << 20) from = 0;
          if (from < 0) return;
          skipping = false;
        }
        b = b.slice(from);
        for (let i = 0; i < b.length; i += 188) { const p = videoPts(b, i); if (p >= 0) last = p; }
        if (b.length && !res.write(b)) { r.pause(); res.once('drain', () => r.resume()); }
      });
      r.on('end', () => again(0)); r.on('aborted', () => again(0)); r.on('error', () => again(500));
    });
  };
  connect();
}

// ---- /probe: is this link alive, how big, how fast (stream.rs probe_source_url) ----
function probe(q, cb) {
  const headers = streamHeaders(headerLines(q.get('h')));
  const max = Math.max(32768, Math.min(+q.get('n') || 196608, 4 << 20)), ms = Math.max(1000, Math.min(+q.get('ms') || 4500, 20000));
  const out = { ok: false, bps: 0, totalBytes: 0, isHls: false, maxHeight: 0, declaredBps: 0 };
  let over = false, cur = null;
  const end = () => { if (over) return; over = true; clearTimeout(t); if (cur) cur.abort(); cb(out); };
  const t = setTimeout(end, ms * 2);
  const master = (text) => {
    let best = null, bw = -1;
    const l = text.split(/\r?\n/).map((x) => x.trim());
    l.forEach((x, i) => {
      if (x.indexOf('#EXT-X-STREAM-INF:') !== 0) return;
      const h = /RESOLUTION=\d+x(\d+)/i.exec(x), b = /(?:^|[:,])BANDWIDTH=(\d+)/.exec(x) || /BANDWIDTH=(\d+)/.exec(x);
      if (h) out.maxHeight = Math.max(out.maxHeight, +h[1]);
      if (b) out.declaredBps = Math.max(out.declaredBps, +b[1]);
      if (l[i + 1] && l[i + 1][0] !== '#' && (b ? +b[1] : 0) > bw) { bw = b ? +b[1] : 0; best = l[i + 1]; }
    });
    return best ? { next: best, list: true } : { next: l.filter((x) => x && x[0] !== '#')[0], list: false };
  };
  const step = (url, list, depth) => {
    const t0 = Date.now();
    cur = request(url, { headers: list ? headers : Object.assign({}, headers, { Range: 'bytes=0-' }), idleMs /* like a player: a host can allow a small piece and refuse the file */: ms }, (e, r, at) => {
      if (over) { if (r) r.destroy(); return; }
      if (e || (r.statusCode !== 200 && r.statusCode !== 206)) { if (r) r.destroy(); out.ok = false; return end(); }
      const ct = String(r.headers['content-type'] || '').toLowerCase(), tb = Date.now();
      if (!depth && !list && /^text\/html/.test(ct)) { r.destroy(); return end(); }
      const size = /\/(\d+)\s*$/.exec(r.headers['content-range'] || '');
      collect(r, list ? 2 << 20 : max, (err, b) => {
        if (over || !b.length) return end();
        const head = b.slice(0, 64).toString('latin1').trim();
        if (/^#EXTM3U/.test(head)) {
          out.isHls = true;
          const n = master(b.toString('utf8'));
          if (!n.next || depth > 2) { out.ok = !!n.next; return end(); }
          const u = new URL(n.next, at).href;
          return step(u, n.list || /\.m3u8$/i.test(u.split('?')[0]), depth + 1);
        }
        if (/^<(!doctype|html)/i.test(head)) return end();
        const el = Math.max(Date.now() - tb, (Date.now() - t0) / 2, 1);
        out.ok = true; out.bps = Math.round(b.length * 8000 / el);
        if (!out.isHls) out.totalBytes = size ? +size[1] : r.statusCode === 200 ? +(r.headers['content-length'] || 0) : 0;
        if (b.length >= 65536) measured(b.length, el);
        end();
      });
    });
  };
  const u = q.get('u') || '';
  step(u, /\.m3u8$/i.test(u.split('?')[0]), 0);
}

// ---- server ----
function handle(req, res) {
  // ponytail: an open proxy for this TV. 127.0.0.1 only, and web pages in the TV's browser (http/https origins) are
  // refused; the app itself is a packaged page (Origin: null / file://). Add a shared secret if that ever isn't enough.
  const origin = req.headers.origin || '';
  if (/^https?:/i.test(origin) && origin !== TEST_ORIGIN) return fail(res, 403);
  if (!/^(127\.0\.0\.1|localhost)(:|$)/.test(req.headers.host || '')) return fail(res, 403); // DNS rebinding
  if (origin) {
    res.setHeader('Access-Control-Allow-Origin', origin);
    res.setHeader('Access-Control-Expose-Headers', 'x-status, x-url, x-headers');
    res.setHeader('Access-Control-Allow-Private-Network', 'true');
  }
  const at = new URL(req.url, 'http://127.0.0.1'), q = at.searchParams, path = at.pathname;
  const json = (o) => { res.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' }); res.end(JSON.stringify(o)); };
  if (req.method === 'OPTIONS') { res.writeHead(204, { 'Access-Control-Allow-Methods': 'GET, POST', 'Access-Control-Allow-Headers': '*' }); return res.end(); }
  if (path === '/ping') return json({ ok: true, node: process.version });
  if (path === '/bps') return json({ bps: bps() });
  if (!/^https?:\/\//i.test(q.get('u') || '')) return fail(res, 400);
  if (/^\/src\/play(\/|$)/.test(path)) return play(req, res, q);
  if (/^\/src\/live(\/|$)/.test(path)) return live(req, res, q);
  if (path === '/probe') return probe(q, json);
  if (path === '/img') {
    const up = request(q.get('u'), { headers: { 'User-Agent': q.get('ua') || VLC, Accept: 'image/*' } }, (e, r) => {
      if (e) return fail(res, 502);
      const h = { 'Content-Type': r.headers['content-type'] || 'application/octet-stream', 'Cache-Control': r.statusCode === 200 ? 'max-age=604800' : 'no-store' };
      res.writeHead(r.statusCode, h);
      plain(r).on('error', () => res.destroy()).pipe(res);
      r.on('aborted', () => res.destroy());
    });
    return res.on('close', () => up.abort());
  }
  if (path === '/fetch') { // the app's and the core's requests: ?m=method&u=url&h=json headers&ms=timeout&max=bytes, body as is
    const parts = [];
    req.on('data', (c) => parts.push(c));
    req.on('end', () => {
      let headers = {};
      try { headers = JSON.parse(q.get('h') || '{}'); } catch (e) { /* none */ }
      if (!has(headers, 'accept-encoding')) headers['Accept-Encoding'] = 'gzip, deflate';
      const ms = +q.get('ms') || 30000;
      let over = false;
      const no = (e) => { if (over) return; over = true; clearTimeout(t); res.writeHead(502, { 'x-status': '0' }); res.end(String(e && (e.code || e.message) || e)); };
      const t = setTimeout(() => { up.abort(); no('timeout'); }, ms);
      const up = request(q.get('u'), { method: q.get('m') || 'GET', headers: headers, body: parts.length ? Buffer.concat(parts) : null, idleMs: ms }, (e, r, final) => {
        if (e) return no(e);
        collect(r, +q.get('max') || 0, (err, b) => {
          if (err) return no(err);
          if (over) return;
          over = true; clearTimeout(t);
          const h = {};
          Object.keys(r.headers).forEach((k) => { h[k] = Array.isArray(r.headers[k]) ? r.headers[k].join(', ') : r.headers[k]; });
          res.writeHead(200, { 'Content-Type': 'application/octet-stream', 'Cache-Control': 'no-store', 'x-status': String(r.statusCode),
            'x-url': encodeURIComponent(final), 'x-headers': encodeURIComponent(JSON.stringify(h)) });
          res.end(b);
        });
      });
      res.on('close', () => { if (!over) { over = true; clearTimeout(t); up.abort(); } });
    });
    return undefined;
  }
  return fail(res, 404);
}

let servers = [];
function listen(port) {
  const s = http.createServer((req, res) => { try { handle(req, res); } catch (e) { console.error(e); fail(res, 500); } });
  s.on('error', (e) => { console.error(e); servers = servers.filter((x) => x !== s); }); // already running: that one answers
  s.listen(port, '127.0.0.1');
  servers.push(s);
  return s;
}
/** No port: all of the app's. Returns the first server. */
function start(port) {
  if (servers.length) return servers[0];
  if (port !== undefined) return listen(port);
  for (let i = 0; i < PORTS; i++) listen(PORT + i);
  return servers[0];
}

module.exports = { onStart: () => { start(); }, onRequest: () => { start(); }, onExit: () => { servers.forEach((s) => s.close()); servers = []; }, start: start };
if (require.main === module) start();
