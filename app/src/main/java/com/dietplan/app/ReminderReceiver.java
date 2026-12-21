package com.dietplan.app;

import android.Manifest;
import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;

/** Meal and water reminders. Settings come from the page (Android.setReminders) and are kept on the phone only. */
public class ReminderReceiver extends BroadcastReceiver {
    private static final String CH = "reminders";
    private static final int[] WATER_HOURS = {10, 12, 14, 16, 18, 20, 22};

    @Override
    public void onReceive(Context ctx, Intent i) {
        String a = i.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            schedule(ctx);
            return;
        }
        notify(ctx, i.getIntExtra("id", 1), i.getStringExtra("title"), i.getStringExtra("body"));
    }

    static void save(Context ctx, String json) {
        ctx.getSharedPreferences("rem", Context.MODE_PRIVATE).edit().putString("json", json).apply();
        schedule(ctx);
    }

    /** Cancels every reminder, then sets the ones that are switched on, each repeating daily. */
    static void schedule(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        for (int k = 0; k < 3; k++) am.cancel(pi(ctx, 100 + k, null, null));
        for (int k = 0; k < WATER_HOURS.length; k++) am.cancel(pi(ctx, 200 + k, null, null));
        SharedPreferences p = ctx.getSharedPreferences("rem", Context.MODE_PRIVATE);
        try {
            JSONObject o = new JSONObject(p.getString("json", "{}"));
            if (o.optBoolean("meals")) {
                JSONArray t = o.optJSONArray("times");
                for (int k = 0; t != null && k < Math.min(3, t.length()); k++) {
                    String[] hm = t.getString(k).split(":");
                    set(am, at(Integer.parseInt(hm[0]), Integer.parseInt(hm[1])),
                            pi(ctx, 100 + k, "🍽️ وقت الوجبة", "متنساش تسجّل اللي أكلته في Diet Plan"));
                }
            }
            if (o.optBoolean("water")) {
                for (int k = 0; k < WATER_HOURS.length; k++)
                    set(am, at(WATER_HOURS[k], 0), pi(ctx, 200 + k, "💧 اشرب ماية", "كوباية ماية دلوقتي هتفرق معاك"));
            }
        } catch (Exception ignored) {
        }
    }

    private static void set(AlarmManager am, long when, PendingIntent pi) {
        am.setInexactRepeating(AlarmManager.RTC_WAKEUP, when, AlarmManager.INTERVAL_DAY, pi);
    }

    /** The next time the clock shows h:m. */
    private static long at(int h, int m) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, h);
        c.set(Calendar.MINUTE, m);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= System.currentTimeMillis()) c.add(Calendar.DAY_OF_YEAR, 1);
        return c.getTimeInMillis();
    }

    private static PendingIntent pi(Context ctx, int id, String title, String body) {
        Intent i = new Intent(ctx, ReminderReceiver.class).putExtra("id", id);
        if (title != null) i.putExtra("title", title).putExtra("body", body);
        return PendingIntent.getBroadcast(ctx, id, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static void notify(Context ctx, int id, String title, String body) {
        if (title == null) return;
        if (Build.VERSION.SDK_INT >= 33
                && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CH, "التنبيهات", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open = PendingIntent.getActivity(ctx, 0,
                new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        nm.notify(id, new android.app.Notification.Builder(ctx, CH)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(title)
                .setContentText(body)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build());
    }
}
