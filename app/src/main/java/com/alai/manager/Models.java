package com.alai.manager;

import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/** Модели окон, буфера и заданий передачи. */
class Item {
    String name, pkg;
    boolean dir, up;
    long size, time;
    String key() { return pkg != null ? pkg : name; }
}
class Panel {
    final boolean watch;
    String path;
    boolean apps;
    String filter = "";
    List<Item> items = new ArrayList<>();
    final List<Item> view = new ArrayList<>();
    final Set<String> sel = new LinkedHashSet<>();
    LinearLayout box, pathRow;
    TextView pathView, countView;
    ListView lv;
    BaseAdapter ad;
    Panel(boolean w) { watch = w; }
}
class Clip {
    boolean fromWatch, move;
    final List<String> paths = new ArrayList<>();
}
class Job {
    String id, destDir, srcPath, topName;
    boolean move;
    final AtomicInteger received = new AtomicInteger();
    volatile int expected = -1;
    volatile boolean failed, done;
}
class Ack {
    final CountDownLatch l = new CountDownLatch(1);
    volatile boolean ok;
}
