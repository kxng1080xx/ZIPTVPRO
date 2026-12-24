/* ZIPTV Pro TV page: the app's interface (native/app/shared, Compose) rebuilt for a TV's browser, served
   by the PC/phone app. Same screens, sizes (1rem = 10dp), focus ring, rows and motion as the app on a TV.
   Runs on current Tizen/webOS browsers; no build step, no libraries (player engines come from the app). */
'use strict';
var $ = (s, r) => (r || document).querySelector(s);
var $$ = (s, r) => [].slice.call((r || document).querySelectorAll(s));
var main = $('#main');
var esc = s => String(s == null ? '' : s).replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]);
var enc = encodeURIComponent;
var api = (p, body) => PLAY.api(p, body); // backend.js (/play) answers in this browser; pc.js asks the PC's server
var store = { get: k => { try { return localStorage.getItem(k); } catch (e) { return null; } }, set: (k, v) => { try { localStorage.setItem(k, v); } catch (e) {} } };
var h = html => { var d = document.createElement('div'); d.innerHTML = html.trim(); return d.firstElementChild; };
var mins = ms => Math.max(1, Math.round(ms / 60000));
var dot = a => a.filter(Boolean).join(' · ');
var YEAR = new Date().getFullYear();
// Touch screens (iPad, phones): lists scroll natively with momentum instead of sliding to the focused item.
var TOUCH = !/Tizen|Web0S|webOS|SMART-TV|SmartTV|NetCast|BRAVIA|AFT/i.test(navigator.userAgent) && matchMedia('(pointer: coarse)').matches;
if (TOUCH) document.documentElement.classList.add('touch');
// The app's clock format ("h:mm a").
function clock(sec) { var d = new Date(sec * 1000), hr = d.getHours(); return (hr % 12 || 12) + ':' + ('0' + d.getMinutes()).slice(-2) + (hr < 12 ? ' AM' : ' PM'); }
function hms(ms) { var s = Math.floor(ms / 1000), hr = Math.floor(s / 3600), m = Math.floor(s / 60) % 60, ss = ('0' + s % 60).slice(-2); return hr ? hr + ':' + ('0' + m).slice(-2) + ':' + ss : m + ':' + ss; }
var sized = (u, w) => u ? String(u).replace(/\/t\/p\/[^/]+\//, '/t/p/' + w + '/') : u;

/* The app's Material icons (rounded set's glyphs). */
var ICONS = {
  search: 'M15.5 14h-.79l-.28-.27A6.47 6.47 0 0 0 16 9.5 6.5 6.5 0 1 0 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z',
  fullscreen: 'M7 14H5v5h5v-2H7v-3zm-2-4h2V7h3V5H5v5zm12 7h-3v2h5v-5h-2v3zM14 5v2h3v3h2V5h-5z',
  fullscreen_exit: 'M5 16h3v3h2v-5H5v2zm3-8H5v2h5V5H8v3zm6 11h2v-3h3v-2h-5v5zm2-11V5h-2v5h5V8h-3z',
  play: 'M8 5v14l11-7z',
  pause: 'M6 19h4V5H6v14zm8-14v14h4V5h-4z',
  skip_previous: 'M6 6h2v12H6zm3.5 6 8.5 6V6z',
  skip_next: 'M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z',
  forward: 'M12 5V1l5 5-5 5V7c-3.31 0-6 2.69-6 6s2.69 6 6 6 6-2.69 6-6h2c0 4.42-3.58 8-8 8s-8-3.58-8-8 3.58-8 8-8z',
  volume_up: 'M3 9v6h4l5 5V4L7 9H3zm13.5 3A4.5 4.5 0 0 0 14 7.97v8.05c1.48-.73 2.5-2.25 2.5-4.02zM14 3.23v2.06c2.89.86 5 3.54 5 6.71s-2.11 5.85-5 6.71v2.06c4.01-.91 7-4.49 7-8.77s-2.99-7.86-7-8.77z',
  volume_off: 'M16.5 12A4.5 4.5 0 0 0 14 7.97v2.21l2.45 2.45c.03-.2.05-.41.05-.63zm2.5 0c0 .94-.2 1.82-.54 2.64l1.51 1.51A8.796 8.796 0 0 0 21 12c0-4.28-2.99-7.86-7-8.77v2.06c2.89.86 5 3.54 5 6.71zM4.27 3 3 4.27 7.73 9H3v6h4l5 5v-6.73l4.25 4.25c-.67.52-1.42.93-2.25 1.18v2.06a8.99 8.99 0 0 0 3.69-1.81L19.73 21 21 19.73l-9-9L4.27 3zM12 4 9.91 6.09 12 8.18V4z',
  audiotrack: 'M12 3v9.28a4.39 4.39 0 0 0-1.5-.28C8.01 12 6 14.01 6 16.5S8.01 21 10.5 21c2.31 0 4.2-1.75 4.45-4H15V6h4V3h-7z',
  subtitles: 'M20 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V6c0-1.1-.9-2-2-2zM4 12h4v2H4v-2zm10 6H4v-2h10v2zm6 0h-4v-2h4v2zm0-4H10v-2h10v2z',
  record: 'M12 7a5 5 0 1 0 0 10 5 5 0 0 0 0-10z',
  add: 'M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z',
  check: 'M9 16.17 4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z',
  delete: 'M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z',
  star: 'M12 17.27 18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z',
  star_border: 'M22 9.24l-7.19-.62L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21 12 17.27 18.18 21l-1.63-7.03L22 9.24zM12 15.4l-3.76 2.27 1-4.28-3.32-2.88 4.38-.38L12 6.1l1.71 4.04 4.38.38-3.32 2.88 1 4.28L12 15.4z',
  expand: 'M16.59 8.59 12 13.17 7.41 8.59 6 10l6 6 6-6z',
  back: 'M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20v-2z',
  playlist_add: 'M14 10H2v2h12v-2zm0-4H2v2h12V6zm4 8v-4h-2v4h-4v2h4v4h2v-4h4v-2h-4zM2 16h8v-2H2v2z',
  close: 'M19 6.41 17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z',
  up: 'M7.41 15.41 12 10.83l4.59 4.58L18 14l-6-6-6 6z',
  down: 'M7.41 8.59 12 13.17l4.59-4.58L18 10l-6 6-6-6 1.41-1.41z',
  movie: 'M18 4l2 4h-3l-2-4h-2l2 4h-3l-2-4H8l2 4H7L5 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V4h-4z',
  live_tv: 'M21 6h-7.59l3.29-3.29L16 2l-4 4-4-4-.71.71L10.59 6H3c-1.1 0-2 .89-2 2v12c0 1.1.9 2 2 2h18c1.1 0 2-.9 2-2V8c0-1.11-.9-2-2-2zm0 14H3V8h18v12zM9 10v8l7-4z',
  history: 'M13 3a9 9 0 0 0-9 9H1l3.89 3.89.07.14L9 12H6c0-3.87 3.13-7 7-7s7 3.13 7 7-3.13 7-7 7c-1.93 0-3.68-.79-4.94-2.06l-1.42 1.42A8.954 8.954 0 0 0 13 21a9 9 0 0 0 0-18zm-1 5v5l4.28 2.54.72-1.21-3.5-2.08V8H12z',
  pin: 'M16 9V4h1c.55 0 1-.45 1-1s-.45-1-1-1H7c-.55 0-1 .45-1 1s.45 1 1 1h1v5c0 1.66-1.34 3-3 3v2h5.97v7l1 1 1-1v-7H19v-2c-1.66 0-3-1.34-3-3z',
  replay: 'M12 5V1L7 6l5 5V7c3.31 0 6 2.69 6 6s-2.69 6-6 6-6-2.69-6-6H4c0 4.42 3.58 8 8 8s8-3.58 8-8-3.58-8-8-8z',
  person: 'M12 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm0 2c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z',
  smart_display: 'M20 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V6c0-1.1-.9-2-2-2zM9.5 16.5v-9l7 4.5-7 4.5z',
  check_circle: 'M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm-2 15-5-5 1.41-1.41L10 14.17l7.59-7.59L19 8l-9 9z',
  radio_off: 'M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 18c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8z',
  settings: 'M19.14 12.94c.04-.3.06-.61.06-.94 0-.32-.02-.64-.07-.94l2.03-1.58a.49.49 0 0 0 .12-.61l-1.92-3.32a.488.488 0 0 0-.59-.22l-2.39.96c-.5-.38-1.03-.7-1.62-.94l-.36-2.54a.484.484 0 0 0-.48-.41h-3.84c-.24 0-.43.17-.47.41l-.36 2.54c-.59.24-1.13.57-1.62.94l-2.39-.96c-.22-.08-.47 0-.59.22L2.74 8.87c-.12.21-.08.47.12.61l2.03 1.58c-.05.3-.09.63-.09.94s.02.64.07.94l-2.03 1.58a.49.49 0 0 0-.12.61l1.92 3.32c.12.22.37.29.59.22l2.39-.96c.5.38 1.03.7 1.62.94l.36 2.54c.05.24.24.41.48.41h3.84c.24 0 .44-.17.47-.41l.36-2.54c.59-.24 1.13-.56 1.62-.94l2.39.96c.22.08.47 0 .59-.22l1.92-3.32c.12-.22.07-.47-.12-.61l-2.01-1.58zM12 15.6c-1.98 0-3.6-1.62-3.6-3.6s1.62-3.6 3.6-3.6 3.6 1.62 3.6 3.6-1.62 3.6-3.6 3.6z',
  playlist_play: 'M19 9H2v2h17V9zm0-4H2v2h17V5zM2 15h13v-2H2v2zm15-2v6l5-3-5-3z',
  refresh: 'M17.65 6.35A7.958 7.958 0 0 0 12 4c-4.42 0-7.99 3.58-7.99 8s3.57 8 7.99 8c3.73 0 6.84-2.55 7.73-6h-2.08A5.99 5.99 0 0 1 12 18c-3.31 0-6-2.69-6-6s2.69-6 6-6c1.66 0 3.14.69 4.22 1.78L13 11h7V4l-2.35 2.35z',
  logout: 'M10.09 15.59 11.5 17l5-5-5-5-1.41 1.41L12.67 11H3v2h9.67l-2.58 2.59zM19 3H5a2 2 0 0 0-2 2v4h2V5h14v14H5v-4H3v4a2 2 0 0 0 2 2h14c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2z',
  guide: 'M17 10H7v2h10v-2zm2-7h-1V1h-2v2H8V1H6v2H5c-1.11 0-1.99.9-1.99 2L3 19a2 2 0 0 0 2 2h14c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2zm0 16H5V8h14v11zm-5-5H7v2h7v-2z',
  link: 'M3.9 12c0-1.71 1.39-3.1 3.1-3.1h4V7H7c-2.76 0-5 2.24-5 5s2.24 5 5 5h4v-1.9H7c-1.71 0-3.1-1.39-3.1-3.1zM8 13h8v-2H8v2zm9-6h-4v1.9h4c1.71 0 3.1 1.39 3.1 3.1s-1.39 3.1-3.1 3.1h-4V17h4c2.76 0 5-2.24 5-5s-2.24-5-5-5z',
  bell: 'M12 22c1.1 0 2-.9 2-2h-4c0 1.1.89 2 2 2zm6-6v-5c0-3.07-1.64-5.64-4.5-6.32V4c0-.83-.67-1.5-1.5-1.5s-1.5.67-1.5 1.5v.68C7.63 5.36 6 7.92 6 11v5l-2 2v1h16v-1l-2-2z',
};
function ic(n, cls) { return `<svg class="ic ${cls || ''}" viewBox="0 0 24 24" aria-hidden="true"><path d="${ICONS[n]}"/></svg>`; }

/* What this TV decodes, for Auto's source ranking (/api/tv/sources): 4K panel, HEVC 10-bit, HDR, AV1.
   Samsung/LG browsers draw the page at 1080p on 4K panels, so the panel is asked through the decoder. */
var CAPS = (function () {
  var ms = window.MediaSource, v = document.createElement('video');
  var ok = t => { try { return (ms && ms.isTypeSupported(t)) || v.canPlayType(t) === 'probably'; } catch (e) { return false; } };
  var mm = q => { try { return matchMedia(q).matches; } catch (e) { return false; } };
  var ua = navigator.userAgent, tizen = /Tizen/i.test(ua), tv = tizen || /Web0S|webOS|SMART-TV|SmartTV/i.test(ua);
  var hevc10 = ok('video/mp4; codecs="hvc1.2.4.L153.B0"') || ok('video/mp4; codecs="hev1.2.4.L153.B0"');
  var uhd = screen.width * (window.devicePixelRatio || 1) >= 3000 ||
    (tv && (ok('video/mp4; codecs="hev1.1.6.L153.B0"; width=3840; height=2160') || ok('video/mp4; codecs="hvc1.1.6.L153.B0"; width=3840; height=2160')));
  var hdr = mm('(dynamic-range: high)') || mm('(video-dynamic-range: high)');
  var c = [];
  if (uhd) c.push('4k');
  if (hevc10) c.push('hevc10');
  if (hdr && hevc10) { c.push('hdr10', 'hlg'); if (tizen) c.push('hdr10plus'); } // HDR10+ is Samsung's
  if (ok('video/mp4; codecs="dvh1.05.06"')) c.push('dv');
  if (ok('video/mp4; codecs="av01.0.08M.08"')) c.push('av1');
  return c.join(',');
})();

var toastTimer;
function toast(msg) {
  var old = $('#toast'), t = old.cloneNode(false); old.parentNode.replaceChild(t, old); // restart the enter animation
  t.textContent = msg; t.classList.remove('hidden');
  clearTimeout(toastTimer); toastTimer = setTimeout(() => t.classList.add('hidden'), 5000);
}

/* ------------------------------------------------------------ images: load near the screen, then crossfade */
function loadImg(el) {
  var u = el._src; if (!u) return;
  var im = new Image();
  im.onload = () => { el.style.backgroundImage = `url("${u.replace(/"/g, '%22')}")`; el.classList.add('in'); if (el._ok) el._ok(); };
  im.onerror = () => { if (el._err) el._err(); };
  im.src = u;
}
var io = window.IntersectionObserver ? new IntersectionObserver(es => es.forEach(e => { if (e.isIntersecting) { io.unobserve(e.target); loadImg(e.target); } }),
  { rootMargin: '100% 100% 100% 100%' }) : null;
function img(u, cls, ok, err) {
  var el = h(`<div class="img ${cls || ''}"></div>`);
  el._ok = ok; el._err = err;
  if (u) { el._src = u; if (io) io.observe(el); else loadImg(el); } else if (err) setTimeout(err);
  return el;
}
/* PosterImage: shimmer while loading, the movie icon when there's no (working) art, rating badge top right. */
function posterImage(u, rating) {
  var box = h(`<div class="pimg skel">${ic('movie', 'ph')}</div>`);
  box.appendChild(img(u, '', () => box.classList.remove('skel'), () => { box.classList.remove('skel'); box.classList.add('none'); }));
  if (rating > 0) box.appendChild(h(`<div class="rate">${ic('star')}<span>${rating.toFixed(1)}</span></div>`));
  return box;
}
/* ChannelLogo: rounded tile; the TV icon until a logo arrives. A dead provider link falls back to the iptv-org logo. */
function logoImg(u, alt, ok) {
  var el = img(u || alt, 'fit', ok, () => { if (alt && el._src !== alt) { el._src = alt; loadImg(el); } });
  return el;
}
function logo(u, cls, alt) {
  var box = h(`<div class="logo ${cls || ''}">${ic('live_tv', 'ph')}</div>`);
  box.appendChild(logoImg(u, alt, () => { var p = $('.ph', box); if (p) p.remove(); }));
  return box;
}

/* ------------------------------------------------------------ focus + scrolling (D-pad) */
function act(el, fn) { el._act = fn; el.addEventListener('click', () => fn(el)); return el; }
function focus(el) {
  if (!el) return;
  try { el.focus({ preventScroll: true }); } catch (e) { el.focus(); }
  reveal(el);
  if (el._onfocus) el._onfocus(el);
}
// Lists move by transform on their .track (animated). Like the app on Android TV, the focused item is
// brought to 30% of the list (rows sideways, pages down); the hero scrolls the page back to the top.
function reveal(el) {
  if (TOUCH) return el.scrollIntoView && el.scrollIntoView({ block: 'nearest', inline: 'nearest' }); // a keyboard on a tablet
  for (var t = el.parentElement; t && t !== document.body; t = t.parentElement) {
    if (t.classList.contains('track') && t.parentElement.classList.contains('vp')) slide(t, el);
  }
}
function slide(track, el) {
  var vp = track.parentElement, horiz = vp.classList.contains('h');
  var item = horiz ? el._card || el : (el.closest('.vi') && track.contains(el.closest('.vi')) ? el.closest('.vi') : el);
  var vr = vp.getBoundingClientRect(), tr = track.getBoundingClientRect(), er = item.getBoundingClientRect();
  var view = horiz ? vr.width : vr.height, full = horiz ? track.scrollWidth : track.scrollHeight;
  var rel = horiz ? er.left - tr.left : er.top - tr.top;
  var o = !horiz && el.closest('.hero') ? 0 : view * 0.3 - rel;
  if (vp.classList.contains('min')) { // menus and short lists: only as far as needed
    var cur = track._o || 0, size = horiz ? er.width : er.height;
    o = rel + cur < 0 ? -rel : rel + size + cur > view ? view - rel - size : cur;
  }
  setTrack(track, Math.min(0, Math.max(o, Math.min(0, view - full))), horiz);
}
function setTrack(track, o, horiz) {
  if (TOUCH) { if (!o) { track.parentElement.scrollTop = 0; track.parentElement.scrollLeft = 0; } return; }
  if (o === (track._o || 0)) return;
  track._o = o;
  track.style.transform = horiz ? `translate3d(${o}px,0,0)` : `translate3d(0,${o}px,0)`;
}
// Mouse wheel / touch / drag: shift the nearest track the same way.
function nudge(el, dx, dy) {
  for (var vp = el && el.closest && el.closest('.vp'); vp; vp = vp.parentElement && vp.parentElement.closest('.vp')) {
    var horiz = vp.classList.contains('h'), d = horiz ? (Math.abs(dx) > Math.abs(dy) ? dx : 0) : dy;
    if (!d) continue;
    var track = vp.firstElementChild, vr = vp.getBoundingClientRect();
    var view = horiz ? vr.width : vr.height, full = horiz ? track.scrollWidth : track.scrollHeight;
    var cur = track._o || 0, o = Math.min(0, Math.max(cur - d, Math.min(0, view - full)));
    if (o === cur) continue;
    setTrack(track, o, horiz);
    if (full + o < view * 2) $$('.f', track).forEach(f => { if (f._onfocus) f._onfocus(f); }); // next page near the end
    return true;
  }
}
document.addEventListener('wheel', e => { if (!TOUCH && !playerFull() && nudge(e.target, e.deltaX || (e.shiftKey ? e.deltaY : 0), e.shiftKey ? 0 : e.deltaY)) e.preventDefault(); }, { passive: false });
var touch = null;
document.addEventListener('touchstart', e => { touch = e.touches[0]; }, { passive: true });
document.addEventListener('touchmove', e => {
  var t = e.touches[0]; if (TOUCH || !touch || playerFull()) return;
  if (nudge(e.target, touch.clientX - t.clientX, touch.clientY - t.clientY)) e.preventDefault();
  touch = t;
}, { passive: false });
document.addEventListener('mouseover', e => {
  var f = e.target.closest && e.target.closest('.f, .tab'), a = document.activeElement;
  if (!f || f === a || playerFull() || (a && a.tagName === 'INPUT') || !inScope(f)) return;
  try { f.focus({ preventScroll: true }); } catch (x) { f.focus(); }
  if (f._onfocus) f._onfocus(f);
});
// Native scrolling: load the next page of a grid or channel list when it nears the end.
if (TOUCH) document.addEventListener('scroll', e => {
  var vp = e.target;
  if (!vp.classList || !vp.classList.contains('vp')) return;
  var h = vp.classList.contains('h'), left = h ? vp.scrollWidth - vp.scrollLeft - vp.clientWidth : vp.scrollHeight - vp.scrollTop - vp.clientHeight;
  if (left < (h ? vp.clientWidth : vp.clientHeight)) $$('.f', vp.firstElementChild).slice(-20).forEach(f => { if (f._onfocus) f._onfocus(f); });
}, true);
var drag = null;
document.addEventListener('mousedown', e => { if (e.button === 0) drag = { x: e.clientX, y: e.clientY, el: e.target, moved: 0 }; });
document.addEventListener('mousemove', e => {
  if (!drag || !(e.buttons & 1) || playerFull()) return;
  var dx = drag.x - e.clientX, dy = drag.y - e.clientY;
  drag.moved += Math.abs(dx) + Math.abs(dy);
  if (drag.moved > 6) { document.body.classList.add('dragging'); nudge(drag.el, dx, dy); }
  drag.x = e.clientX; drag.y = e.clientY;
});
document.addEventListener('click', e => { if (drag && drag.moved > 6) { e.stopPropagation(); e.preventDefault(); } drag = null; }, true);
document.addEventListener('mouseup', () => document.body.classList.remove('dragging'));
document.addEventListener('dragstart', e => e.preventDefault());

function popOpen() { return !$('#pop').classList.contains('hidden'); }
function scopeEl() { return popOpen() ? $('#pop') : playerFull() ? $('#osd') : document; }
function inScope(el) { var s = scopeEl(); return s === document ? !el.closest('#pop, #player') : s.contains(el); }
function focusables() {
  return $$('.f, .tab', scopeEl()).filter(e => e.getClientRects().length && !e.closest('.leave') && (scopeEl() !== document || !e.closest('#pop, #player')));
}
var lastPage = null; // where Down from the bar goes back to (the app's focusRestorer)
document.addEventListener('focusin', e => { if (main.contains(e.target)) lastPage = e.target; });
function inNav(el) { return !!(el && el.closest && el.closest('#nav')); }
function pageFocus() {
  if (lastPage && lastPage.isConnected && lastPage.getClientRects().length && !lastPage.closest('.leave')) return focus(lastPage);
  focus($$('.f', main).filter(e => !e.closest('.leave') && e.getClientRects().length)[0]);
}
function navTab() { return $('#nav .tab.on') || $('#nav .nav-act.on') || $('#nav .tab'); }
function move(dir) {
  var cur = document.activeElement, all = focusables();
  if (!cur || all.indexOf(cur) < 0) return focus(scopeEl() === document ? navTab() : all[0]);
  var navMode = scopeEl() === document && inNav(cur);
  if (navMode && dir === 'down') return pageFocus();
  if (dir === 'up' && (cur._x || cur._up)) return focus(cur._x || cur._up);
  if (dir === 'down' && cur._card) return focus(cur._card);
  if (navMode) all = all.filter(inNav);
  var r = cur.getBoundingClientRect(), cx = r.left + r.width / 2, cy = r.top + r.height / 2, best = null, bestScore = 1e9;
  all.forEach(e => {
    if (e === cur || e.contains(cur) || cur.contains(e)) return;
    var q = e.getBoundingClientRect(), ex = q.left + q.width / 2, ey = q.top + q.height / 2, gap, off;
    if (dir === 'left') { if (q.right > r.left + 2) return; gap = r.left - q.right; off = Math.abs(ey - cy); }
    else if (dir === 'right') { if (q.left < r.right - 2) return; gap = q.left - r.right; off = Math.abs(ey - cy); }
    else if (dir === 'up') { if (q.bottom > r.top + 2) return; gap = r.top - q.bottom; off = Math.abs(ex - cx); }
    else { if (q.top < r.bottom - 2) return; gap = q.top - r.bottom; off = Math.abs(ex - cx); }
    var score = gap + off * (dir === 'left' || dir === 'right' ? 4 : 0.6);
    if (score < bestScore) { bestScore = score; best = e; }
  });
  // Up out of the page lands on the tab you came from, not whichever pill is nearest.
  if (scopeEl() === document && dir === 'up' && (!best || inNav(best)) && !navMode) return focus(navTab());
  if (best) focus(best);
}

/* ------------------------------------------------------------ screens + back stack */
var cur = { tab: null, render: null }, stack = [], pendingKey = null;
var VIEWS = { home: viewHome, live: viewLive, movies: v => viewCatalog(v, 'movies'), series: v => viewCatalog(v, 'series'), search: viewSearch, settings: viewSettings, anime: viewAnime };
function newView(anim) {
  $$('.view', main).forEach(o => {
    if (anim && !o.classList.contains('leave')) { o.classList.add('leave'); setTimeout(() => o.remove(), 80); } else if (!anim) o.remove();
  });
  var v = h(`<div class="view${anim ? ' enter' : ''}"></div>`);
  main.appendChild(v);
  return v;
}
function setTab(t) {
  $$('#nav .tab, #nav .nav-act').forEach(n => n.classList.toggle('on', n.dataset.view === t));
  document.body.classList.toggle('over', t === 'home');
}
function keyOf(el) { return el && el.dataset ? el.dataset.k : null; }
// Tab content fades in and rises 1/40 of the screen (the app's TabContent); a page inside a tab just swaps.
function booted() { var b = $('#boot'); if (b) b.remove(); } // the opening animation
function go(tab, render, push) {
  if (tab !== 'home') booted();
  if (push && cur.render) stack.push({ tab: cur.tab, render: cur.render, key: keyOf(document.activeElement) });
  var anim = tab !== cur.tab;
  if (anim && (inline || live)) stopPlayer();
  cur = { tab: tab, render: render };
  setTab(tab);
  render(newView(anim));
}
function goTab(t) { stack = []; go(t, VIEWS[t], false); }
function back() {
  if (stack.length) {
    var p = stack.pop(), anim = p.tab !== cur.tab;
    if (anim && (inline || live)) stopPlayer();
    cur = { tab: p.tab, render: p.render };
    setTab(p.tab);
    pendingKey = p.key;
    p.render(newView(anim));
    restore();
    return;
  }
  if (cur.tab === 'search' && (searchKind !== 'All' || lastQuery)) { // the grid -> all results -> the start page
    if (searchKind !== 'All') searchKind = 'All'; else lastQuery = '';
    goTab('search'); focus($('.view:not(.leave) .sbox input', main));
    return;
  }
  if (cur.tab !== 'home') { goTab('home'); focus(navTab()); }
}
// Focus the item you left once the page it's on has loaded again.
function byKey(k) { return $$('[data-k]', main).filter(e => e.dataset.k === k && !e.closest('.leave'))[0]; }
function restore() {
  if (!pendingKey) return;
  var el = byKey(pendingKey);
  if (el) { pendingKey = null; setTimeout(() => focus(el), 30); }
}
function scroller(v) { var vp = h('<div class="vp v"><div class="track"></div></div>'); v.appendChild(vp); return $('.track', vp); }
function alive(v) { return v.isConnected && !v.classList.contains('leave'); }

/* ------------------------------------------------------------ shared pieces */
function iconAction(icon, label, cls, fn) {
  return act(h(`<a class="ia f ${cls || ''}" tabindex="0" aria-label="${esc(label)}">${ic(icon)}</a>`), fn);
}
function heroButton(icon, label, kind, fn) {
  return act(h(`<a class="hb f ${kind || ''}" tabindex="0">${icon ? ic(icon) : ''}<span>${esc(label)}</span></a>`), fn);
}
function pillButton(icon, label, primary, fn) {
  return act(h(`<a class="pb f ${primary ? 'primary' : ''}" tabindex="0">${ic(icon)}<span>${esc(label)}</span></a>`), fn);
}
function section(title, actions) {
  var sec = h('<section class="vi"></section>');
  var t = h('<div class="rt tl one"></div>'); t.textContent = title;
  if (actions && actions.length) { var hd = h('<div class="rhead"></div>'); hd.appendChild(t); actions.forEach(a => hd.appendChild(a)); sec.appendChild(hd); }
  else sec.appendChild(t);
  var vp = h('<div class="vp h"><div class="track"></div></div>');
  sec.appendChild(vp);
  sec._track = $('.track', vp);
  return sec;
}
// PosterRow card: clipped column, 2:3 art, one-line title, "★ 7.2".
function posterRowCard(name, image, rating, onOpen, key) {
  var el = h(`<div class="pr f" tabindex="0" ${key ? `data-k="${esc(key)}"` : ''}><div class="a">${ic('movie', 'ph')}</div><div class="t ll one"></div>${rating > 0 ? `<div class="lm muted">★ ${rating.toFixed(1)}</div>` : ''}</div>`);
  $('.a', el).appendChild(img(image));
  $('.t', el).textContent = name;
  return act(el, onOpen);
}
function posterRow(title, items, onOpen, actions) {
  var sec = section(title, actions);
  items.forEach((m, i) => sec._track.appendChild(posterRowCard(m.name, m.poster, m.rating, () => onOpen(m, i), title + ':' + m.id)));
  return sec;
}
// PosterCard (grids): own rounded art with the rating badge, two-line title, year.
function posterCard(m, onOpen, key) {
  var el = h(`<div class="pc f" tabindex="0" ${key ? `data-k="${esc(key)}"` : ''}><div class="t ll two"></div>${m.year ? '<div class="y lm muted"></div>' : ''}</div>`);
  el.insertBefore(posterImage(m.poster, m.rating), el.firstChild);
  $('.t', el).textContent = m.name;
  if (m.year) $('.y', el).textContent = m.year;
  return act(el, onOpen);
}
function skeletonCard() {
  return h('<div class="pc"><div class="pimg skel"></div><div class="skel" style="margin-top:1rem;width:80%;height:1.2rem;border-radius:0.6rem"></div><div class="skel" style="margin-top:0.6rem;width:35%;height:1rem;border-radius:0.5rem"></div></div>');
}
function openMovie(m) { go('movies', v => viewMovie(v, m), true); }
function openSeries(s) { go('series', v => viewSeries(v, s), true); }
var metaCache = {};
function meta(kind, title, year) {
  var k = kind + '|' + title + '|' + (year || '');
  return metaCache[k] || (metaCache[k] = api(`meta?kind=${kind}&title=${enc(title)}&year=${enc(year || '')}`).catch(() => null));
}
function cleanEp(raw, show) {
  var t = String(raw || '').trim();
  if (show && t.toLowerCase().indexOf(show.toLowerCase()) === 0) t = t.slice(show.length);
  return t.replace(/^[\s\-–—:|]*S\d{1,2}\s*E\d{1,3}[\s\-–—:|]*/i, '').trim().replace(/^[-–—:|]+/, '').trim();
}
function epTitle(raw, show, n) {
  var t = String(raw || '').trim();
  if (show && t.toLowerCase().indexOf(show.toLowerCase()) === 0) t = t.slice(show.length);
  t = t.replace(/^[\s\-:|.]*S\d{1,3}\s*E\d{1,4}[\s\-:|.]*/i, '').replace(/^[\s\-:|.]+|[\s\-:|.]+$/g, '');
  return t || 'Episode ' + n;
}
var isExt = id => /^ext:/.test(String(id || ''));
function backdropOf(p) {
  var kind = p.kind === 'Movie' ? 'movie' : 'series';
  return meta(kind, p.title.split(' · ')[0]).then(m => (m && m.backdrop) || p.image);
}

/* ------------------------------------------------------------ Home (HomeScreen.kt) */
function viewHome(v) {
  var t = scroller(v);
  Promise.all([api('home'), api('recordings').catch(() => [])]).then(r => {
    booted();
    if (!alive(v)) return;
    var d = r[0], recs = r[1] || [];
    var rows = h('<div class="rows"></div>');
    t.appendChild(rows);
    rows.appendChild(hero(d));
    if (d.continue.length) rows.appendChild(progressRow('Continue watching', d.continue));
    d.lists.forEach(l => rows.appendChild(listRow(l, v)));
    if (recs.length) rows.appendChild(recordingsRow(recs));
    if (d.recent.length) rows.appendChild(channelRow('Recently watched channels', d.recent));
    if (d.favorites.length) rows.appendChild(channelRow('Favorite channels', d.favorites));
    if (d.favMovies.length) rows.appendChild(posterRow('My list · Movies', d.favMovies, openMovie));
    if (d.favSeries.length) rows.appendChild(posterRow('My list · Series', d.favSeries, openSeries));
    if (d.movies.length) rows.appendChild(posterRow('Recently added · Movies', d.movies, openMovie));
    if (d.series.length) rows.appendChild(posterRow('Recently added · Series', d.series, openSeries));
    if (d.topMovies.length) rows.appendChild(posterRow('Top rated · Movies', d.topMovies, openMovie));
    if (d.topSeries.length) rows.appendChild(posterRow('Top rated · Series', d.topSeries, openSeries));
    // The built-in catalog's popular titles: Home is never empty, even when the provider sends nothing.
    [['Popular · Movies', true], ['Popular · Series', false]].forEach(r => {
      var slot = h('<div></div>');
      rows.appendChild(slot);
      rowApi(r[1], ['top']).then(items => { if (items.length && slot.isConnected) { slot.replaceWith(posterRow(r[0], items, r[1] ? openMovie : openSeries)); restore(); } else slot.remove(); });
    });
    restore();
  }).catch(() => { booted(); if (alive(v)) v.innerHTML = '<div class="center empty">Couldn\'t load Home. Check your connection.</div>'; });
}

/* Streaming-style spotlight: what you were watching + your last channel, crossfading every 5 s
   (outgoing drifts left, next comes from the right, slow push-in on the art). Holds while focused or hovered. */
function hero(d) {
  var live = d.recent[0], c0 = d.continue[0], now = Date.now() / 1000;
  var liveFirst = !!live && (!c0 || now - c0.updated_at > 6 * 3600);
  var slides = (liveFirst ? [{ live: live }] : []).concat(d.continue.slice(0, 5).map(p => ({ p: p })), live && !liveFirst ? [{ live: live }] : []);
  if (!slides.length) return h('<div style="height:var(--nav)"></div>');
  slides.forEach(s => { if (s.p) s.art = backdropOf(s.p); });
  slides.forEach(s => { if (s.art) s.art.then(u => { if (u) new Image().src = u; }); }); // every backdrop downloaded up front
  var el = h('<div class="hero vi"></div>'), i = 0, held = false, timer = null, shown = null;
  var dots = h('<div class="dots"></div>');
  function show(k) {
    i = k;
    var s = slides[k], next = s.live ? liveSlide(s.live, d.recent) : vodSlide(s.p, s.art);
    next.classList.add('enter');
    el.insertBefore(next, dots);
    next.getBoundingClientRect();
    next.classList.remove('enter');
    if (shown) { var old = shown; old.classList.add('leave'); setTimeout(() => old.remove(), 660); }
    shown = next;
    $$('i', dots).forEach((x, n) => x.classList.toggle('on', n === k));
    schedule();
  }
  function schedule() {
    clearTimeout(timer);
    if (!held && slides.length > 1) timer = setTimeout(() => { if (el.isConnected) show((i + 1) % slides.length); }, 5000);
  }
  if (slides.length > 1) slides.forEach((s, n) => dots.appendChild(act(h('<i></i>'), () => show(n))));
  el.appendChild(dots);
  var hold = on => { held = on; if (on) clearTimeout(timer); else schedule(); };
  el.addEventListener('focusin', () => hold(true));
  el.addEventListener('focusout', e => { if (!el.contains(e.relatedTarget)) hold(false); });
  el.addEventListener('mouseenter', () => hold(true));
  el.addEventListener('mouseleave', () => { if (!el.contains(document.activeElement)) hold(false); });
  show(0);
  return el;
}
function heroText(s) { var t = h('<div class="htext"></div>'); s.appendChild(t); return t; }
function vodSlide(p, art) {
  var s = h('<div class="slide"><div class="bgi img"></div><div class="scrim-h"></div><div class="scrim-v"></div></div>');
  var bgi = $('.bgi', s);
  art.then(u => { if (!u) return; bgi._src = u; loadImg(bgi); });
  var movie = p.kind === 'Movie', title = p.title.split(' · ')[0], ep = p.title.split(' · ')[1] || '';
  var left = mins(p.duration_ms - p.position_ms) + ' min left';
  var info = [left, ep, cleanEp(p.subtitle, title)].filter((x, n, a) => x && x.trim() && x !== 'Movie' && a.indexOf(x) === n).join(' · ');
  var t = heroText(s);
  t.innerHTML = `<div class="kick ll">CONTINUE WATCHING · ${movie ? 'Movie' : 'Series'}</div>
    <div class="htitle two" style="margin-top:0.8rem"></div><div class="muted one" style="margin-top:0.6rem"></div>
    <div class="prog" style="margin-top:1rem"><i style="width:${Math.min(100, p.position_ms / Math.max(1, p.duration_ms) * 100)}%"></i></div>
    <div class="hbtns" style="margin-top:1.8rem"></div>`;
  $('.htitle', t).textContent = title;
  $('.muted', t).textContent = info;
  var b = $('.hbtns', t);
  b.appendChild(heroButton('play', 'Resume', 'primary', () => playProgress(p)));
  b.appendChild(heroButton(null, 'Details', '', () => openDetails(p)));
  var favKind = movie ? 'movie' : 'series', favId = movie ? p.stream_id : p.series_id;
  if (favId && !isExt(favId)) {
    var mine = heroButton('add', 'My list', 'ghost', () => api(`favorite?kind=${favKind}&id=${enc(favId)}`).then(r => paint(r.on)));
    var paint = on => { $('svg', mine).outerHTML = ic(on ? 'check' : 'add'); };
    api(`fav?kind=${favKind}&id=${enc(favId)}`).then(r => paint(r.on));
    b.appendChild(mine);
  }
  return s;
}
function liveSlide(ch, recent) {
  var s = h(`<div class="slide"><div class="glow"></div><div class="hlogo"></div><div class="scrim-v6"></div></div>`);
  $('.hlogo', s).appendChild(logoImg(ch.logo, ch.alt));
  var hr = new Date().getHours(), greet = hr >= 5 && hr <= 11 ? 'GOOD MORNING' : hr >= 12 && hr <= 16 ? 'GOOD AFTERNOON' : 'GOOD EVENING';
  var t = heroText(s);
  t.innerHTML = `<span class="live-b">LIVE</span><div class="kick ll" style="margin-top:1rem">${greet} · BACK TO YOUR CHANNEL</div>
    <div class="htitle one" style="margin-top:0.8rem"></div><div class="nowp"></div><div class="hbtns" style="margin-top:1.8rem"></div>`;
  $('.htitle', t).textContent = ch.name;
  api('epg?id=' + enc(ch.id)).then(e => {
    var n = Date.now() / 1000, p = e.filter(x => x.start <= n && x.end > n)[0];
    if (!p) return;
    var w = $('.nowp', t);
    w.innerHTML = `<div class="tm one" style="margin-top:0.6rem"></div><div class="bm muted">${clock(p.start)} – ${clock(p.end)} · ${Math.max(1, Math.floor((p.end - n) / 60))} min left</div>
      <div class="prog" style="margin-top:1rem"><i style="width:${Math.min(100, (n - p.start) / Math.max(1, p.end - p.start) * 100)}%"></i></div>`;
    $('.tm', w).textContent = p.title;
  }).catch(() => {});
  $('.hbtns', t).appendChild(heroButton('play', 'Watch Live', 'primary', () => playLive(recent, Math.max(0, recent.indexOf(ch)))));
  return s;
}
function openDetails(p) {
  var name = p.title.split(' · ')[0];
  if (p.kind === 'Movie') openMovie({ id: p.stream_id, name: name, poster: p.image, year: /^\d{4}/.test(p.subtitle || '') ? p.subtitle.slice(0, 4) : '', rating: 0, ext: p.extension });
  else if (p.series_id) openSeries({ id: p.series_id, name: name, poster: p.image, rating: 0 });
}
function progressRow(title, items) {
  var all = heroButton(null, 'See all', 'ghost seeall', () => go('home', viewStarted, true));
  all.dataset.k = 'seeall';
  var sec = section(title, [all]);
  progressCards(items, sec._track, all);
  return sec;
}
// "See all": everything started and not finished, newest first.
function viewStarted(v) {
  document.body.classList.remove('over'); // no hero here: the page starts under the bar
  var t = scroller(v), box = t.appendChild(h('<div class="cat"><div class="rhead"></div><div class="pgrid started"></div></div>'));
  var hd = $('.rhead', box), b = hd.appendChild(iconAction('back', 'Back', '', back));
  hd.appendChild(h('<div class="rt tl">Continue watching</div>'));
  if (!pendingKey) focus(b);
  api('home').then(d => {
    if (!alive(v)) return;
    if (!d.continue.length) return back();
    progressCards(d.continue, $('.started', box));
    restore();
  }).catch(() => {});
}
function progressCards(items, box, above) {
  items.forEach((p, i) => {
    var name = p.title.split(' · ')[0], sub = dot([p.title.split(' · ')[1] || '', mins(p.duration_ms - p.position_ms) + ' min left']);
    var el = h(`<div class="cw f" tabindex="0" data-k="cw${i}"><div class="a">${ic('movie', 'ph')}<div class="bar"><i style="width:${p.duration_ms ? Math.min(100, p.position_ms / p.duration_ms * 100) : 0}%"></i></div></div>
      <div class="t tm one"></div><div class="bm muted one"></div></div>`);
    backdropOf(p).then(u => { var a = $('.a', el); a.insertBefore(img(u), $('.bar', a)); });
    $('.t', el).textContent = name; $('.bm', el).textContent = sub;
    box.appendChild(act(el, () => playProgress(p)));
    if (PLAY.removeContinue) {
      var x = h(`<a class="cwx f" tabindex="0" aria-label="${esc('Remove ' + name + ' from Continue watching')}">${ic('close')}</a>`);
      x._act = () => { PLAY.removeContinue(p); pendingKey = 'cw' + Math.max(0, Math.min(i, items.length - 2)); go('home', cur.render, false); };
      x.addEventListener('click', e => { e.stopPropagation(); x._act(); });
      x._card = el; el._x = x; x._up = above; // Up / Down between them (move)
      $('.a', el).appendChild(x);
    }
  });
}
function listRow(l, v) {
  var sure = false, timer;
  var del = heroButton('delete', 'Delete', 'ghost', () => {
    if (sure) return api('lists?op=delete&name=' + enc(l.name)).then(() => { if (alive(v)) go('home', viewHome, false); });
    sure = true; del.classList.remove('ghost'); $('span', del).textContent = 'Tap again to delete';
    clearTimeout(timer); timer = setTimeout(() => { sure = false; del.classList.add('ghost'); $('span', del).textContent = 'Delete'; }, 3000);
  });
  return posterRow(l.name, l.movies, (m, i) => playList(l.movies, i), [heroButton('play', 'Play all', 'primary', () => playList(l.movies, 0)), del]);
}
function recordingsRow(recs) {
  var sec = section('Recordings');
  recs.forEach(r => {
    var mb = Math.floor((r.bytes || 0) / 1048576);
    var st = r.status === 'Recording' ? `● REC · ${mb} MB` : r.status === 'Scheduled' ? 'Scheduled · ' + clock(r.start) : r.status === 'Done' ? mb + ' MB' : (r.error ? 'Failed · ' + r.error : 'Failed');
    var el = h(`<div class="rec f" tabindex="0"><div class="tm one"></div><div class="bm muted one"></div><div class="st ll two ${r.status === 'Recording' ? 'on' : 'muted'}"></div></div>`);
    $('.tm', el).textContent = r.title; $('.bm', el).textContent = r.channel; $('.st', el).textContent = st;
    sec._track.appendChild(act(el, () => { if (r.status === 'Done' || r.status === 'Recording') playUrl('/rec/' + enc(r.id), { title: r.title }); }));
  });
  return sec;
}
function channelRow(title, list) {
  var sec = section(title);
  list.forEach((c, i) => {
    var el = h(`<div class="ch16 f" tabindex="0" data-k="${esc(title + c.id)}"><div class="a"><span class="badge-live live-b">LIVE</span></div><div class="t ll one"></div></div>`);
    $('.a', el).appendChild(logo(c.logo, 'lg', c.alt));
    $('.t', el).textContent = c.name;
    sec._track.appendChild(act(el, () => playLive(list, i)));
  });
  return sec;
}

/* ------------------------------------------------------------ Movies / Series (VodScreens.kt) */
var SHOW = ['All', 'Popular', 'New releases', 'Recently added'];
var MOVIE_GENRES = ['Action', 'Adventure', 'Animation', 'Comedy', 'Crime', 'Documentary', 'Drama', 'Family', 'Fantasy', 'History', 'Horror', 'Music', 'Mystery', 'Romance', 'Sci-Fi', 'Sport', 'Thriller', 'War', 'Western'];
var SERIES_GENRES = ['Action', 'Adventure', 'Animation', 'Comedy', 'Crime', 'Documentary', 'Drama', 'Family', 'Fantasy', 'History', 'Horror', 'Mystery', 'Reality-TV', 'Romance', 'Sci-Fi', 'Talk-Show', 'Thriller', 'War', 'Western'];
var ROWS = {
  movies: ['Action', 'Comedy', 'Drama', 'Thriller', 'Horror', 'Sci-Fi', 'Animation', 'Family', 'Romance', 'Crime', 'Documentary'],
  series: ['Drama', 'Comedy', 'Crime', 'Action', 'Sci-Fi', 'Animation', 'Mystery', 'Reality-TV', 'Documentary', 'Family'],
};
var NO_FILTER = { show: 0, genre: 0, rating: 0, year: 0, sort: 0 };
var filt = { movies: Object.assign({}, NO_FILTER), series: Object.assign({}, NO_FILTER) };
// Rating, year and order (Filters.kt).
var RATINGS = ['Any rating'].concat([5, 6, 7, 8, 9].map(n => '★ ' + n + '+'));
var YEARS = [['Any year']];
for (var yy = YEAR; yy >= 2020; yy--) YEARS.push([String(yy), yy, yy]);
[2010, 2000, 1990, 1980].forEach(y => YEARS.push([y + 's', y, y + 9]));
YEARS.push(['Before 1980', 1, 1979]);
var SORTS = ['Default order', 'Top rated', 'Newest first', 'Oldest first', 'A–Z'];
function refine(items, f) {
  var min = f.rating ? f.rating + 4 : 0, ys = YEARS[f.year];
  var rate = m => (m.rating > 9.7 ? 0 : m.rating || 0); // providers fill in 10 (or 0) when they have none
  var year = m => parseInt(String(m.year || '').slice(0, 4), 10) || +(/\((\d{4})\)/.exec(m.name) || [])[1] || 0;
  var l = items.filter(m => rate(m) >= min && (!f.year || (year(m) >= ys[1] && year(m) <= ys[2])));
  if (f.sort === 1) l.sort((a, b) => rate(b) - rate(a));
  if (f.sort === 2) l.sort((a, b) => year(b) - year(a));
  if (f.sort === 3) l.sort((a, b) => (year(a) || 9999) - (year(b) || 9999));
  if (f.sort === 4) l.sort((a, b) => a.name.toLowerCase() < b.name.toLowerCase() ? -1 : 1);
  return l;
}
// Cinemeta catalog paths for the filter, a few pages deep (Extras.discoverPaths).
function discoverPaths(show, genre, f) {
  var g = genre ? enc(genre) : null, deep = f.rating || f.year || f.sort, ys = YEARS[f.year];
  var pages = (base, n) => { var a = []; for (var i = 0; i < n; i++) a.push(i === 0 ? base : base.indexOf('=') >= 0 ? base + '&skip=' + i * 50 : base + '/skip=' + i * 50); return a; };
  if (show === 'All' && !g && ys[1] > 1) {
    if (ys[1] === ys[2]) return [pages('year/genre=' + ys[1], 10), false];
    var l = [[], [], []]; // a decade: every year's most popular first
    for (var y = ys[2]; y >= ys[1]; y--) pages('year/genre=' + y, 3).forEach((p, i) => l[i].push(p));
    return [[].concat(l[0], l[1], l[2]), false];
  }
  if (show === 'New releases' && !g) return [pages('year/genre=' + YEAR, deep ? 10 : 3).concat(pages('year/genre=' + (YEAR - 1), deep ? 10 : 3)), false];
  if (show === 'New releases') return [pages('top/genre=' + g, deep ? 20 : 8), true];
  if (g) return [pages('top/genre=' + g, deep ? 20 : show === 'Popular' ? 3 : 6), false];
  return [pages('top', deep ? (show === 'Popular' ? 20 : 40) : show === 'Popular' ? 3 : 6), false];
}
function rowApi(movie, paths, recent) { return api(`row?kind=${movie ? 'movie' : 'series'}&paths=${enc(paths.join('|'))}${recent ? '&recent=1' : ''}`).catch(() => []); }

/* ------------------------------------------------------------ Anime (VodScreens.kt AnimeScreen): the playlist's "Anime"
   categories plus Kitsu's catalog, played like any extra series. */
var ANIME_GENRES = ['Action', 'Adventure', 'Comedy', 'Drama', 'Fantasy', 'Horror', 'Mecha', 'Mystery', 'Psychological', 'Romance', 'School', 'Sci-Fi', 'Sports', 'Supernatural', 'Thriller'];
function kitsuPages(base, n) { var a = []; for (var i = 0; i < n; i++) a.push(i === 0 ? base : base.indexOf('=') >= 0 ? base + '&skip=' + i * 20 : base + '/skip=' + i * 20); return a; }
var ANIME_ROWS = [['Trending', ['kitsu-anime-trending']], ['Airing now', kitsuPages('kitsu-anime-airing', 2)], ['Popular', kitsuPages('kitsu-anime-popular', 2)],
  ['Top rated', kitsuPages('kitsu-anime-rating', 2)]].concat(['Action', 'Comedy', 'Fantasy', 'Romance', 'Sci-Fi', 'Sports', 'Mystery', 'Horror'].map(g => [g, ['kitsu-anime-popular/genre=' + g]]));
var animeGenre = 0;
function openAnime(s) { go('anime', v => viewSeries(v, s), true); }
function viewAnime(v) {
  var t = scroller(v), wrap = h('<div class="cat"><div class="pgrid"></div></div>'), grid = $('.pgrid', wrap), g = ANIME_GENRES[animeGenre - 1];
  t.appendChild(wrap);
  var head = grid.appendChild(h('<div class="span"></div>')), bar = head.appendChild(h('<div class="fbar"></div>'));
  bar.appendChild(dropdown(['All genres'].concat(ANIME_GENRES), animeGenre, n => { animeGenre = n; go('anime', VIEWS.anime, false); focus($('.fbar .dd', main)); }));
  var own = g ? Promise.resolve([]) : api('anime-own').catch(() => []);
  if (!g) {
    var col = head.appendChild(h('<div class="crows"></div>'));
    [['In your playlist', null]].concat(ANIME_ROWS).forEach(d => {
      var slot = col.appendChild(h('<div></div>'));
      (d[1] ? api('anime?paths=' + enc(d[1].join('|'))).catch(() => []) : own).then(items => { if (items.length && slot.isConnected) { slot.replaceWith(posterRow(d[0], items, openAnime)); restore(); } else slot.remove(); });
    });
    head.appendChild(h('<div class="alltitle tl">All anime</div>'));
  }
  var skel = [];
  for (var i = 0; i < 24; i++) skel.push(grid.appendChild(skeletonCard()));
  var all = api('anime?paths=' + enc(kitsuPages(g ? 'kitsu-anime-popular/genre=' + g : 'kitsu-anime-popular', 10).join('|'))).catch(() => []);
  Promise.all([own, all]).then(r => {
    if (!alive(v)) return;
    skel.forEach(s => s.remove());
    var seen = {}, items = r[0].concat(r[1]).filter(m => !seen[m.id] && (seen[m.id] = 1));
    items.forEach((m, k) => grid.appendChild(posterCard(m, () => openAnime(m), 'a' + k + ':' + m.id)));
    if (!items.length) grid.appendChild(h('<div class="span center empty" style="position:relative;height:30rem">Nothing here yet</div>'));
    restore();
  });
}

function viewCatalog(v, kind) {
  var movie = kind === 'movies', f = filt[kind], filtered = Object.keys(f).some(k => f[k]);
  var genres = movie ? MOVIE_GENRES : SERIES_GENRES, open = movie ? openMovie : openSeries;
  var t = scroller(v), wrap = h('<div class="cat"><div class="pgrid"></div></div>'), grid = $('.pgrid', wrap);
  t.appendChild(wrap);
  var head = h('<div class="span"></div>');
  grid.appendChild(head);
  var bar = h('<div class="fbar"></div>');
  head.appendChild(bar);
  var pick = (key, options) => { // redraws the page, then focuses the same dropdown again
    var at = bar.children.length;
    bar.appendChild(dropdown(options, f[key], n => {
      f[key] = n;
      if (SHOW[f.show] === 'Recently added') f.genre = 0; // the provider's list has no genres
      go(kind, VIEWS[kind], false);
      focus($$('.fbar .dd', main)[at]);
    }));
  };
  pick('show', SHOW);
  if (SHOW[f.show] !== 'Recently added') pick('genre', ['All genres'].concat(genres));
  pick('rating', RATINGS); pick('year', YEARS.map(y => y[0])); pick('sort', SORTS);
  if (filtered) bar.appendChild(act(h('<a class="dd clr f" tabindex="0"><span class="tm">Clear</span></a>'), () => { Object.assign(f, NO_FILTER); go(kind, VIEWS[kind], false); focus($('.fbar .dd', main)); }));
  if (!filtered) {
    if (movie) head.appendChild(shelf());
    head.appendChild(categoryRows(movie, open));
    head.appendChild(h(`<div class="alltitle tl">${movie ? 'All movies' : 'All series'}</div>`));
  }
  var skel = [];
  for (var i = 0; i < 24; i++) { var s = skeletonCard(); skel.push(s); grid.appendChild(s); }
  var clear = () => { skel.forEach(s => s.remove()); skel = []; };
  var add = (items, from) => items.forEach((m, k) => grid.appendChild(posterCard(m, () => open(m), kind[0] + (from + k) + ':' + m.id)));
  var none = () => { if (!$('.pc.f', grid)) grid.appendChild(h('<div class="span center empty" style="position:relative;height:30rem">Nothing here yet</div>')); };
  if (filtered) {
    var p = SHOW[f.show] === 'Recently added' ? api(`${kind}?sort=added&limit=200`).then(d => d.items)
      : (q => rowApi(movie, q[0], q[1]))(discoverPaths(SHOW[f.show], f.genre ? genres[f.genre - 1] : null, f));
    // The playlist's own have no genres, so they join in only without one. The catalog's come first: they have ratings.
    var own = f.show || f.genre ? [] : api(`${kind}?offset=0&limit=100000`).then(d => d.items).catch(() => []);
    Promise.all([p, own]).then(r => {
      if (!alive(v)) return;
      clear();
      var seen = {}, items = refine(r[0].concat(r[1]).filter(m => !seen[m.id] && (seen[m.id] = 1)), f);
      var more = from => { // a screenful or two at a time
        add(items.slice(from, from + 120), from);
        var cards = $$('.pc.f', grid), trig = cards[cards.length - 8];
        if (from + 120 < items.length) trig._onfocus = () => { trig._onfocus = null; more(from + 120); };
      };
      more(0); none(); restore();
    }).catch(() => { clear(); none(); });
    return;
  }
  var n = 0;
  var page = offset => api(`${kind}?offset=${offset}&limit=56`).then(d => {
    if (!alive(v)) return;
    clear();
    add(d.items, offset);
    var cards = $$('.pc.f', grid);
    n = offset + d.items.length;
    if (n < d.total && cards.length > 8) { var trig = cards[cards.length - 8]; trig._onfocus = () => { trig._onfocus = null; page(n); }; }
    if (offset === 0) { none(); restore(); }
  }).catch(() => { clear(); none(); });
  page(0);
}
// Popular and new first, then the provider's newest, then genres (Cinemeta rows merged with the playlist).
function categoryRows(movie, open) {
  var col = h('<div class="crows"></div>'), kind = movie ? 'movies' : 'series';
  var defs = [['Popular', ['top']], ['New releases', ['year/genre=' + YEAR, 'year/genre=' + (YEAR - 1)]], ['Recently added', null]]
    .concat(ROWS[kind].map(g => [g, ['top/genre=' + g]]));
  defs.forEach(dfn => {
    var slot = h('<div></div>');
    col.appendChild(slot);
    var load = dfn[1] ? rowApi(movie, dfn[1]) : api(`${kind}?sort=added&limit=40`).then(d => d.items).catch(() => []);
    load.then(items => { if (items.length && slot.isConnected) { slot.replaceWith(posterRow(dfn[0], items, open)); restore(); } else slot.remove(); });
  });
  return col;
}
/* Your playlists: poster-collage cards (open = the list, ▶ = play all); a hint when there are none. */
function shelf() {
  var box = h('<div></div>');
  api('lists').then(lists => {
    if (!lists.length) {
      box.appendChild(h(`<div class="hint bm">${ic('playlist_add')}<span>Plan a movie marathon: open any movie and tap the playlist button to add it. Playlists play back to back.</span></div>`));
      return;
    }
    var sh = h('<div class="shelf"><div class="rt tl">Your playlists</div><div class="vp h"><div class="track"></div></div></div>');
    lists.forEach(l => {
      var el = h(`<div class="pl f" tabindex="0" data-k="pl:${esc(l.name)}"><div class="a"><div class="collage"></div><div class="fade"></div>
        <div class="n ll">${l.movies.length} ${l.movies.length === 1 ? 'movie' : 'movies'}</div><div class="play">${ic('play')}</div></div><div class="t tm one"></div></div>`);
      collage($('.collage', el), l.movies);
      $('.t', el).textContent = l.name;
      $('.play', el).addEventListener('click', e => { e.stopPropagation(); playList(l.movies, 0); });
      $('.track', sh).appendChild(act(el, () => go('movies', vv => viewList(vv, l.name), true)));
    });
    box.appendChild(sh);
    restore();
  }).catch(() => {});
  return box;
}
function collage(box, movies) {
  var art = movies.map(m => m.poster).filter(Boolean).slice(0, 4);
  if (!art.length) { box.innerHTML = ic('movie', 'ph'); return; }
  art.forEach(u => { var c = h('<div></div>'); c.appendChild(img(u)); box.appendChild(c); });
}

/* A pill with a menu (D-pad: OK opens, arrows move, Back closes). */
function dropdown(options, selected, onPick, label) {
  var el = act(h(`<a class="dd f" tabindex="0"><span class="tm"></span>${ic('expand')}</a>`), () => menu(el, options, selected, onPick));
  $('span', el).textContent = label || options[selected];
  return el;
}
var popReturn = null;
function openPop(content, from) {
  var p = $('#pop');
  p.innerHTML = '';
  p.appendChild(content);
  p.classList.remove('hidden');
  popReturn = from || document.activeElement;
}
function closePop() {
  var p = $('#pop'), m = p.firstElementChild;
  if (m && m.classList.contains('menu')) { m.classList.add('out'); setTimeout(() => { p.classList.add('hidden'); p.innerHTML = ''; }, 75); }
  else { p.classList.add('hidden'); p.innerHTML = ''; }
  var r = popReturn; popReturn = null;
  if (r && r.isConnected) focus(r);
}
$('#pop').addEventListener('click', e => { if (e.target === $('#pop') || e.target.classList.contains('dlg-bg')) closePop(); });
function menu(anchor, options, selected, onPick) {
  var r = anchor.getBoundingClientRect();
  var m = h('<div class="menu vp min"><div class="track"></div></div>');
  m.style.left = r.left + 'px'; m.style.top = r.bottom + 'px';
  options.forEach((o, i) => {
    var it = h(`<a class="mi f ${i === selected ? 'on' : ''}" tabindex="0"></a>`);
    it.textContent = o;
    $('.track', m).appendChild(act(it, () => { closePop(); if (i !== selected) onPick(i); }));
  });
  openPop(m, anchor);
  var room = window.innerHeight - r.bottom - 16;
  if (m.offsetHeight > room && r.top > room) { m.style.top = ''; m.style.bottom = (window.innerHeight - r.top) + 'px'; m.style.transformOrigin = 'bottom left'; }
  focus($$('.mi', m)[selected] || $('.mi', m));
}

/* ------------------------------------------------------------ movie page (VodScreens.kt MovieDetail) */
function movieVod(m) {
  return { kind: 'movie', id: m.id, ext: m.ext || 'mp4', title: m.name, subtitle: m.year || 'Movie', image: m.poster, key: 'movie:' + m.id, contentKind: 'Movie',
    q: { title: m.name, year: m.year || '', series: 0, id: m.id } };
}
function viewMovie(v, m) {
  var ext = isExt(m.id), t = scroller(v);
  var d = h('<div class="detail"><div class="backdrop"></div><div class="dbody"><div class="dcol"></div></div></div>');
  t.appendChild(d);
  meta('movie', m.name, m.year).then(mm => { var u = mm && (mm.backdrop || mm.poster) || m.poster; if (u) $('.backdrop', d).appendChild(img(u)); if (mm && mm.poster) $('.pimg', d).replaceWith(posterImage(mm.poster, m.rating)); });
  var body = $('.dbody', d), col = $('.dcol', d);
  body.insertBefore(posterImage(m.poster, m.rating), col);
  col.appendChild(iconAction('back', 'Back', '', back));
  col.appendChild(Object.assign(h('<div class="hl"></div>'), { textContent: m.name }));
  col.appendChild(Object.assign(h('<div class="meta-row" style="margin-top:0.6rem"></div>'), { textContent: dot([m.year, m.rating > 0 ? '★ ' + m.rating.toFixed(1) : '']) }));
  var btns = h('<div class="btnrow" style="margin-top:2rem"></div>');
  col.appendChild(btns);
  var vod = movieVod(m);
  api('progress?key=' + enc(vod.key)).then(p => {
    if (!alive(v)) return;
    if (p && p.position_ms > 0) {
      btns.appendChild(pillButton('play', 'Resume ' + hms(p.position_ms), true, () => playVod(vod, p.position_ms)));
      btns.appendChild(pillButton('replay', 'Start over', false, () => playVod(vod, 0)));
    } else btns.appendChild(pillButton('play', 'Play', true, () => playVod(vod, 0)));
    if (PLAY.watch && PLAY.watch.can(m.id)) btns.appendChild(pillButton('groups', 'Watch together', false, () => WATCH.host(() => playVod(vod, p && p.position_ms || 0))));
    if (!ext) {
      var star = iconAction('star_border', 'Add favorite', 'dim', () => api('favorite?kind=movie&id=' + enc(m.id)).then(r => paint(r.on)));
      var paint = on => { star.innerHTML = ic(on ? 'star' : 'star_border'); star.classList.toggle('gold', on); star.classList.toggle('dim', !on); };
      api('fav?kind=movie&id=' + enc(m.id)).then(r => paint(r.on));
      btns.appendChild(star);
      btns.appendChild(iconAction('playlist_add', 'Add to a playlist', '', () => addToList(m)));
    }
    if (!pendingKey) focus($('.pb', btns)); // opens on Play
    restore();
  });
  metaSection(col, 'movie', m.name, m.year);
  similar(col, m);
}
/* v9's "About": plot, facts, trailer, cast (TMDB). Silent when TMDB has nothing. */
function metaSection(col, kind, title, year) {
  var box = h('<div style="padding-top:2rem"></div>');
  col.appendChild(box);
  box.innerHTML = '<div class="mskel"><i class="skel" style="width:90%"></i><i class="skel" style="width:95%"></i><i class="skel" style="width:70%"></i><div class="c"><i class="skel"></i><i class="skel"></i><i class="skel"></i><i class="skel"></i></div></div>';
  meta(kind, title, year).then(m => {
    box.innerHTML = '';
    if (!m) { box.style.paddingTop = '0'; return; }
    if (m.overview) { box.appendChild(h('<div class="lbl ll">PLOT SUMMARY</div>')); box.appendChild(Object.assign(h('<div class="bl"></div>'), { textContent: m.overview })); }
    box.appendChild(h('<div class="lbl ll" style="margin-top:1.6rem">ABOUT</div>'));
    var fact = (n, val) => { if (!val) return; var f = h('<div class="fact bm"><span></span><span></span></div>'); f.children[0].textContent = n; f.children[1].textContent = val; box.appendChild(f); };
    fact('Genre', (m.genres || []).join(', '));
    fact(kind === 'series' ? 'Created by' : 'Director', ((kind === 'series' ? m.created_by : m.director) || []).join(', '));
    fact('Network', (m.networks || []).join(', '));
    fact('Status', m.status);
    if (m.seasons > 0) fact('Seasons', `${m.seasons} seasons · ${m.episodes} episodes`);
    if (m.runtime > 0) fact('Runtime', m.runtime + ' min');
    fact('Released', m.release_date);
    if (m.rating > 0) fact('TMDB rating', '★ ' + m.rating.toFixed(1));
    if (m.trailer_key) {
      var tw = h('<div></div>');
      tw.appendChild(act(h(`<a class="trailer f" tabindex="0">${ic('smart_display')}<span>Watch trailer</span></a>`), () => trailer(m.trailer_key)));
      box.appendChild(tw);
    }
    if (m.cast && m.cast.length) {
      box.appendChild(h('<div class="lbl ll" style="margin-top:1.6rem">CAST</div>'));
      var row = h('<div class="castrow"><div class="vp h"><div class="track"></div></div></div>');
      m.cast.forEach(c => {
        var el = h(`<div class="cm f" tabindex="0"><div class="face">${ic('person', 'ph')}</div><div class="nm lm two"></div><div class="lm muted one"></div></div>`);
        if (c.profile) $('.face', el).appendChild(img(c.profile));
        $('.nm', el).textContent = c.name; $('.muted', el).textContent = c.character;
        $('.track', row).appendChild(act(el, () => { if (c.id > 0) go('movies', vv => viewActor(vv, c), true); }));
      });
      box.appendChild(row);
    }
  });
}
function trailer(key) {
  var w = h(`<div id="trailer"><iframe allow="autoplay; encrypted-media" allowfullscreen src="https://www.youtube.com/embed/${enc(key)}?autoplay=1"></iframe></div>`);
  openPop(w);
}
/* Same collection first, then TMDB's recommendations; only what this playlist has. */
function similar(col, m) {
  if (isExt(m.id)) return;
  api(`similar?title=${enc(m.name)}&year=${enc(m.year || '')}&id=${enc(m.id)}`).then(list => {
    if (!list.length || !col.isConnected) return;
    col.appendChild(h('<div class="lbl ll" style="padding:2.4rem 0 1rem">SIMILAR MOVIES</div>'));
    var row = h('<div class="sim"><div class="vp h"><div class="track"></div></div></div>');
    list.forEach(s => $('.track', row).appendChild(posterCard(s, () => openMovie(s), 'sim:' + s.id)));
    col.appendChild(row);
  }).catch(() => {});
}
/* Pick which of your movie playlists this movie is in, or start a new one with it. */
function addToList(m) {
  api('lists').then(lists => {
    var d = h('<div class="dlg-bg"><div class="dlg"><div class="tl">Add to a playlist</div><div class="bm muted">Movies in a playlist play back to back, in the order you add them.</div></div></div>');
    var box = $('.dlg', d);
    lists.forEach(l => {
      var inIt = l.movies.some(x => x.id === m.id);
      var r = h(`<a class="row f" tabindex="0">${ic(inIt ? 'check_circle' : 'radio_off', inIt ? 'on' : '')}<span class="one" style="flex:1"></span><span class="ll muted">${l.movies.length}</span></a>`);
      $('span', r).textContent = l.name;
      box.appendChild(act(r, () => api(`lists?op=toggle&name=${enc(l.name)}&id=${enc(m.id)}`).then(() => { closePop(); addToList(m); })));
    });
    var nw = h('<div class="new"><input class="field f nr" placeholder="New playlist, e.g. Transformers"><a class="tb f" tabindex="0">Create</a></div>');
    var create = () => { var n = $('input', nw).value.trim(); if (!n) return; api(`lists?op=toggle&name=${enc(n)}&id=${enc(m.id)}`).then(() => { closePop(); addToList(m); }); };
    act($('.tb', nw), create);
    $('input', nw).addEventListener('keydown', e => { if (e.keyCode === 13) create(); });
    box.appendChild(nw);
    box.appendChild(act(h('<a class="tb end f" tabindex="0">Done</a>'), closePop));
    openPop(d);
    focus($('.f', box));
  });
}
/* An actor's films that this playlist has (Meta.kt ActorScreen). */
function viewActor(v, c) {
  var t = scroller(v), box = h('<div class="actor"><div class="pgrid"><div class="span"></div></div></div>');
  t.appendChild(box);
  var head = $('.span', box);
  head.appendChild(iconAction('back', 'Back', '', back));
  var who = h(`<div class="who"><div class="face">${ic('person', 'ph')}</div><div style="padding-left:2rem"><div class="hl" style="font-weight:800"></div><div class="muted">Finding their movies on your playlist…</div></div></div>`);
  if (c.profile) $('.face', who).appendChild(img(c.profile));
  $('.hl', who).textContent = c.name;
  head.appendChild(who);
  focus($('.ia', head));
  api('person?id=' + c.id).then(list => {
    if (!alive(v)) return;
    $('.muted', who).textContent = list.length ? `${list.length} ${list.length === 1 ? 'movie' : 'movies'} on your playlist` : 'None of their movies are on this playlist';
    list.forEach(m => $('.pgrid', box).appendChild(posterCard(m, () => openMovie(m), 'act:' + m.id)));
    restore();
  });
}

/* ------------------------------------------------------------ playlist page (MovieLists.kt) */
function viewList(v, name) {
  var t = scroller(v);
  api('lists').then(lists => {
    if (!alive(v)) return;
    var l = lists.filter(x => x.name === name)[0], movies = l ? l.movies : [];
    if (!l) return back();
    t.innerHTML = '';
    var box = h('<div class="plist"></div>');
    t.appendChild(box);
    var head = h('<div style="padding-bottom:1.2rem"></div>');
    box.appendChild(head);
    head.appendChild(iconAction('back', 'Back', '', back));
    var hd = h(`<div class="plhead"><div class="collage"></div><div class="fade"></div><div class="c"><div class="kick ll">PLAYLIST · ${movies.length} ${movies.length === 1 ? 'MOVIE' : 'MOVIES'}</div><div class="hl one" style="font-weight:800"></div></div></div>`);
    collage($('.collage', hd), movies);
    $('.hl', hd).textContent = name;
    head.appendChild(hd);
    var sure = false, timer, btns = h('<div class="btnrow" style="margin-top:1.4rem"></div>');
    btns.appendChild(pillButton('play', 'Play all', true, () => playList(movies, 0)));
    var del = pillButton('delete', 'Delete playlist', false, () => {
      if (sure) return api('lists?op=delete&name=' + enc(name)).then(() => back());
      sure = true; $('span', del).textContent = 'Tap again to delete';
      clearTimeout(timer); timer = setTimeout(() => { sure = false; $('span', del).textContent = 'Delete playlist'; }, 3000);
    });
    btns.appendChild(del);
    head.appendChild(btns);
    head.appendChild(h('<div class="bm muted" style="margin-top:1rem">Plays top to bottom. Each movie picks up where you left it.</div>'));
    var redraw = k => { pendingKey = k; go('movies', vv => viewList(vv, name), false); };
    movies.forEach((m, i) => {
      var r = h(`<div class="plrow f l1" tabindex="0" data-k="li${i}"><span class="no tm">${i + 1}</span><div class="c"><div class="tm one"></div><div class="bm muted"></div></div></div>`);
      r.insertBefore(posterImage(m.poster, 0), $('.c', r));
      $('.c .tm', r).textContent = m.name;
      $('.c .bm', r).textContent = m.year || '';
      api('progress?key=' + enc('movie:' + m.id)).then(p => { if (p) $('.c .bm', r).textContent = dot([m.year, mins(p.duration_ms - p.position_ms) + ' min left']); });
      act(r, () => playList(movies, i));
      if (i > 0) r.appendChild(iconAction('up', 'Move up', 'dim', () => api(`lists?op=move&name=${enc(name)}&from=${i}&by=-1`).then(() => redraw('li' + (i - 1)))));
      if (i < movies.length - 1) r.appendChild(iconAction('down', 'Move down', 'dim', () => api(`lists?op=move&name=${enc(name)}&from=${i}&by=1`).then(() => redraw('li' + (i + 1)))));
      r.appendChild(iconAction('close', 'Remove from playlist', 'dim', () => api(`lists?op=toggle&name=${enc(name)}&id=${enc(m.id)}`).then(() => redraw('li' + Math.max(0, i - 1)))));
      box.appendChild(r);
    });
    if (!pendingKey) focus($('.pb', btns));
    restore();
  });
}

/* ------------------------------------------------------------ series page (VodScreens.kt EpisodesScreen) */
function epVod(s, e) {
  return { kind: 'series', id: e.id, ext: e.ext || 'mp4', title: s.name + ' · S' + e.season + 'E' + e.number, subtitle: epTitle(e.title, s.name, e.number),
    image: e.image || s.poster, key: 'episode:' + e.id, contentKind: 'Series', seriesId: s.id,
    q: { title: s.name, year: s.year || '', series: 1, season: e.season, episode: e.number, id: s.id } };
}
var seasonOf = {};
function viewSeries(v, s) {
  var ext = isExt(s.id), t = scroller(v);
  var sb = h('<div class="sbody"></div>');
  t.appendChild(sb);
  var d = h('<div class="detail series"><div class="backdrop"></div><div class="dbody"><div class="dcol"></div></div></div>');
  sb.appendChild(d);
  meta('series', s.name, s.year).then(mm => { var u = mm && (mm.backdrop || mm.poster) || s.poster; if (u) $('.backdrop', d).appendChild(img(u)); if (mm && mm.poster) $('.pimg', d).replaceWith(posterImage(mm.poster, s.rating)); });
  var col = $('.dcol', d);
  $('.dbody', d).insertBefore(posterImage(s.poster, s.rating), col);
  var tr = h('<div class="titlerow"><div class="hl one"></div></div>');
  tr.insertBefore(iconAction('back', 'Back', '', back), tr.firstChild);
  $('.hl', tr).textContent = s.name;
  if (!ext) {
    var star = iconAction('star_border', 'Add favorite', 'dim', () => api('favorite?kind=series&id=' + enc(s.id)).then(r => paint(r.on)));
    var paint = on => { star.innerHTML = ic(on ? 'star' : 'star_border'); star.classList.toggle('gold', on); star.classList.toggle('dim', !on); };
    api('fav?kind=series&id=' + enc(s.id)).then(r => paint(r.on));
    tr.appendChild(star);
  }
  col.appendChild(tr);
  col.appendChild(Object.assign(h('<div class="meta-row" style="padding:0.4rem 1.2rem 0"></div>'), { textContent: dot([s.year, s.rating > 0 ? '★ ' + s.rating.toFixed(1) : '']) }));
  var playBox = h('<div class="btnrow" style="padding:1.6rem 1.2rem 0"></div>');
  col.appendChild(playBox);
  metaSection(col, 'series', s.name, s.year);
  var eps = h('<div style="display:flex;flex-direction:column;gap:1rem"></div>');
  sb.appendChild(eps);
  for (var i = 0; i < 6; i++) eps.appendChild(h('<div class="epskel"><i class="skel" style="width:2.4rem;height:1.6rem"></i><div style="flex:1"><i class="skel" style="width:55%;height:1.4rem"></i><i class="skel" style="width:85%;height:1rem;margin-top:0.8rem"></i></div></div>'));
  api('episodes?id=' + enc(s.id)).then(list => {
    if (!alive(v)) return;
    eps.innerHTML = '';
    if (!Array.isArray(list) || !list.length) { eps.appendChild(h('<div class="muted">No episodes found</div>')); return; }
    var seasons = []; list.forEach(e => { if (seasons.indexOf(e.season) < 0) seasons.push(e.season); }); seasons.sort((a, b) => a - b);
    var watched = list.filter(e => e.progress).pop();
    // Resume the last episode watched (the next one once it's finished), else play the first.
    var done = e => e.progress && e.progress.dur > 0 && e.progress.pos > e.progress.dur * 0.92;
    var target = !watched ? list[0] : done(watched) ? (list[list.indexOf(watched) + 1] || watched) : watched;
    var resume = watched && target === watched && !done(watched);
    playBox.appendChild(pillButton('play', `${resume ? 'Resume' : 'Play'} S${target.season}E${target.number}`, true,
      () => playEpisode(s, list, list.indexOf(target))));
    if (PLAY.watch && PLAY.watch.can(target.id)) playBox.appendChild(pillButton('groups', 'Watch together', false, () => WATCH.host(() => playEpisode(s, list, list.indexOf(target)))));
    var show = n => {
      seasonOf[s.id] = n;
      eps.innerHTML = '';
      var inSeason = list.filter(e => e.season === n);
      var pick = h('<div class="spick"></div>');
      var dd = dropdown(seasons.map(x => 'Season ' + x), seasons.indexOf(n), k => { show(seasons[k]); focus($('.spick .dd', eps)); });
      dd.dataset.k = 'season';
      pick.appendChild(dd);
      pick.appendChild(h(`<span class="bm muted" style="margin-left:1.4rem">${inSeason.length} episodes</span>`));
      eps.appendChild(pick);
      inSeason.forEach(e => eps.appendChild(episodeRow(s, list, e, done(e))));
    };
    var first = seasonOf[s.id] != null && seasons.indexOf(seasonOf[s.id]) >= 0 ? seasonOf[s.id] : watched ? watched.season : seasons[0];
    show(first);
    if (!pendingKey) focus($('.pb', playBox));
    restore();
  });
}
function episodeRow(s, list, e, finished) {
  var pr = e.progress && e.progress.dur ? e.progress.pos / e.progress.dur : null;
  var m = dot(['E' + e.number, e.duration > 0 ? Math.round((e.duration + 30) / 60) + ' min' : '',
    finished ? 'Watched' : pr != null ? mins(e.progress.dur - e.progress.pos) + ' min left' : '']).replace(/ · /g, '  ·  ');
  var el = h(`<div class="ep f l1" tabindex="0" data-k="ep${esc(e.id)}"><div class="still"><div class="pp">${ic('play')}</div></div>
    <div class="c"><div class="tm one"></div><div class="m ll ${pr != null && !finished ? 'on' : 'muted'}"></div>${e.plot ? '<div class="d bm muted two"></div>' : ''}</div></div>`);
  var still = $('.still', el);
  // Cinemeta's stills 404 for many shows (metahub): fall back to the show's poster.
  var pic = img(sized(e.image || s.poster, 'w300'), '', null, () => { if (e.image && s.poster) { pic._err = null; pic._src = sized(s.poster, 'w300'); loadImg(pic); } });
  still.insertBefore(pic, still.firstChild);
  if (pr != null) still.appendChild(h(`<div class="bar"><i style="width:${Math.max(3, Math.min(100, pr * 100))}%"></i></div>`));
  $('.tm', el).textContent = epTitle(e.title, s.name, e.number);
  $('.m', el).textContent = m;
  if (e.plot) $('.d', el).textContent = e.plot;
  return act(el, () => playEpisode(s, list, list.indexOf(e)));
}
function playEpisode(s, list, i) {
  var e = list[i], pr = e.progress && e.progress.dur ? e.progress.pos / e.progress.dur : null;
  playVod(epVod(s, e), pr != null && pr < 0.92 ? e.progress.pos : 0, k => list[i + 1 + k] ? epVod(s, list[i + 1 + k]) : null);
}

/* ------------------------------------------------------------ Live TV (LiveScreen.kt) */
var live$ = { cat: store.get('tv_cat') || '', channels: store.get('tv_cat') != null && store.get('tv_cat') !== '', selected: null, cats: null };
function viewLive(v) {
  v.innerHTML = `<div class="livep"><div class="lpanel"></div><div class="preview"><div class="pvid"><div class="center bm">Pick a channel</div></div><div class="pinfo"></div></div></div>`;
  renderPanel(v, 0);
  if (live$.selected) renderPreview(v, live$.selected);
}
// One panel: categories, then that category's channels (slides sideways like the app).
function renderPanel(v, dir) {
  var panel = $('.lpanel', v), old = panel.firstElementChild;
  var mode = h('<div class="lmode"></div>');
  if (dir) mode.classList.add(dir > 0 ? 'from-r' : 'from-l');
  panel.appendChild(mode);
  if (old) { old.classList.add(dir > 0 ? 'from-l' : 'from-r'); setTimeout(() => old.remove(), 300); }
  if (dir) { mode.getBoundingClientRect(); mode.classList.remove('from-r', 'from-l'); }
  if (live$.channels) channelsMode(v, mode); else categoriesMode(v, mode);
}
function categoriesMode(v, mode) {
  mode.innerHTML = '<div class="head tm">Categories</div><div class="catcol vp min"><div class="track"></div></div>';
  var track = $('.track', mode);
  var fill = cats => {
    [{ id: '', name: 'All channels' }].concat(cats).forEach(c => {
      var on = c.id === live$.cat;
      var r = h(`<div class="crow f l2 ${on ? 'on' : ''}" tabindex="0" data-k="cat${esc(c.id)}">${c.icon ? ic(c.icon, c.icon === 'star' ? 'gold' : '') : c.pinned ? ic('pin') : ''}<span class="nm ll one"></span>${c.count != null && c.id ? `<span class="n lm">${c.count}</span>` : ''}</div>`);
      $('.nm', r).textContent = c.name;
      track.appendChild(act(r, () => { live$.cat = c.id; store.set('tv_cat', c.id); live$.channels = true; renderPanel(v, 1); }));
    });
    if (alive(v)) focus($('.crow.on', track) || $('.crow', track));
  };
  if (live$.cats) fill(live$.cats);
  else api('categories').then(c => { live$.cats = c; if (track.isConnected) fill(c); }).catch(() => {});
}
function channelsMode(v, mode) {
  var catName = liveCatName();
  mode.innerHTML = `<div class="chead"><label class="csearch">${ic('search')}<input class="f nr" placeholder=""></label></div><div class="chlist vp min"><div class="track"></div></div>`;
  var input = $('input', mode);
  input.placeholder = 'Search ' + catName;
  input.addEventListener('focus', () => $('.csearch', mode).classList.add('focus'));
  input.addEventListener('blur', () => $('.csearch', mode).classList.remove('focus'));
  $('.chead', mode).insertBefore(iconAction('back', 'Back to categories', '', () => { live$.channels = false; renderPanel(v, -1); }), $('.csearch', mode));
  $('.chead', mode).appendChild(iconAction('guide', 'Guide', 'dim', () => { if (inline) stopPlayer(); go('live', vv => viewGuide(vv, live$.cat, catName), true); }));
  var track = $('.track', mode), list = [], gen = 0, timer;
  var load = (q, focusFirst) => {
    var my = ++gen;
    list = []; track.innerHTML = ''; setTrack(track, 0, false);
    var page = offset => api(`channels?cat=${enc(live$.cat)}&q=${enc(q)}&offset=${offset}&limit=60`).then(d => {
      if (my !== gen || !alive(v)) return;
      var added = [];
      d.items.forEach(c => {
        var i = list.length; list.push(c);
        var sel = live$.selected && live$.selected.id === c.id;
        var el = h(`<div class="chrow f l2 ${sel ? 'on' : ''}" tabindex="0" data-k="ch${esc(c.id)}"><div class="c"><div class="ll one"></div><div class="bm muted one">&nbsp;</div></div>${c.fav ? ic('star') : ''}</div>`);
        el.insertBefore(logo(c.logo, '', c.alt), el.firstChild);
        $('.ll', el).textContent = c.name;
        act(el, () => choose(v, list, i));
        if (i === list.length - 1 && list.length < d.total) el._onfocus = () => { el._onfocus = null; page(list.length); };
        track.appendChild(el); added.push([el, c]);
      });
      if (!list.length) track.appendChild(h(`<div class="muted" style="padding:2rem">${q ? 'No channels match' : 'No channels here'}</div>`));
      // "On now" arrives separately so the list never waits on the guide download.
      if (added.length) api('nows?ids=' + added.map(a => enc(a[1].id)).join(',')).then(nows => {
        added.forEach(a => { if (nows[a[1].id]) $('.bm', a[0]).textContent = nows[a[1].id]; });
      }).catch(() => {});
      if (focusFirst && offset === 0) focus($('.chrow.on', track) || $('.chrow', track));
    });
    page(0);
  };
  input.addEventListener('input', () => { clearTimeout(timer); timer = setTimeout(() => load(input.value.trim(), false), 250); });
  load('', true);
}
// First press plays in the preview; pressing the playing channel again goes full screen.
function choose(v, list, i) {
  var c = list[i];
  var already = live && inline && live.list[live.i] && live.list[live.i].id === c.id;
  live$.selected = c;
  $$('.chrow', v).forEach(r => r.classList.toggle('on', r.dataset.k === 'ch' + c.id));
  renderPreview(v, c);
  if (already) return toFull();
  playLive(list, i, true);
}
function renderPreview(v, c) {
  var info = $('.pinfo', v);
  info.innerHTML = '<div class="pname"><div class="tl one"></div></div><div class="guide"></div>';
  $('.tl', info).textContent = c.name;
  var star = iconAction(c.fav ? 'star' : 'star_border', 'Add favorite', c.fav ? 'gold' : 'dim', () => api('favorite?kind=live&id=' + enc(c.id)).then(r => {
    c.fav = r.on; star.innerHTML = ic(r.on ? 'star' : 'star_border'); star.classList.toggle('gold', r.on); star.classList.toggle('dim', !r.on);
    var row = byKey('ch' + c.id);
    if (row) { var s = $(':scope > .ic', row); if (r.on && !s) row.insertAdjacentHTML('beforeend', ic('star')); if (!r.on && s) s.remove(); }
  }));
  $('.pname', info).appendChild(star);
  var g = $('.guide', info);
  api('epg?id=' + enc(c.id)).then(list => {
    if (!info.isConnected) return;
    var now = Date.now() / 1000, shown = list.filter(p => p.end > now).slice(0, 40);
    if (!shown.length) { g.innerHTML = '<div class="muted" style="padding:0.8rem">No guide information</div>'; return; }
    var dayOf = s => new Date(s * 1000).toLocaleDateString(undefined, { weekday: 'long', month: 'short', day: 'numeric' });
    var lastDay = dayOf(now);
    shown.forEach(p => {
      var day = dayOf(p.start);
      if (day !== lastDay) { lastDay = day; g.appendChild(Object.assign(h('<div class="day lm"></div>'), { textContent: day.toUpperCase() })); }
      if (p.start <= now) {
        var n = h(`<div class="now"><div class="top"><span class="tag">NOW</span><span class="when ll">${clock(p.start)} – ${clock(p.end)}</span><span class="lm muted">${Math.max(1, Math.floor((p.end - now) / 60))} min left</span></div>
          <div class="tl two" style="margin-top:0.8rem"></div>${p.desc ? '<div class="bm muted" style="margin-top:0.4rem;display:-webkit-box;-webkit-line-clamp:3;-webkit-box-orient:vertical;overflow:hidden"></div>' : ''}
          <div class="prog"><i style="width:${Math.min(100, (now - p.start) / Math.max(1, p.end - p.start) * 100)}%"></i></div></div>`);
        $('.tl', n).textContent = p.title;
        if (p.desc) $('.bm', n).textContent = p.desc;
        g.appendChild(n);
      } else {
        var r = h(`<div class="tline"><span class="tm0 ll">${clock(p.start)}</span><div class="rail"><i></i></div><div class="c"><div class="bl one"></div><div class="lm muted">${Math.max(1, Math.round((p.end - p.start) / 60))} min</div></div>${ic('bell')}</div>`);
        $('.bl', r).textContent = p.title;
        g.appendChild(r);
      }
    });
  }).catch(() => {});
}

/* ------------------------------------------------------------ Guide (GuideScreen.kt): the category's channels against
   the next 3 hours; 30 channels at a time, more near the end. Tap a show or a channel to watch it. */
function liveCatName() { return live$.cat === '' ? 'All channels' : ((live$.cats || []).filter(c => c.id === live$.cat)[0] || {}).name || 'channels'; }
function viewGuide(v, catId, catName) {
  var t = scroller(v), box = t.appendChild(h('<div class="guidev"><div class="ghead"></div><div class="gtimes"></div><div class="grows"></div></div>'));
  var span = 3 * 3600, start = Math.floor(Date.now() / 1000 / 1800) * 1800, pct = s => Math.max(0, Math.min(100, (s - start) / span * 100));
  $('.ghead', box).appendChild(iconAction('back', 'Back', '', back));
  $('.ghead', box).appendChild(Object.assign(h('<div class="hl one"></div>'), { textContent: catName || 'Guide' }));
  for (var k = 0; k < 6; k++) $('.gtimes', box).appendChild(Object.assign(h(`<span class="ll muted" style="left:${k * 100 / 6}%"></span>`), { textContent: clock(start + k * 1800) }));
  var rows = $('.grows', box), list = [];
  var page = offset => api(`channels?cat=${enc(catId || '')}&offset=${offset}&limit=30`).then(d => {
    if (!alive(v)) return;
    d.items.forEach(c => {
      var i = list.length; list.push(c);
      var r = rows.appendChild(h(`<div class="grow"><div class="gch f l1" tabindex="0" data-k="g${esc(c.id)}"><div class="ll two"></div></div><div class="gline"><div class="gnow"></div></div></div>`));
      var ch = $('.gch', r), line = $('.gline', r);
      ch.insertBefore(logo(c.logo, '', c.alt), ch.firstChild);
      $('.ll', ch).textContent = c.name;
      act(ch, () => playLive(list, i));
      $('.gnow', r).style.left = pct(Date.now() / 1000) + '%';
      api('epg?id=' + enc(c.id)).then(e => {
        var shown = e.filter(p => p.end > start && p.start < start + span);
        if (!shown.length) { line.appendChild(Object.assign(h('<div class="gp none bm muted">No guide information</div>'), { style: 'left:0;width:100%' })); return; }
        shown.forEach(p => {
          var now = Date.now() / 1000, on = p.start <= now && p.end > now;
          var b = line.appendChild(h(`<div class="gp f l1 ${on ? 'now' : ''}" tabindex="0"><div class="tm one"></div><div class="lm muted one"></div></div>`));
          b.style.left = pct(p.start) + '%'; b.style.width = (pct(p.end) - pct(p.start)) + '%';
          $('.tm', b).textContent = p.title; $('.lm', b).textContent = clock(p.start) + ' – ' + clock(p.end);
          act(b, () => playLive(list, i));
        });
      }).catch(() => {});
      if (i === offset + d.items.length - 1 && list.length < d.total) ch._onfocus = () => { ch._onfocus = null; page(list.length); };
    });
    if (!offset) { if (!list.length) rows.appendChild(h('<div class="muted" style="padding:2rem">No channels here</div>')); if (!pendingKey) focus($('.gch', rows) || $('.ia', box)); restore(); }
  });
  page(0);
}

/* ------------------------------------------------------------ Settings (Settings.kt AccountSection, web) */
function viewSettings(v) {
  var A = window.ACCOUNT, t = scroller(v), box = h('<div class="set"><div class="hl">Settings</div></div>');
  t.appendChild(box);
  var group = title => { box.appendChild(Object.assign(h('<div class="lbl ll"></div>'), { textContent: title })); return box.appendChild(h('<div class="grp"></div>')); };
  var row = (g, icon, title, sub, fn, key) => {
    var line = g.appendChild(h('<div class="line"></div>'));
    var r = line.appendChild(h(`<div class="srow ${fn ? 'f l1' : ''}" ${fn ? 'tabindex="0"' : ''} ${key ? `data-k="${esc(key)}"` : ''}>${ic(icon)}<div class="c"><div class="tm one"></div><div class="bm muted one"></div></div></div>`));
    $('.tm', r).textContent = title; $('.bm', r).textContent = sub || '';
    if (fn) act(r, fn);
    return r;
  };
  // Destructive actions take a second press (no browser dialogs: they break full screen and TV remotes).
  var twice = (el, label, again, fn) => {
    var sure = false, tm;
    return () => {
      if (sure) return fn();
      sure = true; el.classList.add('warn'); label(again);
      clearTimeout(tm); tm = setTimeout(() => { sure = false; el.classList.remove('warn'); label(null); }, 3000);
    };
  };
  var day = s => new Date(s * 1000).toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' });

  var g = group('PLAYLISTS');
  A.list().forEach(p => {
    var r = row(g, 'playlist_play', p.name, p.active ? 'Playing' : p.host, () => { if (!p.active) { toast('Switching to ' + p.name + '…'); A.use(p.id); } }, 'pl' + p.id);
    if (p.active) r.appendChild(h(`<span class="on">${ic('check_circle')}</span>`));
    var del = h(`<a class="ia f dim" tabindex="0" aria-label="${esc('Remove ' + p.name)}">${ic('delete')}</a>`);
    act(del, twice(del, x => { del.setAttribute('aria-label', x || 'Remove ' + p.name); if (x) toast(x); }, 'Press again to remove ' + p.name,
      () => A.remove(p.id).then(() => goTab('settings'))));
    r.parentNode.appendChild(del);
    A.info(p.id).then(u => {
      if (!u || !r.isConnected) return;
      $('.bm', r).textContent = dot([p.active ? 'Playing' : p.host, u.status && u.status !== 'Active' ? u.status : '', +u.exp_date ? 'Expires ' + day(+u.exp_date) : '']);
    });
  });
  var form = h(`<form class="sform hidden" autocomplete="on">
    <input class="field f nr" name="host" placeholder="Server URL or M3U link" autocapitalize="off" spellcheck="false" inputmode="url">
    <input class="field f nr" name="user" placeholder="Username" autocomplete="username" autocapitalize="off" spellcheck="false">
    <input class="field f nr" name="pass" placeholder="Password" type="password" autocomplete="current-password">
    <div class="btnrow"><a class="pb primary f" tabindex="0">${ic('add')}<span>Add playlist</span></a><span class="err bm muted" aria-live="polite"></span></div></form>`);
  var submit = () => A.add(form.host.value, form.user.value, form.pass.value, x => { $('.err', form).textContent = x; }).then(ok => { if (ok) location.reload(); });
  act($('.pb', form), submit);
  $$('input', form).forEach(i => i.addEventListener('keydown', e => { if (e.keyCode === 13) { e.preventDefault(); submit(); } }));
  form.onsubmit = e => { e.preventDefault(); submit(); };
  row(g, 'add', 'Add playlist', '', () => { form.classList.toggle('hidden'); if (!form.classList.contains('hidden')) focus(form.host); });
  g.appendChild(form);

  // Companion: one Continue Watching with the app on a PC or phone (the app shows its code in Settings > Companion).
  var cg = group('COMPANION'), pr = A.paired();
  if (pr) {
    var un = row(cg, 'link', 'Paired with ' + (pr.label || pr.device_id), 'Continue Watching is shared', null);
    var unb = h('<a class="ia f dim" tabindex="0" aria-label="Unpair">' + ic('close') + '</a>');
    act(unb, twice(unb, x => { if (x) toast(x); }, 'Press again to unpair', () => A.unpair().then(() => goTab('settings'))));
    un.parentNode.appendChild(unb);
  } else {
    var pf = h(`<div class="sform"><div class="btnrow"><input class="field f nr" placeholder="The app's device code" autocapitalize="characters" spellcheck="false" maxlength="12">
      <a class="pb f" tabindex="0">${ic('link')}<span>Pair</span></a></div><span class="err bm muted" aria-live="polite"></span></div>`);
    var pair = () => { $('.err', pf).textContent = 'Pairing…'; A.pair($('input', pf).value).then(r => { if (!r.companion) $('.err', pf).textContent = r.error || "Couldn't pair"; else { toast('Paired'); goTab('settings'); } }); };
    act($('.pb', pf), pair);
    $('input', pf).addEventListener('keydown', e => { if (e.keyCode === 13) { e.preventDefault(); pair(); } });
    row(cg, 'link', 'Pair with the app', 'Continue Watching on both', null);
    cg.appendChild(pf);
  }

  var d = A.device(), dg = group('THIS BROWSER');
  var code = row(dg, 'live_tv', A.code(), d && d.expires_at ? 'Activation expires ' + day(Date.parse(d.expires_at) / 1000) : 'Device code');
  code.classList.add('code');
  row(dg, 'refresh', 'Refresh lists', '', () => A.refresh());
  var out = row(dg, 'logout', 'Sign out', 'Removes your playlists and history from this browser', null);
  out.classList.add('f', 'l1', 'danger'); out.tabIndex = 0;
  act(out, twice(out, x => { $('.tm', out).textContent = x || 'Sign out'; }, 'Press again to sign out', () => A.signOut()));
  restore();
}

/* ------------------------------------------------------------ Search (SearchScreen.kt): recent searches, genres and what's
   popular until you type; then a top result, and a grid per kind behind the chips. */
var lastQuery = '', searchKind = 'All', RECENT = 'zp.recentSearches';
var TILES = [['Action', 12], ['Comedy', 40], ['Horror', 350], ['Sci-Fi', 200], ['Romance', 325], ['Thriller', 260], ['Animation', 165], ['Family', 95], ['Crime', 225], ['Documentary', 185]];
function recentSearches() { try { return JSON.parse(store.get(RECENT)) || []; } catch (e) { return []; } }
function rememberSearch() {
  var q = lastQuery.trim();
  if (q.length > 1) store.set(RECENT, JSON.stringify([q].concat(recentSearches().filter(x => x.toLowerCase() !== q.toLowerCase())).slice(0, 10)));
}
// How well a title answers the search: 3 the same, 2.5 starts with it (whole words), 2 starts with it, 1 has it somewhere.
function nameScore(name, query) {
  var f = s => s.toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g, '').replace(/[^\p{L}\p{N}+]+/gu, ' ').trim();
  var n = f(String(name).replace(/\(\d{4}\)\s*$/, '')), q = f(query);
  return !q ? 0 : n === q ? 3 : n.indexOf(q + ' ') === 0 ? 2.5 : n.indexOf(q) === 0 ? 2 : n.indexOf(q) > 0 ? 1 : 0;
}
function viewSearch(v) {
  var t = scroller(v), box = h(`<div class="search"><div class="sbox">${ic('search')}<input class="field f nr" placeholder="Movies, series, anime, channels…" aria-label="Search" enterkeyhint="search" autocomplete="off" spellcheck="false">
    <a class="ia f sx" tabindex="0" aria-label="Clear search">${ic('close')}</a></div><div class="chips"></div><div class="rows"></div></div>`);
  t.appendChild(box);
  var input = $('input', box), chips = $('.chips', box), res = $('.rows', box), timer, xtimer, gen = 0, found = null;
  input.value = lastQuery;
  var set = q => { input.value = q; run(); focus(input); };
  var pill = (text, on, fn, icon, key) => act(h(`<a class="chip ll f${on ? ' on' : ''}" tabindex="0" data-k="${esc(key)}">${icon ? ic(icon) : ''}<span class="one">${esc(text)}</span></a>`), fn);
  var skeleton = () => { var s = h('<div class="skrow"></div>'); for (var i = 0; i < 6; i++) s.appendChild(skeletonCard()); return s; };
  // A redraw keeps the focus on the same item.
  var clear = () => { if (!pendingKey && box.contains(document.activeElement)) pendingKey = keyOf(document.activeElement); res.innerHTML = ''; chips.innerHTML = ''; };
  var run = () => {
    var q = input.value.trim(), my = ++gen;
    if (q !== lastQuery.trim()) searchKind = 'All';
    lastQuery = input.value;
    clearTimeout(xtimer);
    $('.sx', box).classList.toggle('hidden', !lastQuery);
    if (q.length < 2) { found = null; return browse(); }
    if (!found) { clear(); res.appendChild(skeleton()); }
    api('search?q=' + enc(q)).catch(() => ({ channels: [], movies: [], series: [] })).then(r => {
      if (my !== gen || !alive(v)) return;
      var show = (x, done) => {
        found = { Movies: r.movies.concat(x.movies || []), Series: r.series.concat(x.series || []), Anime: x.anime || [], Channels: r.channels, done: done };
        draw(q);
      };
      show({}, false);
      xtimer = setTimeout(() => api('search-extra?q=' + enc(q)).catch(() => ({})).then(x => { if (my === gen && alive(v)) show(x, true); }), 500);
    });
  };
  // Nothing typed yet, or nothing found.
  var browse = none => {
    clear();
    var recent = recentSearches(), my = gen;
    if (none) {
      var no = h('<div class="nores"><div class="tl"></div><div class="bm muted">Check the spelling, or try fewer words.</div></div>');
      $('.tl', no).textContent = `No results for “${none}”`;
      res.appendChild(no);
    } else {
      if (recent.length) {
        var rs = section('Recent searches', [act(h('<a class="seeall tm f" tabindex="0">Clear</a>'), () => { store.set(RECENT, '[]'); browse(); focus(input); })]);
        rs._track.classList.add('pills');
        recent.forEach(q => rs._track.appendChild(pill(q, false, () => set(q), 'history', 'rs' + q)));
        res.appendChild(rs);
      }
      var gs = h('<section class="vi"><div class="rt tl">Browse movies by genre</div><div class="tiles"></div></section>');
      TILES.forEach(x => $('.tiles', gs).appendChild(act(h(`<a class="tile tm f" tabindex="0" data-k="g${x[0]}" style="background:linear-gradient(120deg,hsl(${x[1]},45%,40%),hsl(${(x[1] + 25) % 360},48%,17%))">${x[0]}</a>`), () => {
        filt.movies = Object.assign({}, NO_FILTER, { genre: MOVIE_GENRES.indexOf(x[0]) + 1 });
        go('movies', VIEWS.movies, true); focus($('.fbar .dd', main));
      })));
      res.appendChild(gs);
    }
    [['Popular movies', true], ['Popular series', false]].forEach(r => {
      var slot = res.appendChild(h('<div></div>'));
      rowApi(r[1], ['top']).then(items => {
        if (my !== gen || !slot.isConnected) return;
        if (items.length) { slot.replaceWith(posterRow(r[0], items, r[1] ? openMovie : openSeries)); restore(); } else slot.remove();
      });
    });
    restore();
  };
  var draw = q => {
    var f = found, kinds = ['Movies', 'Series', 'Anime', 'Channels'].filter(k => f[k].length);
    if (!kinds.length) { if (f.done) browse(q); else { clear(); res.appendChild(skeleton()); } return; }
    clear();
    var kind = kinds.indexOf(searchKind) < 0 ? 'All' : searchKind;
    ['All'].concat(kinds).forEach(k => chips.appendChild(pill(k === 'All' ? k : k + '  ' + f[k].length, k === kind, () => { searchKind = k; draw(q); }, null, 'chip' + k)));
    var opens = { Movies: openMovie, Series: openSeries, Anime: openAnime };
    var open = k => m => { rememberSearch(); opens[k](m); };
    var channels = () => { if (f.Channels.length) { var c = channelRow('Channels', f.Channels); c.addEventListener('click', rememberSearch, true); res.appendChild(c); } };
    if (kind === 'Channels') { channels(); $('.vp', res).className = 'chgrid'; } else if (kind !== 'All') {
      var g = res.appendChild(h('<div class="cat"><div class="pgrid"></div></div>'));
      f[kind].forEach(m => $('.pgrid', g).appendChild(posterCard(m, () => open(kind)(m), 's' + kind + m.id)));
    } else {
      // The best title by name, the better rated of two alike; a channel only when it answers better ("cnn").
      var top = null, best = 0, rate = m => (m.rating > 9.7 ? 0 : m.rating || 0);
      ['Movies', 'Series', 'Anime'].forEach(k => f[k].forEach(m => { var s = nameScore(m.name, q); if (s && s * 100 + rate(m) > best) { best = s * 100 + rate(m); top = [k, m]; } }));
      var first = Math.max.apply(null, [0].concat(f.Channels.map(c => nameScore(c.name, q)))) > (top ? nameScore(top[1].name, q) : 0);
      if (first) channels(); else if (top) res.appendChild(topResult(top[0], top[1], () => open(top[0])(top[1])));
      ['Movies', 'Series', 'Anime'].forEach(k => { if (f[k].length) res.appendChild(posterRow(k, f[k], open(k))); });
      if (!first) channels();
      if (!f.done) res.appendChild(skeleton());
    }
    restore();
  };
  input.addEventListener('input', () => { clearTimeout(timer); timer = setTimeout(run, 200); });
  input.addEventListener('keydown', e => { if (e.keyCode === 13) { rememberSearch(); if (TOUCH) input.blur(); } });
  act($('.sx', box), () => set(''));
  var coming = pendingKey;
  run();
  if (!coming && !TOUCH && !isTvBrowser) setTimeout(() => { if (alive(v)) focus(input); }, 30);
}
function topResult(kind, m, onOpen) {
  var el = h(`<div class="top f" tabindex="0" data-k="top"><div class="bg"></div><div class="c"><div class="lm k">TOP RESULT</div><div class="hl two"></div><div class="bm muted s"></div><div class="bm two o"></div></div></div>`);
  var rate = m.rating > 0 && m.rating <= 9.7 ? '★ ' + m.rating.toFixed(1) : '';
  el.insertBefore(posterImage(m.poster), $('.c', el));
  $('.hl', el).textContent = m.name;
  $('.s', el).textContent = dot([{ Movies: 'Movie', Series: 'Series', Anime: 'Anime' }[kind], String(m.year || '').slice(0, 4), rate]);
  meta(kind === 'Movies' ? 'movie' : 'series', m.name, m.year).then(x => {
    var u = (x && x.backdrop) || m.poster;
    if (u) $('.bg', el).appendChild(img(u));
    $('.o', el).textContent = (x && x.overview) || '';
  });
  return act(el, onOpen);
}

