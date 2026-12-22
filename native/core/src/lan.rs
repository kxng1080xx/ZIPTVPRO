//! The app's LAN web server (v9's "Smart TV Access" server, rebuilt in the core):
//!  - `/cast/...`  streams for DLNA / Chromecast receivers (and the TV page's player)
//!  - `/tv`        a light D-pad web app for TV browsers (Samsung Tizen, LG webOS, ...)
//!  - `/api/tv/*`  its JSON API, served from the catalog already in memory, so a weak TV
//!                 browser only ever downloads the rows it shows.
//! Recording from the TV runs here, on the PC.

use crate::recorder::Recorder;
use crate::stream::{dlna_profile, upstream_length, LiveReader, VodReader};
use crate::user::{UserStore, WatchProgress};
use crate::{ContentKind, Provider};
use serde_json::{json, Value};
use std::io::Read;
use std::net::{IpAddr, Shutdown, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::sync::{Arc, RwLock};
use tiny_http::{Header, Method, Request, Response, Server};

/// One of Auto's links for the TV page. `headers` = the "Name: value" lines the host checks.
#[derive(uniffi::Record)]
pub struct TvSource {
    pub url: String,
    pub headers: String,
    pub label: String,
    pub height: u32,
    pub hls: bool,
}

/// The app's Auto source search, lent to the LAN server so the TV page can fall back to it
/// when the provider's copy won't play in the TV browser.
#[uniffi::export(callback_interface)]
pub trait TvSourceFinder: Send + Sync {
    /// Best first, for what this TV browser plays. `caps` = what the page detected, comma-separated
    /// ("4k,hevc10,hdr10,hlg,dv,av1"). Blocking (the scrapers take ~10-30 s); runs on a request thread.
    fn find(&self, title: String, year: String, series: bool, season: u32, episode: u32, id: String, caps: String) -> Vec<TvSource>;
}

#[derive(uniffi::Object)]
pub struct LanServer {
    port: u16,
    finder: RwLock<Option<Arc<dyn TvSourceFinder>>>,
    provider: RwLock<Option<Arc<Provider>>>,
    user: RwLock<Option<Arc<UserStore>>>,
    recorder: RwLock<Option<Arc<Recorder>>>,
    tmdb: RwLock<Option<Arc<crate::tmdb::Tmdb>>>,
    name: RwLock<String>,
    /// Per-launch secret for visitors arriving through the internet tunnel (see `guard`).
    share: String,
    /// Unix seconds of the last request (TV page, its API, a cast receiver); 0 = none yet.
    last_hit: std::sync::atomic::AtomicU64,
}

#[uniffi::export]
impl LanServer {
    /// Listens on `port` (or the next free one up to +20) on all interfaces.
    #[uniffi::constructor]
    pub fn new(port: u16) -> Arc<Self> {
        // The public port is a tiny front that hangs up on TLS hellos: Chrome's "Always use
        // secure connections" tries https:// first and, against a plain HTTP server, waits
        // forever. A fast close makes it fall back (or show "Continue to site") at once.
        let server = Server::http("127.0.0.1:0").ok();
        let inner = server.as_ref().and_then(|s| s.server_addr().to_ip());
        let front = inner.and_then(|_| (port..port.saturating_add(20)).find_map(|p| TcpListener::bind(("0.0.0.0", p)).ok().map(|l| (l, p))));
        let port = front.as_ref().map_or(0, |f| f.1);
        let me = Arc::new(Self {
            port, finder: RwLock::new(None), provider: RwLock::new(None), user: RwLock::new(None), recorder: RwLock::new(None), tmdb: RwLock::new(None), name: RwLock::new(String::new()),
            share: share_token(),
            last_hit: std::sync::atomic::AtomicU64::new(0),
        });
        if let (Some(server), Some((front, _)), Some(inner)) = (server, front, inner) {
            std::thread::Builder::new().name("lan-front".into()).spawn(move || {
                for c in front.incoming().flatten() {
                    std::thread::spawn(move || splice(c, inner));
                }
            }).ok();
            let me2 = me.clone();
            std::thread::Builder::new().name("lan-server".into()).spawn(move || {
                for req in server.incoming_requests() {
                    let me = me2.clone();
                    std::thread::spawn(move || me.handle(req));
                }
            }).ok();
        }
        me
    }

    /// The active playlist: its catalog, the user's progress/favorites, its display name.
    pub fn set_provider(&self, provider: Option<Arc<Provider>>, user: Option<Arc<UserStore>>, name: String) {
        *self.provider.write().unwrap() = provider;
        *self.user.write().unwrap() = user;
        *self.name.write().unwrap() = name;
    }

    /// Recordings started from the TV page run on this recorder (the PC's).
    pub fn set_recorder(&self, recorder: Option<Arc<Recorder>>) {
        *self.recorder.write().unwrap() = recorder;
    }

    /// The app's Auto search, for the TV page's fallback sources (`/api/tv/sources`).
    pub fn set_source_finder(&self, finder: Box<dyn TvSourceFinder>) {
        *self.finder.write().unwrap() = Some(Arc::from(finder));
    }

    /// TMDB for the TV page's details (backdrop, plot, cast). Same cache as the app.
    pub fn set_tmdb(&self, tmdb: Option<Arc<crate::tmdb::Tmdb>>) {
        *self.tmdb.write().unwrap() = tmdb;
    }

    /// 0 = could not listen.
    pub fn port(&self) -> u16 {
        self.port
    }

    /// `http://<our LAN IP>:<port>` as seen from `peer` (a TV's IP), or from the LAN in general.
    pub fn base_url(&self, peer: Option<String>) -> String {
        format!("http://{}:{}", lan_ip_for(peer.as_deref()).unwrap_or(IpAddr::from([127, 0, 0, 1])), self.port)
    }

    /// The link to open away from home: the tunnel's public URL plus this launch's share token.
    pub fn share_link(&self, tunnel_url: String) -> String {
        format!("{}/tv?{SHARE_PARAM}={}", tunnel_url.trim_end_matches('/'), self.share)
    }

    /// The address to type into the TV's browser.
    pub fn tv_url(&self) -> Option<String> {
        (self.port != 0).then(|| format!("{}/tv", self.base_url(None)))
    }

    /// Seconds since a TV browser or cast receiver last asked for anything (u64::MAX = never).
    /// Android keeps its "ZIPTV is on your TV" foreground service up while this is recent.
    pub fn idle_secs(&self) -> u64 {
        match self.last_hit.load(std::sync::atomic::Ordering::Relaxed) {
            0 => u64::MAX,
            t => now_secs().saturating_sub(t),
        }
    }

    /// Rolling download throughput measured across proxied VOD and HLS segments (bits/sec, 0 = idle).
    pub fn throughput_bps(&self) -> u64 {
        crate::stream::current_throughput_bps()
    }

    /// Probes a candidate stream URL (`headers` = newline-separated `"Name: value"` lines) for reachability,
    /// total byte size, and sustained host throughput.
    pub fn probe_source(&self, url: String, headers: String, probe_bytes: u32, timeout_ms: u32) -> crate::stream::SourceProbe {
        let parsed: Vec<(String, String)> = headers
            .lines()
            .filter_map(|l| l.split_once(':'))
            .map(|(k, v)| (k.trim().to_string(), v.trim().to_string()))
            .filter(|(k, _)| !k.is_empty())
            .collect();
        crate::stream::probe_source_url(&url, &parsed, probe_bytes, timeout_ms)
    }
}

/// Our address on the route to `peer`: the OS routing table picks the adapter the TV can
/// reach (v9 needed adapter-name filters for VPN/Hyper-V; routing does it for us).
/// ponytail: with no peer, the default route's address (a full-tunnel VPN would win there).
pub fn lan_ip_for(peer: Option<&str>) -> Option<IpAddr> {
    let s = UdpSocket::bind("0.0.0.0:0").ok()?;
    s.connect((peer.unwrap_or("192.168.0.1"), 9)).or_else(|_| s.connect(("8.8.8.8", 9))).ok()?;
    let ip = s.local_addr().ok()?.ip();
    (!ip.is_unspecified()).then_some(ip)
}

/// Pipes one LAN connection to the loopback HTTP server, unless it opens with a TLS hello.
fn splice(mut c: TcpStream, inner: SocketAddr) {
    let mut b = [0u8; 1];
    let _ = c.set_read_timeout(Some(std::time::Duration::from_secs(30)));
    if c.peek(&mut b).ok() != Some(1) || b[0] == 0x16 { return; }
    let _ = c.set_read_timeout(None);
    let Ok(mut u) = TcpStream::connect(inner) else { return };
    let _ = (c.set_nodelay(true), u.set_nodelay(true));
    let (Ok(mut c2), Ok(mut u2)) = (c.try_clone(), u.try_clone()) else { return };
    std::thread::spawn(move || { let _ = std::io::copy(&mut c2, &mut u2); let _ = u2.shutdown(Shutdown::Write); });
    let _ = std::io::copy(&mut u, &mut c);
    let _ = c.shutdown(Shutdown::Both);
}

const SHARE_PARAM: &str = "stk";
const SHARE_COOKIE: &str = "ziptv_share";

/// 128 random bits as hex. RandomState is seeded from the OS RNG (no extra crate for one token).
fn share_token() -> String {
    use std::hash::{BuildHasher, Hasher};
    (0..2).map(|_| { let mut h = std::collections::hash_map::RandomState::new().build_hasher(); h.write_u8(0); format!("{:016x}", h.finish()) }).collect()
}

/// Constant-time string compare (the token is a secret).
fn same(a: &str, b: &str) -> bool {
    a.len() == b.len() && a.bytes().zip(b.bytes()).fold(0u8, |acc, (x, y)| acc | (x ^ y)) == 0
}

fn now_secs() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_secs())
}

