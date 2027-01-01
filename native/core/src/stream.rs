//! Streams handed to cast receivers and the TV page. Port of v9's server/index.js
//! (dlnaProfile, proxyLiveStream, proxyVodStream) — the Samsung/DLNA and short-session
//! provider fixes are hard-won: keep the flags and behaviour identical.
//!
//! Both proxies are pull-based `Read`s: the HTTP server reads them into the TV's socket,
//! so a slow TV naturally slows the upstream (backpressure) and a dropped TV ends it.

use std::collections::VecDeque;
use std::io::{self, Read};
use std::sync::Mutex;
use std::time::{Duration, Instant};

// ---------------------------------------------------------------- throughput meter & probing

struct Sample {
    at: Instant,
    bytes: u64,
    micros: u64,
}

struct MeterState {
    samples: VecDeque<Sample>,
    last_bps: u64,
    last_at: Option<Instant>,
}

static METER: Mutex<MeterState> = Mutex::new(MeterState {
    samples: VecDeque::new(),
    last_bps: 0,
    last_at: None,
});

const WINDOW: Duration = Duration::from_secs(5);
const STALE_AFTER: Duration = Duration::from_secs(25);

/// Records an active upstream network read burst (ignores tiny reads and zero-time cache hits).
pub fn record_transfer(bytes: u64, elapsed: Duration) {
    let micros = elapsed.as_micros() as u64;
    if bytes < 32 * 1024 || micros < 2_000 {
        return;
    }
    let now = Instant::now();
    if let Ok(mut m) = METER.lock() {
        while m.samples.front().is_some_and(|s| now.saturating_duration_since(s.at) > WINDOW) {
            m.samples.pop_front();
        }
        m.samples.push_back(Sample { at: now, bytes, micros });
        let total_bytes: u64 = m.samples.iter().map(|s| s.bytes).sum();
        let total_micros: u64 = m.samples.iter().map(|s| s.micros).sum();
        if total_micros > 0 {
            m.last_bps = total_bytes.saturating_mul(8_000_000) / total_micros;
            m.last_at = Some(now);
        }
    }
}

/// Rolling upstream download throughput in bits/sec (0 = nothing measured recently).
pub fn current_throughput_bps() -> u64 {
    let now = Instant::now();
    let Ok(mut m) = METER.lock() else { return 0 };
    while m.samples.front().is_some_and(|s| now.saturating_duration_since(s.at) > WINDOW) {
        m.samples.pop_front();
    }
    let total_bytes: u64 = m.samples.iter().map(|s| s.bytes).sum();
    let total_micros: u64 = m.samples.iter().map(|s| s.micros).sum();
    if total_micros >= 20_000 && total_bytes >= 32 * 1024 {
        let bps = total_bytes.saturating_mul(8_000_000) / total_micros;
        m.last_bps = bps;
        m.last_at = Some(now);
        return bps;
    }
    // Between VLC buffer refills there are brief idle gaps; keep the last reading until it goes stale.
    if m.last_at.is_some_and(|t| now.saturating_duration_since(t) <= STALE_AFTER) {
        m.last_bps
    } else {
        0
    }
}

/// Wraps an upstream reader (such as an HLS segment) so active download bursts feed [METER].
pub struct MeasuredRead<R: Read> {
    inner: R,
    burst_start: Option<Instant>,
    last_end: Option<Instant>,
    burst_bytes: u64,
}

impl<R: Read> MeasuredRead<R> {
    pub fn new(inner: R) -> Self {
        Self { inner, burst_start: None, last_end: None, burst_bytes: 0 }
    }

    fn flush(&mut self) {
        if let (Some(start), Some(end)) = (self.burst_start.take(), self.last_end.take()) {
            record_transfer(self.burst_bytes, end.saturating_duration_since(start));
        }
        self.burst_bytes = 0;
    }
}

