package com.gathin.tvprobe;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvContract;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Throwaway probe: shows on screen which shared rows this TV hands to an ordinary app, how fast they refresh,
 * and how the apps' icons look in one colour. Delete tools/probe once the launcher reads the rows itself.
 */
public class ProbeActivity extends Activity {

    private static final int FILL = 0xFF17648A, TILE = 0xFF2E7496;
    private static final long WAIT_MS = 90_000L, CHECK_MS = 1_000L;
    private static final int ICON = 96;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2);
    private float density;
    private LinearLayout bar, body;
    private Rows rows;
    private SharedPreferences prefs;
    private String timing = "";
    private long returnedAt, noticedAt;
    private boolean showingIcons;

    private final ContentObserver observer = new ContentObserver(ui) {
        @Override
        public void onChange(boolean selfChange) {
            if (returnedAt > 0 && noticedAt == 0) noticedAt = SystemClock.elapsedRealtime();
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        density = getResources().getDisplayMetrics().density;
        prefs = getSharedPreferences("probe", MODE_PRIVATE);
        LinearLayout root = column();
        root.setBackgroundColor(FILL);
        root.setPadding(dp(36), dp(20), dp(36), 0);
        bar = new LinearLayout(this);
        root.addView(bar);
        body = column();
        body.setPadding(0, dp(4), 0, dp(24));
        ScrollView scroll = new ScrollView(this);
        scroll.setFocusable(true);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!allowed()) {
            showPermission();
            return;
        }
        getContentResolver().registerContentObserver(TvContract.PreviewPrograms.CONTENT_URI, true, observer);
        getContentResolver().registerContentObserver(TvContract.WatchNextPrograms.CONTENT_URI, true, observer);
        String pending = prefs.getString("pending", "");
        if (!pending.isEmpty()) startTiming(pending);
        else refresh();
    }

    @Override
    protected void onPause() {
        super.onPause();
        getContentResolver().unregisterContentObserver(observer);
        ui.removeCallbacksAndMessages(null);
        returnedAt = 0;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdownNow();
    }

    @Override
    public void onBackPressed() {
        if (showingIcons) showRows();
        else super.onBackPressed();
    }

    // ---- permission ------------------------------------------------------------------------------

    private boolean allowed() {
        return checkSelfPermission("android.permission.READ_TV_LISTINGS") == PackageManager.PERMISSION_GRANTED;
    }

    private void showPermission() {
        bar.removeAllViews();
        body.removeAllViews();
        button("Разрешить чтение рядов", () ->
                requestPermissions(new String[]{"android.permission.READ_TV_LISTINGS"}, 1));
        line("Нажмите кнопку и согласитесь. Если запрос не появился, сфотографируйте этот экран.", 18, true);
        String asked = prefs.getString("asked", "");
        if (!asked.isEmpty()) line("Прошлый ответ телевизора: " + asked, 16, false);
        bar.getChildAt(0).requestFocus();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        prefs.edit().putString("asked", results.length == 0 ? "запрос закрыт"
                : results[0] == PackageManager.PERMISSION_GRANTED ? "разрешено" : "отказано").apply();
    }

    // ---- rows ------------------------------------------------------------------------------------

    private void refresh() {
        io.execute(() -> {
            Rows r = Rows.read(this);
            save(r);
            ui.post(() -> {
                rows = r;
                if (!showingIcons) showRows();
            });
        });
    }

    private void showRows() {
        showingIcons = false;
        if (rows == null) return;
        int keep = bar.getFocusedChild() == null ? 0 : bar.indexOfChild(bar.getFocusedChild());
        bar.removeAllViews();
        body.removeAllViews();
        String smart = installedSmartTube();
        if (smart != null) button("1. Проверить SmartTube", () -> leaveFor(smart));
        if (!Rows.state(this, Rows.LAMPA).equals("нет")) button("2. Проверить Lampa", () -> leaveFor(Rows.LAMPA));
        button("3. Значки", this::showIcons);
        Rows.Row v = rows.find(true, "history"), f = rows.find(false, "history");
        if (v != null && !v.items.isEmpty()) button("Открыть видео", () -> open(v.items.get(0), v.pkg));
        if (f != null && !f.items.isEmpty()) button("Открыть фильм", () -> open(f.items.get(0), f.pkg));

        line(Build.MODEL + ", Android " + Build.VERSION.RELEASE + ", сборка " + Build.VERSION.INCREMENTAL, 14, false);
        StringBuilder apps = new StringBuilder("SmartTube: ").append(smart == null ? "не найден" : smart + " " + version(smart))
                .append(" · Lampa: ").append(Rows.state(this, Rows.LAMPA)).append(' ').append(version(Rows.LAMPA))
                .append(" · лаунчеры:");
        for (String l : Rows.LAUNCHERS) {
            String s = Rows.state(this, l);
            if (!s.equals("нет")) apps.append(' ').append(l).append(' ').append(s);
        }
        line(apps.toString(), 14, false);
        for (String done : new String[]{prefs.getString("timing.smart", ""), prefs.getString("timing.lampa", "")}) {
            if (!done.isEmpty()) line(done, 16, true);
        }
        if (!timing.isEmpty()) line(timing, 18, true);
        if (rows.error != null) line("Ошибка: " + rows.error, 18, true);
        if (rows.rows.isEmpty()) line("Рядов SmartTube и Lampa телевизор не отдал.", 20, true);
        for (Rows.Row r : rows.rows) if (!r.kind.startsWith("other")) row(r);
        StringBuilder rest = new StringBuilder();
        for (Rows.Row r : rows.rows) {
            if (r.kind.startsWith("other")) rest.append(r.title).append(" (").append(r.items.size()).append(")  ");
        }
        if (rest.length() > 0) line("Ещё ряды: " + rest, 14, false);
        if (!rows.otherChannels.isEmpty()) line("Ряды других приложений: " + rows.otherChannels, 14, false);
        line("Столбец system_channel_key: " + (rows.hasSystemKeyColumn ? "есть" : "нет"), 14, false);
        bar.getChildAt(Math.min(keep, bar.getChildCount() - 1)).requestFocus();
    }

    private void row(Rows.Row r) {
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(0, dp(3), 0, dp(3));
        ImageView pic = new ImageView(this);
        pic.setBackgroundColor(TILE);
        pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
        h.addView(pic, new LinearLayout.LayoutParams(dp(71), dp(40)));
        LinearLayout texts = column();
        texts.setPadding(dp(12), 0, 0, 0);
        h.addView(texts);
        body.addView(h);
        StringBuilder t = new StringBuilder();
        for (int k = 0; k < Math.min(3, r.items.size()); k++) {
            Rows.Item i = r.items.get(k);
            t.append(k == 0 ? "" : "   |   ").append(TextUtils.ellipsize(i.title, new TextView(this).getPaint(), dp(230),
                    TextUtils.TruncateAt.END));
            if (i.position > 0) t.append(" [").append(i.position / 60000).append(" из ").append(i.duration / 60000).append(" мин]");
        }
        String app = Rows.LAMPA.equals(r.pkg) ? "Lampa" : Rows.SMARTTUBE.contains(r.pkg) ? "SmartTube" : r.pkg;
        String head = app + " · " + r.title + ": " + r.items.size();
        TextView title = text(texts, head, 15, true);
        text(texts, r.items.isEmpty() ? "пусто" : t.toString(), 13, false).setSingleLine(true);
        if (r.items.isEmpty()) return;
        if (r.items.get(0).poster.isEmpty()) title.setText(head + "   ·   без картинки");
        else loadPicture(r.items.get(0).poster, pic, title, head);
    }

    private void loadPicture(String address, ImageView into, TextView title, String head) {
        io.execute(() -> {
            String said;
            Bitmap bmp = null;
            Uri u = Uri.parse(address);
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                try (InputStream in = c.getInputStream()) {
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    byte[] part = new byte[16384];
                    for (int n; (n = in.read(part)) > 0; ) buf.write(part, 0, n);
                    bmp = BitmapFactory.decodeByteArray(buf.toByteArray(), 0, buf.size());
                    said = bmp == null ? "картинка не распознана" : "картинка " + bmp.getWidth() + "×" + bmp.getHeight();
                } finally {
                    c.disconnect();
                }
            } catch (Exception e) {
                said = "картинка не загрузилась: " + e.getClass().getSimpleName();
            }
            Bitmap shown = bmp;
            String full = said + ", " + u.getScheme() + "://" + u.getHost();
            ui.post(() -> {
                if (shown != null) into.setImageBitmap(shown);
                title.setText(head + "   ·   " + full);
            });
        });
    }

    private void open(Rows.Item item, String pkg) {
        try {
            Intent i = Intent.parseUri(item.intent, Intent.URI_INTENT_SCHEME);
            if (i.getPackage() == null && i.getComponent() == null) i.setPackage(pkg);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            timing = "Не открылось: " + e.getClass().getSimpleName() + " " + e.getMessage();
            showRows();
        }
    }

    // ---- how fast a row follows the app ------------------------------------------------------------

    private void leaveFor(String pkg) {
        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) return;
        Rows.Row h = rows.find(!Rows.LAMPA.equals(pkg), "history");
        prefs.edit().putString("pending", pkg).putString("before", h == null ? "" : h.firstKey()).apply();
        startActivity(i);
    }

    private void startTiming(String pkg) {
        prefs.edit().remove("pending").remove(Rows.LAMPA.equals(pkg) ? "timing.lampa" : "timing.smart").apply();
        returnedAt = SystemClock.elapsedRealtime();
        noticedAt = 0;
        boolean lampa = Rows.LAMPA.equals(pkg);
        if (!lampa) {
            // The ordinary queue can be minutes long on a busy TV.
            sendBroadcast(new Intent("com.gathin.tvprobe.REFRESH").addFlags(Intent.FLAG_RECEIVER_FOREGROUND).setComponent(new ComponentName(pkg,
                    "com.liskovsoft.leanbackassistant.channels.UpdateChannelsReceiver")));
        }
        timing = (lampa ? "Lampa" : "SmartTube") + ": жду обновления истории, до 90 секунд. Не уходите с экрана.";
        refresh();
        ui.postDelayed(() -> check(pkg, prefs.getString("before", "")), CHECK_MS);
    }

    private void check(String pkg, String before) {
        long since = returnedAt;
        io.execute(() -> {
            Rows r = Rows.read(this);
            ui.post(() -> {
                if (since != returnedAt || since == 0) return;
                boolean lampa = Rows.LAMPA.equals(pkg);
                Rows.Row h = r.find(!lampa, "history");
                boolean changed = h != null && !h.firstKey().equals(before);
                long now = SystemClock.elapsedRealtime();
                if (!changed && now - since < WAIT_MS) {
                    ui.postDelayed(() -> check(pkg, before), CHECK_MS);
                    return;
                }
                String name = lampa ? "Lampa" : "SmartTube";
                timing = changed
                        ? String.format(Locale.ROOT, "%s: история обновилась через %.0f с", name, (now - since) / 1000f)
                        : name + ": за 90 секунд первая запись истории не изменилась";
                timing += noticedAt > 0
                        ? String.format(Locale.ROOT, ", телевизор сообщил об изменениях через %.0f с", (noticedAt - since) / 1000f)
                        : ", сообщений об изменениях не было";
                prefs.edit().putString(lampa ? "timing.lampa" : "timing.smart", timing).apply();
                timing = "";
                rows = r;
                save(r);
                if (!showingIcons) showRows();
            });
        });
    }

    // ---- icons -----------------------------------------------------------------------------------

    private void showIcons() {
        showingIcons = true;
        body.removeAllViews();
        line("Сфотографируйте этот экран, при необходимости прокрутив. «Назад» вернёт к рядам.", 14, false);
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(7);
        body.addView(grid);
        PackageManager pm = getPackageManager();
        List<ResolveInfo> apps = pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0);
        Collections.sort(apps, new ResolveInfo.DisplayNameComparator(pm));
        for (ResolveInfo a : apps) {
            LinearLayout cell = column();
            cell.setGravity(Gravity.CENTER);
            GradientDrawable tile = new GradientDrawable();
            tile.setColor(TILE);
            tile.setCornerRadius(dp(14));
            cell.setBackground(tile);
            cell.setFocusable(true);
            cell.setOnFocusChangeListener((v, on) -> tile.setStroke(dp(on ? 3 : 0), Color.WHITE));
            ImageView icon = new ImageView(this);
            icon.setImageBitmap(toned(a.loadIcon(pm)));
            cell.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));
            TextView name = text(cell, String.valueOf(a.loadLabel(pm)), 13, true);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setPadding(dp(6), dp(5), dp(6), 0);
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = dp(116);
            lp.height = dp(84);
            lp.setMargins(0, dp(8), dp(10), 0);
            grid.addView(cell, lp);
        }
        if (grid.getChildCount() > 0) grid.getChildAt(0).requestFocus();
    }

    private static Bitmap toned(Drawable icon) {
        Bitmap src = Bitmap.createBitmap(ICON, ICON, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(src);
        Drawable d = icon;
        int out = 0;
        if (icon instanceof AdaptiveIconDrawable && ((AdaptiveIconDrawable) icon).getForeground() != null) {
            d = ((AdaptiveIconDrawable) icon).getForeground();
            out = ICON / 4;   // the drawing area is 1.5 times the visible one
        }
        d.setBounds(-out, -out, ICON + out, ICON + out);
        d.draw(c);
        int[] px = new int[ICON * ICON];
        src.getPixels(px, 0, ICON, 0, 0, ICON, ICON);
        int[] alpha = IconTone.stencil(px, ICON);
        for (int i = 0; i < px.length; i++) px[i] = alpha[i] << 24 | 0xFFFFFF;
        Bitmap white = Bitmap.createBitmap(px, ICON, ICON, Bitmap.Config.ARGB_8888);
        // Same visual size for every app: enlarge the drawing itself, but not more than 1.6 times.
        int[] v = IconTone.visible(alpha, ICON);
        float side = Math.max(v[2], ICON / 1.6f), left = v[0] - (side - v[2]) / 2f, top = v[1] - (side - v[2]) / 2f;
        Bitmap fitted = Bitmap.createBitmap(ICON, ICON, Bitmap.Config.ARGB_8888);
        Canvas f = new Canvas(fitted);
        f.scale(ICON / side, ICON / side);
        f.drawBitmap(white, -left, -top, new Paint(Paint.FILTER_BITMAP_FLAG));
        return fitted;
    }

    // ---- small helpers ----------------------------------------------------------------------------

    private String installedSmartTube() {
        for (String p : Rows.SMARTTUBE) if (!Rows.state(this, p).equals("нет")) return p;
        return null;
    }

    private String version(String pkg) {
        try {
            return getPackageManager().getPackageInfo(pkg, 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    /** Full dump for `adb pull /sdcard/Android/data/com.gathin.tvprobe/files/rows.txt`. Never leaves the TV by itself. */
    private void save(Rows r) {
        File dir = getExternalFilesDir(null);
        if (dir == null) return;
        try (FileOutputStream out = new FileOutputStream(new File(dir, "rows.txt"))) {
            out.write((prefs.getString("timing.smart", "") + "\n" + prefs.getString("timing.lampa", "") + "\n" + r.log).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    private void button(String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(22));
        bg.setColor(0x4D000000);
        b.setBackground(bg);
        b.setTextColor(Color.WHITE);
        b.setPadding(dp(16), 0, dp(16), 0);
        b.setOnFocusChangeListener((v, on) -> {
            bg.setColor(on ? Color.WHITE : 0x4D000000);
            b.setTextColor(on ? FILL : Color.WHITE);
        });
        b.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        lp.rightMargin = dp(8);
        bar.addView(b, lp);
    }

    private void line(String s, int size, boolean strong) {
        text(body, s, size, strong).setPadding(0, dp(3), 0, dp(1));
    }

    private TextView text(LinearLayout into, String s, int size, boolean strong) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(strong ? Color.WHITE : 0xE0FFFFFF);
        into.addView(t);
        return t;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private int dp(float v) {
        return Math.round(v * density);
    }
}
