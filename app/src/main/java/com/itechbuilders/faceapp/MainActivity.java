package com.itechbuilders.faceapp;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public class MainActivity extends Activity {

    // Local HTTPS origin -> secure context, so camera (getUserMedia) is allowed
    // Assets (html, face-api.js, models/*) are served from the APK -> fast, works offline
    private static final String HOST = "appassets.androidplatform.net";
    private static final String START_URL = "https://" + HOST + "/assets/face-app.html";
    private static final int REQ_CAMERA = 101;

    private WebView web;
    private PermissionRequest pendingRequest;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);

        // JS -> native HTTP (CORS bypass)
        web.addJavascriptInterface(new Bridge(), "AndroidBridge");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (HOST.equals(u.getHost()) && u.getPath() != null && u.getPath().startsWith("/assets/")) {
                    try {
                        String file = u.getPath().substring("/assets/".length());
                        InputStream in = getAssets().open(file);
                        boolean text = file.endsWith(".html") || file.endsWith(".js") || file.endsWith(".json");
                        String mime = file.endsWith(".html") ? "text/html"
                                : file.endsWith(".js") ? "application/javascript"
                                : file.endsWith(".json") ? "application/json"
                                : "application/octet-stream";        // .bin model files
                        WebResourceResponse r = new WebResourceResponse(mime, text ? "UTF-8" : null, in);
                        java.util.Map<String, String> h = new java.util.HashMap<>();
                        h.put("Access-Control-Allow-Origin", "*");
                        h.put("Cache-Control", "max-age=31536000");
                        r.setResponseHeaders(h);
                        return r;
                    } catch (Exception e) {
                        return null;
                    }
                }
                return null;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (hasCamera()) {
                            request.grant(request.getResources());
                        } else {
                            pendingRequest = request;
                            askCamera();
                        }
                    }
                });
            }
        });

        if (!hasCamera()) askCamera();
        web.loadUrl(START_URL);
    }

    /** Called from JS: AndroidBridge.request(id, method, url, body) -> window.__nativeCb(id, status, text) */
    private class Bridge {
        @JavascriptInterface
        public void request(final String id, final String method, final String url, final String body) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    int code = 0;
                    String text;
                    HttpURLConnection c = null;
                    try {
                        c = (HttpURLConnection) new URL(url).openConnection();
                        c.setRequestMethod("POST".equals(method) ? "POST" : "GET");
                        c.setConnectTimeout(20000);
                        c.setReadTimeout(30000);
                        c.setInstanceFollowRedirects(true);
                        c.setRequestProperty("Accept", "application/json");
                        c.setRequestProperty("User-Agent", "FaceVerifyApp/1.0 (Android)");
                        if ("POST".equals(method)) {
                            byte[] data = (body == null ? "" : body).getBytes("UTF-8");
                            c.setDoOutput(true);
                            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                            OutputStream os = c.getOutputStream();
                            os.write(data);
                            os.close();
                        }
                        code = c.getResponseCode();
                        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
                        text = in == null ? "" : readAll(in);
                    } catch (Exception e) {
                        code = 0;
                        text = "NETWORK_ERROR: " + e.toString();
                    } finally {
                        if (c != null) c.disconnect();
                    }
                    final String js = "window.__nativeCb(" + JSONObject.quote(id) + "," + code + ","
                            + JSONObject.quote(text) + ")";
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            web.evaluateJavascript(js, null);
                        }
                    });
                }
            }).start();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
        in.close();
        return bos.toString("UTF-8");
    }

    private boolean hasCamera() {
        return Build.VERSION.SDK_INT < 23
                || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private void askCamera() {
        if (Build.VERSION.SDK_INT >= 23) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != REQ_CAMERA) return;
        boolean ok = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (pendingRequest != null) {
            if (ok) pendingRequest.grant(pendingRequest.getResources());
            else pendingRequest.deny();
            pendingRequest = null;
        } else if (ok) {
            web.reload();
        }
        if (!ok) Toast.makeText(this, "Camera permission is required for this app", Toast.LENGTH_LONG).show();
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