impl<R: Read> Read for MeasuredRead<R> {
    fn read(&mut self, dst: &mut [u8]) -> io::Result<usize> {
        let now = Instant::now();
        if self.last_end.is_some_and(|t| now.saturating_duration_since(t) > Duration::from_millis(80)) {
            self.flush();
        }
        if self.burst_start.is_none() {
            self.burst_start = Some(now);
        }
        let n = self.inner.read(dst)?;
        let end = Instant::now();
        if n == 0 {
            self.flush();
            return Ok(0);
        }
        self.burst_bytes += n as u64;
        self.last_end = Some(end);
        if let Some(start) = self.burst_start {
            let elapsed = end.saturating_duration_since(start);
            if elapsed >= Duration::from_millis(250) && self.burst_bytes >= 64 * 1024 {
                record_transfer(self.burst_bytes, elapsed);
                self.burst_start = Some(end);
                self.burst_bytes = 0;
            }
        }
        Ok(n)
    }
}

impl<R: Read> Drop for MeasuredRead<R> {
    fn drop(&mut self) {
        self.flush();
    }
}

/// Result of probing a candidate stream URL from the details page or before an ABR upgrade.
#[derive(uniffi::Record, Clone, Debug)]
pub struct SourceProbe {
    pub ok: bool,
    pub bps: u64,
    pub total_bytes: u64,
    pub is_hls: bool,
    pub max_height: u32,
    pub declared_bps: u64,
}

/// Fast bounded probe: checks reachability, rejects HTML error pages, extracts file size / HLS variant info,
/// and measures real host throughput over `probe_bytes`.
pub fn probe_source_url(url: &str, headers: &[(String, String)], probe_bytes: u32, timeout_ms: u32) -> SourceProbe {
    let fail = SourceProbe { ok: false, bps: 0, total_bytes: 0, is_hls: false, max_height: 0, declared_bps: 0 };
    let tmo = Duration::from_millis(timeout_ms.clamp(1_000, 20_000) as u64);
    let agent = ureq::AgentBuilder::new()
        .timeout_connect(tmo)
        .timeout_read(tmo)
        .user_agent("VLC/3.0.20")
        .build();
    let max_b = probe_bytes.clamp(32 * 1024, 4 * 1024 * 1024) as usize;
    let looks_hls = url.split('?').next().unwrap_or("").to_ascii_lowercase().ends_with(".m3u8");

    if looks_hls {
        return probe_hls(&agent, url, headers, max_b).unwrap_or(fail);
    }

    let start = Instant::now();
    // Asked for like a player does: a host over its download limit still hands out a small piece.
    let Ok(resp) = get_with(&agent, url, Some("bytes=0-".into()), headers) else { return fail };
    let ct = resp.header("content-type").unwrap_or("").to_ascii_lowercase();
    if ct.starts_with("text/html") {
        return fail;
    }
    let total_bytes = resp.header("content-range")
        .and_then(|cr| cr.rsplit('/').next())
        .and_then(|t| t.trim().parse::<u64>().ok())
        .or_else(|| if resp.status() == 200 { resp.header("content-length").and_then(|l| l.parse().ok()) } else { None })
        .unwrap_or(0);

    let mut reader = resp.into_reader().take(max_b as u64);
    let mut buf = Vec::with_capacity(max_b.min(256 * 1024));
    let mut chunk = [0u8; 32 * 1024];
    let t_body = Instant::now();
    while buf.len() < max_b {
        match reader.read(&mut chunk) {
            Ok(0) => break,
            Ok(n) => buf.extend_from_slice(&chunk[..n]),
            Err(_) => break,
        }
    }
    if buf.is_empty() {
        return fail;
    }
    // Extensionless HLS playlist returned by a CDN.
    if ct.contains("mpegurl") || buf.starts_with(b"#EXTM3U") {
        let text = String::from_utf8_lossy(&buf);
        let (max_height, declared_bps) = parse_hls_master(&text);
        return SourceProbe { ok: true, bps: current_throughput_bps(), total_bytes: 0, is_hls: true, max_height, declared_bps };
    }
    // Disguised HTML error page without text/html header.
    let head_trim = buf.iter().copied().skip_while(|b| b.is_ascii_whitespace()).take(16).collect::<Vec<u8>>();
    if head_trim.starts_with(b"<!DOCTYPE") || head_trim.starts_with(b"<html") || head_trim.starts_with(b"<HTML") {
        return fail;
    }
    // Include half of connect/TTFB amortised + body transfer time so small probes don't over-report LAN cache bursts,
    // while body time dominates on 256 KB - 2 MB reads.
    let elapsed = t_body.elapsed().max(start.elapsed() / 2).max(Duration::from_millis(1));
    let bps = (buf.len() as u64).saturating_mul(8_000_000) / (elapsed.as_micros() as u64).max(1);
    if buf.len() >= 64 * 1024 {
        record_transfer(buf.len() as u64, elapsed);
    }
    SourceProbe { ok: true, bps, total_bytes, is_hls: false, max_height: 0, declared_bps: 0 }
}

