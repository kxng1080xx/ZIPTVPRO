/**
 * Admin dashboard backend for /connect.
 *
 * Same-origin only (served from the Vercel app). All actions except `login`
 * require a valid Bearer token issued by `login`.
 *
 *   POST /api/admin?action=login            { password } -> { token }
 *   GET  /api/admin?action=devices          [&archived=1] -> { devices: [...] }
 *   POST /api/admin?action=update-device    { device_id, label?, expires_at?, archived? }
 *   POST /api/admin?action=add-playlist     { device_id, name, type, server_url, username, password, hidden_tabs?, hidden_categories? }
 *   POST /api/admin?action=preview-categories { server_url, username, password } -> { live, movie, series }
 *   POST /api/admin?action=remove-playlist  { id }
 *   POST /api/admin?action=delete-device    { device_id }
 *   GET  /api/admin?action=config           -> { config }
 *   POST /api/admin?action=config           { expiry_notice?, contact_info?, saved_playlists? }
 */
import { sb, supabaseConfigured } from './_supabase.js';
import { issueToken, verifyRequest, authConfigured } from './_auth.js';

export default async function handler(req, res) {
  const action = (req.query && req.query.action) || '';

  try {
    // ---- Login: exchange password for a session token -----------------------
    if (action === 'login') {
      if (req.method !== 'POST') return res.status(405).json({ error: 'Method not allowed' });
      if (!authConfigured()) return res.status(500).json({ error: 'ADMIN_PASSWORD not set on the server.' });
      const body = await readBody(req);
      const token = issueToken(body.password);
      if (!token) return res.status(401).json({ error: 'Incorrect password.' });
      return res.status(200).json({ token });
    }

    // ---- Everything else requires a valid token ----------------------------
    if (!verifyRequest(req)) return res.status(401).json({ error: 'Unauthorized' });
    if (!supabaseConfigured()) return res.status(500).json({ error: 'Supabase env vars missing.' });

    // ---- List devices (with playlists) -------------------------------------
    if (action === 'devices' && req.method === 'GET') {
      const archived = req.query.archived === '1';
      const rows = await sb(
        `/devices?select=*,playlists(id,name,type,server_url,username,created_at,hidden_tabs,hidden_categories)` +
        `&archived=eq.${archived}&order=last_seen.desc.nullslast,created_at.desc`
      );
      return res.status(200).json({ devices: rows || [] });
    }

    // ---- Update a device (label / expiry / archive) ------------------------
    if (action === 'update-device' && req.method === 'POST') {
      const b = await readBody(req);
      if (!b.device_id) return res.status(400).json({ error: 'device_id required' });
      const patch = {};
      if ('label' in b) patch.label = b.label;
      if ('expires_at' in b) patch.expires_at = b.expires_at; // ISO string or null
      if ('archived' in b) patch.archived = !!b.archived;
      // Derive status from the new expiry when it changes.
      if ('expires_at' in b) {
        patch.status = b.expires_at && new Date(b.expires_at) < new Date() ? 'expired' : 'active';
      }
      const updated = await sb(`/devices?device_id=eq.${encodeURIComponent(b.device_id)}`, {
        method: 'PATCH', body: patch, prefer: 'return=representation'
      });
      return res.status(200).json({ device: updated && updated[0] });
    }

    // ---- Add a playlist to a device ----------------------------------------
    if (action === 'add-playlist' && req.method === 'POST') {
      const b = await readBody(req);
      // type 'tmdb' = "Login" on /connect: TMDB + scrapers on /play, no provider (empty credentials).
      if (b.type === 'tmdb' && b.device_id) Object.assign(b, { name: b.name || 'TMDB only', server_url: '', username: '', password: '' });
      else if (!b.device_id || !b.server_url || !b.username || !b.password) {
        return res.status(400).json({ error: 'device_id, server_url, username, password required' });
      }
      const row = {
        device_id: b.device_id,
        name: b.name || 'Playlist',
        type: b.type || 'xtream',
        server_url: b.server_url && normalizeHost(b.server_url),
        username: b.username,
        password: b.password
      };
      // Pre-add visibility: the admin picked what to sync before creating the
      // playlist, so the device never mirrors the full library first.
      if (Array.isArray(b.hidden_tabs)) row.hidden_tabs = b.hidden_tabs;
      if (Array.isArray(b.hidden_categories)) row.hidden_categories = b.hidden_categories;
      const created = await sb('/playlists', { method: 'POST', body: row, prefer: 'return=representation' });
      // Promote a brand-new device from 'pending' to 'active' so the app begins
      // mirroring (including removals). Best-effort — don't fail the add on this.
      try {
        await sb(`/devices?device_id=eq.${encodeURIComponent(b.device_id)}&status=eq.pending`, {
          method: 'PATCH', body: { status: 'active' }, prefer: 'return=minimal'
        });
      } catch (e) { /* ignore */ }
      return res.status(200).json({ playlist: created && created[0] });
    }

    // ---- Remove a playlist --------------------------------------------------
    if (action === 'remove-playlist' && req.method === 'POST') {
      const b = await readBody(req);
      if (!b.id) return res.status(400).json({ error: 'id required' });
      await sb(`/playlists?id=eq.${encodeURIComponent(b.id)}`, { method: 'DELETE' });
      return res.status(200).json({ ok: true });
    }
 
    // ---- Update a playlist (tabs & categories visibility) ------------------
    if (action === 'update-playlist' && req.method === 'POST') {
      const b = await readBody(req);
      if (!b.id) return res.status(400).json({ error: 'id required' });
      const patch = {};
      if ('name' in b) patch.name = b.name;
      if ('hidden_tabs' in b) patch.hidden_tabs = b.hidden_tabs;
      if ('hidden_categories' in b) patch.hidden_categories = b.hidden_categories;
      const updated = await sb(`/playlists?id=eq.${encodeURIComponent(b.id)}`, {
        method: 'PATCH', body: patch, prefer: 'return=representation'
      });
      return res.status(200).json({ playlist: updated && updated[0] });
    }

    // ---- Fetch categories for a playlist (server-side, keeping password secure)
    if (action === 'playlist-categories' && req.method === 'GET') {
      const id = req.query.id;
      if (!id) return res.status(400).json({ error: 'id required' });

      const rows = await sb(`/playlists?id=eq.${encodeURIComponent(id)}&select=*`);
      const pl = rows && rows[0];
      if (!pl) return res.status(404).json({ error: 'Playlist not found' });

      try {
        return res.status(200).json(await fetchXtreamCategories(pl.server_url, pl.username, pl.password));
      } catch (err) {
        return res.status(500).json({ error: `Failed to fetch categories: ${err.message}` });
      }
    }

    // ---- Fetch categories from raw credentials (pre-add visibility picker) ----
    // POST so the password travels in the body, not in a logged query string.
    if (action === 'preview-categories' && req.method === 'POST') {
      const b = await readBody(req);
      if (!b.server_url || !b.username || !b.password) {
        return res.status(400).json({ error: 'server_url, username, password required' });
      }
      try {
        return res.status(200).json(await fetchXtreamCategories(normalizeHost(b.server_url), b.username, b.password));
      } catch (err) {
        return res.status(500).json({ error: `Failed to fetch categories: ${err.message}` });
      }
    }

    // ---- Delete a device (and its playlists via cascade) -------------------
    if (action === 'delete-device' && req.method === 'POST') {
      const b = await readBody(req);
      if (!b.device_id) return res.status(400).json({ error: 'device_id required' });
      await sb(`/devices?device_id=eq.${encodeURIComponent(b.device_id)}`, { method: 'DELETE' });
      return res.status(200).json({ ok: true });
    }

    // ---- Config (expiry notice / contact / vpn) ----------------------------
    if (action === 'config' && req.method === 'GET') {
      const rows = await sb('/app_config?id=eq.1&select=*');
      return res.status(200).json({ config: (rows && rows[0]) || {} });
    }
    if (action === 'config' && req.method === 'POST') {
      const b = await readBody(req);
      const patch = { updated_at: new Date().toISOString() };
      if ('expiry_notice' in b) patch.expiry_notice = b.expiry_notice;
      if ('contact_info' in b) patch.contact_info = b.contact_info;
      if ('vpn_enabled' in b) patch.vpn_enabled = !!b.vpn_enabled;
      if ('vpn_ovpn' in b) {
        patch.vpn_ovpn = String(b.vpn_ovpn || '');
        patch.vpn_version = Date.now();
        patch.vpn_updated_at = new Date().toISOString();
      }
      if ('vpn_username' in b) patch.vpn_username = String(b.vpn_username || '').trim();
      if ('vpn_password' in b) patch.vpn_password = String(b.vpn_password || '').trim();
      // Reusable playlist credentials for device setup. Admin-only: the
      // device endpoint never selects this column, so it can't leak to apps.
      if ('saved_playlists' in b) {
        patch.saved_playlists = (Array.isArray(b.saved_playlists) ? b.saved_playlists : [])
          .filter(p => p && p.server_url && p.username && p.password)
          .map(p => ({
            name: String(p.name || 'Playlist'),
            type: 'xtream',
            server_url: normalizeHost(p.server_url),
            username: String(p.username),
            password: String(p.password)
          }));
      }
      const updated = await sb('/app_config?id=eq.1', {
        method: 'PATCH', body: patch, prefer: 'return=representation'
      });
      return res.status(200).json({ config: updated && updated[0] });
    }

    return res.status(400).json({ error: 'Unknown action' });
  } catch (err) {
    return res.status(err.status || 500).json({ error: err.message || 'Server error' });
  }
}