/* ------------------------------------------------------------ player */
var video = $('#video'), player = $('#player'), engine = null, live = null, vodItem = null, nextOf = null, saveTimer = null, osdTimer = null, inline = false;
function playerFull() { return !player.classList.contains('hidden') && !inline; }
function loadScript(src, cb) {
  if (loadScript[src]) return cb();
  var s = document.createElement('script'); s.src = src;
  s.onload = () => { loadScript[src] = true; cb(); }; s.onerror = () => cb(new Error('load'));
  document.head.appendChild(s);
}
function teardown() {
  bufAt = 0; // a buffering spell ends with its stream
  if (engine) { try { engine.destroy(); } catch (e) {} engine = null; }
  video.removeAttribute('src'); try { video.load(); } catch (e) {}
}
// Poster + title + spinner until the first frame, instead of a black screen.
function loading(title, image) {
  var l = $('#loading');
  l.classList.remove('out');
  l.style.backgroundImage = image ? `url("${String(image).replace(/"/g, '%22')}")` : '';
  $('.lt', l).textContent = title || '';
}
function replay(el) { el.style.animation = 'none'; el.getBoundingClientRect(); el.style.animation = ''; }
// Full screen opens like the app's player: fade in + scale up from 0.94.
function open(title, image) {
  inline = false; player.classList.remove('inline'); player.removeAttribute('style');
  player.classList.remove('hidden'); replay(player);
  goFull(); loading(title, image);
}
/* Live preview: the same video, laid over the Live page's preview box (keys stay with the page). */
var placeTimer = null;
function placeInline() {
  if (!inline) return; // a late tick after going full screen must not shrink it again
  var box = $('.view:not(.leave) .pvid', main);
  if (!box) return;
  var r = box.getBoundingClientRect();
  player.style.left = r.left + 'px'; player.style.top = r.top + 'px'; player.style.width = r.width + 'px'; player.style.height = r.height + 'px';
  player.style.right = 'auto'; player.style.bottom = 'auto';
}
function trackInline() { var n = 0; clearInterval(placeTimer); placeTimer = setInterval(() => { placeInline(); if (++n > 25) clearInterval(placeTimer); }, 16); }
window.addEventListener('resize', () => { if (inline) placeInline(); });
function toInline() {
  hideOsd();
  inline = true; player.classList.add('inline'); trackInline();
  var row = live && byKey('ch' + live.list[live.i].id);
  if (row) focus(row); else pageFocus();
}
function toFull() { inline = false; player.classList.remove('inline'); player.removeAttribute('style'); replay(player); goFull(); showOsd(); focus($('#osd .f')); }