fn parse_hls_master(text: &str) -> (u32, u64) {
    let mut max_h = 0u32;
    let mut max_bw = 0u64;
    for line in text.lines() {
        let l = line.trim();
        if !l.starts_with("#EXT-X-STREAM-INF:") { continue; }
        for attr in l["#EXT-X-STREAM-INF:".len()..].split(',') {
            let attr = attr.trim();
            if let Some(res) = attr.strip_prefix("RESOLUTION=").or_else(|| attr.strip_prefix("resolution=")) {
                if let Some((_, h)) = res.split_once('x').or_else(|| res.split_once('X')) {
                    if let Ok(hv) = h.chars().take_while(|c| c.is_ascii_digit()).collect::<String>().parse::<u32>() {
                        max_h = max_h.max(hv);
                    }
                }
            } else if let Some(bw) = attr.strip_prefix("AVERAGE-BANDWIDTH=").or_else(|| attr.strip_prefix("BANDWIDTH=")) {
                if let Ok(bv) = bw.chars().take_while(|c| c.is_ascii_digit()).collect::<String>().parse::<u64>() {
                    max_bw = max_bw.max(bv);
                }
            }
        }
    }
    (max_h, max_bw)
}

fn resolve_hls_ref(base: &str, r: &str) -> String {
    let r = r.trim();
    if r.starts_with("http://") || r.starts_with("https://") {
        return r.to_string();
    }
    let origin = base.splitn(4, '/').take(3).collect::<Vec<_>>().join("/");
    if r.starts_with('/') {
        return format!("{origin}{r}");
    }
    let clean = base.split('?').next().unwrap_or(base);
    let dir = &clean[..clean.rfind('/').map(|i| i + 1).unwrap_or(clean.len())];
    format!("{dir}{r}")
}

fn probe_hls(agent: &ureq::Agent, url: &str, headers: &[(String, String)], max_b: usize) -> Option<SourceProbe> {
    let mut cur = url.to_string();
    let mut max_height = 0u32;
    let mut declared_bps = 0u64;
    for _ in 0..3 {
        let resp = get_with(agent, &cur, None, headers).ok()?;
        let final_url = resp.get_url().to_string();
        let text = resp.into_string().ok()?;
        if !text.contains("#EXTM3U") { return None; }
        let (h, bw) = parse_hls_master(&text);
        max_height = max_height.max(h);
        declared_bps = declared_bps.max(bw);
        // Pick the highest-bandwidth variant if this is a master playlist, else the first media segment.
        let next_line = if text.contains("#EXT-X-STREAM-INF:") {
            let lines: Vec<&str> = text.lines().map(str::trim).collect();
            lines.windows(2).filter_map(|w| {
                if !w[0].starts_with("#EXT-X-STREAM-INF:") || w[1].is_empty() || w[1].starts_with('#') { return None; }
                let (_, vbw) = parse_hls_master(w[0]);
                Some((vbw, w[1]))
            }).max_by_key(|(vbw, _)| *vbw).map(|(_, u)| u)
        } else {
            text.lines().map(str::trim).find(|l| !l.is_empty() && !l.starts_with('#'))
        }?;
        let resolved = resolve_hls_ref(&final_url, next_line);
        if text.contains("#EXT-X-STREAM-INF:") || resolved.split('?').next().unwrap_or("").to_ascii_lowercase().ends_with(".m3u8") {
            cur = resolved;
            continue;
        }
        // Measure throughput on the first media segment.
        let start = Instant::now();
        let seg = get_with(agent, &resolved, Some(format!("bytes=0-{}", max_b - 1)), headers).ok()?;
        let mut reader = seg.into_reader().take(max_b as u64);
        let mut got = 0usize;
        let mut chunk = [0u8; 32 * 1024];
        let t_body = Instant::now();
        while got < max_b {
            match reader.read(&mut chunk) {
                Ok(0) => break,
                Ok(n) => got += n,
                Err(_) => break,
            }
        }
        if got == 0 { return None; }
        let elapsed = t_body.elapsed().max(start.elapsed() / 2).max(Duration::from_millis(1));
        let bps = (got as u64).saturating_mul(8_000_000) / (elapsed.as_micros() as u64).max(1);
        if got >= 64 * 1024 {
            record_transfer(got as u64, elapsed);
        }
        return Some(SourceProbe { ok: true, bps, total_bytes: 0, is_hls: true, max_height, declared_bps });
    }
    Some(SourceProbe { ok: true, bps: 0, total_bytes: 0, is_hls: true, max_height, declared_bps })
}

