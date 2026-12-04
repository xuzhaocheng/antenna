package com.dev.iptv;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** XMLTV 解析 + 本地累积缓存:网关只发今天/明天,历史要靠自己攒。 */
public class EpgRepo {
    private static final String TAG = "IPTV";
    private static final long KEEP_DAYS = 8L;

    private static EpgRepo sInstance;

    public static synchronized EpgRepo get() {
        if (sInstance == null) sInstance = new EpgRepo();
        return sInstance;
    }

    private final Map<String, List<Programme>> map = new HashMap<String, List<Programme>>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile long lastRefresh;
    private volatile boolean cacheLoaded;
    private volatile boolean refreshing;

    public void load(final Context ctx, final Runnable onChanged) {
        final File cache = new File(ctx.getFilesDir(), "epg.tsv");
        new Thread(new Runnable() {
            public void run() {
                if (!cacheLoaded) {
                    readCache(cache);
                    cacheLoaded = true;
                }
                Log.i(TAG, "epg cache channels=" + map.size());
                main.post(onChanged);
                boolean stale = System.currentTimeMillis() - cache.lastModified() > Config.EPG_REFRESH_MS;
                Log.i(TAG, "epg stale=" + stale + " lastMod=" + cache.lastModified());
                if (stale) refresh(ctx, onChanged);
            }
        }, "epg-load").start();
    }

    public void refresh(final Context ctx, final Runnable onChanged) {
        if (refreshing) return;
        refreshing = true;
        final File cache = new File(ctx.getFilesDir(), "epg.tsv");
        new Thread(new Runnable() {
            public void run() {
                try {
                    Log.i(TAG, "epg refresh begin");
                    String xml = Http.get(Config.epg(ctx), 5000, 25000);
                    Log.i(TAG, "epg downloaded " + xml.length());
                    List<Programme> list = parse(xml);
                    merge(list);
                    prune();
                    writeCache(cache);
                    lastRefresh = System.currentTimeMillis();
                    Log.i(TAG, "epg refreshed, new=" + list.size() + " total=" + total());
                    main.post(onChanged);
                } catch (Exception e) {
                    Log.w(TAG, "epg refresh failed: " + e);
                } finally {
                    refreshing = false;
                }
            }
        }, "epg-refresh").start();
    }

    public synchronized List<Programme> of(String channel) {
        List<Programme> l = map.get(channel);
        return l == null ? new ArrayList<Programme>() : new ArrayList<Programme>(l);
    }

    public synchronized Programme current(String channel, long nowSec) {
        for (Programme p : of(channel)) if (p.start <= nowSec && p.stop > nowSec) return p;
        return null;
    }

    public synchronized Programme next(String channel, long nowSec) {
        for (Programme p : of(channel)) if (p.start > nowSec) return p;
        return null;
    }

    public synchronized int total() {
        int n = 0;
        for (List<Programme> l : map.values()) n += l.size();
        return n;
    }

    // ---------- parse ----------

    private static List<Programme> parse(String xml) throws Exception {
        XmlPullParser p = Xml.newPullParser();
        p.setInput(new StringReader(xml));
        List<Programme> out = new ArrayList<Programme>();
        SimpleDateFormat fmt = new SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US);
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG && "programme".equals(p.getName())) {
                String start = p.getAttributeValue(null, "start");
                String stop = p.getAttributeValue(null, "stop");
                String ch = p.getAttributeValue(null, "channel");
                if (start == null || stop == null || ch == null) continue;
                String title = "";
                while (true) {
                    int e2 = p.next();
                    if (e2 == XmlPullParser.START_TAG && "title".equals(p.getName())) {
                        title = p.nextText().trim();
                    } else if (e2 == XmlPullParser.END_TAG && "programme".equals(p.getName())) {
                        break;
                    }
                }
                try {
                    long s = fmt.parse(start.trim()).getTime() / 1000L;
                    long e = fmt.parse(stop.trim()).getTime() / 1000L;
                    out.add(new Programme(ch, s, e, title));
                } catch (Exception ignored) { }
            }
        }
        return out;
    }

    private synchronized void merge(List<Programme> list) {
        for (Programme np : list) {
            List<Programme> l = map.get(np.channel);
            if (l == null) { l = new ArrayList<Programme>(); map.put(np.channel, l); }
            boolean exists = false;
            for (Programme old : l) if (old.start == np.start) { exists = true; break; }
            if (!exists) l.add(np);
        }
        for (List<Programme> l : map.values()) {
            Collections.sort(l, new Comparator<Programme>() {
                public int compare(Programme a, Programme b) {
                    return a.start < b.start ? -1 : (a.start > b.start ? 1 : 0);
                }
            });
        }
    }

    private synchronized void prune() {
        long cut = System.currentTimeMillis() / 1000L - KEEP_DAYS * 86400L;
        for (List<Programme> l : map.values()) {
            for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).stop < cut) l.remove(i);
        }
    }

    // ---------- cache ----------

    private synchronized void readCache(File f) {
        if (!f.exists()) return;
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            long now = System.currentTimeMillis() / 1000L;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\t", 4);
                if (p.length < 4) continue;
                try {
                    long s = Long.parseLong(p[1]);
                    long e = Long.parseLong(p[2]);
                    if (e < now - KEEP_DAYS * 86400L) continue;
                    String ch = p[0];
                    List<Programme> l = map.get(ch);
                    if (l == null) { l = new ArrayList<Programme>(); map.put(ch, l); }
                    l.add(new Programme(ch, s, e, p[3]));
                } catch (Exception ignored) { }
            }
            for (List<Programme> l : map.values()) {
                Collections.sort(l, new Comparator<Programme>() {
                    public int compare(Programme a, Programme b) {
                        return a.start < b.start ? -1 : (a.start > b.start ? 1 : 0);
                    }
                });
            }
        } catch (Exception e) {
            Log.w(TAG, "epg cache read failed " + e);
        } finally {
            if (r != null) try { r.close(); } catch (Exception ignored) { }
        }
    }

    private synchronized void writeCache(File f) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, List<Programme>> e : map.entrySet()) {
            for (Programme p : e.getValue()) {
                sb.append(p.channel).append('\t').append(p.start).append('\t')
                        .append(p.stop).append('\t').append(p.title.replace('\t', ' ')).append('\n');
            }
        }
        try {
            FileOutputStream out = new FileOutputStream(f);
            out.write(sb.toString().getBytes("UTF-8"));
            out.close();
        } catch (Exception e) {
            Log.w(TAG, "epg cache write failed " + e);
        }
    }

    private EpgRepo() { }

    public static String describe(Programme p) {
        if (p == null) return "";
        return Time.hhmm(p.start) + " " + p.title;
    }

    public static String date(long seconds) {
        return new SimpleDateFormat("MM-dd", Locale.CHINA).format(new Date(seconds * 1000L));
    }
}