var fsAuto = true, isTvBrowser = /Tizen|Web0S|webOS|SMART-TV|SmartTV|NetCast|BRAVIA|AFT/i.test(navigator.userAgent);
function isFull() { return !!(document.fullscreenElement || document.webkitFullscreenElement); }
function goFull() {
  if (!fsAuto || isFull()) return;
  var d = document.documentElement, f = d.requestFullscreen || d.webkitRequestFullscreen;
  try { var p = f && f.call(d); if (p && p.catch) p.catch(() => {}); } catch (e) {}
}
function toggleFull() {
  if (!isFull()) { fsAuto = true; return goFull(); }
  fsAuto = false; // turned off on purpose: stop asking
  var x = document.exitFullscreen || document.webkitExitFullscreen;
  try { var p = x && x.call(document); if (p && p.catch) p.catch(() => {}); } catch (e) {}
}
// Player controls: round icon buttons; the focused/hovered one shows its name above it (app.css .osd .ib).
function roundBtn(icon, label, c, fn) { return act(h(`<a class="btn ib f" tabindex="0" data-c="${c}" aria-label="${label}">${ic(icon)}</a>`), fn); }
function setRound(b, icon, label) { if (b && b.getAttribute('aria-label') !== label) { b.innerHTML = ic(icon); b.setAttribute('aria-label', label); } }
function paintFsBtn() { setRound($('#osd [data-c="fs"]'), isFull() ? 'fullscreen_exit' : 'fullscreen', isFull() ? 'Exit full screen' : 'Full screen'); }
function fsButton() { var b = roundBtn('fullscreen', 'Full screen', 'fs', toggleFull); setRound(b, isFull() ? 'fullscreen_exit' : 'fullscreen', isFull() ? 'Exit full screen' : 'Full screen'); return b; }
video.addEventListener('playing', () => { $('#loading').classList.add('out'); });