/// Samsung advertises exactly these FLAGS; echoing them back is what made it accept streams.
const FLAGS: &str = "ED100000000000000000000000000000";

/// (mime, contentFeatures.dlna.org) — must match the DIDL protocolInfo sent to the renderer.
pub fn dlna_profile(live: bool, ext: &str) -> (&'static str, String) {
    if live && ext == "m3u8" {
        return ("application/x-mpegurl", format!("DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS={FLAGS}"));
    }
    if live {
        // IPTV live is 188-byte MPEG-TS -> MPEG_TS_NA_ISO, no seek.
        return ("video/mpeg", format!("DLNA.ORG_PN=MPEG_TS_NA_ISO;DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS={FLAGS}"));
    }
    // VOD: never claim a DLNA.ORG_PN (a wrong one = "file not supported"); byte-seek.
    let mime = match ext {
        "mkv" => "video/x-matroska",
        "avi" => "video/avi",
        "mov" => "video/quicktime",
        "ts" => "video/mpeg",
        _ => "video/mp4",
    };
    (mime, format!("DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS={FLAGS}"))
}

pub(crate) fn agent() -> ureq::Agent {
    // timeout_read doubles as v9's idle watchdog: a silently black-holed socket errors
    // after 15 s instead of freezing the picture forever.
    ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(10))
        .timeout_read(Duration::from_secs(15))
        .user_agent("VLC/3.0.20")
        .build()
}

/// Ok(response) for 200/206, Err(status) otherwise (0 = network error).
fn get(agent: &ureq::Agent, url: &str, range: Option<String>) -> Result<ureq::Response, u16> {
    get_with(agent, url, range, &[])
}

/// `headers`: what a scraped source needs (Referer, Origin, Cookie, a token...); they win over the defaults.
pub(crate) fn get_with(agent: &ureq::Agent, url: &str, range: Option<String>, headers: &[(String, String)]) -> Result<ureq::Response, u16> {
    let mut r = agent.get(url);
    for (k, v) in headers { r = r.set(k, v); }
    if let Some(range) = range { r = r.set("Range", &range); }
    match r.call() {
        Ok(resp) if resp.status() == 200 || resp.status() == 206 => Ok(resp),
        Ok(resp) => Err(resp.status()),
        Err(ureq::Error::Status(code, _)) => Err(code),
        Err(_) => Err(0),
    }
}

/// VOD size for the DLNA HEAD probe: 1-byte ranged GET (providers often ignore HEAD).
pub fn upstream_length(url: &str) -> Option<u64> {
    let resp = get(&agent(), url, Some("bytes=0-0".into())).ok()?;
    if let Some(total) = resp.header("content-range").and_then(|cr| cr.rsplit('/').next()).and_then(|t| t.trim().parse().ok()) {
        return Some(total);
    }
    if resp.status() == 200 { resp.header("content-length")?.parse().ok() } else { None }
}

// ---------------------------------------------------------------- disguised HLS segments

/// Some anime CDNs hide each HLS segment behind an image (a PNG/JPEG/GIF header with the MPEG-TS after it),
/// which VLC can't read. When a segment starts with an image signature, everything before the first run of
/// TS packets (0x47 every 188 bytes) is dropped; anything else passes through untouched.
pub struct TsAlign<R: Read> {
    inner: R,
    head: Vec<u8>,
    pos: usize,
    ready: bool,
}

const MAX_PREFIX: usize = 4 << 20;

