/* The PC's TV page: app.js, app.css, web.css and mkv.js are /play's (native/sync-tv-page.mjs copies them here).
   This file is the PC's half: what app.js asks this server for (backend.js is /play's half). */
(function () {
  var enc = encodeURIComponent;
  // Browsers that open MKV through mkv.js (app.js REMUX) read it through this PC; everything else streams straight
  // from the provider (?direct=1: the server 302s there, a <video> needs no CORS).
  var remux = !/Tizen|Web0S|webOS|SMART-TV|SmartTV|NetCast|BRAVIA|AFT/i.test(navigator.userAgent) && !!(window.ManagedMediaSource || window.MediaSource);
  window.PLAY = {
    base: '/tv/',
    record: true,
    api: function (p, body) {
      return fetch('/api/tv/' + p, body ? { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) } : undefined)
        .then(function (r) { return r.json(); });
    },
    live: function (id, ext) { return '/cast/live/' + enc(id) + '.' + ext; },
    vod: function (kind, id, ext) { return '/cast/' + kind + '/' + enc(id) + '.' + ext + (remux && /^mkv$/i.test(ext || '') ? '' : '?direct=1'); },
    liveError: function () { return Promise.resolve('This channel isn\'t playing right now'); },
  };
})();
