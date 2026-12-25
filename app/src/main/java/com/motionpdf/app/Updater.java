package com.motionpdf.app;

import android.app.*;
import android.content.*;
import android.content.pm.PackageInstaller;
import org.json.JSONObject;
import java.io.*;
import java.net.*;

class Updater {
    /** Returns the newer version code, 0 if up to date, -1 on error. */
    static int newer() {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL("https://api.github.com/repos/" + BuildConfig.REPO + "/releases/latest").openConnection();
            c.setConnectTimeout(15000); c.setReadTimeout(15000);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) { copy(in, out); }
            String tag = new JSONObject(out.toString("UTF-8")).getString("tag_name");
            int v = Integer.parseInt(tag.substring(tag.lastIndexOf('.') + 1));
            return v > BuildConfig.VERSION_CODE ? v : 0;
        } catch (Exception e) { return -1; }
    }
    static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] b = new byte[65536];
        for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
    }
    static void install(Context ctx) throws Exception {
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        int id = pi.createSession(new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL));
        try (PackageInstaller.Session s = pi.openSession(id)) {
            URL url = new URL("https://github.com/" + BuildConfig.REPO + "/releases/latest/download/app.apk");
            try (InputStream in = url.openStream(); OutputStream out = s.openWrite("app", 0, -1)) {
                copy(in, out); s.fsync(out);
            }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (android.os.Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            s.commit(PendingIntent.getBroadcast(ctx, id, new Intent(ctx, InstallReceiver.class), flags).getIntentSender());
        }
    }
    static void notify(Context ctx, int v) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("update", "App updates", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open = PendingIntent.getActivity(ctx, 0, new Intent(ctx, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        nm.notify(1, new Notification.Builder(ctx, "update").setSmallIcon(R.drawable.icon)
            .setContentTitle("Motion Pdf 1.0." + v + " is available").setContentText("Tap to update")
            .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true).build());
    }
}
