package com.vishalrajpurohit.studyhub;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Home-screen widget: today's plan from the study timetable, with a Start button. */
public class StudyWidget extends AppWidgetProvider {

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        RemoteViews v = build(c);
        for (int id : ids) m.updateAppWidget(id, v);
    }

    static void updateAll(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, StudyWidget.class));
            if (ids == null || ids.length == 0) return;
            RemoteViews v = build(c);
            for (int id : ids) m.updateAppWidget(id, v);
        } catch (Exception ignored) {
        }
    }

    static String mins(int m) {
        if (m < 60) return m + " min";
        int h = m / 60, r = m % 60;
        return h + " h" + (r > 0 ? " " + r + " min" : "");
    }

    static RemoteViews build(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_today);
        String title = "Study Hub";
        String line = "Open the app to see today's plan";
        String sub = "";
        String next = "";
        String btn = "Open";
        String btnUrl = "studyhub://today";
        try {
            String json = StudyNativePlugin.prefs(c).getString("widget", null);
            if (json != null && !json.isEmpty()) {
                JSONObject o = new JSONObject(json);
                if (!o.optBoolean("plan", false)) {
                    line = "Turn on the study plan to see your day here";
                    btn = "Quick cards";
                    btnUrl = "studyhub://quick";
                } else {
                    String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
                    JSONArray days = o.optJSONArray("days");
                    JSONObject d = null, tomorrow = null;
                    for (int i = 0; days != null && i < days.length(); i++) {
                        JSONObject x = days.getJSONObject(i);
                        if (today.equals(x.optString("date"))) {
                            d = x;
                            if (i + 1 < days.length()) tomorrow = days.getJSONObject(i + 1);
                            break;
                        }
                    }
                    if (d == null) {
                        line = "Open Study Hub to refresh your plan";
                    } else {
                        title = "Day " + d.optInt("day") + " · Today";
                        if (d.optBoolean("done")) {
                            line = "All done for today ✓";
                            sub = "Nice work. A 5-minute card round keeps it fresh.";
                            if (tomorrow != null && !tomorrow.optBoolean("free"))
                                next = "Tomorrow: " + tomorrow.optString("line");
                            btn = "Quick cards";
                            btnUrl = "studyhub://quick";
                        } else if (d.optBoolean("free")) {
                            line = "No study planned today";
                            sub = "Rest day, or try a quick card round.";
                            btn = "Quick cards";
                            btnUrl = "studyhub://quick";
                        } else {
                            line = d.optString("line");
                            int over = d.optInt("over");
                            sub = "About " + mins(d.optInt("mins")) + " left" + (over > 0 ? " · " + over + " overdue" : "");
                            next = d.optString("next");
                            btn = "Start";
                            btnUrl = "studyhub://start";
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        v.setTextViewText(R.id.w_title, title);
        v.setTextViewText(R.id.w_line, line);
        v.setTextViewText(R.id.w_sub, sub);
        v.setViewVisibility(R.id.w_sub, sub.isEmpty() ? View.GONE : View.VISIBLE);
        v.setTextViewText(R.id.w_next, next);
        v.setViewVisibility(R.id.w_next, next.isEmpty() ? View.GONE : View.VISIBLE);
        v.setTextViewText(R.id.w_btn, btn);
        v.setOnClickPendingIntent(R.id.w_root, open(c, "studyhub://today", 21));
        v.setOnClickPendingIntent(R.id.w_btn, open(c, btnUrl, 22));
        return v;
    }

    static PendingIntent open(Context c, String url, int rc) {
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        i.setClass(c, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, rc, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
