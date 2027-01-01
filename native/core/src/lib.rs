//! ZIPTV v10 core: everything that isn't UI or video decoding.
//! Exposed to Kotlin (Android phone/TV + desktop) via uniffi; one Provider per playlist.

mod cloud;
mod epg;
mod fsx;
mod m3u;
mod names;
mod tmdb;
mod user;
mod xtream;
// Sockets, local files and the system WebView: apps only, not the Samsung TV (WebAssembly) build.
#[cfg(not(target_arch = "wasm32"))] mod adblock;
#[cfg(not(target_arch = "wasm32"))] mod v9;
#[cfg(not(target_arch = "wasm32"))] mod stream;
#[cfg(not(target_arch = "wasm32"))] mod lan;
#[cfg(not(target_arch = "wasm32"))] mod dlna;
#[cfg(not(target_arch = "wasm32"))] mod cast;
#[cfg(not(target_arch = "wasm32"))] mod chromecast;
#[cfg(not(target_arch = "wasm32"))] mod recorder;
#[cfg(not(target_arch = "wasm32"))] mod update;
#[cfg(target_arch = "wasm32")] mod web;
#[cfg(target_arch = "wasm32")] mod web_gen;

#[cfg(not(target_arch = "wasm32"))] pub use cast::{CastDevice, CastStatus, Caster};
#[cfg(not(target_arch = "wasm32"))] pub use lan::LanServer;
#[cfg(not(target_arch = "wasm32"))] pub use stream::SourceProbe;
#[cfg(not(target_arch = "wasm32"))] pub use recorder::{Recorder, Recording, RecordingStatus};
#[cfg(not(target_arch = "wasm32"))] pub use update::{check_update, UpdateInfo};
pub use cloud::{Cloud, CloudPlaylist, DeviceState, PairedDevice, VpnConfig, WatchContent, WatchState};
pub use tmdb::{CastMember, Meta, RelatedTitle, Tmdb};
pub use user::{Reminder, UserStore, WatchProgress};

use epg::KeyIndex;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::HashMap;
use std::sync::{Arc, RwLock};
use web_time::{Duration, Instant};
use xtream::{as_i64, field, opt_field, Client};

#[cfg(not(target_arch = "wasm32"))]
uniffi::setup_scaffolding!();

#[derive(Debug, thiserror::Error)]
#[cfg_attr(not(target_arch = "wasm32"), derive(uniffi::Error), uniffi(flat_error))] // Kotlin: CoreException.Network etc., .message = the text below
pub enum CoreError {
    #[error("{message}")]
    Network { message: String },
    #[error("{message}")]
    Auth { message: String },
    #[error("{message}")]
    Storage { message: String },
}

#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug, Serialize, Deserialize)]
#[cfg_attr(not(target_arch = "wasm32"), derive(uniffi::Enum))]
pub enum ContentKind {
    Live,
    Movie,
    Series,
}

#[derive(Clone, Debug, serde::Serialize, serde::Deserialize)]
#[cfg_attr(not(target_arch = "wasm32"), derive(uniffi::Record))]
pub struct AccountInfo {
    pub status: String,
    /// Unix seconds; None = no expiry.
    pub expires_at: Option<i64>,
    pub max_connections: u32,
    pub active_connections: u32,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[cfg_attr(not(target_arch = "wasm32"), derive(uniffi::Record))]
pub struct Category {
    pub id: String,
    pub name: String,
    pub kind: ContentKind,
    pub count: u32,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[cfg_attr(not(target_arch = "wasm32"), derive(uniffi::Record))]
pub struct Channel {
    pub stream_id: String,
    /// Display name with provider junk stripped ("US: CNN HD" -> "CNN HD").
    pub name: String,
    pub raw_name: String,
    pub category_id: String,
    pub logo: Option<String>,
    /// iptv-org logo, used when the provider's `logo` link is dead (404, bad SSL…).
    #[serde(default)]
    pub alt_logo: Option<String>,
    pub epg_id: Option<String>,
    pub archive_days: u32,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[cfg_attr(not(target_arch = "wasm32"), derive(uniffi::Record))]
pub struct Movie {
    pub stream_id: String,
    pub name: String,
    pub category_id: String,
    pub poster: Option<String>,
    pub rating: f32,
    pub year: Option<String>,
    pub extension: Option<String>,
    /// Unix seconds the provider added it (0 = unknown). Drives "Recently added".
    #[serde(default)]
    pub added: i64,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[cfg_attr(not(target_arch = "wasm32"), derive(uniffi::Record))]
pub struct Series {
    pub series_id: String,
    pub name: String,
    pub category_id: String,
    pub cover: Option<String>,
    pub rating: f32,
    pub year: Option<String>,
    #[serde(default)]
    pub added: i64,
}

#[derive(Clone, Debug, serde::Serialize, serde::Deserialize)]
#[cfg_attr(not(target_arch = "wasm32"), derive(uniffi::Record))]
pub struct Programme {
    pub title: String,
    pub description: String,
    pub start: i64,
    pub end: i64,
}

#[derive(Clone, Debug, serde::Serialize, serde::Deserialize)]
#[cfg_attr(not(target_arch = "wasm32"), derive(uniffi::Record))]
pub struct Episode {
    pub id: String,
    pub season: u32,
    pub number: u32,
    pub title: String,
    pub plot: String,
    pub image: Option<String>,
    pub extension: Option<String>,
    /// Runtime in seconds (0 = unknown).
    pub duration_secs: u32,
}

#[derive(Clone, Debug, serde::Serialize, serde::Deserialize)]
#[cfg_attr(not(target_arch = "wasm32"), derive(uniffi::Record))]
pub struct SyncSummary {
    pub live: u32,
    pub movies: u32,
    pub series: u32,
    /// Lists that failed after retries (their previous copy was kept).
    pub skipped: Vec<String>,
}

#[derive(Clone, Debug, serde::Serialize, serde::Deserialize)]
#[cfg_attr(not(target_arch = "wasm32"), derive(uniffi::Record))]
pub struct SearchResults {
    pub channels: Vec<Channel>,
    pub movies: Vec<Movie>,
    pub series: Vec<Series>,
}

#[cfg_attr(not(target_arch = "wasm32"), uniffi::export(callback_interface))]
pub trait SyncListener: Send + Sync {
    fn on_progress(&self, message: String);
}

#[derive(Default, Serialize, Deserialize)]
struct Catalog {
    /// "server|username" the lists belong to; a failed list is only kept when it matches.
    synced_for: String,
    categories: Vec<Category>,
    channels: Vec<Channel>,
    movies: Vec<Movie>,
    series: Vec<Series>,
    /// M3U playlists: stream id -> the entry's own URL.
    #[serde(default)]
    urls: HashMap<String, String>,
}

#[cfg_attr(not(target_arch = "wasm32"), derive(uniffi::Object))]
pub struct Provider {
    client: Client,
    /// Plain M3U playlist URL (a playlist saved with an empty username); None = Xtream.
    m3u: Option<String>,
    owner: String,
    catalog: RwLock<Catalog>,
    logos: RwLock<Option<KeyIndex>>,
    ext_epg: RwLock<Option<(Instant, Arc<KeyIndex>)>>,
    epg_cache: RwLock<HashMap<String, (Instant, Vec<Programme>)>>,
}

#[maybe_async::maybe_async]
#[cfg_attr(not(target_arch = "wasm32"), uniffi::export)]
impl Provider {
    #[cfg_attr(not(target_arch = "wasm32"), uniffi::constructor)]
    pub fn new(server_url: String, username: String, password: String) -> Arc<Self> {
        let client = Client::new(&server_url, &username, &password);
        let m3u = username.trim().is_empty().then(|| server_url.trim().to_string());
        let owner = match &m3u {
            Some(url) => format!("m3u|{url}"),
            None => format!("{}|{}", client.host(), username),
        };
        Arc::new(Self {
            client,
            m3u,
            owner,
            catalog: RwLock::new(Catalog::default()),
            logos: RwLock::new(None),
            ext_epg: RwLock::new(None),
            epg_cache: RwLock::new(HashMap::new()),
        })
    }

