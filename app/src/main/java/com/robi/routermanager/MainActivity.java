package com.robi.routermanager;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
        public void saveJsonFile(final String rawName, final String content, final String callbackId) {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject res = new JSONObject();
                    try {
                        String safeName = String.valueOf(rawName == null ? "robi_scan.json" : rawName)
                                .replaceAll("[^A-Za-z0-9._\\-]", "_");
                        if (!safeName.toLowerCase(Locale.US).endsWith(".json")) safeName += ".json";
                        byte[] bytes = String.valueOf(content == null ? "{}" : content).getBytes(StandardCharsets.UTF_8);

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            ContentResolver cr = getContentResolver();
                            ContentValues values = new ContentValues();
                            values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                            values.put(MediaStore.Downloads.MIME_TYPE, "application/json");
                            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                            values.put(MediaStore.Downloads.IS_PENDING, 1);

                            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                            if (uri == null) throw new IllegalStateException("MediaStore insert returned null");

                            OutputStream os = cr.openOutputStream(uri);
                            if (os == null) throw new IllegalStateException("Failed to open output stream");
                            try {
                                os.write(bytes);
                                os.flush();
                            } finally {
                                os.close();
                            }

                            ContentValues done = new ContentValues();
                            done.put(MediaStore.Downloads.IS_PENDING, 0);
                            cr.update(uri, done, null, null);

                            res.put("ok", true);
                            res.put("path", "Downloads/" + safeName);
                            res.put("filename", safeName);
                            res.put("bytes", bytes.length);
                        } else {
                            File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                            if (dir == null) dir = getFilesDir();
                            if (!dir.exists()) dir.mkdirs();
                            File outFile = new File(dir, safeName);
                            FileOutputStream fos = new FileOutputStream(outFile);
                            try {
                                fos.write(bytes);
                                fos.flush();
                            } finally {
                                fos.close();
                            }
                            res.put("ok", true);
                            res.put("path", outFile.getAbsolutePath());
                            res.put("filename", safeName);
                            res.put("bytes", bytes.length);
                        }
                    } catch (Exception e) {
                        try {
                            res.put("ok", false);
                            res.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
                        } catch (Exception ignored) {}
                    }
                    postNativeResponse(callbackId, res.toString());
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
        public void runSpeedTestPro(final int durationMs, final int streams, final boolean includeUpload, final String testId) {
            if (activeSpeedCancel != null) {
                activeSpeedCancel.set(true);
            }
            final AtomicBoolean cancelFlag = new AtomicBoolean(false);
            activeSpeedCancel = cancelFlag;

            executor.execute(new Runnable() {
                @Override
                public void run() {
                    final int safeDlMs = Math.max(4000, Math.min(20000, durationMs));
                    final int safeUlMs = includeUpload ? Math.max(3500, Math.min(12000, (int) (safeDlMs * 0.7))) : 0;
                    final int safeDlStreams = Math.max(2, Math.min(6, streams > 0 ? streams : 4));
                    final int safeUlStreams = Math.max(2, Math.min(4, safeDlStreams - 1));
                    final long maxDlSafetyBytes = 262_144_000L; // 250 MB safety cap
                    final long maxUlSafetyBytes = 125_829_120L; // 120 MB safety cap

                    try {
                        // Phase 1: Ping & Jitter (5 quick TCP probes)
                        double pingMs = -1.0;
                        double jitterMs = 0.0;
                        List<Double> rtts = new ArrayList<>();
                        for (int p = 0; p < 5; p++) {
                            if (cancelFlag.get()) { sendCancelled(testId); return; }
                            double rtt = measureTcpRtt("1.1.1.1", 53, 2000);
                            if (rtt < 0) rtt = measureTcpRtt("8.8.8.8", 53, 2000);
                            if (rtt >= 0) rtts.add(rtt);
                        }
                        if (!rtts.isEmpty()) {
                            double sum = 0.0, jitSum = 0.0;
                            for (int i = 0; i < rtts.size(); i++) {
                                sum += rtts.get(i);
                                if (i > 0) jitSum += Math.abs(rtts.get(i) - rtts.get(i - 1));
                            }
                            pingMs = Math.round((sum / rtts.size()) * 10.0) / 10.0;
                            jitterMs = rtts.size() > 1 ? Math.round((jitSum / (rtts.size() - 1)) * 10.0) / 10.0 : 0.0;
                        }
                        JSONObject pEv = new JSONObject();
                        pEv.put("type", "ping");
                        pEv.put("pingMs", pingMs >= 0 ? pingMs : JSONObject.NULL);
                        pEv.put("jitterMs", jitterMs);
                        sendSpeedEvent(testId, pEv.toString());

                        // Phase 2: Multi-stream time-based Download
                        JSONObject dlPhaseEv = new JSONObject();
                        dlPhaseEv.put("type", "phase");
                        dlPhaseEv.put("phase", "dl");
                        dlPhaseEv.put("streams", safeDlStreams);
                        dlPhaseEv.put("durationMs", safeDlMs);
                        sendSpeedEvent(testId, dlPhaseEv.toString());

                        final AtomicLong dlBytes = new AtomicLong(0L);
                        final AtomicBoolean dlDone = new AtomicBoolean(false);
                        final AtomicInteger dlErrCount = new AtomicInteger(0);
                        final AtomicBoolean useFallback = new AtomicBoolean(false);
                        final CountDownLatch dlLatch = new CountDownLatch(safeDlStreams);

                        for (int s = 0; s < safeDlStreams; s++) {
                            final int workerId = s;
                            executor.execute(new Runnable() {
                                @Override
                                public void run() {
                                    byte[] buf = new byte[16384];
                                    int consecutiveFail = 0;
                                    try {
                                        while (!cancelFlag.get() && !dlDone.get() && dlBytes.get() < maxDlSafetyBytes) {
                                            HttpURLConnection conn = null;
                                            InputStream is = null;
                                            try {
                                                long nonce = System.nanoTime() + workerId;
                                                String urlStr = useFallback.get()
                                                        ? "https://ash-speed.hetzner.com/100MB.bin"
                                                        : "https://speed.cloudflare.com/__down?bytes=50000000&r=" + nonce;
                                                URL url = new URL(urlStr);
                                                conn = (HttpURLConnection) url.openConnection();
                                                conn.setRequestMethod("GET");
                                                conn.setConnectTimeout(5000);
                                                conn.setReadTimeout(6000);
                                                conn.setUseCaches(false);
                                                conn.setRequestProperty("Accept-Encoding", "identity");
                                                conn.setRequestProperty("Cache-Control", "no-cache");
                                                conn.setRequestProperty("User-Agent", "RobiWiFiManager/4.1");

                                                int code = conn.getResponseCode();
                                                if (code < 200 || code >= 400) {
                                                    consecutiveFail++;
                                                    if (consecutiveFail >= 2) useFallback.set(true);
                                                    if (consecutiveFail >= 4) { dlErrCount.incrementAndGet(); break; }
                                                    continue;
                                                }
                                                consecutiveFail = 0;
                                                is = conn.getInputStream();
                                                int n;
                                                while ((n = is.read(buf)) != -1) {
                                                    if (cancelFlag.get() || dlDone.get() || dlBytes.get() >= maxDlSafetyBytes) {
                                                        break;
                                                    }
                                                    dlBytes.addAndGet(n);
                                                }
                                            } catch (Exception e) {
                                                consecutiveFail++;
                                                if (consecutiveFail >= 2 && !useFallback.get()) useFallback.set(true);
                                                if (consecutiveFail >= 4) { dlErrCount.incrementAndGet(); break; }
                                            } finally {
                                                if (is != null) { try { is.close(); } catch (Exception ignored) {} }
                                                if (conn != null) conn.disconnect();
                                            }
                                        }
                                    } finally {
                                        dlLatch.countDown();
                                    }
                                }
                            });
                        }

                        double[] dlStats = monitorThroughput("dl", safeDlMs, maxDlSafetyBytes, dlBytes, dlDone, cancelFlag, testId);
                        dlDone.set(true);
                        try { dlLatch.await(1200, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}

                        if (cancelFlag.get()) { sendCancelled(testId); return; }
                        if (dlBytes.get() <= 0 && dlErrCount.get() >= safeDlStreams) {
                            sendSpeedEvent(testId, errEvent("Download server unreachable"));
                            return;
                        }

                        double dlFinalMbps = dlStats[0];
                        double dlPeakMbps = dlStats[1];
                        long dlTotalBytes = dlBytes.get();
                        double dlMbPerSec = dlFinalMbps / 8.0;

                        // Phase 3: Optional Multi-stream time-based Upload
                        double ulFinalMbps = 0.0;
                        double ulPeakMbps = 0.0;
                        long ulTotalBytes = 0L;

                        if (includeUpload && !cancelFlag.get()) {
                            JSONObject ulPhaseEv = new JSONObject();
                            ulPhaseEv.put("type", "phase");
                            ulPhaseEv.put("phase", "ul");
                            ulPhaseEv.put("dlMbps", round2(dlFinalMbps));
                            ulPhaseEv.put("dlPeakMbps", round2(dlPeakMbps));
                            ulPhaseEv.put("dlBytes", dlTotalBytes);
                            ulPhaseEv.put("streams", safeUlStreams);
                            ulPhaseEv.put("durationMs", safeUlMs);
                            sendSpeedEvent(testId, ulPhaseEv.toString());

                            // Brief cooldown so DL sockets drain cleanly
                            try { Thread.sleep(300); } catch (InterruptedException ignored) {}

                            final AtomicLong ulBytes = new AtomicLong(0L);
                            final AtomicBoolean ulDone = new AtomicBoolean(false);
                            final int initChunk = dlFinalMbps >= 15.0 ? 1_048_576 : 524_288;
                            final CountDownLatch ulLatch = new CountDownLatch(safeUlStreams);
                            final byte[] payload = new byte[16384];
                            for (int bi = 0; bi < payload.length; bi++) payload[bi] = (byte) ((bi * 31) & 0xFF);

                            for (int u = 0; u < safeUlStreams; u++) {
                                executor.execute(new Runnable() {
                                    @Override
                                    public void run() {
                                        int fails = 0;
                                        try {
                                            while (!cancelFlag.get() && !ulDone.get() && ulBytes.get() < maxUlSafetyBytes) {
                                                HttpURLConnection conn = null;
                                                OutputStream os = null;
                                                InputStream is = null;
                                                try {
                                                    URL url = new URL("https://speed.cloudflare.com/__up");
                                                    conn = (HttpURLConnection) url.openConnection();
                                                    conn.setRequestMethod("POST");
                                                    conn.setDoOutput(true);
                                                    conn.setConnectTimeout(5000);
                                                    conn.setReadTimeout(7000);
                                                    conn.setUseCaches(false);
                                                    conn.setFixedLengthStreamingMode(initChunk);
                                                    conn.setRequestProperty("Content-Type", "application/octet-stream");
                                                    conn.setRequestProperty("User-Agent", "RobiWiFiManager/4.1");

                                                    os = conn.getOutputStream();
                                                    int remaining = initChunk;
                                                    while (remaining > 0 && !cancelFlag.get() && !ulDone.get()) {
                                                        int toWrite = Math.min(payload.length, remaining);
                                                        os.write(payload, 0, toWrite);
                                                        remaining -= toWrite;
                                                        ulBytes.addAndGet(toWrite);
                                                    }
                                                    if (!cancelFlag.get() && !ulDone.get()) {
                                                        os.flush();
                                                        int code = conn.getResponseCode();
                                                        if (code >= 200 && code < 400) {
                                                            fails = 0;
                                                            is = conn.getInputStream();
                                                            byte[] drain = new byte[512];
                                                            while (is.read(drain) != -1 && !cancelFlag.get() && !ulDone.get()) {}
                                                        } else {
                                                            fails++;
                                                            if (fails >= 3) break;
                                                        }
                                                    }
                                                } catch (Exception e) {
                                                    fails++;
                                                    if (fails >= 3) break;
                                                } finally {
                                                    if (is != null) { try { is.close(); } catch (Exception ignored) {} }
                                                    if (os != null) { try { os.close(); } catch (Exception ignored) {} }
                                                    if (conn != null) conn.disconnect();
                                                }
                                            }
                                        } finally {
                                            ulLatch.countDown();
                                        }
                                    }
                                });
                            }

                            double[] ulStats = monitorThroughput("ul", safeUlMs, maxUlSafetyBytes, ulBytes, ulDone, cancelFlag, testId);
                            ulDone.set(true);
                            try { ulLatch.await(1200, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
                            if (cancelFlag.get()) { sendCancelled(testId); return; }

                            ulFinalMbps = ulStats[0];
                            ulPeakMbps = ulStats[1];
                            ulTotalBytes = ulBytes.get();
                        }

                        JSONObject dObj = new JSONObject();
                        dObj.put("type", "done");
                        dObj.put("pingMs", pingMs >= 0 ? pingMs : JSONObject.NULL);
                        dObj.put("jitterMs", jitterMs);
                        dObj.put("dlMbps", round2(dlFinalMbps));
                        dObj.put("dlPeakMbps", round2(dlPeakMbps));
                        dObj.put("dlBytes", dlTotalBytes);
                        dObj.put("dlMbPerSec", round2(dlMbPerSec));
                        dObj.put("ulMbps", round2(ulFinalMbps));
                        dObj.put("ulPeakMbps", round2(ulPeakMbps));
                        dObj.put("ulBytes", ulTotalBytes);
                        dObj.put("ulMbPerSec", round2(ulFinalMbps / 8.0));
                        dObj.put("totalBytes", dlTotalBytes + ulTotalBytes);
                        dObj.put("mbps", round2(dlFinalMbps));
                        dObj.put("peakMbps", round2(dlPeakMbps));
                        dObj.put("mbPerSec", round2(dlMbPerSec));
                        dObj.put("streams", safeDlStreams);
                        sendSpeedEvent(testId, dObj.toString());
                    } catch (Exception e) {
                        if (cancelFlag.get()) sendCancelled(testId);
                        else sendSpeedEvent(testId, errEvent(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
                    } finally {
                        if (activeSpeedCancel == cancelFlag) {
                            activeSpeedCancel = null;
                        }
                    }
                }
            });
        }

        private double[] monitorThroughput(String phase, int durationMs, long safetyCap, AtomicLong counter, AtomicBoolean doneFlag, AtomicBoolean cancelFlag, String testId) throws Exception {
            long startNs = System.nanoTime();
            long warmupMs = Math.min(1500L, Math.max(900L, (long) (durationMs * 0.18)));
            List<Long> tsHist = new ArrayList<>();
            List<Long> byteHist = new ArrayList<>();
            tsHist.add(startNs);
            byteHist.add(0L);

            List<Double> steadySamples = new ArrayList<>();
            double emaMbps = 0.0;
            double peakMbps = 0.0;
            boolean hasEma = false;

            while (!cancelFlag.get()) {
                try { Thread.sleep(100); } catch (InterruptedException ignored) {}
                if (cancelFlag.get()) break;

                long nowNs = System.nanoTime();
                long elapsedMs = (nowNs - startNs) / 1_000_000L;
                long curBytes = counter.get();

                tsHist.add(nowNs);
                byteHist.add(curBytes);
                // Maintain 600ms sliding window for silky-smooth, jitter-free instantaneous rate
                while (tsHist.size() > 2 && (nowNs - tsHist.get(0)) > 650_000_000L) {
                    tsHist.remove(0);
                    byteHist.remove(0);
                }
                double winSec = Math.max(0.08, (nowNs - tsHist.get(0)) / 1_000_000_000.0);
                double winMbps = ((curBytes - byteHist.get(0)) * 8.0) / winSec / 1_000_000.0;
                if (!hasEma) { emaMbps = winMbps; hasEma = true; }
                else { emaMbps = emaMbps * 0.65 + winMbps * 0.35; }

                double overallAvg = (elapsedMs > 100) ? ((curBytes * 8.0) / (elapsedMs / 1000.0) / 1_000_000.0) : 0.0;

                if (elapsedMs >= warmupMs && curBytes > 0) {
                    steadySamples.add(winMbps);
                    if (emaMbps > peakMbps) peakMbps = emaMbps;
                    if (winMbps > peakMbps) peakMbps = winMbps;
                }

                JSONObject ev = new JSONObject();
                ev.put("type", "progress");
                ev.put("phase", phase);
                ev.put("totalBytes", curBytes);
                ev.put("elapsedMs", elapsedMs);
                ev.put("progress", Math.min(1.0, (double) elapsedMs / durationMs));
                ev.put("mbps", round2(emaMbps));
                ev.put("rawMbps", round2(winMbps));
                ev.put("avgMbps", round2(overallAvg));
                ev.put("peakMbps", round2(peakMbps));
                sendSpeedEvent(testId, ev.toString());

                if (elapsedMs >= durationMs || curBytes >= safetyCap) break;
            }
            doneFlag.set(true);

            double totalSec = Math.max(0.1, (System.nanoTime() - startNs) / 1_000_000_000.0);
            double rawAvg = (counter.get() * 8.0) / totalSec / 1_000_000.0;
            double finalMbps = rawAvg;

            // Ookla-style trimmed mean of steady-state samples (drops bottom 15% & top 5%)
            if (steadySamples.size() >= 6) {
                Collections.sort(steadySamples);
                int from = (int) Math.floor(steadySamples.size() * 0.15);
                int to = (int) Math.ceil(steadySamples.size() * 0.95);
                if (to > from) {
                    double s = 0.0;
                    for (int i = from; i < to; i++) s += steadySamples.get(i);
                    finalMbps = s / (to - from);
                }
            }
            if (finalMbps > peakMbps) peakMbps = finalMbps;
            return new double[]{ finalMbps, peakMbps };
        }

        private double measureTcpRtt(String host, int port, int timeoutMs) {
            Socket socket = null;
            try {
                socket = new Socket();
                long t0 = System.nanoTime();
                socket.connect(new InetSocketAddress(host, port), timeoutMs);
                long t1 = System.nanoTime();
                return (t1 - t0) / 1_000_000.0;
            } catch (Exception e) {
                return -1.0;
            } finally {
                if (socket != null) { try { socket.close(); } catch (Exception ignored) {} }
            }
        }

        private void sendCancelled(String testId) {
            try {
                JSONObject cObj = new JSONObject();
                cObj.put("type", "cancelled");
                sendSpeedEvent(testId, cObj.toString());
            } catch (Exception ignored) {}
        }

        private double round2(double v) {
            return Math.round(v * 100.0) / 100.0;
        }

        @JavascriptInterface
        public void runSpeedTest(final String urlStr, final int maxBytes, final int maxMs, final String testId) {
            // Legacy bridge forwards to accurate multi-stream time-based test
            runSpeedTestPro(Math.max(6000, Math.min(15000, maxMs)), 4, false, testId);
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

        @JavascriptInterface
        public void scanRouterWebUI(final String ipRaw, final String callbackId) {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject out = new JSONObject();
                    try {
                        String host = String.valueOf(ipRaw == null ? "" : ipRaw).trim();
                        if (!isPrivateLanHost(host)) {
                            out.put("ok", false);
                            out.put("error", "Only local LAN router IPs allowed");
                            postNativeResponse(callbackId, out.toString());
                            return;
                        }
                        String baseUrl = "http://" + host;
                        Set<String> visited = new LinkedHashSet<>();
                        Set<String> queued = new HashSet<>();
                        List<String> jsQueue = new ArrayList<>();
                        List<String> htmlQueue = new ArrayList<>();

                        String[] seedHtml = new String[]{"/", "/index.html", "/html/home.html"};
                        String[] seedJs = new String[]{
                            "/js/advance/networkSet.js", "/js/advance/networkSetCustom.js",
                            "/js/advance/lockBand.js", "/js/advance/lockCell.js", "/js/advance/bandLock.js",
                            "/js/parent/parentUrl.js", "/js/parent/parentTime.js",
                            "/js/parent/parentSpeed.js", "/js/parent/parentControl.js",
                            "/js/firewall/urlFilter.js", "/js/firewall/defaultFilter.js",
                            "/js/config/wirelessWpsSetting.js", "/js/config/wireless5gWpsSetting.js",
                            "/js/config/setting_24wifi_1.js", "/js/config/setting_5wifi_1.js",
                            "/js/manage/ussd.js", "/js/sys/timeToRestart.js",
                            "/js/sms/smsInbox.js", "/js/sms/smsNew.js", "/js/sms/smsSetting.js",
                            "/js/config.js", "/config.js", "/js/menu.js", "/menu.json", "/data/menu.json",
                            "/js/request.js", "/js/api.js", "/js/common.js", "/js/util.js", "/js/router.js",
                            "/js/cmd.js", "/js/cmds.js", "/js/const.js", "/js/constant.js", "/js/helper.js", "/js/main.js", "/js/index.js",
                            "/js/advance/networkSetIndex.js", "/js/manage/ussdIndex.js", "/js/manage/ussd2Index.js",
                            "/js/parent/parentUrlIndex.js", "/js/parent/parentTimeIndex.js", "/js/parent/parentSpeedIndex.js",
                            "/js/firewall/urlFilterIndex.js",
                            "/js/config/wirelessWpsSettingIndex.js", "/js/config/wlan24gIndex.js", "/js/config/wlan5gIndex.js"
                        };
                        for (String s : seedHtml) { String u = baseUrl + s; if (queued.add(u)) htmlQueue.add(u); }
                        for (String s : seedJs) { String u = baseUrl + s; if (queued.add(u)) jsQueue.add(u); }

                        Pattern targetSymPat = Pattern.compile("\\b(LOCK_BAND|LOCK_PHY_CELL|GET_SUPPORT_BANDS|USSD_SEND|SMS_SEND|SMS_DELETE|SMS_DELETE_ALL|TIME_TO_RESTART|PARENTAL_CONTROL_URL|PARENTAL_CONTROL_TIME|URL_FILTER|URL_DEFAULT_FILTER|WPS_CONFIG|WIFI_INFO|WIFI5G_INFO|WIRELESS_CONFIG|WIRELESS5G_CONFIG)\\b");
                        Map<String, List<String>> apiSnippets = new TreeMap<>();

                        Pattern srcPat = Pattern.compile("<script[^>]+src\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
                        Pattern cmdNumPat = Pattern.compile("(?:\\bcmd\\b|\\bsubCmdId\\b|\\bcommand\\b|\\bcmdId\\b)\\s*[\"']?\\s*[:=]\\s*[\"']?(\\d{1,4})\\b");
                        Pattern cmdQueryPat = Pattern.compile("(?:http\\.cgi|\\?)[^\"'\\s]{0,60}\\bcmd=(\\d{1,4})\\b", Pattern.CASE_INSENSITIVE);
                        Pattern methodPat = Pattern.compile("\\bmethod\\s*[\"']?\\s*[:=]\\s*[\"'](GET|POST)[\"']", Pattern.CASE_INSENSITIVE);
                        Pattern keyPat = Pattern.compile("[\"',{\\s]([a-zA-Z_][a-zA-Z0-9_]{2,28})\\s*:");
                        Pattern routePat = Pattern.compile("\\bpath\\s*[\"']?\\s*:\\s*[\"'](/[a-zA-Z0-9_\\-/]{2,40})[\"']");
                        Pattern subCmdPat = Pattern.compile("\\bsubcmd\\s*[\"']?\\s*[:=]\\s*[\"']?(\\d{1,3})\\b", Pattern.CASE_INSENSITIVE);
                        Pattern jsRefPat = Pattern.compile("[\"']((?:\\.{1,2}/|/)?(?:[A-Za-z0-9_\\-]+/)*[A-Za-z0-9_\\-]+\\.js(?:\\?[^\"']*)?)[\"']", Pattern.CASE_INSENSITIVE);
                        Pattern htmlRefPat = Pattern.compile("[\"']((?:\\.{1,2}/|/)?(?:html|pages|views|tpl|template|module)/[A-Za-z0-9_./\\-]{2,64}\\.html?(?:\\?[^\"']*)?)[\"']", Pattern.CASE_INSENSITIVE);
                        Pattern relHtmlPat = Pattern.compile("[\"']((?:\\.{1,2}/)?[A-Za-z0-9_\\-]+\\.html?(?:\\?[^\"']*)?)[\"']", Pattern.CASE_INSENSITIVE);
                        Pattern skipLibPat = Pattern.compile("(?i)(jquery|vue(\\.min)?\\.js|md5\\.js|json2\\.js|underscore|bootstrap|echarts|chart\\.js|polyfill|qrcode|language_list|language\\.js|/language/|/i18n/|element\\.js|elementen\\.js|fy-alert|base64\\.min|font|\\.css$|\\.css\\?|\\.map$)");
                        Pattern cmdConstPat = Pattern.compile("\\b(CMD_[A-Z0-9_]{2,42}|[A-Z][A-Z0-9_]{4,38}_(?:CMD|REQ|GET|SET|CFG|INFO|STATUS|LOCK|SWITCH|LIST))\\s*[:=]\\s*[\"']?(\\d{1,4})\\b");
                        Pattern reqCmdObjPat = Pattern.compile("\\b(?:RequestCmd|REQ_CMD|CMDS|ApiCmd|cmdMap)\\s*[=:]\\s*\\{([\\s\\S]{0,6000}?)\\}");
                        Pattern objConstEntryPat = Pattern.compile("[\"']?([A-Za-z_][A-Za-z0-9_]{2,42})[\"']?\\s*:\\s*[\"']?(\\d{1,4})[\"']?");

                        String[][] featPatterns = new String[][]{
                            {"band_lock", "band.?lock|lock.?band|lte.?band|bandlist|support.?band"},
                            {"cell_lock", "cell.?lock|pci.?lock|earfcn.?lock|lock.?cell|freq.?lock"},
                            {"nr5g", "\\b5g\\b|nr.?band|nsa|sa.?mode|endc"},
                            {"guest_wifi", "guest.?wifi|guest.?ssid|wlan.?guest|wifi.?guest|ssid2"},
                            {"wifi_channel", "channel|bandwidth|htmode|bw.?20|bw.?40|bw.?80"},
                            {"wifi_txpower", "tx.?power|transmit.?power|wifi.?power"},
                            {"wps", "\\bwps\\b"},
                            {"dns_config", "\\bdns\\b|primary.?dns|secondary.?dns|dns.?mode"},
                            {"apn_config", "\\bapn\\b|pdp.?type|auth.?type"},
                            {"ussd", "\\bussd\\b|mmi.?code"},
                            {"sms_send_del", "sms.?send|send.?sms|sms.?del|delete.?sms|sms.?store"},
                            {"schedule_reboot", "schedule.?reboot|auto.?reboot|timer.?reboot|reboot.?time"},
                            {"ntp_time", "\\bntp\\b|time.?zone|sntp"},
                            {"port_forward", "port.?forward|virtual.?server|nat.?forward|portmapping"},
                            {"dmz", "\\bdmz\\b"},
                            {"upnp", "\\bupnp\\b"},
                            {"vpn", "\\bvpn\\b|pptp|l2tp|ipsec|wireguard|openvpn"},
                            {"ipv6", "\\bipv6\\b|slaac|dhcpv6"},
                            {"dhcp_static", "static.?ip|dhcp.?bind|ip.?mac.?bind|reserve"},
                            {"ip_url_filter", "ip.?filter|url.?filter|domain.?filter|website.?filter"},
                            {"firewall_dos", "firewall|dos.?protect|spi.?firewall|alg"},
                            {"parent_qos", "parent.?control|qos|speed.?limit|rate.?limit|bandwidth.?limit"},
                            {"mac_filter", "mac.?filter|acl|black.?list|white.?list"},
                            {"tr069", "tr069|cwmp|acs.?url"},
                            {"antenna", "antenna|ext.?ant|external.?ant"},
                            {"sim_pin", "sim.?pin|\\bpuk\\b|pin.?lock"},
                            {"roaming", "roam"},
                            {"data_limit", "data.?limit|flow.?limit|quota|month.?limit|traffic.?limit"},
                            {"led_sleep", "led.?switch|led.?ctrl|night.?mode|sleep.?mode"},
                            {"backup_syslog", "syslog|system.?log|export.?config|backup.?config|import.?config"},
                            {"diag_ping_trace", "traceroute|trace.?route|ping.?diag|network.?diag|speedtest"},
                            {"admin_pwd", "change.?pass|modify.?pass|admin.?pass|user.?manage"},
                            {"bridge_vlan", "bridge.?mode|\\bvlan\\b|ip.?passthrough"},
                            {"mesh", "\\bmesh\\b|easymesh"}
                        };
                        Pattern[] featPats = new Pattern[featPatterns.length];
                        Map<String, Integer> featCounts = new TreeMap<>();
                        for (int i = 0; i < featPatterns.length; i++) {
                            featPats[i] = Pattern.compile(featPatterns[i][1], Pattern.CASE_INSENSITIVE);
                        }

                        Map<Integer, Set<String>> cmdMethods = new TreeMap<>();
                        Map<Integer, Set<String>> cmdKeys = new TreeMap<>();
                        Map<Integer, Set<String>> cmdSubcmds = new TreeMap<>();
                        Map<Integer, Set<String>> cmdSources = new TreeMap<>();
                        Map<Integer, Integer> cmdHits = new TreeMap<>();
                        Map<String, Integer> cmdConsts = new TreeMap<>();
                        Set<String> routes = new LinkedHashSet<>();
                        List<String> scannedFiles = new ArrayList<>();
                        int jsCount = 0;
                        int htmlCount = 0;
                        int skippedLibs = 0;
                        int maxFiles = 180;
                        int maxQueued = 260;

                        Set<String> noiseKeys = new HashSet<>();
                        Collections.addAll(noiseKeys, "cmd", "method", "language", "sessionId", "http", "https",
                                "true", "false", "null", "undefined", "function", "return", "style", "class",
                                "width", "height", "color", "value", "label", "title", "default", "success");

                        while ((!jsQueue.isEmpty() || !htmlQueue.isEmpty()) && scannedFiles.size() < maxFiles) {
                            // Always drain JS files before HTML so feature scripts are never starved
                            String urlStr = !jsQueue.isEmpty() ? jsQueue.remove(0) : htmlQueue.remove(0);
                            if (visited.contains(urlStr)) continue;
                            visited.add(urlStr);

                            if (skipLibPat.matcher(urlStr).find()) {
                                skippedLibs++;
                                continue;
                            }

                            String body = httpGetText(urlStr, 4 * 1024 * 1024);
                            if (body == null || body.isEmpty()) continue;

                            String shortPath = urlStr.replace(baseUrl, "");
                            if (shortPath.isEmpty()) shortPath = "/";
                            String cleanPath = shortPath.contains("?") ? shortPath.substring(0, shortPath.indexOf('?')) : shortPath;
                            boolean isHtml = cleanPath.equals("/") || cleanPath.toLowerCase(Locale.US).endsWith(".html") || cleanPath.toLowerCase(Locale.US).endsWith(".htm");
                            scannedFiles.add(shortPath);
                            if (isHtml) htmlCount++; else jsCount++;

                            // Base directory for resolving relative references
                            String parentDir = "/";
                            int lastSlash = cleanPath.lastIndexOf('/');
                            if (lastSlash >= 0) parentDir = cleanPath.substring(0, lastSlash + 1);

                            // Helper-like inline enqueue loop via script src
                            if (isHtml) {
                                Matcher sm = srcPat.matcher(body);
                                while (sm.find() && queued.size() < maxQueued) {
                                    String src = sm.group(1).trim();
                                    if (src.isEmpty() || src.startsWith("data:") || src.endsWith(".map") || src.startsWith("//")) continue;
                                    if (skipLibPat.matcher(src).find()) { skippedLibs++; continue; }
                                    String full;
                                    if (src.startsWith("http://") || src.startsWith("https://")) {
                                        if (!src.startsWith(baseUrl)) continue;
                                        full = src;
                                    } else if (src.startsWith("/")) {
                                        full = baseUrl + src;
                                    } else if (src.startsWith("./")) {
                                        full = baseUrl + parentDir + src.substring(2);
                                    } else {
                                        full = baseUrl + "/" + src;
                                    }
                                    if (!visited.contains(full) && queued.add(full)) jsQueue.add(full);
                                }
                            }

                            // Detect JS file references inline inside HTML or JS
                            Matcher jm = jsRefPat.matcher(body);
                            while (jm.find() && queued.size() < maxQueued) {
                                String rel = jm.group(1).trim();
                                if (rel.startsWith("http") || rel.startsWith("//") || rel.contains(" ")) continue;
                                if (skipLibPat.matcher(rel).find()) { skippedLibs++; continue; }
                                String full;
                                if (rel.startsWith("/")) {
                                    full = baseUrl + rel;
                                } else if (rel.startsWith("./")) {
                                    full = baseUrl + parentDir + rel.substring(2);
                                } else if (rel.startsWith("../")) {
                                    String stripped = rel.replaceFirst("^(\\.\\./)+", "");
                                    full = baseUrl + "/" + stripped;
                                } else {
                                    full = baseUrl + "/" + rel;
                                }
                                if (!visited.contains(full) && queued.add(full)) jsQueue.add(full);
                            }

                            // Detect referenced HTML sub-pages
                            Matcher hm = htmlRefPat.matcher(body);
                            while (hm.find() && queued.size() < maxQueued) {
                                String rel = hm.group(1).replaceFirst("^(\\.\\.?/)+", "").replaceFirst("^/+", "");
                                String full = baseUrl + "/" + rel;
                                if (!visited.contains(full) && queued.add(full)) htmlQueue.add(full);
                            }
                            if (isHtml && !parentDir.equals("/")) {
                                Matcher rhm = relHtmlPat.matcher(body);
                                while (rhm.find() && queued.size() < maxQueued) {
                                    String rel = rhm.group(1).trim();
                                    if (rel.startsWith("http") || rel.startsWith("//")) continue;
                                    String full = rel.startsWith("../")
                                            ? (baseUrl + "/" + rel.replaceFirst("^(\\.\\./)+", ""))
                                            : (baseUrl + parentDir + rel.replaceFirst("^\\./", ""));
                                    if (!visited.contains(full) && queued.add(full)) htmlQueue.add(full);
                                }
                            }

                            // Scan routes
                            Matcher rm = routePat.matcher(body);
                            while (rm.find() && routes.size() < 120) {
                                routes.add(rm.group(1));
                            }

                            // Scan feature keyword counts
                            for (int fi = 0; fi < featPatterns.length; fi++) {
                                Matcher fm = featPats[fi].matcher(body);
                                int c = 0;
                                while (fm.find() && c < 50) c++;
                                if (c > 0) {
                                    String k = featPatterns[fi][0];
                                    featCounts.put(k, (featCounts.containsKey(k) ? featCounts.get(k) : 0) + c);
                                }
                            }

                            // Scan named CMD_* / *_CMD constants
                            Matcher ccm = cmdConstPat.matcher(body);
                            while (ccm.find() && cmdConsts.size() < 250) {
                                try {
                                    int cid = Integer.parseInt(ccm.group(2));
                                    if (cid > 0 && cid <= 2000) cmdConsts.put(ccm.group(1), cid);
                                } catch (Exception ignored) {}
                            }
                            Matcher rcm = reqCmdObjPat.matcher(body);
                            while (rcm.find() && cmdConsts.size() < 250) {
                                Matcher em = objConstEntryPat.matcher(rcm.group(1));
                                while (em.find() && cmdConsts.size() < 250) {
                                    try {
                                        int cid = Integer.parseInt(em.group(2));
                                        if (cid > 0 && cid <= 2000) cmdConsts.put(em.group(1), cid);
                                    } catch (Exception ignored) {}
                                }
                            }

                            // Scan cmd numbers & surrounding metadata keys (NO literal values!)
                            Matcher[] cmdMatchers = new Matcher[]{ cmdNumPat.matcher(body), cmdQueryPat.matcher(body) };
                            for (Matcher cm : cmdMatchers) {
                                while (cm.find()) {
                                    int cmdId;
                                    try { cmdId = Integer.parseInt(cm.group(1)); } catch (Exception ignored) { continue; }
                                    if (cmdId <= 0 || cmdId > 2000) continue;
                                    cmdHits.put(cmdId, (cmdHits.containsKey(cmdId) ? cmdHits.get(cmdId) : 0) + 1);

                                    Set<String> srcSet = cmdSources.get(cmdId);
                                    if (srcSet == null) { srcSet = new LinkedHashSet<>(); cmdSources.put(cmdId, srcSet); }
                                    if (srcSet.size() < 3) srcSet.add(cleanPath);

                                    int start = Math.max(0, cm.start() - 140);
                                    int end = Math.min(body.length(), cm.end() + 220);
                                    String win = body.substring(start, end);

                                    Set<String> mSet = cmdMethods.get(cmdId);
                                    if (mSet == null) { mSet = new LinkedHashSet<>(); cmdMethods.put(cmdId, mSet); }
                                    Matcher mm = methodPat.matcher(win);
                                    while (mm.find()) mSet.add(mm.group(1).toUpperCase(Locale.US));

                                    Set<String> sSet = cmdSubcmds.get(cmdId);
                                    if (sSet == null) { sSet = new LinkedHashSet<>(); cmdSubcmds.put(cmdId, sSet); }
                                    Matcher scm = subCmdPat.matcher(win);
                                    while (scm.find() && sSet.size() < 8) sSet.add(scm.group(1));

                                    Set<String> kSet = cmdKeys.get(cmdId);
                                    if (kSet == null) { kSet = new LinkedHashSet<>(); cmdKeys.put(cmdId, kSet); }
                                    Matcher km = keyPat.matcher(win);
                                    while (km.find() && kSet.size() < 12) {
                                        String key = km.group(1);
                                        if (!noiseKeys.contains(key)) kSet.add(key);
                                    }
                                }
                            }

                            // Capture exact symbolic API call snippets for targeted ZLT S50 commands (code structure only)
                            // Skip /js/main.js menu routing table so snippet slots go to real feature handlers
                            if (!"/js/main.js".equals(cleanPath)) {
                                Matcher symM = targetSymPat.matcher(body);
                                while (symM.find()) {
                                    String sym = symM.group(1);
                                    List<String> lst = apiSnippets.get(sym);
                                    if (lst == null) { lst = new ArrayList<>(); apiSnippets.put(sym, lst); }
                                    if (lst.size() >= 6) continue;
                                    // Skip constant definition table lines (e.g. LOCK_BAND: 161,) and *Index.js menu wrappers
                                    int s0 = Math.max(0, symM.start() - 120);
                                    int e0 = Math.min(body.length(), symM.end() + 550);
                                    String snip = body.substring(s0, e0).replaceAll("\\s+", " ").trim();
                                    if (snip.matches(".*\\b" + sym + "\\s*[:=]\\s*\\d+[,\\s].*") && !snip.contains("method") && !snip.contains("ajax") && !snip.contains("json") && !snip.contains("RequestCmd")) continue;
                                    if (snip.contains("secondMenuClick") && !snip.contains("postJSON") && !snip.contains("ajax")) continue;
                                    if (snip.length() > 700) snip = snip.substring(0, 700);
                                    lst.add(cleanPath + " :: " + snip);
                                }
                            }
                        }

                        JSONObject snipJson = new JSONObject();
                        for (Map.Entry<String, List<String>> e : apiSnippets.entrySet()) {
                            snipJson.put(e.getKey(), new JSONArray(e.getValue()));
                        }

                        JSONObject cmdsJson = new JSONObject();
                        for (Map.Entry<Integer, Integer> e : cmdHits.entrySet()) {
                            int id = e.getKey();
                            JSONObject info = new JSONObject();
                            info.put("hits", e.getValue());
                            Set<String> ms = cmdMethods.get(id);
                            if (ms != null && !ms.isEmpty()) info.put("methods", new JSONArray(ms));
                            Set<String> ss = cmdSubcmds.get(id);
                            if (ss != null && !ss.isEmpty()) info.put("subcmds", new JSONArray(ss));
                            Set<String> ks = cmdKeys.get(id);
                            if (ks != null && !ks.isEmpty()) info.put("keys", new JSONArray(ks));
                            Set<String> srcs = cmdSources.get(id);
                            if (srcs != null && !srcs.isEmpty()) info.put("from", new JSONArray(srcs));
                            cmdsJson.put(String.valueOf(id), info);
                        }

                        JSONObject featJson = new JSONObject();
                        for (Map.Entry<String, Integer> e : featCounts.entrySet()) {
                            featJson.put(e.getKey(), e.getValue());
                        }

                        JSONObject constJson = new JSONObject();
                        for (Map.Entry<String, Integer> e : cmdConsts.entrySet()) {
                            constJson.put(e.getKey(), e.getValue());
                        }

                        out.put("ok", true);
                        out.put("filesScanned", scannedFiles.size());
                        out.put("jsCount", jsCount);
                        out.put("htmlCount", htmlCount);
                        out.put("queueRemaining", jsQueue.size() + htmlQueue.size());
                        out.put("skippedLibs", skippedLibs);
                        out.put("fileList", new JSONArray(scannedFiles));
                        out.put("routes", new JSONArray(routes));
                        out.put("featureHits", featJson);
                        out.put("cmdConstants", constJson);
                        out.put("apiSnippets", snipJson);
                        out.put("cmds", cmdsJson);
                    } catch (Exception e) {
                        try {
                            out.put("ok", false);
                            out.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
                        } catch (Exception ignored) {}
                    }
                    postNativeResponse(callbackId, out.toString());
                }
            });
        }

        private boolean isPrivateLanHost(String host) {
            if (host == null || host.isEmpty()) return false;
            if (host.equalsIgnoreCase("localhost") || host.equals("127.0.0.1")) return true;
            Matcher m = Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$").matcher(host);
            if (!m.matches()) return false;
            int a = Integer.parseInt(m.group(1));
            int b = Integer.parseInt(m.group(2));
            return (a == 192 && b == 168) || (a == 10) || (a == 172 && b >= 16 && b <= 31);
        }

        private String httpGetText(String urlStr, int maxBytes) {
            HttpURLConnection conn = null;
            InputStream is = null;
            try {
                URL url = new URL(urlStr);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(3000);
                conn.setReadTimeout(4500);
                conn.setUseCaches(false);
                conn.setRequestProperty("Accept-Encoding", "identity");
                conn.setRequestProperty("Referer", url.getProtocol() + "://" + url.getHost() + "/");
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) return null;
                is = conn.getInputStream();
                ByteArrayOutputStream baos = new ByteArrayOutputStream(8192);
                byte[] buf = new byte[8192];
                int n, total = 0;
                while ((n = is.read(buf)) != -1) {
                    int take = Math.min(n, maxBytes - total);
                    if (take <= 0) break;
                    baos.write(buf, 0, take);
                    total += take;
                }
                return baos.toString("UTF-8");
            } catch (Exception ignored) {
                return null;
            } finally {
                if (is != null) { try { is.close(); } catch (Exception ignored) {} }
                if (conn != null) conn.disconnect();
            }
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