package com.dev.iptv;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class Time {
    private static final SimpleDateFormat HHMM = new SimpleDateFormat("HH:mm", Locale.CHINA);
    private static final SimpleDateFormat STAMP = new SimpleDateFormat("yyyyMMddHHmmss", Locale.CHINA);

    public static String hhmm(long seconds) {
        return HHMM.format(new Date(seconds * 1000L));
    }

    public static String stamp(long seconds) {
        return STAMP.format(new Date(seconds * 1000L));
    }

    public static String duration(long seconds) {
        long s = Math.max(0, seconds);
        if (s < 3600) return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
        return String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
    }

    public static String date(long seconds) {
        return new SimpleDateFormat("MM-dd", Locale.CHINA).format(new Date(seconds * 1000L));
    }

    public static String now() {
        return HHMM.format(new Date());
    }

    private Time() { }
}