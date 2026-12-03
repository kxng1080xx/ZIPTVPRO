/* /api/config for /play: the TMDB read token (Pages env TMDB_TOKEN) so the browser can ask TMDB itself.
   Read-only, the same token the APK ships with. No movie/TV data passes through here. */
export function onRequestGet({ env }) {
  return new Response(JSON.stringify({ tmdbToken: env.TMDB_TOKEN || '' }), {
    headers: { 'Content-Type': 'application/json', 'Cache-Control': 'public, max-age=3600' },
  });
}