fn ts_sync(b: &[u8], from: usize) -> Option<usize> {
    (from..b.len().saturating_sub(376)).find(|&i| b[i] == 0x47 && b[i + 188] == 0x47 && b[i + 376] == 0x47)
}

fn image_signature(b: &[u8]) -> bool {
    b.starts_with(&[0x89, b'P', b'N', b'G']) || b.starts_with(&[0xFF, 0xD8]) || b.starts_with(b"GIF8") || b.starts_with(b"BM")
}

impl<R: Read> TsAlign<R> {
    pub fn new(inner: R) -> Self { Self { inner, head: Vec::new(), pos: 0, ready: false } }

    fn fill(&mut self, at_least: usize) -> io::Result<bool> {
        let mut chunk = [0u8; 65536];
        while self.head.len() < at_least {
            let n = self.inner.read(&mut chunk)?;
            if n == 0 { return Ok(false); }
            self.head.extend_from_slice(&chunk[..n]);
        }
        Ok(true)
    }

    fn align(&mut self) -> io::Result<()> {
        self.ready = true;
        self.fill(377)?;
        if !image_signature(&self.head) { return Ok(()); }
        let mut from = 0;
        loop {
            if let Some(i) = ts_sync(&self.head, from) { self.pos = i; return Ok(()); }
            from = self.head.len().saturating_sub(376);
            if self.head.len() >= MAX_PREFIX || !self.fill(self.head.len() + 65536)? { return Ok(()); } // not TS after all: as is
        }
    }
}

impl<R: Read> Read for TsAlign<R> {
    fn read(&mut self, dst: &mut [u8]) -> io::Result<usize> {
        if !self.ready { self.align()?; }
        if self.pos < self.head.len() {
            let n = dst.len().min(self.head.len() - self.pos);
            dst[..n].copy_from_slice(&self.head[self.pos..self.pos + n]);
            self.pos += n;
            return Ok(n);
        }
        self.inner.read(dst)
    }
}

// ---------------------------------------------------------------- live (PTS splice)

/// 33-bit PTS if this 188-byte packet starts a video PES carrying a PTS.
fn ts_video_pts(p: &[u8]) -> Option<u64> {
    if p.len() < 188 || p[0] != 0x47 || p[1] & 0x40 == 0 { return None; }
    let afc = (p[3] >> 4) & 0x3;
    let off = match afc { 2 => return None, 3 => 5 + p[4] as usize, _ => 4 };
    if off + 14 > 188 || p[off..off + 3] != [0, 0, 1] { return None; }
    if !(0xE0..=0xEF).contains(&p[off + 3]) || (p[off + 7] >> 6) & 0x2 == 0 { return None; }
    let q = off + 9;
    Some((((p[q] >> 1) & 0x07) as u64) << 30
        | ((((p[q + 1] as u64) << 7) | (p[q + 2] as u64 >> 1)) & 0x7FFF) << 15
        | ((((p[q + 3] as u64) << 7) | (p[q + 4] as u64 >> 1)) & 0x7FFF))
}

/// a >= b in wrapped 33-bit PTS space.
fn pts_at_or_after(a: u64, b: u64) -> bool {
    (a.wrapping_sub(b).wrapping_add(1 << 33)) % (1 << 33) < (1 << 32)
}

const MAX_SKIP: usize = 48 * 1024 * 1024; // never drop backlog forever (~2 min at 3 Mbps)

/// One unbroken MPEG-TS stream for the TV while the provider cuts sessions (~25 s on some
/// panels): reconnects and drops the reconnect backlog up to the last video PTS already
/// sent, so the TV gets byte-continuous video with no replay and no drift.
pub struct LiveReader {
    agent: ureq::Agent,
    url: String,
    up: Option<Box<dyn Read + Send>>,
    carry: Vec<u8>,
    out: Vec<u8>,
    pos: usize,
    last_pts: Option<u64>,
    skipping: bool,
    skipped: usize,
    fast: u32,
    last_connect: Instant,
}

impl LiveReader {
    /// Err(status) when the very first connect fails: the TV is told the truth fast.
    pub fn open(url: String) -> Result<Self, u16> {
        let agent = agent();
        let resp = get(&agent, &url, None)?;
        Ok(Self {
            agent, url, up: Some(Box::new(resp.into_reader())), carry: vec![], out: vec![], pos: 0,
            last_pts: None, skipping: false, skipped: 0, fast: 0, last_connect: Instant::now(),
        })
    }

