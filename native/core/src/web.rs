//! Samsung TV (WebAssembly) glue. The page (native/app/tizenApp/src/wasmJsMain/resources/host.js) gives the
//! core fetch, timers and the shared file store as `ZiptvHost`; the Kotlin/Wasm app calls the core through
//! the JSON bridge below. Dispatch is generated from the uniffi API: web_gen.rs (native/app/tizenApp/gen-core.mjs).

use crate::CoreError;
use serde::de::DeserializeOwned;
use serde::Serialize;
use serde_json::{json, Value};
use std::any::Any;
use std::cell::RefCell;
use std::collections::HashMap;
use std::sync::Arc;
use wasm_bindgen::prelude::*;
use wasm_bindgen_futures::JsFuture;

#[wasm_bindgen]
extern "C" {
    #[wasm_bindgen(js_namespace = ZiptvHost, js_name = fetch)]
    fn host_fetch(method: &str, url: &str, headers: &str, body: Option<Vec<u8>>, timeout_ms: u32) -> js_sys::Promise;
    #[wasm_bindgen(js_namespace = ZiptvHost, js_name = sleep)]
    fn host_sleep(ms: u32) -> js_sys::Promise;
    #[wasm_bindgen(js_namespace = ZiptvHost, js_name = vfsRead)]
    fn host_vfs_read(path: &str) -> Option<Vec<u8>>;
    #[wasm_bindgen(js_namespace = ZiptvHost, js_name = vfsWrite)]
    fn host_vfs_write(path: &str, bytes: &[u8]);
    #[wasm_bindgen(js_namespace = ZiptvHost, js_name = vfsRemove)]
    fn host_vfs_remove(path: &str);
    #[wasm_bindgen(js_namespace = ZiptvHost, js_name = callback)]
    fn host_callback(id: u32, method: &str, args: &str) -> String;
}

pub struct HttpResp {
    pub status: u16,
    pub content_type: String,
    pub body: Vec<u8>,
}

/// One request through the page's fetch. Err = a user-facing reason (no URL: Xtream URLs hold the password).
pub async fn http(method: &str, url: &str, headers: &[(&str, &str)], body: Option<Vec<u8>>, timeout_ms: u32) -> Result<HttpResp, String> {
    let h: serde_json::Map<String, Value> = headers.iter().map(|(k, v)| (k.to_string(), Value::String(v.to_string()))).collect();
    let r = JsFuture::from(host_fetch(method, url, &Value::Object(h).to_string(), body, timeout_ms)).await
        .map_err(|e| e.as_string().unwrap_or_else(|| "Network problem".into()))?;
    let get = |k: &str| js_sys::Reflect::get(&r, &JsValue::from_str(k)).unwrap_or(JsValue::UNDEFINED);
    Ok(HttpResp {
        status: get("status").as_f64().unwrap_or(0.0) as u16,
        content_type: get("contentType").as_string().unwrap_or_default(),
        body: js_sys::Uint8Array::new(&get("body")).to_vec(),
    })
}

pub async fn sleep_ms(ms: u32) {
    let _ = JsFuture::from(host_sleep(ms)).await;
}

pub fn vfs_read(path: &str) -> Option<Vec<u8>> { host_vfs_read(path) }
pub fn vfs_write(path: &str, bytes: &[u8]) { host_vfs_write(path, bytes) }
pub fn vfs_remove(path: &str) { host_vfs_remove(path) }

// ---- Objects the app holds (Provider, Cloud, …): handles into this table. ----

thread_local! {
    static OBJECTS: RefCell<HashMap<u32, Arc<dyn Any + Send + Sync>>> = RefCell::new(HashMap::new());
    static NEXT: RefCell<u32> = const { RefCell::new(1) };
}

pub fn put<T: Any + Send + Sync>(o: Arc<T>) -> u32 {
    let h = NEXT.with(|n| { let h = *n.borrow(); *n.borrow_mut() = h + 1; h });
    OBJECTS.with(|m| m.borrow_mut().insert(h, o));
    h
}

pub fn get<T: Any + Send + Sync>(h: u32) -> Result<Arc<T>, String> {
    OBJECTS.with(|m| m.borrow().get(&h).cloned())
        .and_then(|o| o.downcast::<T>().ok())
        .ok_or_else(|| format!("core object {h} is gone"))
}

// ---- Arguments and replies: JSON arrays in, {"ok":…} / {"err":{"kind","message"}} out. ----

pub type Args = std::vec::IntoIter<Value>;

pub fn arg<T: DeserializeOwned>(a: &mut Args) -> Result<T, String> {
    serde_json::from_value(a.next().unwrap_or(Value::Null)).map_err(|e| format!("bad argument: {e}"))
}

pub fn ok<T: Serialize>(v: T) -> Result<Value, String> {
    serde_json::to_value(v).map_err(|e| e.to_string())
}

