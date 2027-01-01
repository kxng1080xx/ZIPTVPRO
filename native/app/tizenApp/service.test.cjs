// The TV service against a provider that cuts connections and checks headers. Run: node native/app/tizenApp/service.test.cjs
const assert = require('assert'), http = require('http'), zlib = require('zlib'), net = require('net'), dgram = require('dgram');
process.env.ZIPTV_FIND_PORT = '18791'; process.env.ZIPTV_REMOTE_PORT = '18792';
const svc = require('./src/wasmJsMain/resources/service/service.js');

const file = Buffer.alloc(300000, 0).map((_, i) => i % 251);
const pes = (pts) => { // a video PES start packet
  const p = Buffer.alloc(188, 0xff);
  Buffer.from([0x47, 0x41, 0, 0x10, 0, 0, 1, 0xe0, 0, 0, 0x80, 0x80, 5]).copy(p);
  p[13] = 0x21 | (Math.floor(pts / 2 ** 30) & 7) << 1; p[14] = pts >>> 22; p[15] = 1 | ((pts >>> 14) & 0xfe); p[16] = pts >>> 7; p[17] = 1 | ((pts << 1) & 0xfe);
  return p;
};
let liveRuns = 0, vodRuns = 0, img = 0;
const up = http.createServer((q, r) => {
  const ok = q.headers.referer === 'https://site.test/' && q.headers['user-agent'] === 'UA/1';
  if (q.url === '/live.ts') { const run = liveRuns++; if (run > 1) { r.writeHead(200); return r.write(pes(5 * 3000)); } r.writeHead(200); (run ? [2, 3, 4] : [1, 2, 3]).forEach((n) => r.write(pes(n * 3000))); return setTimeout(() => r.end(), 30); }
  if (q.url === '/movie.mp4') {
    vodRuns++;
    const from = +((/bytes=(\d+)-/.exec(q.headers.range || '') || [])[1] || 0);
    r.writeHead(q.headers.range ? 206 : 200, { 'content-type': 'video/mp4', 'content-length': file.length - from, ...(q.headers.range ? { 'content-range': `bytes ${from}-${file.length - 1}/${file.length}` } : {}) });
    r.write(file.slice(from, from + 110000)); if (from + 110000 >= file.length) return r.end();
    return setTimeout(() => r.destroy(), 30); // cut mid-file
  }
  if (q.url === '/dir/a.m3u8') { r.writeHead(ok ? 200 : 403); return r.end('#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI="k.key"\n#EXTINF:4,\nseg1.jpg\n#EXT-X-ENDLIST'); }
  if (q.url === '/dir/seg1.jpg') { r.writeHead(ok ? 200 : 403, { 'content-type': 'image/jpeg' }); return r.end(Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47]), Buffer.alloc(50), pes(1), pes(2), pes(3), pes(4)])); }
  if (q.url === '/master.m3u8') return r.end('#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\nlow.m3u8\n#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=1,BANDWIDTH=5000000,RESOLUTION=1920x1080\nhi.m3u8');
  if (q.url === '/hi.m3u8') return r.end('#EXTM3U\n#EXTINF:4,\nmovie.mp4');
  if (q.url === '/go') { r.writeHead(302, { location: '/echo' }); return r.end(); }
  if (q.url === '/echo') { const b = []; q.on('data', (c) => b.push(c)); return q.on('end', () => { r.writeHead(201, { 'content-encoding': 'gzip', 'x-user': 'u1' }); r.end(zlib.gzipSync(JSON.stringify({ m: q.method, ref: q.headers.referer, body: Buffer.concat(b).toString() }))); }); }
  if (q.url === '/page') { r.writeHead(200, { 'content-type': 'text/html' }); return r.end('<html>'); }
  r.writeHead(404); return r.end();
}).listen(0, '127.0.0.1', async () => {
  const U = `http://127.0.0.1:${up.address().port}`, s = svc.start(0);
  await new Promise((f) => s.once('listening', f));
  const P = `http://127.0.0.1:${s.address().port}`, e = encodeURIComponent, H = e('Referer: https://site.test/\nUser-Agent: UA/1');

  const movie = Buffer.from(await (await fetch(`${P}/src/play?u=${e(U + '/movie.mp4')}`)).arrayBuffer());
  assert(movie.equals(file) && vodRuns === 3, `resumed at the next byte after each cut (${movie.length}, ${vodRuns})`);
  const part = await fetch(`${P}/src/play?u=${e(U + '/movie.mp4')}`, { headers: { range: 'bytes=250000-' } });
  assert(part.status === 206 && Buffer.from(await part.arrayBuffer()).equals(file.slice(250000)));

  const text = await (await fetch(`${P}/src/play?u=${e(U + '/dir/a.m3u8')}&h=${H}`)).text();
  const seg = text.split('\n').find((l) => l.startsWith('/src/play'));
  assert(text.includes(`URI="/src/play?u=${e(U + '/dir/k.key')}`) && seg, text);
  const ts = Buffer.from(await (await fetch(P + seg)).arrayBuffer());
  assert(ts[0] === 0x47 && ts.length === 188 * 4, 'segment keeps its headers and loses the image in front');
  assert.equal((await fetch(`${P}/src/play?u=${e(U + '/page')}`)).status, 502);

  const rd = (await fetch(`${P}/src/live?u=${e(U + '/live.ts')}`)).body.getReader();
  let b = Buffer.alloc(0); while (b.length < 188 * 6) b = Buffer.concat([b, (await rd.read()).value]);
  const pts = []; for (let i = 0; i < b.length; i += 188) pts.push((((b[i + 15] >> 1) << 15) | (b[i + 16] << 7) | (b[i + 17] >> 1)) / 3000);
  assert.deepEqual(pts, [1, 2, 3, 3, 4, 5], 'a cut session is spliced at its last frame, not replayed'); await rd.cancel();

  const f = await fetch(`${P}/fetch?m=POST&u=${e(U + '/echo')}&h=${e(JSON.stringify({ Referer: 'https://r/' }))}`, { method: 'POST', body: 'hi' });
  assert.deepEqual([f.headers.get('x-status'), JSON.parse(decodeURIComponent(f.headers.get('x-headers')))['x-user'], await f.json()], ['201', 'u1', { m: 'POST', ref: 'https://r/', body: 'hi' }]);
  const g = await fetch(`${P}/fetch?u=${e(U + '/go')}`, { method: 'POST' });
  assert(decodeURIComponent(g.headers.get('x-url')).endsWith('/echo'));
  assert.equal((await (await fetch(`${P}/fetch?max=64&u=${e(U + '/movie.mp4')}`, { method: 'POST' })).arrayBuffer()).byteLength, 64);

  const pr = async (x) => (await fetch(`${P}/probe?n=65536&u=${e(U + x)}`)).json();
  const hls = await pr('/master.m3u8'), mp4 = await pr('/movie.mp4');
  assert(hls.ok && hls.isHls && hls.maxHeight === 1080 && hls.declaredBps === 5000000 && hls.bps > 0, JSON.stringify(hls));
  assert(mp4.ok && mp4.totalBytes === file.length && mp4.bps > 0, JSON.stringify(mp4));
  assert(!(await pr('/page')).ok && !(await pr('/none')).ok);

  assert.equal((await fetch(`${P}/ping`, { headers: { origin: 'https://evil.test' } })).status, 403);
  assert.equal((await fetch(`${P}/ping`, { headers: { origin: 'null' } })).headers.get('access-control-allow-origin'), 'null');

  // Phones: found over UDP, paired by the code on the TV, commands out, state back, back in without a code.
  const ask = async (o) => (await fetch(`${P}/remote`, { method: 'POST', body: JSON.stringify(o) })).json();
  const me = { id: 'tv1', name: 'Samsung TV', phones: {}, now: { state: 'playing', title: 'Dune' } };
  const line = (o) => JSON.stringify(o) + '\n', wait = (ms) => new Promise((f) => setTimeout(f, ms));
  const phone = (hello) => {
    const c = net.connect(18792, '127.0.0.1'), got = []; let t = '';
    c.on('data', (d) => { t += d; const l = t.split('\n'); t = l.pop(); l.forEach((x) => got.push(JSON.parse(x))); });
    c.on('error', () => {}); c.write(line(hello));
    return { c, got, ends: new Promise((f) => c.on('close', f)) };
  };
  let st = await ask(me); assert.equal(st.port, 18792);
  const found = await new Promise((f) => { const u = dgram.createSocket('udp4'); u.on('message', (m) => { u.close(); f(JSON.parse(m)); }); u.send('ZIPTV-FIND-1', 18791, '127.0.0.1'); });
  assert.deepEqual(found, { id: 'tv1', name: 'Samsung TV', port: 18792 });
  const a = phone({ id: 'p1', name: 'Pixel\u0007' });
  st = await ask(me); assert(st.pairing && st.pairing.phone === 'Pixel' && /^\d{4}$/.test(st.pairing.code), JSON.stringify(st));
  a.c.write(line({ c: 'play' })); await wait(50); // a wrong code, not a command
  assert(a.got[1].wrong); const pend = ask(me);
  a.c.write(line({ code: st.pairing.code })); st = await pend;
  assert(!st.pairing && !st.cmds.length && st.phones.p1.token === a.got[2].token && a.got[3].now.title === 'Dune', JSON.stringify([st, a.got]));
  const pend2 = ask(me); await wait(30); a.c.write(line({ c: 'play', item: { title: 'É' } })); st = await pend2;
  assert.deepEqual(st.cmds.map((x) => x.j), [{ c: 'play', item: { title: 'É' } }]);
  const t0 = Date.now(); await ask({ ...me, errs: [{ to: st.cmds[0].from, err: 'No playlist' }] });
  assert(Date.now() - t0 < 1500 && a.got.some((x) => x.err === 'No playlist'), 'the state goes out every second');
  const token = a.got[2].token; a.c.destroy(); await wait(30);
  const again = phone({ id: 'p1', token }); await wait(50); assert(again.got[0].ok && !again.got[0].token);
  await ask({ do: 'forget' }); await again.ends;
  const nope = phone({ id: 'p1', token }); await wait(50); assert.equal(nope.got[0].need, 'code'); await ask({ do: 'cancel' }); await nope.ends;
  for (let i = 0; i < 5; i++) { const g = phone({ id: 'x' + i }); await wait(40); g.c.write(line({ code: 'nope' })); await wait(40); g.c.destroy(); await wait(20); }
  const late = phone({ id: 'x9' }); await late.ends; assert(late.got[0].end, 'hanging up after each guess does not get round the limit');
  await ask({ do: 'stop' }); const off = phone({ id: 'p1' }); await off.ends; assert(!off.got.length);

  console.log('service ok'); process.exit(0);
});
setTimeout(() => { console.error('timed out'); process.exit(1); }, 30000);
