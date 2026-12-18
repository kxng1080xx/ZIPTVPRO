/* Title helpers ported from the v11 core (native/core/src: tmdb.rs clean_title, lib.rs match_key/fold,
   names.rs clean_channel_name). Used by the /play page (backend.js, scrapers.js, tmdb.js). */

const TAGS = [
  /^\s*[[({|]\s*[A-Za-z0-9 .+-]{1,18}\s*[\])}|]\s*/,
  /^\s*(?:VOD|MOVIES?|FILM|SERIES|LIVE|NEW|ENCORE|PREMIERE|4K|UHD|HD|FHD|SD)\s*[-:|]\s*/i,
  /^\s*[A-Za-z]{2,6}\s*\|\s*/,
  /^\s*(?:EN|ENG|US|USA|UK|GB|CA|CAN|AU|FR|DE|ES|IT|ITA|PT|BR|NL|AR|ARA|TR|RU|PL|IN|IND|VIP|MULTI)\s*[:\-–—]\s*/i,
];
const MARKERS = /[([](?:New|Repeat|R|Live|HD|FHD|UHD|4K|CC|SAP|Stereo|Subtitled|Premiere|Finale)[)\]]/gi;
const EPISODE = /\s*[-–—:]?\s*\b(?:S\d{1,2}\s*E\d{1,3}|Season\s*\d+\s*Episode\s*\d+)\b.*$/i;
const NOISE = /\b(?:4K|UHD|HDR10\+?|HDR|DV|DOLBY(?:\s*VISION)?|ATMOS|IMAX|3D|REMUX|BLU-?RAY|WEB-?(?:DL|RIP)|HD-?RIP|DVD-?RIP|BR-?RIP|HDTS|CAM|x26[45]|H\.?26[45]|HEVC|AVC|AAC|DTS|DD5\.1|MULTI|DUAL|VOSTFR|LATINO|CASTELLANO|SUB(?:BED|S)?|DUB(?:BED)?|1080[pi]|720[pi]|2160[pi]|480[pi])\b/gi;

/** "EN - The Drop (2024) 1080p" -> ["The Drop", "2024"]. */
export function cleanTitle(raw) {
  let s = String(raw || '');
  for (let i = 0; i < 4; i++) {
    const before = s;
    for (const re of TAGS) s = s.replace(re, '');
    if (s === before) break;
  }
  s = s.replace(MARKERS, ' ').replace(EPISODE, ' ');
  let year = null;
  const p = /\((19\d{2}|20\d{2})\)/.exec(s);
  if (p) { year = p[1]; s = s.replace(p[0], ' '); } else {
    const all = [...s.matchAll(/\b(19\d{2}|20\d{2})\b/g)], m = all[all.length - 1];
    if (m) { year = m[1]; s = s.slice(0, m.index) + ' ' + s.slice(m.index + 4); }
  }
  s = s.replace(NOISE, ' ').replace(/[[\](){}]/g, ' ').replace(/\s*[-–—_]+\s*$/, ' ');
  return [s.replace(/\s{2,}/g, ' ').trim(), year];
}

/** Lowercase, accents folded ("Café" -> "cafe"). */
export const fold = s => String(s || '').toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '');

/** Letters/digits only, lowercase, accents folded: "Amélie!" -> "amelie". */
export const matchKey = s => fold(s).replace(/[^\p{L}\p{N}]/gu, '');