function startHls(url) {
  // Safari's own HLS player first (needs no CORS, plays HEVC/Dolby audio); hls.js elsewhere.
  if (video.canPlayType('application/vnd.apple.mpegurl') && (!window.MediaSource || /Apple/.test(navigator.vendor || ''))) { slog('  player: browser HLS'); video.src = url; var p0 = video.play(); if (p0 && p0.catch) p0.catch(() => {}); return; }
  loadScript(PLAY.base + 'hls.js', err => {
    if (err || !window.Hls || !Hls.isSupported()) { slog('  player: browser (no hls.js)'); video.src = url; video.play(); return; }
    slog('  player: hls.js');
    engine = new Hls({ maxBufferLength: 12, backBufferLength: 10 });
    engine.on(Hls.Events.ERROR, (e, d) => {
      if (!d.fatal) return;
      slog('  hls.js fatal: ' + d.type + ' / ' + d.details + (d.response && d.response.code ? ' (HTTP ' + d.response.code + ')' : ''));
      if (vodItem) return vodFailed(); var c = live && live.list[live.i];
      if (c && liveReopen(c, 'hls.js ' + d.details)) return;
      teardown(); if (c) liveCause(c);
    });
    engine.loadSource(url); engine.attachMedia(video); video.play();
  });
}
// Live: MPEG-TS through the PC (first frame in ~1-2 s, survives provider session cuts); HLS if this TV can't run mpegts.js.
function startLive(c, retries) {
  teardown();
  if (!retries && !(stat && stat.c === c && stat.reopening)) { liveEnd('changed channel'); stat = { c: c, t0: Date.now(), reopens: 0, buffers: 0, bufMs: 0 }; slog('Live ▶ ' + c.name + ' (#' + c.id + ')'); }
  if (stat) { stat.open = Date.now(); stat.reopening = false; }
  var id = enc(c.id), ts = PLAY.live(c.id, 'ts'), m3u8 = PLAY.live(c.id, 'm3u8'); // straight from the provider
  if (!retries) api('watched?id=' + id);
  watchLive(c, retries || 0);
  // web: a provider that blocks web players never errors, it just never starts. Say so after 20 s.
  clearTimeout(startLive.timer);
  startLive.timer = setTimeout(() => { if (live && live.list[live.i] === c && video.readyState < 3) { slog('  no picture in 20 s'); teardown(); liveCause(c); } }, 20000);
  // A browser with its own HLS player plays the provider's stream without CORS, so it goes first (web).
  // If that player fails (it can't read this stream), mpegts.js / hls.js get their turn.
  var mse = () => loadScript(PLAY.base + 'mpegts.js', err => {
    if (err || !window.mpegts || !mpegts.isSupported()) return startHls(m3u8);
    slog('  player: mpegts.js');
    engine = mpegts.createPlayer({ type: 'mpegts', isLive: true, url: ts },
      { enableStashBuffer: false, enableWorker: true, lazyLoad: false, liveBufferLatencyChasing: true, liveBufferLatencyMaxLatency: 4, liveBufferLatencyMinRemain: 1, autoCleanupSourceBuffer: true });
    engine.on(mpegts.Events.ERROR, (type, detail, info) => {
      var what = 'mpegts.js error: ' + type + ' / ' + detail + (info && (info.code || info.msg) ? ' (' + [info.code, info.msg].filter(Boolean).join(' ') + ')' : '');
      if (liveReopen(c, what)) return; // it was playing: a session cut, not a stream TS can't play
      slog('  ' + what + ', trying HLS'); teardown(); startHls(m3u8);
    });
    engine.attachMediaElement(video); engine.load();
    var p = video.play(); if (p && p.catch) p.catch(() => {});
  });
  var native = video.canPlayType('application/vnd.apple.mpegurl');
  if (window.MediaSource && !native) return mse();
  slog('  player: browser ' + (native ? 'HLS' : 'TS'));
  video.src = native ? m3u8 : ts;
  var p = video.play();
  if (p && p.catch) p.catch(() => { if (window.MediaSource && live && live.list[live.i] === c && !engine) { teardown(); mse(); } });
}
// Provider session cuts (some panels every ~5-25 s): the browser's player (Tizen/webOS HLS, hls.js, mpegts.js) just
// freezes, there's no relay to splice like the app's. A channel that played and then stops moving for 2 s is
// reopened (a fresh session). 5 reopens in a row that each bring back under 1 s of picture (a channel that never comes back is the 20 s start timer's): it's really down.
// ponytail: 2 s is the floor before ordinary buffering hiccups start costing a reopen; seamless needs a relay (the PC's /tv).
function watchLive(c, retries) {
  clearInterval(watchLive.timer);
  var w = watchLive.cur = { c: c, retries: retries, played: 0 }, last = video.currentTime, since = Date.now();
  watchLive.timer = setInterval(() => {
    if (!live || live.list[live.i] !== c) return clearInterval(watchLive.timer);
    var t = video.currentTime, now = Date.now();
    if ((video.paused && !video.ended && !video.error) || t !== last) { if (t > last && t - last < 5) w.played += t - last; last = t; since = now; return; }
    if (!w.played || now - since < 2000) return; // not started yet (the 20 s start timer covers that) or a short hiccup
    liveReopen(c, video.error ? 'video error ' + video.error.code : 'no new video for 2 s');
  }, 500);
}
// A channel that showed a picture and then stopped (a freeze, or the provider cutting the session so the player
// errors): open it again from the start, on the same player order (TS first), like leaving and coming back.
// False when it never showed a picture: the caller's own fallback (TS -> HLS, the start timer) handles that.
function liveReopen(c, why) {
  var w = watchLive.cur;
  if (!w || w.c !== c || !w.played || !live || live.list[live.i] !== c) return false;
  clearInterval(watchLive.timer); watchLive.cur = null;
  var n = w.played >= 1 ? 0 : w.retries + 1;
  if (stat && stat.c === c) stat.reopens++;
  slog('  stopped after ' + w.played.toFixed(1) + ' s of picture (' + why + (navigator.onLine === false ? ', network offline' : '') + '), reopening' + (n ? ' (' + n + ' in a row with under 1 s of picture)' : ''));
  if (n >= 5) { slog('  gave up: keeps stopping'); teardown(); liveEnd('gave up: keeps stopping'); toast('This channel keeps stopping. Try another channel'); return true; }
  if (stat) stat.reopening = true;
  startLive(c, n);
  return true;
}
/* Stream log (backend.js dlog -> this browser, /connect, R2): every live channel's start, which player, time to
   picture, buffering, freezes/reopens, errors with their cause, and a summary when it ends. */
