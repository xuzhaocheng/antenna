package com.dev.iptv;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;

/**
 * 本地预缓冲代理:先从网关读一段数据攒在内存里,再以本地回环速度喂给 MediaPlayer。
 * 目的是让 start() 时播放器手里已经有足够数据,避免掉进 HiPlayer 的 underrun(要等 12 秒)。
 */
public class StreamProxy {

    private static final String TAG = "IPTV";


    /** 普通台看到 IDR 且至少攒这么久。复用实例后 prepare 只有 ~420ms，必须自己攒够水位。 */
    private static final int MIN_MS = 620;
    /** 预缓冲上限:open-GOP 台(无 IDR)最多等这么久。 */
    private static final int MAX_MS = 1200;

    private final String upstream;
    private final long prebufferBytes;
    private final long prebufferMaxMs;

    private volatile boolean running = true;
    private ServerSocket server;
    private Thread thread;
    private Socket client;
    private HttpURLConnection conn;

    public StreamProxy(String upstream, long prebufferBytes, long prebufferMaxMs) {
        this.upstream = upstream;
        this.prebufferBytes = prebufferBytes;
        this.prebufferMaxMs = prebufferMaxMs;
    }

    /** 同步绑定端口,保证 start() 返回后 port() 就有效。 */
    public void start() {
        try {
            server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        } catch (Exception e) {
            Log.w(TAG, "proxy: bind fail " + e);
            return;
        }
        Log.i(TAG, "proxy: listen " + server.getLocalPort() + " -> " + upstream);
        thread = new Thread(new Runnable() {
            public void run() { serve(); }
        }, "stream-proxy");
        thread.setDaemon(true);
        thread.start();
    }

    public String url() {
        return server == null ? null : "http://127.0.0.1:" + server.getLocalPort() + "/live";
    }

    public int port() {
        return server == null ? -1 : server.getLocalPort();
    }

    public String urlFor(int port) {
        return "http://127.0.0.1:" + port + "/live";
    }

    public void stop() {
        running = false;
        closeQuietly(client);
        if (conn != null) { try { conn.disconnect(); } catch (Exception ignored) { } }
        try { if (server != null) server.close(); } catch (Exception ignored) { }
    }

    private void serve() {
        try {
            while (running) {
                Socket s = server.accept();
                client = s;
                Log.i(TAG, "proxy: player connected");
                try {
                    handle(s);
                } catch (Exception e) {
                    Log.w(TAG, "proxy: conn end " + e);
                } finally {
                    closeQuietly(s);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "proxy: server stop " + e);
        }
    }

    private void handle(Socket s) throws Exception {
        s.setTcpNoDelay(true);
        HttpURLConnection c = (HttpURLConnection) new URL(upstream).openConnection();
        conn = c;
        c.setConnectTimeout(5000);
        c.setReadTimeout(15000);
        c.setRequestProperty("Connection", "close");
        InputStream in = c.getInputStream();

        OutputStream out = s.getOutputStream();
        String head = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: video/mp2t\r\n"
                + "Accept-Ranges: none\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes("ASCII"));
        out.flush();

        // 先发头,让播放器的 prepare 与这里的预缓冲并行;open-GOP 台(无 IDR)等满 MAX_MS。
        long t0 = System.currentTimeMillis();
        ByteArrayOutputStream pre = new ByteArrayOutputStream();
        byte[] buf = new byte[32768];
        TsProbe probe = new TsProbe();
        while (running) {
            int n = in.read(buf);
            if (n < 0) break;
            pre.write(buf, 0, n);
            probe.feed(buf, n);
            long el = System.currentTimeMillis() - t0;
            if (probe.hasIdr() && el >= MIN_MS) break;
            if (el >= MAX_MS) break;
            if (pre.size() > 8 * 1024 * 1024) break;
        }
        long ms = System.currentTimeMillis() - t0;
        Log.i(TAG, "proxy: prebuffered " + pre.size() + "B in " + ms + "ms idr="
                + probe.hasIdr() + " vpid=" + probe.videoPid());
        out.write(pre.toByteArray());
        out.flush();

        // 之后按上游节奏转发
        long sent = pre.size();
        int n;
        while (running && (n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            out.flush();
            sent += n;
        }
        Log.i(TAG, "proxy: eof sent=" + sent);
    }

    private static void closeQuietly(Socket s) {
        try { if (s != null) s.close(); } catch (Exception ignored) { }
    }
}