fn header(k: &str, v: &str) -> Header {
    Header::from_bytes(k.as_bytes(), v.as_bytes()).unwrap()
}

fn pct_encode(s: &str) -> String {
    s.bytes().map(|b| if b.is_ascii_alphanumeric() || b"-_.~".contains(&b) { (b as char).to_string() } else { format!("%{b:02X}") }).collect()
}

fn pct_decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        match b[i] {
            b'%' if i + 2 < b.len() => {
                match u8::from_str_radix(std::str::from_utf8(&b[i + 1..i + 3]).unwrap_or(""), 16) {
                    Ok(v) => { out.push(v); i += 3; continue; }
                    Err(_) => out.push(b'%'),
                }
            }
            b'+' => out.push(b' '),
            c => out.push(c),
        }
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn query(url: &str) -> Vec<(String, String)> {
    url.split_once('?').map(|(_, q)| q.split('&').filter_map(|kv| {
        let (k, v) = kv.split_once('=').unwrap_or((kv, ""));
        Some((pct_decode(k), pct_decode(v)))
    }).collect()).unwrap_or_default()
}

/// Rewrite an HLS playlist so every URI goes through `/cast/seg` (absolute provider URL,
/// CORS headers added): Chromecast's receiver and TV browsers can't fetch the provider directly.
fn rewrite_m3u8(text: &str, base: &str) -> String {
    rewrite_m3u8_via(text, base, |u| format!("/cast/seg?u={}", pct_encode(u)))
}

/// Same, with `via` turning each absolute URI into the local path that serves it.
fn rewrite_m3u8_via(text: &str, base: &str, via_abs: impl Fn(&str) -> String) -> String {
    let origin = base.splitn(4, '/').take(3).collect::<Vec<_>>().join("/");
    let dir = &base[..base.rfind('/').map(|i| i + 1).unwrap_or(base.len())];
    let abs = |u: &str| -> String {
        if u.starts_with("http://") || u.starts_with("https://") { u.to_string() }
        else if u.starts_with('/') { format!("{origin}{u}") }
        else { format!("{dir}{u}") }
    };
    let via = |u: &str| via_abs(&abs(u));
    text.lines().map(|l| {
        let t = l.trim();
        if t.is_empty() { String::new() }
        else if !t.starts_with('#') { via(t) }
        else if let Some(i) = t.find("URI=\"") {
            let rest = &t[i + 5..];
            let end = rest.find('"').unwrap_or(rest.len());
            format!("{}URI=\"{}\"{}", &t[..i], via(&rest[..end]), rest.get(end + 1..).unwrap_or(""))
        } else { t.to_string() }
    }).collect::<Vec<_>>().join("\n")
}

const TV_HTML: &str = include_str!("tv/index.html");
const TV_JS: &str = include_str!("tv/app.js");
const TV_CSS: &str = include_str!("tv/app.css");
// Player engines ship with the app: no CDN round trip from the TV before the first frame.
const HLS_JS: &str = include_str!("tv/vendor/hls.light.min.js");
const MPEGTS_JS: &str = include_str!("tv/vendor/mpegts.js");
/// MKV for Safari (iPad): repackaged in the page, read through /src/play or /cast (tv/mkv.js, same as /play's).
const MKV_JS: &str = include_str!("tv/mkv.js");
const WEB_CSS: &str = include_str!("tv/web.css");
const PC_JS: &str = include_str!("tv/pc.js");
const A52_JS: &str = include_str!("tv/a52.js");

impl LanServer {
    fn handle(&self, req: Request) {
        let Some(req) = self.guard(req) else { return };
        self.last_hit.store(now_secs(), std::sync::atomic::Ordering::Relaxed);
        let url = req.url().to_string();
        let path = url.split('?').next().unwrap_or("").to_string();
        let parts: Vec<&str> = path.trim_start_matches('/').split('/').collect();
        match parts.as_slice() {
            ["cast", "seg"] => self.segment(req, &url),
            ["src", "play"] | ["src", "play", _] => self.source(req, &url), // /src/play/sub.vtt: a name for the player
            ["src", "live"] => self.source_live(req, &url),
            ["cast", kind, file] => self.cast(req, kind, file),
            [""] | ["tv"] | ["tv", ""] => text(req, TV_HTML, "text/html; charset=utf-8"),
            ["tv", "app.js"] => text(req, TV_JS, "application/javascript; charset=utf-8"),
            ["tv", "app.css"] => text(req, TV_CSS, "text/css; charset=utf-8"),
            ["tv", "hls.js"] => cached(req, HLS_JS),
            ["tv", "mpegts.js"] => cached(req, MPEGTS_JS),
            ["tv", "mkv.js"] => text(req, MKV_JS, "application/javascript; charset=utf-8"),
            ["tv", "web.css"] => text(req, WEB_CSS, "text/css; charset=utf-8"),
            ["tv", "pc.js"] => text(req, PC_JS, "application/javascript; charset=utf-8"),
            ["tv", "a52.js"] => text(req, A52_JS, "application/javascript; charset=utf-8"),
            ["api", "tv", rest @ ..] => self.api(req, &rest.join("/"), &url),
            ["rec", id] => self.recording(req, &pct_decode(id)),
            _ => { let _ = req.respond(Response::empty(404)); }
        }
    }

    /// Internet visitors (via the Cloudflare tunnel) need the share token; home/LAN traffic doesn't.
    /// Cloudflare stamps every tunnelled request with cf-ray / cf-connecting-ip and visitors can't
    /// strip them; local browsers and DLNA renderers never send them (v9's share guard).
    /// First visit: `?stk=<token>` is swapped for a cookie and redirected to the clean URL.
    fn guard(&self, req: Request) -> Option<Request> {
        let has = |name: &'static str| req.headers().iter().any(|h| h.field.equiv(name));
        if !has("cf-ray") && !has("cf-connecting-ip") { return Some(req); }
        let cookie_ok = req.headers().iter().filter(|h| h.field.equiv("Cookie"))
            .flat_map(|h| h.value.as_str().split(';').map(|c| c.trim().to_string()).collect::<Vec<_>>())
            .any(|c| c.strip_prefix(SHARE_COOKIE).and_then(|v| v.strip_prefix('=')).is_some_and(|v| same(v, &self.share)));
        if cookie_ok { return Some(req); }
        let url = req.url().to_string();
        if query(&url).iter().any(|(k, v)| k == SHARE_PARAM && same(v, &self.share)) {
            let path = url.split('?').next().unwrap_or("/").to_string();
            let cookie = format!("{SHARE_COOKIE}={}; Path=/; HttpOnly; Secure; SameSite=Lax; Max-Age=2592000", self.share);
            let _ = req.respond(Response::empty(302).with_header(header("Location", &path)).with_header(header("Set-Cookie", &cookie)));
            return None;
        }
        let _ = req.respond(Response::from_string("This ZIPTV Pro link is invalid or expired. Open the current link from the app's Settings.")
            .with_status_code(403).with_header(header("Content-Type", "text/plain; charset=utf-8")));
        None
    }

