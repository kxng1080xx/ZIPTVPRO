/**
 * App sync endpoint (PC + APK). Cross-origin — the apps load from file://, the
 * capacitor:// scheme, or the web build, so CORS is open. It is scoped to a
 * single device_id and never exposes other devices' data.
 *
 * Cloudflare Pages Functions port of api/device.js (Vercel) — see that file's
 * header comment for the full request/response shapes; logic is unchanged,
 * only the (req, res) -> (request, env) / Response plumbing differs.
 */
import { sb, supabaseConfigured } from '../_supabase.js';
import { json, preflight, readJson, errorResponse } from '../_util.js';

export async function onRequestOptions() {
  return preflight();
}

export async function onRequestPost({ request, env }) {
  if (!supabaseConfigured(env)) return json({ error: 'Server not configured.' }, 500);

  try {
    const b = await readJson(request);
    const deviceId = String(b.device_id || '').trim().toUpperCase();
    if (!deviceId || !/^[A-Z0-9]{4,12}$/.test(deviceId)) {
      return json({ error: 'Valid device_id required' }, 400);
    }

    if (b.action === 'pair') return await pair(env, deviceId, b.companion_code);
    if (b.action === 'unpair') return await unpair(env, deviceId);
    if (b.action === 'add_playlist') return await addPlaylist(env, deviceId, b);
    if (b.action === 'remove_playlist') return await removeManagedPlaylist(env, deviceId, b.playlist_id);
    if (b.action === 'update_playlist') return await updateManagedPlaylist(env, deviceId, b);
    if (b.action === 'log') {
      // b.lines: only the lines added since the last upload (/play). Kept forever-ish in R2 (binding LOGS), one
      // object per upload, so nothing is overwritten: play/<device>/<UTC day>/<UTC time>-<rand>.log.
      // r2: true tells the sender it may forget those lines; without the binding they wait in the browser.
      let r2 = false;
      if (b.lines && env.LOGS) {
        const now = new Date().toISOString();
        await env.LOGS.put(`play/${deviceId}/${now.slice(0, 10)}/${now}-${crypto.randomUUID().slice(0, 8)}.log`,
          String(b.lines).slice(-300000), { httpMetadata: { contentType: 'text/plain; charset=utf-8' } });
        r2 = true;
      }
      // The whole recent log (newest at the end), replaced on each upload; /connect's "Download log".
      if (b.log) {
        await sb(env, '/device_logs?on_conflict=device_id', {
          method: 'POST',
          prefer: 'resolution=merge-duplicates,return=minimal',
          body: { device_id: deviceId, log: String(b.log).slice(-300000), updated_at: new Date().toISOString() }
        }).catch(() => {}); // R2 is the record that matters; this copy is a convenience
      }
      return json({ ok: true, r2 });
    }
    if (b.action === 'remove_all_playlists') {
      // Scoped to this device_id only — same trust boundary as remove_playlist.
      await sb(env, `/playlists?device_id=eq.${encodeURIComponent(deviceId)}`, { method: 'DELETE', prefer: 'return=minimal' });
      return json({ ok: true });
    }

    // Heartbeat upsert: only touch heartbeat fields. merge-duplicates updates
    // just the supplied columns, so admin fields (label/expires_at/status) and
    // table defaults (status 'pending' on first insert) are preserved.
    await sb(env, '/devices?on_conflict=device_id', {
      method: 'POST',
      prefer: 'resolution=merge-duplicates,return=minimal',
      body: {
        device_id: deviceId,
        platform: normalizePlatform(b.platform),
        app_version: b.app_version || null,
        last_seen: new Date().toISOString()
      }
    });

    // Client-reported runtime error (compat.js capture) — stored separately and
    // best-effort so registration never breaks if the columns don't exist yet.
    if (b.last_error) {
      try {
        await sb(env, `/devices?device_id=eq.${encodeURIComponent(deviceId)}`, {
          method: 'PATCH',
          prefer: 'return=minimal',
          body: {
            last_error: String(b.last_error).slice(0, 300),
            last_error_at: b.last_error_at || new Date().toISOString()
          }
        });
      } catch { /* diagnostic only */ }
    }

    // Pull the device + its playlists.
    const rows = await sb(env,
      `/devices?device_id=eq.${encodeURIComponent(deviceId)}` +
      `&select=device_id,label,expires_at,status,archived,companion_device,playlists(id,name,type,server_url,username,password,hidden_tabs,hidden_categories)`
    );
    const dev = rows && rows[0];
    if (!dev) return json({ status: 'pending', playlists: [] });

    const expired = !!dev.expires_at && new Date(dev.expires_at) < new Date();

    // Companion link (must be mutual; a one-sided link — e.g. the other device
    // was deleted or re-paired — is healed by clearing this side).
    let companion = null;
    if (dev.companion_device) {
      try {
        const cRows = await sb(env,
          `/devices?device_id=eq.${encodeURIComponent(dev.companion_device)}` +
          `&select=device_id,label,platform,companion_device`
        );
        const c = cRows && cRows[0];
        if (c && c.companion_device === dev.device_id) {
          companion = { device_id: c.device_id, platform: c.platform || 'unknown', label: c.label || null };
        } else {
          await sb(env, `/devices?device_id=eq.${encodeURIComponent(dev.device_id)}`, {
            method: 'PATCH', body: { companion_device: null }, prefer: 'return=minimal'
          });
        }
      } catch { /* companion info is best-effort */ }
    }

    // Websites added as tabs on /connect. Separate + best-effort, like last_error, so check-ins
    // keep working before the web_tabs column exists.
    let web_tabs = [];
    try {
      const t = await sb(env, `/devices?device_id=eq.${encodeURIComponent(dev.device_id)}&select=web_tabs`);
      if (t && t[0] && Array.isArray(t[0].web_tabs)) web_tabs = t[0].web_tabs;
    } catch { /* optional */ }

    let notice = '';
    let vpn = null;
    try {
      const cfg = await sb(env, '/app_config?id=eq.1&select=expiry_notice,contact_info,vpn_enabled,vpn_version,vpn_ovpn,vpn_username,vpn_password');
      const c = (cfg && cfg[0]) || {};
      if (expired) {
        notice = [c.expiry_notice, c.contact_info].filter(Boolean).join('\n');
      }
      vpn = {
        enabled: !!c.vpn_enabled,
        version: c.vpn_version || 0,
        ovpn: c.vpn_ovpn || '',
        username: c.vpn_username || '',
        password: c.vpn_password || ''
      };
    } catch { /* config is best-effort */ }

    return json({
      status: expired ? 'expired' : (dev.status || 'active'),
      label: dev.label || null,
      expires_at: dev.expires_at || null,
      expired,
      notice,
      companion,
      vpn,
      web_tabs: expired ? [] : web_tabs,
      // 'tmdb' (no provider) entries only mean something to /play; the apps would try to log in to them.
      playlists: expired ? [] : (dev.playlists || []).filter((p) => p.type !== 'tmdb' || String(b.platform).toLowerCase() === 'web').map((p) => ({
        id: p.id,
        playlistName: p.name,
        type: p.type,
        server_url: p.server_url,
        username: p.username,
        password: p.password,
        hidden_tabs: p.hidden_tabs || [],
        hidden_categories: p.hidden_categories || []
      }))
    });
  } catch (err) {
    return errorResponse(err);
  }
}

