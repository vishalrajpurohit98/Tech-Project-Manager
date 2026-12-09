package com.vishalrajpurohit.studyhub;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.Base64;

import com.getcapacitor.JSObject;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a chapter aloud as a foreground media service, so it keeps playing with the screen off.
 * Audio for each section comes from Gemini's natural voices (with the user's own API key) or, as a
 * fallback, from the phone's text-to-speech. Sections are prepared a little ahead and cached, so
 * replaying a chapter costs nothing.
 */
public class ListenService extends Service implements AudioManager.OnAudioFocusChangeListener {

    interface Emitter {
        void emit(JSObject data);
    }

    static class Config {
        String title, chapterId, mode, key, voice;
        String phoneVoice = ""; // "" = the voice chosen in the phone's text-to-speech settings
        List<String> segments, models;
        int index;
        float speed = 1f;
    }

    static final String A_START = "sh.listen.START", A_PLAY = "sh.listen.PLAY", A_PAUSE = "sh.listen.PAUSE",
            A_TOGGLE = "sh.listen.TOGGLE", A_NEXT = "sh.listen.NEXT", A_PREV = "sh.listen.PREV",
            A_JUMP = "sh.listen.JUMP", A_STOP = "sh.listen.STOP";
    static final String CHANNEL = "listen";
    static final int NOTIF_ID = 4711;
    static final int AHEAD = 2;
    static final String GEM = "https://generativelanguage.googleapis.com/v1beta/models/";

    static volatile Emitter emitter;
    static volatile Config pending;
    static volatile ListenService self;
    static volatile float speed = 1f;

    private Config cfg;
    private int index;
    private int generation;
    private boolean playing, wantPlay, focusPaused;
    private String state = "stopped";
    private String source = "phone";
    private int loadedIndex = -1;
    private boolean naturalOff;
    private boolean direct; // phone voice: Android's speech engine reads the parts itself (no audio files)
    private boolean fallbackTold;

    private MediaPlayer mp;
    private MediaSession session;
    private AudioManager am;
    private AudioFocusRequest focusReq;
    private PowerManager.WakeLock wake;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<Integer, File> ready = new ConcurrentHashMap<>();
    private final Set<Integer> inFlight = ConcurrentHashMap.newKeySet();

