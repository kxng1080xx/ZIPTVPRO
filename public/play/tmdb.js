/* TMDB for /play (port of native/core/src/tmdb.rs), called straight from the browser (TMDB allows it).
   The read token comes from /api/config (Pages env TMDB_TOKEN; the same read-only token the APK ships with).
   No token = every lookup is null and /play just shows less detail. */
import { cleanTitle } from './titles.js';

let token = null;
const getToken = () => token || (token = fetch('/api/config').then(r => r.json()).then(j => j.tmdbToken || '').catch(() => ''));

const API = 'https://api.themoviedb.org/3', IMG = 'https://image.tmdb.org/t/p';
const enc = encodeURIComponent;
const memo = new Map(); // this page's session

export async function tm(path) {
  const t = await getToken();
  if (!t) return null;
  if (memo.has(path)) return memo.get(path);
  const r = await fetch(API + path, { headers: { Authorization: 'Bearer ' + t } }).catch(() => null);
  const j = r && r.ok ? await r.json().catch(() => null) : null;
  if (j) { if (memo.size > 500) memo.clear(); memo.set(path, j); }
  return j;
}

const img = (p, size) => (p ? `${IMG}/${size}${p}` : null);
const names = a => (Array.isArray(a) ? a.map(x => x.name).filter(Boolean) : []);
const related = v => ({ title: v.title || '', year: (v.release_date || '').slice(0, 4) || null });

/** TMDB id of the best search hit: among the top 8, an exact title, then the most votes, then TMDB's order. */
export async function search(tv, rawTitle, rawYear) {
  const [query, y] = cleanTitle(rawTitle);
  if (!query) return 0;
  const year = (rawYear || '').trim() || y || '';
  const s = await tm(`/search/${tv ? 'tv' : 'movie'}?query=${enc(query)}&${tv ? 'first_air_date_year' : 'year'}=${enc(year)}&include_adult=false`);
  const q = query.toLowerCase();
  let best = null, key = null;
  ((s && s.results) || []).slice(0, 8).forEach((r, i) => {
    const k = [((tv ? r.name : r.title) || '').toLowerCase() === q ? 1 : 0, r.vote_count || 0, -i];
    if (!key || k[0] > key[0] || (k[0] === key[0] && (k[1] > key[1] || (k[1] === key[1] && k[2] > key[2])))) { best = r; key = k; }
  });
  return (best && best.id) || 0;
}

export async function details(tv, id) {
  const append = tv ? 'credits,aggregate_credits,videos,external_ids' : 'credits,videos,external_ids,recommendations';
  return tm(`/${tv ? 'tv' : 'movie'}/${id}?append_to_response=${append}`);
}

/** The app's Meta (title, overview, cast, trailer, related titles...) or null. */
export async function lookup(tv, title, year) {
  const id = await search(tv, title, year);
  const d = id && (await details(tv, id));
  if (!d) return null;
  const castList = (d.credits && d.credits.cast && d.credits.cast.length ? d.credits.cast : (d.aggregate_credits && d.aggregate_credits.cast)) || [];
  const vids = ((d.videos && d.videos.results) || []).filter(v => v.site === 'YouTube' && v.key);
  const vscore = v => (v.type === 'Trailer' ? 4 : v.type === 'Teaser' ? 2 : 0) + (v.official ? 1 : 0);
  const trailer = vids.reduce((b, v) => (!b || vscore(v) > vscore(b) ? v : b), null);
  let rel = [];
  if (!tv) {
    const c = d.belongs_to_collection && d.belongs_to_collection.id && (await tm(`/collection/${d.belongs_to_collection.id}`));
    const parts = ((c && c.parts) || []).filter(p => p.id !== id).map(related).sort((a, b) => String(a.year || '').localeCompare(String(b.year || '')));
    rel = parts.concat(((d.recommendations && d.recommendations.results) || []).slice(0, 20).map(related));
  }
  return {
    title: (tv ? d.name : d.title) || '', overview: d.overview || '', tagline: d.tagline || '', genres: names(d.genres), status: d.status || '',
    created_by: names(d.created_by),
    director: ((d.credits && d.credits.crew) || []).filter(c => c.job === 'Director').map(c => c.name),
    networks: names(d.networks), seasons: d.number_of_seasons || 0, episodes: d.number_of_episodes || 0,
    release_date: (tv ? d.first_air_date : d.release_date) || '',
    runtime: (tv ? (d.episode_run_time || [])[0] : d.runtime) || 0,
    rating: Math.round((d.vote_average || 0) * 10) / 10,
    poster: img(d.poster_path, 'w500'), backdrop: img(d.backdrop_path, 'w1280'),
    cast: castList.slice(0, 20).map(c => ({ id: c.id || 0, name: c.name || '', character: c.character || (c.roles && c.roles[0] && c.roles[0].character) || '', profile: img(c.profile_path, 'w185') })),
    trailer_key: trailer ? trailer.key : null, related: rel, tmdb_id: id,
    imdb_id: (d.external_ids && d.external_ids.imdb_id) || d.imdb_id || null,
  };
}

/** An actor's films, newest first. */
export async function personMovies(id) {
  const d = id > 0 && (await tm(`/person/${id}/movie_credits`));
  return ((d && d.cast) || []).map(related).sort((a, b) => String(b.year || '').localeCompare(String(a.year || '')));
}
