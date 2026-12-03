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
- Allowed through Cloudflare: small JSON/HTML only. That covers the provider's catalog lists via `/api/proxy`
  (only when the provider blocks browsers/CORS), TMDB (`/api/tmdb`) and source finding (`/api/sources`).
  Owner chose "video only" on 2026-12-03.

## Files (main branch)
| File | Role |
|---|---|
| `public/play.html` | Page (copy of tv/index.html, plus a sign-out button, `web.css`, module `backend.js`) |
| `public/play/app.js` | **Copy of v11 `tv/app.js`**; only these hooks changed: `api` → `PLAY.api`, `/tv/` → `/play/`, live/VOD URLs → `PLAY.live`/`PLAY.vod`, "Record on PC" button off |
| `public/play/app.css`, `hls.js`, `mpegts.js` | Copies of v11 `tv/app.css` and `tv/vendor/*` |
| `public/play/backend.js` | Answers app.js's `/api/tv/*` routes in the browser, porting `lan.rs` `api()` route by route. Also sign-in, localStorage user data and the playability test |
| `public/play/titles.js` | Ports of `clean_title` (tmdb.rs), `match_key`/`fold` (lib.rs), `clean_channel_name` (names.rs). Shared by browser and functions |
| `public/play/web.css` | Sign-in card only |
| `functions/_tmdb.js`, `functions/api/tmdb.js` | Port of tmdb.rs lookup/normalize/person. Needs `TMDB_TOKEN` in the Pages env |
| `functions/api/sources.js` | Port of the Kotlin scrapers (`native/app/shared/kotlin/com/ziptv/sources`). One site per request (Worker limit: 50 subrequests) |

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
- `http://` providers: an https page can't load their video. Movies/episodes fall back to sources; live needs an https provider.
- "Now playing" on channel lists only works when the provider answers the browser directly (avoids 60 proxy calls).
- Layout is TV-sized: fine on desktop, small on phones.
- Cloudflare free plan allows 10 ms CPU per request; a huge scraper page could hit it, and that site then returns nothing.
- No recordings.

## Log
- 2026-12-03: /play created (commit 17719e9). Tested locally with wrangler and a mock Xtream provider. Live scraper
  sites unreachable from the dev sandbox, so they are unverified there.
- 2026-12-03: Added the in-browser playability test (only playable sources listed). Owner confirmed: video only
  stays off Cloudflare. Added this file.
- 2026-12-03 (app, v10-native): fixed the "Update available" dialog not reacting to taps on phones. The backdrop
  consumed pointer moves, which cancelled the buttons' clicks.

## Todo / ideas
- Verify each scraper live on ziptvpro.pages.dev once `TMDB_TOKEN` is set.
- Phone layout for /play (bigger root font under ~800px).
