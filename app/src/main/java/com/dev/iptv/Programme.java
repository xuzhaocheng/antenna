package com.dev.iptv;

public class Programme {
    public final String channel;
    public final long start;
    public final long stop;
    public final String title;

    public Programme(String channel, long start, long stop, String title) {
        this.channel = channel;
        this.start = start;
        this.stop = stop;
        this.title = title;
    }
}