    /// Checks the login. Network failures and bad credentials are separate errors.
    pub async fn login(&self) -> Result<AccountInfo, CoreError> {
        if let Some(url) = &self.m3u {
            self.client.probe_m3u(url).await?;
            return Ok(AccountInfo { status: "Active".into(), expires_at: None, max_connections: 0, active_connections: 0 });
        }
        let v = self.client.account().await?;
        let u = v.get("user_info").cloned().unwrap_or(Value::Null);
        let exp = u.get("exp_date").map(as_i64).filter(|&t| t > 0);
        Ok(AccountInfo {
            status: field(&u, "status"),
            expires_at: exp,
            max_connections: u.get("max_connections").map(as_i64).unwrap_or(0) as u32,
            active_connections: u.get("active_cons").map(as_i64).unwrap_or(0) as u32,
        })
    }

    /// The bundled iptv-org logo index (public/channel-logos.json). Used to fill
    /// channels that have no provider logo.
    pub fn set_logo_index(&self, json: String) -> Result<(), CoreError> {
        let idx: KeyIndex = serde_json::from_str(&json).map_err(|e| CoreError::Storage { message: e.to_string() })?;
        *self.logos.write().unwrap() = Some(idx);
        Ok(())
    }

    /// The provider's categories (live, movies, series; counts 0) without the big lists: picked before a
    /// new playlist is added. Plain M3U playlists have none here.
    pub async fn fetch_categories(&self) -> Result<Vec<Category>, CoreError> {
        if self.m3u.is_some() { return Ok(vec![]); }
        let mut out = vec![];
        for (action, kind) in [("get_live_categories", ContentKind::Live), ("get_vod_categories", ContentKind::Movie), ("get_series_categories", ContentKind::Series)] {
            out.extend(self.client.list(action, |_, _| {}, &mut |_| {}, &|c| parse_category(c, kind)).await
                .ok_or_else(|| CoreError::Network { message: "Couldn't load the categories".into() })?);
        }
        Ok(out)
    }

    /// Downloads the whole catalog, one big list at a time, each retried 3x.
    /// A list that still fails keeps its previous copy (same playlist only).
    pub async fn sync(&self, listener: Box<dyn SyncListener>) -> Result<SyncSummary, CoreError> {
        let say = |m: &str| listener.on_progress(m.to_string());
        if let Some(url) = &self.m3u {
            return self.sync_m3u(url, &say).await;
        }
        let retry = |label: &str, n: u32, err: &str| say(&format!("Retrying {label} ({n}/3): {err}"));
        let size = |label: &str, b: u64| say(&format!("{label} ({:.1} MB)", b as f64 / 1_048_576.0));
        // Item by item: only the finished rows are kept, never the whole reply.
        say("Live categories");
        let live_cats = self.client.list("get_live_categories", |n, err| retry("Live categories", n, err), &mut |b| size("Live categories", b), &|v| parse_category(v, ContentKind::Live)).await;
        say("Live channels");
        let live = self.client.list("get_live_streams", |n, err| retry("Live channels", n, err), &mut |b| size("Live channels", b), &|v| parse_channel(v, self.logos.read().unwrap().as_ref())).await;
        say("Movie categories");
        let vod_cats = self.client.list("get_vod_categories", |n, err| retry("Movie categories", n, err), &mut |b| size("Movie categories", b), &|v| parse_category(v, ContentKind::Movie)).await;
        say("Movies");
        let vod = self.client.list("get_vod_streams", |n, err| retry("Movies", n, err), &mut |b| size("Movies", b), &parse_movie).await;
        say("Series categories");
        let ser_cats = self.client.list("get_series_categories", |n, err| retry("Series categories", n, err), &mut |b| size("Series categories", b), &|v| parse_category(v, ContentKind::Series)).await;
        say("Series");
        let ser = self.client.list("get_series", |n, err| retry("Series", n, err), &mut |b| size("Series", b), &parse_one_series).await;
        let skipped: Vec<String> = [
            ("get_live_categories", live_cats.is_none()), ("get_live_streams", live.is_none()),
            ("get_vod_categories", vod_cats.is_none()), ("get_vod_streams", vod.is_none()),
            ("get_series_categories", ser_cats.is_none()), ("get_series", ser.is_none()),
        ].into_iter().filter(|(_, failed)| *failed).map(|(a, _)| a.to_string()).collect();
        if skipped.len() == 6 {
            return Err(CoreError::Network {
                message: "The provider closed every download. Check your connection or VPN.".into(),
            });
        }

        say("Saving");
        let mut cat = self.catalog.write().unwrap();
        let same = cat.synced_for == self.owner;

        if let Some(v) = live {
            cat.channels = v;
        } else if !same {
            cat.channels.clear();
        }
        if let Some(v) = vod {
            cat.movies = v;
        } else if !same {
            cat.movies.clear();
        }
        if let Some(v) = ser {
            cat.series = v;
        } else if !same {
            cat.series.clear();
        }

        let old = std::mem::take(&mut cat.categories);
        let mut cats = vec![];
        for (kind, v) in [(ContentKind::Live, live_cats), (ContentKind::Movie, vod_cats), (ContentKind::Series, ser_cats)] {
            match v {
                Some(v) => cats.extend(v),
                None if same => cats.extend(old.iter().filter(|c| c.kind == kind).cloned()),
                None => {}
            }
        }
        count_categories(&mut cats, &cat);
        cat.categories = cats;
        cat.synced_for = self.owner.clone();

        Ok(SyncSummary {
            live: cat.channels.len() as u32,
            movies: cat.movies.len() as u32,
            series: cat.series.len() as u32,
            skipped,
        })
    }

