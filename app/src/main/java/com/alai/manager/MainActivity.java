package com.alai.manager;

import static com.alai.manager.Util.collect;
import static com.alai.manager.Util.copyRec;
import static com.alai.manager.Util.delRec;
import static com.alai.manager.Util.dirOf;
import static com.alai.manager.Util.base;
import static com.alai.manager.Util.fmt;
import static com.alai.manager.Util.iconColor;
import static com.alai.manager.Util.iconRes;
import static com.alai.manager.Util.join;
import static com.alai.manager.Util.mark;
import static com.alai.manager.Util.norm;
import static com.alai.manager.Util.sum;
import static com.alai.manager.Util.uniqName;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.MimeTypeMap;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.CapabilityClient;
import com.google.android.gms.wearable.ChannelClient;
import com.google.android.gms.wearable.MessageClient;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** RealW&T: два окна — «Телефон» и «Часы». */
public class MainActivity extends Activity {

    static final int BG = 0xFF2D2D2D, BAR = 0xFF1F1F1F, LINE = 0xFF3C3C3C, FG = 0xFFE8E8E8,
            DIM = 0xFFA0A0A0, GOLD = 0xFFF2E6A0, ACC = 0xFFF6B500, SEL = 0xFF5C4A12, ACTIVE = 0xFF3A3A3A;
    static final int M = ViewGroup.LayoutParams.MATCH_PARENT, W = ViewGroup.LayoutParams.WRAP_CONTENT;

    // ---------- модель ----------





    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(3);
    private SharedPreferences prefs;

    private final Panel phone = new Panel(false), watch = new Panel(true);
    private Panel cur = phone;
    private Clip clip;
    private final ConcurrentHashMap<String, Job> jobs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Ack> acks = new ConcurrentHashMap<>();
    private final AtomicInteger quiet = new AtomicInteger();   // идут передачи — не показывать тосты
    private final AtomicInteger xfer = new AtomicInteger();    // активные отправки на часы
    private volatile boolean cancel;
    private volatile String progCtx = "";

    private FrameLayout content;
    private LinearLayout main, tabPhone, tabWatch, tabsRow, panelsRow, progRow, topBar;
    private ImageView logoView, placesBtn, moreBtn;
    private ScrollView secret;
    private TextView statusView, permView, diagView, progLabel;
    private ProgressBar progBar;

    private String nodeId, nodeName, baseStatus = "⌚ Поиск часов…";
    private boolean secretOn, askedPerm, watchRole;
    private JSONObject lastStatus;
    private int taps;
    private final Runnable resetTaps = () -> taps = 0;

    // буфер итогов ответов часов (один тост вместо многих)
    private int resOk, resFail;
    private String resLast = "", resErr = "";
    private final Runnable flushRes = this::flushResults;