pub fn res<T: Serialize>(r: Result<T, CoreError>) -> Result<Value, String> {
    match r {
        Ok(v) => ok(v),
        Err(e) => Err(json!({ "kind": match e {
            CoreError::Network { .. } => "Network", CoreError::Auth { .. } => "Auth", CoreError::Storage { .. } => "Storage",
        }, "message": e.to_string() }).to_string()),
    }
}

fn reply(r: Result<Value, String>) -> String {
    match r {
        Ok(v) => json!({ "ok": v }).to_string(),
        // A CoreError arrives as its JSON; anything else is a bridge failure.
        Err(e) => match serde_json::from_str::<Value>(&e) {
            Ok(v @ Value::Object(_)) => json!({ "err": v }).to_string(),
            _ => json!({ "err": { "kind": "Bridge", "message": e } }).to_string(),
        },
    }
}

fn parse(args: &str) -> Args {
    match serde_json::from_str::<Value>(args) {
        Ok(Value::Array(v)) => v.into_iter(),
        _ => Vec::new().into_iter(),
    }
}

/// A Kotlin callback interface (SyncListener) handed to the core: calls go back through the page.
pub struct JsCallback(pub u32);

impl JsCallback {
    pub fn call(&self, method: &str, args: Value) -> String {
        host_callback(self.0, method, &args.to_string())
    }
}

impl crate::SyncListener for JsCallback {
    fn on_progress(&self, message: String) {
        self.call("onProgress", json!([message]));
    }
}

// ---- Exports the Kotlin/Wasm side calls (via ZiptvCore in host.js). ----

#[wasm_bindgen]
pub fn core_new(ty: &str, args: &str) -> String {
    reply(crate::web_gen::construct(ty, &mut parse(args)).map(Value::from))
}

#[wasm_bindgen]
pub fn core_call(handle: u32, method: &str, args: &str) -> String {
    reply(crate::web_gen::call(handle, method, &mut parse(args)))
}

#[wasm_bindgen]
pub async fn core_call_async(handle: u32, method: String, args: String) -> String {
    reply(crate::web_gen::call_async(handle, method, parse(&args)).await)
}

/// The catalog lives in the app's worker, but link building is asked synchronously by the page's own core:
/// an M3U playlist's entry addresses ("" = none, an Xtream one) go from one to the other.
#[wasm_bindgen]
pub fn provider_urls(handle: u32) -> String {
    let Ok(p) = get::<crate::Provider>(handle) else { return String::new() };
    let cat = p.catalog.read().unwrap();
    if cat.urls.is_empty() { String::new() } else { serde_json::to_string(&cat.urls).unwrap_or_default() }
}
#[wasm_bindgen]
pub fn provider_set_urls(handle: u32, json: &str) {
    if let (Ok(p), Ok(urls)) = (get::<crate::Provider>(handle), serde_json::from_str(json)) { p.catalog.write().unwrap().urls = urls; }
}

/// A whole list ("channels", "movies", "series"), taken out in parts: as one reply it kept the worker busy for seconds.
#[wasm_bindgen]
pub struct WholeList(Parts);

enum Parts {
    Channels(std::vec::IntoIter<crate::Channel>),
    Movies(std::vec::IntoIter<crate::Movie>),
    Series(std::vec::IntoIter<crate::Series>),
}

#[wasm_bindgen]
pub fn whole_list(handle: u32, name: &str) -> Option<WholeList> {
    let p = get::<crate::Provider>(handle).ok()?;
    Some(WholeList(match name {
        "channels" => Parts::Channels(p.channels(None).into_iter()),
        "movies" => Parts::Movies(p.movies(None).into_iter()),
        "series" => Parts::Series(p.series(None).into_iter()),
        _ => return None,
    }))
}

#[wasm_bindgen]
impl WholeList {
    /// The next items as a JSON array; None = that was all.
    pub fn next(&mut self, count: usize) -> Option<String> {
        fn take<T: Serialize>(it: &mut std::vec::IntoIter<T>, count: usize) -> Option<String> {
            let part: Vec<T> = it.take(count).collect();
            if part.is_empty() { None } else { serde_json::to_string(&part).ok() }
        }
        match &mut self.0 {
            Parts::Channels(it) => take(it, count),
            Parts::Movies(it) => take(it, count),
            Parts::Series(it) => take(it, count),
        }
    }
}

#[wasm_bindgen]
pub fn core_fn(name: &str, args: &str) -> String {
    reply(crate::web_gen::func(name, &mut parse(args)))
}

#[wasm_bindgen]
pub fn core_free(handle: u32) {
    OBJECTS.with(|m| m.borrow_mut().remove(&handle));
}

#[wasm_bindgen(start)]
pub fn start() {
    std::panic::set_hook(Box::new(|info| {
        web_sys_log(&format!("ziptv_core panic: {info}"));
    }));
}

#[wasm_bindgen]
extern "C" {
    #[wasm_bindgen(js_namespace = console, js_name = error)]
    fn web_sys_log(s: &str);
}
