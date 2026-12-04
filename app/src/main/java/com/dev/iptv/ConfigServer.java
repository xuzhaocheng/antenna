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
            if ("POST".equals(method) && path.startsWith("/order-auto")) {
                String ord = autoOrder();
                Config.setOrder(ctx, ord);
                Log.i(TAG, "cfg auto order, " + ord.split("\n").length + " names");
                respond(s, "<html><body style='background:#0e1216;color:#e6edf3;font-family:sans-serif;padding:24px'>"
                        + "<h2>已重新排序</h2>"
                        + "<p style='color:#8a96a3'>顺序：中央高清 → 地方高清 → 其他高清 → 中央标清 → 地方标清 → 其他标清</p>"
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
        String fld = "width:100%;padding:12px;font-size:15px;box-sizing:border-box;background:#171c22;"
                + "color:#e6edf3;border:1px solid #2a323b;border-radius:6px";
        String btn2 = "padding:12px 10px;font-size:15px;border-radius:6px;box-sizing:border-box";
        String mini = "background:#232a33;color:#c7d0d9;border:0;border-radius:6px;"
                + "font-size:15px;line-height:1;padding:10px 11px;margin-left:5px";

        java.util.List<Channel> orig = ChannelRepo.get().all();
        java.util.List<Channel> cur = ChannelRepo.get().ordered();
        StringBuilder origJs = new StringBuilder("[");
        StringBuilder curJs = new StringBuilder("[");
        StringBuilder grpJs = new StringBuilder("{");
        for (int i = 0; i < orig.size(); i++) {
            Channel ch = orig.get(i);
            if (i > 0) { origJs.append(','); grpJs.append(','); }
            origJs.append('"').append(jsEsc(ch.name)).append('"');
            grpJs.append('"').append(jsEsc(ch.name)).append("\":\"").append(jsEsc(ch.group)).append('"');
        }
        for (int i = 0; i < cur.size(); i++) {
            if (i > 0) curJs.append(',');
            curJs.append('"').append(jsEsc(cur.get(i).name)).append('"');
        }
        origJs.append(']');
        curJs.append(']');
        grpJs.append('}');

        StringBuilder h = new StringBuilder();
        h.append("<html><head><meta name='viewport' content='width=device-width,initial-scale=1'>")
         .append("<title>电视直播设置</title></head>")
         .append("<body style='background:#0e1216;color:#e6edf3;font-family:sans-serif;padding:22px;max-width:760px;margin:0 auto'>")
         .append("<h2 style='margin:0 0 18px'>电视直播设置</h2>")
         .append("<form method='post' action='/save' id='f'>")
         .append("<p style='color:#8a96a3;margin:14px 0 6px'>播放列表（m3u）</p>")
         .append("<input name='playlist' style='").append(fld).append("' value='").append(esc(Config.playlist(ctx))).append("'>")
         .append("<p style='color:#8a96a3;margin:16px 0 6px'>节目单（xmltv）</p>")
         .append("<input name='epg' style='").append(fld).append("' value='").append(esc(Config.epg(ctx))).append("'>")
         .append("<p style='margin:16px 0 0'><label><input type='checkbox' name='fs' value='1' ")
         .append(Config.fullscreenSd(ctx) ? "checked" : "")
         .append(" style='width:18px;height:18px;vertical-align:-3px'> 标清拉伸铺满（4:3 放大裁切）</label></p>")

         .append("<h3 style='margin:26px 0 6px;font-size:17px'>频道顺序</h3>")
         .append("<p style='color:#5a6470;font-size:13px;margin:0 0 10px'>用 ↑ ↓ 调整顺序，★ 置顶；也可以直接用下面的排序方式</p>")
         .append("<div style='display:flex;gap:8px;flex-wrap:wrap;align-items:center'>")
         .append("<select id='preset' onchange=\"preset(this.value)\" style='padding:10px;font-size:15px;background:#171c22;color:#e6edf3;border:1px solid #2a323b;border-radius:6px'>")
         .append("<option value='keep'>保持当前顺序</option>")
         .append("<option value='playlist'>播放列表原顺序</option>")
         .append("<option value='name'>按名称排序（拼音）</option>")
         .append("<option value='group'>按分组排序</option>")
         .append("<option value='hd'>高清优先</option>")
         .append("</select>")
         .append("<input id='q' placeholder='搜索频道' oninput='render()' style='flex:1;min-width:140px;padding:10px;font-size:15px;box-sizing:border-box;background:#171c22;color:#e6edf3;border:1px solid #2a323b;border-radius:6px'>")
         .append("</div>")
         .append("<div id='list' style='margin-top:10px;max-height:58vh;overflow:auto;border:1px solid #2a323b;border-radius:8px;background:#12181f'></div>")
         .append("<p style='color:#5a6470;font-size:13px;margin:8px 0 0'>共 ").append(cur.size()).append(" 个频道</p>")
         .append("<textarea name='order' id='orderText' style='width:100%;height:120px;margin-top:10px;padding:10px;font-size:13px;box-sizing:border-box;background:#171c22;color:#e6edf3;border:1px solid #2a323b;border-radius:6px;font-family:monospace'></textarea>")
         .append("<div style='margin-top:22px'>")
         .append("<button formaction='/save' style='").append(btn).append(";width:100%;background:#02cab0;color:#04211d;font-weight:bold;font-size:18px;padding:15px'>保存</button>")
         .append("<div style='display:flex;gap:8px;margin-top:10px'>")
         .append("<button formaction='/order-auto' style='").append(btn2).append(";border:1px solid #1d4a44;background:#12302c;color:#4fe3d0;flex:1'>央视/地方优先</button>")
         .append("<button formaction='/order-reset' style='").append(btn2).append(";border:1px solid #2a323b;background:transparent;color:#c7d0d9;flex:1'>恢复默认顺序</button>")
         .append("</div>")
         .append("<div style='display:flex;margin-top:8px'>")
         .append("<button formaction='/reset' onclick=\"return confirm('恢复默认源？')\" style='").append(btn2).append(";border:1px solid #2a323b;background:transparent;color:#8a96a3;flex:1'>恢复默认源</button>")
         .append("</div>")
         .append("</div>")
         .append("</form>")
         .append("<p style='color:#5a6470;font-size:13px;margin-top:20px'>改完回到电视重新打开应用生效</p>")

         .append("<script>")
         .append("var ORIG=").append(origJs).append(";")
         .append("var CUR=").append(curJs).append(";")
         .append("var GRP=").append(grpJs).append(";")
         .append("var order=CUR.slice();")
         .append("var listEl=document.getElementById('list');")
         .append("var qEl=document.getElementById('q');")
         .append("var ta=document.getElementById('orderText');")
         .append("function esc(s){return String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;');}")
         .append("function cmpName(a,b){try{return a.localeCompare(b,'zh-Hans-CN');}catch(e){return a<b?-1:1;}}")
         .append("function cmpGroup(a,b){var ga=GRP[a]||'',gb=GRP[b]||'';if(ga!==gb)return cmpName(ga,gb);return cmpName(a,b);}")
         .append("function cmpHd(a,b){var ha=a.indexOf('高清')>=0?0:1,hb=b.indexOf('高清')>=0?0:1;return ha!==hb?ha-hb:cmpName(a,b);}")
         .append("function render(){var q=qEl.value.trim(),h='';")
         .append("for(var i=0;i<order.length;i++){var n=order[i];")
         .append("if(q&&n.indexOf(q)<0)continue;")
         .append("h+=\"<div class='row' data-n='\"+esc(n)+\"' style='display:flex;align-items:center;min-height:44px;padding:8px 10px;border-bottom:1px solid #1b2129;background:#12181f'>\";")
         .append("h+=\"<span class='h' style='touch-action:none;cursor:grab;color:#5a6470;padding:2px 10px 2px 0;font-size:16px'>⠿</span>\";")
         .append("h+=\"<span style='flex:1;font-size:16px'>\"+esc(n)+\"<span style='color:#5a6470;font-size:12px;margin-left:8px'>\"+esc(GRP[n]||'')+\"</span></span>\";")
         .append("h+=\"<button type=button onclick='top1(\"+i+\")' style='").append(mini).append("'>⤒</button>\";")
         .append("h+=\"<button type=button onclick='mv(\"+i+\",-1)' style='").append(mini).append("'>↑</button>\";")
         .append("h+=\"<button type=button onclick='mv(\"+i+\",1)' style='").append(mini).append("'>↓</button>\";")
         .append("h+=\"<button type=button onclick='bot1(\"+i+\")' style='").append(mini).append("'>⤓</button>\";")
         .append("h+=\"</div>\";}")
         .append("listEl.innerHTML=h||\"<div style='padding:14px;color:#5a6470'>没有匹配的频道</div>\";}")
         .append("function mv(i,d){var j=i+d;if(j<0||j>=order.length)return;var t=order[i];order[i]=order[j];order[j]=t;render();}")
         .append("function top1(i){if(i<=0)return;var n=order.splice(i,1)[0];order.unshift(n);render();}")
         .append("function bot1(i){if(i>=order.length-1)return;var n=order.splice(i,1)[0];order.push(n);render();}")
         .append("var dragEl=null;")
         .append("function pxy(e){return e.touches&&e.touches[0]?e.touches[0]:e;}")
         .append("function rowOf(el){while(el&&el!==listEl){if(el.className&&(' '+el.className+' ').indexOf(' row ')>-1)return el;el=el.parentNode;}return null;}")
         .append("function dstart(e){var h=e.target;if(!h.className||(' '+h.className+' ').indexOf(' h ')<0)return;")
         .append("if(qEl.value.trim()){alert('搜索状态下不能拖动,先清空搜索框');return;}")
         .append("dragEl=rowOf(h);if(!dragEl)return;dragEl.style.opacity=.45;dragEl.style.background='#1c2a33';")
         .append("e.preventDefault();document.addEventListener('touchmove',dmove,{passive:false});")
         .append("document.addEventListener('mousemove',dmove);document.addEventListener('touchend',dend);document.addEventListener('mouseup',dend);}")
         .append("function dmove(e){if(!dragEl)return;var p=pxy(e);e.preventDefault();")
         .append("var el=document.elementFromPoint(p.clientX,p.clientY);var over=rowOf(el);")
         .append("if(!over||over===dragEl)return;var r=over.getBoundingClientRect();")
         .append("var after=(p.clientY-r.top)>r.height/2;over.parentNode.insertBefore(dragEl,after?over.nextSibling:over);}")
         .append("function dend(){if(!dragEl)return;dragEl.style.opacity=1;dragEl.style.background='#12181f';dragEl=null;")
         .append("document.removeEventListener('touchmove',dmove);document.removeEventListener('mousemove',dmove);")
         .append("document.removeEventListener('touchend',dend);document.removeEventListener('mouseup',dend);")
         .append("var rows=listEl.getElementsByClassName('row'),no=[];")
         .append("for(var i=0;i<rows.length;i++)no.push(rows[i].getAttribute('data-n'));")
         .append("if(no.length===order.length)order=no;render();}")
         .append("listEl.addEventListener('touchstart',dstart,{passive:false});")
         .append("listEl.addEventListener('mousedown',dstart);")
         .append("function preset(k){if(k==='playlist')order=ORIG.slice();")
         .append("else if(k==='name')order=order.slice().sort(cmpName);")
         .append("else if(k==='group')order=order.slice().sort(cmpGroup);")
         .append("else if(k==='hd')order=order.slice().sort(cmpHd);render();}")
         .append("ta.style.display='none';")
         .append("document.getElementById('f').onsubmit=function(){ta.value=order.join('\\n');};")
         .append("render();")
         .append("</script>")
         .append("</body></html>");
        return h.toString();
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

    private static final String[] CTA_NUM = {"一","二","三","四","五","六","七","八","九","十",
            "十一","十二","十三","十四","十五","十六","十七","十八","十九","二十"};
    private static final String[] CTA_TAIL = {"新闻","纪录","科教","戏曲","音乐","少儿","奥运","综合"};
    private static final String[] LOCAL_KEYS = {"卫视","浙江","杭州","宁波","温州","金华","绍兴","嘉兴",
            "湖州","台州","丽水","衢州","舟山","西湖","钱江","东方","江苏","湖南","安徽","北京","重庆",
            "贵州","四川","广东","吉林","天津","云南","河北","黑龙江","海南","山东","东南","湖北","辽宁",
            "江西","青海","西藏","陕西","兵团","山西","宁夏","河南","广西","新疆","深圳","内蒙古","甘肃","之江"};

    private static final String[] ZJ_KEYS = {"钱江","浙江经视","教科影视","浙江新闻","民生休闲",
            "浙江少儿","杭州","西湖","宁波","温州","金华","绍兴","嘉兴","湖州","台州","丽水","衢州",
            "舟山","之江","青少体育","民生资讯"};

    private static final String[] ZJ_PROV = {"钱江","浙江经视","教科影视","浙江新闻","民生休闲",
            "浙江少儿","民生资讯","之江","青少体育"};

    /** 浙江本地内部:0 省级台 / 1 杭州 / 2 其他地市 */
    private static int zjSub(String name) {
        // 先判杭州:像"杭州青少体育"同时含"青少体育",应归杭州而不是省台
        if (name.contains("杭州") || name.contains("西湖")) return 1;
        if (hasAny(name, ZJ_PROV)) return 0;
        return 2;
    }

    private static boolean hasAny(String name, String[] keys) {
        for (String k : keys) if (name.contains(k)) return true;
        return false;
    }

    /**
     * 0 中央高清 / 1 浙江卫视高清 / 2 浙江本地高清 / 3 其他地方高清 / 4 其他高清
     * 5 中央标清 / 6 浙江卫视标清 / 7 浙江本地标清 / 8 其他地方标清 / 9 其他标清
     * 10 所有 4K(本机解不了,统一压到最后)
     */
    private static int rankOf(String name) {
        if (name.contains("4K") || name.contains("4k")) return 10;
        boolean hd = name.contains("高清");
        boolean central = name.startsWith("中央") || name.startsWith("CCTV")
                || name.startsWith("CGTN") || name.startsWith("中国教育");
        boolean zjSat = name.contains("浙江卫视");
        boolean zjLocal = !zjSat && hasAny(name, ZJ_KEYS);
        boolean other = !central && !zjSat && !zjLocal && hasAny(name, LOCAL_KEYS);
        int base = hd ? 0 : 5;
        int sub;
        if (central) sub = 0;
        else if (zjSat) sub = 1;
        else if (zjLocal) sub = 2;
        else if (other) sub = 3;
        else sub = 4;
        return base + sub;
    }

    private static int cctvNo(String name) {
        String s = name.replace("高清", "").replace("4K", "").replace("4k", "");
        if (s.startsWith("中央")) s = s.substring(2);
        else if (s.startsWith("CCTV")) s = s.substring(4);
        else if (s.startsWith("CGTN")) s = s.substring(4);
        int i = s.indexOf('套');
        if (i > 0) s = s.substring(0, i);
        if (s.equals("5+") || s.equals("5＋")) return 5;
        for (int n = 20; n >= 1; n--) {
            if (s.equals(CTA_NUM[n - 1])) return n;
        }
        return 99;
    }

    private static int cctvTail(String name) {
        for (int i = 0; i < CTA_TAIL.length; i++) {
            if (name.contains(CTA_TAIL[i])) return 100 + i;
        }
        return 200;
    }

    /** 生成"中央高清 → 地方高清 → 其他高清 → 中央标清 → 地方标清 → 其他标清"的顺序。 */
    private String autoOrder() {
        java.util.List<Channel> list = new java.util.ArrayList<Channel>(ChannelRepo.get().all());
        final java.text.Collator col = java.text.Collator.getInstance(java.util.Locale.CHINA);
        java.util.Collections.sort(list, new java.util.Comparator<Channel>() {
            public int compare(Channel a, Channel b) {
                int ra = rankOf(a.name), rb = rankOf(b.name);
                if (ra != rb) return ra - rb;
                if (ra == 0 || ra == 5) {           // 中央台(高清/标清):先按"几套",再按新闻/纪录/科教…
                    int na = cctvNo(a.name), nb = cctvNo(b.name);
                    if (na != nb) return na - nb;
                    int ta = cctvTail(a.name), tb = cctvTail(b.name);
                    if (ta != tb) return ta - tb;
                }
                if (ra == 2 || ra == 7) {           // 浙江本地:省台 → 杭州 → 其他地市
                    int sa = zjSub(a.name), sb = zjSub(b.name);
                    if (sa != sb) return sa - sb;
                }
                return col.compare(a.name, b.name);
            }
        });
        StringBuilder sb = new StringBuilder();
        for (Channel ch : list) sb.append(ch.name).append('\n');
        return sb.toString();
    }

    /** JSON/JS 字符串里用:转义引号、反斜杠和尖括号。 */
    private static String jsEsc(String v) {
        return v.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("<", "\\u003c").replace(">", "\\u003e");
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