    /// `/cast/<live|movie|series>/<id>.<ext>`: the provider URL is rebuilt here, so the TV gets
    /// a short, typed path (renderers truncate or can't sniff long query URLs -> UPnP 716).
    fn cast(&self, req: Request, kind: &str, file: &str) {
        let Some(p) = self.provider.read().unwrap().clone() else {
            let _ = req.respond(Response::empty(503));
            return;
        };
        let (id, ext) = file.rsplit_once('.').unwrap_or((file, ""));
        let (id, ext) = (id.to_string(), ext.to_ascii_lowercase());
        let live = kind == "live";
        let url = match kind {
            "live" => {
                let u = p.live_url(id);
                if ext == "m3u8" && u.ends_with(".ts") { format!("{}.m3u8", &u[..u.len() - 3]) } else { u }
            }
            "movie" => p.movie_url(id, Some(ext.clone())),
            "series" => p.episode_url(id, Some(ext.clone())),
            _ => { let _ = req.respond(Response::empty(404)); return; }
        };
        let (mime, features) = dlna_profile(live, &ext);
        let mut h = vec![
            header("Content-Type", mime),
            header("transferMode.dlna.org", "Streaming"),
            header("contentFeatures.dlna.org", &features),
            header("Access-Control-Allow-Origin", "*"),
        ];

        // Renderers HEAD-probe first: answer with headers only, never open the stream
        // (or the HEAD hangs and the TV reports 716). VOD needs its length.
        if *req.method() == Method::Head {
            h.push(header("Accept-Ranges", if live { "none" } else { "bytes" }));
            let len = if live { None } else { upstream_length(&url) };
            let _ = req.respond(Response::new(200.into(), h, std::io::empty(), len.map(|l| l as usize), None));
            return;
        }
        // The TV page's movies/episodes (`?direct=1`): a <video> element needs no CORS, so send
        // the TV straight to the provider and keep the phone/PC out of the video path. DLNA
        // renderers don't ask for this (some won't follow redirects) and stay proxied below.
        if !live && query(req.url()).iter().any(|(k, v)| k == "direct" && v == "1") {
            let _ = req.respond(Response::empty(302).with_header(header("Location", &url)));
            return;
        }
        if live && ext == "m3u8" {
            return self.playlist(req, &url);
        }
        if live {
            match LiveReader::open(url) {
                Ok(r) => {
                    h.push(header("Accept-Ranges", "none"));
                    let _ = req.respond(Response::new(200.into(), h, r, None, None));
                }
                Err(code) => { let _ = req.respond(Response::empty(if code == 0 { 502 } else { code })); }
            }
            return;
        }
        let range = req.headers().iter().find(|x| x.field.equiv("Range")).map(|x| x.value.as_str().to_string());
        match VodReader::open(url, range.as_deref()) {
            Ok((r, head)) => {
                if let Some(cr) = &head.content_range { h.push(header("Content-Range", cr)); }
                h.push(header("Accept-Ranges", "bytes"));
                let body: Box<dyn Read + Send> = Box::new(r);
                let _ = req.respond(Response::new(head.status.into(), h, body, head.content_length.map(|l| l as usize), None));
            }
            Err(code) => { let _ = req.respond(Response::empty(if code == 0 { 502 } else { code })); }
        }
    }

    /// An HLS playlist, rewritten to route through `/cast/seg`.
    fn playlist(&self, req: Request, url: &str) {
        match ureq::get(url).set("User-Agent", "VLC/3.0.20").timeout(std::time::Duration::from_secs(15)).call() {
            Ok(r) => {
                let base = r.get_url().to_string();
                let body = rewrite_m3u8(&r.into_string().unwrap_or_default(), &base);
                let h = vec![header("Content-Type", "application/vnd.apple.mpegurl"), header("Access-Control-Allow-Origin", "*"),
                    header("Cache-Control", "no-cache")];
                let _ = req.respond(Response::from_string(body).with_status_code(200).with_header(h[0].clone()).with_header(h[1].clone()).with_header(h[2].clone()));
            }
            Err(ureq::Error::Status(code, _)) => { let _ = req.respond(Response::empty(code)); }
            Err(_) => { let _ = req.respond(Response::empty(502)); }
        }
    }

    /// `/cast/seg?u=<provider url>`: a segment (or nested playlist) with CORS.
    /// ponytail: open proxy for any URL a LAN client names; it only ever runs on the home LAN.
    fn segment(&self, req: Request, url: &str) {
        let Some(u) = query(url).into_iter().find(|(k, _)| k == "u").map(|(_, v)| v) else {
            let _ = req.respond(Response::empty(400));
            return;
        };
        if !(u.starts_with("http://") || u.starts_with("https://")) { let _ = req.respond(Response::empty(400)); return; }
        if u.split('?').next().unwrap_or("").ends_with(".m3u8") { return self.playlist(req, &u); }
        match ureq::get(&u).set("User-Agent", "VLC/3.0.20").timeout(std::time::Duration::from_secs(20)).call() {
            Ok(r) => {
                let ct = r.header("content-type").unwrap_or("video/mp2t").to_string();
                let len = r.header("content-length").and_then(|l| l.parse::<usize>().ok());
                let h = vec![header("Content-Type", &ct), header("Access-Control-Allow-Origin", "*")];
                let _ = req.respond(Response::new(200.into(), h, r.into_reader(), len, None));
            }
            Err(ureq::Error::Status(code, _)) => { let _ = req.respond(Response::empty(code)); }
            Err(_) => { let _ = req.respond(Response::empty(502)); }
        }
    }

    // `/src/live?u=<url>`: a live MPEG-TS channel for the app's own player, through LiveReader like casts and the
    // TV page: a provider that cuts sessions (~25 s on some panels) is reconnected and spliced at the last video
    // frame sent, so the picture carries on. VLC on its own reconnects with a jump back, or stalls.
    // ponytail: open proxy like /src/play; it only answers on the home LAN.
    fn source_live(&self, req: Request, url: &str) {
        let Some(u) = query(url).into_iter().find(|(k, _)| k == "u").map(|(_, v)| v)
            .filter(|u| u.starts_with("http://") || u.starts_with("https://")) else {
            let _ = req.respond(Response::empty(400));
            return;
        };
        match LiveReader::open(u) {
            Ok(r) => {
                let h = vec![header("Content-Type", "video/mp2t"), header("Accept-Ranges", "none")];
                let body: Box<dyn Read + Send> = Box::new(crate::stream::MeasuredRead::new(r));
                let _ = req.respond(Response::new(200.into(), h, body, None, None));
            }
            Err(code) => { let _ = req.respond(Response::empty(if code == 0 { 502 } else { code })); }
        }
    }

