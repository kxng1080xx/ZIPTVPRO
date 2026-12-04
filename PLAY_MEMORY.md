# /play memory (ZIPTV Pro in the browser)

Running notes for ziptvpro.pages.dev/play. Update this file whenever /play changes.

## What it is
The v11 app's TV page (`native/core/src/tv` on `v10-native`) served by Cloudflare Pages as a UI shell.
Goal: **1:1 with the app** (same screens, routes, JSON shapes, source list), minus what a browser can't do.

## Hard rules (owner's decisions)
- **Video never passes through Cloudflare.** The `<video>` element loads the provider's or the source's URL itself.
  Applies to live, movies and episodes. Don't add proxying for media, ever.
- **Only show sources this browser can actually play.** Every candidate is test-played in a hidden muted
  `<video>` in the viewer's browser (needs decoded picture and sound). The test traffic goes from host to browser.
- **Video never passes through Cloudflare.** TMDB, Cinemeta and the source sites are asked by the browser itself.
- **Exception (owner, 2026-12-04): the provider's lists** (player_api JSON: categories, channels, movies, series,
  episodes, short EPG) go through `/api/proxy` when the provider blocks browsers (no CORS) or is http on this https
  page. Direct is tried first. With "browser only" the owner's own provider showed empty screens.
- Cloudflare serves the static files, `/api/config` (the TMDB read token), `/api/device` (code login, the same
  endpoint the apps use) and `/api/proxy` (provider lists only).
- Sign-in matches the apps: a 6-character device code (admin panel assigns the playlist; polled every 10 s), with
  "Enter playlist details instead" for manual login, which is also saved to the code with `add_playlist`.

## Files (main branch)
| File | Role |
|---|---|
| `public/play.html` | Page (copy of tv/index.html, plus a sign-out button, `web.css`, module `backend.js`) |
| `public/play/app.js` | **Copy of v11 `tv/app.js`**; only these hooks changed: `api` → `PLAY.api`, `/tv/` → `/play/`, live/VOD URLs → `PLAY.live`/`PLAY.vod`, "Record on PC" button off |
| `public/play/app.css`, `hls.js`, `mpegts.js` | Copies of v11 `tv/app.css` and `tv/vendor/*` |
| `public/play/backend.js` | Answers app.js's `/api/tv/*` routes in the browser, porting `lan.rs` `api()` route by route. Also code login and manual sign-in, localStorage user data and the playability test |
| `public/play/scrapers.js` | Port of the Kotlin scrapers (`native/app/shared/kotlin/com/ziptv/sources`), running in the browser. Plain GETs (a browser can't send the app's UA/Referer/Cookie) |
| `public/play/tmdb.js` | Port of tmdb.rs lookup/normalize/person, calling TMDB from the browser with the token from `/api/config` |
| `functions/api/config.js` | Returns `{ tmdbToken }` from the Pages env `TMDB_TOKEN` |
| `functions/api/device.js` | (shared with the apps) accepts platform `web` |
| `public/play/titles.js` | Ports of `clean_title` (tmdb.rs), `match_key`/`fold` (lib.rs), `clean_channel_name` (names.rs) |
| `public/play/web.css` | Sign-in card only |

## Keeping it 1:1 with the app
- When v11's `tv/app.js` changes, re-copy it and re-apply the hooks listed above (grep `PLAY.` in the copy).
- Route parity: backend.js `R.<route>` ↔ `lan.rs` `"route" =>`. Keep JSON keys identical.
- Source parity with the app's `Sources.kt` list:
  - Ported (headerless https): Wing, HdHub, 4KHDHub, Hindmoviez, HDhub4u, Movies4u, VegaMovies (HubCloud chain in CinemaKit).
  - Not ported, by design: Movy, MovieBox, anime plugins, Castle/Kurage. They need Origin/Referer/token headers a
    browser can't send, so they'd never pass the playability test.
- Ranking: browser-friendly formats first (H.264 before HEVC/HDR unless caps say hevc10; plain audio before
  E-AC3/DTS), then 1080 > 720 > 4K > rest. The test then drops anything that doesn't play.

## Known limits
- http-only providers: lists load (via proxy), but their video can't play on the https page (mixed content).
  Movies/episodes fall back to sources; live TV needs the provider to answer on https too.
- Source sites mostly don't allow browsers (CORS). Ones that do (Stremio addons such as HdHub, likely Wing's
  JSON API) work; HubCloud-chain sites probably find nothing. Without a TMDB token, Cinemeta supplies the
  IMDb/TMDB ids the sources need.
- Layout is TV-sized: fine on desktop, small on phones.
- No recordings.

## Log
- 2026-12-03: /play created (commit 17719e9). Tested locally with wrangler and a mock Xtream provider. Live scraper
  sites unreachable from the dev sandbox, so they are unverified there.
- 2026-12-03: Added the in-browser playability test (only playable sources listed). Owner confirmed: video only
  stays off Cloudflare. Added this file.
- 2026-12-03 (app, v10-native): fixed the "Update available" dialog not reacting to taps on phones. The backdrop
  consumed pointer moves, which cancelled the buttons' clicks.

- 2026-12-03: Everything moved into the browser (owner: "all of them"): scrapers.js and tmdb.js now run client-side,
  `/api/sources` and `/api/tmdb` removed, and the provider lists no longer use `/api/proxy`. Added device-code login
  like the apps. Fixed the series source search getting raw provider names ("EN - Show"): cleaned first. Tested
  locally: code login, sign-in, home, series to episode playback (direct from provider). The only server call
  was `/api/config`.

- 2026-12-04: Owner's provider blocks browsers, so /play was empty (code login doesn't touch the provider).
  Brought back `/api/proxy` for provider lists only, and added a message when the lists can't load at all.

## Todo / ideas
- Verify which scraper sites allow browsers once live (sandbox can't reach them).
- Phone layout for /play (bigger root font under ~800px).
