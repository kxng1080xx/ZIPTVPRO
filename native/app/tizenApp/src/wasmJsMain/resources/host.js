// Samsung TV (Tizen) host: what the core (ziptv_core.wasm, native/core/src/web.rs) and the Kotlin/Wasm app
// need from the page, then the boot: files from IndexedDB -> core -> app.
// Plain ES2017, no modules: Tizen 6+ WebViews run it as is.
(function () {
  'use strict';

  // ---- Files: one in-memory map shared by the core (Rust) and the app (Kotlin java.io.File stand-in),
  // loaded from IndexedDB before anything starts and written back shortly after each change. ----
  var files = new Map(); // path -> Uint8Array
  var times = new Map(); // path -> last write (ms)
  var dirty = new Set();
  var db = null;
  var flushTimer = 0;

  function openDb() {
    return new Promise(function (resolve) {
      var req;
      try { req = indexedDB.open('ziptv', 1); } catch (e) { resolve(null); return; }
      req.onupgradeneeded = function () { req.result.createObjectStore('files'); };
      req.onsuccess = function () { resolve(req.result); };
      req.onerror = function () { resolve(null); };
    });
  }

  function loadAll() {
    return new Promise(function (resolve) {
      if (!db) { resolve(); return; }
      var tx = db.transaction('files', 'readonly'), store = tx.objectStore('files');
      var keys = store.getAllKeys();
      keys.onsuccess = function () {
        keys.result.forEach(function (k) {
          if (/(^|\/)catalog-\d+\.json$/.test(k)) return; // tens of MB, and only the worker reads it
          var req = store.get(k);
          req.onsuccess = function () {
            var v = req.result;
            files.set(k, new Uint8Array(v && v.d ? v.d : v));
            times.set(k, v && v.t || 0);
          };
        });
      };
      tx.oncomplete = tx.onerror = tx.onabort = function () { resolve(); };
    });
  }

  function scheduleFlush() {
    if (flushTimer) return;
    flushTimer = setTimeout(flush, 800);
  }

  function flush() {
    flushTimer = 0;
    if (!db || dirty.size === 0) return;
    var tx = db.transaction('files', 'readwrite');
    var store = tx.objectStore('files');
    dirty.forEach(function (p) {
      var v = files.get(p);
      if (v === undefined) store.delete(p); else store.put({ d: v, t: times.get(p) || 0 }, p);
    });
    dirty.clear();
  }

  // The TV can kill the app at any time: write what's pending when it goes to the background.
  document.addEventListener('visibilitychange', function () { if (document.hidden) flush(); });
  window.addEventListener('pagehide', flush);

  var norm = function (p) { return String(p).replace(/\\/g, '/').replace(/\/+/g, '/').replace(/\/$/, ''); };

  var net = window.ZiptvNet, SERVICE = net.SERVICE, q = net.query, ensureService = net.ensureService;
  var bps = 0;

  // Bytes cross to Kotlin/Wasm as latin1 strings (one char per byte): far cheaper than element by element.
  function toLatin1(u8) {
    var s = '', CH = 0x8000;
    for (var i = 0; i < u8.length; i += CH) s += String.fromCharCode.apply(null, u8.subarray(i, i + CH));
    return s;
  }
  function fromLatin1(s) {
    var u = new Uint8Array(s.length);
    for (var i = 0; i < s.length; i++) u[i] = s.charCodeAt(i);
    return u;
  }
  function put(p, u8) { p = norm(p); files.set(p, u8); times.set(p, Date.now()); dirty.add(p); scheduleFlush(); }

  var callbacks = null; // set by the Kotlin app (Core.kt)

  window.ZiptvHost = {
    fetch: function (method, url, headersJson, body, timeoutMs) { return net.fetch(method, url, headersJson, body, timeoutMs, 0); },
    // What the apps ask their LAN server: its port (0 = none), the download speed, and whether a link is alive.
    port: function () { return net.up() ? 47620 : 0; },
    throughput: function () { return bps; },
    probe: function (url, headers, bytes, ms) {
      // Without the service nothing can check a link: "alive, speed unknown" leaves it to the player.
      var unknown = '{"ok":true,"bps":0,"totalBytes":0,"isHls":false,"maxHeight":0,"declaredBps":0}';
      var go = function () { return fetch(SERVICE + '/probe?' + q({ u: url, h: headers, n: bytes, ms: ms })).then(function (r) { return r.text(); }); };
      if (!net.up()) return Promise.resolve(unknown);
      return go().catch(function () { return ensureService(3000).then(function (up) { return up ? go() : unknown; }); }).catch(function () { return unknown; });
    },
    // The phone link (service.js /remote). '' = no service to ask.
    remote: function (body) {
      return fetch(net.PHONES + '/remote', { method: 'POST', body: body }).then(function (r) { return r.ok ? r.text() : ''; })
        .catch(function () { return ensureService(3000).then(function () { return ''; }); });
    },
    image: function (url, ua) { return net.up() && /^https?:/i.test(url) && url.indexOf('http://127.0.0.1') !== 0 ? net.IMAGES + '/img?' + q({ u: url, ua: ua }) : url; },
    sleep: function (ms) { return new Promise(function (r) { setTimeout(r, ms); }); },
    vfsRead: function (p) { return files.get(norm(p)); },
    vfsWrite: function (p, bytes) { put(p, new Uint8Array(bytes)); },
    vfsRemove: function (p) { p = norm(p); files.delete(p); times.delete(p); dirty.add(p); scheduleFlush(); },
    vfsReadText: function (p) { var v = files.get(norm(p)); return v === undefined ? null : toLatin1(v); },
    vfsWriteText: function (p, s) { put(p, fromLatin1(s)); },
    vfsTime: function (p) { return times.get(norm(p)) || 0; },
    vfsRename: function (a, b) { a = norm(a); b = norm(b); var v = files.get(a); if (v === undefined) return false; put(b, v); files.delete(a); times.delete(a); dirty.add(a); return true; },
    vfsExists: function (p) { p = norm(p); if (files.has(p)) return true; var d = p + '/'; for (var k of files.keys()) if (k.indexOf(d) === 0) return true; return false; },
    vfsIsFile: function (p) { return files.has(norm(p)); },
    vfsSize: function (p) { var v = files.get(norm(p)); return v ? v.length : 0; },
    // Direct children of a folder, one name per line.
    vfsList: function (p) {
      var d = norm(p) + '/', out = new Set();
      for (var k of files.keys()) if (k.indexOf(d) === 0) out.add(k.slice(d.length).split('/')[0]);
      return Array.from(out).join('\n');
    },
    flush: flush,
    // The app's HTTP (Kotlin): body in and out as latin1.
    fetchText: function (method, url, headersJson, body, timeoutMs, max) {
      return net.fetch(method, url, headersJson, body == null ? null : fromLatin1(body), timeoutMs, max).then(function (r) {
        r.text = toLatin1(r.body); r.body = null; return r;
      });
    },
    setCallbacks: function (f) { callbacks = f; },
    callback: function (id, method, args) { return callbacks ? callbacks(id, method, args) : 'null'; },
  };

  // ---- The playlist's catalog (the core's Provider) lives in a worker (core-worker.js): reading, refreshing and
  // searching tens of thousands of titles takes the TV seconds, and here it would stop the picture and the remote. ----
  var worker = null, deaths = 0, calls = new Map(), nextCall = 1;
  var providers = new Map(); // handle -> { args, path of its saved catalog }: put back if the worker dies

  function startWorker() {
    worker = new Worker('core-worker.js');
    worker.postMessage({ tv: window.ZIPTV_TV });
    worker.onmessage = function (e) {
      var m = e.data;
      if (m.cb) { window.ZiptvHost.callback(m.cb[0], m.cb[1], m.cb[2]); return; }
      if (m.dead) { workerDied(m.dead); return; }
      if (m.urls !== undefined) window.ZiptvCore.provider_set_urls(m.handle, m.urls || '{}');
      var done = calls.get(m.id); calls.delete(m.id);
      if (done) done(m.parts);
    };
    worker.onerror = function (e) { workerDied(e.message); };
  }
  function workerDied(why) {
    console.error('catalog worker: ' + why);
    worker.terminate();
    var lost = calls; calls = new Map();
    startWorker();
    if (++deaths < 5) providers.forEach(function (p, handle) { // not forever, if it dies on this catalog
      worker.postMessage({ create: handle, args: p.args });
      if (p.path) worker.postMessage({ id: 0, handle: handle, method: 'Provider.load', args: JSON.stringify([p.path]) });
    });
    lost.forEach(function (done) { done([JSON.stringify({ err: { kind: 'Storage', message: 'The TV ran out of memory' } })]); });
  }
  window.ZiptvRemote = {
    create: function (handle, args) { if (!worker) startWorker(); providers.set(handle, { args: args, path: null }); worker.postMessage({ create: handle, args: args }); },
    free: function (handle) { providers.delete(handle); worker.postMessage({ free: handle }); },
    /** The reply's JSON; a long list comes as [envelope, part, part, ...], so the app can read it between frames. */
    call: function (handle, method, args) {
      var p = providers.get(handle);
      if (p && (method === 'Provider.load' || method === 'Provider.save')) p.path = JSON.parse(args)[0];
      return new Promise(function (resolve) { var id = nextCall++; calls.set(id, resolve); worker.postMessage({ id: id, handle: handle, method: method, args: args }); });
    },
  };

  // ---- Boot ----
  function load(src) {
    return new Promise(function (resolve, reject) {
      var s = document.createElement('script');
      s.src = src; s.onload = resolve; s.onerror = function () { reject(new Error('could not load ' + src)); };
      document.head.appendChild(s);
    });
  }

  // Same time: a cold start of the service takes a moment. The app starts without it if it doesn't come up.
  var up = ensureService(5000);
  setInterval(function () {
    if (!net.up()) return;
    fetch(SERVICE + '/bps').then(function (r) { return r.json(); }).then(function (o) { bps = o.bps; }, function () { bps = 0; ensureService(3000); });
  }, 3000);

  openDb()
    .then(function (d) { db = d; return loadAll(); })
    .then(function () { return up; })
    .then(function () { return load('ziptv_core.js'); })
    .then(function () { return wasm_bindgen({ module_or_path: 'ziptv_core_bg.wasm' }); })
    .then(function () { window.ZiptvCore = wasm_bindgen; return load('app.js'); })
    .catch(function (e) {
      document.body.innerHTML = '<p style="color:#fff;font:24px sans-serif;padding:40px">ZIPTV could not start: ' + (e && e.message || e) + '</p>';
    });
})();
