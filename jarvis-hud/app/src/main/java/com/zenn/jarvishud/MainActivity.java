package com.zenn.jarvishud;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.AlarmClock;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.WindowManager;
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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.io.File;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity {
    private static final String HOST = "jarvis.app";
    private static final int REQ_MIC = 7;
    private static final int REQ_FILE = 9;
    private android.webkit.ValueCallback<Uri[]> fileCb;

    private WebView web;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private SpeechRecognizer recognizer;
    private boolean wantListening = false;
    private boolean speaking = false;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, CountDownLatch> synthWait = new ConcurrentHashMap<>();
    private OutputStream saveOut;
    private Uri saveUri;

    private static final Map<String, String[]> KNOWN = new HashMap<>();
    static {
        KNOWN.put("youtube", new String[]{"com.google.android.youtube"});
        KNOWN.put("tiktok", new String[]{"com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically.go"});
        KNOWN.put("instagram", new String[]{"com.instagram.android"});
        KNOWN.put("whatsapp", new String[]{"com.whatsapp", "com.whatsapp.w4b"});
        KNOWN.put("spotify", new String[]{"com.spotify.music"});
        KNOWN.put("netflix", new String[]{"com.netflix.mediaclient"});
        KNOWN.put("discord", new String[]{"com.discord"});
        KNOWN.put("chrome", new String[]{"com.android.chrome"});
        KNOWN.put("gmail", new String[]{"com.google.android.gm"});
        KNOWN.put("maps", new String[]{"com.google.android.apps.maps"});
        KNOWN.put("googlemaps", new String[]{"com.google.android.apps.maps"});
        KNOWN.put("snapchat", new String[]{"com.snapchat.android"});
        KNOWN.put("telegram", new String[]{"org.telegram.messenger"});
        KNOWN.put("facebook", new String[]{"com.facebook.katana"});
        KNOWN.put("twitter", new String[]{"com.twitter.android"});
        KNOWN.put("x", new String[]{"com.twitter.android"});
        KNOWN.put("roblox", new String[]{"com.roblox.client"});
        KNOWN.put("claude", new String[]{"com.anthropic.claude"});
        KNOWN.put("chatgpt", new String[]{"com.openai.chatgpt"});
        KNOWN.put("capcut", new String[]{"com.lemon.lvoverseas"});
        KNOWN.put("youtubemusic", new String[]{"com.google.android.apps.youtube.music"});
        KNOWN.put("playstore", new String[]{"com.android.vending"});
        KNOWN.put("googleplay", new String[]{"com.android.vending"});
        KNOWN.put("waze", new String[]{"com.waze"});
        KNOWN.put("google", new String[]{"com.google.android.googlequicksearchbox"});
        KNOWN.put("photos", new String[]{"com.google.android.apps.photos"});
        KNOWN.put("gallery", new String[]{"com.google.android.apps.photos", "com.sec.android.gallery3d", "com.miui.gallery"});
    }

    private static String norm(String x) { return x == null ? "" : x.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""); }

    private boolean launchPackage(String pkg) {
        Intent li = getPackageManager().getLaunchIntentForPackage(pkg);
        if (li == null) return false;
        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        main.post(() -> { try { startActivity(li); } catch (Exception ignored) {} });
        return true;
    }

    private boolean openAppByName(String name) {
        String q = norm(name).replaceAll("^(the|my)", "").replaceAll("app$", "");
        if (q.isEmpty()) return false;
        if (q.equals("camera")) { main.post(() -> { try { startActivity(new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)); } catch (Exception ignored) {} }); return true; }
        if (q.equals("settings")) { main.post(() -> { try { startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS)); } catch (Exception ignored) {} }); return true; }
        String[] pk = KNOWN.get(q);
        if (pk != null) for (String p : pk) if (launchPackage(p)) return true;
        PackageManager pm = getPackageManager();
        Intent m = new Intent(Intent.ACTION_MAIN);
        m.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = pm.queryIntentActivities(m, 0);
        ResolveInfo best = null;
        int bestScore = 0;
        for (ResolveInfo ri : apps) {
            String label = norm(ri.loadLabel(pm).toString());
            if (label.isEmpty()) continue;
            int score = label.equals(q) ? 4 : label.startsWith(q) ? 3 : label.contains(q) ? 2 : (q.length() > 3 && q.contains(label) && label.length() > 2) ? 1 : 0;
            if (score > bestScore) { best = ri; bestScore = score; }
        }
        return best != null && launchPackage(best.activityInfo.packageName);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onPermissionRequest(PermissionRequest request) { request.grant(request.getResources()); }
            @Override public boolean onShowFileChooser(WebView v, android.webkit.ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                try { startActivityForResult(params.createIntent(), REQ_FILE); }
                catch (Exception e) { fileCb = null; return false; }
                return true;
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (HOST.equals(u.getHost())) return false;
                openExternal(u.toString());
                return true;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (!HOST.equals(u.getHost())) return null;
                String path = u.getPath() == null ? "/" : u.getPath();
                try {
                    if (path.equals("/fetch")) {
                        String target = u.getQueryParameter("url");
                        return proxy(target);
                    }
                    InputStream in = getAssets().open("index.html");
                    return new WebResourceResponse("text/html", "utf-8", in);
                } catch (Exception e) {
                    return text("ERROR: " + e.getMessage(), 502);
                }
            }
        });

        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                Locale uk = Locale.UK;
                if (tts.isLanguageAvailable(uk) >= TextToSpeech.LANG_AVAILABLE) tts.setLanguage(uk); else tts.setLanguage(Locale.US);
                tts.setPitch(0.9f);
                tts.setSpeechRate(1.0f);
                ttsReady = true;
            }
        });
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { if (id.startsWith("syn")) return; speaking = true; main.post(() -> stopRecognizer()); }
            @Override public void onDone(String id) { if (id.startsWith("syn")) { CountDownLatch l = synthWait.remove(id); if (l != null) l.countDown(); return; } afterSpeech(); }
            @Override public void onError(String id) { if (id.startsWith("syn")) { CountDownLatch l = synthWait.remove(id); if (l != null) l.countDown(); return; } afterSpeech(); }
        });

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
        }
        web.loadUrl("https://" + HOST + "/index.html");
    }

    private void afterSpeech() {
        speaking = false;
        main.post(() -> {
            js("window._ttsDone&&window._ttsDone()");
            if (wantListening) main.postDelayed(this::startRecognizer, 250);
        });
    }

    // ---------- web proxy (lets the page read search results, news, etc. with no API keys) ----------
    private WebResourceResponse proxy(String target) throws Exception {
        if (target == null || !(target.startsWith("https://") || target.startsWith("http://"))) return text("bad url", 400);
        HttpURLConnection c = (HttpURLConnection) new URL(target).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124 Mobile Safari/537.36");
        c.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        if (in != null) while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        WebResourceResponse r = new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(out.toByteArray()));
        r.setStatusCodeAndReasonPhrase(code >= 400 ? 502 : 200, code >= 400 ? "Bad Gateway" : "OK");
        Map<String, String> h = new HashMap<>();
        h.put("Access-Control-Allow-Origin", "*");
        r.setResponseHeaders(h);
        return r;
    }

    private WebResourceResponse text(String msg, int code) {
        WebResourceResponse r = new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(msg.getBytes(StandardCharsets.UTF_8)));
        r.setStatusCodeAndReasonPhrase(code, code == 400 ? "Bad Request" : "Bad Gateway");
        return r;
    }

    // ---------- speech recognition (continuous, for the "Jarvis" wake word) ----------
    private void startRecognizer() {
        if (!wantListening || speaking) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            js("window.onNativeSpeechError&&window.onNativeSpeechError('unavailable')");
            wantListening = false;
            return;
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle b) {}
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float v) {}
                @Override public void onBufferReceived(byte[] b) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onPartialResults(Bundle b) {}
                @Override public void onEvent(int t, Bundle b) {}
                @Override public void onError(int error) {
                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        wantListening = false;
                        js("window.onNativeSpeechError&&window.onNativeSpeechError('not-allowed')");
                        return;
                    }
                    long delay = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ? 800 : 250;
                    main.postDelayed(MainActivity.this::startRecognizer, delay);
                }
                @Override public void onResults(Bundle b) {
                    ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (r != null && !r.isEmpty()) js("window.onNativeSpeech&&window.onNativeSpeech(" + JSONObject.quote(r.get(0)) + ")");
                    main.postDelayed(MainActivity.this::startRecognizer, 200);
                }
            });
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US");
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        muteBeep(true);
        try { recognizer.startListening(i); } catch (Exception e) { main.postDelayed(this::startRecognizer, 1000); }
    }

    private void stopRecognizer() {
        if (recognizer != null) { try { recognizer.cancel(); } catch (Exception ignored) {} }
    }

    private void muteBeep(boolean mute) {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, mute ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
        } catch (Exception ignored) {}
    }

    private void js(String code) {
        main.post(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    private void openExternal(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (Exception e) { Toast.makeText(this, "Can't open " + url, Toast.LENGTH_SHORT).show(); }
    }

    // ---------- bridge used by index.html ----------
    class Bridge {
        @JavascriptInterface public void startListening() { main.post(() -> { wantListening = true; startRecognizer(); }); }
        @JavascriptInterface public void stopListening() { main.post(() -> { wantListening = false; stopRecognizer(); muteBeep(false); }); }

        @JavascriptInterface public void speak(String text) {
            if (!ttsReady) { afterSpeech(); return; }
            Bundle p = new Bundle();
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, p, "j" + System.currentTimeMillis());
        }
        @JavascriptInterface public void stopSpeaking() { if (tts != null) tts.stop(); afterSpeech(); }

        @JavascriptInterface public void setAlarm(int hour, int minute, String label) {
            main.post(() -> {
                Intent i = new Intent(AlarmClock.ACTION_SET_ALARM);
                i.putExtra(AlarmClock.EXTRA_HOUR, hour);
                i.putExtra(AlarmClock.EXTRA_MINUTES, minute);
                i.putExtra(AlarmClock.EXTRA_MESSAGE, label);
                i.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
                try { startActivity(i); } catch (Exception e) { Toast.makeText(MainActivity.this, "No clock app found", Toast.LENGTH_SHORT).show(); }
            });
        }
        @JavascriptInterface public void setTimer(int seconds, String label) {
            main.post(() -> {
                Intent i = new Intent(AlarmClock.ACTION_SET_TIMER);
                i.putExtra(AlarmClock.EXTRA_LENGTH, seconds);
                i.putExtra(AlarmClock.EXTRA_MESSAGE, label);
                i.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
                try { startActivity(i); } catch (Exception e) { Toast.makeText(MainActivity.this, "No clock app found", Toast.LENGTH_SHORT).show(); }
            });
        }
        @JavascriptInterface public void openUrl(String url) { main.post(() -> openExternal(url)); }

        @JavascriptInterface public boolean openApp(String name) { return openAppByName(name); }

        // ----- turn text into a WAV voice clip (so the narration can be recorded into videos) -----
        @JavascriptInterface public String synth(String text, float rate, float pitch) {
            if (!ttsReady) return "";
            try {
                String id = "syn" + System.nanoTime();
                File f = new File(getCacheDir(), id + ".wav");
                CountDownLatch latch = new CountDownLatch(1);
                synthWait.put(id, latch);
                tts.setSpeechRate(rate);
                tts.setPitch(pitch);
                int ok = tts.synthesizeToFile(text, new Bundle(), f, id);
                if (ok != TextToSpeech.SUCCESS) { synthWait.remove(id); return ""; }
                latch.await(20, TimeUnit.SECONDS);
                tts.setSpeechRate(1.0f);
                tts.setPitch(0.9f);
                if (!f.exists()) return "";
                byte[] bytes = java.nio.file.Files.readAllBytes(f.toPath());
                f.delete();
                return Base64.encodeToString(bytes, Base64.NO_WRAP);
            } catch (Exception e) { return ""; }
        }

        @JavascriptInterface public void copy(String text) {
            main.post(() -> {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("caption", text));
            });
        }

        @JavascriptInterface public boolean youtubeSearch(String query) {
            Intent i = new Intent(Intent.ACTION_SEARCH);
            i.setPackage("com.google.android.youtube");
            i.putExtra("query", query);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (getPackageManager().getLaunchIntentForPackage("com.google.android.youtube") == null) return false;
            main.post(() -> { try { startActivity(i); } catch (Exception e) { openExternal("https://www.youtube.com/results?search_query=" + Uri.encode(query)); } });
            return true;
        }

        // ----- save a video made in the studio into the phone gallery (Movies/Jarvis) -----
        @JavascriptInterface public boolean saveBegin(String filename, String mime) {
            try {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Video.Media.DISPLAY_NAME, filename);
                v.put(MediaStore.Video.Media.MIME_TYPE, mime);
                v.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Jarvis");
                saveUri = getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
                saveOut = getContentResolver().openOutputStream(saveUri);
                return saveOut != null;
            } catch (Exception e) { return false; }
        }
        @JavascriptInterface public boolean saveChunk(String b64) {
            try { saveOut.write(Base64.decode(b64, Base64.DEFAULT)); return true; } catch (Exception e) { return false; }
        }
        @JavascriptInterface public String saveEnd() {
            try { saveOut.close(); saveOut = null; return saveUri.toString(); } catch (Exception e) { return ""; }
        }

        // ----- send the saved video straight into TikTok / YouTube / Instagram -----
        @JavascriptInterface public boolean shareVideo(String uri, String app) {
            String[] pkgs;
            String a = norm(app);
            if (a.equals("tiktok")) pkgs = KNOWN.get("tiktok");
            else if (a.equals("youtube")) pkgs = KNOWN.get("youtube");
            else if (a.equals("instagram")) pkgs = KNOWN.get("instagram");
            else pkgs = new String[0];
            Intent s = new Intent(Intent.ACTION_SEND);
            s.setType("video/*");
            s.putExtra(Intent.EXTRA_STREAM, Uri.parse(uri));
            s.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            for (String p : pkgs) {
                if (getPackageManager().getLaunchIntentForPackage(p) != null) {
                    s.setPackage(p);
                    main.post(() -> { try { startActivity(s); } catch (Exception e) { startActivity(Intent.createChooser(new Intent(s).setPackage(null), "Post video")); } });
                    return true;
                }
            }
            if (pkgs.length > 0) return false;
            main.post(() -> startActivity(Intent.createChooser(s, "Share video").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
            return true;
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == REQ_MIC && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED && wantListening) startRecognizer();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_FILE && fileCb != null) {
            fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            fileCb = null;
        }
    }

    @Override protected void onPause() { super.onPause(); stopRecognizer(); muteBeep(false); }
    @Override protected void onResume() { super.onResume(); if (wantListening) main.postDelayed(this::startRecognizer, 400); }

    @Override
    protected void onDestroy() {
        muteBeep(false);
        if (recognizer != null) recognizer.destroy();
        if (tts != null) tts.shutdown();
        if (web != null) web.destroy();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack(); else super.onBackPressed();
    }
}