var slog = m => { if (PLAY.log) PLAY.log(m); };
var stat = null; // the live channel being watched: { c, t0, open, reopens, buffers, bufMs, waitAt, reopening }
var dur = ms => { var s = Math.round(ms / 1000); return (s >= 3600 ? Math.floor(s / 3600) + 'h' : '') + (s >= 60 ? Math.floor(s / 60) % 60 + 'm' : '') + s % 60 + 's'; };
function liveEnd(why) {
  if (!stat) return;
  var t = stat; stat = null;
  slog('Live ■ ' + t.c.name + ': watched ' + dur(Date.now() - t.t0) + ', ' + t.reopens + ' freeze' + (t.reopens === 1 ? '' : 's') +
    ' (reopened), ' + t.buffers + ' buffering (' + dur(t.bufMs) + ')' + (t.open ? ', never showed a picture' : '') + ', ended: ' + why);
}
// Why it didn't start, tested (http blocked / no CORS / offline), into the log and on screen.
function liveCause(c) { PLAY.liveError(c.id).then(m => { slog('  cause: ' + m); toast(m); }); }
var bufAt = 0;
video.addEventListener('waiting', () => { if (!bufAt && video.getAttribute('src') !== null && !(stat && stat.open)) bufAt = Date.now(); });
video.addEventListener('playing', () => {
  if (stat && stat.open) { slog('  picture after ' + ((Date.now() - stat.open) / 1000).toFixed(1) + ' s'); stat.open = 0; }
  if (bufAt) {
    var ms = Date.now() - bufAt; bufAt = 0;
    if (ms >= 1000 && stat) { stat.buffers++; stat.bufMs += ms; } // blips under 1 s aren't counted
    if (ms >= 1000) slog('  buffering ' + (ms / 1000).toFixed(1) + ' s' + (vodItem ? ' [' + vodItem.title + ']' : ''));
  }
});
video.addEventListener('error', () => {
  if (!video.getAttribute('src') || !video.error) return; // our own teardown
  slog('  video error ' + video.error.code + ' (' + (['', 'aborted', 'network', 'decode', 'format not supported'][video.error.code] || '?') + ')' + (video.error.message ? ': ' + video.error.message : ''));
});
addEventListener('offline', () => slog('Network offline'));
addEventListener('online', () => slog('Network back online'));
function playLive(list, i, preview) {
  vodItem = null; nextOf = null; srcs = null;
  live = { list: list, i: i };
  if (preview && $('.view:not(.leave) .pvid', main)) {
    inline = true; player.classList.add('inline'); player.classList.remove('hidden'); trackInline();
    loading(list[i].name, null); startLive(list[i]);
    return;
  }
  open(list[i].name, null); startLive(list[i]); showOsd();
}
function zap(d) {
  if (!live) return;
  live.i = (live.i + d + live.list.length) % live.list.length;
  var c = document.activeElement && document.activeElement.dataset && document.activeElement.dataset.c;
  loading(live.list[live.i].name, null); startLive(live.list[live.i]); showOsd();
  if (c) focus($(`#osd [data-c="${c}"]`)); // Previous/Next keep focus for repeated presses
}

