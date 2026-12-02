/**
 * Android: "Open on TV". Backs window.appHost.share (the share panel in
 * share-tunnel.js) with TvServerPlugin.java, which serves this app to a smart TV's
 * browser on the LAN. Side-effect module; no-op off Android or on Electron.
 */
import { Capacitor, registerPlugin } from '@capacitor/core';

const isAndroid = (() => {
  try { return Capacitor.isNativePlatform() && Capacitor.getPlatform() === 'android'; } catch (e) { return false; }
})();

if (isAndroid && !(window.appHost && window.appHost.share)) {
  const TvServer = registerPlugin('TvServer');
  const listeners = new Set();
  const emit = (s) => { listeners.forEach((cb) => { try { cb(s); } catch (e) {} }); return s; };
  // Stop pressed on the ongoing notification.
  TvServer.addListener('state', emit);

  // Persistent so a bookmark on the TV keeps working. No look-alike chars (TV remote typing).
  const token = () => {
    let t = localStorage.getItem('tvserver_token');
    if (!t) {
      const abc = 'abcdefghjkmnpqrstuvwxyz23456789';
      t = Array.from(crypto.getRandomValues(new Uint8Array(6)), (b) => abc[b % abc.length]).join('');
      localStorage.setItem('tvserver_token', t);
    }
    return t;
  };

  window.appHost = window.appHost || {};
  window.appHost.share = {
    kind: 'tv',
    get: () => TvServer.get(),
    start: async () => {
      // Android 13+ hides the ongoing notification without this permission.
      try { await registerPlugin('Cast').requestNotificationPermission(); } catch (e) {}
      try {
        return emit(await TvServer.start({
          token: token(),
          playlists: localStorage.getItem('xtream_playlists') || '[]',
          activeId: localStorage.getItem('xtream_active_id') || '',
        }));
      } catch (e) {
        return emit({ running: false, connecting: false, shareUrl: '', error: (e && e.message) || 'Could not start' });
      }
    },
    stop: async () => emit(await TvServer.stop()),
    onChange: (cb) => { listeners.add(cb); return () => listeners.delete(cb); },
  };
}