    /// `/src/play?u=<url>&h=<"Name: value" lines>`: a built-in source's link for the app's own player
    /// (VLC can't send the Origin / Cookie / token headers these hosts check). Files get VodReader's
    /// byte-resume, so a dropped connection carries on at the next byte; HLS playlists are rewritten
    /// so every segment comes back here with the same headers.
    /// ponytail: open proxy like /cast/seg; it only answers on the home LAN (tunnel visitors need the token).
    fn source(&self, req: Request, url: &str) {
        let q = query(url);
        let arg = |k: &str| q.iter().find(|(n, _)| n == k).map(|(_, v)| v.clone());
        let Some(u) = arg("u").filter(|u| u.starts_with("http://") || u.starts_with("https://")) else {
            let _ = req.respond(Response::empty(400));
            return;
        };
        let lines = arg("h").unwrap_or_default();
        let headers: Vec<(String, String)> = lines.lines().filter_map(|l| l.split_once(':'))
            .map(|(k, v)| (k.trim().to_string(), v.trim().to_string())).filter(|(k, _)| !k.is_empty()).collect();
        // Playlist entries come back marked s=1: they're segments (or keys), whatever the host labels them.
        let segment = arg("s").as_deref() == Some("1");
        let hls_body = |text: String, base: &str| rewrite_m3u8_via(&text, base,
            |abs| format!("/src/play?u={}&h={}&s=1", pct_encode(abs), pct_encode(&lines)));
        let m3u8 = |req: Request, body: String| {
            let _ = req.respond(Response::from_string(body).with_header(header("Content-Type", "application/vnd.apple.mpegurl"))
                .with_header(header("Cache-Control", "no-cache")));
        };
        if u.split('?').next().unwrap_or("").ends_with(".m3u8") {
            match crate::stream::get_with(&crate::stream::agent(), &u, None, &headers) {
                Ok(r) => { let base = r.get_url().to_string(); m3u8(req, hls_body(r.into_string().unwrap_or_default(), &base)) }
                Err(code) => { let _ = req.respond(Response::empty(if code == 0 { 502 } else { code })); }
            }
            return;
        }
        let range = req.headers().iter().find(|x| x.field.equiv("Range")).map(|x| x.value.as_str().to_string());
        match VodReader::open_with(u.clone(), range.as_deref(), headers) {
            Ok((mut r, head)) => {
                let ct = head.content_type.clone().unwrap_or_else(|| "video/mp4".into());
                if segment && !ct.contains("mpegurl") {
                    // Peek the opening bytes: an HLS master playlist's variant URLs don't always end in .m3u8
                    // or carry an mpegurl content-type; if it starts with #EXTM3U, rewrite its segments too.
                    let mut prefix = Vec::with_capacity(16);
                    let mut byte = [0u8; 16];
                    while prefix.len() < 16 {
                        match r.read(&mut byte[..16 - prefix.len()]) {
                            Ok(0) | Err(_) => break,
                            Ok(n) => prefix.extend_from_slice(&byte[..n]),
                        }
                    }
                    let trimmed: Vec<u8> = prefix.iter().copied().skip_while(|b| b.is_ascii_whitespace()).collect();
                    if trimmed.starts_with(b"#EXTM3U") {
                        let mut text = String::new();
                        let _ = std::io::Cursor::new(prefix).chain(r).read_to_string(&mut text);
                        return m3u8(req, hls_body(text, &u));
                    }
                    // Anime CDNs disguise segments (image/jpeg, text/html, a PNG glued in front of the video):
                    // serve them as MPEG-TS, with anything before the first TS packets dropped.
                    let chained = std::io::Cursor::new(prefix).chain(r);
                    let body: Box<dyn Read + Send> = Box::new(crate::stream::MeasuredRead::new(crate::stream::TsAlign::new(chained)));
                    let _ = req.respond(Response::new(200.into(), vec![header("Content-Type", "video/mp2t")], body, None, None));
                    return;
                }
                if ct.starts_with("text/html") { // a host's web page, not the file: fail now so the app tries the next link
                    let _ = req.respond(Response::empty(502));
                    return;
                }
                if ct.contains("mpegurl") { // an HLS playlist without the .m3u8 name
                    let mut text = String::new();
                    let _ = r.read_to_string(&mut text);
                    return m3u8(req, hls_body(text, &u));
                }
                let mut h = vec![header("Content-Type", &ct), header("Accept-Ranges", "bytes")];
                if let Some(cr) = &head.content_range { h.push(header("Content-Range", cr)); }
                let body: Box<dyn Read + Send> = Box::new(crate::stream::MeasuredRead::new(r));
                let _ = req.respond(Response::new(head.status.into(), h, body, head.content_length.map(|l| l as usize), None));
            }
            Err(code) => { let _ = req.respond(Response::empty(if code == 0 { 502 } else { code })); }
        }
    }

    /// A finished recording (a .ts file on this PC) for the TV page's player.
    fn recording(&self, req: Request, id: &str) {
        let path = self.recorder.read().unwrap().as_ref().and_then(|r| r.list().into_iter().find(|x| x.id == id)).map(|x| x.path);
        match path.and_then(|p| std::fs::File::open(p).ok()) {
            Some(f) => { let _ = req.respond(Response::from_file(f).with_header(header("Content-Type", "video/mp2t"))); }
            None => { let _ = req.respond(Response::empty(404)); }
        }
    }