/* Auto for movies/episodes: the provider's copy first (straight from the provider), then the app's other
   copies, best first for what this TV decodes (through the PC/phone: those hosts check headers a TV
   browser can't send). Titles the playlist lacks ("ext:") go straight to the app's copies. */
var srcs = null, attempt = 0, stallTimer = null;
function sourcesFor(q) {
  return api(`sources?title=${enc(q.title)}&year=${enc(q.year || '')}&series=${q.series ? 1 : 0}` +
    `&season=${q.season || 0}&episode=${q.episode || 0}&id=${enc(q.id || '')}&caps=${enc(CAPS)}`).then(l => Array.isArray(l) ? l : []).catch(() => []);
}
function playVod(item, fromMs, next) {
  liveEnd('started a movie/episode');
  live = null; vodItem = item; nextOf = next || null;
  open(item.title, sized(item.image, 'w780'));
  var s = srcs = { item: item, list: null, at: -1, from: fromMs || 0, playing: 0, auto: true, ext: isExt(item.id) };
  // The search takes ~10-30 s; the loading screen shows meanwhile.
  s.ready = item.q ? sourcesFor(item.q).then(l => { s.list = l; return l; }) : Promise.resolve([]);
  playTop(s, fromMs);
  clearInterval(saveTimer); saveTimer = setInterval(saveProgress, 15000);
}
// i = -1: the provider's copy (the server 302s to the provider, so it streams straight to the TV).
function playSrc(i, fromMs) {
  var my = ++attempt, s = i >= 0 ? srcs.list[i] : null;
  srcs.at = i; srcs.from = fromMs || 0;
  if (PLAY.log) PLAY.log('Play ' + vodItem.title + ': ' + (s ? (s.label || '') + ' ' + s.url.slice(0, 90) : 'provider'));
  teardown(); clearTimeout(stallTimer);
  var seek = () => { video.removeEventListener('loadedmetadata', seek); if (my !== attempt) return; preferEnglish(); if (fromMs > 5000) video.currentTime = fromMs / 1000; var p = video.play(); if (p && p.catch) p.catch(() => {}); };
  video.addEventListener('loadedmetadata', seek);
  // No picture in 25 s counts as a failure too (a host that never answers).
  stallTimer = setTimeout(() => { if (my === attempt && srcs && srcs.playing !== my) vodFailed(); }, 25000);
  if (!s) playFile(PLAY.vod(vodItem.kind, vodItem.id, vodItem.ext), undefined, my);
  else if (s.hls) startHls(s.url);
  else playFile(s.url, s.mkv, my);
}
// MKV goes through mkv.js, which repackages it in the page for the video (Safari can't open MKV; Chrome can't play its
// Dolby audio). mkv undefined: the file's first bytes decide (a host that doesn't let this page read it plays plain).
// TV browsers play MKV themselves.
var REMUX = !isTvBrowser && !!(window.ManagedMediaSource || window.MediaSource);
function playFile(url, mkv, my) {
  if (!REMUX || mkv === false) { video.src = url; return; }
  (mkv ? Promise.resolve(true) : isMkv(url)).then(m => {
    if (my !== attempt) return;
    if (!m) { video.src = url; return; }
    loadScript(PLAY.base + 'mkv.js', err => {
      if (my !== attempt) return;
      if (err || !window.MkvPlayer) return vodFailed();
      engine = MkvPlayer(video, url, () => { if (my === attempt) vodFailed(); });
    });
  });
}
function isMkv(url) {
  return fetch(url, { headers: { Range: 'bytes=0-3' } }).then(r => r.arrayBuffer())
    .then(b => { var a = new Uint8Array(b); return a[0] === 0x1A && a[1] === 0x45 && a[2] === 0xDF && a[3] === 0xA3; }).catch(() => false);
}
// Auto: the best found source first, like the app; the provider's copy is just another source, tried last.
function playTop(s, at) {
  s.ready.then(l => {
    if (srcs !== s) return;
    if (l.length) playSrc(0, at); else if (!s.ext) playSrc(-1, at);
    else { if (PLAY.log) PLAY.log('Not found: ' + vodItem.title); toast('No source found for this title'); closePlayer(true); }
  });
}
// Dual-audio copies (Hindi + English): play the English track, like the app's default audio language.
function preferEnglish() {
  var en = t => /^en(g|glish)?\b/i.test(t.language || t.lang || '') || /english/i.test(t.label || t.name || '');
  if (engine && engine.audioTracks && engine.audioTracks.length > 1) { var i = engine.audioTracks.findIndex(en); if (i >= 0 && i !== engine.audioTrack) engine.audioTrack = i; return; }
  var at = video.audioTracks, hit = null;
  for (var j = 0; at && at.length > 1 && j < at.length; j++) if (en(at[j])) { hit = at[j]; break; }
  if (hit) for (var k = 0; k < at.length; k++) at[k].enabled = at[k] === hit;
}
function vodFailed() {
  if (!vodItem || !srcs) return;
  var my = ++attempt, s = srcs, at = Math.max(s.from, Math.round((video.currentTime || 0) * 1000));
  if (PLAY.log) PLAY.log('  failed: ' + (video.error ? 'media error ' + video.error.code : srcs.playing === attempt - 1 ? 'stopped' : 'no picture in 25 s'));
  clearTimeout(stallTimer); teardown();
  loading(vodItem.title, sized(vodItem.image, 'w780'));
  toast(s.list ? 'Trying another source…' : 'Finding another source…');
  s.ready.then(l => {
    if (my !== attempt || srcs !== s) return;
    if (s.at + 1 < l.length && !(s.at === -1 && s.last)) return playSrc(s.at + 1, at);
    if (!s.ext && s.at !== -1) { s.last = true; return playSrc(-1, at); }
    if (PLAY.log) PLAY.log('Gave up: ' + vodItem.title + ' (' + l.length + ' sources)');
    toast(l.length ? 'None of the sources play here' : 'No other source for this title');
    closePlayer(true);
  });
}
video.addEventListener('playing', () => { if (srcs) srcs.playing = attempt; });
function playProgress(p) {
  var movie = p.kind === 'Movie', parts = (p.title || '').split(' · '), se = /S(\d+)E(\d+)/.exec(parts[1] || '');
  playVod({ kind: movie ? 'movie' : 'series', id: p.stream_id, ext: p.extension || 'mp4', title: p.title, subtitle: p.subtitle, image: p.image,
    key: p.key, contentKind: p.kind, seriesId: p.series_id,
    q: { title: parts[0], year: movie && /^\d{4}/.test(p.subtitle || '') ? p.subtitle.slice(0, 4) : '', series: movie ? 0 : 1,
      season: se ? +se[1] : 0, episode: se ? +se[2] : 0, id: movie ? p.stream_id : (p.series_id || '') } }, p.position_ms);
}
// A movie playlist: back to back, each one picking up where you left it.
function playList(movies, i) {
  var vodAt = k => movies[k] ? movieVod(movies[k]) : null;
  var chain = from => k => vodAt(from + 1 + k);
  var item = vodAt(i); if (!item) return;
  api('progress?key=' + enc(item.key)).then(p => playVod(item, p && p.position_ms < p.duration_ms * 0.95 ? p.position_ms : 0, chain(i)))
    .catch(() => playVod(item, 0, chain(i)));
}
/* Player menus: Audio, Subtitles, Sources. A list of choices in the controls; Back returns to the button. */
function showMenu(title, from, fill) {
  var o = $('#osd');
  clearTimeout(osdTimer);
  o.dataset.menu = from;
  o.innerHTML = `<div class="ot">${esc(title)}</div><div class="os"></div><div class="btns srcs"></div>`;
  o.classList.remove('off');
  var box = $('.srcs', o);
  var add = (label, on, pick) => box.appendChild(act(h(`<a class="btn f ${on ? 'primary' : ''}" tabindex="0">${esc(label)}</a>`), () => { if (pick() !== false) showControls(from); }));
  add('Back', false, () => {}); // touch screens and mice have no Back key
  fill(add, t => { $('.os', o).textContent = t; }, () => box.isConnected && focus($('.btn.primary', box) || $('.f', box)));
  focus($('.btn.primary', box) || $('.f', box));
}
function trackName(t, i) { return t.label || t.name || (t.lang || t.language || '').toUpperCase() || 'Track ' + (i + 1); }
// Audio languages inside this copy: hls.js tracks, else the browser's own (Tizen/webOS/Safari).
function audioTracks() {
  if (engine && engine.audioTracks && engine.audioTracks.length) {
    return engine.audioTracks.map((t, i) => ({ label: trackName(t, i), on: i === engine.audioTrack, pick: () => { engine.audioTrack = i; } }));
  }
  var at = video.audioTracks, out = [];
  for (var i = 0; at && i < at.length; i++) out.push((t => ({ label: trackName(t, out.length), on: t.enabled, pick: () => { for (var j = 0; j < at.length; j++) at[j].enabled = at[j] === t; } }))(at[i]));
  return out;
}
function subTracks() {
  if (engine && engine.subtitleTracks && engine.subtitleTracks.length) {
    return [{ label: 'Off', on: engine.subtitleTrack < 0, pick: () => { engine.subtitleTrack = -1; } }]
      .concat(engine.subtitleTracks.map((t, i) => ({ label: trackName(t, i), on: engine.subtitleTrack === i, pick: () => { engine.subtitleTrack = i; engine.subtitleDisplay = true; } })));
  }
  var tt = [].filter.call(video.textTracks || [], t => t.kind === 'subtitles' || t.kind === 'captions');
  if (!tt.length) return [];
  return [{ label: 'Off', on: !tt.some(t => t.mode === 'showing'), pick: () => tt.forEach(x => { x.mode = 'disabled'; }) }]
    .concat(tt.map((t, i) => ({ label: trackName(t, i), on: t.mode === 'showing', pick: () => tt.forEach(x => { x.mode = x === t ? 'showing' : 'disabled'; }) })));
}
function showAudio() {
  showMenu('Audio', 'audio', (add, note) => {
    var l = audioTracks();
    l.forEach(t => add(t.label, t.on, t.pick));
    if (l.length < 2) { note(live ? 'This channel has one audio language.' : 'This copy has one audio language. Other languages may be under Sources.'); if (!l.length) add('Default', true, () => {}); }
  });
}
function showSubs() {
  showMenu('Subtitles', 'subs', (add, note) => {
    var l = subTracks();
    l.forEach(t => add(t.label, t.on, t.pick));
    if (!l.length) { note(live ? 'This channel has no subtitles.' : 'This copy has no subtitles. Try another under Sources.'); add('Off', true, () => {}); }
  });
}
// Auto (the app's choice, best first) or a copy picked by hand; either carries on from the current position.
function showSources() {
  var s = srcs;
  showMenu('Sources', 'sources', (add, note, refocus) => {
    var restart = (i, auto) => () => {
      var at = Math.round((video.currentTime || 0) * 1000) || s.from;
      s.auto = auto;
      delete $('#osd').dataset.menu; hideOsd(); loading(vodItem.title, sized(vodItem.image, 'w780'));
      if (i === null) { // Auto: start over from the top of the list
        s.last = false; playTop(s, at);
      } else playSrc(i, at);
      return false;
    };
    add('Auto', s.auto, restart(null, true));
    if (!s.ext) add('Your provider', !s.auto && s.at === -1, restart(-1, false));
    if (!s.list) note('Searching…');
    s.ready.then(l => {
      if ($('#osd').dataset.menu !== 'sources') return;
      note(l.length ? '' : 'No other sources found');
      l.forEach((x, i) => add(x.label, !s.auto && i === s.at, restart(i, false)));
      refocus();
    });
  });
}
function playUrl(url, m) {
  live = null; vodItem = null; nextOf = null; srcs = null;
  open(m.title, null); teardown(); video.src = url; video.play();
}
function saveProgress() {
  if (!vodItem || !video.duration || !isFinite(video.duration) || video.currentTime < 5) return;
  api('save-progress', { key: vodItem.key, kind: vodItem.contentKind, title: vodItem.title, subtitle: vodItem.subtitle, image: vodItem.image,
    stream_id: vodItem.id, extension: vodItem.ext, series_id: vodItem.seriesId || null,
    position_ms: Math.round(video.currentTime * 1000), duration_ms: Math.round(video.duration * 1000), updated_at: Math.floor(Date.now() / 1000) });
}
video.addEventListener('ended', () => {
  saveProgress();
  var n = nextOf ? nextOf(0) : null;
  if (n) { var after = nextOf; playVod(n, 0, k => after(k + 1)); toast('Up next: ' + n.subtitle); }
  else if (vodItem) closePlayer(true);
});
// The copy won't play here (container/codec the TV browser lacks, dead link): Auto moves on. No src = our own teardown.
video.addEventListener('error', () => { if (vodItem && !engine && video.getAttribute('src')) vodFailed(); });
function stopPlayer() {
  liveEnd('closed');
  saveProgress(); clearInterval(saveTimer); clearTimeout(stallTimer); attempt++; srcs = null; teardown();
  player.classList.add('hidden'); player.classList.remove('inline'); player.removeAttribute('style'); hideOsd();
  live = null; vodItem = null; inline = false;
}
// Back from full screen: on the Live page the channel keeps playing in its preview (like the app); elsewhere it stops.
function closePlayer(force) {
  if (!force && live && cur.tab === 'live' && $('.view:not(.leave) .pvid', main)) return toInline();
  var k = keyOf(document.activeElement);
  stopPlayer();
  if (k) { var el = byKey(k); if (el) focus(el); }
  if (!document.activeElement || document.activeElement === document.body) pageFocus();
}

