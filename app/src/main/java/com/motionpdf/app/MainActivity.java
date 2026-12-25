package com.motionpdf.app;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.*;
import android.webkit.WebView;
import android.widget.*;

public class MainActivity extends Activity {
    private PdfRenderer pdf;
    private int page;
    private ImageView image;
    private Button update;
    private String apkUrl;
    private long downloadId = -1;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        WebView splash = new WebView(this);
        splash.getSettings().setJavaScriptEnabled(true);
        splash.loadUrl("file:///android_asset/splash.html");
        setContentView(splash);
        new Handler(Looper.getMainLooper()).postDelayed(() -> { splash.destroy(); home(); }, 2500);

        JobScheduler jobs = getSystemService(JobScheduler.class);
        if (jobs.getPendingJob(1) == null)
            jobs.schedule(new JobInfo.Builder(1, new ComponentName(this, UpdateJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(6 * 60 * 60 * 1000L).build());
    }

    private Button button(LinearLayout box, String text, Runnable action) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(v -> action.run());
        box.addView(b);
        return b;
    }

    private void home() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(32, 32, 32, 32);
        update = button(box, "Update", this::download);
        update.setVisibility(android.view.View.GONE);
        button(box, "Open PDF", () -> startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf"), 1));
        image = new ImageView(this);
        box.addView(image, new LinearLayout.LayoutParams(-1, 0, 1));
        button(box, "Next page", () -> show(page + 1));
        button(box, "Previous page", () -> show(page - 1));
        TextView version = new TextView(this);
        version.setText("Version " + BuildConfig.VERSION_NAME);
        box.addView(version);
        setContentView(box);

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2);
        new Thread(() -> {
            String url = Updater.check();
            if (url != null) runOnUiThread(() -> {
                apkUrl = url;
                update.setVisibility(android.view.View.VISIBLE);
                Updater.notifyUser(this, url);
            });
        }).start();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request != 1 || result != RESULT_OK || data == null) return;
        try {
            PdfRenderer next = new PdfRenderer(getContentResolver().openFileDescriptor(data.getData(), "r"));
            if (pdf != null) pdf.close();
            pdf = next;
            show(0);
        } catch (Exception e) {
            Toast.makeText(this, "Cannot open this PDF", Toast.LENGTH_LONG).show();
        }
    }

    private void show(int n) {
        if (pdf == null || n < 0 || n >= pdf.getPageCount()) return;
        page = n;
        try (PdfRenderer.Page p = pdf.openPage(n)) {
            int w = 1440;
            Bitmap b = Bitmap.createBitmap(w, Math.max(1, w * p.getHeight() / p.getWidth()), Bitmap.Config.ARGB_8888);
            b.eraseColor(Color.WHITE);
            p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            image.setImageBitmap(b);
        }
    }

    private void download() {
        DownloadManager dm = getSystemService(DownloadManager.class);
        if (downloadId != -1) dm.remove(downloadId);
        downloadId = dm.enqueue(new DownloadManager.Request(Uri.parse(apkUrl))
                .setTitle("Motion Pdf update")
                .setMimeType("application/vnd.android.package-archive")
                .setDestinationInExternalFilesDir(this, null, "update.apk"));
        update.setEnabled(false);
        update.setText("Downloading...");
        poll(dm);
    }

    private void poll(DownloadManager dm) {
        int status = DownloadManager.STATUS_FAILED;
        try (Cursor c = dm.query(new DownloadManager.Query().setFilterById(downloadId))) {
            if (c.moveToFirst()) status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
        }
        if (status != DownloadManager.STATUS_SUCCESSFUL && status != DownloadManager.STATUS_FAILED) {
            update.postDelayed(() -> poll(dm), 1000);
            return;
        }
        update.setEnabled(true);
        if (status == DownloadManager.STATUS_FAILED) {
            update.setText("Download failed, retry");
            return;
        }
        update.setText("Install update");
        Runnable install = () -> startActivity(new Intent(Intent.ACTION_VIEW)
                .setDataAndType(dm.getUriForDownloadedFile(downloadId), "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        update.setOnClickListener(v -> install.run());
        install.run();
    }
}
