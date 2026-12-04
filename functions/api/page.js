/* /api/page for /play's source finders: fetches ONE web page (HTML/JSON) of a source site that blocks browsers,
   with the headers the site expects (the app sends the same: Safari UA, Referer, Cookie). Text only, max 3 MB:
   anything that isn't text (a video file) is never passed on, only its final URL. Video stays host -> browser.
   ?url=<page>&h=<JSON {header: value}>&final=1 (final=1: just {"url","ok"} after redirects, no body). */
const UA = 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15';
const ALLOWED = ['accept', 'accept-language', 'referer', 'origin', 'cookie'];
const CORS = { 'Access-Control-Allow-Origin': '*', 'Access-Control-Expose-Headers': 'X-Final-Url' };

export async function onRequestGet({ request }) {
  const q = new URL(request.url).searchParams, target = q.get('url') || '';
  if (!/^https?:\/\//i.test(target)) return new Response('bad url', { status: 400, headers: CORS });
  const headers = { 'User-Agent': UA, Accept: 'text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8', 'Accept-Language': 'en-US,en;q=0.9' };
  try { for (const [k, v] of Object.entries(JSON.parse(q.get('h') || '{}'))) if (ALLOWED.includes(k.toLowerCase())) headers[k] = String(v); } catch (e) {}
  let r;
  try { r = await fetch(target, { headers, redirect: 'follow', signal: AbortSignal.timeout(10000) }); }
  catch (e) { return new Response('fetch failed', { status: 502, headers: CORS }); }
  const ct = (r.headers.get('content-type') || '').toLowerCase();
  const text = !ct || /text|json|xml|javascript/.test(ct);
  if (q.get('final') === '1' || !text) {
    r.body && r.body.cancel(); // never stream a video (or any binary) through here
    return new Response(JSON.stringify({ url: r.url, ok: r.ok, text }), { headers: { ...CORS, 'Content-Type': 'application/json' } });
  }
  const body = (await r.text()).slice(0, 3e6);
  return new Response(body, { status: r.status, headers: { ...CORS, 'Content-Type': ct || 'text/plain', 'X-Final-Url': r.url } });
}