function hideOsd() { $('#osd').classList.add('off'); }
// Live: channel + now/next + Record / Favorite. VOD: title, seek bar, time.
function showOsd() {
  var o = $('#osd');
  clearTimeout(osdTimer);
  delete o.dataset.menu;
  if (live) {
    var c = live.list[live.i];
    o.innerHTML = `<div class="ot"><span class="badge">LIVE</span>${esc(c.name)}</div><div class="os">&nbsp;</div><div class="seek"><i style="width:0"></i></div><div class="btns"></div>`;
    api('epg?id=' + enc(c.id)).then(e => {
      if (!e.length || o.dataset.menu || !$('.seek i', o)) return; // a menu or another channel replaced the controls
      var now = Date.now() / 1000;
      $('.os', o).innerHTML = [['NOW', e[0]], ['NEXT', e[1]], ['LATER', e[2]]].filter(x => x[1])
        .map(x => `<span class="slot"><span class="tag">${x[0]}</span><span class="st"><span class="tm">${clock(x[1].start)} – ${clock(x[1].end)}</span>${esc(x[1].title)}</span></span>`).join('');
      $('.seek i', o).style.width = Math.min(100, Math.max(0, (now - e[0].start) / (e[0].end - e[0].start) * 100)) + '%';
    });
    var b = $('.btns', o), lb = (icon, label, k, fn) => b.appendChild(roundBtn(icon, label, k, fn));
    lb('back', 'Back', 'back', () => closePlayer()); // on the Live page: back to the channel list, still playing in the preview
    lb('skip_previous', 'Previous channel', 'prev', () => zap(-1));
    lb('pause', 'Pause', 'play', togglePause);
    lb('skip_next', 'Next channel', 'next', () => zap(1));
    lb('volume_up', 'Mute', 'mute', toggleMute);
    lb('audiotrack', 'Audio', 'audio', showAudio);
    lb('subtitles', 'Subtitles', 'subs', showSubs);
    lb('guide', 'Guide', 'guide', () => { closePlayer(true); go('live', vv => viewGuide(vv, live$.cat, liveCatName()), true); });
    if (PLAY.record) lb('record', 'Record on PC', 'rec', () => api('record?id=' + enc(c.id)).then(r => {
      toast(r.error ? r.error : `Recording "${r.title}" on the PC until ${clock(r.until)}`);
    }));
    lb(c.fav ? 'star' : 'star_border', c.fav ? 'Remove from favorites' : 'Add to favorites', 'fav', el => api('favorite?kind=live&id=' + enc(c.id)).then(r => {
      c.fav = r.on; setRound(el, r.on ? 'star' : 'star_border', r.on ? 'Remove from favorites' : 'Add to favorites'); toast(r.on ? 'Added to favorites' : 'Removed from favorites');
    }));
    b.appendChild(fsButton());
    lb('close', 'Close', 'close', () => closePlayer(true));
  } else if (vodItem) {
    var cs = srcs && srcs.at >= 0 && srcs.list ? srcs.list[srcs.at].label : srcs && srcs.at === -1 ? 'Your provider' : '';
    o.innerHTML = `<div class="ot">${esc(vodItem.title)}</div><div class="os">${esc(dot([vodItem.subtitle, srcs ? (srcs.auto ? 'Auto' : '') : '', cs]))}<span class="time"></span></div>
      <div class="seek f" tabindex="0" data-c="seek"><i></i><b></b></div><div class="btns"></div>`;
    var bar = $('.seek', o), b2 = $('.btns', o), btn = (icon, label, c, fn) => b2.appendChild(roundBtn(icon, label, c, fn));
    bar._act = togglePause; // OK on the bar pauses; left/right on it seek (keys below)
    bar.addEventListener('click', e => { var r = bar.getBoundingClientRect(); if (video.duration) video.currentTime = (e.clientX - r.left) / r.width * video.duration; tick(); });
    btn('pause', 'Pause', 'play', togglePause);
    btn('replay', 'Back 10 s', 'back', () => skip(-10));
    btn('forward', 'Forward 30 s', 'fwd', () => skip(30));
    btn('volume_up', 'Mute', 'mute', toggleMute);
    btn('audiotrack', 'Audio', 'audio', showAudio);
    btn('subtitles', 'Subtitles', 'subs', showSubs);
    if (srcs) btn('playlist_play', 'Sources', 'sources', showSources);
    if (srcs && PLAY.watch && PLAY.watch.can(vodItem.id)) btn('groups', 'Watch together', 'wt', () => WATCH.menu());
    b2.appendChild(fsButton());
    btn('close', 'Close', 'close', () => closePlayer());
    tick();
  }
  o.classList.remove('off');
  hideLater();
}
// Movie/episode controls hide 5 s after the last key while playing; live after 6 s; never while paused.
function hideLater() {
  clearTimeout(osdTimer);
  if ($('#osd').dataset.menu || (vodItem && video.paused)) return;
  osdTimer = setTimeout(hideOsd, live ? 6000 : 5000);
}
function showControls(focusKey) { showOsd(); focus($(`#osd [data-c="${focusKey}"]`) || $('#osd .seek')); }
function toggleMute() { video.muted = !video.muted; tick(); hideLater(); }
function togglePause() { video.paused ? video.play() : video.pause(); tick(); hideLater(); }
function skip(s) { video.currentTime = Math.max(0, Math.min((video.duration || 1e9) - 1, video.currentTime + s)); tick(); }
// Keeps the time, bar and play button current while the controls are up.
function tick() {
  var o = $('#osd'), pb = $('[data-c="play"]', o), mb = $('[data-c="mute"]', o);
  setRound(pb, video.paused ? 'play' : 'pause', video.paused ? 'Play' : 'Pause');
  setRound(mb, video.muted ? 'volume_off' : 'volume_up', video.muted ? 'Unmute' : 'Mute');
  if (!vodItem || o.dataset.menu || !$('.seek.f', o)) return;
  var d = video.duration || 0, t = video.currentTime || 0, pct = d ? Math.min(100, t / d * 100).toFixed(2) + '%' : '0%';
  $('.seek i', o).style.width = pct; $('.seek b', o).style.left = pct;
  $('.time', o).textContent = `${hms(t * 1000)} / ${hms(d * 1000)}`;
}
setInterval(() => { if (playerFull() && !$('#osd').classList.contains('off')) tick(); }, 500);
video.addEventListener('volumechange', tick);
['play', 'pause'].forEach(e => video.addEventListener(e, () => { tick(); if (playerFull() && vodItem && !$('#osd').classList.contains('off')) hideLater(); }));
// Pointer (Samsung/LG remote, mouse): moving it brings the controls up; clicking the preview goes full screen.
player.addEventListener('mousemove', () => { if (inline || (!vodItem && !live)) return; if ($('#osd').classList.contains('off')) showOsd(); else hideLater(); });
// Clicks on the controls stay with them: Close (to the preview) used to bubble here and reopen full screen.
// Tapping the picture shows/hides the controls (phones and mice have no OK key).
player.addEventListener('click', e => {
  if (e.target.closest('#osd')) return;
  if (inline) return toFull();
  if (vodItem || live) { if ($('#osd').classList.contains('off')) showOsd(); else hideOsd(); }
});

