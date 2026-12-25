package com.motionpdf.app;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.text.*;
import android.view.*;
import android.webkit.WebView;
import android.widget.*;
import java.io.*;
import java.nio.file.*;
import java.util.Arrays;

public class MainActivity extends Activity {
    private static final int BRAND = 0xFF4F46E5, INK = 0xFF1E1B4B, BG = 0xFFF8F8FC;
    private PdfRenderer pdf;
    private File current;
    private int page, tab;
    private ImageView image;
    private TextView counter;
    private LinearLayout content;
    private Button update;
    private String apkUrl;
    private long downloadId = -1;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        WebView splash = new WebView(this);
        splash.getSettings().setJavaScriptEnabled(true);
        splash.loadUrl("file:///android_asset/splash.html");
        setContentView(splash);
        new Handler(Looper.getMainLooper()).postDelayed(() -> { splash.destroy(); start(); }, 2500);

        JobScheduler jobs = getSystemService(JobScheduler.class);
        if (jobs.getPendingJob(1) == null)
            jobs.schedule(new JobInfo.Builder(1, new ComponentName(this, UpdateJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(6 * 60 * 60 * 1000L).build());
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView text(ViewGroup box, String value, int size, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(16, 16, 16, 16);
        box.addView(t);
        return t;
    }

    private Button button(ViewGroup box, String value, Runnable action) {
        Button b = new Button(this);
        b.setText(value);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        GradientDrawable d = new GradientDrawable();
        d.setColor(BRAND);
        d.setCornerRadius(32);
        b.setBackground(d);
        b.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        if (((LinearLayout) box).getOrientation() == LinearLayout.HORIZONTAL) lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMargins(8, 8, 8, 8);
        box.addView(b, lp);
        return b;
    }

    private void start() {
        LinearLayout root = column();
        root.setBackgroundColor(BG);
        root.setPadding(24, 24, 24, 24);
        update = button(root, "Update", this::download);
        update.setVisibility(View.GONE);
        content = column();
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout nav = new LinearLayout(this);
        button(nav, "Home", () -> list(0));
        button(nav, "Library", () -> list(1));
        button(nav, "Saved", () -> list(2));
        root.addView(nav);
        setContentView(root);
        list(0);

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2);
        new Thread(() -> {
            String url = Updater.check();
            if (url != null) runOnUiThread(() -> {
                apkUrl = url;
                update.setVisibility(View.VISIBLE);
                Updater.notifyUser(this, url);
            });
        }).start();
    }

    private File library() {
        File dir = new File(getFilesDir(), "pdfs");
        dir.mkdirs();
        return dir;
    }

    /** tab 0 is Home (3 recent files), tab 1 is the searchable library. */
    private void list(int which) {
        tab = which;
        current = null;
        content.removeAllViews();
        if (tab == 2) { saved(); return; }
        text(content, tab == 0 ? "Motion Pdf" : "PDF library", 28, INK);
        button(content, "Import PDF", () -> startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf"), 1));
        EditText search = new EditText(this);
        search.setHint("Search");
        search.setSingleLine();
        search.setTextColor(INK);
        search.setHintTextColor(0xFF6B7280);
        if (tab == 1) content.addView(search);
        else text(content, "Recent", 18, INK);
        LinearLayout rows = column();
        ScrollView scroll = new ScrollView(this);
        scroll.addView(rows);
        content.addView(scroll);
        fill(rows, "");
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) { fill(rows, s.toString()); }
            public void afterTextChanged(Editable e) {}
        });
    }

    private void fill(LinearLayout rows, String query) {
        rows.removeAllViews();
        File[] files = library().listFiles();
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        int shown = 0;
        for (File f : files) {
            if (!f.getName().toLowerCase().contains(query.toLowerCase())) continue;
            if (tab == 0 && shown == 3) break;
            shown++;
            TextView row = text(rows, f.getName(), 17, INK);
            row.setPadding(24, 40, 24, 40);
            row.setOnClickListener(v -> open(f));
        }
        if (shown == 0) text(rows, "No PDFs found", 16, 0xFF6B7280);
    }

    private void open(File f) {
        try {
            PdfRenderer next = new PdfRenderer(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY));
            if (pdf != null) pdf.close();
            pdf = next;
        } catch (Exception e) {
            Toast.makeText(this, "Cannot open this PDF", Toast.LENGTH_LONG).show();
            return;
        }
        current = f;
        f.setLastModified(System.currentTimeMillis());
        content.removeAllViews();
        text(content, f.getName(), 18, INK);
        image = new ImageView(this);
        content.addView(image, new LinearLayout.LayoutParams(-1, 0, 1));
        counter = text(content, "", 14, INK);
        counter.setGravity(Gravity.CENTER);
        LinearLayout bar = new LinearLayout(this);
        button(bar, "Previous", () -> show(page - 1));
        button(bar, "Next", () -> show(page + 1));
        content.addView(bar);
        LinearLayout tools = new LinearLayout(this);
        button(tools, "Bookmark", this::bookmark);
        button(tools, "Note", this::note);
        Button mark = button(tools, "Highlight", () -> {});
        mark.setOnClickListener(v -> {
            marking = !marking;
            mark.setText(marking ? "Done" : "Highlight");
        });
        button(tools, "Undo", this::undo);
        content.addView(tools);
        marking = false;
        image.setOnTouchListener(this::highlight);
        show(Math.min(getPreferences(0).getInt(f.getName(), 0), pdf.getPageCount() - 1));
    }

    @Override public void onBackPressed() {
        if (current != null) list(tab);
        else super.onBackPressed();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request != 1 || result != RESULT_OK || data == null || content == null) return;
        Uri uri = data.getData();
        String name = "document.pdf";
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)).replace('/', '_');
        }
        File target = new File(library(), name);
        for (int i = 2; target.exists(); i++) target = new File(library(), i + " " + name);
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            Files.copy(in, target.toPath());
            open(target);
        } catch (Exception e) {
            target.delete();
            Toast.makeText(this, "Import failed", Toast.LENGTH_LONG).show();
        }
    }

    private void show(int n) {
        if (n < 0 || n >= pdf.getPageCount()) return;
        page = n;
        getPreferences(0).edit().putInt(current.getName(), n).apply();
        counter.setText("Page " + (n + 1) + " of " + pdf.getPageCount());
        try (PdfRenderer.Page p = pdf.openPage(n)) {
            int w = 1440;
            Bitmap b = Bitmap.createBitmap(w, Math.max(1, w * p.getHeight() / p.getWidth()), Bitmap.Config.ARGB_8888);
            b.eraseColor(Color.WHITE);
            p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            Canvas canvas = new Canvas(b);
            Paint yellow = new Paint();
            yellow.setColor(0x66FDE047);
            for (String h : marks().getString(key("h"), "").split(";")) {
                if (h.isEmpty()) continue;
                String[] f = h.split(",");
                canvas.drawRect(Float.parseFloat(f[0]) * w, Float.parseFloat(f[1]) * b.getHeight(),
                        Float.parseFloat(f[2]) * w, Float.parseFloat(f[3]) * b.getHeight(), yellow);
            }
            image.setImageBitmap(b);
        }
    }

    private SharedPreferences marks() { return getSharedPreferences("marks", 0); }

    private String key(String type) { return type + "|" + current.getName() + "|" + page; }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }

    private void bookmark() {
        boolean had = marks().contains(key("b"));
        if (had) marks().edit().remove(key("b")).apply();
        else marks().edit().putString(key("b"), "Bookmark").apply();
        toast(had ? "Bookmark removed" : "Page bookmarked");
    }

    private void note() {
        String k = key("n");
        EditText input = new EditText(this);
        input.setText(marks().getString(k, ""));
        new AlertDialog.Builder(this).setTitle("Note for page " + (page + 1)).setView(input)
                .setPositiveButton("Save", (d, i) -> {
                    String value = input.getText().toString().trim();
                    if (value.isEmpty()) marks().edit().remove(k).apply();
                    else marks().edit().putString(k, value).apply();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private boolean marking;
    private final float[] from = new float[2];

    /** Drag on the page while highlighting. Positions are stored as fractions of the page. */
    private boolean highlight(View v, MotionEvent e) {
        if (!marking || image.getDrawable() == null) return false;
        Matrix inverse = new Matrix();
        image.getImageMatrix().invert(inverse);
        float[] at = {e.getX(), e.getY()};
        inverse.mapPoints(at);
        at[0] = Math.max(0, Math.min(1, at[0] / image.getDrawable().getIntrinsicWidth()));
        at[1] = Math.max(0, Math.min(1, at[1] / image.getDrawable().getIntrinsicHeight()));
        if (e.getAction() == MotionEvent.ACTION_DOWN) {
            from[0] = at[0];
            from[1] = at[1];
        } else if (e.getAction() == MotionEvent.ACTION_UP) {
            String old = marks().getString(key("h"), "");
            marks().edit().putString(key("h"), old + Math.min(from[0], at[0]) + "," + Math.min(from[1], at[1]) + ","
                    + Math.max(from[0], at[0]) + "," + Math.max(from[1], at[1]) + ";").apply();
            show(page);
        }
        return true;
    }

    private void undo() {
        String old = marks().getString(key("h"), "");
        if (old.isEmpty()) return;
        int cut = old.lastIndexOf(';', old.length() - 2);
        marks().edit().putString(key("h"), old.substring(0, cut + 1)).apply();
        show(page);
    }

    private void saved() {
        text(content, "Bookmarks and notes", 24, INK);
        LinearLayout rows = column();
        ScrollView scroll = new ScrollView(this);
        scroll.addView(rows);
        content.addView(scroll);
        for (java.util.Map.Entry<String, ?> entry : new java.util.TreeMap<>(marks().getAll()).entrySet()) {
            String k = entry.getKey();
            if (k.startsWith("h|")) continue;
            String name = k.substring(2, k.lastIndexOf('|'));
            int n = Integer.parseInt(k.substring(k.lastIndexOf('|') + 1));
            File f = new File(library(), name);
            if (!f.exists()) continue;
            text(rows, name + ", page " + (n + 1) + "\n" + entry.getValue(), 16, INK).setOnClickListener(v -> {
                getPreferences(0).edit().putInt(name, n).apply();
                open(f);
            });
        }
        if (rows.getChildCount() == 0) text(rows, "Nothing saved yet", 16, 0xFF6B7280);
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