/* --------------------------- companion pairing --------------------------- */

// Link two devices as companions. Rules: both must exist (have checked in),
// they must be different devices, and never two PCs (phone↔TV is apk↔apk,
// so that pair is allowed). Re-pairing replaces the old link on
// both sides, including a third device that pointed at either of them.
async function pair(env, deviceId, companionCode) {
  const compId = String(companionCode || '').trim().toUpperCase();
  if (!compId || !/^[A-Z0-9]{4,12}$/.test(compId)) {
    return json({ error: 'Enter the other device’s code.' }, 400);
  }
  if (compId === deviceId) {
    return json({ error: 'That is this device’s own code — enter the OTHER device’s code.' }, 400);
  }

  const rows = await sb(env,
    `/devices?device_id=in.(${encodeURIComponent(deviceId)},${encodeURIComponent(compId)})` +
    `&select=device_id,label,platform,companion_device`
  );
  const me = (rows || []).find((d) => d.device_id === deviceId);
  const other = (rows || []).find((d) => d.device_id === compId);
  if (!me) return json({ error: 'This device has not checked in yet — try again in a moment.' }, 400);
  if (!other) {
    return json({ error: `No device with code ${compId} found. Open ZIPTV on the other device first.` }, 404);
  }

  const myPlat = normalizePlatform(me.platform);
  const otherPlat = normalizePlatform(other.platform);
  if (myPlat === 'unknown' || otherPlat === 'unknown') {
    return json({ error: 'Both devices must run the ZIPTV app (PC or mobile) to pair.' }, 400);
  }
  if (myPlat === 'pc' && otherPlat === 'pc') {
    return json({ error: 'Two computers can’t be paired — pair a computer with a phone or TV.' }, 400);
  }

  // Detach any third devices that currently point at either side.
  for (const old of [me.companion_device, other.companion_device]) {
    if (old && old !== deviceId && old !== compId) {
      try {
        await sb(env, `/devices?device_id=eq.${encodeURIComponent(old)}`, {
          method: 'PATCH', body: { companion_device: null }, prefer: 'return=minimal'
        });
      } catch { /* best-effort */ }
    }
  }

  await sb(env, `/devices?device_id=eq.${encodeURIComponent(deviceId)}`, {
    method: 'PATCH', body: { companion_device: compId }, prefer: 'return=minimal'
  });
  await sb(env, `/devices?device_id=eq.${encodeURIComponent(compId)}`, {
    method: 'PATCH', body: { companion_device: deviceId }, prefer: 'return=minimal'
  });

  return json({
    ok: true,
    companion: { device_id: other.device_id, platform: otherPlat, label: other.label || null }
  });
}

