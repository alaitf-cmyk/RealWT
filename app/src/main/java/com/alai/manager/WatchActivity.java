package com.alai.manager;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Экран на часах: статус и выдача разрешений. Всю работу делает CommandService. */
public class WatchActivity extends Activity {
    private Button bStorage, bInstall, bNotif;
    /** 0 — не запрашивали, 1 — ждём ответ системного окна, 2 — идём по шагам настроек, 3 — готово. */
    private int stage;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().getDecorView().setBackgroundColor(0xFF121212);

        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(24), dp(36), dp(24), dp(36));
        sv.addView(box);

        TextView t = new TextView(this);
        t.setText("RealW&T");
        t.setTextSize(22);
        t.setTextColor(0xFFF2E6A0);
        t.setGravity(Gravity.CENTER);
        box.addView(t);

        TextView d = new TextView(this);
        d.setText("Часами управляют с телефона. Нужные разрешения:");
        d.setTextSize(12);
        d.setTextColor(0xFFEEEEEE);
        d.setGravity(Gravity.CENTER);
        d.setPadding(0, dp(4), 0, dp(8));
        box.addView(d);

        bStorage = btn(box, () -> {
            if (!hasStorage())
                requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE}, 2);
        });
        bInstall = btn(box, () -> openSettings(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, null));
        bNotif = btn(box, () -> {
            if (Build.VERSION.SDK_INT >= 33)
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        });

        TextView info = new TextView(this);
        info.setText("Дальше открой RealW&T на телефоне.");
        info.setTextSize(11);
        info.setTextColor(0xFF9E9E9E);
        info.setGravity(Gravity.CENTER);
        info.setPadding(0, dp(8), 0, dp(8));
        box.addView(info);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        box.addView(logo, new LinearLayout.LayoutParams(dp(64), dp(64)));

        setContentView(sv);

        // первый запуск: сразу запрашиваем всё необходимое
        SharedPreferences sp = getSharedPreferences("alai", MODE_PRIVATE);
        if (!sp.getBoolean("perm_asked", false)) {
            sp.edit().putBoolean("perm_asked", true).apply();
            stage = 1;
            requestPermissions(Build.VERSION.SDK_INT >= 33
                    ? new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.POST_NOTIFICATIONS}
                    : new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, 2);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean notif = Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        mark(bStorage, "Доступ к файлам", hasStorage());
        mark(bInstall, "Установка приложений", getPackageManager().canRequestPackageInstalls());
        mark(bNotif, "Уведомления", notif);
        if (stage >= 2) nextStep();
    }

    private boolean hasStorage() {
        return Environment.isExternalStorageManager()
                || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == 2 && stage == 1) nextStep();
        else if (code == 2 && !hasStorage()) {
            // запасной путь: экран «Все файлы», если он есть на этих часах
            openSettings(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
        }
    }

    /** После окна разрешений: при необходимости откроем экран «Все файлы», затем «Установка приложений». */
    private void nextStep() {
        if (stage == 1) {
            stage = 2;
            if (!hasStorage()) {
                openSettings(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                return;
            }
        }
        if (stage == 2) {
            stage = 3;
            if (!getPackageManager().canRequestPackageInstalls())
                openSettings(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, null);
        }
    }

    private void mark(Button b, String text, boolean ok) {
        b.setText((ok ? "✅ " : "⬜ ") + text);
    }

    private Button btn(LinearLayout box, Runnable r) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setOnClickListener(v -> r.run());
        box.addView(b, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return b;
    }

    private void openSettings(String action, String fallback) {
        try {
            startActivity(new Intent(action, Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            try {
                if (fallback == null) throw e;
                startActivity(new Intent(fallback));
            } catch (Exception e2) {
                Toast.makeText(this, "На этих часах нет такого экрана настроек", Toast.LENGTH_LONG).show();
            }
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
