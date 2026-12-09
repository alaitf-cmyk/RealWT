package com.alai.manager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Вспомогательные функции: имена, размеры, файловые операции, иконки списка. */
final class Util {
    private Util() {}

    static String base(String path) { return new File(path).getName(); }
    static String dirOf(String path) {
        String p = new File(path).getParent();
        return p == null ? "/" : p;
    }
    static String norm(String p) { return p.length() > 1 && p.endsWith("/") ? p.substring(0, p.length() - 1) : p; }
    static String uniqName(String n, Set<String> taken) {
        int dot = n.lastIndexOf('.');
        String b = dot > 0 ? n.substring(0, dot) : n;
        String ext = dot > 0 ? n.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            String c = b + " (" + i + ")" + ext;
            if (!taken.contains(c)) return c;
        }
        return n;
    }
    static String fmt(long b) {
        if (b < 1024) return b + " Б";
        double k = b / 1024.0;
        if (k < 1024) return String.format(Locale.US, "%.0f КБ", k);
        double m = k / 1024;
        if (m < 1024) return String.format(Locale.US, "%.1f МБ", m);
        return String.format(Locale.US, "%.2f ГБ", m / 1024);
    }
    static String mark(boolean ok) { return ok ? "✅" : "❌"; }
    static String join(String dir, String name) {
        if (dir == null || dir.isEmpty()) return name;
        return dir.endsWith("/") ? dir + name : dir + "/" + name;
    }
    static int iconRes(Item it) {
        if (it.up) return R.drawable.ic_up;
        if (it.pkg != null) return R.drawable.ic_android;
        if (it.dir) return R.drawable.ic_folder;
        String n = it.name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".apk")) return R.drawable.ic_android;
        if (n.matches(".*\\.(png|jpg|jpeg|gif|webp|bmp)$")) return R.drawable.ic_image;
        if (n.matches(".*\\.(mp3|wav|ogg|m4a|flac|aac)$")) return R.drawable.ic_audio;
        if (n.matches(".*\\.(mp4|mkv|avi|webm|3gp)$")) return R.drawable.ic_video;
        if (n.matches(".*\\.(zip|rar|7z|tar|gz)$")) return R.drawable.ic_archive;
        return R.drawable.ic_file;
    }
    static int iconColor(Item it) {
        if (it.up) return MainActivity.DIM;
        if (it.pkg != null) return 0xFF3DDC84;
        if (it.dir) return MainActivity.ACC;
        String n = it.name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".apk")) return 0xFF3DDC84;
        if (n.matches(".*\\.(png|jpg|jpeg|gif|webp|bmp)$")) return 0xFF42A5F5;
        if (n.matches(".*\\.(mp3|wav|ogg|m4a|flac|aac)$")) return 0xFFAB47BC;
        if (n.matches(".*\\.(mp4|mkv|avi|webm|3gp)$")) return 0xFFEF5350;
        if (n.matches(".*\\.(zip|rar|7z|tar|gz)$")) return 0xFFFF9800;
        return 0xFFBDBDBD;
    }
    static void sum(File f, long[] a, int depth) {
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
    static boolean delRec(File f) {
        if (f.isDirectory()) {
            File[] c = f.listFiles();
            if (c != null) for (File x : c) delRec(x);
        }
        return f.delete();
    }
    static void copyRec(File s, File d) throws IOException {
        if (s.isDirectory()) {
            if (!d.exists() && !d.mkdirs()) throw new IOException("не создать папку " + d);
            File[] c = s.listFiles();
            if (c != null) for (File x : c) copyRec(x, new File(d, x.getName()));
        } else {
            try (InputStream is = new FileInputStream(s); OutputStream os = new FileOutputStream(d)) {
                byte[] b = new byte[32768];
                int r;
                while ((r = is.read(b)) != -1) os.write(b, 0, r);
            }
        }
    }
    static void collect(File f, String rel, List<File> files, List<String> rels) {
        if (f.isDirectory()) {
            File[] c = f.listFiles();
            if (c != null) for (File x : c) collect(x, rel + "/" + x.getName(), files, rels);
        } else {
            files.add(f);
            rels.add(rel);
        }
    }
}
