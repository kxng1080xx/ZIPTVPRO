# /play memory (ZIPTV Pro in the browser)

Running notes for ziptvpro.pages.dev/play. Update this file whenever /play changes.

## What it is
The v11 app's TV page (`native/core/src/tv` on `v10-native`) served by Cloudflare Pages as a UI shell.
Goal: **1:1 with the app** (same screens, routes, JSON shapes, source list), minus what a browser can't do.

## Hard rules (owner's decisions)
- **Only large files (video) must never pass through Cloudflare** (owner, 2026-12-04: "I just don't want the large
  files to pass through cloudflare. Everything else can"). The `<video>` element loads the provider's or source's
  URL itself, for live, movies and episodes. Never proxy media.
- Everything else may use Cloudflare, but the browser goes direct first where it can:
  - Provider lists (player_api JSON, short EPG): direct, else `/api/proxy`.
  - Source sites: direct, else `/api/page` (text only: it refuses binaries and only reports a video's final URL).
  - TMDB and Cinemeta: direct (they allow browsers). `/api/config` hands out the TMDB read token.
  - Code login: `/api/device`, the same endpoint the apps use.
- **Only show sources this browser can actually play.** Every candidate is test-played in a hidden muted `<video>`
  (needs decoded picture and sound). The test traffic goes from host to browser.
- Sign-in matches the apps: a 6-character device code (the admin panel assigns the playlist; polled every 10 s), with
  "Enter playlist details instead" for manual login, which is also saved to the code with `add_playlist`.

## Files (main branch)
| File | Role |
|---|---|
| `public/play.html` | Page (copy of tv/index.html, plus a sign-out button, `web.css`, module `backend.js`) |
| `public/play/app.js` | **Copy of v11 `tv/app.js`**; only these hooks changed: `api` → `PLAY.api`, `/tv/` → `/play/`, live/VOD URLs → `PLAY.live`/`PLAY.vod`, "Record on PC" button off, live failure text → `PLAY.liveError()` plus a 20 s live start timer |
| `public/play/app.css`, `hls.js`, `mpegts.js` | Copies of v11 `tv/app.css` and `tv/vendor/*` |
| `public/play/backend.js` | Answers app.js's `/api/tv/*` routes in the browser, porting `lan.rs` `api()` route by route. Also code login and manual sign-in, localStorage user data and the playability test |
| `public/play/scrapers.js` | Port of the Kotlin scrapers (`native/app/shared/kotlin/com/ziptv/sources`), running in the browser. Plain GETs (a browser can't send the app's UA/Referer/Cookie) |
| `public/play/tmdb.js` | Port of tmdb.rs lookup/normalize/person, calling TMDB from the browser with the token from `/api/config` |
| `functions/api/page.js` | Text-only page fetcher for source sites that block browsers (Safari UA + Referer/Cookie like the app) |
| `functions/api/config.js` | Returns `{ tmdbToken }` from the Pages env `TMDB_TOKEN` |
| `functions/api/device.js` | (shared with the apps) accepts platform `web` |
| `public/play/titles.js` | Ports of `clean_title` (tmdb.rs), `match_key`/`fold` (lib.rs), `clean_channel_name` (names.rs) |
| `public/play/watch.js` | Watch Together: the app's rooms (`/api/watch`, same protocol as WatchTogether.kt). Loaded after app.js; the join button in the bar is added here |
| `public/play/web.css` | /play-only styles: sign-in card, Settings, Guide, touch, and the phone layout |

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
- Without a TMDB token, Cinemeta supplies the IMDb/TMDB ids the sources need.
- Phones in landscape get the TV layout as is (it fits; bigger text pushed the live preview's name off screen).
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

- 2026-12-04: Scrapers fall back to the new `/api/page` (text only) when a site blocks browsers, so all 7 can work.
  Owner clarified the rule: only large files stay off Cloudflare. The "now playing" line on channel lists works
  through the proxy again.

- 2026-12-04: Live channels that never start (provider blocks web players, or http on https) now stop after 20 s
  with a message instead of spinning. Fixed the loading title drawing over the player buttons (also fixed in v11's
  tv/app.css). Hooks in app.js now also include `PLAY.liveError()` and the 20 s live timer.
- 2026-12-04: Player stuck at preview size over other pages: the preview's placement timer kept resizing it for
  ~0.4 s after going full screen, and switching tabs only stopped an inline preview. Placement now checks `inline`;
  a tab switch stops any live playback. Same fix in v10-native tv/app.js.
- 2026-12-04: Detail-page back button focus ring was a tall sliver (inline <a> around a block svg): `.ia` is
  now inline-block. Same in v10-native tv/app.css.
- 2026-12-04: Player menus (Sources, Audio, Subtitles, Fit) had no way out without a Back key: each now starts with
  a Back button. Same in v10-native tv/app.js.
- 2026-12-04: Owner: "Don't make the provider rank first" (app and browser). Auto now waits for the search and plays
  the best found source; the provider's copy is tried last (or first only when nothing was found). In the app the
  provider's untagged copies lost their language head start (langTier 2 -> 1) in Sources.kt.
- 2026-12-04: Detail pages show the TMDB poster when found (provider covers are often cropped stills); app too.
  Owner: "English first by default": browser ranking now puts English-tagged copies first, untagged next, other
  languages last (the app already does this with audio_lang = en).
- 2026-12-04: Detail poster was stretched to the whole page height (flex stretch), so it looked huge and cropped:
  `.dbody .pimg` is now align-self: flex-start (26rem x 39rem, 2:3). Same in v10-native tv/app.css.
- 2026-12-04: Similar-movie posters were too tall and cropped: the detail poster rule (`.dbody .pimg`, 39rem tall)
  also hit the cards inside the page. Now `.dbody > .pimg`. Same in v10-native tv/app.css.
- 2026-12-04: Owner: mostly Hindi sources -> added the app's English sources, MovieBox and Movy, via
  functions/api/en.js (their APIs need signed headers, so the API calls run on Cloudflare; only JSON comes back,
  video stays host -> browser: owner OK'd "once the movie/tv shows isn't passing through cloudflare"). Original audio
  + an English dub; DASH skipped (no player). HLS links are now probed too (playlist readable = keep).
  Movy cipher checked against a Java copy of the Kotlin; HMAC-MD5 against Node. APIs unreachable from the sandbox:
  untested live. Their CDNs may want the app's Referer, in which case the probe drops them.
- 2026-12-04: MovieBox/Movy via Cloudflare is a dead end, removed (functions/api/en.js deleted). Live trace:
  MovieBox answers every Cloudflare request "403 Service not available in current region" (it blocks the data-centre
  IPs, not Jamaica: the app works from the phone), Movy answers 429 even after a retry. A browser can't call them
  either (no CORS, signed headers). Don't retry this. English sources in a browser need sites that allow it.
- 2026-12-04: Owner: try yoruix/nuvio-providers in the browser first. Added Vidlink (enc-dec.app id -> vidlink.pro
  API) and Vidnest (first.vidnest.fun, 6 servers, AES-GCM: local WebCrypto guess, else aesdec.nuvioapp.space;
  their own proxy for flashstream/lethe CDNs). /api/page now passes Origin; get() falls back to it on 401/403.
  Untested live (sites unreachable from the sandbox). Next candidates: UHDMovies, MoviesMod (driveseed chain needs
  POST forms -> /api/page would need POST), Cinevibe, YFlix. Skip DahmerMovies (a.111477.xyz, Wing filters it).
- 2026-12-04: Owner doesn't speak Hindi. Removed Hindmoviez and VegaMovies (mostly Indian films) in app and /play.
  HdHub, 4KHDHub, HDhub4u, Movies4u kept (Hollywood releases are English or Hindi+English). Dual audio plays the
  English track by default (preferEnglish() on loadedmetadata: hls.js tracks or video.audioTracks). Browsers with no
  audioTracks API (Chrome, Firefox) can't switch, so there Hindi/dual non-HLS copies are hidden (backend.js).
  MovieBox (app) skips Indian-language dubs.
- 2026-12-04: Live on an http provider still failed after the owner set Chrome "Insecure content: Allow". The live
  error is now tested, not guessed (PLAY.liveError(id) is async): no-cors fetch fails = http blocked; cors fetch fails
  = provider has no CORS (mpegts.js/hls.js can't read it; only the app or a native-HLS browser can play it).
  Browsers with their own HLS player (canPlayType m3u8) now play the .m3u8 natively first (no CORS needed).
- 2026-12-04: Owner's console with Insecure content allowed: Chrome played the .m3u8 natively (canPlayType says yes)
  and the provider answered ERR_CONNECTION_RESET. Mixed content was only a warning, so the provider itself drops
  browser connections (likely blocks browser User-Agents, or a one-connection limit while another device plays).
  Native HLS failure now falls back to mpegts.js/hls.js. No fix without proxying video (not allowed).
- 2026-12-17: Player work (owner: "the player needs a whole lot of work"). app.js now differs from v11 tv/app.js here:
  - Close on live did nothing on the Live page: closePlayer() shrank to the preview, then the same click bubbled to
    #player's "click the preview = full screen" handler. That handler now ignores clicks inside #osd; tapping the
    picture shows/hides the controls (phones/mice).
  - Controls are round icon buttons (roundBtn/setRound; the focused one names itself above). Live: Back (to the
    preview), Previous/Next channel, Play/Pause, Mute, Audio, Subtitles, Guide, Favorite, Full screen, Close (stops).
    Movies/episodes gained Mute. Live D-pad: hidden controls = up/down zap, any other key shows them; Back closes a
    menu, then the controls, then the player.
  - TV remote Back left /play (TV browsers map it to history back). A spare history entry (armBack/popstate) runs the
    page's Back instead; keydown handler is now press(k). Verified: Back x2 with no key between stays on the page.
  - Guide was empty: /play used the provider's get_short_epg only. Now like core lib.rs epg(): the app's own guide
    (raw.githubusercontent.com/kxng1080xx/ZIPTVPRO/epg-data, index.json + ch/<file>.json, CORS open) first, matched
    with ports of logo_key/KeyIndex::lookup in titles.js (check: node scripts/check-play-guide.mjs), then the
    provider's get_simple_data_table. Channel items carry raw (provider name) and epg (epg_channel_id / tvg-id).
  - Not done on v10-native tv/app.js.
- 2026-12-19: Live froze 5-15 s in on a Samsung TV (/play, Tizen's own HLS player, straight from the provider): the
  provider cuts the session and nothing on the page reopened it (the app's LiveReader relay does this, the web has
  none). watchLive(): a channel that played then stops moving 2 s is reopened (startLive(c, retries)); 5 in a row
  that bring back under 1 s of picture -> toast (30 s gave up after ~1 min on a provider cutting every 5-15 s).
  Not device-tested. Found: an http provider on https /play plays live through /api/proxy (backend.js path()),
  i.e. video through Cloudflare, against the rule above; likely why both Chrome and the TV freeze. Owner to decide.
  Seamless needs a relay: the PC's /tv page with .ts through LiveReader (offered, not done).
- 2026-12-20: Phone layout (portrait, width <= 600px) in web.css only, app.css untouched: 1rem = 9px (was ~4.9px),
  tabs in a floating bar at the bottom, Live stacks preview over the list, details put the poster above the text,
  3-column catalogs, smaller episode stills, hourly guide labels, smaller player buttons. On touch only the open tab
  lights up (a focused one stayed white). Checked with headless Chrome at 390x844 and 844x390 on a mock provider.

## Todo / ideas
- Check on the live site which scrapers return links (the sandbox can't reach the sites).
- 2026-12-22: Watch Together (owner: "also make watch together available from the /play screen"). watch.js hosts and joins the
  app's rooms: only room state goes through Cloudflare, each side's video still comes from its own host. Hooks in app.js:
  `PLAY.watch.can(id)` + `WATCH.host/menu` on the movie page, the series page and the player. backend.js keeps the
  provider address as written (`server`), because the app hashes it with its port and `u.origin` drops ":80". Not offered for
  an M3U's own titles (their ids exist only in this browser). Checked with two headless Chromes on a mock provider and the
  real functions/api/watch.js: join, start, seek, pause, wrong code/provider, host closing. Not tried against the live app.
- 2026-12-22: Continue watching: an X on every card and "See all" (viewStarted), like the app. The X only hides the card
  (`PLAY.removeContinue`, localStorage `cwRemoved`: id -> when); the position stays and watching it again brings it back.
  This browser only: a paired app keeps its own list. The PC's /tv page has no `PLAY.removeContinue`, so no X there.
  Remote: Up from a card = its X, Up again = See all (`_x`, `_card`, `_up` in move()).
- 2026-12-22: Movies/Series filters: rating (5+ to 9+), year/decade and order next to show/genre, plus Clear; same rules as
  the app's Filters.kt (refine() in app.js). With one set, Cinemeta is read deeper (up to 40 pages; a year or decade has its
  own catalogs) and, without a genre, the whole playlist joins in. A provider rating of 0 or 10 means "none": Cinemeta's is used.
- 2026-12-22: Search redesigned with the app's (SearchScreen.kt): recent searches (localStorage `zp.recentSearches`, 10), genre
  tiles (they set the Movies genre filter) and popular rows until you type; then chips with counts (each a full grid), a top
  result (nameScore, then rating; a channel goes first only when its name answers better) and a row per kind. Back: grid ->
  all -> start page -> Home; from a title it returns to the search. No letter pad here: browsers open their own keyboard.
- 2026-12-22: New logo (play button split by a bolt + signal waves; master build/logo.svg). play.html has it inline twice: the header
  and `#boot`, the opening animation (same as the app's Logo.kt), removed by booted() in app.js once Home has data or another
  page opens. Icons: /landing/logo.png (192) and logo-512.png (full bleed, for iOS and maskable).
