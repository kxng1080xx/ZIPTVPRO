// The playlist catalog's own copy of the core (see host.js ZiptvRemote): Provider calls run here, off the page's thread.
// Messages in: {tv} | {create, args} | {free} | {id, handle, method, args}. Out: {id, parts, handle, urls?} | {cb} | {dead}.
'use strict';
var ready = null, handles = new Map(), files = new Map(), logos = null, hasLogos = new Set();
// Saved under the page's spelling of the path (host.js norm).
function norm(p) { return String(p).replace(/\\/g, '/').replace(/\/+/g, '/').replace(/\/$/, ''); }
var PART = 250; // list items per part: a few ms of reading each on a TV

function store(mode, f) {
  return new Promise(function (resolve, reject) {
    var open = indexedDB.open('ziptv', 1);
    open.onupgradeneeded = function () { open.result.createObjectStore('files'); };
    open.onerror = function () { reject(open.error); };
    open.onsuccess = function () {
      var tx = open.result.transaction('files', mode), r = f(tx.objectStore('files'));
      tx.oncomplete = function () { open.result.close(); resolve(r.result); };
      tx.onerror = tx.onabort = function () { open.result.close(); reject(tx.error); };
    };
  });
}

self.ZiptvHost = {
  fetch: function (method, url, headers, body, ms) { return ZiptvNet.fetch(method, url, headers, body, ms, 0); },
  sleep: function (ms) { return new Promise(function (r) { setTimeout(r, ms); }); },
  // The core reads files synchronously: what it will read is put here first (run()), what it writes is stored after.
  vfsRead: function (p) { return files.get(p); },
  vfsWrite: function (p, bytes) { files.set(p, new Uint8Array(bytes)); },
  vfsRemove: function (p) { files.delete(p); },
  callback: function (id, method, args) { postMessage({ cb: [id, method, args] }); return 'null'; },
};

function boot(tv) {
  self.ZIPTV_TV = tv;
  importScripts('net.js', 'ziptv_core.js');
  return Promise.all([wasm_bindgen({ module_or_path: 'ziptv_core_bg.wasm' }), ZiptvNet.ensureService(3000)]);
}

/** Logos for channels that have none: only a refresh uses them, so nothing waits for them before. */
function withLogos(h) {
  logos = logos || fetch('channel-logos.json').then(function (r) { return r.text(); });
  return logos.then(function (t) { wasm_bindgen.core_call(h, 'Provider.set_logo_index', JSON.stringify([t])); hasLogos.add(h); }).catch(function () { logos = null; });
}

var ASYNC = ['sync', 'login', 'epg', 'episodes', 'fetch_categories'];
async function run(m) {
  var h = handles.get(m.handle), name = m.method.slice('Provider.'.length), path = null, reply;
  if (h === undefined) throw new Error('no provider ' + m.handle);
  if (m.args === '[null]' && (name === 'channels' || name === 'movies' || name === 'series')) {
    var list = wasm_bindgen.whole_list(h, name), got = ['{"ok":null}'], part;
    while ((part = list.next(PART)) !== undefined) {
      got.push(part);
      if (got.length % 4 === 0) await ZiptvHost.sleep(0); // lets a waiting call go first
    }
    list.free();
    return postMessage({ id: m.id, handle: m.handle, parts: got });
  }
  if (name === 'load') {
    path = JSON.parse(m.args)[0];
    var saved = await store('readonly', function (s) { return s.get(norm(path)); });
    if (saved) files.set(path, saved.d || saved);
  }
  if (name === 'sync' && !hasLogos.has(h)) await withLogos(h);
  reply = ASYNC.indexOf(name) >= 0 ? await wasm_bindgen.core_call_async(h, m.method, m.args) : wasm_bindgen.core_call(h, m.method, m.args);
  if (path) files.delete(path);
  if (name === 'save') {
    path = JSON.parse(m.args)[0];
    var bytes = files.get(path); files.delete(path);
    if (bytes) await store('readwrite', function (s) { return s.put({ d: bytes, t: Date.now() }, norm(path)); });
  }
  var out = { id: m.id, handle: m.handle, parts: [reply] };
  if (name === 'load' || name === 'sync') out.urls = wasm_bindgen.provider_urls(h);
  if (reply.length > 60000 && reply.indexOf('{"ok":[') === 0) {
    var all = JSON.parse(reply).ok;
    out.parts = ['{"ok":null}'];
    for (var i = 0; i < all.length; i += PART) out.parts.push(JSON.stringify(all.slice(i, i + PART)));
  }
  postMessage(out);
}

// A Rust panic or a full memory leaves the core unusable: the page starts a new worker.
function dead(e) { postMessage({ dead: String(e && (e.message || e.reason && (e.reason.message || e.reason)) || e) }); }
self.addEventListener('error', dead);
self.addEventListener('unhandledrejection', dead);

onmessage = function (e) {
  var m = e.data;
  if ('tv' in m) { ready = boot(m.tv); return; }
  ready.then(function () {
    if ('create' in m) handles.set(m.create, JSON.parse(wasm_bindgen.core_new('Provider', m.args)).ok);
    else if ('free' in m) { wasm_bindgen.core_free(handles.get(m.free)); handles.delete(m.free); }
    else return run(m).catch(function (err) {
      if (err instanceof WebAssembly.RuntimeError || err instanceof RangeError) return dead(err);
      postMessage({ id: m.id, handle: m.handle, parts: [JSON.stringify({ err: { kind: 'Storage', message: String(err && err.message || err) } })] });
    });
  });
};