// Xtream categories for all three tabs, in parallel. A tab whose call fails
// comes back empty rather than failing the whole request.
async function fetchXtreamCategories(serverUrl, username, password) {
  const fetchCats = async (act) => {
    const url = `${serverUrl}/player_api.php?username=${encodeURIComponent(username)}&password=${encodeURIComponent(password)}&action=${act}`;
    const response = await fetch(url, { signal: AbortSignal.timeout(10000) });
    if (!response.ok) throw new Error(`Xtream status ${response.status}`);
    const data = await response.json();
    return Array.isArray(data) ? data : [];
  };
  const [live, movie, series] = await Promise.all([
    fetchCats('get_live_categories').catch(() => []),
    fetchCats('get_vod_categories').catch(() => []),
    fetchCats('get_series_categories').catch(() => [])
  ]);
  return { live, movie, series };
}

function normalizeHost(h) {
  let s = String(h || '').trim();
  if (!/^https?:\/\//i.test(s)) s = 'http://' + s;
  if (s.endsWith('/')) s = s.slice(0, -1);
  return s;
}

async function readBody(req) {
  if (req.body && typeof req.body === 'object') return req.body;
  const chunks = [];
  for await (const c of req) chunks.push(c);
  if (!chunks.length) return {};
  try { return JSON.parse(Buffer.concat(chunks).toString()); } catch { return {}; }
}
