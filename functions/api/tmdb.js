/* /api/tmdb for /play: op=meta (details), op=related (collection + recommendations), op=person (an actor's films). */
import { lookup, tm, json } from '../_tmdb.js';

export async function onRequestGet({ request, env }) {
  const q = new URL(request.url).searchParams, op = q.get('op');
  if (op === 'meta') return json(await lookup(env, q.get('kind') === 'series', q.get('title') || '', q.get('year') || ''));
  if (op === 'related') {
    const m = await lookup(env, false, q.get('title') || '', q.get('year') || '');
    return json(m ? m.related : []);
  }
  if (op === 'person') {
    const id = parseInt(q.get('id'), 10);
    const d = id > 0 && (await tm(env, `/person/${id}/movie_credits`));
    const list = ((d && d.cast) || []).map(v => ({ title: v.title || '', year: (v.release_date || '').slice(0, 4) || null }));
    return json(list.sort((a, b) => String(b.year || '').localeCompare(String(a.year || ''))));
  }
  return json({ error: 'unknown op' }, 400);
}