    fn api(&self, mut req: Request, route: &str, url: &str) {
        let q = query(url);
        let arg = |k: &str| q.iter().find(|(n, _)| n == k).map(|(_, v)| v.clone()).unwrap_or_default();
        let num = |k: &str, d: usize| arg(k).parse().unwrap_or(d);
        let Some(p) = self.provider.read().unwrap().clone() else { return json_out(req, 503, json!({ "error": "No playlist on the PC" })) };
        let user = self.user.read().unwrap().clone();
        let body = if *req.method() == Method::Post {
            let mut s = String::new();
            let _ = req.as_reader().take(1 << 20).read_to_string(&mut s);
            serde_json::from_str::<Value>(&s).unwrap_or(Value::Null)
        } else { Value::Null };

        let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or(0);
        let out = match route {
            "info" => json!({ "name": *self.name.read().unwrap(), "recording": self.recorder.read().unwrap().is_some() }),
            "home" => {
                let u = user.as_ref();
                let favs = |k| u.map(|u| u.favorites(k)).unwrap_or_default();
                // Same picks as the app's Home (HomeScreen.kt): provider ratings 7..9.7 (10 is usually a placeholder).
                let mut top_m: Vec<_> = p.movies(None).into_iter().filter(|m| (7.0..=9.7).contains(&m.rating)).collect();
                top_m.sort_by(|a, b| b.rating.total_cmp(&a.rating).then(b.added.cmp(&a.added)));
                let mut top_s: Vec<_> = p.series(None).into_iter().filter(|s| (7.0..=9.7).contains(&s.rating)).collect();
                top_s.sort_by(|a, b| b.rating.total_cmp(&a.rating).then(b.added.cmp(&a.added)));
                json!({
                    "continue": u.map(|u| u.continue_watching().into_iter().filter(|p| !crate::user::finished(p)).collect::<Vec<_>>()).unwrap_or_default(),
                    "favorites": p.channels_by_ids(favs(ContentKind::Live)).iter().map(chan).collect::<Vec<_>>(),
                    "recent": p.channels_by_ids(u.map(|u| u.recent()).unwrap_or_default()).iter().map(chan).collect::<Vec<_>>(),
                    "movies": p.recently_added_movies(30).iter().map(movie).collect::<Vec<_>>(),
                    "series": p.recently_added_series(30).iter().map(series).collect::<Vec<_>>(),
                    "favMovies": p.movies_by_ids(favs(ContentKind::Movie)).iter().map(movie).collect::<Vec<_>>(),
                    "favSeries": p.series_by_ids(favs(ContentKind::Series)).iter().map(series).collect::<Vec<_>>(),
                    "topMovies": top_m.iter().take(30).map(movie).collect::<Vec<_>>(),
                    "topSeries": top_s.iter().take(30).map(series).collect::<Vec<_>>(),
                    "lists": movie_lists_json(&p, u),
                })
            }
            // The app's Movies/Series category rows (Cinemeta catalogs merged with the playlist, Extras.movieRow).
            // paths = "top|year/genre=2026"; missing=1 keeps only titles the playlist lacks.
            "row" => {
                let series = arg("kind") == "series";
                let paths: Vec<String> = arg("paths").split('|').filter(|s| !s.is_empty()).map(String::from).collect();
                let items = cine_catalog(if series { "series" } else { "movie" }, &paths);
                let recent = arg("recent") == "1"; // "New releases" with a genre: this year's and last year's only
                let year = civil_year(now);
                let items = items.into_iter().filter(|c| !recent || c.year.as_deref().and_then(|y| y.get(..4)).and_then(|y| y.parse::<i64>().ok()).unwrap_or(0) >= year - 1).collect();
                json!(cine_row(&p, series, items, false))
            }
            // The app's Anime tab: Kitsu catalog rows (paths like "kitsu-anime-popular/genre=Action"), and the series
            // in the playlist's own "Anime" categories.
            "anime" => {
                let paths: Vec<String> = arg("paths").split('|').filter(|s| !s.is_empty()).map(String::from).collect();
                json!(cine_row(&p, true, cine_catalog("anime", &paths), false))
            }
            "anime-own" => {
                let anime = |n: &str| n.to_lowercase().split(|c: char| !c.is_alphanumeric()).any(|w| w == "anime");
                json!(p.categories(ContentKind::Series).into_iter().filter(|c| anime(&c.name))
                    .flat_map(|c| p.series(Some(c.id))).map(|s| series(&s)).collect::<Vec<_>>())
            }
            "lists" => {
                if let Some(u) = &user {
                    let mut l = movie_lists(u);
                    let name = arg("name").replace(['\t', '\n', '\r'], " ").trim().to_string();
                    let id = arg("id");
                    match arg("op").as_str() {
                        "toggle" if !name.is_empty() => match l.iter_mut().find(|(n, _)| n.eq_ignore_ascii_case(&name)) {
                            Some((_, ids)) => if let Some(i) = ids.iter().position(|x| *x == id) { ids.remove(i); } else { ids.push(id) },
                            None => l.push((name, vec![id])),
                        },
                        "delete" => l.retain(|(n, _)| *n != name),
                        "move" => if let Some((_, ids)) = l.iter_mut().find(|(n, _)| *n == name) {
                            let from = num("from", 0);
                            let to = if arg("by") == "-1" { from.wrapping_sub(1) } else { from + 1 };
                            if from < ids.len() && to < ids.len() { ids.swap(from, to); }
                        },
                        _ => {}
                    }
                    if !arg("op").is_empty() {
                        let text = l.iter().filter(|(_, ids)| !ids.is_empty()).map(|(n, ids)| format!("{n}\t{}", ids.join(","))).collect::<Vec<_>>().join("\n");
                        u.set_setting("movie_lists".into(), (!text.is_empty()).then_some(text));
                    }
                }
                json!(movie_lists_json(&p, user.as_ref()))
            }
            "fav" => json!({ "on": user.as_ref().is_some_and(|u| u.is_favorite(kind_arg(&arg("kind")), arg("id"))) }),
            "similar" => {
                let related = self.tmdb.read().unwrap().clone().and_then(|t| t.lookup(ContentKind::Movie, arg("title"), Some(arg("year")).filter(|y| !y.is_empty())))
                    .map(|m| m.related).unwrap_or_default();
                json!(p.similar_movies(related, arg("id")).iter().map(movie).collect::<Vec<_>>())
            }
            "person" => {
                let titles = self.tmdb.read().unwrap().clone().map(|t| t.person_movies(num("id", 0) as i64)).unwrap_or_default();
                json!(p.similar_movies(titles, String::new()).iter().map(movie).collect::<Vec<_>>())
            }
            "meta" => {
                let kind = if arg("kind") == "series" { ContentKind::Series } else { ContentKind::Movie };
                let year = Some(arg("year")).filter(|y| !y.is_empty());
                json!(self.tmdb.read().unwrap().clone().and_then(|t| t.lookup(kind, arg("title"), year)))
            }
            // Like the app's category column: Favorites + Recently watched, then pinned, then the rest (A-Z if set).
            "categories" => {
                let u = user.as_ref();
                let pinned: std::collections::HashSet<String> = u.map(|u| u.pinned(ContentKind::Live)).unwrap_or_default().into_iter().collect();
                let mut cats = p.categories(ContentKind::Live);
                if u.and_then(|u| u.setting("cat_sort".into())).as_deref() == Some("az") { cats.sort_by_key(|c| c.name.to_lowercase()); }
                cats.sort_by_key(|c| !pinned.contains(&c.id)); // stable: keeps the order within each group
                let mut out = vec![
                    json!({ "id": "__fav", "name": "Favorites", "count": u.map_or(0, |u| u.favorites(ContentKind::Live).len()), "icon": "star" }),
                    json!({ "id": "__recent", "name": "Recently watched", "count": u.map_or(0, |u| u.recent().len()), "icon": "history" }),
                ];
                out.extend(cats.iter().map(|c| json!({ "id": c.id, "name": c.name, "count": c.count, "pinned": pinned.contains(&c.id) })));
                json!(out)
            }
            "channels" => {
                let cat = arg("cat");
                let u = user.as_ref();
                let list = match cat.as_str() {
                    "__fav" => p.channels_by_ids(u.map(|u| u.favorites(ContentKind::Live)).unwrap_or_default()),
                    "__recent" => p.channels_by_ids(u.map(|u| u.recent()).unwrap_or_default()),
                    "" => p.channels(None),
                    _ => p.channels(Some(cat)),
                };
                let q = arg("q").to_lowercase();
                let list: Vec<_> = if q.is_empty() { list } else { list.into_iter().filter(|c| c.name.to_lowercase().contains(&q)).collect() };
                let favs: std::collections::HashSet<String> = u.map(|u| u.favorites(ContentKind::Live)).unwrap_or_default().into_iter().collect();
                let (off, lim) = (num("offset", 0), num("limit", 60).min(200));
                // No guide here: its first download can take ~30 s. The page asks /nows afterwards.
                json!({ "total": list.len(), "items": list.iter().skip(off).take(lim).map(|c| {
                    let mut v = chan(c); v["fav"] = json!(favs.contains(&c.stream_id)); v
                }).collect::<Vec<_>>() })
            }
            "nows" => {
                let m: serde_json::Map<String, Value> = arg("ids").split(',').filter(|i| !i.is_empty()).take(200).filter_map(|id| {
                    p.epg(id.to_string()).into_iter().find(|e| e.end > now && e.start <= now).map(|e| (id.to_string(), json!(e.title)))
                }).collect();
                Value::Object(m)
            }
            "epg" => json!(p.epg(arg("id")).into_iter().filter(|e| e.end > now).take(12)
                .map(|e| json!({ "title": e.title, "desc": e.description, "start": e.start, "end": e.end })).collect::<Vec<_>>()),
            // The app's "All movies"/"All series" grid: one entry per title, plus Cinemeta's top titles the
            // playlist lacks, newest year first. sort=added = "Recently added" (the provider's newest 200).
            "movies" | "series" => {
                let (off, lim) = (num("offset", 0), num("limit", 48)); // the filters ask for the whole list
                let is_series = route == "series";
                let all: Arc<Vec<Value>> = if arg("sort") == "added" {
                    Arc::new(if is_series { p.recently_added_series(200).iter().map(series).collect() } else { p.recently_added_movies(200).iter().map(movie).collect() })
                } else { grid(&p, is_series) };
                json!({ "total": all.len(), "items": all.iter().skip(off).take(lim).collect::<Vec<_>>() })
            }
            "episodes" if arg("id").starts_with("ext:") => {
                let mut eps = cine_episodes(&arg("id")[4..], now);
                if let Some(u) = &user {
                    for e in &mut eps {
                        if let Some(w) = u.progress(format!("episode:{}", e["id"].as_str().unwrap_or_default())) {
                            e["progress"] = json!({ "pos": w.position_ms, "dur": w.duration_ms });
                        }
                    }
                }
                json!(eps)
            }
            "episodes" => match p.episodes(arg("id")) {
                Ok(eps) => json!(eps.iter().map(|e| json!({
                    "id": e.id, "season": e.season, "number": e.number, "title": e.title, "plot": e.plot, "image": e.image,
                    "ext": e.extension, "duration": e.duration_secs,
                    "progress": user.as_ref().and_then(|u| u.progress(format!("episode:{}", e.id))).map(|w| json!({ "pos": w.position_ms, "dur": w.duration_ms })),
                })).collect::<Vec<_>>()),
                Err(e) => json!({ "error": e.to_string() }),
            },
            // Auto's other copies of a title, best first. They stream through /src/play: the hosts check
            // headers (Origin, Referer, tokens) a TV browser can't send.
            "sources" => {
                let finder = self.finder.read().unwrap().clone();
                let list = finder.map(|f| f.find(arg("title"), arg("year"), arg("series") == "1",
                    num("season", 0) as u32, num("episode", 0) as u32, arg("id"), arg("caps"))).unwrap_or_default();
                json!(list.iter().map(|s| json!({
                    "url": format!("/src/play?u={}&h={}", pct_encode(&s.url), pct_encode(&s.headers)),
                    "label": s.label, "height": s.height, "hls": s.hls,
                })).collect::<Vec<_>>())
            }
            "progress" => {
                let key = arg("key");
                json!(user.as_ref().and_then(|u| u.progress(key)))
            }
            "search" => {
                let r = p.search(arg("q"), 40);
                json!({ "channels": r.channels.iter().map(chan).collect::<Vec<_>>(), "movies": r.movies.iter().map(movie).collect::<Vec<_>>(),
                        "series": r.series.iter().map(series).collect::<Vec<_>>() })
            }
            // Titles the playlist doesn't have (Extras.search): played through the built-in sources.
            "search-extra" => {
                let q = pct_encode(arg("q").trim());
                let path = vec![format!("top/search={q}")];
                let pick = |series: bool| cine_row(&p, series, cine_catalog(if series { "series" } else { "movie" }, &path), true)
                    .into_iter().take(20).collect::<Vec<_>>();
                let anime = cine_row(&p, true, cine_catalog("anime", &[format!("kitsu-anime-list/search={q}")]), false)
                    .into_iter().take(20).collect::<Vec<_>>();
                json!({ "movies": pick(false), "series": pick(true), "anime": anime })
            }
            "save-progress" => {
                if let (Some(u), Ok(w)) = (&user, serde_json::from_value::<WatchProgress>(body)) { u.set_progress(w); }
                json!({ "ok": true })
            }
            "favorite" => json!({ "on": user.as_ref().map(|u| u.toggle_favorite(kind_arg(&arg("kind")), arg("id"))).unwrap_or(false) }),
            "watched" => { if let Some(u) = &user { u.add_recent(arg("id")); } json!({ "ok": true }) }
            "record" => {
                let Some(rec) = self.recorder.read().unwrap().clone() else { return json_out(req, 400, json!({ "error": "Recording isn't available" })) };
                let id = arg("id");
                let ch = p.channels_by_ids(vec![id.clone()]).into_iter().next();
                let name = ch.as_ref().map(|c| c.name.clone()).unwrap_or_default();
                let prog = p.epg(id.clone()).into_iter().find(|e| e.start <= now && e.end > now);
                let (title, end) = prog.map(|e| (e.title, e.end)).unwrap_or_else(|| (name.clone(), now + 3600));
                // Same live URL the PC app records from (stream format respected via the provider).
                let rid = rec.record(p.live_url(id), title.clone(), name, now, end);
                json!({ "id": rid, "title": title, "until": end })
            }
            "recordings" => json!(self.recorder.read().unwrap().as_ref().map(|r| r.list()).unwrap_or_default()),
            "stop-recording" => { if let Some(r) = self.recorder.read().unwrap().as_ref() { r.stop(arg("id")); } json!({ "ok": true }) }
            _ => return json_out(req, 404, json!({ "error": "unknown" })),
        };
        json_out(req, 200, out)
    }
}

