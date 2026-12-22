/* Watch Together on /play: the app's rooms (WatchTogether.kt) with the same /api/watch protocol, so a browser and the
   apps join each other. Only the room's state goes through Cloudflare; everyone's video comes straight from its host.
   Host: sends position/pause on change + every 3 s. Guests: poll (1 s, 2 s in the lobby), follow pause/play, and seek
   only when more than 2 s off. Times are the server's clock (offset), never this device's.
   Runs after app.js and uses its globals (video, vodItem, srcs, attempt, showMenu...). */
'use strict';
(function () {
  ICONS.groups = 'M16 11c1.66 0 2.99-1.34 2.99-3S17.66 5 16 5c-1.66 0-3 1.34-3 3s1.34 3 3 3zm-8 0c1.66 0 2.99-1.34 2.99-3S9.66 5 8 5C6.34 5 5 6.34 5 8s1.34 3 3 3zm0 2c-2.33 0-7 1.17-7 3.5V19h14v-2.5c0-2.33-4.67-3.5-7-3.5zm8 0c-.29 0-.62.02-.97.05 1.16.84 1.97 1.97 1.97 3.45V19h6v-2.5c0-2.33-4.67-3.5-7-3.5z';
  var room = null; // { code, host, state, guests, item, offset, sent, settle, held }
  var bar = document.body.appendChild(h('<div id="room" class="hidden" aria-live="polite"></div>'));
  var WHY = { not_found: "That code isn't valid. Check it and try again.", subscription_mismatch: "Can't join: that room is on a different provider." };
  var call = (action, body) => PLAY.watch.call(action, body);
  var ready = () => !!srcs && srcs.playing > 0 && srcs.playing === attempt; // this copy has shown a picture (not between two sources)

  function who() {
    var n = room.guests;
    if (room.host) return room.state === 'lobby' ? (n ? n + ' joined' : 'Waiting for guests…') : n + ' watching with you';
    return room.state === 'lobby' ? 'Waiting for the host to start…' : 'Following the host';
  }
  function paint() {
    bar.classList.toggle('hidden', !room);
    if (!room) { bar.innerHTML = ''; bar.dataset.k = ''; return; }
    var k = room.code + room.host + room.state;
    if (bar.dataset.k !== k) { // rebuilt only when its buttons change, so one that has the focus keeps it
      bar.dataset.k = k;
      bar.innerHTML = `${ic('groups')}<div class="c"><div class="lm muted">WATCH TOGETHER${room.host ? ' · share this code' : ''}</div><b>${esc(room.code)}</b><span class="bm"></span></div>`;
      if (room.host && room.state === 'lobby') bar.appendChild(pillButton('play', 'Start', true, begin));
      bar.appendChild(pillButton('close', room.host ? 'End' : 'Leave', false, leave));
    }
    $('.bm', bar).textContent = who();
    if ($('#osd').dataset.menu === 'wt') $('#osd .os').textContent = who();
    quiet();
  }
  // Once the film runs, the bar comes and goes with the player's controls.
  function quiet() { bar.classList.toggle('quiet', !!room && room.state === 'playing' && playerFull() && $('#osd').classList.contains('off')); }
  new MutationObserver(quiet).observe($('#osd'), { attributes: true, attributeFilter: ['class'] });
  new MutationObserver(quiet).observe(player, { attributes: true, attributeFilter: ['class'] });

  function enter(r) { room = Object.assign({ guests: 0, offset: null, sent: null, settle: 0, item: null }, r); paint(); loop(room); }
  function over(msg) { room = null; if ($('#osd').dataset.menu === 'wt') showOsd(); paint(); if (msg) toast(msg); }
  /* The host's End closes the room for everyone; a guest's Leave only leaves. The video goes on. */
  function leave() {
    if (!room) return;
    if (room.host) PLAY.watch.end(room.code).catch(() => {});
    over();
  }

  /* Host a room for what [play] starts (a page's button), or for what's playing now. */
  function host(play) {
    leave();
    if (play) play();
    var item = vodItem;
    if (!item) return;
    call('create', { content: { type: item.kind, streamId: item.id, ext: item.ext || '', name: item.title, logo: item.image || '' } }).then(r => {
      if (!r.code) return toast(r.error || "Couldn't start Watch Together");
      if (vodItem !== item) return PLAY.watch.end(r.code).catch(() => {}); // closed meanwhile
      enter({ code: r.code, host: true, state: 'lobby', item: item });
      if (ready()) hold();
    }).catch(() => toast("Couldn't start Watch Together"));
  }
  // The lobby waits on the first picture. The menu puts a remote's focus on Start.
  function hold() {
    if (!room || !room.host || room.state !== 'lobby' || room.held) return;
    room.held = true; video.pause(); menu();
  }
  video.addEventListener('playing', () => setTimeout(hold, 0)); // after app.js has marked this copy as playing
  function begin() {
    if (!room || !room.host) return;
    room.state = 'playing';
    var p = video.play(); if (p && p.catch) p.catch(() => {});
    push(true); paint();
    if ($('#osd').dataset.menu === 'wt') showControls('play');
  }
  function push(start) {
    if (!room || !room.host || room.state !== 'playing' || (!start && !ready())) return;
    var pos = video.currentTime || 0, now = Date.now(), s = room.sent;
    if (s && !start && Math.abs(pos - (s.paused ? s.pos : s.pos + (now - s.at) / 1000)) <= 1 && s.paused === video.paused && now - s.at < 3000) return;
    var paused = start ? false : video.paused;
    room.sent = { pos: pos, paused: paused, at: now };
    call('update', Object.assign({ code: room.code, position: pos, paused: paused }, start ? { state: 'playing' } : {})).catch(() => {});
  }
  ['pause', 'play', 'seeked'].forEach(e => video.addEventListener(e, () => push()));

  function join(code) {
    return call('join', { code: code }).then(s => {
      if (s.error) return WHY[s.error] || s.error;
      leave();
      enter({ code: s.code, host: false, state: 'lobby' });
      absorb(s);
      return null;
    }, () => "Couldn't reach ZIPTV");
  }
  function absorb(s) {
    var off = Date.parse(s.server_now) - Date.now(), was = room.state;
    if (!isNaN(off)) room.offset = room.offset == null ? off : room.offset * 0.8 + off * 0.2;
    room.guests = (s.guests || []).length;
    if (room.host) return paint();
    if (s.state === 'ended') { stopPlayer(); return over('The host ended the room'); }
    room.state = s.state;
    if (s.state === 'playing' && was !== 'playing') watchAlong(s); else if (s.state === 'playing') follow(s);
    paint();
  }
  function watchAlong(s) {
    var c = s.content, movie = c.type === 'movie', ext = /^ext:tt\d+/.exec(c.streamId);
    if (popOpen()) closePop();
    // Opened like Continue Watching does; ids are the provider's (same provider) or "ext:<imdb>…", as in the app.
    playProgress({ kind: movie ? 'Movie' : 'Series', stream_id: c.streamId, extension: c.ext, title: c.name, subtitle: 'Watch together', image: c.logo || null,
      key: (movie ? 'movie:' : 'episode:') + c.streamId, series_id: !movie && ext ? ext[0] : null, position_ms: Math.round(expected(s) * 1000) });
    room.item = vodItem;
    room.settle = Date.now() + 6000; // let it open first
  }
  function expected(s) { return s.paused ? s.position : s.position + Math.max(0, Date.now() + (room.offset || 0) - Date.parse(s.host_updated_at)) / 1000; }
  function follow(s) {
    if (!ready() || !video.duration) return;
    if (s.paused && !video.paused) video.pause();
    else if (!s.paused && video.paused && !video.ended) {
      var p = video.play();
      // Started by the host, not by a press here: some browsers only allow that without sound.
      if (p && p.catch) p.catch(e => { if (e.name === 'NotAllowedError' && !video.muted) { video.muted = true; toast('Your browser muted it: press Unmute for sound'); video.play().catch(() => {}); } });
    }
    if (Date.now() < room.settle) return;
    var at = Math.min(expected(s), video.duration - 1);
    if (Math.abs(video.currentTime - at) > 2) { video.currentTime = at; room.settle = Date.now() + 4000; }
  }
  function loop(r) {
    setTimeout(() => {
      if (room !== r) return;
      // Closed the player, or went on to another title: the room was for that one.
      if (r.item && vodItem !== r.item) return leave();
      push();
      call('poll', { code: r.code }).then(s => {
        if (room !== r) return;
        if (s.error === 'not_found') { if (!r.host) stopPlayer(); return over(r.host ? 'The room has closed' : 'The host ended the room'); }
        if (!s.error) absorb(s);
      }).catch(() => {}).then(() => loop(r)); // offline: try again
    }, r.state === 'playing' ? 1000 : 2000);
  }
  // A closed tab can't send any more: tell the guests.
  window.addEventListener('pagehide', () => { if (room && room.host) leave(); });

  /* The player's button: start a room, or this one's choices (a remote can't reach the bar while the player is up). */
  function menu() {
    if (!room) return host();
    showMenu('Watch together · ' + room.code, 'wt', (add, note) => {
      note(who());
      if (room.host && room.state === 'lobby') add('Start', true, () => { begin(); return false; });
      add(room.host ? 'End the room' : 'Leave the room', false, leave);
    });
  }
  function joinDialog(from) {
    var w = h(`<div class="dlg-bg"><div class="dlg"><div class="tl">Watch together</div>
      <div class="bm muted">Enter your friend's room code. To start a room, press Watch together on a movie or series.</div>
      <div class="new"><input class="field room f nr" placeholder="Room code" aria-label="Room code" maxlength="4" autocapitalize="characters" autocomplete="off" spellcheck="false"></div>
      <span class="err bm muted" aria-live="polite"></span></div></div>`);
    var input = $('input', w), err = $('.err', w), busy = false;
    var go = () => {
      var code = input.value.trim().toUpperCase();
      if (busy) return;
      if (!/^[A-Z]{4}$/.test(code)) { err.textContent = 'A room code is 4 letters'; return; }
      busy = true; err.textContent = 'Joining…';
      join(code).then(e => { busy = false; if (e) err.textContent = e; else if (w.isConnected) closePop(); });
    };
    $('.new', w).appendChild(pillButton('groups', 'Join', true, go));
    input.addEventListener('keydown', e => { if (e.keyCode === 13) { e.preventDefault(); go(); } });
    openPop(w, from);
    focus(input);
  }
  var nav = h('<a class="ia dim f nav-act" id="wtnav" tabindex="0" aria-label="Watch together"></a>');
  nav.innerHTML = ic('groups');
  $('#nav .acts').insertBefore(act(nav, () => joinDialog(nav)), $('#nav .acts').firstChild);

  window.WATCH = { host: host, menu: menu, join: join };
})();
