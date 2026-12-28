package com.smirnovayama.hrttracker.offline;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Log;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * A completely offline WebView shell for Oyama's HRT Tracker 1.6.0.
 *
 * The built web app is shipped inside the APK under assets/www. It is served
 * to the WebView through a virtual HTTPS origin (`https://appassets.androidplatform.net`)
 * so localStorage, Web Crypto and the store stay on a real secure origin, but
 * every request is answered locally. Requests to /api and to any other host
 * are refused: the APK has no server to talk to.
 */
public class MainActivity extends Activity {
    private static final String TAG = "HrtOffline";
    private static final String APP_HOST = "appassets.androidplatform.net";
    private static final String START_URL = "https://" + APP_HOST + "/index.html";
    private static final int FILE_CHOOSER_REQUEST = 51423;
    private static final int NOTIFICATION_PERMISSION_REQUEST = 51424;

    private WebView webView;
    private ValueCallback<Uri[]> fileChooserCallback;
    private String bridgeScript;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        webView = new WebView(this);
        webView.setBackgroundColor(Color.WHITE);
        setContentView(webView);

        configureWebView();
        webView.setWebViewClient(new AppClient());
        webView.setWebChromeClient(new AppChromeClient());
        webView.addJavascriptInterface(new OfflineBridge(), "AndroidOffline");
        ReminderScheduler.ensureChannel(this);
        webView.loadUrl(START_URL);
    }

    private void configureWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        // The file picker hands back content:// URIs, and WebView must be able
        // to read them for <input type=file> (the JSON import).
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setGeolocationEnabled(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        // No stale HTTP cache: the actual files live in the APK and change only
        // when the app is updated. (The web app's localStorage is unaffected.)
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        // Safe Browsing would like to phone home for URL checks; this build is
        // deliberately offline and only loads its own signed assets.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            settings.setSafeBrowsingEnabled(false);
        }
        WebView.setWebContentsDebuggingEnabled(false);
    }

    private final class AppClient extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            return intercept(request.getUrl());
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return handleNavigation(request.getUrl());
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            injectBridge();
        }
    }

    private final class AppChromeClient extends WebChromeClient {
        @Override
        public boolean onShowFileChooser(
                WebView view,
                ValueCallback<Uri[]> callback,
                WebChromeClient.FileChooserParams params) {
            if (fileChooserCallback != null) {
                fileChooserCallback.onReceiveValue(null);
            }
            fileChooserCallback = callback;

            Intent intent;
            try {
                intent = params.createIntent();
            } catch (Exception e) {
                intent = null;
            }
            if (intent == null) {
                intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
            }
            // The only reachable file input in this build is the JSON import.
            // Android's MIME map sometimes calls a .json file octet-stream, and
            // a picker filtered to application/json would then hide it; show
            // every file and let the app validate what was chosen.
            intent.setType("*/*");
            intent.removeExtra(Intent.EXTRA_MIME_TYPES);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                startActivityForResult(intent, FILE_CHOOSER_REQUEST);
                return true;
            } catch (Exception e) {
                fileChooserCallback = null;
                callback.onReceiveValue(null);
                return false;
            }
        }
    }

    private WebResourceResponse intercept(Uri uri) {
        String scheme = uri.getScheme();
        if (scheme == null) {
            return null;
        }
        if (!"https".equals(scheme) && !"http".equals(scheme)) {
            return null;
        }
        if (!APP_HOST.equals(uri.getHost())) {
            return emptyResponse(403, "Forbidden");
        }
        if (!"https".equals(scheme)) {
            return emptyResponse(403, "Forbidden");
        }

        String path = uri.getPath();
        if (path == null || path.isEmpty()) {
            path = "/";
        }
        if (path.equals("/api") || path.startsWith("/api/")) {
            // No server exists in the offline build. The web app already
            // tolerates a failed notice fetch; interactive server features
            // show their normal error state instead of waiting on a timeout.
            return jsonResponse(404, "OFFLINE_APP",
                    "This offline build has no server for this feature.");
        }
        if (path.contains("..")) {
            return emptyResponse(400, "Bad Request");
        }

        String assetPath = path.startsWith("/") ? path.substring(1) : path;
        if (assetPath.isEmpty() || assetPath.endsWith("/")) {
            assetPath += "index.html";
        }

        try {
            InputStream input = getAssets().open("www/" + assetPath);
            return assetResponse(assetPath, input);
        } catch (IOException first) {
            // Single-page-app fallback for paths that look like routes.
            if (!assetPath.contains(".")) {
                try {
                    InputStream input = getAssets().open("www/index.html");
                    return assetResponse("index.html", input);
                } catch (IOException ignored) {
                    // fall through to 404
                }
            }
            return emptyResponse(404, "Not Found");
        }
    }

    private WebResourceResponse assetResponse(String assetPath, InputStream input) {
        String mime = mimeTypeFor(assetPath);
        String encoding = mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json")
                ? "utf-8"
                : null;
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "no-store");
        headers.put("X-Content-Type-Options", "nosniff");
        if ("text/html".equals(mime)) {
            // The same hardening the Worker sends. It also keeps the page from
            // reaching anything but its own bundled files.
            headers.put(
                    "Content-Security-Policy",
                    "default-src 'self'; script-src 'self'; worker-src 'self' blob:; "
                            + "style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; "
                            + "font-src 'self' data:; object-src 'none'; base-uri 'self'; "
                            + "frame-ancestors 'self'; form-action 'self';");
            headers.put("X-Frame-Options", "SAMEORIGIN");
            headers.put("Referrer-Policy", "no-referrer");
            headers.put("Cross-Origin-Opener-Policy", "same-origin");
            headers.put("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
        }
        return new WebResourceResponse(mime, encoding, 200, "OK", headers, input);
    }

    private WebResourceResponse emptyResponse(int status, String reason) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "no-store");
        return new WebResourceResponse(
                "text/plain", "utf-8", status, reason, headers,
                new ByteArrayInputStream(new byte[0]));
    }

    private WebResourceResponse jsonResponse(int status, String code, String message) {
        String body = "{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}";
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "no-store");
        headers.put("Content-Type", "application/json; charset=utf-8");
        return new WebResourceResponse(
                "application/json", "utf-8", status,
                status == 404 ? "Not Found" : "Error", headers,
                new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
    }

    private static String mimeTypeFor(String path) {
        String lower = path.toLowerCase();
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html";
        if (lower.endsWith(".js") || lower.endsWith(".mjs")) return "application/javascript";
        if (lower.endsWith(".css")) return "text/css";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".webmanifest") || lower.endsWith(".manifest")) return "application/manifest+json";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".ico")) return "image/x-icon";
        if (lower.endsWith(".woff")) return "font/woff";
        if (lower.endsWith(".woff2")) return "font/woff2";
        if (lower.endsWith(".ttf")) return "font/ttf";
        if (lower.endsWith(".wasm")) return "application/wasm";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".txt")) return "text/plain";
        if (lower.endsWith(".xml")) return "application/xml";
        return "application/octet-stream";
    }

    private boolean handleNavigation(Uri uri) {
        String scheme = uri.getScheme();
        if (scheme == null) {
            return true;
        }
        if ("https".equals(scheme) && APP_HOST.equals(uri.getHost())) {
            return false;
        }
        if ("http".equals(scheme) || "https".equals(scheme) || "mailto".equals(scheme) || "tel".equals(scheme)) {
            openExternalUri(uri);
            return true;
        }
        return true;
    }

    private void openExternalUri(Uri uri) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception ignored) {
            // No browser / handler: stay in the app.
        }
    }

    private void injectBridge() {
        if (bridgeScript == null) {
            try (InputStream input = getAssets().open("www/offline-bridge.js")) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                bridgeScript = new String(out.toByteArray(), StandardCharsets.UTF_8);
            } catch (Exception e) {
                Log.w(TAG, "Could not load offline bridge", e);
                return;
            }
        }
        webView.evaluateJavascript(bridgeScript, null);
    }

    private final class OfflineBridge {
        /**
         * Save a file that the web app produced as a Blob. The web app calls
         * this for JSON/CSV/PDF/PNG/ICS downloads; without it a WebView simply
         * drops blob downloads on the floor.
         */
        @JavascriptInterface
        public void saveBase64(final String requestedName, final String requestedMime, final String base64) {
            final String name = sanitizeName(requestedName);
            String mime = requestedMime == null ? "" : requestedMime;
            int semicolon = mime.indexOf(';');
            if (semicolon >= 0) mime = mime.substring(0, semicolon);
            mime = mime.trim();
            if (mime.isEmpty()) mime = "application/octet-stream";
            final String finalMime = mime;

            final byte[] data;
            try {
                data = Base64.decode(base64 == null ? "" : base64, Base64.DEFAULT);
            } catch (Exception e) {
                toast("保存失败：文件内容无法解码");
                return;
            }

            new Thread(() -> {
                try {
                    String where = writeDownload(name, finalMime, data);
                    toast("已保存到 " + where);
                } catch (Exception e) {
                    Log.w(TAG, "save failed", e);
                    toast("保存失败：" + (e.getMessage() == null ? "未知错误" : e.getMessage()));
                }
            }, "hrt-offline-save").start();
        }

        /** Follow the app's light/dark theme so the system bars do not clash. */
        @JavascriptInterface
        public void setStatusBarColor(final String hex) {
            runOnUiThread(() -> applySystemBarColor(hex));
        }

        /** Open a web/mail/phone link in the system's own app, not in this WebView. */
        @JavascriptInterface
        public void openExternal(final String url) {
            if (url == null) return;
            runOnUiThread(() -> {
                Uri uri = Uri.parse(url);
                String scheme = uri.getScheme();
                if (!"https".equals(scheme) && !"http".equals(scheme) && !"mailto".equals(scheme)
                        && !"tel".equals(scheme)) {
                    return;
                }
                if ("https".equals(scheme) && APP_HOST.equals(uri.getHost())) {
                    return;
                }
                openExternalUri(uri);
            });
        }

        @JavascriptInterface
        public void scheduleReminders(final String payload) {
            ReminderScheduler.replace(MainActivity.this, payload);
        }

        @JavascriptInterface
        public void cancelReminders() {
            ReminderScheduler.cancelAll(MainActivity.this);
        }

        @JavascriptInterface
        public String notificationPermission() {
            if (Build.VERSION.SDK_INT < 33) return "granted";
            return checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                    ? "granted"
                    : "denied";
        }

        @JavascriptInterface
        public void requestNotificationPermission() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT < 33
                        || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                    notifyNotificationPermission(true);
                    return;
                }
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_PERMISSION_REQUEST);
            });
        }

        @JavascriptInterface
        public String platform() {
            return "android-offline";
        }
    }

    private void notifyNotificationPermission(boolean granted) {
        if (webView == null) return;
        webView.evaluateJavascript(
                "window.dispatchEvent(new CustomEvent('android-notification-permission',{detail:{granted:"
                        + granted + "}}));",
                null);
    }

    private String writeDownload(String name, String mime, byte[] data) throws IOException {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/Oyama HRT Tracker");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);

            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                throw new IOException("无法创建下载条目");
            }
            try (OutputStream out = getContentResolver().openOutputStream(uri, "w")) {
                if (out == null) throw new IOException("无法写入下载条目");
                out.write(data);
            } catch (IOException e) {
                try {
                    getContentResolver().delete(uri, null, null);
                } catch (Exception ignored) {
                    // best effort
                }
                throw e;
            }

            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            getContentResolver().update(uri, done, null, null);
            return "下载/Oyama HRT Tracker/" + name;
        }

        File base = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (base == null) base = new File(getFilesDir(), "downloads");
        File dir = new File(base, "Oyama HRT Tracker");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建目录");
        }
        File target = uniqueFile(dir, name);
        try (FileOutputStream out = new FileOutputStream(target)) {
            out.write(data);
        }
        return target.getAbsolutePath();
    }

    private static File uniqueFile(File dir, String name) {
        File file = new File(dir, name);
        if (!file.exists()) return file;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String extension = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            file = new File(dir, stem + " (" + i + ")" + extension);
            if (!file.exists()) return file;
        }
        return new File(dir, stem + "-" + System.currentTimeMillis() + extension);
    }

    private static String sanitizeName(String requested) {
        String name = requested == null ? "" : requested.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) name = "download";
        if (name.length() > 180) name = name.substring(0, 180);
        return name;
    }

    private void applySystemBarColor(String hex) {
        int color;
        try {
            color = Color.parseColor(hex == null ? "#ffffff" : hex.trim());
        } catch (Exception e) {
            color = Color.WHITE;
        }
        Window window = getWindow();
        window.setStatusBarColor(color);
        window.setNavigationBarColor(color);

        int luminance = (int) (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color));
        boolean lightBars = luminance > 160;
        View decor = window.getDecorView();
        int flags = decor.getSystemUiVisibility();
        if (lightBars) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
        } else {
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
        }
        decor.setSystemUiVisibility(flags);
    }

    private void toast(final String message) {
        runOnUiThread(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show());
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != FILE_CHOOSER_REQUEST) {
            super.onActivityResult(requestCode, resultCode, data);
            return;
        }
        if (fileChooserCallback == null) {
            return;
        }
        Uri[] result = null;
        if (resultCode == RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                result = new Uri[clip.getItemCount()];
                for (int i = 0; i < clip.getItemCount(); i++) {
                    result[i] = clip.getItemAt(i).getUri();
                }
            } else if (data.getData() != null) {
                result = new Uri[]{data.getData()};
            }
        }
        fileChooserCallback.onReceiveValue(result);
        fileChooserCallback = null;
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == NOTIFICATION_PERMISSION_REQUEST) {
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            notifyNotificationPermission(granted);
            return;
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    @Override
    protected void onPause() {
        if (webView != null) webView.onPause();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) webView.onResume();
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.loadUrl("about:blank");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