    /// Persist the catalog so the next launch shows content instantly.
    pub fn save(&self, path: String) -> Result<(), CoreError> {
        let cat = self.catalog.read().unwrap();
        let bytes = serde_json::to_vec(&*cat).map_err(|e| CoreError::Storage { message: e.to_string() })?;
        crate::fsx::write(&path, bytes).map_err(|e| CoreError::Storage { message: e.to_string() })
    }

    /// Returns false when there is no cache, or it belongs to another playlist.
    pub fn load(&self, path: String) -> bool {
        let Ok(bytes) = crate::fsx::read(&path) else { return false };
        let Ok(cat) = serde_json::from_slice::<Catalog>(&bytes) else { return false };
        if cat.synced_for != self.owner {
            return false;
        }
        *self.catalog.write().unwrap() = cat;
        true
    }

    pub fn categories(&self, kind: ContentKind) -> Vec<Category> {
        self.catalog.read().unwrap().categories.iter().filter(|c| c.kind == kind).cloned().collect()
    }

    /// None = every channel.
    pub fn channels(&self, category_id: Option<String>) -> Vec<Channel> {
        let cat = self.catalog.read().unwrap();
        match category_id {
            Some(id) => uniq(cat.channels.iter().filter(|c| c.category_id == id), |c| &c.stream_id),
            None => uniq(cat.channels.iter(), |c| &c.stream_id),
        }
    }

    pub fn movies(&self, category_id: Option<String>) -> Vec<Movie> {
        let cat = self.catalog.read().unwrap();
        match category_id {
            Some(id) => uniq(cat.movies.iter().filter(|m| m.category_id == id), |m| &m.stream_id),
            None => uniq(cat.movies.iter(), |m| &m.stream_id),
        }
    }

    pub fn series(&self, category_id: Option<String>) -> Vec<Series> {
        let cat = self.catalog.read().unwrap();
        match category_id {
            Some(id) => uniq(cat.series.iter().filter(|s| s.category_id == id), |s| &s.series_id),
            None => uniq(cat.series.iter(), |s| &s.series_id),
        }
    }

    /// Case/accent-insensitive substring search; best matches (prefix) first.
    pub fn search(&self, query: String, limit: u32) -> SearchResults {
        let q = fold(&query);
        let cat = self.catalog.read().unwrap();
        if q.len() < 2 {
            return SearchResults { channels: vec![], movies: vec![], series: vec![] };
        }
        let lim = limit as usize;
        SearchResults {
            channels: uniq(ranked(&cat.channels, &q, lim, |c| &c.name).iter(), |c| &c.stream_id),
            movies: uniq(ranked(&cat.movies, &q, lim, |m| &m.name).iter(), |m| &m.stream_id),
            series: uniq(ranked(&cat.series, &q, lim, |s| &s.name).iter(), |s| &s.series_id),
        }
    }

    pub fn live_url(&self, stream_id: String) -> String {
        if let Some(u) = self.catalog.read().unwrap().urls.get(&stream_id) {
            return u.clone();
        }
        format!("{}/{}.ts", self.client.stream_base("live"), stream_id)
    }

    pub fn movie_url(&self, stream_id: String, extension: Option<String>) -> String {
        if let Some(u) = self.catalog.read().unwrap().urls.get(&stream_id) {
            return u.clone();
        }
        let ext = extension.filter(|e| !e.is_empty()).unwrap_or_else(|| "mp4".into());
        format!("{}/{}.{}", self.client.stream_base("movie"), stream_id, ext)
    }

    /// Catch-up (timeshift) for a past programme. start = unix seconds, duration in minutes.
    /// v9's client build left out `stream=`, which broke catch-up on the APK.
    pub fn catchup_url(&self, stream_id: String, start: i64, duration_min: u32) -> String {
        format!(
            "{}/streaming/timeshift.php?username={}&password={}&stream={}&start={}&duration={}",
            self.client.host(),
            xtream::urlencode(self.client.username()),
            xtream::urlencode(self.client.password()),
            xtream::urlencode(&stream_id),
            xtream::urlencode(&catchup_start(start)),
            duration_min.max(1)
        )
    }

    /// Channels for the given ids, in that order (favorites, recently watched).
    pub fn channels_by_ids(&self, ids: Vec<String>) -> Vec<Channel> {
        let cat = self.catalog.read().unwrap();
        let by: HashMap<&str, &Channel> = cat.channels.iter().map(|c| (c.stream_id.as_str(), c)).collect();
        uniq(ids.iter().filter_map(|id| by.get(id.as_str()).copied()), |c| &c.stream_id)
    }

    pub fn movies_by_ids(&self, ids: Vec<String>) -> Vec<Movie> {
        let cat = self.catalog.read().unwrap();
        let by: HashMap<&str, &Movie> = cat.movies.iter().map(|m| (m.stream_id.as_str(), m)).collect();
        uniq(ids.iter().filter_map(|id| by.get(id.as_str()).copied()), |m| &m.stream_id)
    }

    /// TMDB's related titles (collection + recommendations, Meta.related) that this playlist has, in that
    /// order. Matched on the cleaned title (letters/digits only) and, when both sides have one, the year.
    pub fn similar_movies(&self, related: Vec<tmdb::RelatedTitle>, exclude_id: String) -> Vec<Movie> {
        let cat = self.catalog.read().unwrap();
        let mut by: HashMap<String, Vec<(&Movie, Option<String>)>> = HashMap::new();
        for m in &cat.movies {
            let (t, y) = tmdb::clean_title(&m.name);
            by.entry(match_key(&t)).or_default().push((m, m.year.clone().filter(|y| !y.is_empty()).or(y)));
        }
        let mut seen = std::collections::HashSet::new();
        seen.insert(exclude_id);
        let mut out = vec![];
        for r in related {
            let Some(cands) = by.get(&match_key(&r.title)) else { continue };
            let hit = cands.iter().find(|(_, y)| match (y, &r.year) {
                (Some(a), Some(b)) => a.get(..4) == b.get(..4),
                _ => true,
            });
            if let Some((m, _)) = hit {
                if seen.insert(m.stream_id.clone()) {
                    out.push((*m).clone());
                }
            }
        }
        out
    }