    // ================= жизненный цикл =================

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // один APK на двух устройствах: на часах открываем экран часов
        watchRole = getPackageManager().hasSystemFeature(PackageManager.FEATURE_WATCH);
        if (watchRole) {
            startActivity(new Intent(this, WatchActivity.class));
            finish();
            return;
        }
        prefs = getSharedPreferences("alai", MODE_PRIVATE);
        getWindow().setStatusBarColor(BAR);
        getWindow().setNavigationBarColor(BAR);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        root.addView(buildTopBar(), new LinearLayout.LayoutParams(M, W));
        content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(M, 0, 1f));
        buildMain();
        buildSecret();
        content.addView(main, new FrameLayout.LayoutParams(M, M));
        content.addView(secret, new FrameLayout.LayoutParams(M, M));
        secret.setVisibility(View.GONE);
        setContentView(root);
        setWindow(phone);
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (watchRole) return;
        applyLayout();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (watchRole) return;
        Wearable.getMessageClient(this).addListener(msgListener);
        Wearable.getChannelClient(this).registerChannelCallback(chCb);
        Wearable.getCapabilityClient(this).addListener(capListener, Proto.CAP);
        findNode();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (watchRole) return;
        if (!Environment.isExternalStorageManager()) {
            if (!askedPerm) {
                askedPerm = true;
                new AlertDialog.Builder(this)
                        .setTitle("Нужен доступ к файлам")
                        .setMessage("Чтобы окно «Телефон» показывало файлы, выдай RealW&T доступ «Все файлы».")
                        .setPositiveButton("Выдать", (d, w) -> openAllFilesSettings())
                        .setNegativeButton("Позже", null).show();
            }
        } else if (phone.path == null) {
            phone.path = phoneRoot();
            listLocal(phone, phone.path);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (watchRole) return;
        Wearable.getMessageClient(this).removeListener(msgListener);
        Wearable.getChannelClient(this).unregisterChannelCallback(chCb);
        Wearable.getCapabilityClient(this).removeListener(capListener);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (secretOn) { toggleSecret(); return; }
        if (!cur.sel.isEmpty()) { cur.sel.clear(); rebuild(); return; }
        if (!cur.apps && cur.path != null && !"/".equals(cur.path)
                && !cur.path.equals("/storage/emulated/0")) {
            goUp();
            return;
        }
        super.onBackPressed();
    }

    private void openAllFilesSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
        }
    }

    // ================= интерфейс =================

    private void buildMain() {
        main = new LinearLayout(this);
        main.setOrientation(LinearLayout.VERTICAL);
        main.setBackgroundColor(BG);


        statusView = text(baseStatus, 12, GOLD);
        statusView.setSingleLine();
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        statusView.setBackgroundColor(BAR);
        statusView.setPadding(dp(12), 0, dp(12), dp(6));
        main.addView(statusView, new LinearLayout.LayoutParams(M, W));

        tabsRow = new LinearLayout(this);
        tabsRow.setBackgroundColor(BAR);
        tabPhone = tab(R.drawable.ic_phone, "Телефон", () -> setWindow(phone));
        tabWatch = tab(R.drawable.ic_watch, "Часы", () -> setWindow(watch));
        tabsRow.addView(tabPhone, new LinearLayout.LayoutParams(0, W, 1f));
        tabsRow.addView(tabWatch, new LinearLayout.LayoutParams(0, W, 1f));
        main.addView(tabsRow, new LinearLayout.LayoutParams(M, W));

        // два окна; в портрете видно одно, в альбомной — оба рядом
        panelsRow = new LinearLayout(this);
        panelsRow.setBackgroundColor(LINE);
        buildPanel(phone);
        buildPanel(watch);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, M, 1f);
        lp1.setMargins(0, 0, dp(1), 0);
        panelsRow.addView(phone.box, lp1);
        panelsRow.addView(watch.box, new LinearLayout.LayoutParams(0, M, 1f));
        main.addView(panelsRow, new LinearLayout.LayoutParams(M, 0, 1f));

        // прогресс передачи
        progRow = new LinearLayout(this);
        progRow.setOrientation(LinearLayout.VERTICAL);
        progRow.setBackgroundColor(BAR);
        progRow.setPadding(dp(12), dp(4), dp(8), dp(4));
        LinearLayout pl = new LinearLayout(this);
        pl.setGravity(Gravity.CENTER_VERTICAL);
        progLabel = text("", 12, FG);
        progLabel.setSingleLine();
        progLabel.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        pl.addView(progLabel, new LinearLayout.LayoutParams(0, W, 1f));
        Button cb = btn("✕ Отмена", this::cancelAll);
        cb.setMinHeight(0);
        cb.setMinimumHeight(0);
        pl.addView(cb);
        progRow.addView(pl);
        progBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progBar.setMax(100);
        progBar.setProgressTintList(ColorStateList.valueOf(ACC));
        progBar.setIndeterminateTintList(ColorStateList.valueOf(ACC));
        progRow.addView(progBar, new LinearLayout.LayoutParams(M, W));
        progRow.setVisibility(View.GONE);
        main.addView(progRow, new LinearLayout.LayoutParams(M, W));

        LinearLayout tb = new LinearLayout(this);
        tb.setBackgroundColor(BAR);
        tb.addView(tbBtn(R.drawable.ic_select, "Выдел.", this::toggleSelectAll), new LinearLayout.LayoutParams(0, W, 1f));
        tb.addView(tbBtn(R.drawable.ic_copy, "Копир.", () -> clipSel(false)), new LinearLayout.LayoutParams(0, W, 1f));
        tb.addView(tbBtn(R.drawable.ic_cut, "Перен.", () -> clipSel(true)), new LinearLayout.LayoutParams(0, W, 1f));
        tb.addView(tbBtn(R.drawable.ic_paste, "Встав.", this::pasteHere), new LinearLayout.LayoutParams(0, W, 1f));
        tb.addView(tbBtn(R.drawable.ic_delete, "Удал.", () -> deleteItems(selected())), new LinearLayout.LayoutParams(0, W, 1f));
        tb.addView(tbBtn(R.drawable.ic_swap, "Окно", () -> setWindow(cur == phone ? watch : phone)), new LinearLayout.LayoutParams(0, W, 1f));
        main.addView(tb, new LinearLayout.LayoutParams(M, W));
    }

    private void buildPanel(Panel p) {
        p.box = new LinearLayout(this);
        p.box.setOrientation(LinearLayout.VERTICAL);
        p.box.setBackgroundColor(BG);

        p.pathRow = new LinearLayout(this);
        p.pathRow.setGravity(Gravity.CENTER_VERTICAL);
        p.pathRow.setPadding(dp(12), dp(8), dp(12), dp(8));
        p.pathView = text("…", 13, FG);
        p.pathView.setSingleLine();
        p.pathView.setEllipsize(TextUtils.TruncateAt.START);
        p.countView = text("0/0", 13, DIM);
        p.pathRow.addView(p.pathView, new LinearLayout.LayoutParams(0, W, 1f));
        p.pathRow.addView(p.countView);
        p.pathRow.setOnClickListener(v -> { if (cur != p) setWindow(p); });
        p.box.addView(p.pathRow, new LinearLayout.LayoutParams(M, W));

        p.ad = new RowAdapter(p);
        p.lv = new ListView(this);
        p.lv.setDivider(new ColorDrawable(LINE));
        p.lv.setDividerHeight(1);
        p.lv.setAdapter(p.ad);
        p.lv.setOnItemClickListener((a, v, pos, id) -> {
            if (cur != p) setWindow(p);
            onRowClick(p.view.get(pos));
        });
        p.lv.setOnItemLongClickListener((a, v, pos, id) -> {
            if (cur != p) setWindow(p);
            Item it = p.view.get(pos);
            if (!it.up) toggleSel(it);
            return true;
        });
        p.box.addView(p.lv, new LinearLayout.LayoutParams(M, 0, 1f));
    }

    private boolean isLand() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    private void applyLayout() {
        boolean land = isLand();
        phone.box.setVisibility(land || cur == phone ? View.VISIBLE : View.GONE);
        watch.box.setVisibility(land || cur == watch ? View.VISIBLE : View.GONE);
        phone.pathRow.setBackgroundColor(cur == phone ? ACTIVE : BG);
        watch.pathRow.setBackgroundColor(cur == watch ? ACTIVE : BG);
        tabsRow.setVisibility(land ? View.GONE : View.VISIBLE);
        int s = dp(land ? 32 : 40);
        logoView.setLayoutParams(new LinearLayout.LayoutParams(s, s));
    }

    private LinearLayout tab(int icon, String label, Runnable r) {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER);
        l.setPadding(0, dp(8), 0, dp(8));
        l.addView(icon(icon, FG), new LinearLayout.LayoutParams(dp(20), dp(20)));
        TextView t = text(label, 15, FG);
        t.setPadding(dp(8), 0, 0, 0);
        l.addView(t);
        l.setOnClickListener(v -> r.run());
        return l;
    }

    private LinearLayout tbBtn(int icon, String label, Runnable r) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        l.setPadding(0, dp(8), 0, dp(6));
        l.addView(icon(icon, FG), new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView t = text(label, 10, DIM);
        t.setGravity(Gravity.CENTER);
        l.addView(t);
        ripple(l);
        l.setOnClickListener(v -> r.run());
        return l;
    }

    private ImageView iconBtn(int res, Runnable r) {
        ImageView iv = icon(res, FG);
        iv.setPadding(dp(10), dp(10), dp(10), dp(10));
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(46), dp(46)));
        ripple(iv);
        iv.setOnClickListener(v -> r.run());
        return iv;
    }

    private ImageView icon(int res, int color) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setColorFilter(color);
        return iv;
    }

    private void ripple(View v) {
        TypedValue tv = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true))
            v.setBackgroundResource(tv.resourceId);
    }

    private class RowAdapter extends BaseAdapter {
        private final Panel p;
        RowAdapter(Panel p) { this.p = p; }

        @Override public int getCount() { return p.view.size(); }
        @Override public Object getItem(int i) { return p.view.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View v, ViewGroup parent) {
            if (v == null) {
                LinearLayout l = new LinearLayout(MainActivity.this);
                l.setGravity(Gravity.CENTER_VERTICAL);
                l.setPadding(dp(12), dp(9), dp(12), dp(9));
                ImageView ic = new ImageView(MainActivity.this);
                l.addView(ic, new LinearLayout.LayoutParams(dp(34), dp(34)));
                LinearLayout col = new LinearLayout(MainActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setPadding(dp(12), 0, 0, 0);
                TextView t = text("", 16, FG);
                t.setSingleLine();
                t.setEllipsize(TextUtils.TruncateAt.END);
                TextView s = text("", 12, DIM);
                s.setSingleLine();
                col.addView(t);
                col.addView(s);
                l.addView(col, new LinearLayout.LayoutParams(0, W, 1f));
                l.setTag(new View[]{ic, t, s});
                v = l;
            }
            View[] h = (View[]) v.getTag();
            Item it = p.view.get(i);
            boolean sel = p.sel.contains(it.key());
            v.setBackgroundColor(sel ? SEL : BG);
            ImageView ic = (ImageView) h[0];
            ic.setImageResource(iconRes(it));
            ic.setColorFilter(iconColor(it));
            TextView t = (TextView) h[1], s = (TextView) h[2];
            t.setText(it.name);
            t.setTextColor(sel ? GOLD : FG);
            if (it.up) s.setText("на уровень выше");
            else if (it.pkg != null) s.setText(it.pkg);
            else {
                String date = DateFormat.format("dd.MM.yyyy HH:mm", it.time).toString();
                s.setText((it.dir ? "<dir>" : fmt(it.size)) + "   " + date);
            }
            return v;
        }
    }



    /** Верхняя панель: значок, название, логотип разработчика (5 нажатий — скрытый раздел), быстрые места, меню. */
    private View buildTopBar() {
        topBar = new LinearLayout(this);
        topBar.setBackgroundColor(BAR);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(12), dp(6), dp(4), dp(6));
        ImageView app = new ImageView(this);
        app.setImageResource(R.drawable.ic_launcher_foreground);
        topBar.addView(app, new LinearLayout.LayoutParams(dp(46), dp(46)));
        TextView title = text("RealW&T", 20, FG);
        title.setPadding(dp(10), 0, 0, 0);
        topBar.addView(title, new LinearLayout.LayoutParams(0, W, 1f));
        logoView = new ImageView(this);
        logoView.setImageResource(R.drawable.logo);
        logoView.setOnClickListener(v -> {
            taps++;
            ui.removeCallbacks(resetTaps);
            ui.postDelayed(resetTaps, 2500);
            if (taps >= 5) {
                taps = 0;
                toggleSecret();
            } else if (taps >= 3) {
                toast("Ещё " + (5 - taps) + "…");
            }
        });
        topBar.addView(logoView, new LinearLayout.LayoutParams(dp(40), dp(40)));
        placesBtn = iconBtn(R.drawable.ic_places, this::placesDialog);
        moreBtn = iconBtn(R.drawable.ic_more, this::moreMenu);
        topBar.addView(placesBtn);
        topBar.addView(moreBtn);
        return topBar;
    }

    private void buildSecret() {
        secret = new ScrollView(this);
        secret.setBackgroundColor(BG);
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        secret.addView(c);

        c.addView(h("⚙ Настройки"));
        c.addView(sw("hidden", "Показывать скрытые файлы", false));
        c.addView(sw("confirm", "Спрашивать перед удалением", true));

        c.addView(h("🔐 Разрешения"));
        permView = p("");
        c.addView(permView);
        c.addView(btn("Выдать «Все файлы» на телефоне", this::openAllFilesSettings));
        c.addView(btn("⟳ Проверить разрешения на часах", () -> send(Proto.STATUS, "")));
        c.addView(p("При первом запуске на часах приложение само запросит доступ к файлам, уведомления и установку приложений. "
                + "«Открыть» и «Установить» на часах приходят уведомлением — нажми его на часах."));

        c.addView(h("📋 Что ещё нужно"));
        c.addView(p("• Часы на Android 11+, сопряжены с телефоном\n"
                + "• Один и тот же APK RealW&T установлен и на телефоне, и на часах\n"
                + "• Системные сервисы связи телефона и часов на обоих устройствах\n"
                + "• Bluetooth включён, часы подключены"));

        c.addView(h("ℹ О программе"));
        c.addView(p("RealW&T v1.2 — двухоконный файловый менеджер: окно «Телефон» и окно «Часы». "
                + "Копирование, перенос, переименование, удаление и установка между ними. "
                + "Связь по Bluetooth/Wi-Fi через системный канал связи часов, без интернета и аккаунтов.\n"
                + "Разработчик: ACK7."));

        c.addView(h("📖 Инструкция"));
        c.addView(p("1. Это один и тот же APK: поставь его на телефон и на часы. На часах открой RealW&T один раз и выдай «Доступ к файлам».\n"
                + "2. Окна «Телефон» и «Часы»: в портрете переключаются вкладками и кнопкой «Окно», "
                + "в альбомной ориентации лежат рядом (активное окно подсвечено — нажми на него).\n"
                + "3. Папка — нажми, чтобы войти. Долгое нажатие — выделить (потом нажатия добавляют к выделению). "
                + "«Выдел.» выделяет всё/снимает.\n"
                + "4. В одном окне выдели файлы и нажми «Копир.» или «Перен.», перейди в другое окно, открой нужную папку "
                + "и нажми «Встав.». Если имя занято — спросит: перезаписать, оба или пропустить.\n"
                + "5. Нажатие на файл — меню: открыть, установить APK на часы, копировать, переименовать, свойства, удалить. "
                + "Для папки выдели её долгим нажатием и открой ⋮: переименовать, свойства.\n"
                + "6. Во время передачи внизу полоса прогресса и кнопка «Отмена».\n"
                + "7. ⭐ — быстрые места (для часов ещё «Мои приложения»: открыть, удалить, забрать APK на телефон). "
                + "⋮ — новая папка, поиск по имени в текущей папке, сортировка, скрытые файлы, обновить.\n"
                + "8. Список часов обновляется после действий и по кнопке ⋮ → «Обновить».\n"
                + "9. Если «Открыть/Установить» на часах не сработало — нажми уведомление RealW&T на часах."));

        c.addView(h("🧰 Диагностика"));
        diagView = p("Нет данных от часов");
        c.addView(diagView);
        c.addView(p("Чтобы закрыть этот раздел — нажми 5 раз на логотип вверху."));
        updatePerm();
    }

    private void updatePerm() {
        String w = lastStatus == null ? " нет данных"
                : "\nДоступ к файлам: " + mark(lastStatus.optBoolean("storage"))
                + "\nУстановка приложений: " + mark(lastStatus.optBoolean("install"));
        permView.setText("Телефон — все файлы: " + mark(Environment.isExternalStorageManager()) + "\nЧасы:" + w);
    }

    private void toggleSecret() {
        secretOn = !secretOn;
        main.setVisibility(secretOn ? View.GONE : View.VISIBLE);
        secret.setVisibility(secretOn ? View.VISIBLE : View.GONE);
        placesBtn.setVisibility(secretOn ? View.GONE : View.VISIBLE);
        moreBtn.setVisibility(secretOn ? View.GONE : View.VISIBLE);
        if (secretOn) { updatePerm(); send(Proto.STATUS, ""); }
        else { refresh(phone); refresh(watch); }
    }

    // ================= окна и списки =================

    private void setWindow(Panel p) {
        cur = p;
        boolean w = p == watch;
        tabPhone.setBackgroundColor(w ? BAR : ACTIVE);
        tabWatch.setBackgroundColor(w ? ACTIVE : BAR);
        tabPhone.setAlpha(w ? 0.6f : 1f);
        tabWatch.setAlpha(w ? 1f : 0.6f);
        applyLayout();
        rebuild();
        if (w && watch.items.isEmpty() && nodeId != null) refresh(watch);
    }

    private void rebuild() {
        rebuildOne(phone);
        rebuildOne(watch);
        updateStatus();
    }

    private void rebuildOne(Panel p) {
        p.view.clear();
        boolean hid = prefs.getBoolean("hidden", false);
        if (!p.apps && p.path != null && !"/".equals(p.path)) {
            Item u = new Item();
            u.up = true;
            u.dir = true;
            u.name = "..";
            p.view.add(u);
        }
        String f = p.filter.toLowerCase(Locale.ROOT);
        List<Item> tmp = new ArrayList<>();
        for (Item it : p.items) {
            if (!hid && !p.apps && it.name.startsWith(".")) continue;
            if (!f.isEmpty() && !it.name.toLowerCase(Locale.ROOT).contains(f)) continue;
            tmp.add(it);
        }
        Collections.sort(tmp, cmp());
        p.view.addAll(tmp);
        p.ad.notifyDataSetChanged();
        String ps = p.apps ? "Приложения на часах" : (p.path == null ? "…" : p.path);
        if (!p.filter.isEmpty()) ps = "🔍 " + p.filter + " · " + ps;
        p.pathView.setText(ps);
        p.countView.setText(p.sel.size() + "/" + tmp.size());
    }

    private Comparator<Item> cmp() {
        final int m = prefs.getInt("sort", 0);
        return (a, b) -> {
            if (a.dir != b.dir) return a.dir ? -1 : 1;
            if (m == 1) return Long.compare(b.time, a.time);
            if (m == 2) return Long.compare(b.size, a.size);
            return a.name.compareToIgnoreCase(b.name);
        };
    }

    private void onRowClick(Item it) {
        if (it.up) { goUp(); return; }
        if (!cur.sel.isEmpty()) { toggleSel(it); return; }
        if (it.dir) { navigate(cur, join(cur.path, it.name)); return; }
        itemMenu(it);
    }

    private void toggleSel(Item it) {
        String k = it.key();
        if (!cur.sel.remove(k)) cur.sel.add(k);
        rebuild();
    }

    private void toggleSelectAll() {
        if (!cur.sel.isEmpty()) cur.sel.clear();
        else for (Item it : cur.view) if (!it.up) cur.sel.add(it.key());
        rebuild();
    }

    private List<Item> selected() {
        List<Item> r = new ArrayList<>();
        for (Item it : cur.items) if (cur.sel.contains(it.key())) r.add(it);
        return r;
    }

    private void goUp() {
        if (cur.path == null) return;
        String par = new File(cur.path).getParent();
        navigate(cur, par == null ? "/" : par);
    }

    private void navigate(Panel p, String path) {
        p.sel.clear();
        p.filter = "";
        if (p.watch) { p.apps = false; send(Proto.LIST, path); }
        else listLocal(p, path);
    }

    private void refresh(Panel p) {
        if (p.watch) {
            if (nodeId == null) return;
            if (p.apps) send(Proto.APPS, "");
            else send(Proto.LIST, p.path == null ? watchStart() : p.path);
        } else {
            if (!Environment.isExternalStorageManager()) return;
            listLocal(p, p.path == null ? phoneRoot() : p.path);
        }
    }

    private void listLocal(Panel p, String path) {
        io.execute(() -> {
            File[] fs = new File(path).listFiles();
            List<Item> l = new ArrayList<>();
            if (fs != null) {
                for (File f : fs) {
                    Item it = new Item();
                    it.name = f.getName();
                    it.dir = f.isDirectory();
                    it.size = it.dir ? 0 : f.length();
                    it.time = f.lastModified();
                    l.add(it);
                }
            }
            final boolean ok = fs != null;
            ui.post(() -> {
                if (!ok) { toast("Нет доступа к папке: " + path); return; }
                if (!path.equals(p.path)) p.sel.clear();
                p.path = path;
                p.items = l;
                rebuild();
            });
        });
    }

    private String watchStart() {
        if (lastStatus != null && lastStatus.optString("root").length() > 0) return lastStatus.optString("root");
        return "/storage/emulated/0";
    }

    private String phoneRoot() { return Environment.getExternalStorageDirectory().getAbsolutePath(); }

    // ================= меню и диалоги =================

    private void placesDialog() {
        List<String> L = new ArrayList<>();
        List<Runnable> A = new ArrayList<>();
        if (cur.watch) {
            String r = watchStart();
            add(L, A, "Память часов", () -> navigate(watch, r));
            add(L, A, "Download", () -> navigate(watch, r + "/Download"));
            add(L, A, "DCIM", () -> navigate(watch, r + "/DCIM"));
            add(L, A, "Мои приложения", () -> {
                watch.apps = true;
                watch.sel.clear();
                watch.filter = "";
                watch.items = new ArrayList<>();
                rebuild();
                send(Proto.APPS, "");
            });
        } else {
            String r = phoneRoot();
            add(L, A, "Память устройства", () -> navigate(phone, r));
            add(L, A, "Загрузки", () -> navigate(phone, r + "/Download"));
            add(L, A, "Фото", () -> navigate(phone, r + "/DCIM"));
            add(L, A, "Документы", () -> navigate(phone, r + "/Documents"));
            add(L, A, "Корневая папка", () -> navigate(phone, "/"));
        }
        new AlertDialog.Builder(this).setTitle("Быстрые места")
                .setItems(L.toArray(new String[0]), (d, w) -> A.get(w).run()).show();
    }

    private void moreMenu() {
        final String[] sorts = {"по имени", "по дате", "по размеру"};
        final int sm = prefs.getInt("sort", 0);
        final boolean hid = prefs.getBoolean("hidden", false);
        final List<Item> sel = selected();
        List<String> L = new ArrayList<>();
        List<Runnable> A = new ArrayList<>();
        if (!cur.apps) add(L, A, "Новая папка", this::mkdirDialog);
        if (sel.size() == 1 && cur.apps == false) {
            add(L, A, "Переименовать", () -> renameDialog(sel.get(0)));
            add(L, A, "Свойства", () -> props(sel.get(0)));
        }
        add(L, A, "Поиск по имени", this::searchDialog);
        if (!cur.filter.isEmpty()) add(L, A, "Сбросить поиск", () -> { cur.filter = ""; rebuild(); });
        add(L, A, "Сортировка: " + sorts[sm], () -> { prefs.edit().putInt("sort", (sm + 1) % 3).apply(); rebuild(); });
        add(L, A, "Скрытые файлы: " + (hid ? "показаны" : "скрыты"), () -> { prefs.edit().putBoolean("hidden", !hid).apply(); rebuild(); });
        add(L, A, "Обновить", () -> refresh(cur));
        new AlertDialog.Builder(this).setItems(L.toArray(new String[0]), (d, w) -> A.get(w).run()).show();
    }

    private void itemMenu(Item it) {
        List<String> L = new ArrayList<>();
        List<Runnable> A = new ArrayList<>();
        final List<Item> one = Collections.singletonList(it);
        final boolean apk = it.name.toLowerCase(Locale.ROOT).endsWith(".apk");
        if (cur.watch) {
            if (it.pkg != null) {
                add(L, A, "Открыть на часах", () -> send(Proto.LAUNCH, it.pkg));
                add(L, A, "Забрать APK на телефон", () -> getApk(it));
                add(L, A, "Удалить приложение", () -> confirm("Удалить «" + it.name + "» с часов?", () -> send(Proto.UNINSTALL, it.pkg)));
            } else {
                final String full = join(cur.path, it.name);
                add(L, A, "Открыть на часах", () -> send(Proto.OPEN, full));
                if (apk) add(L, A, "Установить на часах", () -> send(Proto.INSTALL, full));
                add(L, A, "Копировать", () -> clipItems(one, false));
                add(L, A, "Переместить", () -> clipItems(one, true));
                add(L, A, "Переименовать", () -> renameDialog(it));
                add(L, A, "Свойства", () -> props(it));
                add(L, A, "Удалить", () -> deleteItems(one));
            }
        } else {
            final File f = new File(join(cur.path, it.name));
            add(L, A, "Открыть", () -> openLocal(f));
            if (apk) add(L, A, "Установить на часы", () -> installOnWatch(f));
            add(L, A, "Копировать", () -> clipItems(one, false));
            add(L, A, "Переместить", () -> clipItems(one, true));
            add(L, A, "Переименовать", () -> renameDialog(it));
            add(L, A, "Свойства", () -> props(it));
            add(L, A, "Удалить", () -> deleteItems(one));
        }
        new AlertDialog.Builder(this).setTitle(it.name)
                .setItems(L.toArray(new String[0]), (d, w) -> A.get(w).run()).show();
    }

    private void add(List<String> l, List<Runnable> a, String label, Runnable act) {
        l.add(label);
        a.add(act);
    }

    private void confirm(String msg, Runnable yes) {
        if (!prefs.getBoolean("confirm", true)) { yes.run(); return; }
        new AlertDialog.Builder(this).setMessage(msg)
                .setPositiveButton("Да", (d, w) -> yes.run())
                .setNegativeButton("Отмена", null).show();
    }

    private void mkdirDialog() {
        final Panel p = cur;
        if (p.apps || p.path == null) return;
        EditText et = new EditText(this);
        et.setSingleLine();
        new AlertDialog.Builder(this).setTitle("Новая папка").setView(et)
                .setPositiveButton("Создать", (d, w) -> {
                    String n = et.getText().toString().trim();
                    if (n.isEmpty() || n.contains("/")) return;
                    String full = join(p.path, n);
                    if (p.watch) send(Proto.MKDIR, full);
                    else io.execute(() -> {
                        boolean ok = new File(full).mkdirs();
                        toast(ok ? "Папка создана" : "Не удалось создать папку");
                        ui.post(() -> refresh(p));
                    });
                })
                .setNegativeButton("Отмена", null).show();
    }

    private void renameDialog(Item it) {
        final Panel p = cur;
        if (p.apps || p.path == null) return;
        EditText et = new EditText(this);
        et.setSingleLine();
        et.setText(it.name);
        et.setSelection(it.name.length());
        new AlertDialog.Builder(this).setTitle("Переименовать").setView(et)
                .setPositiveButton("OK", (d, w) -> {
                    String n = et.getText().toString().trim();
                    if (n.isEmpty() || n.contains("/") || n.equals(it.name)) return;
                    String full = join(p.path, it.name);
                    if (p.watch) send(Proto.RENAME, full + "\n" + n);
                    else io.execute(() -> {
                        File dst = new File(join(p.path, n));
                        if (dst.exists()) { toast("Уже существует: " + n); return; }
                        boolean ok = new File(full).renameTo(dst);
                        toast(ok ? "Переименовано: " + n : "Не удалось переименовать");
                        ui.post(() -> { p.sel.clear(); refresh(p); });
                    });
                })
                .setNegativeButton("Отмена", null).show();
    }

    private void searchDialog() {
        EditText et = new EditText(this);
        et.setSingleLine();
        et.setText(cur.filter);
        new AlertDialog.Builder(this).setTitle("Поиск по имени в этой папке").setView(et)
                .setPositiveButton("Найти", (d, w) -> { cur.filter = et.getText().toString().trim(); rebuild(); })
                .setNegativeButton("Отмена", null).show();
    }

    private void props(Item it) {
        if (cur.watch) send(Proto.INFO, join(cur.path, it.name));
        else {
            final File f = new File(join(cur.path, it.name));
            io.execute(() -> {
                long[] a = new long[3];
                sum(f, a, 0);
                ui.post(() -> showProps(f.getName(), f.getAbsolutePath(), f.isDirectory(), a[0], a[1], a[2], f.lastModified()));
            });
        }
    }

    private void showProps(String name, String path, boolean dir, long n, long d, long size, long time) {
        String s = "Имя: " + name + "\nПуть: " + path + "\nТип: " + (dir ? "папка" : "файл")
                + "\nРазмер: " + fmt(size) + " (" + size + " байт)";
        if (dir) s += "\nВнутри: файлов " + n + ", папок " + d;
        s += "\nИзменён: " + DateFormat.format("dd.MM.yyyy HH:mm", time);
        new AlertDialog.Builder(this).setTitle("Свойства").setMessage(s).setPositiveButton("OK", null).show();
    }

    private void openLocal(File f) {
        try {
            Uri u = FileProvider.getUriForFile(this, getPackageName() + ".fp", f);
            String nm = f.getName();
            int dot = nm.lastIndexOf('.');
            String ext = dot >= 0 ? nm.substring(dot + 1) : null;
            String mime = ext == null ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.toLowerCase(Locale.ROOT));
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(u, mime == null ? "*/*" : mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (Exception e) {
            toast("Не удалось открыть: " + e.getMessage());
        }
    }

    // ================= буфер: копировать / перенести / вставить =================

    private void clipSel(boolean move) { clipItems(selected(), move); }

    private void clipItems(List<Item> l, boolean move) {
        if (cur.apps) return;
        if (l.isEmpty()) { toast("Выдели файлы (долгое нажатие)"); return; }
        Clip c = new Clip();
        c.fromWatch = cur.watch;
        c.move = move;
        for (Item it : l) c.paths.add(join(cur.path, it.name));
        clip = c;
        cur.sel.clear();
        rebuild();
    }




    private boolean sameDir(Clip c, Panel dst, String src, String dir) {
        return c.fromWatch == dst.watch && norm(dirOf(src)).equals(norm(dir));
    }


    private void pasteHere() {
        if (clip == null) { toast("Буфер пуст"); return; }
        final Panel dst = cur;
        if (dst.apps || dst.path == null) { toast("Сначала открой папку"); return; }
        final Clip c = clip;
        final String dir = dst.path;
        final Set<String> existing = new HashSet<>();
        for (Item it : dst.items) existing.add(it.name);
        List<String> conf = new ArrayList<>();
        for (String s : c.paths) {
            if (sameDir(c, dst, s, dir)) continue;
            if (existing.contains(base(s))) conf.add(base(s));
        }
        if (conf.isEmpty()) { doPaste(c, dst, dir, 0, existing); return; }
        String msg = conf.size() == 1 ? "«" + conf.get(0) + "» уже есть в этой папке."
                : "Уже есть в этой папке: " + conf.size() + " (например, «" + conf.get(0) + "»).";
        new AlertDialog.Builder(this).setTitle("Совпадение имён").setMessage(msg)
                .setPositiveButton("Перезаписать", (d, w) -> doPaste(c, dst, dir, 0, existing))
                .setNeutralButton("Оба", (d, w) -> doPaste(c, dst, dir, 2, existing))
                .setNegativeButton("Пропустить", (d, w) -> doPaste(c, dst, dir, 1, existing))
                .show();
    }

    /** policy: 0 — перезаписать, 1 — пропустить совпавшие, 2 — сохранить оба (новое имя). */
    private void doPaste(Clip c, Panel dst, String dir, int policy, Set<String> existing) {
        Set<String> taken = new HashSet<>(existing);
        List<String[]> plan = new ArrayList<>(); // {путь источника, имя в назначении}
        for (String s : c.paths) {
            String b = base(s);
            if (sameDir(c, dst, s, dir)) {
                if (c.move) continue;
                String n = uniqName(b, taken);
                taken.add(n);
                plan.add(new String[]{s, n});
                continue;
            }
            if (existing.contains(b)) {
                if (policy == 1) continue;
                if (policy == 2) {
                    String n = uniqName(b, taken);
                    taken.add(n);
                    plan.add(new String[]{s, n});
                    continue;
                }
            }
            plan.add(new String[]{s, b});
            taken.add(b);
        }
        if (plan.isEmpty()) { toast("Нечего вставлять"); return; }
        if (!c.fromWatch && !dst.watch) localPaste(c, dir, plan);
        else if (!c.fromWatch) pushPaste(c, dir, plan);
        else if (!dst.watch) pullPaste(c, dir, plan);
        else for (String[] e : plan)
            send(Proto.CP, e[0] + "\n" + dir + "\n" + (c.move ? "1" : "0") + "\n" + e[1]);
        if (c.move) clip = null;
        updateStatus();
    }

    private void deleteItems(List<Item> l) {
        if (l.isEmpty()) { toast("Выдели файлы (долгое нажатие)"); return; }
        final Panel p = cur;
        if (p.apps) return;
        confirm("Удалить: " + l.size() + " объект(ов)?", () -> {
            if (p.watch) {
                for (Item it : l) send(Proto.DELETE, join(p.path, it.name));
                p.sel.clear();
                rebuild();
            } else {
                io.execute(() -> {
                    for (Item it : l) delRec(new File(join(p.path, it.name)));
                    ui.post(() -> { p.sel.clear(); refresh(p); });
                });
            }
        });
    }

    // ----- телефон -> телефон -----
    private void localPaste(Clip c, String dir, List<String[]> plan) {
        io.execute(() -> {
            int ok = 0;
            for (String[] e : plan) {
                try {
                    File src = new File(e[0]);
                    File d = new File(dir, e[1]);
                    String sc = src.getCanonicalPath(), dc = d.getCanonicalPath();
                    if (dc.equals(sc)) continue;
                    if (dc.startsWith(sc + "/")) { toast("Нельзя поместить папку в саму себя"); continue; }
                    if (sc.startsWith(dc + "/")) { toast("Нельзя заменить папку, в которой лежит источник"); continue; }
                    if (d.exists()) delRec(d);
                    if (c.move) {
                        if (!src.renameTo(d)) { copyRec(src, d); delRec(src); }
                    } else copyRec(src, d);
                    ok++;
                } catch (Exception ex) {
                    toast("Ошибка: " + ex.getMessage());
                }
            }
            final int n = ok;
            ui.post(() -> { toast((c.move ? "Перемещено: " : "Скопировано: ") + n); refresh(phone); });
        });
    }

    // ----- телефон -> часы -----
    private void pushPaste(Clip c, String destDir, List<String[]> plan) {
        if (nodeId == null) { toast("Часы не найдены"); return; }
        if (xfer.get() == 0 && jobs.isEmpty()) cancel = false;
        xfer.incrementAndGet();
        quiet.incrementAndGet();
        startProg("⬆ Подготовка…", true);
        io.execute(() -> {
            int ok = 0, fail = 0;
            try {
                // сначала считаем все файлы
                List<List<File>> allF = new ArrayList<>();
                List<List<String>> allR = new ArrayList<>();
                int total = 0;
                for (String[] e : plan) {
                    List<File> fl = new ArrayList<>();
                    List<String> rl = new ArrayList<>();
                    collect(new File(e[0]), e[1], fl, rl);
                    allF.add(fl);
                    allR.add(rl);
                    total += fl.size();
                }
                int done = 0;
                for (int k = 0; k < plan.size() && !cancel; k++) {
                    boolean all = true;
                    List<File> fl = allF.get(k);
                    for (int i = 0; i < fl.size(); i++) {
                        if (cancel) { all = false; break; }
                        done++;
                        progCtx = done + "/" + total + " ";
                        if (!pushFile(fl.get(i), join(destDir, allR.get(k).get(i)))) { all = false; break; }
                    }
                    if (all) { ok++; if (c.move) delRec(new File(plan.get(k)[0])); } else fail++;
                }
            } finally {
                progCtx = "";
                quiet.decrementAndGet();
                xfer.decrementAndGet();
            }
            final int o = ok, fl = fail;
            final boolean was = cancel;
            ui.post(() -> {
                toast("На часы: " + o + (fl > 0 ? ", ошибок: " + fl : "") + (was ? " (отменено)" : ""));
                maybeEndProg();
                refresh(watch);
                if (c.move) refresh(phone);
            });
        });
    }

    /** Отправка одного файла и ожидание подтверждения от часов. */
    private boolean pushFile(File f, String dest) {
        Ack a = new Ack();
        acks.put(dest, a);
        ChannelClient cc = Wearable.getChannelClient(this);
        ChannelClient.Channel ch = null;
        try {
            ch = Tasks.await(cc.openChannel(nodeId, Proto.DOWN + Uri.encode(dest)));
            OutputStream os = Tasks.await(cc.getOutputStream(ch));
            boolean fin = false;
            try (InputStream is = new FileInputStream(f)) {
                copy(is, os, "⬆ " + f.getName(), f.length());
                fin = true;
            } finally {
                if (fin) os.close();
                else try { cc.close(ch); } catch (Exception ignored) { }  // обрыв: часы не сохранят обрезок
            }
            return a.l.await(60, TimeUnit.SECONDS) && a.ok;
        } catch (Exception e) {
            if (!cancel) toast("Ошибка отправки: " + e.getMessage());
            return false;
        } finally {
            acks.remove(dest);
        }
    }

    private void installOnWatch(File apk) {
        if (nodeId == null) { toast("Часы не найдены"); return; }
        final String dir = watch.path != null && !watch.apps ? watch.path : watchStart();
        final String dest = join(dir, apk.getName());
        if (xfer.get() == 0 && jobs.isEmpty()) cancel = false;
        xfer.incrementAndGet();
        quiet.incrementAndGet();
        startProg("⬆ " + apk.getName(), false);
        io.execute(() -> {
            boolean ok;
            try {
                ok = pushFile(apk, dest);
            } finally {
                quiet.decrementAndGet();
                xfer.decrementAndGet();
            }
            ui.post(this::maybeEndProg);
            if (ok) send(Proto.INSTALL, dest);
            ui.post(() -> refresh(watch));
        });
    }

    // ----- часы -> телефон -----
    private void pullPaste(Clip c, String destDir, List<String[]> plan) {
        if (nodeId == null) { toast("Часы не найдены"); return; }
        if (xfer.get() == 0 && jobs.isEmpty()) cancel = false;
        startProg("⬇ Копирование с часов…", true);
        for (String[] e : plan) {
            Job j = new Job();
            j.id = UUID.randomUUID().toString().substring(0, 8);
            j.destDir = destDir;
            j.srcPath = e[0];
            j.topName = e[1];
            j.move = c.move;
            jobs.put(j.id, j);
            send(Proto.PULL, e[0] + "\n" + j.id);
        }
    }

    private void getApk(Item it) {
        if (nodeId == null) { toast("Часы не найдены"); return; }
        if (xfer.get() == 0 && jobs.isEmpty()) cancel = false;
        Job j = new Job();
        j.id = UUID.randomUUID().toString().substring(0, 8);
        j.destDir = phone.path != null ? phone.path : phoneRoot() + "/Download";
        j.srcPath = it.pkg;
        j.topName = null;
        j.move = false;
        jobs.put(j.id, j);
        startProg("⬇ APK: " + it.name, true);
        send(Proto.GETAPK, it.pkg + "\n" + j.id);
    }

    private final ChannelClient.ChannelCallback chCb = new ChannelClient.ChannelCallback() {
        @Override
        public void onChannelOpened(ChannelClient.Channel ch) {
            if (!ch.getPath().startsWith(Proto.UP)) return;
            io.execute(() -> receive(ch));
        }
    };

    private void receive(ChannelClient.Channel ch) {
        String rest = ch.getPath().substring(Proto.UP.length());
        int i = rest.indexOf('/');
        if (i < 0) return;
        Job j = jobs.get(rest.substring(0, i));
        String rel = Uri.decode(rest.substring(i + 1));
        ChannelClient cc = Wearable.getChannelClient(this);
        if (j == null) { cc.close(ch); return; }
        File tmp = null;
        try {
            if (j.topName != null) {
                int s = rel.indexOf('/');
                rel = j.topName + (s < 0 ? "" : rel.substring(s));
            }
            File base = new File(j.destDir);
            File out = new File(base, rel);
            if (!out.getCanonicalPath().startsWith(base.getCanonicalPath() + "/"))
                throw new IOException("недопустимый путь");
            File parent = out.getParentFile();
            if (parent != null) parent.mkdirs();
            tmp = new File(out.getPath() + ".part");
            if (cancel) throw new IOException("Отменено");
            InputStream is = Tasks.await(cc.getInputStream(ch));
            try (OutputStream os = new FileOutputStream(tmp)) {
                copy(is, os, "⬇ " + out.getName(), -1);
            } finally {
                is.close();
            }
            if (out.exists()) delRec(out);
            if (!tmp.renameTo(out)) throw new IOException("не удалось переименовать");
            cc.close(ch);
        } catch (Exception e) {
            j.failed = true;
            if (tmp != null) tmp.delete();
            try { cc.close(ch); } catch (Exception ignored) { }
            if (!cancel) toast("Ошибка приёма: " + e.getMessage());
        }
        j.received.incrementAndGet();
        checkJob(j);
    }

    private void onPullDone(JSONObject o) {
        Job j = jobs.get(o.optString("job"));
        if (j == null) return;
        if (o.optBoolean("fail")) j.failed = true;
        j.expected = o.optInt("n");
        checkJob(j);
    }

    private void checkJob(Job j) {
        synchronized (j) {
            if (j.done || j.expected < 0 || j.received.get() < j.expected) return;
            j.done = true;
        }
        jobs.remove(j.id);
        String nm = new File(j.srcPath).getName();
        if (!j.failed) {
            if (j.move) send(Proto.DELETE, j.srcPath);
            toast("С часов: " + nm);
        } else {
            toast(cancel ? "Отменено: " + nm : "Ошибка копирования с часов: " + nm);
        }
        ui.post(() -> { maybeEndProg(); refresh(phone); });
    }

    // ================= прогресс и отмена =================

    private void startProg(String label, boolean indet) {
        ui.post(() -> {
            progRow.setVisibility(View.VISIBLE);
            progLabel.setText(label);
            progBar.setIndeterminate(indet);
            progBar.setProgress(0);
        });
    }

    private void setProg(String label, int pct) {
        ui.post(() -> {
            progLabel.setText(label);
            if (pct >= 0) { progBar.setIndeterminate(false); progBar.setProgress(pct); }
            else progBar.setIndeterminate(true);
        });
    }

    private void maybeEndProg() {
        if (jobs.isEmpty() && xfer.get() == 0) {
            progRow.setVisibility(View.GONE);
            cancel = false;
        }
    }

    private void cancelAll() {
        cancel = true;
        progLabel.setText("Отмена…");
        for (Job j : jobs.values()) {
            j.failed = true;
            send(Proto.CANCEL, j.id);
        }
        ui.postDelayed(() -> { jobs.clear(); maybeEndProg(); }, 3000);
    }

    // ================= связь с часами =================

    private final CapabilityClient.OnCapabilityChangedListener capListener = info -> findNode();

    private void findNode() {
        Wearable.getNodeClient(this).getLocalNode().addOnCompleteListener(t ->
                findNode(t.isSuccessful() ? t.getResult().getId() : ""));
    }

    private void findNode(String localId) {
        Wearable.getCapabilityClient(this).getCapability(Proto.CAP, CapabilityClient.FILTER_REACHABLE)
                .addOnSuccessListener(info -> {
                    Node best = null;
                    for (Node n : info.getNodes()) {
                        if (n.getId().equals(localId)) continue;
                        if (n.isNearby()) { best = n; break; }
                        if (best == null) best = n;
                    }
                    if (best != null) {
                        boolean changed = nodeId == null || !nodeId.equals(best.getId());
                        nodeId = best.getId();
                        nodeName = best.getDisplayName();
                        setBase("⌚ " + nodeName + " — подключено");
                        if (changed) { refresh(watch); send(Proto.STATUS, ""); }
                    } else {
                        nodeId = null;
                        Wearable.getNodeClient(this).getConnectedNodes().addOnSuccessListener(all ->
                                setBase(all.isEmpty()
                                        ? "⌚ Часы не подключены (проверь сопряжение часов с телефоном)"
                                        : "⌚ Часы подключены, но RealW&T на них не найден — установи RealW&T на часы"));
                    }
                })
                .addOnFailureListener(e -> setBase("⌚ Ошибка служб связи: " + e.getMessage()));
    }

    private void send(String path, String arg) {
        if (nodeId == null) { toast("Часы не найдены"); findNode(); return; }
        Wearable.getMessageClient(this)
                .sendMessage(nodeId, path, (arg == null ? "" : arg).getBytes(StandardCharsets.UTF_8))
                .addOnFailureListener(e -> toast("Не отправлено: " + e.getMessage()));
    }

    private final MessageClient.OnMessageReceivedListener msgListener = e -> {
        final String path = e.getPath();
        final String s = new String(e.getData(), StandardCharsets.UTF_8);
        ui.post(() -> {
            try {
                switch (path) {
                    case Proto.LIST_R: onList(new JSONObject(s)); break;
                    case Proto.APPS_R: onApps(new JSONObject(s)); break;
                    case Proto.STATUS_R: onStatus(new JSONObject(s)); break;
                    case Proto.INFO_R: onInfo(new JSONObject(s)); break;
                    case Proto.PULL_DONE: onPullDone(new JSONObject(s)); break;
                    case Proto.RES: onRes(new JSONObject(s)); break;
                    default: break;
                }
            } catch (Exception ex) {
                toast("Ошибка ответа часов: " + ex.getMessage());
            }
        });
    };

    private void onRes(JSONObject o) {
        boolean ok = o.optBoolean("ok");
        String msg = o.optString("msg");
        String ref = o.optString("ref", "");
        if (!ref.isEmpty()) {
            Ack a = acks.get(ref);
            if (a != null) { a.ok = ok; a.l.countDown(); }
            if (!ok && !cancel) toast(msg);
            return;
        }
        if (quiet.get() > 0 || !jobs.isEmpty()) {
            if (ok) refresh(watch);
            return;
        }
        // копим ответы и показываем один итог
        if (ok) resOk++; else { resFail++; resErr = msg; }
        resLast = msg;
        ui.removeCallbacks(flushRes);
        ui.postDelayed(flushRes, 700);
    }

    private void flushResults() {
        int total = resOk + resFail;
        if (total == 1) toast(resLast);
        else if (total > 1) toast("Готово: " + resOk + (resFail > 0 ? ", ошибок: " + resFail + " (" + resErr + ")" : ""));
        boolean any = resOk > 0;
        resOk = 0;
        resFail = 0;
        if (any) {
            if (watch.apps) ui.postDelayed(() -> refresh(watch), 2500);
            else refresh(watch);
        }
    }

    private void onList(JSONObject o) throws Exception {
        if (watch.apps) return;
        if (!o.optBoolean("ok")) {
            if (cur == watch) toast(o.optString("err", "Ошибка"));
            return;
        }
        String path = o.getString("path");
        if (!path.equals(watch.path)) watch.sel.clear();
        watch.path = path;
        List<Item> l = new ArrayList<>();
        JSONArray a = o.getJSONArray("items");
        for (int i = 0; i < a.length(); i++) {
            JSONObject it = a.getJSONObject(i);
            Item x = new Item();
            x.name = it.getString("n");
            x.dir = it.getBoolean("d");
            x.size = it.optLong("s");
            x.time = it.optLong("t");
            l.add(x);
        }
        watch.items = l;
        rebuild();
    }

    private void onApps(JSONObject o) throws Exception {
        if (!watch.apps) return;
        List<Item> l = new ArrayList<>();
        JSONArray a = o.getJSONArray("items");
        for (int i = 0; i < a.length(); i++) {
            JSONObject it = a.getJSONObject(i);
            Item x = new Item();
            x.name = it.getString("l");
            x.pkg = it.getString("p");
            l.add(x);
        }
        watch.items = l;
        rebuild();
    }

    private void onInfo(JSONObject o) {
        if (!o.optBoolean("ok")) { toast("Не найдено на часах"); return; }
        String path = o.optString("path");
        showProps(new File(path).getName(), path, o.optBoolean("dir"),
                o.optLong("n"), o.optLong("d"), o.optLong("s"), o.optLong("t"));
    }

    private void onStatus(JSONObject o) {
        lastStatus = o;
        updatePerm();
        diagView.setText("Часы: " + nodeName + "\nМодель: " + o.optString("model")
                + ", Android API " + o.optInt("sdk")
                + "\nСвободно: " + fmt(o.optLong("free")) + " из " + fmt(o.optLong("total"))
                + "\nКорень памяти: " + o.optString("root"));
    }

    // ================= файловые утилиты =================





    private void copy(InputStream is, OutputStream os, String label, long total) throws IOException {
        byte[] b = new byte[32768];
        long n = 0, last = 0;
        int r;
        while ((r = is.read(b)) != -1) {
            if (cancel) throw new IOException("Отменено");
            os.write(b, 0, r);
            n += r;
            if (n - last > 128 * 1024) {
                last = n;
                setProg(progCtx + label + (total > 0 ? " " + (n * 100 / total) + "%" : " " + fmt(n)),
                        total > 0 ? (int) (n * 100 / total) : -1);
            }
        }
    }

    // ================= помощники =================

    private String statusText() {
        String s = baseStatus;
        if (clip != null)
            s += "   📋 " + clip.paths.size() + (clip.move ? " (перенос" : " (копия") + " из " + (clip.fromWatch ? "часов)" : "телефона)");
        return s;
    }

    private void updateStatus() { statusView.setText(statusText()); }
    private void setBase(String s) { baseStatus = s; ui.post(this::updateStatus); }
    private void toast(String s) { ui.post(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show()); }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }




    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private TextView h(String s) {
        TextView t = text(s, 18, GOLD);
        t.setPadding(0, dp(20), 0, dp(6));
        return t;
    }

    private TextView p(String s) {
        TextView t = text(s, 14, FG);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    private Switch sw(String key, String label, boolean def) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setTextColor(FG);
        s.setPadding(0, dp(8), 0, dp(8));
        s.setChecked(prefs.getBoolean(key, def));
        s.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(key, on).apply());
        return s;
    }

    private Button btn(String label, Runnable r) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setOnClickListener(v -> r.run());
        return b;
    }
}
