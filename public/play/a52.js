/* Dolby Digital (AC-3) and Dolby Digital Plus (E-AC-3) audio decoder, for browsers that can't play them (Chrome,
   Firefox). mkv.js decodes each frame here and hands the browser FLAC frames instead (lossless, played everywhere).
   Follows ATSC A/52; the bit-allocation tables are the standard's (they must match the encoder's bit for bit).
   E-AC-3 with Adaptive Hybrid Transform or Enhanced Coupling (both rare) is refused: decode() throws.
   window.A52 = { Decoder, flacFrame, flacConfig }. */
'use strict';
(function () {
/* ------------------------------------------------------------ tables (A/52 Annex/Section 7) */
var LOGADD = new Uint8Array(260);
[64, 63, 62, 61, 60, 59, 58, 57, 56, 55, 54, 53, 52, 52, 51, 50, 49, 48, 47, 47, 46, 45, 44, 44, 43, 42, 41, 41, 40, 39, 38, 38, 37, 36, 36,
  35, 35, 34, 33, 33, 32, 32, 31, 30, 30, 29, 29, 28, 28, 27, 27, 26, 26, 25, 25, 24, 24, 23, 23, 22, 22, 21, 21, 21, 20, 20, 19, 19, 19, 18,
  18, 18, 17, 17, 17, 16, 16, 16, 15, 15, 15, 14, 14, 14, 13, 13, 13, 13, 12, 12, 12, 12, 11, 11, 11, 11, 10, 10, 10, 10, 10, 9, 9, 9, 9, 9,
  8, 8, 8, 8, 8, 8, 7, 7, 7, 7, 7, 7, 6, 6, 6, 6, 6, 6, 6, 6, 5, 5, 5, 5, 5, 5, 5, 5, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 3, 3, 3, 3, 3, 3, 3, 3,
  3, 3, 3, 3, 3, 3, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
  1, 1, 1, 1, 1, 1, 1, 1, 1, 1].forEach((v, i) => { LOGADD[i] = v; });
// Hearing threshold per band, for 48 / 44.1 / 32 kHz.
var HTH = [1232, 1264, 1408, 1232, 1264, 1408, 1088, 1120, 1200, 1024, 1040, 1104, 992, 992, 1056, 960, 976, 1008, 944, 960, 992, 944, 944, 976,
  928, 944, 960, 928, 928, 944, 928, 928, 944, 928, 928, 944, 928, 928, 928, 912, 928, 928, 912, 912, 928, 912, 912, 928, 896, 912, 928, 896,
  896, 928, 880, 896, 928, 880, 896, 928, 864, 880, 912, 864, 880, 912, 848, 864, 912, 848, 864, 912, 832, 848, 896, 832, 848, 896, 816, 832,
  896, 800, 832, 880, 784, 800, 864, 768, 784, 848, 752, 768, 832, 752, 752, 816, 752, 752, 800, 752, 752, 784, 768, 752, 768, 784, 768, 752,
  832, 800, 752, 912, 848, 752, 992, 912, 768, 1056, 992, 784, 1120, 1056, 816, 1168, 1104, 848, 1184, 1184, 960, 1120, 1168, 1040, 1088,
  1120, 1136, 1088, 1088, 1184, 1312, 1152, 1120, 2048, 1584, 1088, 2112, 2112, 1104, 2112, 2112, 1248];
var BAPTAB = [0, 1, 1, 1, 1, 1, 2, 2, 3, 3, 3, 4, 4, 5, 5, 6, 6, 6, 6, 7, 7, 7, 7, 8, 8, 8, 8, 9, 9, 9, 9, 10, 10, 10, 10, 11, 11, 11, 11, 12,
  12, 12, 12, 13, 13, 13, 13, 14, 14, 14, 14, 14, 14, 14, 14, 15, 15, 15, 15, 15, 15, 15, 15, 15];
var BAND_START = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 31, 34, 37, 40, 43,
  46, 49, 55, 61, 67, 73, 79, 85, 97, 109, 121, 133, 157, 181, 205, 229, 253];
var BIN2BAND = new Uint8Array(256);
for (var bb = 0; bb < 50; bb++) for (var bi = BAND_START[bb]; bi < BAND_START[bb + 1]; bi++) BIN2BAND[bi] = bb;
for (bi = 253; bi < 256; bi++) BIN2BAND[bi] = 49;
var SLOWDEC = [0x0f, 0x11, 0x13, 0x15], FASTDEC = [0x3f, 0x53, 0x67, 0x7b], SLOWGAIN = [0x540, 0x4d8, 0x478, 0x410];
var DBPB = [0x000, 0x700, 0x900, 0xb00], FLOOR = [0x2f0, 0x2b0, 0x270, 0x230, 0x1f0, 0x170, 0x0f0, -2048];
var FASTGAIN = [0x080, 0x100, 0x180, 0x200, 0x280, 0x300, 0x380, 0x400];
var REMAT_BANDS = [13, 25, 37, 61, 253];
var QBITS = [0, 0, 0, 0, 0, 0, 5, 6, 7, 8, 9, 10, 11, 12, 14, 16];
var RATES = [48000, 44100, 32000];
var BITRATES = [32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384, 448, 512, 576, 640];
var NFCHANS = [2, 1, 2, 3, 3, 4, 4, 5];
// E-AC-3: default band structures, and the per-frame exponent strategy table (index -> 6 blocks' strategies).
var CPL_BANDS_DEF = [0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 1, 1, 1, 1];
var SPX_BANDS_DEF = [0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 1, 0, 1, 0, 1, 0, 1];
var FRM_EXPSTR = [1, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 3, 1, 0, 0, 0, 2, 0, 1, 0, 0, 0, 3, 3, 2, 0, 0, 2, 0, 0, 2, 0, 0, 2, 0, 3, 2, 0, 0, 3, 2, 0, 2,
  0, 0, 3, 3, 3, 2, 0, 1, 0, 0, 0, 2, 0, 2, 0, 0, 3, 2, 0, 2, 0, 2, 0, 2, 0, 2, 0, 3, 3, 2, 0, 3, 2, 0, 0, 2, 0, 3, 2, 0, 3, 2, 0, 3, 3, 2, 0,
  2, 0, 3, 3, 3, 3, 3, 1, 0, 0, 0, 0, 3, 1, 0, 0, 0, 3, 3, 2, 0, 0, 2, 0, 3, 2, 0, 0, 3, 3, 3, 2, 0, 2, 0, 0, 3, 2, 0, 2, 0, 3, 3, 2, 0, 3, 2,
  0, 3, 2, 0, 3, 3, 3, 3, 3, 1, 0, 0, 0, 3, 3, 2, 0, 0, 3, 3, 3, 2, 0, 2, 0, 3, 3, 2, 0, 3, 3, 3, 3, 3, 2, 0, 0, 3, 3, 3, 2, 0, 3, 3, 3, 3, 3, 2,
  0, 3, 3, 3, 3, 3, 3];
// Grouped mantissa levels (bap 1..5): value of code c is (2c - (levels - 1)) / levels.
var LEVELS = [0, 3, 5, 7, 11, 15];

/* ------------------------------------------------------------ transform: KBD window (alpha 5) and an FFT-based IMDCT */
var WIN = (function () {
  var n = 256, alpha2 = 4 * (5 * Math.PI / n) * (5 * Math.PI / n), local = new Float64Array(n), sum = 0, w = new Float32Array(512);
  var bessel = x => { var s = 1, t = 1; for (var k = 1; k < 50; k++) { t *= x / (4 * k * k); s += t; } return s; }; // I0(sqrt(x))
  for (var i = 0; i < n; i++) { sum += bessel(i * (n - i) * alpha2); local[i] = sum; }
  sum++;
  for (i = 0; i < n; i++) { w[i] = Math.sqrt(local[i] / sum); w[511 - i] = w[i]; }
  return w;
})();
// DCT-IV of size M (128 or 256) through an M/2-point complex FFT: u[n] = sum_k X[k] cos(pi/M (n+1/2)(k+1/2)).
function makeDct4(M) {
  var H = M / 2, re = new Float64Array(H), im = new Float64Array(H);
  var preC = new Float64Array(H), preS = new Float64Array(H), postC = new Float64Array(H), postS = new Float64Array(H);
  for (var k = 0; k < H; k++) {
    preC[k] = Math.cos(Math.PI * (4 * k + 1) / (4 * M)); preS[k] = -Math.sin(Math.PI * (4 * k + 1) / (4 * M));
    postC[k] = Math.cos(Math.PI * k / M); postS[k] = -Math.sin(Math.PI * k / M);
  }
  var bits = Math.log2(H), rev = new Uint16Array(H);
  for (k = 0; k < H; k++) { var r = 0; for (var b = 0; b < bits; b++) r |= ((k >> b) & 1) << (bits - 1 - b); rev[k] = r; }
  var twC = new Float64Array(H / 2), twS = new Float64Array(H / 2);
  for (k = 0; k < H / 2; k++) { twC[k] = Math.cos(2 * Math.PI * k / H); twS[k] = -Math.sin(2 * Math.PI * k / H); }
  return function (X, off, stride, u) { // X[off + stride*k], k < M -> u[0..M)
    for (var k = 0; k < H; k++) {
      var a = X[off + stride * 2 * k], c = X[off + stride * (M - 1 - 2 * k)], j = rev[k];
      re[j] = a * preC[k] - c * preS[k]; im[j] = a * preS[k] + c * preC[k];
    }
    for (var size = 2; size <= H; size <<= 1) {
      var half = size >> 1, step = H / size;
      for (var i = 0; i < H; i += size) for (var m = 0; m < half; m++) {
        var p = i + m, q = p + half, wr = twC[m * step], wi = twS[m * step];
        var tr = re[q] * wr - im[q] * wi, ti = re[q] * wi + im[q] * wr;
        re[q] = re[p] - tr; im[q] = im[p] - ti; re[p] += tr; im[p] += ti;
      }
    }
    for (k = 0; k < H; k++) {
      var cr = re[k] * postC[k] - im[k] * postS[k], ci = re[k] * postS[k] + im[k] * postC[k];
      u[2 * k] = cr; u[M - 1 - 2 * k] = -ci;
    }
  };
}
var DCT256 = makeDct4(256), DCT128 = makeDct4(128), SCALE = -2;

/* ------------------------------------------------------------ bit reader */
function Bits(b, p, end) { this.b = b; this.pos = p * 8; this.end = end * 8; }
Bits.prototype.read = function (n) {
  var v = 0, b = this.b;
  while (n--) { v = v * 2 + ((b[this.pos >> 3] >> (7 - (this.pos & 7))) & 1); this.pos++; }
  if (this.pos > this.end) throw new Error('a52: frame overrun');
  return v;
};
Bits.prototype.skip = function (n) { this.pos += n; if (this.pos > this.end) throw new Error('a52: frame overrun'); };
Bits.prototype.sread = function (n) { var v = this.read(n); return v >= 1 << (n - 1) ? v - (1 << n) : v; };

/* ------------------------------------------------------------ decoder */
// Channel index c: 0 = coupling channel, 1..nfch = full-bandwidth channels, nfch+1 = LFE.
function Decoder() {
  var arr = (T, n) => { var a = []; for (var i = 0; i < 7; i++) a.push(new T(n)); return a; };
  var exps = arr(Int8Array, 256), bap = arr(Uint8Array, 256), coef = arr(Float64Array, 256), delay = arr(Float64Array, 256);
  var psd = new Int32Array(256), bndpsd = new Int32Array(64), excite = new Int32Array(64), mask = new Int32Array(64);
  var y = new Float64Array(512), u = new Float64Array(256), u2 = new Float64Array(128);
  var start = new Int32Array(7), end = new Int32Array(7), expstr = [], fgain = new Int32Array(7), snr = new Int32Array(7);
  var dbaMode = new Int32Array(7), dbaSegs = [[], [], [], [], [], [], []];
  var cplco = [], cplBand = new Uint8Array(18), cplSizes = [], phase = new Uint8Array(18), inCpl = new Uint8Array(7);
  var spxBand = new Uint8Array(17), spxSizes = [], inSpx = new Uint8Array(7), spxNoise = [], spxSignal = [], spxAtten = new Int32Array(7);
  var firstSpx = new Uint8Array(7), firstCpl = new Uint8Array(7), firstLeak = 1;
  var remat = new Uint8Array(4), nRemat = 0, dynrng = 1, blksw = new Uint8Array(7), dith = new Uint8Array(7);
  var P = {}, cplInUse = [], cplStrat = [];
  for (var i = 0; i < 7; i++) { cplco.push(new Float64Array(18)); spxNoise.push(new Float64Array(17)); spxSignal.push(new Float64Array(17)); }
  for (i = 0; i < 6; i++) expstr.push(new Int32Array(7));
  var rng = 0x12345678; // dither / spectral-extension noise, uniform in [-1, 1)
  var noise = () => { rng = (Math.imul(rng, 1664525) + 1013904223) | 0; return rng / 2147483648; };

  function bitAlloc(c, isLfe) {
    var s = start[c], e = end[c], b = bap[c];
    if (snr[c] === -960) { b.fill(0); return; }
    var x = exps[c], bin, band, v, last;
    for (bin = s; bin < e; bin++) psd[bin] = 3072 - (x[bin] << 7);
    bin = s; band = BIN2BAND[s];
    do {
      v = psd[bin++]; last = Math.min(BAND_START[band + 1], e);
      for (; bin < last; bin++) { var mx = Math.max(v, psd[bin]); v = mx + LOGADD[Math.min(mx - ((v + psd[bin] + 1) >> 1), 255)]; }
      bndpsd[band++] = v;
    } while (e > BAND_START[band]);
    var bs = BIN2BAND[s], be = BIN2BAND[e - 1] + 1, fg = fgain[c], begin, fl, sl, lowcomp;
    var low = (a, b0, b1, bnd) => {
      if (bnd >= 20) return Math.max(a - 128, 0);
      if (b0 + 256 === b1) return bnd < 7 ? 384 : 320;
      return b0 > b1 ? Math.max(a - 64, 0) : a;
    };
    if (bs === 0) {
      lowcomp = low(0, bndpsd[0], bndpsd[1], 0); excite[0] = bndpsd[0] - fg - lowcomp;
      lowcomp = low(lowcomp, bndpsd[1], bndpsd[2], 1); excite[1] = bndpsd[1] - fg - lowcomp;
      begin = 7;
      for (band = 2; band < 7; band++) {
        if (!(isLfe && band === 6)) lowcomp = low(lowcomp, bndpsd[band], bndpsd[band + 1], band);
        fl = bndpsd[band] - fg; sl = bndpsd[band] - P.sgain; excite[band] = fl - lowcomp;
        if (!(isLfe && band === 6) && bndpsd[band] <= bndpsd[band + 1]) { begin = band + 1; break; }
      }
      for (band = begin; band < Math.min(be, 22); band++) {
        if (!(isLfe && band === 6)) lowcomp = low(lowcomp, bndpsd[band], bndpsd[band + 1], band);
        fl = Math.max(fl - P.fdecay, bndpsd[band] - fg); sl = Math.max(sl - P.sdecay, bndpsd[band] - P.sgain);
        excite[band] = Math.max(fl - lowcomp, sl);
      }
      begin = 22;
    } else { begin = bs; fl = (P.cplfleak << 8) + 768; sl = (P.cplsleak << 8) + 768; }
    for (band = begin; band < be; band++) {
      fl = Math.max(fl - P.fdecay, bndpsd[band] - fg); sl = Math.max(sl - P.sdecay, bndpsd[band] - P.sgain);
      excite[band] = Math.max(fl, sl);
    }
    for (band = bs; band < be; band++) {
      var t = P.dbknee - bndpsd[band]; if (t > 0) excite[band] += t >> 2;
      mask[band] = Math.max(HTH[(band >> P.srShift) * 3 + P.fscod], excite[band]);
    }
    if (dbaMode[c] <= 1) {
      band = bs;
      dbaSegs[c].forEach(sg => {
        band += sg[0];
        var d = sg[2] >= 4 ? (sg[2] - 3) << 7 : (sg[2] - 4) << 7;
        for (var k = 0; k < sg[1] && band < 50; k++) mask[band++] += d;
      });
    }
    bin = s; band = BIN2BAND[s];
    do {
      var m = (Math.max(mask[band] - snr[c] - P.floor, 0) & 0x1FE0) + P.floor;
      last = Math.min(BAND_START[++band], e);
      for (; bin < last; bin++) { var adr = (psd[bin] - m) >> 5; b[bin] = BAPTAB[adr < 0 ? 0 : adr > 63 ? 63 : adr]; }
    } while (e > last);
  }

  function exponents(g, c, strat, ngrps, abs, from) {
    var x = exps[c], j = from, prev = abs, size = strat === 3 ? 4 : strat;
    for (var grp = 0; grp < ngrps; grp++) {
      var code = g.read(7); if (code >= 125) throw new Error('a52: bad exponent');
      var d = [Math.floor(code / 25), Math.floor(code / 5) % 5, code % 5];
      for (var k = 0; k < 3; k++) {
        prev += d[k] - 2; if (prev < 0 || prev > 24) throw new Error('a52: bad exponent');
        for (var r = 0; r < size; r++) x[j++] = prev;
      }
    }
  }

  // Band sizes from a band structure (flags for subbands start+1 .. end-1 say "joined to the previous").
  function bandSizes(struct, s, e) {
    var sizes = [12];
    for (var sb = s + 1; sb < e; sb++) { if (struct[sb]) sizes[sizes.length - 1] += 12; else sizes.push(12); }
    return sizes;
  }

  /* One syncframe -> { rate, acmod, lfe, blocks, pcm: Float32Array per channel in A/52 order (fbw..., lfe) }. */
  this.decode = function (b, p, frameEnd) {
    var g = new Bits(b, p, frameEnd);
    if (g.read(16) !== 0x0B77) throw new Error('a52: no sync');
    var bsid = (b[p + 5] >> 3) & 31, eac3 = bsid > 10, fscod, rate, nblk = 6, acmod, lfeon, srShift = 0, strmtyp = 0;
    var snrStrat = 2, ahte = false, blkswSyntax = 1, dithSyntax = 1, baSyntax = 1, fgSyntax = 0, dbaSyntax = 1, skipSyntax = 1, spxAttenSyntax = 0;
    var frmExp = null;
    if (!eac3) {
      g.skip(16); fscod = g.read(2); g.read(6); if (fscod === 3) throw new Error('a52: bad rate');
      g.read(5); g.read(3); acmod = g.read(3);
      if ((acmod & 1) && acmod !== 1) g.skip(2); if (acmod & 4) g.skip(2); if (acmod === 2) g.skip(2);
      lfeon = g.read(1);
      for (var dm = 0; dm < (acmod === 0 ? 2 : 1); dm++) { g.skip(5); if (g.read(1)) g.skip(8); if (g.read(1)) g.skip(8); if (g.read(1)) g.skip(7); }
      g.skip(2); if (g.read(1)) g.skip(14); if (g.read(1)) g.skip(14);
      if (g.read(1)) g.skip((g.read(6) + 1) * 8);
      if (bsid > 8) srShift = bsid - 8;
      rate = RATES[fscod] >> srShift; firstLeak = 0;
    } else {
      strmtyp = g.read(2); g.read(3); g.read(11); fscod = g.read(2);
      if (fscod === 3) { var fs2 = g.read(2); if (fs2 === 3) throw new Error('a52: bad rate'); rate = RATES[fs2] / 2; srShift = 1; fscod = fs2; }
      else { nblk = [1, 2, 3, 6][g.read(2)]; rate = RATES[fscod]; }
      acmod = g.read(3); lfeon = g.read(1); g.skip(5);
      for (dm = 0; dm < (acmod === 0 ? 2 : 1); dm++) { g.skip(5); if (g.read(1)) g.skip(8); }
      if (strmtyp === 1 && g.read(1)) g.skip(16);
      if (g.read(1)) { // mixing metadata
        if (acmod > 2) { g.skip(2); if (acmod & 1) g.skip(6); if (acmod & 4) g.skip(6); }
        if (lfeon && g.read(1)) g.skip(5);
        if (strmtyp === 0) {
          for (dm = 0; dm < (acmod ? 1 : 2); dm++) if (g.read(1)) g.skip(6);
          if (g.read(1)) g.skip(6);
          var mixdef = g.read(2);
          if (mixdef === 1) g.skip(5); else if (mixdef === 2) g.skip(12); else if (mixdef === 3) g.skip((g.read(5) + 2) * 8);
          if (acmod < 2) for (dm = 0; dm < (acmod ? 1 : 2); dm++) if (g.read(1)) g.skip(14);
          if (g.read(1)) for (var bk = 0; bk < nblk; bk++) if (nblk === 1 || g.read(1)) g.skip(5);
        }
      }
      if (g.read(1)) { // informational metadata
        g.skip(5); if (acmod === 2) g.skip(4); if (acmod >= 6) g.skip(2);
        for (dm = 0; dm < (acmod ? 1 : 2); dm++) if (g.read(1)) g.skip(8);
        if (!srShift) g.skip(1);
      }
      if (strmtyp === 0 && nblk !== 6) g.skip(1);
      if (strmtyp === 2 && (nblk === 6 || g.read(1))) g.skip(6);
      if (g.read(1)) g.skip((g.read(6) + 1) * 8);
    }
    var nfch = NFCHANS[acmod], nch = nfch + lfeon, lfeCh = lfeon ? nfch + 1 : -1;
    P.fscod = fscod; P.srShift = srShift;
    if (eac3) { // audio frame: strategies for all blocks
      var expstre = 1; if (nblk === 6) { expstre = g.read(1); ahte = !!g.read(1); }
      snrStrat = g.read(2); var transproce = g.read(1); blkswSyntax = g.read(1); if (!blkswSyntax) blksw.fill(0);
      dithSyntax = g.read(1); if (!dithSyntax) dith.fill(1);
      baSyntax = g.read(1);
      if (!baSyntax) { P.sdecay = SLOWDEC[2] >> srShift; P.fdecay = FASTDEC[1] >> srShift; P.sgain = SLOWGAIN[1]; P.dbknee = DBPB[2]; P.floor = FLOOR[7]; }
      fgSyntax = g.read(1); dbaSyntax = g.read(1); skipSyntax = g.read(1); spxAttenSyntax = g.read(1);
      var ncpl = 0;
      for (bk = 0; bk < nblk; bk++) {
        if (acmod > 1) { cplStrat[bk] = !bk || g.read(1); cplInUse[bk] = cplStrat[bk] ? g.read(1) : cplInUse[bk - 1]; }
        else { cplStrat[bk] = 0; cplInUse[bk] = 0; }
        ncpl += cplInUse[bk];
      }
      if (expstre) {
        for (bk = 0; bk < nblk; bk++) for (var c = cplInUse[bk] ? 0 : 1; c <= nfch; c++) expstr[bk][c] = g.read(2);
      } else {
        for (c = acmod > 1 && ncpl ? 0 : 1; c <= nfch; c++) { var fx = g.read(5); for (bk = 0; bk < 6; bk++) expstr[bk][c] = FRM_EXPSTR[fx * 6 + bk]; }
      }
      if (lfeon) for (bk = 0; bk < nblk; bk++) expstr[bk][lfeCh] = g.read(1);
      if (strmtyp === 0 && (nblk === 6 || g.read(1))) g.skip(5 * nfch);
      if (ahte) {
        for (c = 0; c <= nch; c++) {
          var aht = 1;
          for (bk = 1; bk < 6; bk++) if (expstr[bk][c] !== 0 || (!c && cplStrat[bk])) { aht = 0; break; }
          if (aht && g.read(1)) throw new Error('a52: AHT not supported');
        }
      }
      if (!snrStrat) { var s0 = ((g.read(6) - 15) << 4) + g.read(4); snr.fill(s0 << 2); }
      if (transproce) for (c = 1; c <= nfch; c++) if (g.read(1)) g.skip(18);
      for (c = 1; c <= nfch; c++) spxAtten[c] = spxAttenSyntax && g.read(1) ? g.read(5) : -1;
      if (nblk > 1 && g.read(1)) g.skip((nblk - 1) * (4 + Math.floor(Math.log2((frameEnd - p) - 1))));
      for (c = 1; c <= nfch; c++) { firstSpx[c] = 1; firstCpl[c] = 1; }
      firstLeak = 1;
    }
    dith[0] = 0; if (lfeon) dith[lfeCh] = 0;
    var pcm = []; for (c = 0; c < nch; c++) pcm.push(new Float32Array(nblk * 256));
    for (var blk = 0; blk < nblk; blk++) block(g, blk, eac3, acmod, nfch, nch, lfeon, lfeCh, strmtyp, snrStrat, blkswSyntax, dithSyntax, baSyntax, fgSyntax, dbaSyntax, skipSyntax, pcm);
    return { rate: rate, acmod: acmod, lfe: lfeon, blocks: nblk, pcm: pcm };
  };

  var spx = { in: 0, dstStart: 0, srcStart: 0, dstEnd: 0 };
  var ga = { b1: [], b2: [], b4: [] };
  function block(g, blk, eac3, acmod, nfch, nch, lfeon, lfeCh, strmtyp, snrStrat, blkswSyntax, dithSyntax, baSyntax, fgSyntax, dbaSyntax, skipSyntax, pcm) {
    var c, bnd, bin, k;
    if (blkswSyntax) for (c = 1; c <= nfch; c++) blksw[c] = g.read(1);
    if (dithSyntax) for (c = 1; c <= nfch; c++) dith[c] = g.read(1);
    for (var dm = 0; dm < (acmod === 0 ? 2 : 1); dm++) {
      if (g.read(1)) { var d = g.read(8); var gain = Math.pow(2, (d >> 5) - ((d >> 7) << 3) - 5) * ((d & 31) | 32); if (!dm) dynrng = gain; }
      else if (!blk && !dm) dynrng = 1;
    }
    // spectral extension (E-AC-3)
    if (eac3 && (!blk || g.read(1))) {
      spx.in = g.read(1);
      if (spx.in) {
        if (acmod === 1) inSpx[1] = 1; else for (c = 1; c <= nfch; c++) inSpx[c] = g.read(1);
        var dst = g.read(2), sb0 = g.read(3) + 2, sb1 = g.read(3) + 5;
        if (sb0 > 7) sb0 += sb0 - 7; if (sb1 > 7) sb1 += sb1 - 7;
        spx.dstStart = dst * 12 + 25; spx.srcStart = sb0 * 12 + 25; spx.dstEnd = sb1 * 12 + 25;
        if (sb0 >= sb1 || spx.dstStart >= spx.srcStart) throw new Error('a52: bad spx range');
        if (!blk) spxBand.set(SPX_BANDS_DEF);
        if (g.read(1)) for (k = sb0 + 1; k < sb1; k++) spxBand[k] = g.read(1);
        spxSizes = bandSizes(spxBand, sb0, sb1);
      }
    }
    if (!eac3 || !spx.in) { spx.in = 0; for (c = 1; c <= nfch; c++) { inSpx[c] = 0; firstSpx[c] = 1; } }
    if (spx.in) for (c = 1; c <= nfch; c++) {
      if (!inSpx[c]) { firstSpx[c] = 1; continue; }
      if (firstSpx[c] || g.read(1)) {
        firstSpx[c] = 0;
        var blend = g.read(5) / 32, mstr = g.read(2) * 3;
        bin = spx.srcStart;
        for (bnd = 0; bnd < spxSizes.length; bnd++) {
          var size = spxSizes[bnd], nratio = Math.min(1, Math.max(0, (bin + (size >> 1)) / spx.dstEnd - blend));
          bin += size;
          var e = g.read(4), m = g.read(2);
          m = e === 15 ? m << 1 : m + 4;
          var co = m * Math.pow(2, 25 - e - mstr) / 8388608;
          spxNoise[c][bnd] = Math.sqrt(3 * nratio) * co; spxSignal[c][bnd] = Math.sqrt(1 - nratio) * co;
        }
      }
    }
    // coupling strategy
    if (eac3 ? cplStrat[blk] : g.read(1)) {
      if (!eac3) cplInUse[blk] = g.read(1);
      if (cplInUse[blk]) {
        if (eac3 && g.read(1)) throw new Error('a52: enhanced coupling not supported');
        if (eac3 && acmod === 2) { inCpl[1] = 1; inCpl[2] = 1; } else for (c = 1; c <= nfch; c++) inCpl[c] = g.read(1);
        P.phaseInUse = acmod === 2 ? g.read(1) : 0;
        var cs = g.read(4), ce = spx.in ? (spx.srcStart - 37) / 12 : g.read(4) + 3;
        if (cs >= ce) throw new Error('a52: bad coupling range');
        start[0] = cs * 12 + 37; end[0] = ce * 12 + 37;
        if (!blk) cplBand.set(CPL_BANDS_DEF);
        if (!eac3 || g.read(1)) for (k = cs + 1; k < ce; k++) cplBand[k] = g.read(1);
        cplSizes = bandSizes(cplBand, cs, ce);
      } else {
        for (c = 1; c <= nfch; c++) { inCpl[c] = 0; firstCpl[c] = 1; }
        firstLeak = eac3 ? 1 : 0; P.phaseInUse = 0;
      }
    } else if (!eac3) {
      if (!blk) throw new Error('a52: no coupling strategy in block 0');
      cplInUse[blk] = cplInUse[blk - 1];
    }
    var cpl = cplInUse[blk];
    if (cpl) {
      var coordsNew = false;
      for (c = 1; c <= nfch; c++) {
        if (!inCpl[c]) { firstCpl[c] = 1; continue; }
        if ((eac3 && firstCpl[c]) || g.read(1)) {
          firstCpl[c] = 0; coordsNew = true;
          var mst = 3 * g.read(2);
          for (bnd = 0; bnd < cplSizes.length; bnd++) {
            var ce2 = g.read(4), cm = g.read(4);
            cplco[c][bnd] = (ce2 === 15 ? cm / 16 : (cm + 16) / 32) * 8 * Math.pow(2, -(ce2 + mst));
          }
        } else if (!blk) throw new Error('a52: no coupling coordinates in block 0');
      }
      if (acmod === 2 && coordsNew) for (bnd = 0; bnd < cplSizes.length; bnd++) phase[bnd] = P.phaseInUse ? g.read(1) : 0;
    }
    // rematrixing
    if (acmod === 2) {
      if ((eac3 && !blk) || g.read(1)) {
        nRemat = 4;
        if (cpl && start[0] <= 61) nRemat -= 1 + (start[0] === 37 ? 1 : 0);
        else if (spx.in && spx.srcStart <= 61) nRemat--;
        for (bnd = 0; bnd < nRemat; bnd++) remat[bnd] = g.read(1);
      } else if (!blk) nRemat = 0;
    }
    // exponent strategies, bandwidth, exponents
    if (!eac3) for (c = cpl ? 0 : 1; c <= nch; c++) expstr[blk][c] = g.read(c === lfeCh ? 1 : 2);
    for (c = 1; c <= nfch; c++) if (expstr[blk][c]) {
      start[c] = 0;
      if (inCpl[c] && cpl) end[c] = start[0];
      else if (inSpx[c]) end[c] = spx.srcStart;
      else { var bw = g.read(6); if (bw > 60) throw new Error('a52: bad bandwidth'); end[c] = bw * 3 + 73; }
    }
    if (lfeon) { start[lfeCh] = 0; end[lfeCh] = 7; }
    for (c = cpl ? 0 : 1; c <= nch; c++) {
      var st = expstr[blk][c]; if (!st) continue;
      var gs = c === lfeCh ? 3 : 3 << (st - 1);
      var ngrps = c === lfeCh ? 2 : c === 0 ? (end[0] - start[0]) / gs : Math.floor((end[c] + gs - 4) / gs);
      var abs = g.read(4) << (c === 0 ? 1 : 0);
      exponents(g, c, c === lfeCh ? 1 : st, ngrps, abs, c === 0 ? start[0] : 1);
      if (c !== 0) exps[c][0] = abs;
      if (c !== 0 && c !== lfeCh) g.skip(2);
    }
    // bit allocation parameters
    if (baSyntax) {
      if (g.read(1)) { P.sdecay = SLOWDEC[g.read(2)] >> P.srShift; P.fdecay = FASTDEC[g.read(2)] >> P.srShift; P.sgain = SLOWGAIN[g.read(2)]; P.dbknee = DBPB[g.read(2)]; P.floor = FLOOR[g.read(3)]; }
      else if (!blk) throw new Error('a52: no bit allocation in block 0');
    }
    if (snrStrat && ((eac3 && !blk) || g.read(1))) {
      var csnr = (g.read(6) - 15) << 4, sv = 0;
      for (c = cpl ? 0 : 1, k = c; c <= nch; c++) {
        if (c === k || snrStrat === 2) sv = (csnr + g.read(4)) << 2;
        snr[c] = sv;
        if (!eac3) fgain[c] = FASTGAIN[g.read(3)];
      }
    }
    if (eac3) {
      if (fgSyntax && g.read(1)) { for (c = cpl ? 0 : 1; c <= nch; c++) fgain[c] = FASTGAIN[g.read(3)]; }
      else if (!blk) for (c = 0; c <= nch; c++) fgain[c] = FASTGAIN[4];
      if (strmtyp === 0 && g.read(1)) g.skip(10);
    }
    if (cpl) {
      if (firstLeak || g.read(1)) { P.cplfleak = g.read(3); P.cplsleak = g.read(3); }
      else if (!eac3 && !blk) throw new Error('a52: no coupling leak in block 0');
      firstLeak = 0;
    }
    if (dbaSyntax && g.read(1)) {
      for (c = cpl ? 0 : 1; c <= nfch; c++) dbaMode[c] = g.read(2);
      for (c = cpl ? 0 : 1; c <= nfch; c++) if (dbaMode[c] === 1) {
        var ns = g.read(3) + 1; dbaSegs[c] = [];
        for (var sg = 0; sg < ns; sg++) dbaSegs[c].push([g.read(5), g.read(4), g.read(3)]);
      }
    } else if (!blk) dbaMode.fill(2);
    if (skipSyntax && g.read(1)) g.skip(g.read(9) * 8);
    // bit allocation, then mantissas
    if (cpl) bitAlloc(0, false);
    for (c = 1; c <= nch; c++) bitAlloc(c, c === lfeCh);
    ga.b1 = []; ga.b2 = []; ga.b4 = [];
    var gotCpl = false;
    for (c = 1; c <= nch; c++) {
      mantissas(g, c, dith[c]);
      if (cpl && inCpl[c]) {
        if (!gotCpl) { mantissas(g, 0, 1); gotCpl = true; }
        uncouple(c);
        for (bin = end[0]; bin < 256; bin++) coef[c][bin] = 0;
      } else for (bin = end[c]; bin < 256; bin++) coef[c][bin] = 0;
    }
    if (acmod === 2) {
      var re = Math.min(end[1], end[2]); // coupled channels end where coupling starts
      for (bnd = 0; bnd < nRemat; bnd++) if (remat[bnd]) {
        for (bin = REMAT_BANDS[bnd]; bin < Math.min(re, REMAT_BANDS[bnd + 1]); bin++) {
          var l = coef[1][bin], r = coef[2][bin]; coef[1][bin] = l + r; coef[2][bin] = l - r;
        }
      }
    }
    if (spx.in) spectralExtension(nfch);
    for (c = 1; c <= nch; c++) transform(c, blk, pcm[c - 1]);
  }

  function mantissas(g, c, dither) {
    var b = bap[c], x = exps[c], o = coef[c];
    for (var bin = start[c]; bin < end[c]; bin++) {
      var q = b[bin], m;
      if (q === 0) m = c === 0 ? 0 : dither ? noise() * 0.7071 / 2 : 0;
      else if (q === 1) { if (!ga.b1.length) { var v = g.read(5); ga.b1 = [Math.floor(v / 9), Math.floor(v / 3) % 3, v % 3]; } m = (2 * ga.b1.shift() - 2) / 3; }
      else if (q === 2) { if (!ga.b2.length) { v = g.read(7); ga.b2 = [Math.floor(v / 25), Math.floor(v / 5) % 5, v % 5]; } m = (2 * ga.b2.shift() - 4) / 5; }
      else if (q === 3) m = (2 * g.read(3) - 6) / 7;
      else if (q === 4) { if (!ga.b4.length) { v = g.read(7); ga.b4 = [Math.floor(v / 11), v % 11]; } m = (2 * ga.b4.shift() - 10) / 11; }
      else if (q === 5) m = (2 * g.read(4) - 14) / 15;
      else { var nb = QBITS[q]; m = g.sread(nb) / (1 << (nb - 1)); }
      o[bin] = m * Math.pow(2, -x[bin]);
      if (c === 0 && q === 0) o[bin] = NaN; // a coupled channel adds its own dither here (or not)
    }
  }
  function uncouple(c) {
    var bin = start[0], src = coef[0], o = coef[c];
    for (var bnd = 0; bnd < cplSizes.length; bnd++) {
      var f = cplco[c][bnd] * (c === 2 && phase[bnd] ? -1 : 1), e = bin + cplSizes[bnd];
      for (; bin < e; bin++) {
        var v = src[bin];
        o[bin] = v === v ? v * f : dith[c] ? noise() * 0.7071 / 2 * Math.pow(2, -exps[0][bin]) * f : 0;
      }
    }
  }
  function spectralExtension(nfch) {
    var bin = spx.dstStart, wrap = [1], copies = [], bnd, i, cs;
    for (bnd = 0; bnd < spxSizes.length; bnd++) {
      var size = spxSizes[bnd];
      if (bin + size > spx.srcStart) { copies.push(bin - spx.dstStart); bin = spx.dstStart; wrap[bnd] = 1; }
      for (i = 0; i < size; i += cs) {
        if (bin === spx.srcStart) { copies.push(bin - spx.dstStart); bin = spx.dstStart; }
        cs = Math.min(size - i, spx.srcStart - bin); bin += cs;
      }
    }
    copies.push(bin - spx.dstStart);
    for (var c = 1; c <= nfch; c++) {
      if (!inSpx[c]) continue;
      var o = coef[c]; bin = spx.srcStart;
      copies.forEach(n => { o.copyWithin(bin, spx.dstStart, spx.dstStart + n); bin += n; });
      var rms = []; bin = spx.srcStart;
      for (bnd = 0; bnd < spxSizes.length; bnd++) { var acc = 0; for (i = 0; i < spxSizes[bnd]; i++, bin++) acc += o[bin] * o[bin]; rms.push(Math.sqrt(acc / spxSizes[bnd])); }
      if (spxAtten[c] >= 0) {
        var at = [0, 1, 2].map(j => Math.pow(2, -(j + 1) * (spxAtten[c] + 1) / 15));
        bin = spx.srcStart - 2;
        for (bnd = 0; bnd < spxSizes.length; bnd++) {
          if (wrap[bnd]) { o[bin] *= at[0]; o[bin + 1] *= at[1]; o[bin + 2] *= at[2]; o[bin + 3] *= at[1]; o[bin + 4] *= at[0]; }
          bin += spxSizes[bnd];
        }
      }
      bin = spx.srcStart;
      for (bnd = 0; bnd < spxSizes.length; bnd++) {
        var ns = spxNoise[c][bnd] * rms[bnd], ss = spxSignal[c][bnd];
        for (i = 0; i < spxSizes[bnd]; i++, bin++) o[bin] = o[bin] * ss - noise() * ns;
      }
      for (; bin < 256; bin++) o[bin] = 0;
    }
  }
  // IMDCT + KBD window + overlap-add: 256 new samples of channel c into out[blk*256 ...].
  function transform(c, blk, out) {
    var X = coef[c], n, g = dynrng * SCALE, dl = delay[c];
    if (!blksw[c]) {
      DCT256(X, 0, 1, u);
      for (n = 0; n < 128; n++) y[n] = u[n + 128];
      for (n = 128; n < 384; n++) y[n] = -u[383 - n];
      for (n = 384; n < 512; n++) y[n] = -u[n - 384];
    } else { // two short transforms: even and odd coefficients
      DCT128(X, 0, 2, u2);
      for (n = 0; n < 128; n++) y[n] = u2[n];
      for (n = 128; n < 256; n++) y[n] = -u2[255 - n];
      DCT128(X, 1, 2, u2);
      for (n = 256; n < 384; n++) y[n] = -u2[383 - n];
      for (n = 384; n < 512; n++) y[n] = -u2[n - 384];
    }
    var o = blk * 256;
    for (n = 0; n < 256; n++) { out[o + n] = y[n] * WIN[n] * g + dl[n]; dl[n] = y[256 + n] * WIN[256 + n] * g; }
  }
}

/* ------------------------------------------------------------ FLAC (verbatim: no compression, nothing to get wrong) */
var CRC8 = new Uint8Array(256), CRC16 = new Uint16Array(256);
for (var ci = 0; ci < 256; ci++) {
  var c8 = ci, c16 = ci << 8;
  for (var cb = 0; cb < 8; cb++) { c8 = c8 & 0x80 ? (c8 << 1) ^ 0x07 : c8 << 1; c16 = c16 & 0x8000 ? (c16 << 1) ^ 0x8005 : c16 << 1; }
  CRC8[ci] = c8 & 0xFF; CRC16[ci] = c16 & 0xFFFF;
}
var RATE_CODE = { 88200: 1, 176400: 2, 192000: 3, 8000: 4, 16000: 5, 22050: 6, 24000: 7, 32000: 8, 44100: 9, 48000: 10, 96000: 11 };
// One FLAC frame of 16-bit samples: chans = Float32Array per channel (FLAC order), all the same length.
function flacFrame(chans, rate, frameNo) {
  var n = chans[0].length, nch = chans.length, out = new Uint8Array(16 + nch * (1 + n * 2) + 2), p = 0;
  out[p++] = 0xFF; out[p++] = 0xF8;
  out[p++] = (7 << 4) | (RATE_CODE[rate] || 0);
  out[p++] = ((nch - 1) << 4) | (4 << 1);
  // frame number, UTF-8 style
  var v = frameNo % 0x7FFFFFFF;
  if (v < 0x80) out[p++] = v;
  else {
    var bytes = v < 0x800 ? 2 : v < 0x10000 ? 3 : v < 0x200000 ? 4 : v < 0x4000000 ? 5 : 6;
    out[p++] = ((0xFF00 >> bytes) & 0xFF) | (v >>> (6 * (bytes - 1)));
    for (var k = bytes - 2; k >= 0; k--) out[p++] = 0x80 | ((v >>> (6 * k)) & 0x3F);
  }
  out[p++] = (n - 1) >> 8; out[p++] = (n - 1) & 0xFF;
  var crc = 0; for (k = 0; k < p; k++) crc = CRC8[crc ^ out[k]];
  out[p++] = crc;
  for (var c = 0; c < nch; c++) {
    out[p++] = 0x02; // verbatim subframe, no wasted bits
    var s = chans[c];
    for (var i = 0; i < n; i++) { var x = Math.round(s[i] * 32767); x = x > 32767 ? 32767 : x < -32768 ? -32768 : x; out[p++] = (x >> 8) & 0xFF; out[p++] = x & 0xFF; }
  }
  var c2 = 0; for (k = 0; k < p; k++) c2 = ((c2 << 8) & 0xFFFF) ^ CRC16[(c2 >> 8) ^ out[k]];
  out[p++] = c2 >> 8; out[p++] = c2 & 0xFF;
  return out.subarray(0, p);
}
// The STREAMINFO block for MP4's dfLa box.
function flacConfig(nch, rate, block) {
  var s = new Uint8Array(4 + 34);
  s[0] = 0x80; s[3] = 34; // last metadata block, STREAMINFO, 34 bytes
  s[4] = block >> 8; s[5] = block & 0xFF; s[6] = block >> 8; s[7] = block & 0xFF;
  s[14] = (rate >> 12) & 0xFF; s[15] = (rate >> 4) & 0xFF; s[16] = ((rate & 0xF) << 4) | ((nch - 1) << 1) | 0; s[17] = (15 << 4);
  return s;
}

// Bytes in the syncframe at p (0 if none there).
function frameSize(b, p) {
  if (b[p] !== 0x0B || b[p + 1] !== 0x77) return 0;
  if (((b[p + 5] >> 3) & 31) > 10) return (((b[p + 2] & 7) << 8 | b[p + 3]) + 1) * 2;
  var fscod = b[p + 4] >> 6, code = b[p + 4] & 63, br = BITRATES[code >> 1];
  if (fscod === 3 || !br) return 0;
  return 2 * (fscod === 0 ? br * 2 : fscod === 2 ? br * 3 : Math.floor(br * 1000 * 1536 / (16 * 44100)) + (code & 1));
}

window.A52 = { Decoder: Decoder, frameSize: frameSize, flacFrame: flacFrame, flacConfig: flacConfig };
})();
