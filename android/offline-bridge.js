/*
 * Injected by MainActivity after each page load.
 *
 * 1. The app saves JSON/CSV/PDF/PNG/ICS files with a Blob URL and a hidden
 *    <a download>. Android WebView does not implement that download path, so
 *    remember the Blob behind each object URL and hand the bytes to the
 *    Android bridge instead.
 * 2. Keep the system bars in step with the app's own light/dark theme.
 */
(function () {
    'use strict';
    if (!window.AndroidOffline || window.__hrtOfflineBridge) return;
    window.__hrtOfflineBridge = true;

    var blobs = new Map();
    var originalCreate = URL.createObjectURL;
    var originalRevoke = URL.revokeObjectURL;
    var originalClick = HTMLAnchorElement.prototype.click;
    var originalDispatch = HTMLAnchorElement.prototype.dispatchEvent;

    URL.createObjectURL = function (object) {
        var url = originalCreate.call(URL, object);
        try {
            if (object && typeof object.size === 'number') blobs.set(url, object);
        } catch (error) {
            /* not a Blob */
        }
        return url;
    };

    URL.revokeObjectURL = function (url) {
        // The app often revokes immediately after click(); keep the Blob long
        // enough for FileReader to finish, then let it go.
        if (blobs.has(url)) {
            window.setTimeout(function () {
                blobs.delete(url);
            }, 60000);
        }
        return originalRevoke.call(URL, url);
    };

    // FileSaver (used by jsPDF for the PDF report) does not call a.click(): it
    // dispatches a MouseEvent("click") itself, often on an anchor that was
    // never added to the document. Route both paths to the Android bridge.
    function routeBlobDownload(anchor) {
        try {
            var href = anchor.href;
            var download = anchor.download;
            if (download && href && href.indexOf('blob:') === 0 && blobs.has(href)) {
                var blob = blobs.get(href);
                var reader = new FileReader();
                reader.onload = function () {
                    var result = String(reader.result || '');
                    var comma = result.indexOf(',');
                    if (window.AndroidOffline && window.AndroidOffline.saveBase64) {
                        window.AndroidOffline.saveBase64(
                            download,
                            blob.type || 'application/octet-stream',
                            comma >= 0 ? result.slice(comma + 1) : '',
                        );
                    }
                };
                reader.readAsDataURL(blob);
                return true;
            }
        } catch (error) {
            /* fall through to the normal action */
        }
        return false;
    }

    HTMLAnchorElement.prototype.click = function () {
        if (routeBlobDownload(this)) return;
        return originalClick.call(this);
    };

    HTMLAnchorElement.prototype.dispatchEvent = function (event) {
        if (event && event.type === 'click' && routeBlobDownload(this)) return false;
        return originalDispatch.apply(this, arguments);
    };

    function syncSystemBars() {
        var meta = document.querySelector('meta[name="theme-color"]');
        if (!meta || !window.AndroidOffline || !window.AndroidOffline.setStatusBarColor) return;
        window.AndroidOffline.setStatusBarColor(meta.getAttribute('content') || '#ffffff');
    }

    syncSystemBars();
    try {
        var observer = new MutationObserver(syncSystemBars);
        document.querySelectorAll('meta[name="theme-color"]').forEach(function (meta) {
            observer.observe(meta, { attributes: true, attributeFilter: ['content'] });
        });
        observer.observe(document.head, { childList: true });
    } catch (error) {
        /* non-fatal */
    }

    // window.open(..., '_blank', 'noopener') is the app's way of opening the
    // GitHub page and a few documentation links. Let the system browser do it.
    var originalOpen = window.open;
    window.open = function (url) {
        try {
            if (window.AndroidOffline && window.AndroidOffline.openExternal) {
                window.AndroidOffline.openExternal(String(url));
                return null;
            }
        } catch (error) {
            /* fall through */
        }
        return originalOpen.apply(window, arguments);
    };
})();
