package com.alai.manager;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import android.webkit.MimeTypeMap;

import androidx.core.content.FileProvider;

import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.ChannelClient;
import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.Wearable;
import com.google.android.gms.wearable.WearableListenerService;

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
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Принимает команды с телефона и выполняет их на часах. */
public class CommandService extends WearableListenerService {

    private static final AtomicInteger busy = new AtomicInteger();
    /** Тяжёлые операции идут в отдельных потоках, чтобы не блокировать приём команд (в т.ч. отмену). */
    private static final ExecutorService EX = Executors.newCachedThreadPool();
    private static final Set<String> cancelled = ConcurrentHashMap.newKeySet();

    private boolean isWatch() {
        return getPackageManager().hasSystemFeature(PackageManager.FEATURE_WATCH);
    }

    @Override
    public void onMessageReceived(MessageEvent e) {
        if (!isWatch()) return; // на телефоне команды не выполняем
        String node = e.getSourceNodeId();
        String arg = new String(e.getData(), StandardCharsets.UTF_8);
        try {
            switch (e.getPath()) {
                case Proto.LIST: send(node, Proto.LIST_R, list(arg).toString()); break;
                case Proto.APPS: send(node, Proto.APPS_R, apps().toString()); break;
                case Proto.STATUS: send(node, Proto.STATUS_R, status().toString()); break;
                case Proto.INFO: send(node, Proto.INFO_R, info(arg).toString()); break;
                case Proto.DELETE: EX.execute(() -> res(node, delete(arg))); break;
                case Proto.MKDIR: res(node, mkdir(arg)); break;
                case Proto.RENAME: res(node, rename(arg)); break;
                case Proto.OPEN: res(node, open(arg)); break;
                case Proto.INSTALL: res(node, install(arg)); break;
                case Proto.LAUNCH: res(node, launchApp(arg)); break;
                case Proto.UNINSTALL: res(node, uninstall(arg)); break;
                case Proto.CP: EX.execute(() -> res(node, cp(arg))); break;
                case Proto.PULL: EX.execute(() -> runSafe(node, () -> pull(node, arg))); break;
                case Proto.GETAPK: EX.execute(() -> runSafe(node, () -> getApk(node, arg))); break;
                case Proto.CANCEL: cancelled.add(arg.trim()); break;
                default: break;
            }
        } catch (Exception ex) {
            res(node, "!" + ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
    }

    private interface Task { void run() throws Exception; }

    private void runSafe(String node, Task t) {
        try {
            t.run();
        } catch (Exception ex) {
            res(node, "!" + ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
    }

    /** Телефон -> часы: принимаем файл (в отдельном потоке). */
    @Override
    public void onChannelOpened(ChannelClient.Channel ch) {
        String p = ch.getPath();
        if (!isWatch() || !p.startsWith(Proto.DOWN)) return;
        final String dest = Uri.decode(p.substring(Proto.DOWN.length()));
        final String node = ch.getNodeId();
        keepOn();
        EX.execute(() -> {
            ChannelClient cc = Wearable.getChannelClient(getApplicationContext());
            File tmp = new File(dest + ".part");
            try {
                File out = new File(dest);
                if (!inRoot(out)) throw new IOException("путь вне памяти часов");
                File parent = out.getParentFile();
                if (parent != null) parent.mkdirs();
                InputStream is = Tasks.await(cc.getInputStream(ch));
                try (FileOutputStream fo = new FileOutputStream(tmp)) {
                    byte[] b = new byte[32768];
                    int r;
                    while ((r = is.read(b)) != -1) fo.write(b, 0, r);
                }
                if (out.exists()) del(out);
                if (!tmp.renameTo(out)) throw new IOException("не удалось переименовать .part");
                cc.close(ch);
                res(node, "Сохранено на часах: " + dest, dest);
            } catch (Exception ex) {
                tmp.delete();
                res(node, "!Ошибка приёма: " + ex.getMessage(), dest);
            } finally {
                keepOff();
            }
        });
    }

    // ---------- команды ----------

    private JSONObject list(String path) throws Exception {
        JSONObject o = new JSONObject();
        o.put("path", path);
        File dir = new File(path);
        File[] fs = dir.listFiles();
        if (fs == null) {
            o.put("ok", false);
            o.put("err", dir.exists()
                    ? "Нет доступа. Выдай «Доступ к файлам» в приложении RealW&T на часах"
                    : "Папка не найдена");
            return o;
        }
        Arrays.sort(fs, (a, b) -> {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            return a.getName().compareToIgnoreCase(b.getName());
        });
        JSONArray arr = new JSONArray();
        int size = 0;
        for (File f : fs) {
            JSONObject it = new JSONObject();
            it.put("n", f.getName());
            it.put("d", f.isDirectory());
            it.put("s", f.isDirectory() ? 0 : f.length());
            it.put("t", f.lastModified());
            size += it.toString().getBytes(StandardCharsets.UTF_8).length + 1;
            if (size > 90000) { o.put("trunc", true); break; }
            arr.put(it);
        }
        o.put("items", arr);
        o.put("ok", true);
        return o;
    }

    private JSONObject apps() throws Exception {
        PackageManager pm = getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> l = pm.queryIntentActivities(main, 0);
        List<String[]> items = new ArrayList<>();
        for (ResolveInfo ri : l) {
            items.add(new String[]{ri.activityInfo.packageName, String.valueOf(ri.loadLabel(pm))});
        }
        items.sort((a, b) -> a[1].compareToIgnoreCase(b[1]));
        JSONArray arr = new JSONArray();
        int size = 0;
        JSONObject o = new JSONObject();
        for (String[] it : items) {
            JSONObject j = new JSONObject();
            j.put("p", it[0]);
            j.put("l", it[1]);
            size += j.toString().getBytes(StandardCharsets.UTF_8).length + 1;
            if (size > 90000) { o.put("trunc", true); break; }
            arr.put(j);
        }
        o.put("items", arr);
        return o;
    }

    private JSONObject status() throws Exception {
        PackageManager pm = getPackageManager();
        File root = Environment.getExternalStorageDirectory();
        StatFs st = new StatFs(root.getPath());
        JSONObject o = new JSONObject();
        o.put("storage", Environment.isExternalStorageManager()
                || checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED);
        o.put("install", pm.canRequestPackageInstalls());
        o.put("model", Build.MODEL);
        o.put("sdk", Build.VERSION.SDK_INT);
        o.put("free", st.getAvailableBytes());
        o.put("total", st.getTotalBytes());
        o.put("root", root.getAbsolutePath());
        return o;
    }

    private JSONObject info(String path) throws Exception {
        File f = new File(path);
        long[] acc = new long[3]; // файлов, папок, байт
        sum(f, acc, 0);
        JSONObject o = new JSONObject();
        o.put("path", path);
        o.put("ok", f.exists());
        o.put("dir", f.isDirectory());
        o.put("n", acc[0]);
        o.put("d", acc[1]);
        o.put("s", acc[2]);
        o.put("t", f.lastModified());
        return o;
    }

    private void sum(File f, long[] a, int depth) {
        if (f.isDirectory()) {
            if (depth > 0) a[1]++;
            if (depth > 40) return;
            File[] c = f.listFiles();
            if (c != null) for (File x : c) sum(x, a, depth + 1);
        } else {
            a[0]++;
            a[2] += f.length();
        }
    }

    private boolean inRoot(File f) {
        try {
            String root = Environment.getExternalStorageDirectory().getCanonicalPath();
            return f.getCanonicalPath().startsWith(root + "/");
        } catch (IOException e) {
            return false;
        }
    }

    private String delete(String path) {
        File f = new File(path);
        if (!f.exists()) return "!Не найдено: " + path;
        if (!inRoot(f)) return "!Удалять можно только внутри памяти часов";
        return del(f) ? "Удалено: " + f.getName()
                : "!Не удалось удалить (проверь «Доступ к файлам» на часах)";
    }

    private boolean del(File f) {
        if (f.isDirectory()) {
            File[] c = f.listFiles();
            if (c != null) for (File x : c) del(x);
        }
        return f.delete();
    }

    private String mkdir(String path) {
        File f = new File(path);
        if (f.exists()) return "!Уже существует";
        return f.mkdirs() ? "Папка создана: " + f.getName() : "!Не удалось создать папку";
    }

    private String rename(String arg) {
        String[] a = arg.split("\n");
        if (a.length < 2) return "!Неверный запрос";
        String nn = a[1].trim();
        if (nn.isEmpty() || nn.contains("/")) return "!Недопустимое имя";
        File s = new File(a[0]);
        if (!s.exists()) return "!Не найдено";
        if (!inRoot(s)) return "!Работа только внутри памяти часов";
        File d = new File(s.getParentFile(), nn);
        if (d.exists()) return "!Уже существует: " + nn;
        return s.renameTo(d) ? "Переименовано: " + nn : "!Не удалось переименовать";
    }

    private String open(String path) {
        File f = new File(path);
        if (!f.isFile()) return "!Файл не найден";
        Uri u = FileProvider.getUriForFile(this, getPackageName() + ".fp", f);
        String nm = f.getName();
        int dot = nm.lastIndexOf('.');
        String ext = dot >= 0 ? nm.substring(dot + 1) : null;
        String mime = ext == null ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.toLowerCase(Locale.ROOT));
        if (mime == null) mime = "*/*";
        Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(u, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return go(i, "Открыть " + f.getName());
    }

    private String install(String path) {
        File f = new File(path);
        if (!f.isFile()) return "!Файл не найден";
        if (!getPackageManager().canRequestPackageInstalls())
            return "!Разреши «Установка приложений» в RealW&T на часах";
        Uri u = FileProvider.getUriForFile(this, getPackageName() + ".fp", f);
        Intent i = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(u, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return go(i, "Установить " + f.getName());
    }

    private String launchApp(String pkg) {
        Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) return "!У приложения нет значка запуска";
        return go(i, "Открыть " + pkg);
    }

    private String uninstall(String pkg) {
        Intent i = new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg));
        return go(i, "Удалить " + pkg);
    }

    /** Запуск экрана из фона идёт через уведомление: нажми его на часах. */
    private String go(Intent i, String title) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (i.resolveActivity(getPackageManager()) == null)
            return "!На часах нет приложения для этого действия";
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("alai", "RealW&T", NotificationManager.IMPORTANCE_HIGH));
        PendingIntent pi = PendingIntent.getActivity(this, (int) (System.currentTimeMillis() & 0xFFFFFF), i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, "alai")
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title)
                .setContentText("Нажми, чтобы выполнить")
                .setContentIntent(pi)
                .setFullScreenIntent(pi, true)
                .setAutoCancel(true)
                .build();
        nm.notify((int) (System.currentTimeMillis() & 0xFFFF), n);
        return "На часах появилось уведомление RealW&T — нажми его";
    }

    // ---------- передача часы -> телефон ----------

    /** arg = путь \n id задания. Папка уходит по файлам с сохранением структуры. */
    private void pull(String node, String arg) throws Exception {
        String[] a = arg.split("\n");
        String path = a[0];
        String job = a.length > 1 ? a[1] : "0";
        File f = new File(path);
        if (!f.exists()) { res(node, "!Не найдено: " + path); return; }
        List<File> files = new ArrayList<>();
        List<String> rels = new ArrayList<>();
        collect(f, f.getName(), files, rels);
        sendFiles(node, job, files, rels);
    }

    /** arg = пакет \n id задания. Отдаёт base.apk приложения. */
    private void getApk(String node, String arg) throws Exception {
        String[] a = arg.split("\n");
        String pkg = a[0];
        String job = a.length > 1 ? a[1] : "0";
        PackageManager pm = getPackageManager();
        ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
        String label = String.valueOf(pm.getApplicationLabel(ai)).replaceAll("[\\\\/:*?\"<>|]", "_");
        List<File> files = new ArrayList<>();
        List<String> rels = new ArrayList<>();
        files.add(new File(ai.sourceDir));
        rels.add(label + ".apk");
        sendFiles(node, job, files, rels);
    }

    private void sendFiles(String node, String job, List<File> files, List<String> rels) throws Exception {
        ChannelClient cc = Wearable.getChannelClient(getApplicationContext());
        int sent = 0;
        boolean fail = false;
        keepOn();
        try {
            for (int i = 0; i < files.size(); i++) {
                if (cancelled.contains(job)) { fail = true; break; }
                try {
                    ChannelClient.Channel ch = Tasks.await(cc.openChannel(node,
                            Proto.UP + job + "/" + Uri.encode(rels.get(i))));
                    OutputStream os = Tasks.await(cc.getOutputStream(ch));
                    try (InputStream is = new FileInputStream(files.get(i))) {
                        copy(is, os);
                    } finally {
                        os.close();
                    }
                    sent++;
                } catch (Exception ex) {
                    fail = true;
                    break;
                }
            }
        } finally {
            keepOff();
            cancelled.remove(job);
        }
        JSONObject o = new JSONObject();
        o.put("job", job);
        o.put("n", sent);
        o.put("fail", fail);
        send(node, Proto.PULL_DONE, o.toString());
    }

    private void collect(File f, String rel, List<File> files, List<String> rels) {
        if (f.isDirectory()) {
            File[] c = f.listFiles();
            if (c != null) for (File x : c) collect(x, rel + "/" + x.getName(), files, rels);
        } else {
            files.add(f);
            rels.add(rel);
        }
    }

    // ---------- копирование / перемещение внутри часов ----------

    /** arg = src \n dstDir \n 0|1 \n имя в папке назначения. Существующее назначение заменяется. */
    private String cp(String arg) {
        String[] a = arg.split("\n");
        if (a.length < 3) return "!Неверный запрос";
        File s = new File(a[0]);
        File dir = new File(a[1]);
        boolean move = "1".equals(a[2]);
        String name = a.length > 3 && !a[3].isEmpty() ? a[3] : s.getName();
        if (!s.exists()) return "!Не найдено: " + a[0];
        keepOn();
        try {
            if (!inRoot(s) || !(dir.getCanonicalPath() + "/").startsWith(
                    Environment.getExternalStorageDirectory().getCanonicalPath() + "/"))
                return "!Работа только внутри памяти часов";
            File d = new File(dir, name);
            String sc = s.getCanonicalPath(), dc = d.getCanonicalPath();
            if (dc.equals(sc)) return move ? "Уже в этой папке" : "!Источник и назначение совпадают";
            if (dc.startsWith(sc + "/")) return "!Нельзя поместить папку в саму себя";
            if (sc.startsWith(dc + "/")) return "!Нельзя заменить папку, в которой лежит источник";
            dir.mkdirs();
            if (d.exists() && !del(d)) return "!Не удалось заменить существующее";
            if (move) {
                if (!s.renameTo(d)) {
                    copyRec(s, d);
                    if (!del(s)) return "!Скопировано, но исходник удалить не удалось";
                }
                return "Перемещено: " + name;
            }
            copyRec(s, d);
            return "Скопировано: " + name;
        } catch (IOException ex) {
            return "!" + ex.getMessage();
        } finally {
            keepOff();
        }
    }

    private void copyRec(File s, File d) throws IOException {
        if (s.isDirectory()) {
            if (!d.exists() && !d.mkdirs()) throw new IOException("не создать папку " + d);
            File[] c = s.listFiles();
            if (c != null) for (File x : c) copyRec(x, new File(d, x.getName()));
        } else {
            try (InputStream is = new FileInputStream(s); OutputStream os = new FileOutputStream(d)) {
                copy(is, os);
            }
        }
    }

    private static void copy(InputStream is, OutputStream os) throws IOException {
        byte[] b = new byte[32768];
        int r;
        while ((r = is.read(b)) != -1) os.write(b, 0, r);
    }

    // ---------- процесс не должен засыпать во время передачи ----------

    private void keepOn() {
        if (busy.getAndIncrement() == 0) {
            try {
                startForegroundService(new Intent(this, KeepAliveService.class));
            } catch (Exception ignored) { }
        }
    }

    private void keepOff() {
        if (busy.decrementAndGet() <= 0) {
            busy.set(0);
            try {
                stopService(new Intent(this, KeepAliveService.class));
            } catch (Exception ignored) { }
        }
    }

    // ---------- ответы ----------

    /** msg начинается с "!" — ошибка. */
    private void res(String node, String msg) { res(node, msg, null); }

    private void res(String node, String msg, String ref) {
        try {
            JSONObject o = new JSONObject();
            boolean ok = !msg.startsWith("!");
            o.put("ok", ok);
            o.put("msg", ok ? msg : msg.substring(1));
            if (ref != null) o.put("ref", ref);
            send(node, Proto.RES, o.toString());
        } catch (Exception ignored) { }
    }

    private void send(String node, String path, String json) {
        try {
            Tasks.await(Wearable.getMessageClient(getApplicationContext()).sendMessage(node, path, json.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ignored) { }
    }
}
