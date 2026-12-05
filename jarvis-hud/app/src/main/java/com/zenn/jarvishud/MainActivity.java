package com.zenn.jarvishud;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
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

    private WebView web;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private SpeechRecognizer recognizer;
    private boolean wantListening = false;
    private boolean speaking = false;
    private final Handler main = new Handler(Looper.getMainLooper());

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
            @Override public void onStart(String id) { speaking = true; main.post(() -> stopRecognizer()); }
            @Override public void onDone(String id) { afterSpeech(); }
            @Override public void onError(String id) { afterSpeech(); }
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
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == REQ_MIC && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED && wantListening) startRecognizer();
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
