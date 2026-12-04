package com.dev.iptv;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.Enumeration;

/** 局域网配置页:手机浏览器填源地址,电视上不用打字。 */
public class ConfigServer {

    private static final String TAG = "IPTV";
    public static final int PORT = 8899;

    private final Context ctx;
    private ServerSocket server;
    private volatile boolean running;

    /** 全进程共用一个实例:主界面启动时开着,设置页也操作同一个,避免抢 8899 端口。 */
    private static ConfigServer shared;

    public static synchronized ConfigServer shared(Context c) {
        if (shared == null) shared = new ConfigServer(c);
        return shared;
    }

    public ConfigServer(Context c) { ctx = c.getApplicationContext(); }

    public boolean isRunning() { return running; }

    public void start() {
        if (running) return;
        try {
            server = new ServerSocket(PORT);
        } catch (Exception e) {
            Log.w(TAG, "cfg bind fail " + e);
            return;
        }
        running = true;
        Thread t = new Thread(new Runnable() {
            public void run() { serve(); }
        }, "cfg-server");
        t.setDaemon(true);
        t.start();
        Log.i(TAG, "cfg server on http://" + localIp() + ":" + PORT);
    }

    public void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) { }
        server = null;
    }

    private void serve() {
        while (running) {
            try {
                Socket s = server.accept();
                handle(s);
            } catch (Exception e) {
                if (running) Log.w(TAG, "cfg accept " + e);
            }
        }
    }

    private void handle(Socket s) {
        try {
            s.setSoTimeout(6000);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            String first = in.readLine();
            if (first == null) return;
            String[] p = first.split(" ");
            String method = p[0];
            String path = p.length > 1 ? p[1] : "/";
            int len = 0;
            String l;
            while ((l = in.readLine()) != null && l.length() > 0) {
                String low = l.toLowerCase();
                if (low.startsWith("content-length:")) {
                    try { len = Integer.parseInt(l.substring(15).trim()); } catch (Exception ignored) { }
                }
            }
            if ("POST".equals(method) && path.startsWith("/save")) {
                char[] buf = new char[len];
                int got = 0;
                while (got < len) {
                    int n = in.read(buf, got, len - got);
                    if (n < 0) break;
                    got += n;
                }
                String form = new String(buf, 0, got);
                Config.setPlaylist(ctx, dec(param(form, "playlist")));
                Config.setEpg(ctx, dec(param(form, "epg")));
                Config.setFullscreenSd(ctx, param(form, "fs").length() > 0);
                Config.setOrder(ctx, dec(param(form, "order")));
                Log.i(TAG, "cfg saved: " + Config.playlist(ctx) + " | " + Config.epg(ctx));
                respond(s, "<html><body style='background:#111;color:#eee;font-family:sans-serif;padding:24px'>"
                        + "<h2>已保存</h2>"
                        + "<p>播放源：" + esc(Config.playlist(ctx)) + "</p>"
                        + "<p>节目单：" + esc(Config.epg(ctx)) + "</p>"
                        + "<p>标清拉伸：" + (Config.fullscreenSd(ctx) ? "开" : "关") + "</p>"
                        + "<p>节目顺序：" + (Config.order(ctx).trim().length() > 0 ? "自定义" : "跟随播放列表") + "</p>"
                        + "<p style='color:#8a96a3'>回到电视重新打开应用即可生效</p>"
                        + "<p><a style='color:#02cab0' href='/'>返回</a></p></body></html>");
                return;
            }
            if ("POST".equals(method) && path.startsWith("/order-reset")) {
                Config.setOrder(ctx, "");
                Log.i(TAG, "cfg order reset");
                respond(s, "<html><body style='background:#0e1216;color:#e6edf3;font-family:sans-serif;padding:24px'>"
                        + "<h2>已恢复默认顺序</h2>"
                        + "<p style='color:#8a96a3'>回到电视重新打开应用即可生效</p>"
                        + "<p><a style='color:#02cab0' href='/'>返回</a></p></body></html>");
                return;
            }
            if ("POST".equals(method) && path.startsWith("/reset")) {
                Config.reset(ctx);
                Log.i(TAG, "cfg reset");
                respond(s, "<html><body style='background:#0e1216;color:#e6edf3;font-family:sans-serif;padding:24px'>"
                        + "<h2>已恢复默认源</h2>"
                        + "<p style='color:#8a96a3'>回到电视重新打开应用即可生效</p>"
                        + "<p><a style='color:#02cab0' href='/'>返回</a></p></body></html>");
                return;
            }
            respond(s, page());
        } catch (Exception e) {
            Log.w(TAG, "cfg handle " + e);
        } finally {
            try { s.close(); } catch (Exception ignored) { }
        }
    }

    private String page() {
        String btn = "padding:12px 28px;font-size:17px;border:0;border-radius:6px";
        StringBuilder sb = new StringBuilder();
        java.util.List<Channel> chs = ChannelRepo.get().ordered();
        for (Channel ch : chs) sb.append(ch.name).append('\n');
        String orderShow = sb.length() > 0 ? sb.toString() : Config.order(ctx);
        return "<html><head><meta name='viewport' content='width=device-width,initial-scale=1'>"
             + "<title>电视直播设置</title></head>"
             + "<body style='background:#0e1216;color:#e6edf3;font-family:sans-serif;padding:22px;max-width:720px;margin:0 auto'>"
             + "<h2 style='margin:0 0 18px'>电视直播设置</h2>"
             + "<form method='post' action='/save'>"
             + "<p style='color:#8a96a3;margin:14px 0 6px'>播放列表（m3u）</p>"
             + "<input name='playlist' style='width:100%;padding:12px;font-size:15px;box-sizing:border-box;background:#171c22;color:#e6edf3;border:1px solid #2a323b;border-radius:6px' value='" + esc(Config.playlist(ctx)) + "'>"
             + "<p style='color:#8a96a3;margin:16px 0 6px'>节目单（xmltv）</p>"
             + "<input name='epg' style='width:100%;padding:12px;font-size:15px;box-sizing:border-box;background:#171c22;color:#e6edf3;border:1px solid #2a323b;border-radius:6px' value='" + esc(Config.epg(ctx)) + "'>"
             + "<p style='margin:18px 0 6px'><label><input type='checkbox' name='fs' value='1' "
             + (Config.fullscreenSd(ctx) ? "checked" : "") + " style='width:18px;height:18px;vertical-align:-3px'> "
             + "标清拉伸铺满（4:3 台放大裁切）</label></p>"
             + "<p style='color:#8a96a3;margin:20px 0 6px'>节目顺序</p>"
             + "<p style='color:#5a6470;font-size:13px;margin:0 0 8px'>一行一个频道名，顺序就是列表顺序；删掉某行不会隐藏该频道，它会排到后面</p>"
             + "<textarea name='order' rows='16' style='width:100%;padding:10px;font-size:14px;line-height:1.6;box-sizing:border-box;background:#171c22;color:#e6edf3;border:1px solid #2a323b;border-radius:6px;font-family:monospace'>"
             + esc(orderShow) + "</textarea>"
             + "<p style='color:#5a6470;font-size:13px;margin:6px 0 0'>共 " + chs.size() + " 个频道</p>"
             + "<p style='margin-top:22px'><button style='" + btn + ";background:#02cab0;color:#04211d;font-weight:bold'>保存</button></p>"
             + "</form>"
             + "<form method='post' action='/order-reset' style='margin-top:10px'>"
             + "<button style='" + btn + ";background:#2a323b;color:#c7d0d9'>恢复默认顺序</button>"
             + "</form>"
             + "<form method='post' action='/reset' style='margin-top:10px'"
             + " onsubmit=\"return confirm('恢复默认源？')\">"
             + "<button style='" + btn + ";background:#2a323b;color:#c7d0d9'>恢复默认源</button>"
             + "</form>"
             + "<p style='color:#5a6470;font-size:13px;margin-top:24px'>改完回到电视重新打开应用生效</p>"
             + "</body></html>";
    }

    private static String param(String form, String key) {
        for (String kv : form.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0 && kv.substring(0, i).equals(key)) return kv.substring(i + 1);
        }
        return "";
    }

    private static String dec(String v) {
        try { return URLDecoder.decode(v, "UTF-8"); } catch (Exception e) { return v; }
    }

    private static String esc(String v) {
        return v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;");
    }

    private void respond(Socket s, String html) throws IOException {
        byte[] body = html.getBytes("UTF-8");
        OutputStream out = s.getOutputStream();
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes("ASCII"));
        out.write(body);
        out.flush();
    }

    public static String localIp() {
        try {
            for (Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces(); en.hasMoreElements(); ) {
                NetworkInterface ni = en.nextElement();
                for (Enumeration<InetAddress> ia = ni.getInetAddresses(); ia.hasMoreElements(); ) {
                    InetAddress a = ia.nextElement();
                    if (!a.isLoopbackAddress() && a instanceof Inet4Address) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) { }
        return "127.0.0.1";
    }
}
