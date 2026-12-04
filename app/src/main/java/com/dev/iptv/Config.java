package com.dev.iptv;

import android.content.Context;
import android.content.SharedPreferences;

/** 全局配置:源地址可改,默认用家庭网关那套。 */
public final class Config {

    // 默认源在构建时从 local.properties 注入(不入库);也可以只在局域网设置页里填
    public static final String DEF_PLAYLIST = BuildConfig.DEF_PLAYLIST;
    public static final String DEF_EPG = BuildConfig.DEF_EPG;
    public static final long EPG_REFRESH_MS = 6 * 3600 * 1000L;

    private static final String SP = "iptv_cfg";

    public static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    public static String playlist(Context c) {
        String v = prefs(c).getString("playlist", null);
        return (v == null || v.trim().length() == 0) ? DEF_PLAYLIST : v.trim();
    }

    public static String epg(Context c) {
        String v = prefs(c).getString("epg", null);
        return (v == null || v.trim().length() == 0) ? DEF_EPG : v.trim();
    }

    /** 自定义频道顺序:一行一个频道名,没列到的排在最后。空 = 跟随播放列表。 */
    public static String order(Context c) {
        return prefs(c).getString("order", "");
    }

    public static void setOrder(Context c, String v) {
        prefs(c).edit().putString("order", v == null ? "" : v).apply();
    }

    /** 标清台 4:3 是否拉伸铺满(海思私有显示模式)。 */
    public static boolean fullscreenSd(Context c) {
        return prefs(c).getBoolean("fullscreen_sd", true);
    }

    public static void setFullscreenSd(Context c, boolean v) {
        prefs(c).edit().putBoolean("fullscreen_sd", v).apply();
    }

    public static void setPlaylist(Context c, String v) {
        prefs(c).edit().putString("playlist", v == null ? "" : v.trim()).apply();
    }

    public static void setEpg(Context c, String v) {
        prefs(c).edit().putString("epg", v == null ? "" : v.trim()).apply();
    }

    public static void reset(Context c) {
        prefs(c).edit().remove("playlist").remove("epg").remove("order").apply();
    }

    private Config() { }
}