    fn reconnect(&mut self) -> bool {
        for attempt in 0..20 {
            if self.last_connect.elapsed() < Duration::from_secs(1) { self.fast += 1 } else { self.fast = 0 }
            self.last_connect = Instant::now();
            if self.fast > 6 { return false; } // source dies immediately: give up cleanly
            match get(&self.agent, &self.url, None) {
                Ok(resp) => {
                    self.up = Some(Box::new(resp.into_reader()));
                    self.skipping = self.last_pts.is_some();
                    self.skipped = 0;
                    self.carry.clear();
                    return true;
                }
                Err(_) => std::thread::sleep(Duration::from_millis(if attempt == 0 { 500 } else { 800 })),
            }
        }
        false
    }

    fn process(&mut self, chunk: &[u8]) {
        let mut buf = std::mem::take(&mut self.carry);
        buf.extend_from_slice(chunk);
        let Some(start) = buf.iter().position(|&b| b == 0x47) else { return };
        let whole = (buf.len() - start) / 188 * 188;
        self.carry = buf[start + whole..].to_vec();
        let body = &buf[start..start + whole];
        let mut from = 0;
        if self.skipping {
            let found = body.chunks(188).position(|p| {
                ts_video_pts(p).is_some_and(|pts| self.last_pts.is_none_or(|last| pts_at_or_after(pts, last)))
            });
            match found {
                Some(i) => from = i * 188,
                None => {
                    self.skipped += body.len();
                    if self.skipped <= MAX_SKIP { return; } // still in the backlog
                }
            }
            self.skipping = false;
        }
        for p in body[from..].chunks(188) {
            if let Some(pts) = ts_video_pts(p) { self.last_pts = Some(pts); }
        }
        self.out.extend_from_slice(&body[from..]);
    }
}

impl Read for LiveReader {
    fn read(&mut self, dst: &mut [u8]) -> io::Result<usize> {
        let mut chunk = vec![0u8; 64 * 1024];
        loop {
            if self.pos < self.out.len() {
                let n = dst.len().min(self.out.len() - self.pos);
                dst[..n].copy_from_slice(&self.out[self.pos..self.pos + n]);
                self.pos += n;
                if self.pos == self.out.len() { self.out.clear(); self.pos = 0; }
                return Ok(n);
            }
            let got = match self.up.as_mut() { Some(up) => up.read(&mut chunk).unwrap_or(0), None => 0 };
            if got == 0 {
                // Provider closed (or errored) the source: reconnect to the original URL.
                if !self.reconnect() { return Ok(0); }
                continue;
            }
            self.process(&chunk[..got]);
        }
    }
}

// ---------------------------------------------------------------- VOD (byte resume)

/// The first upstream answer, mirrored to the TV.
pub struct VodHead {
    pub status: u16,
    pub content_range: Option<String>,
    pub content_length: Option<u64>,
    pub content_type: Option<String>,
}

/// Movie/episode file that survives provider session cuts: on a drop it reconnects with
/// `Range: bytes=<next byte>-` and keeps filling the same TV response.
pub struct VodReader {
    agent: ureq::Agent,
    url: String,
    up: Option<Box<dyn Read + Send>>,
    base: u64,
    sent: u64,
    total: Option<u64>,
    skip: u64,
    fails: u32,
    session: u64,
    headers: Vec<(String, String)>,
}

impl VodReader {
    /// `range`: the TV's Range header. Only open-ended "bytes=N-" gets resume accounting.
    pub fn open(url: String, range: Option<&str>) -> Result<(Self, VodHead), u16> {
        Self::open_with(url, range, vec![])
    }

