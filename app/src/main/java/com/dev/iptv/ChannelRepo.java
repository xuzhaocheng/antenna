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

    public void load(final Context ctx, final Runnable onDone) {
        if (!channels.isEmpty()) { main.post(onDone); return; }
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
                    // 顺序完全跟随播放列表,不排序、不筛选
                    ordered.addAll(list);
                }
                loading = false;
                Log.i(TAG, "channels=" + channels.size());
                main.post(onDone);
            }
        }, "playlist").start();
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