    /// Every copy of this movie on the playlist (same cleaned title and year, e.g. "Dune" and "Dune 4K"), itself first.
    pub fn movie_versions(&self, stream_id: String) -> Vec<Movie> {
        let cat = self.catalog.read().unwrap();
        let Some(me) = cat.movies.iter().find(|m| m.stream_id == stream_id) else { return vec![] };
        let key = movie_key(me);
        let mut v: Vec<&Movie> = cat.movies.iter().filter(|m| movie_key(m) == key).collect();
        v.sort_by_key(|m| m.stream_id != stream_id);
        uniq(v.into_iter(), |m| &m.stream_id)
    }

    /// For each title, the id of this playlist's movie (or series) with the same cleaned title and,
    /// when both have one, year. None = the playlist doesn't have it. Used to drop duplicates.
    pub fn match_titles(&self, kind: ContentKind, titles: Vec<tmdb::RelatedTitle>) -> Vec<Option<String>> {
        let cat = self.catalog.read().unwrap();
        let mut by: HashMap<String, Vec<(String, Option<String>)>> = HashMap::new();
        let mut add = |id: &String, name: &str, year: &Option<String>| {
            let (t, y) = tmdb::clean_title(name);
            by.entry(match_key(&t)).or_default().push((id.clone(), year.clone().filter(|y| !y.is_empty()).or(y)));
        };
        match kind {
            ContentKind::Series => for s in &cat.series { add(&s.series_id, &s.name, &s.year) },
            _ => for m in &cat.movies { add(&m.stream_id, &m.name, &m.year) },
        }
        titles.iter().map(|r| {
            let (t, y) = tmdb::clean_title(&r.title);
            let year = r.year.clone().filter(|y| !y.is_empty()).or(y);
            by.get(&match_key(&t))?.iter()
                .find(|(_, y)| match (y, &year) { (Some(a), Some(b)) => a.get(..4) == b.get(..4), _ => true })
                .map(|(id, _)| id.clone())
        }).collect()
    }

    pub fn series_by_ids(&self, ids: Vec<String>) -> Vec<Series> {
        let cat = self.catalog.read().unwrap();
        let by: HashMap<&str, &Series> = cat.series.iter().map(|s| (s.series_id.as_str(), s)).collect();
        uniq(ids.iter().filter_map(|id| by.get(id.as_str()).copied()), |s| &s.series_id)
    }

    pub fn recently_added_movies(&self, limit: u32) -> Vec<Movie> {
        let cat = self.catalog.read().unwrap();
        let mut v: Vec<&Movie> = cat.movies.iter().filter(|m| m.added > 0).collect();
        v.sort_by_key(|m| std::cmp::Reverse(m.added));
        uniq(v.into_iter(), |m| &m.stream_id).into_iter().take(limit as usize).collect()
    }

    pub fn recently_added_series(&self, limit: u32) -> Vec<Series> {
        let cat = self.catalog.read().unwrap();
        let mut v: Vec<&Series> = cat.series.iter().filter(|s| s.added > 0).collect();
        v.sort_by_key(|s| std::cmp::Reverse(s.added));
        uniq(v.into_iter(), |s| &s.series_id).into_iter().take(limit as usize).collect()
    }

    pub fn episode_url(&self, episode_id: String, extension: Option<String>) -> String {
        let ext = extension.filter(|e| !e.is_empty()).unwrap_or_else(|| "mp4".into());
        format!("{}/{}.{}", self.client.stream_base("series"), episode_id, ext)
    }

    /// All episodes of a series, sorted by season then episode.
    pub async fn episodes(&self, series_id: String) -> Result<Vec<Episode>, CoreError> {
        let v = self
            .client
            .action("get_series_info", &format!("&series_id={series_id}"), |_, _| {})
            .await
            .ok_or_else(|| CoreError::Network { message: "Could not load episodes".into() })?;
        Ok(parse_episodes(&v))
    }

    /// Guide for one channel: external guide first (provider EPG is often
    /// wrong), provider as fallback. Cached 30 min per channel.
    pub async fn epg(&self, stream_id: String) -> Vec<Programme> {
        if let Some((t, list)) = self.epg_cache.read().unwrap().get(&stream_id) {
            if t.elapsed() < Duration::from_secs(1800) {
                return list.clone();
            }
        }
        let channel = self.catalog.read().unwrap().channels.iter().find(|c| c.stream_id == stream_id).cloned();
        let mut ext = None;
        if let Some(c) = &channel {
            if let Some(idx) = self.external_index().await {
                ext = epg::external(&self.client, &idx, &c.raw_name, c.epg_id.as_deref()).await;
            }
        }
        // M3U has no player_api to ask; the external guide is all there is.
        let list = match ext {
            Some(l) => l,
            None if self.m3u.is_some() => vec![],
            None => epg::provider(&self.client, &stream_id).await,
        };
        self.epg_cache.write().unwrap().insert(stream_id, (Instant::now(), list.clone()));
        list
    }
}

#[maybe_async::maybe_async]
impl Provider {
    /// M3U sync: one download (3 tries), parse, replace the catalog.
    async fn sync_m3u(&self, url: &str, say: &dyn Fn(&str)) -> Result<SyncSummary, CoreError> {
        say("Playlist");
        let mut text = None;
        let mut last = String::new();
        for n in 1..=3 {
            match self.client.get_text(url).await {
                Ok(t) => { text = Some(t); break; }
                Err(e) => { last = e.to_string(); say(&format!("Retrying playlist ({n}/3): {last}")); }
            }
        }
        let Some(text) = text else { return Err(CoreError::Network { message: last }) };
        say("Saving");
        let parsed = m3u::parse(&text, self.logos.read().unwrap().as_ref());
        let mut cat = self.catalog.write().unwrap();
        cat.channels = parsed.channels;
        cat.movies = parsed.movies;
        cat.series.clear();
        cat.urls = parsed.urls;
        let mut cats = parsed.categories;
        count_categories(&mut cats, &cat);
        cat.categories = cats;
        cat.synced_for = self.owner.clone();
        Ok(SyncSummary { live: cat.channels.len() as u32, movies: cat.movies.len() as u32, series: 0, skipped: vec![] })
    }

