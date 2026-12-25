package com.motionpdf.app;

import android.app.*;
import android.content.*;
import org.json.*;
import java.net.*;
import java.util.Scanner;

class Updater {
    /** Returns the APK link if GitHub has a newer release, else null. Call off the UI thread. */
    static String check() {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL("https://api.github.com/repos/" + BuildConfig.REPO + "/releases/latest").openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            try (Scanner s = new Scanner(c.getInputStream(), "UTF-8").useDelimiter("\\A")) {
                JSONObject o = new JSONObject(s.next());
                if (Integer.parseInt(o.getString("tag_name").substring(1)) <= BuildConfig.VERSION_CODE) return null;
                return o.getJSONArray("assets").getJSONObject(0).getString("browser_download_url");
            }
        } catch (Exception e) {
            return null;
        }
    }

    static void notifyUser(Context x, String url) {
        SharedPreferences p = x.getSharedPreferences("update", 0);
        NotificationManager m = x.getSystemService(NotificationManager.class);
        if (url.equals(p.getString("told", "")) || !m.areNotificationsEnabled()) return;
        m.createNotificationChannel(new NotificationChannel("u", "Updates", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open = PendingIntent.getActivity(x, 0, new Intent(x, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        m.notify(1, new Notification.Builder(x, "u").setSmallIcon(R.drawable.fg)
                .setContentTitle("Motion Pdf update available").setContentText("Tap to update")
                .setContentIntent(open).setAutoCancel(true).build());
        p.edit().putString("told", url).apply();
    }
}
