// The TV app's network, for the page (host.js) and its worker (core-worker.js).
(function () {
  'use strict';
  // Tizen: the background service can be (re)started. Only the page has the tizen API; it tells the worker.
  if (self.ZIPTV_TV === undefined) self.ZIPTV_TV = typeof tizen !== 'undefined';

  function friendly(e) {
    if (e && e.name === 'AbortError') return 'The server took too long to answer';
    return navigator.onLine === false ? 'No internet connection' : "Couldn't connect to the server";
  }

  // The app's background service (service/service.js): sends any header, reads any site's answer. Requests go
  // through it; without it (not started, or a PC browser) they go straight from the page, as far as CORS lets them.
  var SERVICE = 'http://127.0.0.1:47620';
  // 6 connections per address is the browser's limit, so images and data have their own (service.js PORTS).
  var IMAGES = 'http://127.0.0.1:47621';
  var turn = 0;
  function dataPort() { turn = (turn + 1) % 4; return 'http://127.0.0.1:' + (47622 + turn); }
  var service = false;
  function launchService() {
    if (typeof tizen === 'undefined') return; // the worker: the page starts it
    try {
      var pkg = tizen.application.getCurrentApplication().appInfo.packageId;
      tizen.application.launchAppControl(new tizen.ApplicationControl('http://tizen.org/appcontrol/operation/service'), pkg + '.service',
        function () {}, function (e) { console.error('service: ' + (e && e.message)); });
    } catch (e) { /* a PC browser */ }
  }
  function ping() {
    return fetch(SERVICE + '/ping').then(function (r) { service = r.ok; return r.ok; }, function () { service = false; return false; });
  }
  /** Starts the service if it isn't running and waits for it, up to ms. */
  function ensureService(ms) {
    return ping().then(function (up) {
      if (up || !self.ZIPTV_TV) return up;
      launchService();
      var until = Date.now() + ms;
      var again = function () {
        return new Promise(function (r) { setTimeout(r, 150); }).then(ping).then(function (ok) { return ok || Date.now() > until ? ok : again(); });
      };
      return again();
    });
  }
  function q(o) { return Object.keys(o).map(function (k) { return k + '=' + encodeURIComponent(o[k]); }).join('&'); }

  function httpFetch(method, url, headersJson, body, timeoutMs, max) {
    var direct = function () { return pageFetch(method, url, headersJson, body, timeoutMs, max); };
    if (!service || url.indexOf('http') !== 0) return direct();
    var ms = timeoutMs || 30000;
    var go = function () {
      return fetch(dataPort() + '/fetch?' + q({ m: method, u: url, h: headersJson || '{}', ms: ms, max: max || 0 }), { method: 'POST', body: body || undefined });
    };
    return go().catch(function () { return ensureService(3000).then(function (up) { if (!up) throw 0; return go(); }); }).then(function (r) {
      var status = +r.headers.get('x-status');
      if (!status) {
        return r.text().then(function (why) {
          if (/CERT|SSL|TLS|self.signed/i.test(why)) return direct(); // the TV's Node has older certificates than its browser
          throw why === 'timeout' ? 'The server took too long to answer' : friendly(null);
        });
      }
      var headers = decodeURIComponent(r.headers.get('x-headers') || '%7B%7D');
      return r.arrayBuffer().then(function (buf) {
        return { status: status, contentType: JSON.parse(headers)['content-type'] || '', body: new Uint8Array(buf), url: decodeURIComponent(r.headers.get('x-url') || ''), headers: headers };
      });
    }, direct);
  }

  /** At most max bytes of the answer (0 = all), then hang up: link checks must not download the film. */
  function readBody(r, max, ctl) {
    if (!max || !r.body) return r.arrayBuffer().then(function (b) { return new Uint8Array(b); });
    var rd = r.body.getReader(), parts = [], n = 0;
    var step = function () {
      return rd.read().then(function (c) {
        if (!c.done) { parts.push(c.value); n += c.value.length; if (n < max) return step(); }
        var out = new Uint8Array(Math.min(n, max)), at = 0;
        parts.forEach(function (p) { p = p.subarray(0, out.length - at); out.set(p, at); at += p.length; });
        if (!c.done) ctl.abort();
        return out;
      });
    };
    return step();
  }

  function pageFetch(method, url, headersJson, body, timeoutMs, max) {
    var ctl = new AbortController();
    var t = setTimeout(function () { ctl.abort(); }, timeoutMs || 30000);
    var headers = {};
    try { headers = JSON.parse(headersJson || '{}'); } catch (e) { /* none */ }
    return fetch(url, { method: method, headers: headers, body: body || undefined, signal: ctl.signal, credentials: 'omit', redirect: 'follow' })
      .then(function (r) {
        return readBody(r, max, ctl).then(function (buf) {
          clearTimeout(t);
          var h = {}; r.headers.forEach(function (v, k) { h[k] = v; });
          return { status: r.status, contentType: h['content-type'] || '', body: buf, url: r.url, headers: JSON.stringify(h) };
        });
      })
      .catch(function (e) { clearTimeout(t); throw friendly(e); });
  }


  self.ZiptvNet = {
    fetch: httpFetch, ensureService: ensureService, query: q,
    up: function () { return service; }, SERVICE: SERVICE, IMAGES: IMAGES, PHONES: 'http://127.0.0.1:47626',
  };
})();