    async fn external_index(&self) -> Option<Arc<KeyIndex>> {
        if let Some((t, idx)) = self.ext_epg.read().unwrap().as_ref() {
            if t.elapsed() < Duration::from_secs(6 * 3600) {
                return Some(idx.clone());
            }
        }
        let v = self.client.get_json(&format!("{}index.json", epg::EXT_BASE)).await?;
        let idx = Arc::new(serde_json::from_value::<KeyIndex>(v).ok()?);
        *self.ext_epg.write().unwrap() = Some((Instant::now(), idx.clone()));
        Some(idx)
    }
}

fn parse_category(c: &Value, kind: ContentKind) -> Category {
    Category { id: field(c, "category_id"), name: field(c, "category_name"), kind, count: 0 }
}

fn count_categories(cats: &mut [Category], cat: &Catalog) {
    let mut counts: HashMap<(ContentKind, &str), u32> = HashMap::new();
    for c in &cat.channels {
        *counts.entry((ContentKind::Live, c.category_id.as_str())).or_default() += 1;
    }
    for m in &cat.movies {
        *counts.entry((ContentKind::Movie, m.category_id.as_str())).or_default() += 1;
    }
    for s in &cat.series {
        *counts.entry((ContentKind::Series, s.category_id.as_str())).or_default() += 1;
    }
    for c in cats.iter_mut() {
        c.count = counts.get(&(c.kind, c.id.as_str())).copied().unwrap_or(0);
    }
}

fn parse_channel(s: &Value, logos: Option<&KeyIndex>) -> Channel {
    let raw = field(s, "name");
    let epg_id = opt_field(s, "epg_channel_id");
    let alt_logo = logos.and_then(|l| l.lookup(&raw, epg_id.as_deref())).map(str::to_string);
    let logo = opt_field(s, "stream_icon").or_else(|| alt_logo.clone());
    Channel {
        stream_id: field(s, "stream_id"),
        name: names::clean_channel_name(&raw),
        raw_name: raw,
        category_id: field(s, "category_id"),
        logo,
        alt_logo,
        epg_id,
        archive_days: s.get("tv_archive_duration").map(as_i64).unwrap_or(0).max(0) as u32,
    }
}

fn parse_movie(s: &Value) -> Movie {
    Movie {
        stream_id: field(s, "stream_id"),
        name: field(s, "name").trim().to_string(),
        category_id: field(s, "category_id"),
        poster: opt_field(s, "stream_icon"),
        rating: field(s, "rating").parse().unwrap_or(0.0),
        year: opt_field(s, "year").or_else(|| opt_field(s, "releaseDate")),
        extension: opt_field(s, "container_extension"),
        added: s.get("added").map(as_i64).unwrap_or(0),
    }
}

fn parse_one_series(s: &Value) -> Series {
    Series {
        series_id: field(s, "series_id"),
        name: field(s, "name").trim().to_string(),
        category_id: field(s, "category_id"),
        cover: opt_field(s, "cover"),
        rating: field(s, "rating").parse().unwrap_or(0.0),
        year: opt_field(s, "year").or_else(|| opt_field(s, "releaseDate")),
        added: s.get("last_modified").map(as_i64).unwrap_or(0),
    }
}

/// Xtream timeshift start: "YYYY-MM-DD:HH-MM" in UTC (same as v9's fmtCatchupStart).
fn catchup_start(unix: i64) -> String {
    let days = unix.div_euclid(86_400);
    let secs = unix.rem_euclid(86_400);
    // civil-from-days (Howard Hinnant), no chrono dependency
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + if m <= 2 { 1 } else { 0 };
    format!("{y:04}-{m:02}-{d:02}:{:02}-{:02}", secs / 3600, (secs % 3600) / 60)
}

/// get_series_info: "episodes" is an object keyed by season ("1": [...]) —
/// some panels send an array of seasons instead, so accept both.
fn parse_episodes(v: &Value) -> Vec<Episode> {
    let mut out = vec![];
    let mut push = |season_key: &str, list: &Value| {
        for e in list.as_array().into_iter().flatten() {
            let info = e.get("info").cloned().unwrap_or(Value::Null);
            out.push(Episode {
                id: field(e, "id"),
                season: e.get("season").map(as_i64).filter(|&s| s > 0).unwrap_or_else(|| season_key.parse().unwrap_or(0)) as u32,
                number: e.get("episode_num").map(as_i64).unwrap_or(0) as u32,
                title: field(e, "title"),
                plot: field(&info, "plot"),
                image: opt_field(&info, "movie_image"),
                extension: opt_field(e, "container_extension"),
                // duration_secs, else "HH:MM:SS"
                duration_secs: info.get("duration_secs").map(as_i64).filter(|&d| d > 0).unwrap_or_else(|| {
                    field(&info, "duration").split(':').try_fold(0i64, |acc, p| p.trim().parse::<i64>().ok().map(|n| acc * 60 + n)).unwrap_or(0)
                }).max(0) as u32,
            });
        }
    };
    match v.get("episodes") {
        Some(Value::Object(map)) => map.iter().for_each(|(k, list)| push(k, list)),
        Some(Value::Array(seasons)) => seasons.iter().enumerate().for_each(|(i, list)| push(&(i + 1).to_string(), list)),
        _ => {}
    }
    // Some providers list an episode twice (or under two season keys) or leave out its id. The
    // episode list is keyed by id, so a repeat crashes the series page; an id-less one can't play.
    let mut seen = std::collections::HashSet::new();
    out.retain(|e| !e.id.is_empty() && seen.insert(e.id.clone()));
    out.sort_by_key(|e| (e.season, e.number));
    out
}

/// Lowercase + strip common accents, so "Telemundo" finds "TELEMUNDO" and "cafe" finds "Café".
fn fold(s: &str) -> String {
    s.chars()
        .flat_map(|c| c.to_lowercase())
        .map(|c| match c {
            'á' | 'à' | 'â' | 'ä' | 'ã' | 'å' => 'a',
            'é' | 'è' | 'ê' | 'ë' => 'e',
            'í' | 'ì' | 'î' | 'ï' => 'i',
            'ó' | 'ò' | 'ô' | 'ö' | 'õ' => 'o',
            'ú' | 'ù' | 'û' | 'ü' => 'u',
            'ñ' => 'n',
            'ç' => 'c',
            c => c,
        })
        .collect()
}

/// First of each id only. Some providers list the same stream twice; the app's lists are keyed by id,
/// and a repeated key crashes them ("Key ... was already used").
fn uniq<'a, T: Clone + 'a>(items: impl Iterator<Item = &'a T>, id: impl Fn(&T) -> &String) -> Vec<T> {
    let mut seen = std::collections::HashSet::new();
    items.filter(|it| seen.insert(id(it).clone())).cloned().collect()
}

fn ranked<T: Clone>(items: &[T], q: &str, limit: usize, name: impl Fn(&T) -> &String) -> Vec<T> {
    // ponytail: linear scan; ~70k items is a few ms in Rust. Add an index if catalogs grow 10x.
    let mut hits: Vec<(u8, &T)> = items
        .iter()
        .filter_map(|it| {
            let n = fold(name(it));
            if n.starts_with(q) {
                Some((0, it))
            } else if n.contains(q) {
                Some((1, it))
            } else {
                None
            }
        })
        .collect();
    hits.sort_by_key(|(rank, _)| *rank);
    hits.into_iter().take(limit).map(|(_, it)| it.clone()).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    struct Quiet;
    impl SyncListener for Quiet {
        fn on_progress(&self, _: String) {}
    }

    #[test]
    fn uniq_keeps_first_of_each_id() {
        let v = vec![("1".to_string(), 'a'), ("2".to_string(), 'b'), ("1".to_string(), 'c')];
        assert_eq!(uniq(v.iter(), |x| &x.0), vec![("1".to_string(), 'a'), ("2".to_string(), 'b')]);
    }

    #[test]
    fn m3u_playlist_logs_in_syncs_and_plays_entry_urls() {
        use std::io::{Read, Write};
        let body = "#EXTM3U\n#EXTINF:-1 group-title=\"News\",CNN\nhttp://cdn/cnn.m3u8\n#EXTINF:-1 group-title=\"Films\",Film\nhttp://cdn/film.mp4\n";
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        std::thread::spawn(move || {
            for s in listener.incoming().take(2) {
                let mut s = s.unwrap();
                let _ = s.read(&mut [0u8; 2048]);
                let _ = write!(s, "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len());
            }
        });
        let p = Provider::new(format!("http://127.0.0.1:{port}/list.m3u"), String::new(), String::new());
        assert!(p.login().is_ok());
        let sum = p.sync(Box::new(Quiet)).unwrap();
        assert_eq!((sum.live, sum.movies), (1, 1));
        let ch = &p.channels(None)[0];
        assert_eq!(p.live_url(ch.stream_id.clone()), "http://cdn/cnn.m3u8");
        let m = &p.movies(None)[0];
        assert_eq!(p.movie_url(m.stream_id.clone(), None), "http://cdn/film.mp4");
        assert_eq!(p.categories(ContentKind::Live)[0].count, 1);
    }

    #[test]
    fn channels_get_clean_names_and_index_logos() {
        let idx: KeyIndex = serde_json::from_str(r#"{"urls":["cnn.png"],"ids":{},"names":{"cnn":0}}"#).unwrap();
        let ch = xtream::map_list(
            r#"[{"stream_id":7,"name":"US: CNN HD","category_id":"3","stream_icon":"","epg_channel_id":null,"tv_archive_duration":"2"},
                {"stream_id":"8","name":"Mine","category_id":3,"stream_icon":"mine.png"}]"#,
            &|v| parse_channel(v, Some(&idx)),
        )
        .unwrap();
        assert!(xtream::map_list("<html>busy</html>", &parse_movie).is_none()); // not JSON = failed, never "empty"
        assert!(xtream::map_list("[{}] trailing", &parse_movie).is_none());
        assert!(xtream::map_list("[{\"stream_id\":1},", &parse_movie).is_none()); // cut mid-download
        assert_eq!(xtream::map_list("{}", &parse_movie).map(|v| v.len()), Some(0));
        assert_eq!(ch[0].name, "CNN HD");
        assert_eq!(ch[0].stream_id, "7");
        assert_eq!(ch[0].logo.as_deref(), Some("cnn.png"));
        assert_eq!(ch[0].archive_days, 2);
        assert_eq!(ch[1].logo.as_deref(), Some("mine.png")); // provider logo wins
        assert_eq!(ch[1].category_id, "3");
    }

    #[test]
    fn similar_movies_match_title_and_year_in_related_order() {
        let mv = |id: &str, name: &str, year: Option<&str>| Movie { stream_id: id.into(), name: name.into(), category_id: "1".into(),
            poster: None, rating: 0.0, year: year.map(Into::into), extension: None, added: 0 };
        let p = Provider::new("http://x/list.m3u".into(), String::new(), String::new());
        p.catalog.write().unwrap().movies = vec![
            mv("1", "X2 (2003)", None),
            mv("2", "EN - X-Men: Days of Future Past 4K", Some("2014")),
            mv("3", "X-Men (2000)", None),
            mv("4", "X-Men (1992)", None), // same title, other year: not it
            mv("5", "Logan", Some("2017")),
        ];
        let r = |t: &str, y: Option<&str>| RelatedTitle { title: t.into(), year: y.map(Into::into) };
        let got: Vec<String> = p.similar_movies(vec![
            r("X-Men", Some("2000")), r("X2", Some("2003")), r("X-Men: Days of Future Past", Some("2014")),
            r("Not On This Playlist", None), r("Logan", None),
        ], "1".into()).into_iter().map(|m| m.stream_id).collect();
        assert_eq!(got, ["3", "2", "5"]); // X2 excluded (the movie being viewed)
    }

    #[test]
    fn duplicates_match_across_quality_tags() {
        let mv = |id: &str, name: &str, year: Option<&str>| Movie { stream_id: id.into(), name: name.into(), category_id: "1".into(),
            poster: None, rating: 0.0, year: year.map(Into::into), extension: None, added: 0 };
        let p = Provider::new("http://x/list.m3u".into(), String::new(), String::new());
        p.catalog.write().unwrap().movies = vec![
            mv("1", "Dune (2021)", None), mv("2", "EN - Dune 4K", Some("2021")), mv("3", "Dune (1984)", None), mv("4", "Logan", None),
        ];
        let ids: Vec<String> = p.movie_versions("2".into()).into_iter().map(|m| m.stream_id).collect();
        assert_eq!(ids, ["2", "1"]); // itself first, the 1984 film is another movie
        let r = |t: &str, y: Option<&str>| RelatedTitle { title: t.into(), year: y.map(Into::into) };
        assert_eq!(p.match_titles(ContentKind::Movie, vec![r("Dune", Some("2021")), r("Dune (1984)", None), r("Arrival", Some("2016")), r("Logan", Some("2017"))]),
            [Some("1".to_string()), Some("3".to_string()), None, Some("4".to_string())]);
        p.catalog.write().unwrap().series = vec![Series { series_id: "9".into(), name: "Naruto Shippūden".into(), category_id: "1".into(),
            cover: None, rating: 0.0, year: Some("2007-02-15".into()), added: 0 }];
        assert_eq!(p.match_titles(ContentKind::Series, vec![r("Naruto: Shippuden", Some("2007"))]), [Some("9".to_string())]);
    }

    #[test]
    fn qr_code_is_square_with_finder_corner() {
        let q = qr_code("https://a-b.trycloudflare.com/tv?stk=0123456789abcdef0123456789abcdef".into()).unwrap();
        assert_eq!(q.modules.len() as u32, q.size * q.size);
        assert!(q.modules[0] && q.modules[6] && !q.modules[7]); // top-left finder pattern: 7 dark, then light
    }

    #[test]
    fn catchup_start_is_utc_xtream_format() {
        assert_eq!(catchup_start(0), "1970-01-01:00-00");
        assert_eq!(catchup_start(1_762_437_600), "2025-11-06:14-00");
    }

    #[test]
    fn episodes_from_object_or_array_sorted() {
        let v: Value = serde_json::from_str(
            r#"{"episodes":{"2":[{"id":"21","episode_num":1,"title":"S2E1"}],
                            "1":[{"id":"12","episode_num":"2","title":"S1E2","container_extension":"mkv"},
                                 {"id":"11","episode_num":1,"title":"S1E1","info":{"plot":"p"}}]}}"#,
        )
        .unwrap();
        let eps = parse_episodes(&v);
        assert_eq!(eps.iter().map(|e| e.id.as_str()).collect::<Vec<_>>(), ["11", "12", "21"]);
        assert_eq!(eps[0].plot, "p");
        assert_eq!(eps[1].extension.as_deref(), Some("mkv"));
        let arr: Value = serde_json::from_str(r#"{"episodes":[[{"id":"1","episode_num":1}]]}"#).unwrap();
        assert_eq!(parse_episodes(&arr)[0].season, 1);
        // Same episode under two season keys, plus one with no id: one copy, id-less dropped.
        let dup: Value = serde_json::from_str(
            r#"{"episodes":{"1":[{"id":"5","season":1,"episode_num":1},{"episode_num":2}],"01":[{"id":"5","season":1,"episode_num":1}]}}"#,
        )
        .unwrap();
        assert_eq!(parse_episodes(&dup).iter().map(|e| e.id.as_str()).collect::<Vec<_>>(), ["5"]);
    }

    #[test]
    fn search_is_accent_and_case_insensitive_prefix_first() {
        let items = vec!["Telemundo".to_string(), "My Café".to_string(), "Café TV".to_string()];
        let r = ranked(&items, &fold("cafe"), 10, |s| s);
        assert_eq!(r, vec!["Café TV".to_string(), "My Café".to_string()]);
    }
}

/// "X-Men: Days of Future Past" and "X Men - Days Of Future Past" -> "xmendaysoffuturepast".
/// "dune|2021": one key per film, whatever quality tags the provider put in the name.
fn movie_key(m: &Movie) -> String {
    let (t, y) = tmdb::clean_title(&m.name);
    let year = m.year.clone().filter(|y| !y.is_empty()).or(y).unwrap_or_default();
    format!("{}|{}", match_key(&t), year.chars().take(4).collect::<String>())
}

fn match_key(title: &str) -> String {
    title.chars().filter(|c| c.is_alphanumeric()).flat_map(char::to_lowercase).map(fold_accent).collect()
}

/// "Shippūden" == "Shippuden", "Amélie" == "Amelie": accented Latin letters match the plain one.
/// ponytail: a table of the common ones; the unicode-normalization crate if other scripts ever need it.
fn fold_accent(c: char) -> char {
    match c {
        'à'..='å' | 'ā' | 'ă' | 'ą' => 'a',
        'ç' | 'ć' | 'č' => 'c',
        'è'..='ë' | 'ē' | 'ė' | 'ę' | 'ě' => 'e',
        'ì'..='ï' | 'ī' | 'į' => 'i',
        'ñ' | 'ń' | 'ň' => 'n',
        'ò'..='ö' | 'ø' | 'ō' | 'ő' => 'o',
        'ù'..='ü' | 'ū' | 'ů' | 'ű' | 'ų' => 'u',
        'ý' | 'ÿ' => 'y',
        'ś' | 'š' => 's',
        'ź' | 'ż' | 'ž' => 'z',
        _ => c,
    }
}

/// QR code for `text` (the share link): `size` x `size` modules, row by row, true = dark.
#[derive(serde::Serialize, serde::Deserialize)]
#[cfg_attr(not(target_arch = "wasm32"), derive(uniffi::Record))]
pub struct QrCode {
    pub size: u32,
    pub modules: Vec<bool>,
}

/// "EN - The Drop (2024) 1080p" -> ("The Drop", "2024"): the core's title cleaner, for the app's source search.
#[cfg_attr(not(target_arch = "wasm32"), uniffi::export)]
pub fn clean_name(raw: String) -> tmdb::RelatedTitle {
    let (title, year) = tmdb::clean_title(&raw);
    tmdb::RelatedTitle { title, year }
}

#[cfg_attr(not(target_arch = "wasm32"), uniffi::export)]
pub fn qr_code(text: String) -> Option<QrCode> {
    let q = qrcode::QrCode::with_error_correction_level(text.as_bytes(), qrcode::EcLevel::M).ok()?;
    let size = q.width() as u32;
    Some(QrCode { size, modules: q.to_colors().into_iter().map(|c| c == qrcode::Color::Dark).collect() })
}

// ---------------------------------------------------------------- adaptive source lineup

#[derive(Clone, Debug, serde::Serialize, serde::Deserialize)]
#[cfg_attr(not(target_arch = "wasm32"), derive(uniffi::Record))]
pub struct SourceCandidate {
    pub url: String,
    pub height: u32,
    /// 2 = preferred audio language, 1 = unspecified, 0 = other language.
    pub lang_tier: u8,
    /// Format richness score (Dolby Vision / HDR10+ / HDR10 / HEVC / Atmos) for tie-breaking within a rung.
    pub format_score: u32,
    /// Known file size in bytes (from release label or probe Content-Range), 0 = unknown.
    pub size_bytes: u64,
    /// Declared HLS master variant bandwidth in bps, 0 = unknown.
    pub declared_bps: u64,
    /// Measured download throughput for this host in bps (0 = not probed yet).
    pub probed_bps: u64,
    /// -1 = failed probe, 0 = unprobed, 1 = verified reachable.
    pub probe_state: i8,
    pub is_provider: bool,
    /// Original discovery/scraper priority index (lower = higher priority).
    pub order: u32,
}

#[derive(Clone, Debug, serde::Serialize, serde::Deserialize)]
#[cfg_attr(not(target_arch = "wasm32"), derive(uniffi::Record))]
pub struct RankedSource {
    pub url: String,
    /// Estimated sustained bitrate required (with 25% headroom) in bits/sec.
    pub required_bps: u64,
    /// True when probed/rolling bandwidth indicates this link can play without buffering.
    pub sustainable: bool,
}

/// Estimates the sustained network bitrate (with 25% safety headroom) required to play `c` smoothly.
pub fn estimate_required_bps(c: &SourceCandidate, duration_secs: u32) -> u64 {
    if c.declared_bps > 0 {
        return (c.declared_bps.saturating_mul(5) / 4).max(800_000);
    }
    if c.size_bytes > 0 {
        let dur = if duration_secs >= 180 { duration_secs as u64 } else { 6_000 };
        let raw = c.size_bytes.saturating_mul(8) / dur;
        return (raw.saturating_mul(5) / 4).clamp(800_000, 120_000_000);
    }
    match c.height {
        2160.. => 20_000_000,
        1440..=2159 => 11_000_000,
        1080..=1439 => 6_500_000,
        720..=1079 => 3_000_000,
        1..=719 => 1_500_000,
        0 => 5_000_000,
    }
}

fn quality_rung(height: u32, screen_4k: bool) -> u8 {
    if screen_4k && height >= 2160 {
        0
    } else if (1080..2160).contains(&height) {
        1
    } else if (720..1080).contains(&height) {
        2
    } else if height >= 2160 {
        3
    } else if height == 0 {
        4
    } else {
        5
    }
}

/// Ranks every candidate (provider copies + scraped sources in one unified pool) for Auto playback:
/// reachable links first, preferred audio language first, screen-capped highest resolution first,
/// then bandwidth sustainability on that host, format richness, and discovery priority.
#[cfg_attr(not(target_arch = "wasm32"), uniffi::export)]
pub fn lineup_sources(
    candidates: Vec<SourceCandidate>,
    screen_4k: bool,
    duration_secs: u32,
    bandwidth_bps: u64,
) -> Vec<RankedSource> {
    let mut decorated: Vec<(SourceCandidate, u64, u8)> = candidates
        .into_iter()
        .map(|c| {
            let req = estimate_required_bps(&c, duration_secs);
            let eff_bps = if c.probed_bps > 0 { c.probed_bps } else { bandwidth_bps };
            // 2 = measured fast enough, 1 = speed not measured yet, 0 = measured slower than required bitrate
            let speed_fit = if eff_bps == 0 { 1 } else if eff_bps >= req { 2 } else { 0 };
            (c, req, speed_fit)
        })
        .collect();

    decorated.sort_by(|(a, _, fit_a), (b, _, fit_b)| {
        let alive_a = a.probe_state >= 0;
        let alive_b = b.probe_state >= 0;
        alive_b
            .cmp(&alive_a)
            .then_with(|| b.lang_tier.cmp(&a.lang_tier))
            .then_with(|| quality_rung(a.height, screen_4k).cmp(&quality_rung(b.height, screen_4k)))
            .then_with(|| fit_b.cmp(fit_a))
            .then_with(|| b.probe_state.cmp(&a.probe_state))
            .then_with(|| b.height.cmp(&a.height))
            .then_with(|| b.format_score.cmp(&a.format_score))
            .then_with(|| a.order.cmp(&b.order))
    });

    decorated
        .into_iter()
        .map(|(c, req, fit)| RankedSource {
            url: c.url,
            required_bps: req,
            sustainable: fit != 0 && c.probe_state >= 0,
        })
        .collect()
}

#[cfg(test)]
mod lineup_tests {
    use super::*;