fn chan(c: &crate::Channel) -> Value { json!({ "id": c.stream_id, "name": c.name, "logo": c.logo.as_ref().or(c.alt_logo.as_ref()), "alt": c.alt_logo, "cat": c.category_id }) }
fn movie(m: &crate::Movie) -> Value { json!({ "id": m.stream_id, "name": m.name, "poster": m.poster, "year": m.year, "rating": m.rating, "ext": m.extension }) }
fn series(s: &crate::Series) -> Value { json!({ "id": s.series_id, "name": s.name, "poster": s.cover, "year": s.year, "rating": s.rating }) }

fn kind_arg(k: &str) -> ContentKind {
    match k { "movie" => ContentKind::Movie, "series" => ContentKind::Series, _ => ContentKind::Live }
}

/// The app's movie playlists (setting "movie_lists": one "name<TAB>id,id" line each, AppModel.movieLists).
fn movie_lists(u: &UserStore) -> Vec<(String, Vec<String>)> {
    u.setting("movie_lists".into()).unwrap_or_default().lines().filter_map(|l| l.split_once('\t'))
        .map(|(n, ids)| (n.to_string(), ids.split(',').filter(|s| !s.is_empty()).map(String::from).collect())).collect()
}

fn movie_lists_json(p: &Provider, u: Option<&Arc<UserStore>>) -> Value {
    json!(u.map(|u| movie_lists(u)).unwrap_or_default().into_iter().map(|(name, ids)| {
        json!({ "name": name, "movies": p.movies_by_ids(ids).iter().map(movie).collect::<Vec<_>>() })
    }).filter(|l| l["movies"].as_array().is_some_and(|a| !a.is_empty())).collect::<Vec<_>>())
}

/// One Cinemeta (Stremio's free catalog) title, as the app's Extras reads them.
#[derive(Clone)]
struct Cine { imdb: String, name: String, year: Option<String>, poster: Option<String>, rating: f32 }

const CINEMETA: &str = "https://v3-cinemeta.strem.io";
/// Kitsu's Stremio catalog (the app's Anime tab): its shows carry IMDb ids, so they play like any extra series.
const KITSU: &str = "https://anime-kitsu.strem.fun";

fn cine_get(path: &str) -> Option<Value> {
    let base = if path.starts_with("catalog/anime/") { KITSU } else { CINEMETA };
    ureq::get(&format!("{base}/{path}")).timeout(std::time::Duration::from_secs(15)).call().ok()?.into_json().ok()
}

fn year_in(s: &str) -> Option<String> {
    s.as_bytes().windows(4).position(|w| w.iter().all(u8::is_ascii_digit)).map(|i| s[i..i + 4].to_string())
}

fn cine_items(v: Option<Value>) -> Vec<Cine> {
    let metas = v.and_then(|v| v.get("metas").and_then(Value::as_array).cloned()).unwrap_or_default();
    metas.iter().filter_map(|m| {
        let s = |k: &str| m.get(k).and_then(Value::as_str).filter(|x| !x.is_empty());
        if s("id").is_some_and(|i| i.starts_with("kitsu:")) && s("type") != Some("series") { return None; }
        let imdb = s("imdb_id").or(s("id")).filter(|x| x.starts_with("tt"))?.to_string();
        // Kitsu: the English name ("My Hero Academia", not "Boku no Hero Academia").
        let alias = m.get("aliases").and_then(|a| a.get(0)).and_then(Value::as_str).filter(|x| !x.is_empty());
        Some(Cine {
            imdb, name: alias.or(s("name"))?.to_string(), year: s("releaseInfo").and_then(year_in),
            poster: s("poster").map(|p| p.replace("/poster/small/", "/poster/medium/")),
            rating: s("imdbRating").and_then(|r| r.parse().ok()).unwrap_or(0.0),
        })
    }).collect()
}

/// Catalog pages fetched in parallel, cached for the run (like Extras.catalog), duplicates dropped.
fn cine_catalog(kind: &str, paths: &[String]) -> Vec<Cine> {
    static CACHE: std::sync::OnceLock<std::sync::Mutex<std::collections::HashMap<String, Vec<Cine>>>> = std::sync::OnceLock::new();
    let cache = CACHE.get_or_init(Default::default);
    let pages: Vec<Vec<Cine>> = std::thread::scope(|s| {
        let jobs: Vec<_> = paths.iter().map(|p| {
            let key = format!("{kind}/{p}");
            s.spawn(move || {
                if let Some(v) = cache.lock().unwrap().get(&key) { return v.clone(); }
                let v = cine_items(cine_get(&format!("catalog/{key}.json")));
                if !v.is_empty() { cache.lock().unwrap().insert(key, v.clone()); }
                v
            })
        }).collect();
        jobs.into_iter().map(|j| j.join().unwrap_or_default()).collect()
    });
    // Duplicates dropped. Kitsu lists each season on its own under the show's one IMDb id: the first season's
    // (earliest year) name and poster stand for it.
    let mut at = std::collections::HashMap::new();
    let mut out: Vec<Cine> = Vec::new();
    for c in pages.into_iter().flatten() {
        match at.get(&c.imdb) {
            Some(&i) => { let o: &mut Cine = &mut out[i]; if c.year.as_deref().unwrap_or("9999") < o.year.as_deref().unwrap_or("9999") { *o = c; } }
            None => { at.insert(c.imdb.clone(), out.len()); out.push(c); }
        }
    }
    out
}

/// Cinemeta titles merged with the playlist (Extras.movieRow): a title the playlist has is its own copy
/// (plays from the provider) with Cinemeta's clean name/poster/year; the rest are "ext:<imdb>" extras.
/// `only_missing` keeps just the extras.
fn cine_row(p: &Provider, is_series: bool, items: Vec<Cine>, only_missing: bool) -> Vec<Value> {
    let kind = if is_series { ContentKind::Series } else { ContentKind::Movie };
    let have = p.match_titles(kind, items.iter().map(|c| crate::tmdb::RelatedTitle { title: c.name.clone(), year: c.year.clone() }).collect());
    let ids: Vec<String> = have.iter().flatten().cloned().collect();
    let own: std::collections::HashMap<String, Value> = if is_series {
        p.series_by_ids(ids).iter().map(|s| (s.series_id.clone(), series(s))).collect()
    } else {
        p.movies_by_ids(ids).iter().map(|m| (m.stream_id.clone(), movie(m))).collect()
    };
    let mut seen = std::collections::HashSet::new();
    items.iter().zip(have).filter_map(|(c, h)| {
        let v = match h.and_then(|id| own.get(&id).cloned()) {
            Some(_) if only_missing => return None,
            Some(mut v) => {
                v["name"] = json!(c.name);
                if c.poster.is_some() { v["poster"] = json!(c.poster); }
                if c.year.is_some() { v["year"] = json!(c.year); }
                // Providers fill in 0 or 10 when they have no rating.
                if c.rating > 0.0 && !v["rating"].as_f64().is_some_and(|r| r > 0.0 && r <= 9.7) { v["rating"] = json!(c.rating); }
                v
            }
            None => json!({ "id": format!("ext:{}", c.imdb), "name": c.name, "poster": c.poster, "year": c.year, "rating": c.rating }),
        };
        seen.insert(v["id"].as_str().unwrap_or_default().to_string()).then_some(v)
    }).collect()
}

