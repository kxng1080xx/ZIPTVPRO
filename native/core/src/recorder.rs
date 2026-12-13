//! DVR: records a live stream straight to a .ts file on a background thread.
//! Same on every device (no ffmpeg needed: Xtream live is already MPEG-TS).
//! Providers that drop connections mid-stream get reconnected and the file is
//! appended to, until the end time or stop(). Index kept in recordings.json.
//! Schedules survive a restart: their stream URLs sit in schedules.json (kept out of Recording, which the UI
//! shows), and a recording that's still due when the app opens again carries on, appending to its file.
//! ponytail: the app has to be running at the scheduled time; no OS alarm wakes it.

use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::io::{Read, Write};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum RecordingStatus {
    Scheduled,
    Recording,
    Done,
    Failed,
}

#[derive(uniffi::Record, Clone, Debug, Serialize, Deserialize)]
pub struct Recording {
    pub id: String,
    pub title: String,
    pub channel: String,
    pub path: String,
    /// Unix seconds.
    pub start: i64,
    pub end: i64,
    pub bytes: u64,
    pub status: RecordingStatus,
    /// Why it failed (or stopped early), for the Recordings row. Never contains the stream URL.
    #[serde(default)]
    pub error: Option<String>,
}

#[derive(uniffi::Object)]
pub struct Recorder {
    dir: String,
    list: Arc<Mutex<Vec<Recording>>>,
    stops: Mutex<HashMap<String, Arc<AtomicBool>>>,
    /// id -> stream URL for recordings not finished yet (schedules.json).
    urls: Arc<Mutex<HashMap<String, String>>>,
}

fn now() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or(0)
}

#[uniffi::export]
impl Recorder {
    /// `dir`: where .ts files and recordings.json live.
    #[uniffi::constructor]
    pub fn new(dir: String) -> Arc<Self> {
        let _ = std::fs::create_dir_all(&dir);
        let mut list: Vec<Recording> = std::fs::read(format!("{dir}/recordings.json"))
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default();
        let urls: HashMap<String, String> = std::fs::read(format!("{dir}/schedules.json"))
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default();
        // Anything "in progress" from a previous run was cut off by the app closing: what's still due carries on
        // (appending to the same file); the rest is closed out.
        let mut resume = vec![];
        for r in list.iter_mut() {
            if matches!(r.status, RecordingStatus::Recording | RecordingStatus::Scheduled) {
                if let Some(u) = urls.get(&r.id).filter(|_| r.end > now()) {
                    resume.push((r.id.clone(), u.clone(), r.path.clone(), r.start, r.end));
                    continue;
                }
                r.status = if r.bytes > 0 { RecordingStatus::Done } else { RecordingStatus::Failed };
                if r.bytes == 0 {
                    r.error = Some("The app was closed before it started".into());
                }
            }
        }
        let urls = urls.into_iter().filter(|(id, _)| resume.iter().any(|r| &r.0 == id)).collect();
        let me = Arc::new(Self {
            dir, list: Arc::new(Mutex::new(list)), stops: Mutex::new(HashMap::new()), urls: Arc::new(Mutex::new(urls)),
        });
        save_urls(&me.urls, &me.dir);
        for (id, url, path, start, end) in resume {
            me.spawn(id, url, path, start, end);
        }
        me
    }

    /// Records `url` from `start` (unix s; past/now = immediately) until `end`. Returns the id.
    pub fn record(&self, url: String, title: String, channel: String, start: i64, end: i64) -> String {
        let id = format!("{}-{}", start.max(now()), self.list.lock().unwrap().len());
        let safe: String = title.chars().map(|c| if c.is_alphanumeric() || c == ' ' || c == '-' { c } else { '_' }).collect();
        let path = format!("{}/{} - {}.ts", self.dir, safe.trim(), id);
        let rec = Recording {
            id: id.clone(), title, channel, path: path.clone(), start, end, bytes: 0, error: None,
            status: if start > now() { RecordingStatus::Scheduled } else { RecordingStatus::Recording },
        };
        self.list.lock().unwrap().insert(0, rec);
        self.save();
        self.urls.lock().unwrap().insert(id.clone(), url.clone());
        save_urls(&self.urls, &self.dir);
        self.spawn(id.clone(), url, path, start, end);
        id
    }

    pub fn stop(&self, id: String) {
        if let Some(s) = self.stops.lock().unwrap().get(&id) {
            s.store(true, Ordering::Relaxed);
        }
    }

    /// Newest first.
    pub fn list(&self) -> Vec<Recording> {
        self.list.lock().unwrap().clone()
    }

    pub fn delete(&self, id: String) {
        self.stop(id.clone());
        let removed = {
            let mut l = self.list.lock().unwrap();
            let pos = l.iter().position(|r| r.id == id);
            pos.map(|i| l.remove(i))
        };
        if let Some(r) = removed {
            let _ = std::fs::remove_file(&r.path);
        }
        self.save();
    }
}

