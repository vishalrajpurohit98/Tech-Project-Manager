package com.vishalrajpurohit.studyhub;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.OpenableColumns;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.util.Base64;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Study Hub native bridge.
 * - setWidget: stores today's plan for the home-screen widget and refreshes it.
 * - takeShare: text, links and files shared into the app from other apps.
 * - listen*: reading a chapter aloud in a foreground service, so it keeps going with the screen off.
 * - openUrl: opens a link (for example an app update) in the phone's browser.
 */
@CapacitorPlugin(name = "StudyNative")
public class StudyNativePlugin extends Plugin {
    static final String PREFS = "studyhub";
    static final long MAX_SHARE_BYTES = 25L * 1024 * 1024;

    private JSObject pendingShare = null;

    @Override
    public void load() {
        ListenService.emitter = data -> notifyListeners("listen", data, false);
    }

    // ---------- Widget
    @PluginMethod
    public void setWidget(PluginCall call) {
        String json = call.getString("json", "");
        Context c = getContext();
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("widget", json).apply();
        StudyWidget.updateAll(c);
        call.resolve();
    }

    // ---------- Opening links outside the app
    @PluginMethod
    public void openUrl(PluginCall call) {
        String url = call.getString("url");
        if (url == null || url.isEmpty()) {
            call.reject("No link");
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            call.resolve();
        } catch (Exception e) {
            call.reject("Couldn't open the link", e);
        }
    }

