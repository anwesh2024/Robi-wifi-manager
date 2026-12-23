package com.robi.routermanager;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {

    private WebView webView;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private long lastBackPressMs = 0L;
    private volatile AtomicBoolean activeSpeedCancel = null;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        CookieHandler.setDefault(new CookieManager());

        try {
            getWindow().setStatusBarColor(Color.parseColor("#EEF4FF"));
            getWindow().setNavigationBarColor(Color.parseColor("#FFFFFF"));
            int flags = 0;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            if (flags != 0) {
                View decor = getWindow().getDecorView();
                decor.setSystemUiVisibility(decor.getSystemUiVisibility() | flags);
            }
        } catch (Exception ignored) {
        }

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#EEF4FF"));

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);

        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient());
        webView.addJavascriptInterface(new RouterBridge(), "AndroidBridge");

        setContentView(webView);
        webView.loadUrl("file:///android_asset/index.html");
    }

    public class RouterBridge {

        @JavascriptInterface
        public String ping() {
            return "OK";
        }

        @JavascriptInterface
        public void postRouter(final String urlStr, final String body, final String callbackId) {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject result = new JSONObject();
                    HttpURLConnection conn = null;
                    boolean okRead = false;
                    try {
                        URL url = new URL(urlStr);
                        conn = (HttpURLConnection) url.openConnection();
                        conn.setRequestMethod("POST");
                        conn.setConnectTimeout(3500);
                        conn.setReadTimeout(4500);
                        conn.setDoOutput(true);
                        conn.setUseCaches(false);
                        conn.setRequestProperty("Connection", "keep-alive");
                        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
                        conn.setRequestProperty("Accept", "text/plain, application/json, */*");
                        conn.setRequestProperty("Referer", url.getProtocol() + "://" + url.getHost() + "/");

                        byte[] out = body.getBytes(StandardCharsets.UTF_8);
                        conn.setFixedLengthStreamingMode(out.length);
                        try (OutputStream os = conn.getOutputStream()) {
                            os.write(out);
                            os.flush();
                        }

                        int code = conn.getResponseCode();
                        InputStream is = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
                        StringBuilder sb = new StringBuilder(512);
                        if (is != null) {
                            char[] cbuf = new char[2048];
                            try (InputStreamReader reader = new InputStreamReader(is, StandardCharsets.UTF_8)) {
                                int rLen;
                                while ((rLen = reader.read(cbuf)) != -1) {
                                    sb.append(cbuf, 0, rLen);
                                }
                            }
                            okRead = true;
                        }

                        result.put("ok", code >= 200 && code < 400);
                        result.put("status", code);
                        result.put("body", sb.toString());
                    } catch (Exception e) {
                        try {
                            result.put("ok", false);
                            result.put("status", 0);
                            result.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
                        } catch (Exception ignored) {
                        }
                    } finally {
                        // Only disconnect on failure so Android can reuse the keep-alive TCP socket
                        if (conn != null && !okRead) {
                            conn.disconnect();
                        }
                    }

                    postNativeResponse(callbackId, result.toString());
                }
            });
        }

        @JavascriptInterface
        public String sha256(String input) {
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                for (byte b : hash) {
                    sb.append(String.format("%02x", b));
                }
                return sb.toString();
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public void copyText(final String text) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("RobiWiFi", text));
                            Toast.makeText(MainActivity.this, "কপি করা হয়েছে!", Toast.LENGTH_SHORT).show();
                        }
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        @JavascriptInterface
        public void showToast(final String msg) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public void setTheme(final boolean isDark) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        int statusCol = Color.parseColor(isDark ? "#0B1120" : "#EEF4FF");
                        int navCol = Color.parseColor(isDark ? "#131C2F" : "#FFFFFF");
                        getWindow().setStatusBarColor(statusCol);
                        getWindow().setNavigationBarColor(navCol);
                        if (webView != null) {
                            webView.setBackgroundColor(statusCol);
                        }
                        View decor = getWindow().getDecorView();
                        int vis = decor.getSystemUiVisibility();
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            if (isDark) vis &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                            else vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            if (isDark) vis &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                            else vis |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                        }
                        decor.setSystemUiVisibility(vis);
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        @JavascriptInterface
        public void pingHost(final String host, final int port, final int timeoutMs, final String callbackId) {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject result = new JSONObject();
                    int safeTimeout = Math.max(500, Math.min(5000, timeoutMs));
                    int safePort = (port > 0 && port <= 65535) ? port : 53;
                    Socket socket = null;
                    try {
                        result.put("host", host);
                        result.put("port", safePort);
                        socket = new Socket();
                        long t0 = System.nanoTime();
                        socket.connect(new InetSocketAddress(host, safePort), safeTimeout);
                        long t1 = System.nanoTime();
                        double rttMs = Math.round(((t1 - t0) / 1_000_000.0) * 10.0) / 10.0;
                        result.put("ok", true);
                        result.put("rttMs", rttMs);
                    } catch (ConnectException ce) {
                        // Host replied quickly with TCP RST — still reachable
                        try {
                            result.put("ok", false);
                            result.put("error", "Connection refused");
                        } catch (Exception ignored) {
                        }
                    } catch (Exception e) {
                        try {
                            result.put("ok", false);
                            result.put("error", e.getClass().getSimpleName());
                        } catch (Exception ignored) {
                        }
                    } finally {
                        if (socket != null) {
                            try {
                                socket.close();
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    postNativeResponse(callbackId, result.toString());
                }
            });
        }

        @JavascriptInterface
        public void runSpeedTest(final String urlStr, final int maxBytes, final int maxMs, final String testId) {
            if (activeSpeedCancel != null) {
                activeSpeedCancel.set(true);
            }
            final AtomicBoolean cancelFlag = new AtomicBoolean(false);
            activeSpeedCancel = cancelFlag;

            executor.execute(new Runnable() {
                @Override
                public void run() {
                    HttpURLConnection conn = null;
                    InputStream is = null;
                    try {
                        int safeMaxBytes = Math.max(1048576, Math.min(52428800, maxBytes));
                        int safeMaxMs = Math.max(3000, Math.min(25000, maxMs));
                        URL url = new URL(urlStr);
                        conn = (HttpURLConnection) url.openConnection();
                        conn.setRequestMethod("GET");
                        conn.setConnectTimeout(6000);
                        conn.setReadTimeout(8000);
                        conn.setUseCaches(false);
                        conn.setRequestProperty("Accept-Encoding", "identity");
                        conn.setRequestProperty("User-Agent", "RobiWiFiManager/3.0");

                        int code = conn.getResponseCode();
                        if (code < 200 || code >= 400) {
                            sendSpeedEvent(testId, errEvent("HTTP " + code));
                            return;
                        }

                        is = conn.getInputStream();
                        byte[] buf = new byte[16384];
                        long startNs = System.nanoTime();
                        long lastReportNs = startNs;
                        long winStartNs = startNs;
                        long winBytes = 0L;
                        long totalBytes = 0L;
                        double peakMbps = 0.0;

                        int n;
                        while ((n = is.read(buf)) != -1) {
                            if (cancelFlag.get()) {
                                JSONObject cObj = new JSONObject();
                                cObj.put("type", "cancelled");
                                sendSpeedEvent(testId, cObj.toString());
                                return;
                            }
                            totalBytes += n;
                            winBytes += n;
                            long nowNs = System.nanoTime();
                            long elapsedMs = (nowNs - startNs) / 1_000_000L;

                            if ((nowNs - lastReportNs) >= 180_000_000L) {
                                double winSec = Math.max(0.05, (nowNs - winStartNs) / 1_000_000_000.0);
                                double instMbps = (winBytes * 8.0) / winSec / 1_000_000.0;
                                double avgSec = Math.max(0.1, (nowNs - startNs) / 1_000_000_000.0);
                                double avgMbps = (totalBytes * 8.0) / avgSec / 1_000_000.0;
                                if (elapsedMs >= 250 && instMbps > peakMbps) peakMbps = instMbps;

                                JSONObject pObj = new JSONObject();
                                pObj.put("type", "progress");
                                pObj.put("totalBytes", totalBytes);
                                pObj.put("elapsedMs", elapsedMs);
                                pObj.put("progress", Math.min(1.0, Math.max((double) totalBytes / safeMaxBytes, (double) elapsedMs / safeMaxMs)));
                                pObj.put("mbps", Math.round(instMbps * 100.0) / 100.0);
                                pObj.put("avgMbps", Math.round(avgMbps * 100.0) / 100.0);
                                pObj.put("peakMbps", Math.round(peakMbps * 100.0) / 100.0);
                                sendSpeedEvent(testId, pObj.toString());

                                lastReportNs = nowNs;
                                winStartNs = nowNs;
                                winBytes = 0L;
                            }

                            if (totalBytes >= safeMaxBytes || elapsedMs >= safeMaxMs) {
                                break;
                            }
                        }

                        long totalNs = Math.max(1_000_000L, System.nanoTime() - startNs);
                        double totalSec = totalNs / 1_000_000_000.0;
                        double finalMbps = (totalBytes * 8.0) / totalSec / 1_000_000.0;
                        double mbPerSec = (totalBytes / 1048576.0) / totalSec;
                        if (finalMbps > peakMbps) peakMbps = finalMbps;

                        JSONObject dObj = new JSONObject();
                        dObj.put("type", "done");
                        dObj.put("totalBytes", totalBytes);
                        dObj.put("elapsedMs", totalNs / 1_000_000L);
                        dObj.put("mbps", Math.round(finalMbps * 100.0) / 100.0);
                        dObj.put("peakMbps", Math.round(peakMbps * 100.0) / 100.0);
                        dObj.put("mbPerSec", Math.round(mbPerSec * 100.0) / 100.0);
                        sendSpeedEvent(testId, dObj.toString());
                    } catch (Exception e) {
                        if (cancelFlag.get()) {
                            try {
                                JSONObject cObj = new JSONObject();
                                cObj.put("type", "cancelled");
                                sendSpeedEvent(testId, cObj.toString());
                            } catch (Exception ignored) {
                            }
                        } else {
                            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                            sendSpeedEvent(testId, errEvent(String.format(Locale.US, "%s", msg)));
                        }
                    } finally {
                        if (is != null) {
                            try {
                                is.close();
                            } catch (Exception ignored) {
                            }
                        }
                        if (conn != null) {
                            conn.disconnect();
                        }
                        if (activeSpeedCancel == cancelFlag) {
                            activeSpeedCancel = null;
                        }
                    }
                }
            });
        }

        @JavascriptInterface
        public void cancelSpeedTest() {
            if (activeSpeedCancel != null) {
                activeSpeedCancel.set(true);
            }
        }

        @JavascriptInterface
        public void hapticTap() {
            final WebView wv = webView;
            if (wv == null) return;
            wv.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        wv.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        @JavascriptInterface
        public void hapticStrong() {
            final WebView wv = webView;
            if (wv == null) return;
            wv.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        int type = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                                ? HapticFeedbackConstants.CONFIRM
                                : HapticFeedbackConstants.LONG_PRESS;
                        wv.performHapticFeedback(type, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
                    } catch (Exception ignored) {
                    }
                }
            });
        }
    }

    private void postNativeResponse(final String callbackId, final String jsonStr) {
        final WebView wv = webView;
        if (wv == null) return;
        final String cbJson = JSONObject.quote(callbackId);
        final String resJson = JSONObject.quote(jsonStr);
        wv.post(new Runnable() {
            @Override
            public void run() {
                wv.evaluateJavascript("window.__onNativeResponse(" + cbJson + "," + resJson + ");", null);
            }
        });
    }

    private void sendSpeedEvent(final String testId, final String jsonStr) {
        final WebView wv = webView;
        if (wv == null) return;
        final String idJson = JSONObject.quote(testId);
        final String evJson = JSONObject.quote(jsonStr);
        wv.post(new Runnable() {
            @Override
            public void run() {
                wv.evaluateJavascript("window.__onSpeedTestEvent && window.__onSpeedTestEvent(" + idJson + "," + evJson + ");", null);
            }
        });
    }

    private String errEvent(String msg) {
        try {
            JSONObject eObj = new JSONObject();
            eObj.put("type", "error");
            eObj.put("error", msg);
            return eObj.toString();
        } catch (Exception ignored) {
            return "{\"type\":\"error\",\"error\":\"Network error\"}";
        }
    }

    private void notifyLifecycle(final boolean isActive) {
        final WebView wv = webView;
        if (wv == null) return;
        wv.post(new Runnable() {
            @Override
            public void run() {
                wv.evaluateJavascript("window.__onAppLifecycle && window.__onAppLifecycle(" + (isActive ? "true" : "false") + ");", null);
            }
        });
    }

    @Override
    protected void onPause() {
        notifyLifecycle(false);
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        notifyLifecycle(true);
    }

    @Override
    public void onBackPressed() {
        final WebView wv = webView;
        if (wv == null) {
            super.onBackPressed();
            return;
        }
        wv.evaluateJavascript("(function(){return (window.__handleAndroidBack && window.__handleAndroidBack()) ? 'true' : 'false';})()", new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                if (value != null && value.contains("true")) {
                    return;
                }
                long now = System.currentTimeMillis();
                if (now - lastBackPressMs < 2000L) {
                    finish();
                } else {
                    lastBackPressMs = now;
                    Toast.makeText(MainActivity.this, "বের হতে আবার ব্যাক চাপুন", Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (activeSpeedCancel != null) {
            activeSpeedCancel.set(true);
        }
        super.onDestroy();
        executor.shutdownNow();
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
    }
}