/// "All movies"/"All series": the playlist (one entry per film, e.g. "Dune" and "Dune 4K" once) plus the
/// 1000 most popular titles it lacks, newest year first. Cached until the catalog or extras change.
fn grid(p: &Provider, is_series: bool) -> Arc<Vec<Value>> {
    type Cache = std::sync::Mutex<std::collections::HashMap<bool, (usize, Arc<Vec<Value>>)>>;
    static CACHE: std::sync::OnceLock<Cache> = std::sync::OnceLock::new();
    let pages: Vec<String> = (0..20).map(|i| if i == 0 { "top".into() } else { format!("top/skip={}", i * 50) }).collect();
    let extras = cine_catalog(if is_series { "series" } else { "movie" }, &pages);
    let (names, mut own): (Vec<crate::tmdb::RelatedTitle>, Vec<(String, Value)>) = if is_series {
        p.series(None).iter().map(|s| (crate::tmdb::RelatedTitle { title: s.name.clone(), year: s.year.clone() }, (s.series_id.clone(), series(s)))).unzip()
    } else {
        p.movies(None).iter().map(|m| (crate::tmdb::RelatedTitle { title: m.name.clone(), year: m.year.clone() }, (m.stream_id.clone(), movie(m)))).unzip()
    };
    let key = own.len() * 100_000 + extras.len();
    let cache = CACHE.get_or_init(Default::default);
    if let Some((k, v)) = cache.lock().unwrap().get(&is_series) { if *k == key { return v.clone(); } }
    let same = p.match_titles(if is_series { ContentKind::Series } else { ContentKind::Movie }, names);
    let mut seen = std::collections::HashSet::new();
    let mut i = 0;
    own.retain(|(id, _)| { let k = same.get(i).cloned().flatten().unwrap_or_else(|| id.clone()); i += 1; seen.insert(k) });
    let mut all: Vec<Value> = own.into_iter().map(|(_, v)| v).collect();
    all.extend(cine_row(p, is_series, extras, true));
    let year = |v: &Value| v["year"].as_str().and_then(|y| y.get(..4)).and_then(|y| y.parse::<i32>().ok()).unwrap_or(0);
    all.sort_by_key(|v| std::cmp::Reverse(year(v))); // stable
    let all = Arc::new(all);
    cache.lock().unwrap().insert(is_series, (key, all.clone()));
    all
}

/// An extra series' aired episodes from Cinemeta (Extras.episodes); specials left out.
fn cine_episodes(imdb: &str, now: i64) -> Vec<Value> {
    let (y, m, d) = ymd(now);
    let today = format!("{y:04}-{m:02}-{d:02}");
    let videos = cine_get(&format!("meta/series/{imdb}.json"))
        .and_then(|v| v.get("meta")?.get("videos")?.as_array().cloned()).unwrap_or_default();
    let mut eps: Vec<Value> = videos.iter().filter_map(|e| {
        let n = |k: &str| e.get(k).and_then(Value::as_u64).unwrap_or(0);
        let s = |k: &str| e.get(k).and_then(Value::as_str).unwrap_or("").to_string();
        let (season, number) = (n("season"), if n("episode") > 0 { n("episode") } else { n("number") });
        let released = s("released");
        if season == 0 || number == 0 || (released.len() >= 10 && released[..10] > *today) { return None; }
        let title = if s("name").is_empty() { s("title") } else { s("name") };
        let plot = if s("overview").is_empty() { s("description") } else { s("overview") };
        Some(json!({ "id": format!("ext:{imdb}:{season}:{number}"), "season": season, "number": number, "title": title, "plot": plot,
            "image": Some(s("thumbnail")).filter(|t| !t.is_empty()), "ext": null, "duration": 0, "progress": null }))
    }).collect();
    eps.sort_by_key(|e| (e["season"].as_u64(), e["number"].as_u64()));
    eps
}

fn civil_year(now: i64) -> i64 { ymd(now).0 }

/// Unix seconds -> (year, month, day), UTC (Howard Hinnant's civil_from_days).
fn ymd(secs: i64) -> (i64, u32, u32) {
    let z = secs.div_euclid(86_400) + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (yoe + era * 400 + i64::from(m <= 2), m, d)
}

fn text(req: Request, body: &'static str, ct: &str) {
    let _ = req.respond(Response::from_string(body).with_header(header("Content-Type", ct)).with_header(header("Cache-Control", "no-cache")));
}

fn cached(req: Request, body: &'static str) {
    let _ = req.respond(Response::from_string(body).with_header(header("Content-Type", "application/javascript; charset=utf-8"))
        .with_header(header("Cache-Control", "public, max-age=604800")));
}