const COUNTRY_WORDS = 'USA|US|UK|GB|GBR|ENG|CA|CAN|AU|AUS|NZ|NZL|IE|IRL|UAE|AE|ZA|RSA|IN|IND|PK|PAK|PH|PHL';
const COUNTRIES_2 = 'US|UK|GB|CA|AU|NZ|IE|AR|BR|MX|DE|FR|ES|IT|PT|NL|BE|CH|PL|TR|GR|RO|SE|NO|DK|FI|IN|PK|ZA|EG|SA|AE|QA|KW|IL|RU|UA|CZ|SK|HU|HR|RS|BG|PH|MY|SG|TH|VN|KR|JP|CN|HK|TW|CL|CO|PE|VE|EC|UY|PY|BO|CR|PA|DO|JM|TT';
const CH = {
  extinf: /^\s*#EXTINF:[^,]*,\s*/, bracket: /^[[({]\s*[^\])}]{1,12}\s*[\])}]\s*/, pipe: /^\|[^|]{1,12}\|\s*/,
  caps: /^[A-Z]{2,4}(?:\s[A-Z]{2,12}){0,2}\s*[:|]\s*/, dash: new RegExp(`^(?:${COUNTRY_WORDS})\\s*[-–—]\\s*`),
  bare: new RegExp(`^(?:${COUNTRIES_2})\\s+`), emoji: /^(?:[\u{1F1E6}-\u{1F1FF}\u{1F300}-\u{1FAFF}\u{2600}-\u{27BF}\u{2B00}-\u{2BFF}️‍]+\s*)+/u,
  sep: /^(?:\|\s+|[\s\-–—:•·.]+)+/, suffix: new RegExp(`\\s*[|:]\\s*(?:${COUNTRY_WORDS})\\s*$`, 'i'),
};
const ifFollowed = (re, s) => { const m = re.exec(s); return m && s.slice(m[0].length).trim() ? s.slice(m[0].length) : s; };

/** "US| ESPN HD" / "[UK] Sky One" / "🇺🇸 FOX | USA" -> the channel's own name. */
export function cleanChannelName(raw) {
  raw = String(raw || '');
  let s = raw;
  const m = CH.suffix.exec(s);
  if (m && s.slice(0, m.index).trim()) s = s.slice(0, m.index);
  for (let i = 0; i < 4; i++) {
    const before = s;
    s = s.trimStart().replace(CH.extinf, '').replace(CH.bracket, '').replace(CH.pipe, '').replace(CH.caps, '');
    s = ifFollowed(CH.bare, ifFollowed(CH.dash, s)).replace(CH.emoji, '').replace(CH.sep, '');
    if (s === before) break;
  }
  s = s.replace(/\s{2,}/g, ' ').trim();
  return s || raw.trim();
}

/** Port of logo_key (names.rs): the key the app's own guide index is built on. "US: CNN HD" -> { name: 'cnn', cc: 'us' }. */
const CC_ALIAS = { uk: 'gb', eng: 'gb', usa: 'us', can: 'ca', aus: 'au', uae: 'ae' };
export function logoKey(raw) {
  raw = String(raw || '');
  // "CNN | USA": the country at the end counts like a prefix ("USA: CNN").
  const m = CH.suffix.exec(raw), tail = m && raw.slice(0, m.index).trim() ? m : null;
  let s = (tail ? raw.slice(0, tail.index) : raw).toLowerCase();
  let cc = tail ? tail[0].replace(/^[\s|:]+|[\s|:]+$/g, '').toLowerCase() : '';
  cc = cc === 'gbr' ? 'gb' : CC_ALIAS[cc] || cc;
  for (let i = 0; i < 3; i++) {
    const k = /^\W*([a-z]{2,3})\W*(?:[:|\]]|\s[-–—])\s*/.exec(s);
    if (!k) break;
    cc = CC_ALIAS[k[1]] || k[1];
    s = s.slice(k[0].length);
  }
  const name = s.replace(/\([^)]*\)|\[[^\]]*\]/g, ' ').replace(/\b(?:f?hd|uhd|sd|4k|8k|hevc|h\.?26[45]|\d{3,4}p|raw|backup|vip)\b/g, ' ').replace(/[^a-z0-9+]/g, '');
  return { name, cc: cc.length === 2 ? cc : '' };
}

/** Port of KeyIndex::lookup (epg.rs): the guide file for a channel. epg_channel_id first (exact), then name + country,
    then name; providers and guides disagree on a trailing "TV" ("Cozi" vs "Cozi TV"), so both spellings are tried. */
export function guideFile(idx, name, epgId) {
  if (!idx) return null;
  const id = epgId && (idx.ids || {})[String(epgId).toLowerCase().split('@')[0]];
  if (id != null) return idx.urls[id] ?? null;
  const { name: key, cc } = logoKey(name);
  if (!key) return null;
  const alt = key.endsWith('tv') && key.length > 2 ? key.slice(0, -2) : key + 'tv', names = idx.names || {};
  const get = k => (cc ? names[k + '.' + cc] : undefined) ?? names[k];
  const i = get(key) ?? get(alt);
  return i == null ? null : idx.urls[i] ?? null;
}