    private TextToSpeech tts;
    private volatile boolean ttsReady;
    private final CountDownLatch ttsInit = new CountDownLatch(1);
    private final Map<String, CountDownLatch> ttsWait = new ConcurrentHashMap<>();
    private final Set<String> ttsFailed = ConcurrentHashMap.newKeySet();
    private String ttsVoiceName = "";
    private String appliedFor = null;

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction()) && playing) pause();
        }
    };

    // ---------- Static entry points used by the plugin
    static void start(Context c, Config cfg) {
        pending = cfg;
        speed = cfg.speed;
        Intent i = new Intent(c, ListenService.class).setAction(A_START);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    static void command(Context c, String action, int index) {
        ListenService s = self;
        if (s == null) {
            if (A_STOP.equals(action)) emit("stopped", -1, null);
            return;
        }
        s.main.post(() -> s.handle(action, index));
    }

    static void setSpeed(float sp) {
        speed = Math.max(0.5f, Math.min(2f, sp));
        ListenService s = self;
        if (s != null) s.main.post(s::speedChanged);
    }

    static JSObject snapshot() {
        ListenService s = self;
        JSObject o = new JSObject();
        if (s == null || s.cfg == null) {
            o.put("state", "stopped");
            return o;
        }
        o.put("state", s.state);
        o.put("index", s.index);
        o.put("total", s.cfg.segments.size());
        o.put("source", s.source);
        o.put("chapterId", s.cfg.chapterId);
        return o;
    }

    private static void emit(String state, int index, String message) {
        Emitter e = emitter;
        ListenService s = self;
        if (e == null) return;
        JSObject o = new JSObject();
        o.put("state", state);
        if (index >= 0) o.put("index", index);
        if (s != null && s.cfg != null) {
            o.put("total", s.cfg.segments.size());
            o.put("source", s.source);
            o.put("chapterId", s.cfg.chapterId);
        }
        if (message != null) o.put("message", message);
        try {
            e.emit(o);
        } catch (Exception ignored) {
        }
    }

    // ---------- Service lifecycle
    @Override
    public void onCreate() {
        super.onCreate();
        self = this;
        am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StudyHub:listen");
        wake.setReferenceCounted(false);
        session = new MediaSession(this, "StudyHubListen");
        session.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                handle(A_PLAY, -1);
            }

            @Override
            public void onPause() {
                handle(A_PAUSE, -1);
            }

            @Override
            public void onSkipToNext() {
                handle(A_NEXT, -1);
            }

            @Override
            public void onSkipToPrevious() {
                handle(A_PREV, -1);
            }

            @Override
            public void onStop() {
                handle(A_STOP, -1);
            }
        });
        session.setActive(true);
        createChannel();
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (A_START.equals(action)) {
            // Started with startForegroundService: the notification must appear straight away.
            goForeground(buildNotification());
            Config c = pending;
            pending = null;
            if (c == null) {
                stopAll(false);
                return START_NOT_STICKY;
            }
            begin(c);
        } else if (action != null) {
            if (cfg == null) {
                // A notification button pressed after the reader ended.
                stopSelf();
                return START_NOT_STICKY;
            }
            handle(action, -1);
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Keep reading if the app is swiped away while playing; stop if paused.
        if (!playing) stopAll(true);
    }

    @Override
    public void onDestroy() {
        releasePlayer();
        try {
            unregisterReceiver(noisy);
        } catch (Exception ignored) {
        }
        try {
            session.release();
        } catch (Exception ignored) {
        }
        if (tts != null) {
            try {
                tts.shutdown();
            } catch (Exception ignored) {
            }
        }
        worker.shutdownNow();
        if (wake.isHeld()) wake.release();
        abandonFocus();
        if (self == this) self = null;
        super.onDestroy();
    }

    // ---------- Commands
    private void begin(Config c) {
        generation++;
        worker.shutdownNow();
        worker = Executors.newSingleThreadExecutor();
        ready.clear();
        inFlight.clear();
        releasePlayer();
        cfg = c;
        index = c.index;
        naturalOff = !"natural".equals(c.mode) || c.key == null || c.key.isEmpty();
        fallbackTold = false;
        source = naturalOff ? "phone" : "natural";
        wantPlay = true;
        state = "preparing";
        goForeground(buildNotification());
        wake.acquire(30 * 60 * 1000L);
        requestFocus();
        ensureTts();
        emit("preparing", index, null);
        direct = naturalOff;
        if (direct) {
            final int gen = generation;
            worker.submit(() -> {
                try {
                    ttsInit.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                if (ttsReady) applyVoice(cfg == null ? "" : cfg.phoneVoice);
                main.post(() -> {
                    if (gen != generation || cfg == null) return;
                    if (!ttsReady) {
                        emit("error", -1, "This phone has no text-to-speech voice. Install or turn on \"Speech Services by Google\" in Settings.");
                        stopAll(true);
                        return;
                    }
                    speakFrom(index);
                });
            });
            return;
        }
        prepare(index);
        for (int k = 1; k <= AHEAD; k++) prepare(index + k);
    }

    /** Phone voice: queue this part and the rest with Android's speech engine. */
    private void speakFrom(int from) {
        if (cfg == null || tts == null) return;
        int n = cfg.segments.size();
        if (from >= n) {
            finish();
            return;
        }
        index = Math.max(0, from);
        try {
            tts.stop();
            tts.setSpeechRate(speed);
            tts.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            for (int k = index; k < n; k++) {
                Bundle b = new Bundle();
                String id = "s" + generation + "_" + k;
                b.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, id);
                int r = tts.speak(cfg.segments.get(k), k == index ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, b, id);
                if (r != TextToSpeech.SUCCESS) {
                    if (k == index) {
                        emit("error", index, "The phone's voice couldn't start. Check Settings → Text-to-speech output.");
                        stopAll(true);
                        return;
                    }
                    break;
                }
            }
            wantPlay = true;
            playing = true;
            state = "preparing";
            refresh();
        } catch (Exception e) {
            emit("error", index, "The phone's voice couldn't start: " + e.getMessage());
            stopAll(true);
        }
    }

    private void onSpoken(String id, boolean started, boolean failed) {
        // id = s<generation>_<part>
        try {
            String[] p = id.substring(1).split("_");
            final int gen = Integer.parseInt(p[0]);
            final int k = Integer.parseInt(p[1]);
            main.post(() -> {
                if (gen != generation || cfg == null || !direct) return;
                if (started) {
                    index = k;
                    playing = true;
                    state = "playing";
                    emit("playing", k, null);
                    refresh();
                } else if (failed) {
                    if (wantPlay) speakFrom(k + 1);
                } else if (k >= cfg.segments.size() - 1 && wantPlay) {
                    finish();
                }
            });
        } catch (Exception ignored) {
        }
    }

    void handle(String action, int i) {
        if (cfg == null) return;
        switch (action) {
            case A_PLAY:
                resume();
                break;
            case A_PAUSE:
                pause();
                break;
            case A_TOGGLE:
                if (playing || (wantPlay && "preparing".equals(state))) pause();
                else resume();
                break;
            case A_NEXT:
                jump(index + 1);
                break;
            case A_PREV:
                jump(index - 1);
                break;
            case A_JUMP:
                jump(i);
                break;
            case A_STOP:
                stopAll(true);
                break;
        }
    }

    private void resume() {
        wantPlay = true;
        requestFocus();
        wake.acquire(30 * 60 * 1000L);
        if (direct) {
            speakFrom(index);
            return;
        }
        if (mp != null && loadedIndex == index) {
            try {
                mp.start();
                applySpeed();
                playing = true;
                state = "playing";
                emit("playing", index, null);
                refresh();
                return;
            } catch (Exception ignored) {
            }
        }
        state = "preparing";
        emit("preparing", index, null);
        refresh();
        prepare(index);
    }

    private void pause() {
        wantPlay = false;
        if (direct && tts != null) {
            try {
                tts.stop();
            } catch (Exception ignored) {
            }
        }
        if (mp != null && playing) {
            try {
                mp.pause();
            } catch (Exception ignored) {
            }
        }
        playing = false;
        state = "paused";
        emit("paused", index, null);
        refresh();
        if (wake.isHeld()) wake.release();
    }

    private void jump(int to) {
        if (cfg == null) return;
        int n = cfg.segments.size();
        if (to >= n) {
            finish();
            return;
        }
        if (direct) {
            speakFrom(Math.max(0, to));
            return;
        }
        index = Math.max(0, to);
        releasePlayer();
        wantPlay = true;
        playing = false;
        state = "preparing";
        emit("preparing", index, null);
        refresh();
        prepare(index);
        for (int k = 1; k <= AHEAD; k++) prepare(index + k);
    }

    private void finish() {
        emit("ended", index, null);
        stopAll(false);
    }

    private void stopAll(boolean tell) {
        generation++;
        if (tts != null) {
            try {
                tts.stop();
            } catch (Exception ignored) {
            }
        }
        releasePlayer();
        playing = false;
        wantPlay = false;
        state = "stopped";
        if (tell) emit("stopped", -1, null);
        cfg = null;
        abandonFocus();
        if (wake.isHeld()) wake.release();
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
        else stopForeground(true);
        stopSelf();
    }

    // ---------- Preparing audio
    private void prepare(int i) {
        if (cfg == null || i < 0 || i >= cfg.segments.size()) return;
        if (ready.containsKey(i)) {
            if (i == index && wantPlay && !playing) play(i);
            return;
        }
        if (!inFlight.add(i)) return;
        final int gen = generation;
        final String text = cfg.segments.get(i);
        worker.submit(() -> {
            File f = null;
            String msg = null;
            String src = "phone";
            try {
                if (!naturalOff) {
                    try {
                        f = natural(text);
                        src = "natural";
                    } catch (QuotaException q) {
                        naturalOff = true;
                        msg = q.getMessage();
                    } catch (Exception e) {
                        if (!fallbackTold) msg = "Natural voice didn't answer for one part, so the phone's voice read it.";
                    }
                }
                if (f == null) f = device(text);
            } catch (Exception e) {
                f = null;
                if (msg == null) msg = "Couldn't prepare this part: " + e.getMessage();
            }
            final File file = f;
            final String message = msg;
            final String from = src;
            main.post(() -> {
                inFlight.remove(i);
                if (gen != generation || cfg == null) return;
                if (message != null && !fallbackTold) {
                    fallbackTold = true;
                    emit(state, index, message);
                }
                if (file == null) {
                    if (i == index && wantPlay) {
                        // Skip a part that cannot be read rather than stopping the whole chapter.
                        jump(index + 1);
                    }
                    return;
                }
                ready.put(i, file);
                if (i == index) source = from;
                if (i == index && wantPlay && !playing) play(i);
            });
        });
    }

    private void play(int i) {
        File f = ready.get(i);
        if (f == null || cfg == null) return;
        releasePlayer();
        try {
            mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            mp.setDataSource(f.getPath());
            mp.setOnCompletionListener(p -> onDone());
            mp.setOnErrorListener((p, what, extra) -> {
                ready.remove(i);
                f.delete();
                main.post(() -> jump(index + 1));
                return true;
            });
            mp.prepare();
            loadedIndex = i;
            mp.start();
            applySpeed();
            playing = true;
            state = "playing";
            emit("playing", i, null);
            refresh();
            for (int k = 1; k <= AHEAD; k++) prepare(i + k);
            // Drop finished parts from memory (files stay in the cache for replays).
            for (Integer k : new ArrayList<>(ready.keySet())) if (k < i - 1) ready.remove(k);
        } catch (Exception e) {
            ready.remove(i);
            jump(i + 1);
        }
    }

    private void onDone() {
        playing = false;
        if (cfg == null) return;
        int next = index + 1;
        if (next >= cfg.segments.size()) {
            finish();
            return;
        }
        index = next;
        loadedIndex = -1;
        if (ready.containsKey(next)) play(next);
        else {
            state = "preparing";
            emit("preparing", next, null);
            refresh();
            prepare(next);
        }
    }

    private void speedChanged() {
        if (direct) {
            if (playing) speakFrom(index);
        } else applySpeed();
    }

    private void applySpeed() {
        if (mp == null || Build.VERSION.SDK_INT < 23) return;
        try {
            if (playing || mp.isPlaying()) {
                PlaybackParams p = mp.getPlaybackParams();
                p.setSpeed(speed);
                mp.setPlaybackParams(p);
            }
        } catch (Exception ignored) {
        }
    }

    private void releasePlayer() {
        if (mp != null) {
            try {
                mp.reset();
                mp.release();
            } catch (Exception ignored) {
            }
            mp = null;
        }
        loadedIndex = -1;
        playing = false;
    }

    // ---------- Gemini natural voice
    static class QuotaException extends Exception {
        QuotaException(String m) {
            super(m);
        }
    }

    private File cacheFile(String kind, String text) throws Exception {
        File dir = new File(getCacheDir(), "listen");
        if (!dir.exists()) dir.mkdirs();
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        byte[] h = md.digest((kind + "|" + text).getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : h) sb.append(String.format(Locale.US, "%02x", b));
        return new File(dir, sb + ".wav");
    }

    private File natural(String text) throws Exception {
        File out = cacheFile("n|" + cfg.voice, text);
        if (out.exists() && out.length() > 100) return out;
        SharedPreferences p = StudyNativePlugin.prefs(this);
        List<String> models = new ArrayList<>();
        String good = p.getString("tts_model", "");
        if (!good.isEmpty()) models.add(good);
        for (String m : cfg.models) if (!models.contains(m)) models.add(m);
        Exception last = null;
        boolean anyFound = false;
        for (String model : models) {
            int[] formats = p.getString("tts_model", "").equals(model)
                    ? new int[]{p.getInt("tts_fmt", 0), 1 - p.getInt("tts_fmt", 0)}
                    : (version(model) >= 3 ? new int[]{1, 0} : new int[]{0, 1});
            boolean nextModel = false;
            for (int fmt : formats) {
                for (int attempt = 0; attempt < 2; attempt++) {
                    HttpURLConnection c = (HttpURLConnection) new URL(GEM + model + ":generateContent").openConnection();
                    c.setRequestMethod("POST");
                    c.setConnectTimeout(20000);
                    c.setReadTimeout(120000);
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", "application/json");
                    c.setRequestProperty("x-goog-api-key", cfg.key);
                    try (OutputStream os = c.getOutputStream()) {
                        os.write(body(text, fmt).toString().getBytes(StandardCharsets.UTF_8));
                    }
                    int code = c.getResponseCode();
                    if (code == 200) {
                        byte[] wav = parseAudio(readAll(c.getInputStream()));
                        try (FileOutputStream fo = new FileOutputStream(out)) {
                            fo.write(wav);
                        }
                        p.edit().putString("tts_model", model).putInt("tts_fmt", fmt).apply();
                        trimCache();
                        return out;
                    }
                    String err = "";
                    try {
                        err = new String(readAll(c.getErrorStream()), StandardCharsets.UTF_8);
                    } catch (Exception ignored) {
                    }
                    c.disconnect();
                    if (code == 429) {
                        throw new QuotaException("Your Gemini voice limit for now is used up, so the phone's voice will read the rest. Audio already made is saved for replays.");
                    }
                    if (code == 401 || (code == 403 && err.toLowerCase(Locale.US).contains("api key")) || (code == 400 && err.contains("API_KEY_INVALID"))) {
                        throw new QuotaException("Your Gemini key wasn't accepted, so the phone's voice is reading. Check the key in the AI tutor settings.");
                    }
                    if (code == 403) {
                        throw new QuotaException("Gemini voices aren't enabled for your key, so the phone's voice is reading.");
                    }
                    if (code == 404) {
                        nextModel = true;
                        break;
                    }
                    anyFound = true;
                    if (code >= 500 && attempt == 0) {
                        Thread.sleep(1500);
                        continue;
                    }
                    last = new Exception("HTTP " + code + " " + err);
                    break; // try the other request format
                }
                if (nextModel) break;
            }
        }
        if (!anyFound) throw new QuotaException("Natural voices aren't available for your Gemini key yet, so the phone's voice is reading.");
        throw last != null ? last : new Exception("No Gemini speech model answered");
    }

    private static int version(String model) {
        Matcher m = Pattern.compile("gemini-(\\d+)").matcher(model);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private JSONObject body(String text, int fmt) throws Exception {
        JSONObject part = new JSONObject().put("text", text);
        JSONObject content = new JSONObject().put("parts", new JSONArray().put(part));
        if (fmt == 1) content.put("role", "user");
        JSONObject voiceCfg = fmt == 1
                ? new JSONObject().put("voice", cfg.voice)
                : new JSONObject().put("prebuiltVoiceConfig", new JSONObject().put("voiceName", cfg.voice));
        JSONObject gen = new JSONObject()
                .put("responseModalities", new JSONArray().put("AUDIO"))
                .put("speechConfig", new JSONObject().put("voiceConfig", voiceCfg));
        return new JSONObject().put("contents", new JSONArray().put(content)).put("generationConfig", gen);
    }

    static byte[] parseAudio(byte[] json) throws Exception {
        JSONObject r = new JSONObject(new String(json, StandardCharsets.UTF_8));
        JSONArray parts = r.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts");
        for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.getJSONObject(i);
            JSONObject d = p.optJSONObject("inlineData");
            if (d == null) d = p.optJSONObject("inline_data");
            if (d == null) continue;
            String mime = d.optString("mimeType", d.optString("mime_type", "")).toLowerCase(Locale.US);
            byte[] bytes = Base64.decode(d.getString("data"), Base64.DEFAULT);
            boolean riff = bytes.length > 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F';
            if (riff || mime.contains("wav")) return bytes;
            int rate = 24000;
            Matcher m = Pattern.compile("rate=(\\d+)").matcher(mime);
            if (m.find()) rate = Integer.parseInt(m.group(1));
            return wav(bytes, rate);
        }
        throw new Exception("No audio in the reply");
    }

    static byte[] wav(byte[] pcm, int rate) {
        int ch = 1, bits = 16, byteRate = rate * ch * bits / 8, len = pcm.length;
        byte[] h = new byte[44];
        put(h, 0, "RIFF");
        le32(h, 4, 36 + len);
        put(h, 8, "WAVE");
        put(h, 12, "fmt ");
        le32(h, 16, 16);
        le16(h, 20, 1);
        le16(h, 22, ch);
        le32(h, 24, rate);
        le32(h, 28, byteRate);
        le16(h, 32, ch * bits / 8);
        le16(h, 34, bits);
        put(h, 36, "data");
        le32(h, 40, len);
        byte[] out = Arrays.copyOf(h, 44 + len);
        System.arraycopy(pcm, 0, out, 44, len);
        return out;
    }

    private static void put(byte[] b, int o, String s) {
        for (int i = 0; i < 4; i++) b[o + i] = (byte) s.charAt(i);
    }

    private static void le32(byte[] b, int o, int v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >> 8);
        b[o + 2] = (byte) (v >> 16);
        b[o + 3] = (byte) (v >> 24);
    }

    private static void le16(byte[] b, int o, int v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >> 8);
    }

    private static byte[] readAll(InputStream in) throws Exception {
        if (in == null) return new byte[0];
        try (InputStream i = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = i.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    private void trimCache() {
        File dir = new File(getCacheDir(), "listen");
        File[] fs = dir.listFiles();
        if (fs == null) return;
        long total = 0;
        for (File f : fs) total += f.length();
        if (total < 300L * 1024 * 1024) return;
        Arrays.sort(fs, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File f : fs) {
            if (total < 200L * 1024 * 1024) break;
            total -= f.length();
            f.delete();
        }
    }

    // ---------- Phone voice
    private void ensureTts() {
        if (tts != null) return;
        tts = new TextToSpeech(getApplicationContext(), status -> {
            ttsReady = status == TextToSpeech.SUCCESS;
            ttsInit.countDown();
        });
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String id) {
                if (id != null && id.startsWith("s")) onSpoken(id, true, false);
            }

            @Override
            public void onDone(String id) {
                if (id != null && id.startsWith("s")) {
                    onSpoken(id, false, false);
                    return;
                }
                CountDownLatch l = ttsWait.remove(id);
                if (l != null) l.countDown();
            }

            @Override
            public void onError(String id) {
                if (id != null && id.startsWith("s")) {
                    onSpoken(id, false, true);
                    return;
                }
                ttsFailed.add(id);
                CountDownLatch l = ttsWait.remove(id);
                if (l != null) l.countDown();
            }
        });
    }

    /** Use the voice picked in Study Hub, else the engine's own default voice if it is English, else the best English voice. */
    private synchronized void applyVoice(String want) {
        if (want == null) want = "";
        if (want.equals(appliedFor)) return;
        appliedFor = want;
        try {
            Voice chosen = null;
            if (!want.isEmpty() && tts.getVoices() != null) {
                for (Voice v : tts.getVoices()) if (want.equals(v.getName())) {
                    chosen = v;
                    break;
                }
            }
            if (chosen == null) {
                Voice dv = tts.getDefaultVoice();
                if (dv != null && dv.getLocale() != null && "en".equals(dv.getLocale().getLanguage())) chosen = dv;
            }
            if (chosen == null) chosen = bestEnglish();
            if (chosen != null) tts.setVoice(chosen);
            else tts.setLanguage(new Locale("en", "IN"));
            Voice cur = tts.getVoice();
            ttsVoiceName = tts.getDefaultEngine() + "/" + (cur == null ? "" : cur.getName());
        } catch (Exception ignored) {
        }
    }

    private Voice bestEnglish() {
        try {
            Voice best = null;
            int bestScore = -1;
            for (Voice v : tts.getVoices()) {
                Locale l = v.getLocale();
                if (l == null || !"en".equals(l.getLanguage())) continue;
                if (v.getFeatures() != null && v.getFeatures().contains("notInstalled")) continue;
                int s = v.getQuality();
                if (v.isNetworkConnectionRequired()) s -= 50;
                String c = l.getCountry();
                if ("IN".equals(c)) s += 30;
                else if ("GB".equals(c)) s += 20;
                else if ("US".equals(c)) s += 15;
                if (s > bestScore) {
                    bestScore = s;
                    best = v;
                }
            }
            return best;
        } catch (Exception ignored) {
            return null;
        }
    }

    private File device(String text) throws Exception {
        ttsInit.await(10, TimeUnit.SECONDS);
        if (!ttsReady) throw new Exception("the phone has no text-to-speech voice");
        applyVoice(cfg == null ? "" : cfg.phoneVoice);
        File out = cacheFile("d|" + ttsVoiceName, text);
        if (out.exists() && out.length() > 100) return out;
        String id = "u" + System.nanoTime();
        CountDownLatch l = new CountDownLatch(1);
        ttsWait.put(id, l);
        Bundle params = new Bundle();
        params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, id);
        int r = tts.synthesizeToFile(text, params, out, id);
        if (r != TextToSpeech.SUCCESS) {
            ttsWait.remove(id);
            throw new Exception("the phone's voice couldn't start");
        }
        if (!l.await(120, TimeUnit.SECONDS) || ttsFailed.remove(id) || !out.exists()) {
            out.delete();
            throw new Exception("the phone's voice stopped");
        }
        return out;
    }

    // ---------- Audio focus
    private void requestFocus() {
        if (am == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            if (focusReq == null) {
                focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        .setOnAudioFocusChangeListener(this, main).build();
            }
            am.requestAudioFocus(focusReq);
        } else {
            am.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
    }

    private void abandonFocus() {
        if (am == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            if (focusReq != null) am.abandonAudioFocusRequest(focusReq);
        } else {
            am.abandonAudioFocus(this);
        }
    }

    @Override
    public void onAudioFocusChange(int change) {
        if (change == AudioManager.AUDIOFOCUS_LOSS) {
            if (playing) pause();
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            if (playing) {
                focusPaused = true;
                pause();
            }
        } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
            if (focusPaused) {
                focusPaused = false;
                resume();
            }
        }
    }

    // ---------- Notification and lock screen
    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Reading aloud", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Controls while Study Hub reads a chapter aloud");
        ch.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
    }

    private PendingIntent action(String a, int rc) {
        Intent i = new Intent(this, ListenService.class).setAction(a);
        return PendingIntent.getService(this, rc, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotification() {
        String title = cfg == null ? "Study Hub" : cfg.title;
        int total = cfg == null ? 0 : cfg.segments.size();
        String status = "preparing".equals(state) ? "Getting the next part ready…" : ("paused".equals(state) ? "Paused" : "Reading");
        String text = (total > 0 ? ("Part " + (index + 1) + " of " + total + " · ") : "") + status
                + ("natural".equals(source) ? " · Natural voice" : " · Phone voice");
        Intent open = new Intent(Intent.ACTION_VIEW, Uri.parse("studyhub://chapter/" + (cfg == null ? "" : Uri.encode(cfg.chapterId))));
        open.setClass(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 11, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        boolean active = playing || "preparing".equals(state);
        b.setSmallIcon(R.drawable.ic_stat_study)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(content)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(active)
                .setDeleteIntent(action(A_STOP, 5))
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_previous, "Previous", action(A_PREV, 1)).build())
                .addAction(new Notification.Action.Builder(active ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        active ? "Pause" : "Play", action(A_TOGGLE, 2)).build())
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_next, "Next", action(A_NEXT, 3)).build())
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Stop", action(A_STOP, 4)).build())
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2));
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return b.build();
    }

    private void goForeground(Notification n) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(NOTIF_ID, n);
    }

    private void refresh() {
        if (cfg == null) return;
        try {
            int total = cfg.segments.size();
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, cfg.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "Study Hub")
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, "Part " + (index + 1) + " of " + total)
                    .build());
            long acts = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                    | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_STOP;
            int st = playing ? PlaybackState.STATE_PLAYING : ("preparing".equals(state) ? PlaybackState.STATE_BUFFERING : PlaybackState.STATE_PAUSED);
            long pos = 0;
            try {
                if (mp != null) pos = mp.getCurrentPosition();
            } catch (Exception ignored) {
            }
            session.setPlaybackState(new PlaybackState.Builder().setActions(acts).setState(st, pos, playing ? speed : 0f).build());
            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.notify(NOTIF_ID, buildNotification());
        } catch (Exception ignored) {
        }
    }
}