    // ---------- Sharing into Study Hub
    @Override
    protected void handleOnNewIntent(Intent intent) {
        super.handleOnNewIntent(intent);
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action)) return;
        final Intent copy = new Intent(intent);
        // Mark it handled so a screen rotation does not add the same share twice.
        intent.setAction(Intent.ACTION_MAIN);
        new Thread(() -> {
            JSObject data = readShare(copy);
            synchronized (StudyNativePlugin.this) {
                pendingShare = data;
            }
            notifyListeners("share", new JSObject(), true);
        }).start();
    }

    @PluginMethod
    public void takeShare(PluginCall call) {
        JSObject out;
        synchronized (this) {
            out = pendingShare;
            pendingShare = null;
        }
        call.resolve(out == null ? new JSObject() : out);
    }

    private JSObject readShare(Intent intent) {
        JSObject o = new JSObject();
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        String subject = intent.getStringExtra(Intent.EXTRA_SUBJECT);
        if (text != null) o.put("text", text);
        if (subject != null) o.put("subject", subject);
        Uri uri;
        if (Build.VERSION.SDK_INT >= 33) {
            uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
        } else {
            uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        }
        if (uri != null) {
            JSObject f = new JSObject();
            ContentResolver cr = getContext().getContentResolver();
            String name = "shared-file";
            long size = -1;
            try (Cursor cur = cr.query(uri, null, null, null, null)) {
                if (cur != null && cur.moveToFirst()) {
                    int ni = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    int si = cur.getColumnIndex(OpenableColumns.SIZE);
                    if (ni >= 0 && cur.getString(ni) != null) name = cur.getString(ni);
                    if (si >= 0 && !cur.isNull(si)) size = cur.getLong(si);
                }
            } catch (Exception ignored) {
            }
            String mime = cr.getType(uri);
            if (mime == null) mime = intent.getType();
            f.put("name", name);
            f.put("mime", mime == null ? "" : mime);
            f.put("size", size);
            if (size > MAX_SHARE_BYTES) {
                f.put("error", "too-large");
            } else {
                try (InputStream in = cr.openInputStream(uri)) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[65536];
                    int n;
                    long total = 0;
                    while (in != null && (n = in.read(buf)) > 0) {
                        total += n;
                        if (total > MAX_SHARE_BYTES) {
                            f.put("error", "too-large");
                            break;
                        }
                        bos.write(buf, 0, n);
                    }
                    if (!f.has("error")) f.put("data", Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP));
                } catch (Exception e) {
                    f.put("error", "unreadable");
                }
            }
            o.put("file", f);
        }
        return o;
    }

    // ---------- Reading aloud
    @PluginMethod
    public void listenStart(PluginCall call) {
        JSArray segs = call.getArray("segments", new JSArray());
        JSArray models = call.getArray("models", new JSArray());
        List<String> s = new ArrayList<>();
        List<String> m = new ArrayList<>();
        try {
            for (int i = 0; i < segs.length(); i++) s.add(segs.getString(i));
            for (int i = 0; i < models.length(); i++) m.add(models.getString(i));
        } catch (Exception e) {
            call.reject("Bad text");
            return;
        }
        if (s.isEmpty()) {
            call.reject("Nothing to read");
            return;
        }
        ListenService.Config cfg = new ListenService.Config();
        cfg.title = call.getString("title", "Study Hub");
        cfg.chapterId = call.getString("chapterId", "");
        cfg.segments = s;
        cfg.index = Math.max(0, Math.min(s.size() - 1, call.getInt("index", 0)));
        cfg.mode = call.getString("mode", "phone");
        cfg.key = call.getString("key", "");
        cfg.models = m;
        cfg.voice = call.getString("voice", "Kore");
        cfg.phoneVoice = call.getString("phoneVoice", "");
        Double sp = call.getDouble("speed", 1.0);
        cfg.speed = sp == null ? 1f : sp.floatValue();
        ListenService.start(getContext(), cfg);
        call.resolve();
    }

    @PluginMethod
    public void listenPause(PluginCall call) {
        ListenService.command(getContext(), ListenService.A_PAUSE, -1);
        call.resolve();
    }

    @PluginMethod
    public void listenResume(PluginCall call) {
        ListenService.command(getContext(), ListenService.A_PLAY, -1);
        call.resolve();
    }

    @PluginMethod
    public void listenJump(PluginCall call) {
        ListenService.command(getContext(), ListenService.A_JUMP, call.getInt("index", 0));
        call.resolve();
    }

    @PluginMethod
    public void listenStop(PluginCall call) {
        ListenService.command(getContext(), ListenService.A_STOP, -1);
        call.resolve();
    }

    @PluginMethod
    public void listenSpeed(PluginCall call) {
        Double sp = call.getDouble("speed", 1.0);
        ListenService.setSpeed(sp == null ? 1f : sp.floatValue());
        call.resolve();
    }

    /** The phone's text-to-speech engine and its voices, for the voice picker. */
    @PluginMethod
    public void listenVoices(PluginCall call) {
        final TextToSpeech[] holder = new TextToSpeech[1];
        // Created on the main thread, so the init callback (also on the main thread) always sees it.
        getActivity().runOnUiThread(() -> holder[0] = new TextToSpeech(getContext(), status -> {
            TextToSpeech t = holder[0];
            JSObject out = new JSObject();
            JSArray arr = new JSArray();
            try {
                if (status == TextToSpeech.SUCCESS && t != null) {
                    String eng = t.getDefaultEngine();
                    out.put("engine", eng == null ? "" : eng);
                    String label = eng;
                    for (TextToSpeech.EngineInfo e : t.getEngines()) if (e.name.equals(eng)) label = e.label;
                    out.put("engineLabel", label == null ? "" : label);
                    Voice dv = null;
                    try {
                        dv = t.getDefaultVoice();
                    } catch (Exception ignored) {
                    }
                    out.put("defaultVoice", dv == null ? "" : dv.getName());
                    Set<Voice> vs = null;
                    try {
                        vs = t.getVoices();
                    } catch (Exception ignored) {
                    }
                    if (vs != null) {
                        for (Voice v : vs) {
                            JSObject o = new JSObject();
                            o.put("name", v.getName());
                            o.put("locale", v.getLocale() == null ? "" : v.getLocale().toLanguageTag());
                            o.put("quality", v.getQuality());
                            o.put("network", v.isNetworkConnectionRequired());
                            o.put("installed", v.getFeatures() == null || !v.getFeatures().contains("notInstalled"));
                            arr.put(o);
                        }
                    }
                }
                out.put("voices", arr);
                call.resolve(out);
            } catch (Exception e) {
                call.reject("Couldn't list the phone's voices", e);
            } finally {
                if (t != null) t.shutdown();
            }
        }));
    }

    @PluginMethod
    public void listenState(PluginCall call) {
        call.resolve(ListenService.snapshot());
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
