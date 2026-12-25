package com.motionpdf.app;

import android.app.Activity;
import android.app.job.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.webkit.*;
import org.json.*;
import java.io.*;

public class MainActivity extends Activity {
    private WebView web;
    private SharedPreferences names;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        names = getSharedPreferences("books", 0);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.addJavascriptInterface(this, "Android");
        web.setWebChromeClient(new WebChromeClient());
        web.setFitsSystemWindows(true);
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        JobScheduler js = getSystemService(JobScheduler.class);
        if (js.getPendingJob(1) == null)
            js.schedule(new JobInfo.Builder(1, new ComponentName(this, UpdateJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(6 * 60 * 60 * 1000L).setPersisted(true).build());
    }
    @Override protected void onResume() { super.onResume(); check(false); }
    @Override public void onBackPressed() {
        web.evaluateJavascript("back()", r -> { if (!"true".equals(r)) finish(); });
    }
    private void js(String code) { runOnUiThread(() -> web.evaluateJavascript(code, null)); }

    @JavascriptInterface public String version() { return BuildConfig.VERSION_NAME; }
    @JavascriptInterface public void check(boolean manual) {
        new Thread(() -> {
            int v = Updater.newer();
            if (v > 0) js("showUpdate('1.0." + v + "')");
            else if (manual) js("alert('" + (v == 0 ? "You have the latest version" : "Could not check for updates") + "')");
        }).start();
    }
    @JavascriptInterface public void update() {
        new Thread(() -> {
            try { Updater.install(this); }
            catch (Exception e) { js("alert('Download failed. Check your internet and try again.')"); }
            js("updateDone()");
        }).start();
    }
    @JavascriptInterface public void pick() {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf"), 2);
    }
    private File file(String id) { return new File(getFilesDir(), new File(id).getName()); }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req != 2 || res != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        new Thread(() -> {
            String id = System.currentTimeMillis() + ".pdf", name = "Document";
            try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
                if (c != null && c.moveToFirst()) name = c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)).replaceAll("(?i)\\.pdf$", "");
            }
            try (InputStream in = getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(file(id))) {
                Updater.copy(in, out);
                out.flush();
                if (pages(id) == 0) throw new IOException();
                names.edit().putString(id, name).apply();
                js("render()");
            } catch (Exception e) { file(id).delete(); js("alert('This PDF could not be opened')"); }
        }).start();
    }
    private synchronized int pages(String id) {
        try (PdfRenderer r = new PdfRenderer(ParcelFileDescriptor.open(file(id), ParcelFileDescriptor.MODE_READ_ONLY))) {
            return r.getPageCount();
        } catch (Exception e) { return 0; }
    }
    @JavascriptInterface public String list() {
        JSONArray a = new JSONArray();
        try {
            for (String id : names.getAll().keySet())
                a.put(new JSONObject().put("id", id).put("name", names.getString(id, ""))
                    .put("pages", pages(id)).put("mb", Math.round(file(id).length() / 104857.6) / 10.0));
        } catch (JSONException ignored) { }
        return a.toString();
    }
    @JavascriptInterface public synchronized String page(String id, int n) {
        try (PdfRenderer r = new PdfRenderer(ParcelFileDescriptor.open(file(id), ParcelFileDescriptor.MODE_READ_ONLY));
             PdfRenderer.Page p = r.openPage(n)) {
            int w = 1400, h = Math.min(4000, w * p.getHeight() / p.getWidth());
            Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bm.eraseColor(Color.WHITE);
            p.render(bm, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bm.compress(Bitmap.CompressFormat.PNG, 100, out);
            bm.recycle();
            return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } catch (Exception e) { return ""; }
    }
    @JavascriptInterface public void remove(String id) { file(id).delete(); names.edit().remove(id).apply(); }
}