fn json_out(req: Request, code: u16, v: Value) {
    let _ = req.respond(Response::from_string(v.to_string()).with_status_code(code)
        .with_header(header("Content-Type", "application/json")).with_header(header("Access-Control-Allow-Origin", "*")));
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn source_proxy_sends_the_hosts_headers() {
        // A "host" that only serves with the right Origin, like the scraped CDNs.
        let host = Server::http("127.0.0.1:0").unwrap();
        let hport = host.server_addr().to_ip().unwrap().port();
        std::thread::spawn(move || for req in host.incoming_requests() {
            let ok = req.headers().iter().any(|h| h.field.equiv("Origin") && h.value.as_str() == "https://site.example");
            let path = req.url().to_string();
            let _ = if !ok { req.respond(Response::empty(403)) }
                else if path.ends_with(".m3u8") { req.respond(Response::from_string("#EXTM3U
seg1.ts
")) }
                else { req.respond(Response::from_string("VIDEO")) };
        });
        let lan = LanServer::new(18830);
        let base = format!("http://127.0.0.1:{}", lan.port());
        let via = |u: &str, h: &str| format!("{base}/src/play?u={}&h={}", pct_encode(u), pct_encode(h));
        let get = |u: String| match ureq::get(&u).call() { Ok(r) => (r.status(), r.into_string().unwrap()), Err(ureq::Error::Status(c, _)) => (c, String::new()), Err(e) => panic!("{e}") };
        let file = format!("http://127.0.0.1:{hport}/v.mp4");
        assert_eq!(get(via(&file, "Origin: https://site.example
Referer: https://site.example/")), (200, "VIDEO".into()));
        assert_eq!(get(via(&file, "")).0, 403);
        // HLS: the segment line now points back at the proxy, headers included.
        let (code, body) = get(via(&format!("http://127.0.0.1:{hport}/p/index.m3u8"), "Origin: https://site.example"));
        assert_eq!(code, 200);
        let seg = body.lines().nth(1).unwrap();
        assert!(seg.starts_with("/src/play?u="), "{seg}");
        assert_eq!(get(format!("{base}{seg}")), (200, "VIDEO".into()));
    }

    #[test]
    fn tunnel_visitors_need_the_share_token() {
        let lan = LanServer::new(18790);
        assert_ne!(lan.port(), 0);
        let base = format!("http://127.0.0.1:{}", lan.port());
        let token = lan.share_link("https://x.trycloudflare.com".into()).rsplit('=').next().unwrap().to_string();
        assert_eq!(token.len(), 32);
        let agent = ureq::AgentBuilder::new().redirects(0).build();
        let code = |r: Result<ureq::Response, ureq::Error>| match r { Ok(r) => r.status(), Err(ureq::Error::Status(c, _)) => c, Err(e) => panic!("{e}") };
        // Home / LAN: no Cloudflare headers, no token needed.
        assert_eq!(code(agent.get(&format!("{base}/tv")).call()), 200);
        // Through the tunnel without the token: refused.
        assert_eq!(code(agent.get(&format!("{base}/tv")).set("cf-ray", "1").call()), 403);
        assert_eq!(code(agent.get(&format!("{base}/tv?stk=wrong")).set("cf-ray", "1").call()), 403);
        assert_eq!(code(agent.get(&format!("{base}/api/tv/info")).set("cf-connecting-ip", "1.2.3.4").call()), 403);
        // Right token: cookie + redirect to the clean URL; the cookie then opens everything.
        let r = agent.get(&format!("{base}/tv?stk={token}")).set("cf-ray", "1").call().unwrap();
        assert_eq!(r.status(), 302);
        assert_eq!(r.header("Location"), Some("/tv"));
        let cookie = r.header("Set-Cookie").unwrap().split(';').next().unwrap().to_string();
        assert_eq!(code(agent.get(&format!("{base}/tv")).set("cf-ray", "1").set("Cookie", &cookie).call()), 200);
        assert_eq!(code(agent.get(&format!("{base}/tv")).set("cf-ray", "1").set("Cookie", "ziptv_share=nope").call()), 403);
    }

    #[test]
    fn tv_page_movies_redirect_to_the_provider_and_dlna_stays_proxied() {
        let lan = LanServer::new(18880);
        assert_eq!(lan.idle_secs(), u64::MAX);
        lan.set_provider(Some(Provider::new("http://prov.example:8080".into(), "u".into(), "p".into())), None, String::new());
        let base = format!("http://127.0.0.1:{}", lan.port());
        let agent = ureq::AgentBuilder::new().redirects(0).timeout(std::time::Duration::from_secs(5)).build();
        let r = agent.get(&format!("{base}/cast/movie/42.mkv?direct=1")).call().unwrap();
        assert_eq!(r.status(), 302);
        assert_eq!(r.header("Location"), Some("http://prov.example:8080/movie/u/p/42.mkv"));
        assert!(lan.idle_secs() < 5);
        // Without the flag (a DLNA renderer) it is proxied: the made-up host fails upstream -> 502, not 302.
        let code = match agent.get(&format!("{base}/cast/movie/42.mkv")).call() { Ok(r) => r.status(), Err(ureq::Error::Status(c, _)) => c, Err(e) => panic!("{e}") };
        assert_ne!(code, 302);
    }

    #[test]
    fn tv_page_sources_come_from_the_apps_finder_through_src_play() {
        struct Fake;
        impl TvSourceFinder for Fake {
            fn find(&self, title: String, year: String, series: bool, season: u32, episode: u32, id: String, _caps: String) -> Vec<TvSource> {
                assert_eq!((title.as_str(), year.as_str(), series, season, episode, id.as_str()), ("Dune", "2021", true, 2, 3, "77"));
                vec![TvSource { url: "https://cdn.example/v.m3u8?t=1".into(), headers: "Referer: https://site.example/".into(), label: "1080p · Movy".into(), height: 1080, hls: true }]
            }
        }
        let lan = LanServer::new(18900);
        lan.set_provider(Some(Provider::new("http://prov.example:8080".into(), "u".into(), "p".into())), None, String::new());
        let base = format!("http://127.0.0.1:{}", lan.port());
        let ask = || ureq::get(&format!("{base}/api/tv/sources?title=Dune&year=2021&series=1&season=2&episode=3&id=77")).call().unwrap().into_json::<Value>().unwrap();
        assert_eq!(ask(), json!([])); // no finder yet (a PC without the app's sources): no fallbacks, no error
        lan.set_source_finder(Box::new(Fake));
        let v = ask();
        assert_eq!(v[0]["label"], "1080p · Movy");
        assert_eq!(v[0]["hls"], true);
        let url = v[0]["url"].as_str().unwrap();
        let q = query(url);
        assert!(url.starts_with("/src/play?"));
        assert_eq!(q[0], ("u".into(), "https://cdn.example/v.m3u8?t=1".into()));
        assert_eq!(q[1], ("h".into(), "Referer: https://site.example/".into()));
    }

    #[test]
    fn m3u8_rewrite_and_query() {
        let src = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:6,\nseg1.ts\n/abs/seg2.ts\nhttp://cdn/x.ts?a=1\n";
        let out = rewrite_m3u8(src, "http://h:8080/live/u/p/1.m3u8");
        let lines: Vec<&str> = out.lines().collect();
        assert_eq!(lines[1], "#EXT-X-KEY:METHOD=AES-128,URI=\"/cast/seg?u=http%3A%2F%2Fh%3A8080%2Flive%2Fu%2Fp%2Fkey.bin\"");
        assert_eq!(lines[3], "/cast/seg?u=http%3A%2F%2Fh%3A8080%2Flive%2Fu%2Fp%2Fseg1.ts");
        assert_eq!(lines[4], "/cast/seg?u=http%3A%2F%2Fh%3A8080%2Fabs%2Fseg2.ts");
        let q = query(&format!("/x?{}", lines[5].split('?').nth(1).unwrap()));
        assert_eq!(q[0].1, "http://cdn/x.ts?a=1");
    }

    #[test]
    fn src_live_carries_one_stream_across_a_provider_cut() {
        // A panel that hands out 10 TS packets per session, then hangs up (like the ~25 s cuts, compressed).
        let host = Server::http("127.0.0.1:0").unwrap();
        let hport = host.server_addr().to_ip().unwrap().port();
        std::thread::spawn(move || for req in host.incoming_requests() {
            let _ = req.respond(Response::from_data(vec![0x47u8; 188 * 10]).with_header(header("Content-Type", "video/mp2t")));
        });
        let lan = LanServer::new(18870);
        let url = format!("http://127.0.0.1:{}/src/live?u={}", lan.port(), pct_encode(&format!("http://127.0.0.1:{hport}/live/u/p/1.ts")));
        let resp = ureq::get(&url).call().unwrap();
        assert_eq!(resp.header("content-type"), Some("video/mp2t"));
        let mut got = vec![0u8; 188 * 25];
        resp.into_reader().read_exact(&mut got).unwrap(); // 25 packets = three upstream sessions in one response
        assert!(got.chunks(188).all(|p| p[0] == 0x47));
        assert_eq!(ureq::get(&format!("http://127.0.0.1:{}/src/live?u=ftp://x", lan.port())).call().err().map(|e| match e {
            ureq::Error::Status(c, _) => c, _ => 0 }), Some(400));
    }

    #[test]
    fn master_hls_rewrites_extensionless_variant_and_probe_rejects_html() {
        let host = Server::http("127.0.0.1:0").unwrap();
        let hport = host.server_addr().to_ip().unwrap().port();
        let big_video = vec![0x47u8; 128 * 1024];
        std::thread::spawn(move || for req in host.incoming_requests() {
            let path = req.url().to_string();
            let _ = match path.as_str() {
                "/master.m3u8" => req.respond(Response::from_string("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=8000000,RESOLUTION=1920x1080\n/variant/1080?tok=abc\n")),
                // Extensionless variant served as text/plain (common on signed CDNs).
                "/variant/1080?tok=abc" => req.respond(Response::from_string("#EXTM3U\n#EXTINF:4,\n/seg/1\n").with_header(header("Content-Type", "text/plain"))),
                "/seg/1" => req.respond(Response::from_data(big_video.clone()).with_header(header("Content-Type", "video/mp2t"))),
                "/html" => req.respond(Response::from_string("<html>blocked</html>").with_header(header("Content-Type", "text/html"))),
                _ => req.respond(Response::empty(404)),
            };
        });
        let lan = LanServer::new(18860);
        let base = format!("http://127.0.0.1:{}", lan.port());
        let master = ureq::get(&format!("{base}/src/play?u={}", pct_encode(&format!("http://127.0.0.1:{hport}/master.m3u8"))))
            .call().unwrap().into_string().unwrap();
        let variant_rel = master.lines().nth(2).unwrap();
        assert!(variant_rel.starts_with("/src/play?u="));
        let variant_body = ureq::get(&format!("{base}{variant_rel}")).call().unwrap().into_string().unwrap();
        assert!(variant_body.contains("#EXTM3U"), "variant should be rewritten as HLS: {variant_body}");
        let seg_rel = variant_body.lines().nth(2).unwrap();
        assert!(seg_rel.starts_with("/src/play?u="));

        // Probe: real HLS master reports 1080p + 8 Mbps; HTML error page is rejected.
        let p_ok = lan.probe_source(format!("http://127.0.0.1:{hport}/master.m3u8"), String::new(), 65536, 4000);
        assert!(p_ok.ok && p_ok.is_hls && p_ok.max_height == 1080 && p_ok.declared_bps == 8_000_000);
        let p_bad = lan.probe_source(format!("http://127.0.0.1:{hport}/html"), String::new(), 65536, 4000);
        assert!(!p_bad.ok);
    }
}