    fn cand(url: &str, height: u32, lang_tier: u8, is_provider: bool, order: u32) -> SourceCandidate {
        SourceCandidate {
            url: url.into(),
            height,
            lang_tier,
            format_score: 0,
            size_bytes: 0,
            declared_bps: 0,
            probed_bps: 0,
            probe_state: 0,
            is_provider,
            order,
        }
    }

    #[test]
    fn provider_is_treated_as_just_another_source_and_screen_cap_applies() {
        let items = vec![
            cand("provider-1080", 1080, 2, true, 0),
            cand("scraper-4k", 2160, 2, false, 1),
            cand("scraper-720", 720, 2, false, 2),
            cand("hindi-4k", 2160, 0, false, 3),
        ];
        let on_4k: Vec<String> = lineup_sources(items.clone(), true, 7200, 0).into_iter().map(|r| r.url).collect();
        assert_eq!(on_4k, vec!["scraper-4k", "provider-1080", "scraper-720", "hindi-4k"]);

        let on_hd: Vec<String> = lineup_sources(items, false, 7200, 0).into_iter().map(|r| r.url).collect();
        assert_eq!(on_hd, vec!["provider-1080", "scraper-720", "scraper-4k", "hindi-4k"]);
    }

    #[test]
    fn within_same_quality_tier_sustainable_probed_host_wins_and_dead_sinks() {
        let mut slow_remux = cand("remux-4k", 2160, 2, false, 0);
        slow_remux.size_bytes = 36_000_000_000; // 36 GB over 2h = 40 Mbps raw -> 50 Mbps required
        slow_remux.probed_bps = 18_000_000;
        slow_remux.probe_state = 1;

        let mut fast_webdl = cand("webdl-4k", 2160, 2, false, 1);
        fast_webdl.size_bytes = 9_000_000_000; // 9 GB over 2h = 10 Mbps raw -> 12.5 Mbps required
        fast_webdl.probed_bps = 25_000_000;
        fast_webdl.probe_state = 1;

        let mut dead_4k = cand("dead-4k", 2160, 2, true, 2);
        dead_4k.probe_state = -1;

        let ranked = lineup_sources(vec![slow_remux, fast_webdl, dead_4k], true, 7200, 0);
        assert_eq!(ranked.iter().map(|r| r.url.as_str()).collect::<Vec<_>>(), vec!["webdl-4k", "remux-4k", "dead-4k"]);
        assert!(ranked[0].sustainable);
        assert!(!ranked[1].sustainable);
        assert!(!ranked[2].sustainable);
    }
}
