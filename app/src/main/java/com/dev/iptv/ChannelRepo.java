package com.dev.iptv;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ChannelRepo {
    private static final String TAG = "IPTV";
    private static ChannelRepo sInstance;

    public static synchronized ChannelRepo get() {
        if (sInstance == null) sInstance = new ChannelRepo();
        return sInstance;
    }

    private final List<Channel> channels = new ArrayList<Channel>();
    private final List<Channel> ordered = new ArrayList<Channel>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean loading;

    public List<Channel> all() { return channels; }

    /** 屏幕上的展示顺序(按分组),换台/数字键都走这个顺序。 */
    public List<Channel> ordered() { return ordered; }

    public int size() { return channels.size(); }

    public Channel at(int i) {
        return (i >= 0 && i < channels.size()) ? channels.get(i) : null;
    }

    public int indexOf(Channel c) { return channels.indexOf(c); }

    /** 按当前偏好重新排列(用户改了顺序后调用,不必重启进程)。 */
    public void applyOrder(Context ctx) {
        ordered.clear();
        ordered.addAll(channels);
        applyCustomOrder(Config.order(ctx));
    }

    public void load(final Context ctx, final Runnable onDone) {
        // 频道已缓存也要按当前偏好重排一次:用户可能在网页里改过顺序
        if (!channels.isEmpty()) { applyOrder(ctx); main.post(onDone); return; }
        if (loading) return;
        loading = true;
        final File cache = new File(ctx.getFilesDir(), "playlist.m3u");
        new Thread(new Runnable() {
            public void run() {
                List<Channel> list = null;
                try {
                    String text = Http.get(Config.playlist(ctx), 4000, 15000);
                    list = PlaylistParser.parse(text);
                    if (!list.isEmpty()) write(cache, text);
                } catch (Exception e) {
                    Log.w(TAG, "playlist fetch failed: " + e);
                }
                if ((list == null || list.isEmpty()) && cache.exists()) {
                    try {
                        list = PlaylistParser.parse(read(cache));
                    } catch (Exception ignored) { }
                }
                if (list != null) {
                    channels.clear();
                    channels.addAll(list);
                    ordered.clear();
                    // 顺序默认跟随播放列表;用户自定义过就按自定义排
                    ordered.addAll(list);
                    applyCustomOrder(Config.order(ctx));
                }
                loading = false;
                Log.i(TAG, "channels=" + channels.size());
                main.post(onDone);
            }
        }, "playlist").start();
    }

    /**
     * 按用户给的名称顺序重排。没列到的频道保持原有相对顺序排在后面,
     * 列表里写了但实际不存在的名字会被忽略。
     */
    private void applyCustomOrder(String text) {
        if (text == null || text.trim().length() == 0) return;
        final java.util.Map<String, Integer> rank = new java.util.HashMap<String, Integer>();
        int idx = 0;
        for (String line : text.split("\n")) {
            String n = line.trim();
            if (n.length() == 0 || rank.containsKey(n)) continue;
            rank.put(n, idx++);
        }
        if (rank.isEmpty()) return;
        java.util.Collections.sort(ordered, new java.util.Comparator<Channel>() {
            public int compare(Channel a, Channel b) {
                Integer ra = rank.get(a.name);
                Integer rb = rank.get(b.name);
                if (ra == null && rb == null) return 0;     // 都没列出:保持原序(稳定排序)
                if (ra == null) return 1;
                if (rb == null) return -1;
                return ra.compareTo(rb);
            }
        });
        Log.i(TAG, "custom order applied: " + rank.size() + " names");
    }

    private static String read(File f) throws Exception {
        java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.io.FileInputStream(f), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = r.readLine()) != null) sb.append(line).append('\n');
        r.close();
        return sb.toString();
    }

    private static void write(File f, String text) {
        try {
            FileOutputStream out = new FileOutputStream(f);
            out.write(text.getBytes("UTF-8"));
            out.close();
        } catch (Exception ignored) { }
    }

    private ChannelRepo() { }

}