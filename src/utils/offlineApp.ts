/**
 * True when the page runs inside the bundled Android WebView shell
 * (`android/`), where every asset is local and there is no server.
 *
 * The native side adds the `AndroidOffline` JavascriptInterface before the
 * page loads. In an ordinary browser or the desktop app this is undefined, so
 * the normal server-backed UI stays exactly as it was.
 */
export const isOfflineApp = (): boolean => {
    if (typeof window === 'undefined') return false;
    return !!(window as unknown as { AndroidOffline?: unknown }).AndroidOffline;
};
