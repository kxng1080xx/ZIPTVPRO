//! Xtream Codes HTTP client. Apps: blocking (ureq), Kotlin calls it on an IO dispatcher.
//! Samsung TV (WebAssembly): the same functions are async over the page's fetch (maybe_async).
//! Lessons carried over from v9:
//!  - big lists are downloaded one at a time and retried (providers/VPNs cut
//!    multi-MB bodies mid-download -> "terminated");
//!  - a list that still fails returns None so the caller can keep the old copy;
//!  - numbers arrive as strings OR numbers, so everything is read via Value.

use crate::CoreError;
use serde_json::Value;
#[cfg(not(target_arch = "wasm32"))]
use web_time::Duration;

pub struct Client {
    #[cfg(not(target_arch = "wasm32"))]
    agent: ureq::Agent,
    base: String,
    host: String,
    username: String,
    password: String,
}

impl Client {
    pub fn new(server_url: &str, username: &str, password: &str) -> Self {
        let mut host = server_url.trim().trim_end_matches('/').to_string();
        if !host.starts_with("http://") && !host.starts_with("https://") {
            host = format!("http://{host}");
        }
        #[cfg(not(target_arch = "wasm32"))]
        let agent = ureq::AgentBuilder::new()
            .timeout_connect(Duration::from_secs(15))
            // No bytes for 30 s = stalled: give up and retry (90 s x 3 tries looked frozen on the sync screen).
            .timeout_read(Duration::from_secs(30))
            .user_agent("VLC/3.0.20")
            .build();
        let base = format!(
            "{host}/player_api.php?username={}&password={}",
            urlencode(username),
            urlencode(password)
        );
        Self {
            #[cfg(not(target_arch = "wasm32"))]
            agent,
            base, host, username: username.to_string(), password: password.to_string(),
        }
    }
}

impl Client {
    pub fn host(&self) -> &str {
        &self.host
    }

    pub fn username(&self) -> &str {
        &self.username
    }

    pub fn password(&self) -> &str {
        &self.password
    }

    /// "http://host:port/live/user/pass" — stream URLs append "/<id>.<ext>".
    pub fn stream_base(&self, kind: &str) -> String {
        format!("{}/{kind}/{}/{}", self.host, urlencode(&self.username), urlencode(&self.password))
    }

}

#[maybe_async::maybe_async]
impl Client {
    pub async fn get_text(&self, url: &str) -> Result<String, CoreError> {
        self.get_text_with(url, &mut |_| {}).await
    }

    /// Like get_text, reporting bytes received (every 512 KB) so a long download visibly moves.
    pub async fn get_text_with(&self, url: &str, on_bytes: &mut dyn FnMut(u64)) -> Result<String, CoreError> {
        #[cfg(target_arch = "wasm32")]
        {
            let r = crate::web::http("GET", url, &[("User-Agent", "VLC/3.0.20")], None, 60_000).await
                .map_err(|message| CoreError::Network { message })?;
            if r.status >= 400 {
                return Err(CoreError::Network { message: format!("The server answered HTTP {}", r.status) });
            }
            on_bytes(r.body.len() as u64);
            return Ok(String::from_utf8(r.body).unwrap_or_else(|e| String::from_utf8_lossy(e.as_bytes()).into_owned()));
        }
        #[cfg(not(target_arch = "wasm32"))]
        {
            let resp = self.agent.get(url).call().map_err(|e| CoreError::Network { message: friendly(&e) })?;
            // Not into_string(): it refuses bodies over 10 MB, and live lists are bigger.
            let mut reader = resp.into_reader();
            let (mut body, mut chunk, mut told) = (Vec::new(), vec![0u8; 64 * 1024], 0usize);
            loop {
                let n = std::io::Read::read(&mut reader, &mut chunk)
                    .map_err(|_| CoreError::Network { message: "The server closed the connection mid-download".into() })?;
                if n == 0 { break; }
                body.extend_from_slice(&chunk[..n]);
                if body.len() - told >= 512 * 1024 { told = body.len(); on_bytes(told as u64); }
            }
            Ok(String::from_utf8(body).unwrap_or_else(|e| String::from_utf8_lossy(e.as_bytes()).into_owned()))
        }
    }