/* ------------------------------------------------------------ keys */
var KEY = { 37: 'left', 38: 'up', 39: 'right', 40: 'down', 13: 'ok', 8: 'back', 27: 'back', 10009: 'back', 461: 'back',
  415: 'play', 19: 'pause', 10252: 'playpause', 179: 'playpause', 413: 'stop', 427: 'chup', 428: 'chdown', 33: 'chup', 34: 'chdown',
  412: 'rew', 417: 'ff' };
var lastBackKey = 0;
document.addEventListener('keydown', e => {
  var k = KEY[e.keyCode]; if (!k) return;
  var a = document.activeElement;
  if (a && a.tagName === 'INPUT' && (k === 'left' || k === 'right' || k === 'ok' || (k === 'back' && e.keyCode === 8 && a.value))) return;
  e.preventDefault();
  if (k === 'back') lastBackKey = Date.now();
  press(k);
});
/* Many TV browsers (Android TV, Fire TV, Tizen/webOS outside an app) turn the remote's Back into the browser's own
   Back, which left /play. A spare history entry catches it: its popstate runs the page's Back instead. The desktop
   browser's Back button and a mouse's back button go through here too.
   Chrome's Back skips entries added before the page had any key press or tap, so the first one waits for one; after
   that each Back puts it straight back. */
var backArmed = false;
function armBack() { if (!backArmed) { backArmed = true; try { history.pushState({ zp: 1 }, ''); } catch (e) {} } }
document.addEventListener('keydown', armBack, true);
document.addEventListener('pointerdown', armBack, true);
window.addEventListener('popstate', () => {
  backArmed = false; armBack();
  if (Date.now() - lastBackKey > 600) press('back'); // the key's own keydown already did it
});
function press(k) {
  var a = document.activeElement;
  var arrow = k === 'up' || k === 'down' || k === 'left' || k === 'right';
  if (popOpen()) {
    if (k === 'back') return closePop();
    if (k === 'ok') return a && a._act && a._act(a);
    return arrow ? move(k) : undefined;
  }
  if (playerFull()) {
    var osdOpen = !$('#osd').classList.contains('off'), menu0 = $('#osd').dataset.menu;
    // Movie/episode. Hidden controls: any key brings them up on the seek bar (left/right also seek).
    // Up: left/right on the bar seek, OK pauses, down reaches the buttons; Back closes a menu, then the controls.
    if (vodItem) {
      var inOsd = osdOpen && a && $('#osd').contains(a);
      if (k === 'back') { if (menu0) return showControls(menu0); if (osdOpen) { if (a && a.blur) a.blur(); return hideOsd(); } return closePlayer(); }
      if (k === 'stop') return closePlayer();
      if (k === 'playpause' || k === 'play' || k === 'pause') { togglePause(); return osdOpen ? undefined : showControls('seek'); }
      if (k === 'rew' || k === 'ff') { skip(k === 'rew' ? -10 : 30); return osdOpen ? hideLater() : showControls('seek'); }
      if (!inOsd) { if (k === 'left' || k === 'right') skip(k === 'left' ? -10 : 30); return showControls('seek'); }
      hideLater();
      if (k === 'ok') return a._act && a._act(a);
      if (a.dataset.c === 'seek' && (k === 'left' || k === 'right')) return skip(k === 'left' ? -10 : 30);
      // The bar spans the screen: down always lands on Play, up from the buttons returns to the bar.
      if (!menu0 && a.dataset.c === 'seek' && k === 'down') return focus($('#osd [data-c="play"]'));
      if (!menu0 && k === 'up' && $('#osd .btns').contains(a)) return focus($('#osd .seek'));
      return arrow ? move(k) : undefined;
    }
    if (k === 'stop') return closePlayer(true);
    if (k === 'playpause' || k === 'play' || k === 'pause') { video.paused ? video.play() : video.pause(); return showOsd(); }
    // Live. Hidden controls: up/down change channel, any other key brings them up. Back closes a menu, then the controls.
    if (live) {
      if (k === 'back') { if (menu0) return showControls(menu0); if (osdOpen) return hideOsd(); return closePlayer(); }
      if (k === 'chup' || (k === 'up' && !osdOpen)) return zap(-1);
      if (k === 'chdown' || (k === 'down' && !osdOpen)) return zap(1);
      if (k === 'rew' || k === 'ff') return;
      if (!osdOpen || !(a && $('#osd').contains(a))) { showOsd(); return focus($('#osd [data-c="play"]') || $('#osd .f')); }
      hideLater();
      if (k === 'ok') return a._act && a._act(a);
      return arrow ? move(k) : undefined;
    }
    if (k === 'back') return closePlayer();
    return showOsd();
  }
  if (inline && (k === 'stop')) return stopPlayer();
  if (inline && (k === 'chup' || k === 'chdown')) { live.i = (live.i + (k === 'chup' ? -1 : 1) + live.list.length) % live.list.length; return playLive(live.list, live.i, true); }
  if (k === 'back') return back();
  if (k === 'ok') { if (a && a._act) a._act(a); return; }
  if (arrow) move(k);
}

/* ------------------------------------------------------------ boot */
$$('#nav .tab').forEach(n => act(n, () => { if (cur.tab !== n.dataset.view || stack.length) goTab(n.dataset.view); }));
var searchBtn = $('#nav [data-view="search"]');
searchBtn.innerHTML = ic('search');
// Focus the box inside the tap itself: Safari opens the keyboard only then (not from a timer).
act(searchBtn, () => { if (cur.tab !== 'search') goTab('search'); focus($('.view:not(.leave) input', main)); });
var setBtn = $('#nav [data-view="settings"]');
if (window.ACCOUNT) { setBtn.innerHTML = ic('settings'); act(setBtn, () => goTab('settings')); }
else setBtn.remove(); // the PC's page: the app's own Settings has all this
var fsnav = $('#fsnav');
var paintFs = () => { fsnav.innerHTML = ic(isFull() ? 'fullscreen_exit' : 'fullscreen'); fsnav.setAttribute('aria-label', isFull() ? 'Exit full screen' : 'Full screen'); };
paintFs();
act(fsnav, toggleFull);
// TV browsers keep their address bar until the page asks for full screen, which they only allow from a
// key press or click: ask on the first one (and when playback starts) unless it was turned off here.
if (isTvBrowser) { document.addEventListener('keydown', goFull, true); document.addEventListener('click', goFull, true); }
['fullscreenchange', 'webkitfullscreenchange'].forEach(e => document.addEventListener(e, () => {
  paintFs();
  paintFsBtn();
  if (inline) trackInline();
}));
goTab(VIEWS[location.hash.slice(1)] ? location.hash.slice(1) : 'home'); // #live, #movies... open a view directly (TV bookmarks)
focus(navTab());