impl Recorder {
    fn save(&self) {
        save(&self.list, &self.dir);
    }

    /// Waits for `start`, then records until `end` or stop(); forgets the URL once it's over.
    fn spawn(&self, id: String, url: String, path: String, start: i64, end: i64) {
        let stop = Arc::new(AtomicBool::new(false));
        self.stops.lock().unwrap().insert(id.clone(), stop.clone());
        let (list, urls, dir) = (self.list.clone(), self.urls.clone(), self.dir.clone());
        std::thread::spawn(move || {
            while now() < start && !stop.load(Ordering::Relaxed) {
                std::thread::sleep(Duration::from_secs(1));
            }
            set_status(&list, &dir, &id, RecordingStatus::Recording, None);
            let (bytes, err) = capture(&url, &path, end, &stop, |b| set_status(&list, &dir, &id, RecordingStatus::Recording, Some(b)));
            if let Some(r) = list.lock().unwrap().iter_mut().find(|r| r.id == id) {
                r.error = err;
            }
            set_status(&list, &dir, &id, if bytes > 0 { RecordingStatus::Done } else { RecordingStatus::Failed }, Some(bytes));
            urls.lock().unwrap().remove(&id);
            save_urls(&urls, &dir);
        });
    }
}

/// Holds provider logins (they're in the URLs), like the playlist file next to it: app data only.
fn save_urls(urls: &Mutex<HashMap<String, String>>, dir: &str) {
    if let Ok(b) = serde_json::to_vec(&*urls.lock().unwrap()) {
        let _ = std::fs::write(format!("{dir}/schedules.json"), b);
    }
}

fn save(list: &Mutex<Vec<Recording>>, dir: &str) {
    if let Ok(b) = serde_json::to_vec(&*list.lock().unwrap()) {
        let _ = std::fs::write(format!("{dir}/recordings.json"), b);
    }
}

fn set_status(list: &Mutex<Vec<Recording>>, dir: &str, id: &str, status: RecordingStatus, bytes: Option<u64>) {
    {
        let mut l = list.lock().unwrap();
        if let Some(r) = l.iter_mut().find(|r| r.id == id) {
            r.status = status;
            if let Some(b) = bytes {
                r.bytes = b;
            }
        }
    }
    // Progress updates every ~4 MB would rewrite the index constantly; only persist state changes.
    if bytes.is_none() || status != RecordingStatus::Recording {
        save(list, dir);
    }
}

/// Copies the stream into `path` until `end` or `stop`; reconnects (appending) when the
/// provider drops the connection. Returns bytes written and, when it ended early, why.
fn capture(url: &str, path: &str, end: i64, stop: &AtomicBool, progress: impl Fn(u64)) -> (u64, Option<String>) {
    let agent = ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(15))
        .timeout_read(Duration::from_secs(20))
        .user_agent("VLC/3.0.20")
        .build();
    let mut file = match std::fs::OpenOptions::new().create(true).append(true).open(path) {
        Ok(f) => f,
        Err(e) => return (0, Some(format!("Couldn't create the file: {e}"))),
    };
    let mut last_err: Option<String> = None;
    // A recording resumed after a restart appends: its size counts what's already in the file.
    let mut total = file.metadata().map(|m| m.len()).unwrap_or(0);
    let mut last_report = total;
    let mut failures = 0;
    let mut buf = vec![0u8; 64 * 1024];
    while now() < end && !stop.load(Ordering::Relaxed) && failures < 30 {
        let resp = match agent.get(url).call() {
            Ok(r) => r,
            Err(e) => {
                last_err = Some(describe(&e));
                failures += 1;
                std::thread::sleep(Duration::from_secs(2));
                continue;
            }
        };
        let mut reader = resp.into_reader();
        loop {
            if now() >= end || stop.load(Ordering::Relaxed) {
                break;
            }
            match reader.read(&mut buf) {
                Ok(0) | Err(_) => {
                    last_err = Some("The provider kept dropping the stream".into());
                    failures += 1;
                    break; // reconnect
                }
                Ok(n) => {
                    if let Err(e) = file.write_all(&buf[..n]) {
                        return (total, Some(format!("Couldn't write the file (disk full?): {e}")));
                    }
                    total += n as u64;
                    failures = 0;
                    if total - last_report > 4 << 20 {
                        last_report = total;
                        progress(total);
                    }
                }
            }
        }
    }
    let _ = file.flush();
    let stopped = stop.load(Ordering::Relaxed);
    let why = if stopped {
        Some("Stopped".into())
    } else if total > 0 && failures < 30 {
        None // ran to the end
    } else {
        last_err.or_else(|| Some("No data from the provider".into()))
    };
    (total, why)
}