    /// Account check. Errors distinguish "can't reach" from "bad login".
    pub async fn account(&self) -> Result<Value, CoreError> {
        let text = self.get_text(&self.base).await?;
        let v: Value = serde_json::from_str(&text)
            .map_err(|_| CoreError::Auth { message: "Server did not return account data".into() })?;
        let auth = v.pointer("/user_info/auth").map(as_i64).unwrap_or(0);
        if auth != 1 {
            return Err(CoreError::Auth { message: "Invalid username or password".into() });
        }
        Ok(v)
    }

    /// One action, retried. None = still failing after retries (caller keeps old data).
    pub async fn action(&self, action: &str, extra: &str, on_retry: impl FnMut(u32, &str)) -> Option<Value> {
        self.action_with(action, extra, on_retry, &mut |_| {}).await
    }

    /// `action` that also reports bytes received.
    pub async fn action_with(&self, action: &str, extra: &str, on_retry: impl FnMut(u32, &str), on_bytes: &mut dyn FnMut(u64)) -> Option<Value> {
        self.fetch(action, extra, on_retry, on_bytes, &|t| serde_json::from_str(&t).ok()).await
    }

    /// A big list, mapped item by item: a whole list as Values takes ~10x its size in memory, which a TV doesn't have.
    pub async fn list<T>(&self, action: &str, on_retry: impl FnMut(u32, &str), on_bytes: &mut dyn FnMut(u64), item: &dyn Fn(&Value) -> T) -> Option<Vec<T>> {
        // Checked first, so a reply cut short is asked for again.
        let text = self.fetch(action, "", on_retry, on_bytes, &|t| serde_json::from_str::<serde::de::IgnoredAny>(&t).is_ok().then_some(t)).await?;
        map_list(&text, item).await
    }

    async fn fetch<R>(&self, action: &str, extra: &str, mut on_retry: impl FnMut(u32, &str), on_bytes: &mut dyn FnMut(u64), parse: &dyn Fn(String) -> Option<R>) -> Option<R> {
        let url = format!("{}&action={action}{extra}", self.base);
        for attempt in 1..=3u32 {
            // A non-JSON reply (HTML error page, "max connections reached", a
            // redirect to a notice video) is a FAILURE, not an empty list: treating
            // it as [] wiped the whole catalog when the account was busy.
            let result = self.get_text_with(&url, on_bytes).await.and_then(|text| {
                let bytes = text.len();
                parse(text).ok_or_else(|| CoreError::Network {
                    message: format!("provider returned non-JSON ({bytes} bytes)"),
                })
            });
            match result {
                Ok(v) => return Some(v),
                Err(e) => {
                    on_retry(attempt, &e.to_string());
                    if attempt < 3 {
                        #[cfg(not(target_arch = "wasm32"))]
                        std::thread::sleep(Duration::from_millis(1500 * attempt as u64));
                        // A block: maybe_async drops a #[cfg] that sits on a bare `.await` statement.
                        #[cfg(target_arch = "wasm32")]
                        { crate::web::sleep_ms(1500 * attempt).await; }
                    }
                }
            }
        }
        None
    }

    /// Cheap M3U check for "add playlist": reads only the first bytes of the link.
    pub async fn probe_m3u(&self, url: &str) -> Result<(), CoreError> {
        #[cfg(target_arch = "wasm32")]
        let head = {
            // fetch can't stop after 1 KB portably; ask for it (servers that honour Range send only that).
            let r = crate::web::http("GET", url, &[("Range", "bytes=0-1023")], None, 30_000).await
                .map_err(|message| CoreError::Network { message })?;
            if r.status >= 400 {
                return Err(CoreError::Network { message: format!("The server answered HTTP {}", r.status) });
            }
            r.body
        };
        #[cfg(not(target_arch = "wasm32"))]
        let head = {
            let resp = self.agent.get(url).call().map_err(|e| CoreError::Network { message: friendly(&e) })?;
            let mut head = [0u8; 1024];
            let n = std::io::Read::read(&mut resp.into_reader(), &mut head).unwrap_or(0);
            head[..n].to_vec()
        };
        let text = String::from_utf8_lossy(&head[..head.len().min(1024)]);
        if text.trim_start_matches('\u{feff}').trim_start().starts_with("#EXT") {
            Ok(())
        } else {
            Err(CoreError::Auth { message: "That link isn't an M3U playlist".into() })
        }
    }

