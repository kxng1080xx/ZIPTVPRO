/* MKV in the browser. Safari can't open Matroska, but it plays the same video and sound from MP4 fragments fed
   through MediaSource: this reads the file in ranges straight from its host, repackages H.264/HEVC + AAC/AC-3/E-AC-3
   (no re-encoding) and feeds it to the <video>. Seeking uses the file's own index (Cues).
   Dolby audio a browser can't play (Chrome, Firefox) is decoded here by a52.js and handed over as FLAC.
   window.MkvPlayer(video, url, onFail) -> { destroy() }. */
'use strict';
(function () {
var MS = window.ManagedMediaSource || window.MediaSource;
var BASE = ((document.currentScript && document.currentScript.src) || '').replace(/[^/]*$/, ''); // a52.js sits next to this file

/* ------------------------------------------------------------ EBML */
var ID = {
  EBML: 0x1A45DFA3, Segment: 0x18538067, SeekHead: 0x114D9B74, Seek: 0x4DBB, SeekID: 0x53AB, SeekPos: 0x53AC,
  Info: 0x1549A966, TimecodeScale: 0x2AD7B1, Duration: 0x4489, Tracks: 0x1654AE6B, TrackEntry: 0xAE,
  TrackNumber: 0xD7, TrackType: 0x83, CodecID: 0x86, CodecPrivate: 0x63A2, Language: 0x22B59C, LanguageBCP47: 0x22B59D,
  Name: 0x536E, DefaultDuration: 0x23E383, FlagDefault: 0x88, Video: 0xE0, PixelWidth: 0xB0, PixelHeight: 0xBA,
  Audio: 0xE1, SamplingFrequency: 0xB5, Channels: 0x9F, ContentEncodings: 0x6D80, ContentEncoding: 0x6240,
  ContentCompression: 0x5034, ContentCompAlgo: 0x4254, ContentCompSettings: 0x4255,
  BlockAdditionMapping: 0x41E4, BlockAddIDType: 0x41E7, BlockAddIDExtraData: 0x41ED,
  Cues: 0x1C53BB6B, CuePoint: 0xBB, CueTime: 0xB3, CueTrackPositions: 0xB7, CueClusterPosition: 0xF1,
  Cluster: 0x1F43B675, Timecode: 0xE7, SimpleBlock: 0xA3, BlockGroup: 0xA0, Block: 0xA1, ReferenceBlock: 0xFB, BlockDuration: 0x9B,
};
// Element header at p: { id, size (-1 = unknown), len (header bytes) } or null if it runs past the end.
function header(b, p, end) {
  if (p >= end) return null;
  var n = 1, x = b[p];
  while (n <= 4 && !(x & (0x80 >> (n - 1)))) n++;
  if (n > 4 || p + n > end) return null;
  var id = 0; for (var i = 0; i < n; i++) id = id * 256 + b[p + i];
  var q = p + n; if (q >= end) return null;
  var m = 1; x = b[q];
  while (m <= 8 && !(x & (0x80 >> (m - 1)))) m++;
  if (m > 8 || q + m > end) return null;
  var size = x & (0xFF >> m), ones = size === (0xFF >> m);
  for (var j = 1; j < m; j++) { size = size * 256 + b[q + j]; if (b[q + j] !== 0xFF) ones = false; }
  return { id: id, size: ones ? -1 : size, len: n + m };
}
function uint(b, p, n) { var v = 0; for (var i = 0; i < n; i++) v = v * 256 + b[p + i]; return v; }
function float(b, p, n) { var d = new DataView(b.buffer, b.byteOffset + p, n); return n === 4 ? d.getFloat32(0) : d.getFloat64(0); }
function str(b, p, n) { var s = ''; for (var i = 0; i < n && b[p + i]; i++) s += String.fromCharCode(b[p + i]); return s; }
// Children of [p, end): fn(id, start, size).
function each(b, p, end, fn) {
  while (p < end) {
    var e = header(b, p, end); if (!e || e.size < 0) return;
    fn(e.id, p + e.len, e.size);
    p += e.len + e.size;
  }
}

/* ------------------------------------------------------------ MP4 boxes */
function cat(parts) {
  var n = 0, i; for (i = 0; i < parts.length; i++) n += parts[i].length;
  var o = new Uint8Array(n), at = 0;
  for (i = 0; i < parts.length; i++) { o.set(parts[i], at); at += parts[i].length; }
  return o;
}
function u8(a) { return new Uint8Array(a); }
function be(v, n) { var a = []; for (var i = n - 1; i >= 0; i--) a.push(Math.floor(v / Math.pow(256, i)) & 0xFF); return a; }
function box(type) {
  var parts = [].slice.call(arguments, 1).map(p => p instanceof Uint8Array ? p : u8(p)), body = cat(parts);
  return cat([u8(be(body.length + 8, 4)), u8([type.charCodeAt(0), type.charCodeAt(1), type.charCodeAt(2), type.charCodeAt(3)]), body]);
}
var MATRIX = [0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x40, 0, 0, 0];

function initSegment(tracks) {
  var traks = tracks.map(t => {
    var vid = t.kind === 'video';
    var tkhd = box('tkhd', [0, 0, 0, 3], be(0, 8), be(t.mp4id, 4), be(0, 4), be(0, 4), be(0, 8), be(0, 4), vid ? [0, 0] : [1, 0], [0, 0],
      MATRIX, be(vid ? t.width : 0, 2), [0, 0], be(vid ? t.height : 0, 2), [0, 0]);
    var mdhd = box('mdhd', be(0, 4), be(0, 8), be(t.scale, 4), be(0, 4), [0x55, 0xC4, 0, 0]);
    var hdlr = box('hdlr', be(0, 8), vid ? [0x76, 0x69, 0x64, 0x65] : [0x73, 0x6F, 0x75, 0x6E], be(0, 12), [0]);
    var media = vid ? box('vmhd', [0, 0, 0, 1], be(0, 8)) : box('smhd', be(0, 8));
    var dinf = box('dinf', box('dref', be(0, 4), be(1, 4), box('url ', [0, 0, 0, 1])));
    var stbl = box('stbl', box('stsd', be(0, 4), be(1, 4), t.entry), box('stts', be(0, 8)), box('stsc', be(0, 8)), box('stsz', be(0, 12)), box('stco', be(0, 8)));
    return box('trak', tkhd, box('mdia', mdhd, hdlr, box('minf', media, dinf, stbl)));
  });
  var mvhd = box('mvhd', be(0, 12), be(1000, 4), be(0, 4), [0, 1, 0, 0], [1, 0], be(0, 10), MATRIX, be(0, 24), be(tracks.length + 1, 4));
  var mvex = box('mvex', ...tracks.map(t => box('trex', be(0, 4), be(t.mp4id, 4), be(1, 4), be(0, 12))));
  return cat([box('ftyp', [0x69, 0x73, 0x6F, 0x6D], be(0x200, 4), [0x69, 0x73, 0x6F, 0x6D, 0x69, 0x73, 0x6F, 0x36, 0x6D, 0x70, 0x34, 0x31]),
    box('moov', mvhd, ...traks, mvex)]);
}
function visualEntry(type, w, h, cfgType, cfg) {
  return box(type, be(0, 6), [0, 1], be(0, 16), be(w, 2), be(h, 2), [0, 0x48, 0, 0, 0, 0x48, 0, 0], be(0, 4), [0, 1], be(0, 32), [0, 0x18, 0xFF, 0xFF],
    box(cfgType, cfg));
}
function audioEntry(type, ch, rate, cfg) {
  return box(type, be(0, 6), [0, 1], be(0, 8), be(ch, 2), [0, 16], be(0, 4), be(rate, 2), [0, 0], cfg);
}
// One fragment: every track's samples of one cluster.
function fragment(seq, tracks) {
  var used = tracks.filter(t => t.out.length);
  var build = offsets => box('moof', box('mfhd', be(0, 4), be(seq, 4)), ...used.map((t, k) => {
    var s = t.out, vid = t.kind === 'video';
    var flags = vid ? 0xF01 : 0x301, rows = [];
    s.forEach(x => {
      rows.push(be(x.dur, 4), be(x.data.length, 4));
      if (vid) rows.push(be(x.key ? 0x02000000 : 0x01010000, 4), be(x.cts < 0 ? x.cts + 0x100000000 : x.cts, 4));
    });
    return box('traf', box('tfhd', [0, 2, 0, 0], be(t.mp4id, 4)), box('tfdt', [1, 0, 0, 0], be(s[0].dts, 8)),
      box('trun', [1, (flags >> 16) & 0xFF, (flags >> 8) & 0xFF, flags & 0xFF], be(s.length, 4), be(offsets[k], 4), ...rows));
  }));
  var sizes = used.map(t => t.out.reduce((n, x) => n + x.data.length, 0));
  var moofLen = build(used.map(() => 0)).length, offsets = [], at = moofLen + 8;
  sizes.forEach(n => { offsets.push(at); at += n; });
  var data = []; used.forEach(t => t.out.forEach(x => data.push(x.data)));
  var mdat = cat(data);
  return cat([build(offsets), u8(be(mdat.length + 8, 4)), u8([0x6D, 0x64, 0x61, 0x74]), mdat]);
}

/* ------------------------------------------------------------ codecs */
function hex(n) { return n.toString(16).toUpperCase(); }
function hvcCodec(c) {
  var sp = c[1] >> 6, tier = (c[1] >> 5) & 1, prof = c[1] & 31, compat = uint(c, 2, 4), rev = 0;
  for (var i = 0; i < 32; i++) { rev = (rev << 1) | (compat & 1); compat >>>= 1; }
  var cons = [].slice.call(c, 6, 12); while (cons.length && !cons[cons.length - 1]) cons.pop();
  return 'hvc1.' + (sp ? 'ABC'[sp - 1] : '') + prof + '.' + hex(rev >>> 0) + '.' + (tier ? 'H' : 'L') + c[12] + cons.map(x => '.' + hex(x)).join('');
}
// AC-3 / E-AC-3 frame header -> dac3 / dec3 box.
function bits(b, p) { var pos = p * 8; return n => { var v = 0; while (n--) { v = v * 2 + ((b[pos >> 3] >> (7 - (pos & 7))) & 1); pos++; } return v; }; }
function dac3(f) {
  var r = bits(f, 4), fscod = r(2), frmsizecod = r(6), bsid = r(5), bsmod = r(3), acmod = r(3);
  if ((acmod & 1) && acmod !== 1) r(2); if (acmod & 4) r(2); if (acmod === 2) r(2);
  var lfe = r(1), v = (fscod << 22) | (bsid << 17) | (bsmod << 14) | (acmod << 11) | (lfe << 10) | ((frmsizecod >> 1) << 5);
  return box('dac3', be(v, 3));
}
function dec3(f, rate) {
  var r = bits(f, 2); r(2); r(3); var frmsiz = r(11), fscod = r(2), blocks = 6;
  if (fscod === 3) r(2); else blocks = [1, 2, 3, 6][r(2)];
  var acmod = r(3), lfe = r(1), bsid = r(5);
  var kbps = Math.round((frmsiz + 1) * 2 * 8 * rate / (blocks * 256) / 1000);
  // 7.1: the extra channels come as a dependent substream right after the independent one in each frame.
  var dep = 0, chanLoc = 0, at = (frmsiz + 1) * 2;
  if (f.length > at + 8 && f[at] === 0x0B && f[at + 1] === 0x77) {
    var d = bits(f, at + 2), strmtyp = d(2); d(3); d(11);
    var dfs = d(2); if (dfs === 3) d(2); else d(2);
    var dacmod = d(3); d(1); d(5); d(5); if (d(1)) d(8);
    if (dacmod === 0) { d(5); if (d(1)) d(8); }
    if (strmtyp === 1) { dep = 1; if (d(1)) chanLoc = (d(16) >> 5) & 0x1FF; }
  }
  var out = [0, 0, 0, 0, 0, 0], pos = 0;
  var put = (v, n) => { while (n--) { var bit = (v >> n) & 1; out[pos >> 3] |= bit << (7 - (pos & 7)); pos++; } };
  put(kbps, 13); put(0, 3); put(fscod === 3 ? 0 : fscod, 2); put(bsid, 5); put(0, 1); put(0, 1); put(0, 3); put(acmod, 3); put(lfe, 1); put(0, 3);
  put(dep, 4); if (dep) put(chanLoc, 9); else put(0, 1);
  return { box: box('dec3', out.slice(0, Math.ceil(pos / 8))), blocks: blocks };
}
function esds(asc) {
  var dsi = [5, asc.length].concat([].slice.call(asc));
  var dcd = [4, 13 + dsi.length, 0x40, 0x15, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0].concat(dsi);
  var es = [3, 3 + dcd.length + 3, 0, 0, 0].concat(dcd, [6, 1, 2]);
  return box('esds', be(0, 4), es);
}

/* ------------------------------------------------------------ the player */
window.MkvPlayer = function (video, url, onFail, opts) {
  opts = opts || {};
  var dead = false, ctrl = null, ms = null, sb = null, seq = 1, fail = e => { if (dead) return; console.warn('mkv:', e); destroy(); onFail(e); };
  var vClock = null, fileSize = 0, seg = 0, scale = 1e6, duration = 0, cues = [], firstCluster = 0, tracks = [], byNum = {}, readAt = 0, gen = 0;

  function get(from, len) {
    return fetch(url, { headers: { Range: `bytes=${from}-${from + len - 1}` } }).then(r => {
      if (r.status !== 206 && !(r.status === 200 && from === 0)) throw new Error('host answered ' + r.status);
      var total = /\/(\d+)/.exec(r.headers.get('content-range') || ''); if (total) fileSize = +total[1];
      return r.arrayBuffer();
    }).then(a => new Uint8Array(a));
  }
  // A 64 KB window of the file: at(pos, len) makes [pos, pos+len) readable in win.b, returns its offset there.
  var win = { base: 0, b: new Uint8Array(0) };
  async function at(pos, len) {
    if (pos < win.base || pos + len > win.base + win.b.length) win = { base: pos, b: await get(pos, Math.max(len, 65536)) };
    return pos - win.base;
  }
  // The head of the file up to the first Cluster: Info, Tracks, SeekHead (-> where the Cues are).
  async function head() {
    var o = await at(0, 64), e = header(win.b, o, win.b.length);
    if (!e || e.id !== ID.EBML) throw new Error('not a Matroska file');
    var pos = e.len + e.size;
    o = await at(pos, 16); var s = header(win.b, o, win.b.length);
    if (!s || s.id !== ID.Segment) throw new Error('no segment');
    seg = pos = pos + s.len;
    var cuesAt = -1;
    for (var guard = 0; guard < 100 && !firstCluster; guard++) {
      o = await at(pos, 16); var h = header(win.b, o, win.b.length);
      if (!h) throw new Error('bad element');
      if (h.id === ID.Cluster) { firstCluster = pos; break; }
      if (h.size < 0) throw new Error('unknown size');
      if (h.id === ID.Info || h.id === ID.Tracks || h.id === ID.SeekHead) {
        o = await at(pos, h.len + h.size); var b = win.b;
        if (h.id === ID.SeekHead) each(b, o + h.len, o + h.len + h.size, (id, q, n) => {
          if (id !== ID.Seek) return;
          var sid = 0, sp = 0;
          each(b, q, q + n, (id2, q2, n2) => { if (id2 === ID.SeekID) sid = uint(b, q2, n2); if (id2 === ID.SeekPos) sp = uint(b, q2, n2); });
          if (sid === ID.Cues) cuesAt = seg + sp;
        });
        else readHeadElement(b, o, h);
      }
      pos += h.len + h.size;
    }
    if (!firstCluster) throw new Error('no clusters');
    if (cuesAt > 0) {
      var ch = await get(cuesAt, 16), hh = header(ch, 0, ch.length);
      if (hh && hh.id === ID.Cues && hh.size > 0 && hh.size < 32e6) {
        var cb = await get(cuesAt + hh.len, hh.size);
        each(cb, 0, cb.length, (id, q, n) => {
          if (id !== ID.CuePoint) return;
          var t = 0, pos = -1;
          each(cb, q, q + n, (id2, q2, n2) => {
            if (id2 === ID.CueTime) t = uint(cb, q2, n2);
            if (id2 === ID.CueTrackPositions && pos < 0) each(cb, q2, q2 + n2, (id3, q3, n3) => { if (id3 === ID.CueClusterPosition) pos = uint(cb, q3, n3); });
          });
          if (pos >= 0) cues.push({ t: t * scale / 1e9, pos: seg + pos });
        });
      }
    }
  }
  function readHeadElement(b, p, h) {
    var q = p + h.len, end = q + h.size;
    if (h.id === ID.Info) each(b, q, end, (id, s, n) => {
      if (id === ID.TimecodeScale) scale = uint(b, s, n);
      if (id === ID.Duration) duration = float(b, s, n);
    });
    if (h.id === ID.Tracks) each(b, q, end, (id, s, n) => { if (id === ID.TrackEntry) tracks.push(trackEntry(b, s, s + n)); });
  }
  function trackEntry(b, p, end) {
    var t = { lang: 'und', name: '', strip: null, dvProfile: 0 };
    each(b, p, end, (id, s, n) => {
      if (id === ID.TrackNumber) t.num = uint(b, s, n);
      else if (id === ID.TrackType) t.type = uint(b, s, n);
      else if (id === ID.CodecID) t.codec = str(b, s, n);
      else if (id === ID.CodecPrivate) t.priv = b.slice(s, s + n);
      else if (id === ID.Language || id === ID.LanguageBCP47) t.lang = str(b, s, n);
      else if (id === ID.Name) t.name = new TextDecoder().decode(b.subarray(s, s + n));
      else if (id === ID.DefaultDuration) t.defDur = uint(b, s, n) / 1e6; // ms
      else if (id === ID.FlagDefault) t.def = uint(b, s, n);
      else if (id === ID.Video) each(b, s, s + n, (i2, s2, n2) => { if (i2 === ID.PixelWidth) t.width = uint(b, s2, n2); if (i2 === ID.PixelHeight) t.height = uint(b, s2, n2); });
      else if (id === ID.Audio) each(b, s, s + n, (i2, s2, n2) => { if (i2 === ID.SamplingFrequency) t.rate = float(b, s2, n2); if (i2 === ID.Channels) t.channels = uint(b, s2, n2); });
      else if (id === ID.ContentEncodings) each(b, s, s + n, (i2, s2, n2) => each(b, s2, s2 + n2, (i3, s3, n3) => {
        if (i3 !== ID.ContentCompression) return;
        var algo = 0, set = null;
        each(b, s3, s3 + n3, (i4, s4, n4) => { if (i4 === ID.ContentCompAlgo) algo = uint(b, s4, n4); if (i4 === ID.ContentCompSettings) set = b.slice(s4, s4 + n4); });
        if (algo === 3) t.strip = set; else t.compressed = true;
      }));
      else if (id === ID.BlockAdditionMapping) {
        var type = '', extra = null;
        each(b, s, s + n, (i2, s2, n2) => { if (i2 === ID.BlockAddIDType) type = uint(b, s2, n2); if (i2 === ID.BlockAddIDExtraData) extra = b.subarray(s2, s2 + n2); });
        if (extra && extra.length > 3) t.dvProfile = extra[2] >> 1;
      }
    });
    return t;
  }

  // Video: H.264/HEVC (not Dolby Vision profile 5, whose picture only a DV decoder shows right). Audio: AAC/AC-3/E-AC-3, English first.
  function pickTracks() {
    var v = tracks.find(t => t.type === 1 && !t.compressed && t.priv && (t.codec === 'V_MPEG4/ISO/AVC' || t.codec === 'V_MPEGH/ISO/HEVC'));
    if (!v) throw new Error('video format not playable here');
    if (v.dvProfile === 5) throw new Error('Dolby Vision profile 5');
    var okA = t => t.type === 2 && !t.compressed && /^A_(AAC|AC3|EAC3)/.test(t.codec);
    var en = t => /^en/i.test(t.lang) || /english/i.test(t.name);
    var auds = tracks.filter(okA);
    var a = auds.find(t => en(t) && !/commentary/i.test(t.name)) || auds.find(t => t.lang === 'und' && !/commentary/i.test(t.name)) || auds.find(t => t.def) || auds[0];
    if (opts.noAudio) a = null; // tests: the picture alone
    else if (!a) throw new Error('audio format not playable here');
    v.kind = 'video'; v.mp4id = 1; v.scale = 90000;
    v.codecStr = v.codec === 'V_MPEG4/ISO/AVC' ? 'avc1.' + [1, 2, 3].map(i => ('0' + hex(v.priv[i])).slice(-2)).join('') : hvcCodec(v.priv);
    v.entry = v.codec === 'V_MPEG4/ISO/AVC' ? visualEntry('avc1', v.width, v.height, 'avcC', v.priv) : visualEntry('hvc1', v.width, v.height, 'hvcC', v.priv);
    if (!a) { byNum[v.num] = v; textTracks(); return [v]; }
    a.kind = 'audio'; a.mp4id = 2; a.rate = Math.round(a.rate || 48000); a.scale = a.rate; a.channels = a.channels || 2;
    if (/^A_AAC/.test(a.codec)) {
      var asc = a.priv;
      if (!asc || !asc.length) { var fi = [96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000].indexOf(a.rate); asc = u8([(2 << 3) | (fi >> 1), ((fi & 1) << 7) | (a.channels << 3)]); }
      a.codecStr = 'mp4a.40.' + (asc[0] >> 3); a.entry = audioEntry('mp4a', a.channels, a.rate, esds(asc)); a.frame = 1024;
    } else a.pending = true; // AC-3/E-AC-3: the sample entry comes from the first frame
    byNum[v.num] = v; byNum[a.num] = a;
    textTracks();
    return [v, a];
  }

  // Text subtitles (SRT, ASS) become the video's subtitle tracks, off until picked in the Subtitles menu; their cues
  // arrive with the clusters as they're read.
  var LANG = { eng: 'English', spa: 'Spanish', fre: 'French', fra: 'French', ger: 'German', deu: 'German', ita: 'Italian', por: 'Portuguese', hin: 'Hindi', ara: 'Arabic' };
  function textTracks() {
    tracks.filter(t => t.type === 0x11 && !t.compressed && /^S_TEXT\/(UTF8|ASS|SSA|WEBVTT)/.test(t.codec)).forEach(t => {
      var el = document.createElement('track');
      el.kind = 'subtitles'; el.label = t.name || LANG[t.lang] || t.lang; el.srclang = t.lang;
      video.appendChild(el); el.track.mode = 'disabled';
      t.kind = 'sub'; t.el = el; t.seen = new Set(); byNum[t.num] = t;
    });
  }
  function subtitle(t, start, dur, data) {
    var text = new TextDecoder().decode(t.strip ? cat([t.strip, data]) : data);
    if (/ASS|SSA/.test(t.codec)) text = text.split(',').slice(8).join(',').replace(/\{[^}]*\}/g, '').replace(/\\N/gi, '\n');
    text = text.trim(); var key = start.toFixed(2) + text;
    if (!text || t.seen.has(key)) return; // read again after a seek
    t.seen.add(key);
    try { t.el.track.addCue(new VTTCue(start, start + dur, text)); } catch (e) {}
  }
  // Frames of one Block / SimpleBlock (with lacing).
  function blockFrames(b, p, end) {
    var x = b[p], n = 1; while (n <= 8 && !(x & (0x80 >> (n - 1)))) n++;
    var num = x & (0xFF >> n); for (var i = 1; i < n; i++) num = num * 256 + b[p + i];
    p += n;
    var rel = (b[p] << 8 | b[p + 1]); if (rel & 0x8000) rel -= 0x10000;
    var flags = b[p + 2]; p += 3;
    var lacing = (flags >> 1) & 3, frames = [];
    if (!lacing) frames.push(b.subarray(p, end));
    else {
      var count = b[p++] + 1, sizes = [];
      if (lacing === 1) for (var k = 0; k < count - 1; k++) { var sz = 0, c; do { c = b[p++]; sz += c; } while (c === 255); sizes.push(sz); }
      else if (lacing === 3) {
        var vint = signed => { var y = b[p], m = 1; while (m <= 8 && !(y & (0x80 >> (m - 1)))) m++; var v = y & (0xFF >> m); for (var j = 1; j < m; j++) v = v * 256 + b[p + j]; p += m; return signed ? v - (Math.pow(2, 7 * m - 1) - 1) : v; };
        var first = vint(false); sizes.push(first);
        for (var k2 = 1; k2 < count - 1; k2++) sizes.push(sizes[k2 - 1] + vint(true));
      }
      if (lacing === 2) { var each1 = (end - p) / count; for (var k3 = 0; k3 < count; k3++) frames.push(b.subarray(p + k3 * each1, p + (k3 + 1) * each1)); }
      else {
        var used = sizes.reduce((s, v) => s + v, 0); sizes.push(end - p - used);
        sizes.forEach(s => { frames.push(b.subarray(p, p + s)); p += s; });
      }
    }
    return { num: num, rel: rel, key: !!(flags & 0x80), frames: frames };
  }
  // One cluster -> its samples per track (decode order, decode + presentation times).
  function cluster(b, p, end) {
    var tc = 0, blocks = [];
    each(b, p, end, (id, s, n) => {
      if (id === ID.Timecode) tc = uint(b, s, n);
      else if (id === ID.SimpleBlock) blocks.push(blockFrames(b, s, s + n));
      else if (id === ID.BlockGroup) {
        var blk = null, ref = false, dur = 0;
        each(b, s, s + n, (i2, s2, n2) => { if (i2 === ID.Block) blk = blockFrames(b, s2, s2 + n2); if (i2 === ID.ReferenceBlock) ref = true; if (i2 === ID.BlockDuration) dur = uint(b, s2, n2); });
        if (blk) { blk.key = !ref; blk.dur = dur; blocks.push(blk); }
      }
    });
    var msOf = r => (tc + r) * scale / 1e6;
    tracks.forEach(t => { if (t.mp4id) t.out = []; });
    var v = tracks.find(t => t.kind === 'video'), a = tracks.find(t => t.kind === 'audio');
    blocks.forEach(bl => {
      var t = byNum[bl.num]; if (!t) return;
      if (t.kind === 'sub') return subtitle(t, msOf(bl.rel) / 1000, bl.dur ? bl.dur * scale / 1e9 : 3, bl.frames[0]);
      var data = bl.frames.map(f => t.strip ? cat([t.strip, f]) : f.slice());
      if (t.kind === 'video') data.forEach(d => t.out.push({ pts: msOf(bl.rel), key: bl.key, data: d }));
      else data.forEach((d, i) => t.out.push({ t: msOf(bl.rel), i: i, data: d }));
    });
    // Video: Matroska keeps presentation times only. Decode times advance one frame at a time from where reading
    // started: per-cluster sorting went backwards where B-frames cross a cluster edge, and the browser then dropped
    // frames to the next keyframe (gaps playback stopped at).
    if (v.out.length) {
      if (!vClock) {
        var pts = v.out.map(x => x.pts).sort((x, y) => x - y);
        var step = v.defDur || (pts.length > 1 ? (pts[pts.length - 1] - pts[0]) / (pts.length - 1) : 1000 / 24);
        vClock = { step: step * 90, at: Math.max(0, pts[0] * 90 - 3 * step * 90), n: 0 };
      }
      var tick = n => Math.round(vClock.at + n * vClock.step);
      v.out.forEach(x => { x.dts = tick(vClock.n++); x.cts = Math.round(x.pts * 90) - x.dts; x.dur = tick(vClock.n) - x.dts; });
    }
    if (a && a.out.length) {
      if (a.pending) dolbyEntry(a, a.out[0].data);
      if (a.decode) a.out = decodeAudio(a, a.out);
      a.out.forEach(x => { x.dts = Math.max(0, Math.round(x.t * a.rate / 1000) + x.i * a.frame); x.dur = a.frame; });
    }
    return { start: v.out.length ? v.out[0].pts / 1000 : a && a.out.length ? a.out[0].t / 1000 : 0 };
  }

  // AC-3/E-AC-3: the sample entry comes from the first frame. Played as is where the browser decodes Dolby (Safari),
  // otherwise decoded by a52.js into FLAC (same channels; 2.0 stays 2.0, 5.1 stays 5.1).
  function dolbyEntry(a, f) {
    var ac3 = a.codec === 'A_AC3';
    if (!a.decode) {
      if (ac3) { a.entry = audioEntry('ac-3', a.channels, a.rate, dac3(f)); a.codecStr = 'ac-3'; a.frame = 1536; }
      else { var d3 = dec3(f, a.rate); a.entry = audioEntry('ec-3', a.channels, a.rate, d3.box); a.codecStr = 'ec-3'; a.frame = 256 * d3.blocks; }
    } else {
      var r = new A52.Decoder().decode(f, 0, A52.frameSize(f, 0) || f.length); // throws on what a52.js can't decode (AHT, enhanced coupling)
      a.out_ch = r.acmod === 1 && !r.lfe ? 1 : r.acmod <= 2 && !r.lfe ? 2 : 6;
      a.rate = a.scale = r.rate; a.frame = r.blocks * 256; a.dec = new A52.Decoder();
      a.entry = audioEntry('fLaC', a.out_ch, a.rate, box('dfLa', be(0, 4), A52.flacConfig(a.out_ch, a.rate, a.frame)));
      a.codecStr = 'flac';
    }
    a.pending = false;
  }
  // Matroska frames of Dolby audio -> FLAC frames. One Matroska frame can hold several syncframes (E-AC-3 7.1: the
  // extra channels come as a dependent substream, skipped: the 5.1 core plays).
  var SQ = Math.SQRT1_2;
  function decodeAudio(a, frames) {
    var out = [];
    frames.forEach(x => {
      var d = x.data, p = 0, k = 0;
      while (p + 6 <= d.length) {
        var n = A52.frameSize(d, p); if (!n || p + n > d.length) break;
        var eac3 = ((d[p + 5] >> 3) & 31) > 10, dependent = eac3 && ((d[p + 2] >> 6) === 1 || (d[p + 2] >> 3 & 7) !== 0);
        if (!dependent) {
          var pcm;
          try { pcm = mapChannels(a.dec.decode(d, p, p + n), a.out_ch); }
          catch (e) { pcm = []; for (var c = 0; c < a.out_ch; c++) pcm.push(new Float32Array(a.frame)); } // a bad frame: silence, timing kept
          out.push({ t: x.t, i: x.i + k++, data: A52.flacFrame(pcm, a.rate, Math.round(x.t * a.rate / 1000 / a.frame) + k) });
        }
        p += n;
      }
    });
    return out;
  }
  function mapChannels(r, want) {
    var p = r.pcm, n = p[0].length, z = new Float32Array(n), L = z, R = z, C = z, SL = z, SR = z, LFE = r.lfe ? p[p.length - 1] : z;
    switch (r.acmod) {
      case 0: case 2: L = p[0]; R = p[1]; break;
      case 1: C = p[0]; break;
      case 3: L = p[0]; C = p[1]; R = p[2]; break;
      case 4: L = p[0]; R = p[1]; SL = SR = p[2].map(v => v * SQ); break;
      case 5: L = p[0]; C = p[1]; R = p[2]; SL = SR = p[3].map(v => v * SQ); break;
      case 6: L = p[0]; R = p[1]; SL = p[2]; SR = p[3]; break;
      case 7: L = p[0]; C = p[1]; R = p[2]; SL = p[3]; SR = p[4]; break;
    }
    if (want === 6) return [L, R, C, LFE, SL, SR];
    if (want === 1) return [r.acmod === 1 ? C : L.map((v, i) => (v + R[i]) / 2)];
    if (r.acmod === 1) return [C, C];
    return [L.map((v, i) => v + SQ * (C[i] + SL[i])), R.map((v, i) => v + SQ * (C[i] + SR[i]))];
  }

  /* ---- MediaSource */
  var append = data => new Promise((res, rej) => {
    if (dead) return rej(new Error('stopped'));
    var done = () => { sb.removeEventListener('updateend', done); sb.removeEventListener('error', bad); res(); };
    var bad = () => { sb.removeEventListener('updateend', done); sb.removeEventListener('error', bad); rej(new Error('append failed')); };
    sb.addEventListener('updateend', done); sb.addEventListener('error', bad);
    try { sb.appendBuffer(data); } catch (e) { done(); rej(e); }
  });
  var idle = () => sb.updating ? new Promise(r => sb.addEventListener('updateend', r, { once: true })) : Promise.resolve();
  function aheadOf(t) { var r = video.buffered; for (var i = 0; i < r.length; i++) if (r.start(i) <= t + 0.3 && r.end(i) > t) return r.end(i) - t; return 0; }
  async function trim() {
    var t = video.currentTime, r = sb.buffered;
    if (r.length && r.start(0) < t - 20) { await idle(); sb.remove(0, t - 10); await idle(); }
  }

  // Read clusters from byte `from` on, appending each; waits while 30 s are buffered ahead.
  async function pump(from, my) {
    vClock = null; // decode times restart where this read starts
    tracks.forEach(t => { if (t.dec) t.dec = new A52.Decoder(); }); // and the audio decoder's overlap
    // buf[0, len) holds bytes from file offset `base`; it doubles when full (copying per network chunk was
    // gigabytes per 4K cluster) and slides down once whole clusters are used.
    var buf = new Uint8Array(1 << 20), len = 0, base = from, synced = cues.some(c => c.pos === from) || from === firstCluster;
    ctrl = new AbortController();
    var r = await fetch(url, { headers: { Range: `bytes=${from}-` }, signal: ctrl.signal });
    if (r.status !== 206 && !(r.status === 200 && from === 0)) throw new Error('host answered ' + r.status);
    var reader = r.body.getReader();
    for (;;) {
      if (my !== gen) { try { ctrl.abort(); } catch (e) {} return; }
      var c = await reader.read();
      if (c.done) break;
      if (len + c.value.length > buf.length) {
        var nb = new Uint8Array(Math.max(buf.length * 2, len + c.value.length)); nb.set(buf.subarray(0, len)); buf = nb;
      }
      buf.set(c.value, len); len += c.value.length;
      var p = 0;
      if (!synced) { // started mid-file: find the next Cluster
        for (; p + 4 <= len; p++) if (buf[p] === 0x1F && buf[p + 1] === 0x43 && buf[p + 2] === 0xB6 && buf[p + 3] === 0x75) break;
        if (p + 4 > len) { p = Math.max(0, len - 3); buf.copyWithin(0, p, len); len -= p; base += p; continue; }
        synced = true;
      }
      for (;;) {
        var h = header(buf, p, len);
        if (!h || h.size < 0 || p + h.len + h.size > len) break;
        if (h.id === ID.Cluster) {
          cluster(buf, p + h.len, p + h.len + h.size);
          if (my !== gen) return;
          var frag = fragment(seq++, tracks.filter(t => t.mp4id));
          await trim();
          try { await append(frag); }
          catch (e) { if (e && e.name === 'QuotaExceededError') { await idle(); sb.remove(0, Math.max(0, video.currentTime - 2)); await idle(); await append(frag); } else throw e; }
          readAt = base + p + h.len + h.size;
          while (my === gen && aheadOf(video.currentTime) > 30) await new Promise(res => setTimeout(res, 500));
        }
        p += h.len + h.size;
      }
      if (p) { buf.copyWithin(0, p, len); len -= p; base += p; }
    }
    if (my === gen && ms.readyState === 'open') { await idle(); try { ms.endOfStream(); } catch (e) {} }
  }
  function startAt(t) {
    var my = ++gen;
    if (ctrl) try { ctrl.abort(); } catch (e) {}
    var at = firstCluster;
    if (cues.length) { for (var i = 0; i < cues.length && cues[i].t <= t; i++) at = cues[i].pos; }
    else if (duration && t > 1) at = Math.max(firstCluster, Math.floor(firstCluster + (fileSize - firstCluster) * (t / (duration * scale / 1e9)))); // no index: estimate
    (async () => {
      await idle();
      if (my !== gen) return;
      pump(at, my).catch(e => { if (my === gen && !(e && e.name === 'AbortError')) fail(e); });
    })();
  }
  function onSeeking() {
    if (dead || !sb) return;
    if (aheadOf(video.currentTime) > 0.5) return;
    startAt(video.currentTime);
  }
  // Safari can drop buffered video on its own (ManagedMediaSource): if playback waits on a hole, read it again.
  var waitTimer = null;
  function onWaiting() { clearTimeout(waitTimer); waitTimer = setTimeout(() => { if (!dead && sb && !video.paused && aheadOf(video.currentTime) < 0.5) startAt(video.currentTime); }, 3000); }

  async function run() {
    await head();
    var picked = pickTracks(), au = picked[1];
    if (au && au.pending && !MS.isTypeSupported(au.codec === 'A_AC3' ? 'audio/mp4; codecs="ac-3"' : 'audio/mp4; codecs="ec-3"')) {
      if (!MS.isTypeSupported('audio/mp4; codecs="flac"')) throw new Error('Dolby audio not playable here');
      await loadA52(); au.decode = true;
    }
    // AC-3/E-AC-3 need a frame for their sample entry: read the first cluster once.
    if (picked[1] && picked[1].pending) {
      var first = await get(firstCluster, 262144), h = header(first, 0, first.length);
      if (!h || h.id !== ID.Cluster) throw new Error('no cluster');
      var end = Math.min(first.length, h.len + (h.size < 0 ? first.length : h.size));
      var tries = 0;
      while (picked[1].pending && tries++ < 4) {
        // scan this chunk's blocks for the audio track
        var p2 = h.len, found = false;
        each(first, p2, end, (id, s, n) => {
          if (found || (id !== ID.SimpleBlock && id !== ID.BlockGroup)) return;
          var bs = s, bn = n;
          if (id === ID.BlockGroup) each(first, s, s + n, (i2, s2, n2) => { if (i2 === ID.Block) { bs = s2; bn = n2; } });
          var bl = blockFrames(first, bs, bs + bn);
          if (bl.num !== picked[1].num) return;
          dolbyEntry(picked[1], picked[1].strip ? cat([picked[1].strip, bl.frames[0]]) : bl.frames[0]);
          found = true;
        });
        if (picked[1].pending) { first = await get(firstCluster, 262144 * Math.pow(4, tries)); end = Math.min(first.length, h.len + (h.size < 0 ? first.length : h.size)); }
      }
      if (picked[1].pending) throw new Error('no audio in the first cluster');
    }
    var mime = `video/mp4; codecs="${picked.map(t => t.codecStr).join(',')}"`;
    if (!MS.isTypeSupported(mime)) throw new Error('not playable here: ' + mime);
    ms = new MS();
    if (window.ManagedMediaSource && MS === window.ManagedMediaSource) video.disableRemotePlayback = true;
    var open = new Promise(r => ms.addEventListener('sourceopen', r, { once: true }));
    video.src = URL.createObjectURL(ms);
    await open;
    if (dead) return;
    sb = ms.addSourceBuffer(mime);
    if (duration) ms.duration = duration * scale / 1e9;
    await append(initSegment(picked));
    video.addEventListener('seeking', onSeeking);
    video.addEventListener('waiting', onWaiting);
    startAt(video.currentTime || 0);
  }
  function loadA52() {
    if (window.A52) return Promise.resolve();
    return new Promise((res, rej) => { var s = document.createElement('script'); s.src = BASE + 'a52.js'; s.onload = res; s.onerror = () => rej(new Error('a52.js')); document.head.appendChild(s); });
  }
  function destroy() {
    dead = true; gen++;
    tracks.forEach(t => { if (t.el) t.el.remove(); });
    if (ctrl) try { ctrl.abort(); } catch (e) {}
    clearTimeout(waitTimer);
    video.removeEventListener('seeking', onSeeking);
    video.removeEventListener('waiting', onWaiting);
  }
  run().catch(fail);
  return { destroy: destroy };
};
})();