/// ureq errors carry the full URL (with the login in it), so only the cause is kept.
fn describe(e: &ureq::Error) -> String {
    match e {
        ureq::Error::Status(401 | 403, _) => {
            "The provider refused the connection (your plan may allow only one stream at a time)".into()
        }
        ureq::Error::Status(code, _) => format!("The provider answered HTTP {code}"),
        ureq::Error::Transport(t) => format!("Couldn't reach the provider ({})", t.kind()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpListener;

    #[test]
    fn records_until_end_and_lists_done() {
        // Tiny local "provider" that sends 3 chunks then closes (forcing a reconnect).
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        std::thread::spawn(move || {
            for mut s in listener.incoming().flatten().take(2) {
                let mut req = [0u8; 1024];
                let _ = s.read(&mut req);
                let _ = s.write_all(b"HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\n\r\n");
                for _ in 0..3 {
                    let _ = s.write_all(&[0x47u8; 188]);
                }
            }
        });
        let dir = std::env::temp_dir().join(format!("ziptv-rec-{}", std::process::id())).to_string_lossy().to_string();
        let r = Recorder::new(dir.clone());
        let id = r.record(format!("http://127.0.0.1:{port}/live.ts"), "News".into(), "CNN".into(), 0, now() + 3);
        std::thread::sleep(Duration::from_secs(5));
        let rec = r.list().into_iter().find(|x| x.id == id).unwrap();
        assert_eq!(rec.status, RecordingStatus::Done);
        assert!(std::fs::metadata(&rec.path).unwrap().len() >= 188 * 3);
        r.delete(id);
        assert!(r.list().is_empty());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn schedules_survive_a_restart_and_resume_appending() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        std::thread::spawn(move || {
            for mut s in listener.incoming().flatten() {
                let mut req = [0u8; 1024];
                let _ = s.read(&mut req);
                let _ = s.write_all(b"HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\n\r\n");
                let _ = s.write_all(&[0x47u8; 188 * 2]);
            }
        });
        let dir = std::env::temp_dir().join(format!("ziptv-rec-resume-{}", std::process::id())).to_string_lossy().to_string();
        let _ = std::fs::remove_dir_all(&dir);
        let url = format!("http://127.0.0.1:{port}/live.ts");
        // Scheduled for later, then the app closes: the next run still has it scheduled.
        let later = Recorder::new(dir.clone()).record(url.clone(), "Late".into(), "BBC".into(), now() + 3600, now() + 7200);
        let reopened = Recorder::new(dir.clone());
        assert_eq!(reopened.list().iter().find(|x| x.id == later).unwrap().status, RecordingStatus::Scheduled);
        reopened.delete(later);
        let _ = std::fs::remove_dir_all(&dir);
        // Cut off mid-recording (188 bytes on disk), reopened before its end: carries on in the same file.
        // Its own folder: the deleted schedule's thread still rewrites the first folder's index as it winds down.
        let dir = format!("{dir}-cut");
        let _ = std::fs::create_dir_all(&dir);
        let path = format!("{dir}/News - cut.ts");
        std::fs::write(&path, [0x47u8; 188]).unwrap();
        let rec = Recording {
            id: "cut".into(), title: "News".into(), channel: "CNN".into(), path: path.clone(), start: 0, end: now() + 3,
            bytes: 188, status: RecordingStatus::Recording, error: None,
        };
        std::fs::write(format!("{dir}/recordings.json"), serde_json::to_vec(&vec![rec]).unwrap()).unwrap();
        std::fs::write(format!("{dir}/schedules.json"), serde_json::to_vec(&HashMap::from([("cut".to_string(), url)])).unwrap()).unwrap();
        let r = Recorder::new(dir.clone());
        std::thread::sleep(Duration::from_secs(5));
        let done = r.list().into_iter().find(|x| x.id == "cut").unwrap();
        assert_eq!(done.status, RecordingStatus::Done);
        let size = std::fs::metadata(&path).unwrap().len();
        assert!(size > 188 && done.bytes == size, "file {size}, listed {}", done.bytes);
        assert!(!std::fs::read_to_string(format!("{dir}/schedules.json")).unwrap().contains("cut"), "finished: URL forgotten");
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn refused_stream_fails_with_a_reason_but_no_login() {
        // One-stream plan: the provider refuses the second connection with 403.
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        std::thread::spawn(move || {
            for mut s in listener.incoming().flatten() {
                let mut req = [0u8; 1024];
                let _ = s.read(&mut req);
                let _ = s.write_all(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n");
            }
        });
        let dir = std::env::temp_dir().join(format!("ziptv-rec-fail-{}", std::process::id())).to_string_lossy().to_string();
        let r = Recorder::new(dir.clone());
        let id = r.record(format!("http://127.0.0.1:{port}/live/secretuser/secretpass/1.ts"), "News".into(), "CNN".into(), 0, now() + 3);
        std::thread::sleep(Duration::from_secs(6));
        let rec = r.list().into_iter().find(|x| x.id == id).unwrap();
        assert_eq!(rec.status, RecordingStatus::Failed);
        let why = rec.error.unwrap();
        assert!(why.contains("refused"), "{why}");
        assert!(!why.contains("secret"), "{why}");
        let _ = std::fs::remove_dir_all(dir);
    }
}
