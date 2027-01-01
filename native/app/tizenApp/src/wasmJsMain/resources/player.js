// Video and TV glue for the Kotlin app (com/ziptv/tv/TvPlayer.kt, Main.kt).
// On a Samsung TV: AVPlay, which draws on a hardware plane under the page. In a PC browser (testing): an HTML
// <video> under the canvas. The Compose canvas clears a transparent hole where the player sits.
(function () {
  'use strict';

  var av = window.webapis && window.webapis.avplay;
  if (!av) { var plane = document.getElementById('av-player'); if (plane) plane.remove(); }
  var emit = function () {};
  var video = null;
  var box = [0, 0, 0, 0];
  var fitMode = 'fit';
  var paused = false;

  function send(what, arg) { try { emit(what, arg == null ? '' : String(arg)); } catch (e) { console.error(e); } }

  // ---- AVPlay ----
  function avRect() {
    // AVPlay places the picture in the TV's 1920x1080 space, whatever the page's CSS size.
    var k = 1920 / (window.innerWidth || 1920);
    try { av.setDisplayRect(Math.round(box[0] * k), Math.round(box[1] * k), Math.round(box[2] * k), Math.round(box[3] * k)); } catch (e) { /* not open */ }
  }
  function avFit() {
    var m = fitMode === 'fill' ? 'PLAYER_DISPLAY_MODE_CROPPED_FULL' : fitMode === 'stretch' ? 'PLAYER_DISPLAY_MODE_FULL_SCREEN' : 'PLAYER_DISPLAY_MODE_LETTER_BOX';
    try { av.setDisplayMethod(m); } catch (e) { /* not open */ }
  }
  function avState() { try { return av.getState(); } catch (e) { return 'NONE'; } }
  function avClose() { try { if (avState() !== 'NONE') { av.stop(); av.close(); } } catch (e) { /* closed */ } }
  function info(t) { try { return JSON.parse(t.extra_info || '{}'); } catch (e) { return {}; } }

  function avOpen(url, startMs) {
    avClose();
    paused = false;
    try {
      av.open(url);
      av.setListener({
        onbufferingstart: function () { send('buffering', 0); },
        onbufferingprogress: function (p) { send('buffering', p); },
        onbufferingcomplete: function () { send(paused ? 'paused' : 'playing'); },
        onstreamcompleted: function () { send('ended'); },
        onerror: function (e) { send('error', errorText(e)); },
        onsubtitlechange: function (duration, text) { send('sub', text || ''); },
        oncurrentplaytime: function () {},
        onevent: function () {},
        ondrmevent: function () {},
      });
      avRect(); avFit();
      av.setTimeoutForBuffering && av.setTimeoutForBuffering(30);
      av.prepareAsync(function () {
        var go = function () { try { av.play(); send('playing'); } catch (e) { send('error', errorText(e)); } };
        if (startMs > 0) av.seekTo(Math.floor(startMs), go, go); else go();
      }, function (e) { send('error', errorText(e)); });
    } catch (e) { send('error', errorText(e)); }
  }

  function errorText(e) {
    var s = e && typeof e === 'object' ? [e.name, e.message].filter(Boolean).join(' ') : String(e || ''); // the real reason is in either
    if (/CONNECTION_FAILED|NETWORK/i.test(s)) return "Couldn't connect to the stream";
    if (/UNSUPPORTED|NOT_SUPPORTED|CODEC/i.test(s)) return "This TV can't play this stream's format";
    return "This stream won't play" + (s ? ' (' + s + ')' : '');
  }

  // ---- HTML <video> (PC browser) ----
  function vid() {
    if (video) return video;
    video = document.createElement('video');
    video.id = 'ziptv-video';
    video.style.cssText = 'position:fixed;left:0;top:0;width:0;height:0;background:#000;z-index:0;object-fit:contain';
    video.playsInline = true;
    document.body.insertBefore(video, document.body.firstChild);
    video.addEventListener('waiting', function () { send('buffering', 0); });
    video.addEventListener('playing', function () { send('playing'); });
    video.addEventListener('pause', function () { if (video.paused && !video.ended && !video.error && video.getAttribute('src')) send('paused'); } /* not stop()'s, which arrives after the next open */);
    video.addEventListener('ended', function () { send('ended'); });
    video.addEventListener('error', function () { if (video.getAttribute('src')) send('error', "This browser can't play this stream"); });
    return video;
  }
  function vidRect() {
    var v = vid();
    v.style.left = box[0] + 'px'; v.style.top = box[1] + 'px'; v.style.width = box[2] + 'px'; v.style.height = box[3] + 'px';
    v.style.objectFit = fitMode === 'fill' ? 'cover' : fitMode === 'stretch' ? 'fill' : 'contain';
  }

  window.ZiptvPlayer = {
    listen: function (f) { emit = f; },
    open: function (url, startMs) {
      if (av) { avOpen(url, startMs); return; }
      var v = vid();
      v.src = url;
      if (startMs > 0) v.addEventListener('loadedmetadata', function once() { v.removeEventListener('loadedmetadata', once); v.currentTime = startMs / 1000; });
      vidRect();
      v.play().catch(function () { /* the error event reports it */ });
    },
    toggle: function () {
      if (av) {
        var s = avState();
        if (s === 'PLAYING') { av.pause(); paused = true; send('paused'); } else if (s === 'PAUSED' || s === 'READY') { av.play(); paused = false; send('playing'); }
        return;
      }
      if (!video || !video.getAttribute('src')) return;
      if (video.paused) video.play(); else video.pause();
    },
    playing: function () { return av ? avState() === 'PLAYING' : !!video && !video.paused; },
    stop: function () {
      if (av) { avClose(); send('idle'); return; }
      if (video) { video.pause(); video.removeAttribute('src'); video.load(); }
    },
    seek: function (ms) {
      if (av) { try { av.seekTo(Math.max(0, Math.floor(ms))); } catch (e) { /* not seekable */ } return; }
      if (video) video.currentTime = ms / 1000;
    },
    position: function () {
      if (av) { try { return av.getCurrentTime() || 0; } catch (e) { return 0; } }
      return video ? video.currentTime * 1000 : 0;
    },
    duration: function () {
      if (av) { try { return av.getDuration() || 0; } catch (e) { return 0; } }
      return video && isFinite(video.duration) ? video.duration * 1000 : 0;
    },
    rect: function (x, y, w, h) { box = [x, y, w, h]; if (av) avRect(); else vidRect(); },
    fit: function (m) { fitMode = m; if (av) avFit(); else if (video) vidRect(); },
    // "id\tname" lines.
    tracks: function (type) {
      if (!av) return '';
      try {
        return av.getTotalTrackInfo().filter(function (t) { return t.type === type; }).map(function (t) {
          var x = info(t);
          var lang = x.language || x.track_lang || '';
          var name = [lang ? lang.toUpperCase() : 'Track ' + (t.index + 1), x.fourCC, x.channels ? x.channels + 'ch' : ''].filter(Boolean).join(' · ');
          return t.index + '\t' + name;
        }).join('\n');
      } catch (e) { return ''; }
    },
    select: function (type, id) {
      if (!av) return;
      try {
        if (type === 'TEXT') { av.setSilentSubtitle(id < 0); if (id < 0) return; }
        av.setSelectTrack(type, id);
      } catch (e) { /* not selectable */ }
    },
    current: function (type) {
      if (!av) return -1;
      try { var t = av.getCurrentStreamInfo().filter(function (s) { return s.type === type; })[0]; return t ? t.index : -1; } catch (e) { return -1; }
    },
    volume: function (v) {
      if (av) { try { tizen.tvaudiocontrol.setVolume(v); } catch (e) { /* no privilege */ } return; }
      if (video) video.volume = v / 100;
    },
    mute: function (on) {
      if (av) { try { tizen.tvaudiocontrol.setMute(on); } catch (e) { /* no privilege */ } return; }
      if (video) video.muted = on;
    },
    videoSize: function () {
      if (av) {
        try { var t = av.getCurrentStreamInfo().filter(function (s) { return s.type === 'VIDEO'; })[0]; var x = t ? info(t) : {}; return (x.Width || 0) + ',' + (x.Height || 0); } catch (e) { return ''; }
      }
      return video ? video.videoWidth + ',' + video.videoHeight : '';
    },
  };

  // ---- TV glue ----
  var backHandler = function () { return false; };
  var hiddenHandler = function () {};
  var isTizen = typeof tizen !== 'undefined';

  // Media keys only reach the page once registered; D-pad, OK and Back always do.
  if (isTizen) {
    ['MediaPlayPause', 'MediaPlay', 'MediaPause', 'MediaStop', 'MediaFastForward', 'MediaRewind', 'ChannelUp', 'ChannelDown'].forEach(function (k) {
      try { tizen.tvinputdevice.registerKey(k); } catch (e) { /* not on this model */ }
    });
  }

  // Tizen key codes -> what Compose understands (KeyboardEvent.key).
  var MEDIA = { 427: 'PageUp', 428: 'PageDown' };

  var P = window.ZiptvPlayer;
  function skip(ms) { return function () { var d = P.duration(); if (d > 0) P.seek(Math.max(0, Math.min(d - 1000, P.position() + ms))); }; }
  var PLAYER_KEYS = { 10252: P.toggle, 415: function () { if (!P.playing()) P.toggle(); }, 19: function () { if (P.playing()) P.toggle(); },
    413: function () { backHandler(); }, 417: skip(10000), 412: skip(-10000) };

  // Compose reads keys from its canvas (inside #compose's shadow root): it needs the focus, at start and on return.
  function canvas() {
    var host = document.getElementById('compose');
    var all = host ? host.querySelectorAll('*') : [];
    for (var i = 0; i < all.length; i++) if (all[i].shadowRoot) return all[i].shadowRoot.querySelector('canvas');
    return null;
  }
  function focusCanvas() { var c = canvas(); if (c) c.focus(); return !!c; }
  var boot = setInterval(function () { if (focusCanvas()) clearInterval(boot); }, 100);
  window.addEventListener('focus', focusCanvas);

  function typing() {
    var a = document.activeElement;
    while (a && a.shadowRoot && a.shadowRoot.activeElement) a = a.shadowRoot.activeElement;
    return !!a && /^(INPUT|TEXTAREA)$/.test(a.tagName);
  }
  function arrow(dir) { try { arrowHandler(dir); } catch (err) { console.error(err); } }

  window.addEventListener('keydown', function (e) {
    // A text field that closes takes the page's focus with it: hand this key to the app instead of losing it.
    if (document.activeElement === document.body && e.isTrusted && focusCanvas()) {
      e.preventDefault(); e.stopImmediatePropagation();
      canvas().dispatchEvent(new KeyboardEvent('keydown', { key: e.key, code: e.code, keyCode: e.keyCode, which: e.keyCode, bubbles: true, cancelable: true, composed: true }));
      return;
    }
    if (e.keyCode === 10009 || e.key === 'Escape' || e.key === 'XF86Back') {
      e.preventDefault(); e.stopImmediatePropagation();
      var handled = false;
      try { handled = backHandler(); } catch (err) { console.error(err); }
      if (!handled && isTizen) { try { tizen.application.getCurrentApplication().exit(); } catch (err) { /* keep running */ } }
      return;
    }
    // In a text field Compose keeps Up and Down for the cursor; the app's fields are one line, so they leave it.
    // 65376/65385: Done and Cancel on the TV's on-screen keyboard.
    if (typing()) {
      if (e.keyCode === 38 || e.keyCode === 40) { e.preventDefault(); e.stopImmediatePropagation(); arrow(e.keyCode === 38 ? 0 : 1); return; }
      if (e.keyCode === 65376 || e.keyCode === 65385) { e.preventDefault(); e.stopImmediatePropagation(); if (e.keyCode === 65376) arrow(1); return; }
    }
    // Play, pause and seek act on the player whatever has the focus.
    var act = PLAYER_KEYS[e.keyCode];
    if (act) { e.preventDefault(); e.stopImmediatePropagation(); act(); return; }
    var k = MEDIA[e.keyCode];
    if (k && e.isTrusted) {
      e.preventDefault(); e.stopImmediatePropagation();
      (document.activeElement || document.body).dispatchEvent(new KeyboardEvent('keydown', { key: k, code: k, bubbles: true, cancelable: true }));
      (document.activeElement || document.body).dispatchEvent(new KeyboardEvent('keyup', { key: k, code: k, bubbles: true, cancelable: true }));
    }
  }, true);
  // Bubble phase, after Compose: it prevents the default of every key it used.
  var arrowHandler = function () { return false; };
  window.addEventListener('keydown', function (e) {
    var dir = e.keyCode >= 37 && e.keyCode <= 40 ? { 38: 0, 40: 1, 37: 2, 39: 3 }[e.keyCode] : -1;
    if (dir < 0 || e.defaultPrevented) return;
    e.preventDefault();
    arrow(dir);
  });
  window.addEventListener('keyup', function (e) {
    if (e.keyCode === 10009 || e.key === 'Escape' || e.key === 'XF86Back' || (MEDIA[e.keyCode] && e.isTrusted)) { e.preventDefault(); e.stopImmediatePropagation(); }
  }, true);

  // Leaving the app (Home, another source): stop the stream, AVPlay can't keep its plane in the background.
  document.addEventListener('visibilitychange', function () {
    try { hiddenHandler(document.hidden); } catch (err) { console.error(err); }
    if (!document.hidden) focusCanvas();
  });

  window.ZiptvTv = {
    onBack: function (f) { backHandler = f; },
    onArrow: function (f) { arrowHandler = f; },
    onHidden: function (f) { hiddenHandler = f; },
    model: function () {
      try {
        var m = webapis.productinfo;
        return ['Samsung ' + m.getRealModel(), 'Tizen ' + tizen.systeminfo.getCapability('http://tizen.org/feature/platform.version'),
          m.isUdPanelSupported && m.isUdPanelSupported() ? 'UHD panel' : ''].filter(Boolean).join(' · ');
      } catch (e) { return navigator.userAgent; }
    },
    openUrl: function (url) {
      if (isTizen) {
        try {
          tizen.application.launchAppControl(new tizen.ApplicationControl('http://tizen.org/appcontrol/operation/view', url), null, function () {}, function () {});
          return true;
        } catch (e) { return false; }
      }
      return !!window.open(url, '_blank');
    },
  };
})();