    pub async fn get_json(&self, url: &str) -> Option<Value> {
        self.get_text(url).await.ok().and_then(|t| serde_json::from_str(&t).ok())
    }
}

#[cfg(not(target_arch = "wasm32"))]
/// User-facing text for an HTTP failure. Never includes the URL: Xtream URLs carry
/// the username and password, and ureq's Display put them on screen.
pub fn friendly(e: &ureq::Error) -> String {
    match e {
        ureq::Error::Status(code, _) => format!("The server answered HTTP {code}"),
        ureq::Error::Transport(t) => match t.kind() {
            ureq::ErrorKind::Dns => "Server not found (check the address)".into(),
            ureq::ErrorKind::ConnectionFailed => "Couldn't connect to the server".into(),
            ureq::ErrorKind::Io => "The server or your network reset the connection (try a VPN)".into(),
            ureq::ErrorKind::TooManyRedirects => "The server keeps redirecting".into(),
            ureq::ErrorKind::BadStatus | ureq::ErrorKind::BadHeader => "The server sent an invalid reply".into(),
            _ => "Network problem".into(),
        },
    }
}

pub fn urlencode(s: &str) -> String {
    let mut out = String::new();
    for b in s.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => out.push(b as char),
            _ => out.push_str(&format!("%{b:02X}")),
        }
    }
    out
}

/// None = not JSON; JSON that isn't an array = no items. On the TV everything shares one thread: it pauses often,
/// so the app's other questions are answered in between.
#[maybe_async::maybe_async]
pub async fn map_list<T>(text: &str, item: &dyn Fn(&Value) -> T) -> Option<Vec<T>> {
    let Some(mut rest) = text.trim_start().strip_prefix('[') else {
        return serde_json::from_str::<serde::de::IgnoredAny>(text).ok().map(|_| vec![]);
    };
    let mut out = vec![];
    rest = rest.trim_start();
    while !rest.starts_with(']') {
        let mut values = serde_json::Deserializer::from_str(rest).into_iter::<Value>();
        out.push(item(&values.next()?.ok()?));
        rest = rest[values.byte_offset()..].trim_start();
        match rest.strip_prefix(',') {
            Some(r) => rest = r.trim_start(),
            None if !rest.starts_with(']') => return None,
            None => {}
        }
        #[cfg(target_arch = "wasm32")]
        { if out.len() % 1000 == 0 { crate::web::sleep_ms(0).await; } }
    }
    rest[1..].trim().is_empty().then_some(out)
}

pub fn as_str(v: &Value) -> String {
    match v {
        Value::String(s) => s.clone(),
        Value::Number(n) => n.to_string(),
        Value::Bool(b) => b.to_string(),
        _ => String::new(),
    }
}

pub fn as_i64(v: &Value) -> i64 {
    match v {
        Value::Number(n) => n.as_i64().or_else(|| n.as_f64().map(|f| f as i64)).unwrap_or(0),
        Value::String(s) => s.trim().parse::<f64>().map(|f| f as i64).unwrap_or(0),
        Value::Bool(b) => *b as i64,
        _ => 0,
    }
}

pub fn field(v: &Value, key: &str) -> String {
    v.get(key).map(as_str).unwrap_or_default()
}

pub fn opt_field(v: &Value, key: &str) -> Option<String> {
    let s = field(v, key);
    if s.trim().is_empty() { None } else { Some(s) }
}