    /// Same, sending `headers` on every (re)connect.
    pub fn open_with(url: String, range: Option<&str>, headers: Vec<(String, String)>) -> Result<(Self, VodHead), u16> {
        let agent = agent();
        let base = range.and_then(|r| r.strip_prefix("bytes=")).and_then(|r| r.strip_suffix('-')).and_then(|n| n.parse().ok());
        // Bounded/suffix ranges: one-shot passthrough (no resume).
        let resp = get_with(&agent, &url, range.map(str::to_string), &headers)?;
        let content_range = resp.header("content-range").map(str::to_string);
        let content_length = resp.header("content-length").and_then(|l| l.parse().ok());
        let total = content_range.as_deref().and_then(|cr| cr.rsplit('/').next()).and_then(|t| t.trim().parse().ok())
            .or(if resp.status() == 200 { content_length } else { None });
        let head = VodHead { status: resp.status(), content_range, content_length, content_type: resp.header("content-type").map(str::to_string) };
        let resumable = range.is_none() || base.is_some();
        Ok((Self {
            agent, url, up: Some(Box::new(resp.into_reader())), base: base.unwrap_or(0), sent: 0,
            total: if resumable { total } else { None }, skip: 0, fails: 0, session: 0, headers,
        }, head))
    }

    fn remaining(&self) -> Option<i64> { self.total.map(|t| t as i64 - (self.base + self.sent) as i64) }

    /// Reconnect at the next byte. Err = we owe the TV bytes we can't deliver (cut the socket).
    fn resume(&mut self) -> io::Result<bool> {
        loop {
            if self.session == 0 {
                self.fails += 1;
                if self.fails > 12 { return Err(io::Error::other("source gone")); }
                std::thread::sleep(Duration::from_millis((500u64 << (self.fails - 1).min(4)).min(8000)));
            }
            self.session = 0;
            let at = self.base + self.sent;
            match get_with(&self.agent, &self.url, Some(format!("bytes={at}-")), &self.headers) {
                Ok(resp) => {
                    let start = if resp.status() == 206 {
                        resp.header("content-range").and_then(|cr| cr.strip_prefix("bytes "))
                            .and_then(|s| s.split('-').next()).and_then(|s| s.parse().ok()).unwrap_or(0)
                    } else { 0 };
                    if start > at { return Err(io::Error::other("server skipped ahead")); }
                    self.skip = at - start; // a server ignoring Range restarts at 0: drop the overlap
                    self.up = Some(Box::new(resp.into_reader()));
                    return Ok(true);
                }
                Err(416) => return Ok(false), // resumed exactly at EOF: all delivered
                Err(_) => continue,
            }
        }
    }
}