// Remove the link from both sides.
async function unpair(env, deviceId) {
  const rows = await sb(env, `/devices?device_id=eq.${encodeURIComponent(deviceId)}&select=companion_device`);
  const comp = rows && rows[0] && rows[0].companion_device;
  await sb(env, `/devices?device_id=eq.${encodeURIComponent(deviceId)}`, {
    method: 'PATCH', body: { companion_device: null }, prefer: 'return=minimal'
  });
  if (comp) {
    try {
      await sb(env, `/devices?device_id=eq.${encodeURIComponent(comp)}&companion_device=eq.${encodeURIComponent(deviceId)}`, {
        method: 'PATCH', body: { companion_device: null }, prefer: 'return=minimal'
      });
    } catch { /* best-effort */ }
  }
  return json({ ok: true });
}

function normalizePlatform(p) {
  const s = String(p || '').toLowerCase();
  if (s === 'pc' || s === 'apk' || s === 'web') return s; // web = ziptvpro.pages.dev/play
  return 'unknown';
}

/* ------------------------ device-added playlists -------------------------- */

// A playlist added on-device via the hidden manual-login form (bypassing
// dashboard provisioning). Inserting it here — same table the dashboard
// writes to — means the next heartbeat's reconcile sees it as already
// "managed" and won't treat it as removed, while it still shows up for the
// admin to see/edit like any other playlist.
async function addPlaylist(env, deviceId, b) {
  const serverUrl = String(b.server_url || '').trim();
  const username = String(b.username || '').trim();
  const password = String(b.password || '');
  if (!serverUrl || !username || !password) {
    return json({ error: 'server_url, username, and password are required' }, 400);
  }

  // Make sure the device row exists so the playlists FK insert doesn't fail
  // if this fires before the device's first heartbeat has landed.
  await sb(env, '/devices?on_conflict=device_id', {
    method: 'POST',
    prefer: 'resolution=merge-duplicates,return=minimal',
    body: { device_id: deviceId }
  });

  const rows = await sb(env, '/playlists', {
    method: 'POST',
    prefer: 'return=representation',
    body: {
      device_id: deviceId,
      name: b.name || 'My Xtream Playlist',
      type: b.type || 'xtream',
      server_url: serverUrl,
      username,
      password,
      // Categories left out, chosen in the app when adding (ids as strings, like /connect saves them).
      hidden_categories: Array.isArray(b.hidden_categories) ? b.hidden_categories.slice(0, 5000).map(String) : []
    }
  });
  const row = rows && rows[0];
  return json({ ok: true, id: row ? row.id : null });
}

// Edit from the app: name and/or which categories sync. Only a row this device owns.
async function updateManagedPlaylist(env, deviceId, b) {
  const id = String(b.playlist_id || '').trim();
  if (!id) return json({ error: 'playlist_id required' }, 400);
  const patch = {};
  if (typeof b.name === 'string' && b.name.trim()) patch.name = b.name.trim().slice(0, 120);
  if (Array.isArray(b.hidden_categories)) patch.hidden_categories = b.hidden_categories.slice(0, 5000).map(String);
  if (!Object.keys(patch).length) return json({ ok: true });
  await sb(env, `/playlists?id=eq.${encodeURIComponent(id)}&device_id=eq.${encodeURIComponent(deviceId)}`, {
    method: 'PATCH', body: patch, prefer: 'return=minimal'
  });
  return json({ ok: true });
}

// Delete only removes a row this device owns (device_id must match), so a
// device can never delete another device's playlist by guessing an id.
async function removeManagedPlaylist(env, deviceId, playlistId) {
  const id = String(playlistId || '').trim();
  if (!id) return json({ error: 'playlist_id required' }, 400);
  await sb(env, `/playlists?id=eq.${encodeURIComponent(id)}&device_id=eq.${encodeURIComponent(deviceId)}`, {
    method: 'DELETE', prefer: 'return=minimal'
  });
  return json({ ok: true });
}