impl Read for VodReader {
    fn read(&mut self, dst: &mut [u8]) -> io::Result<usize> {
        loop {
            let got = match self.up.as_mut() { Some(up) => up.read(dst), None => Ok(0) };
            match got {
                Ok(0) | Err(_) => {
                    let clean = matches!(got, Ok(0));
                    match self.remaining() {
                        Some(r) if r <= 0 => return Ok(0), // true end of file
                        None if clean => return Ok(0),     // size unknown: trust a clean end
                        _ => {}
                    }
                    if !self.resume()? { return Ok(0); }
                }
                Ok(mut n) => {
                    if self.skip > 0 {
                        let drop = (self.skip as usize).min(n);
                        self.skip -= drop as u64;
                        dst.copy_within(drop..n, 0);
                        n -= drop;
                        if n == 0 { continue; }
                    }
                    self.fails = 0;
                    self.session += n as u64;
                    self.sent += n as u64;
                    return Ok(n);
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;
    use std::net::TcpListener;

    /// Video PES start packet carrying `pts`.
    fn pes(pts: u64) -> Vec<u8> {
        let mut p = vec![0xFFu8; 188];
        p[..4].copy_from_slice(&[0x47, 0x41, 0x00, 0x10]);
        p[4..13].copy_from_slice(&[0, 0, 1, 0xE0, 0, 0, 0x80, 0x80, 5]);
        p[13] = 0x21 | (((pts >> 30) & 0x07) as u8) << 1;
        p[14] = (pts >> 22) as u8;
        p[15] = 0x01 | ((pts >> 14) as u8 & 0xFE);
        p[16] = (pts >> 7) as u8;
        p[17] = 0x01 | ((pts << 1) as u8 & 0xFE);
        p
    }

    #[test]
    fn pts_roundtrip_and_wrap() {
        assert_eq!(ts_video_pts(&pes(123_456_789)), Some(123_456_789));
        assert!(pts_at_or_after(5, (1 << 33) - 5)); // wrapped
        assert!(!pts_at_or_after(10, 20));
    }

    /// Provider sends PTS 1,2,3 then cuts; the next session replays 2,3 (backlog) then 4.
    /// The backlog is dropped; the splice resumes AT the last PTS (v9's >=), because a cut
    /// usually truncates that frame mid-PES and the fresh copy replaces it.
    #[test]
    fn live_splices_reconnect_backlog() {
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}/live.ts", l.local_addr().unwrap());
        std::thread::spawn(move || {
            for (i, s) in l.incoming().take(2).enumerate() {
                let mut s = s.unwrap();
                let mut req = [0u8; 1024];
                let _ = s.read(&mut req);
                let pts: &[u64] = if i == 0 { &[1, 2, 3] } else { &[2, 3, 4] };
                let body: Vec<u8> = pts.iter().flat_map(|&p| pes(p * 3000)).collect();
                write!(s, "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", body.len()).unwrap();
                s.write_all(&body).unwrap();
            }
        });
        let mut r = LiveReader::open(url).unwrap();
        let mut seen = vec![];
        let mut buf = [0u8; 188];
        while seen.len() < 5 {
            let mut got = 0;
            while got < 188 { let n = r.read(&mut buf[got..]).unwrap(); assert!(n > 0); got += n; }
            seen.push(ts_video_pts(&buf).unwrap() / 3000);
        }
        assert_eq!(seen, [1, 2, 3, 3, 4]);
    }

    /// Provider cuts the file after 10 bytes; the reader resumes with a Range at byte 10.
    #[test]
    fn disguised_segments_lose_their_image_header() {
        let mut ts = Vec::new();
        for i in 0..5u8 { let mut p = vec![0u8; 188]; p[0] = 0x47; p[1] = i; ts.extend(p); }
        let mut png = vec![0x89, b'P', b'N', b'G', 13, 10, 26, 10];
        png.extend(vec![0x47u8; 3]); // a stray sync byte inside the image must not fool it
        png.extend(vec![7u8; 5000]);
        let mut out = Vec::new();
        TsAlign::new(io::Cursor::new([png, ts.clone()].concat())).read_to_end(&mut out).unwrap();
        assert_eq!(out, ts);
        // Plain TS (and anything that isn't an image) passes through as is.
        let mut same = Vec::new();
        TsAlign::new(io::Cursor::new(ts.clone())).read_to_end(&mut same).unwrap();
        assert_eq!(same, ts);
        let mut short = Vec::new();
        TsAlign::new(io::Cursor::new(b"0123456789abcdef".to_vec())).read_to_end(&mut short).unwrap();
        assert_eq!(short, b"0123456789abcdef");
    }

    #[test]
    fn vod_resumes_at_byte_offset() {
        let file: Vec<u8> = (0..30u8).collect();
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}/m.mp4", l.local_addr().unwrap());
        let f = file.clone();
        std::thread::spawn(move || {
            for s in l.incoming().take(2) {
                let mut s = s.unwrap();
                let mut req = [0u8; 1024];
                let n = s.read(&mut req).unwrap();
                let req = String::from_utf8_lossy(&req[..n]).to_lowercase();
                let at: usize = req.split("range: bytes=").nth(1).and_then(|r| r.split('-').next()).and_then(|x| x.parse().ok()).unwrap_or(0);
                // Advertise the full length but cut 20 bytes early on the first session.
                let end = if at == 0 { 10 } else { f.len() };
                write!(s, "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes {at}-{}/{}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    f.len() - 1, f.len(), f.len() - at).unwrap();
                let _ = s.write_all(&f[at..end]);
            }
        });
        let (mut r, head) = VodReader::open(url, Some("bytes=0-")).unwrap();
        assert_eq!(head.status, 206);
        let mut out = vec![];
        let mut buf = [0u8; 7];
        loop { let n = r.read(&mut buf).unwrap_or(0); if n == 0 { break } out.extend_from_slice(&buf[..n]); }
        assert_eq!(out, file);
    }

    #[test]
    fn profiles_match_v9() {
        assert!(dlna_profile(true, "ts").1.starts_with("DLNA.ORG_PN=MPEG_TS_NA_ISO;DLNA.ORG_OP=00"));
        assert_eq!(dlna_profile(false, "mkv").0, "video/x-matroska");
        assert!(!dlna_profile(false, "mp4").1.contains("ORG_PN"));
    }
}
